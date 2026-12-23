package games.pixscape.runtime.tools.events;

import java.util.Objects;

/**
 * Fixed-capacity FIFO shared by independent primitive channels. All operations,
 * including subscription changes, belong to one owner thread. The application
 * chooses when to flush and which channel instances to share.
 *
 * <p>Each of two batches holds up to N messages across all channels. Each
 * channel reserves storage for C messages in each batch, with 1 &lt;= C &lt;= N.
 * Publication is constant time. Saturation rejects the new message without
 * changing the queue. Statistics are cumulative for the lifetime of the bus.
 *
 * <p>Prepare channels and listeners up front. On the tested Java 21 JVM,
 * warmed publication, dispatch and capacity rejection via tryPublish allocated
 * zero bytes with non-allocating callbacks. Setup, mutations, exceptions and
 * arbitrary listener code are outside that measurement.
 */
public final class EventBus {
    /** Receives a copied identifier and position. The entity may no longer exist. */
    @FunctionalInterface
    public interface EntityPointListener {
        void handle(int entityId, float x, float y);
    }

    /** Receives a copied position. */
    @FunctionalInterface
    public interface PointListener {
        void handle(float x, float y);
    }

    private static final class Batch {
        final Channel[] channels;
        final int[] slots;
        final int side;
        int size;

        Batch(int capacity, int side) {
            channels = new Channel[capacity];
            slots = new int[capacity];
            this.side = side;
        }

        void release() {
            for (int i = 0; i < size; i++) {
                channels[i].used[side] = 0;
                channels[i] = null;
            }
            size = 0;
        }
    }

    private Batch pending;
    private Batch spare;
    private Channel channels;
    private boolean flushing;
    private long serial;
    private long cutoff;
    private long refusals;
    private long accepted;
    private int peak;

    /**
     * Preallocate two batches of the specified global capacity.
     * @throws IllegalArgumentException if capacity is nonpositive or doubling it overflows
     */
    public EventBus(int capacity) {
        if (capacity <= 0 || capacity > Integer.MAX_VALUE / 2) {
            throw new IllegalArgumentException("Invalid batch capacity: " + capacity);
        }
        pending = new Batch(capacity, 0);
        spare = new Batch(capacity, 1);
    }

    /** Total accepted publications including messages later discarded. */
    public long accepted() {
        return accepted;
    }

    /** Total strict and tolerant attempts rejected by either limit, counted once each. */
    public long refusals() {
        return refusals;
    }

    /** Largest number of messages queued in any one batch across all channels. */
    public int peakPending() {
        return peak;
    }

    /** Number waiting for the next flush, excluding the batch being delivered. */
    public int pendingCount() {
        return pending.size;
    }

    /** Create an independent channel with a per-batch capacity from 1 to N. */
    public EntityPointChannel entityPoints(int capacity) {
        EntityPointChannel channel = new EntityPointChannel(this, capacity);
        channels = channel;
        return channel;
    }

    /** Create an independent channel with a per-batch capacity from 1 to N. */
    public PointChannel points(int capacity) {
        PointChannel channel = new PointChannel(this, capacity);
        channels = channel;
        return channel;
    }

    /**
     * Deliver only the batch present at entry in global FIFO order, calling
     * active listeners in registration order. New subscriptions and messages
     * created by callbacks wait for the next flush, even on another channel.
     * A listener failure propagates and discards the rest of this batch.
     * Messages already queued for the next flush survive.
     * Cost is proportional to messages and callbacks, constant when empty.
     * @throws IllegalStateException on recursive flush
     */
    public void flush() {
        if (flushing) {
            throw new IllegalStateException("Recursive flush");
        }
        if (pending.size == 0) {
            return;
        }
        Batch current = pending;
        pending = spare;
        spare = current;
        cutoff = serial;
        flushing = true;
        try {
            for (int i = 0; i < current.size; i++) {
                current.channels[i].deliver(current.slots[i]);
            }
        } finally {
            current.release();
            flushing = false;
        }
    }

    /**
     * Discard pending messages and detach all listeners. Old subscriptions
     * become inert. Channels, storage and counters remain valid. Release all
     * bus and channel references to retire a scene's storage.
     * @throws IllegalStateException during dispatch
     */
    public void clear() {
        if (flushing) {
            throw new IllegalStateException("Cannot clear during dispatch");
        }
        pending.release();
        for (Channel c = channels; c != null; c = c.nextChannel) {
            while (c.first != null) {
                c.first.unsubscribe();
            }
        }
    }

    /** One registration. Registering the same listener twice creates two handles. */
    public static final class Subscription implements AutoCloseable {
        private Channel channel;
        private Subscription prev;
        private Subscription next;
        private final long serial;
        private Object listener;

        private Subscription(Channel channel, Object listener) {
            this.channel = channel;
            this.listener = Objects.requireNonNull(listener, "listener");
            serial = ++channel.bus.serial;
        }

        /** Whether this registration can still receive messages. */
        public boolean active() {
            return channel != null;
        }

        /** Remove immediately, including before this listener's next turn. Safe to repeat. */
        public void unsubscribe() {
            if (channel == null) {
                return;
            }
            if (channel.cursor == this) {
                channel.cursor = next;
            }
            if (prev == null) {
                channel.first = next;
            } else {
                prev.next = next;
            }
            if (next == null) {
                channel.last = prev;
            } else {
                next.prev = prev;
            }
            channel = null;
            listener = null;
            next = prev = null;
        }

        /** Equivalent to {@link #unsubscribe()}. */
        @Override
        public void close() {
            unsubscribe();
        }

        boolean detached() {
            return listener == null && channel == null && prev == null && next == null;
        }
    }

    // Only the two typed entry points below can register listeners.
    private abstract static class Channel {
        final EventBus bus;
        final int capacity;
        final Channel nextChannel;
        final int[] used = new int[2];
        private Subscription first;
        private Subscription last;
        private Subscription cursor;
        private int peak;

        Channel(EventBus bus, int capacity) {
            if (capacity < 1 || capacity > bus.pending.slots.length) {
                throw new IllegalArgumentException("Channel capacity outside batch bounds: " + capacity);
            }
            this.bus = bus;
            this.capacity = capacity;
            nextChannel = bus.channels;
        }

        /** Largest number queued on this channel in any one batch. */
        public final int peakPending() {
            return peak;
        }

        final Subscription link(Object listener) {
            Subscription s = new Subscription(this, listener);
            if (last == null) {
                first = s;
            } else {
                last.next = s;
                s.prev = last;
            }
            last = s;
            return s;
        }

        // The channel fills the reserved primitive slot before returning to user code.
        final int reserve() {
            Batch b = bus.pending;
            int local = used[b.side];
            if (local == capacity || b.size == b.slots.length) {
                bus.refusals++;
                return -1;
            }
            int slot = b.side * capacity + local;
            b.channels[b.size] = this;
            b.slots[b.size++] = slot;
            used[b.side] = local + 1;
            peak = Math.max(peak, local + 1);
            bus.accepted++;
            bus.peak = Math.max(bus.peak, b.size);
            return slot;
        }

        final void deliver(int slot) {
            cursor = first;
            try {
                while (cursor != null && cursor.serial <= bus.cutoff) {
                    Object listener = cursor.listener;
                    // Unsubscribe can move the cursor again during the callback.
                    cursor = cursor.next;
                    invoke(listener, slot);
                }
            } finally {
                cursor = null;
            }
        }

        abstract void invoke(Object listener, int slot);
    }

    /** A FIFO channel for entity identifiers and positions. */
    public static final class EntityPointChannel extends Channel {
        private final int[] ids;
        private final float[] xs;
        private final float[] ys;

        private EntityPointChannel(EventBus bus, int capacity) {
            super(bus, capacity);
            ids = new int[2 * capacity];
            xs = new float[2 * capacity];
            ys = new float[2 * capacity];
        }

        /** Register a listener for future batches. */
        public Subscription subscribe(EntityPointListener listener) {
            return link(listener);
        }

        /** Queue a copy, returning false without allocation if either limit is reached. */
        public boolean tryPublish(int entityId, float x, float y) {
            int i = reserve();
            if (i < 0) {
                return false;
            }
            ids[i] = entityId;
            xs[i] = x;
            ys[i] = y;
            return true;
        }

        /**
         * Queue a copy for the next flush.
         * @throws IllegalStateException if the channel or global batch is full
         */
        public void publish(int entityId, float x, float y) {
            if (!tryPublish(entityId, x, y)) {
                throw new IllegalStateException("EntityPoint channel or bus capacity exceeded");
            }
        }

        @Override
        void invoke(Object listener, int slot) {
            ((EntityPointListener) listener).handle(ids[slot], xs[slot], ys[slot]);
        }
    }

    /** A FIFO channel for positions. */
    public static final class PointChannel extends Channel {
        private final float[] xs;
        private final float[] ys;

        private PointChannel(EventBus bus, int capacity) {
            super(bus, capacity);
            xs = new float[2 * capacity];
            ys = new float[2 * capacity];
        }

        /** Register a listener for future batches. */
        public Subscription subscribe(PointListener listener) {
            return link(listener);
        }

        /** Queue a copy, returning false without allocation if either limit is reached. */
        public boolean tryPublish(float x, float y) {
            int i = reserve();
            if (i < 0) {
                return false;
            }
            xs[i] = x;
            ys[i] = y;
            return true;
        }

        /**
         * Queue a copy for the next flush.
         * @throws IllegalStateException if the channel or global batch is full
         */
        public void publish(float x, float y) {
            if (!tryPublish(x, y)) {
                throw new IllegalStateException("Point channel or bus capacity exceeded");
            }
        }

        @Override
        void invoke(Object listener, int slot) {
            ((PointListener) listener).handle(xs[slot], ys[slot]);
        }
    }
}
