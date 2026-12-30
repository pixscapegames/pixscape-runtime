package games.pixscape.runtime.engine;

import com.artemis.Aspect;
import com.artemis.EntitySubscription;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.IdentityMap;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.LongMap;
import com.badlogic.gdx.utils.Pool;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.ActionsAPI;
import games.pixscape.runtime.api.ActionsAPI.FloatSetter;
import games.pixscape.runtime.api.CoordinatesAPI;
import games.pixscape.runtime.api.ECSAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.LayersAPI;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.api.PixscapeAPI;

/** Scene-local clock. Called on the engine thread, in start order, before HUD act. */
final class ActionExecutions implements EntitySubscription.SubscriptionListener {
    final ActionsAPI facade = new SceneActions(this);

    enum Channel {
        NONE, POSITION, ROTATION, SCALE, ALPHA, REMOVE, ZOOM, SHAKE;

        int mask() {
            return this == NONE ? 0 : 1 << ordinal();
        }
    }

    /** A documented sample refusal. Unexpected failures still reach the caller. */
    static final class RejectedSample extends IllegalArgumentException {
        RejectedSample(String reason) {
            super(reason);
        }

        RejectedSample(Throwable cause) {
            super(cause);
        }
    }

    /** Reusable description. Elapsed time and target belong exclusively to an execution. */
    static class Definition implements ActionDefinition {
        static final double RUNNING = -1d;
        final double seconds;
        final int channels;
        final FloatSetter[] properties;
        final Definition[] children;

        static Definition require(ActionDefinition action) {
            if (!(action instanceof Definition)) {
                throw new IllegalArgumentException("Expected a definition from Pixscape Actions.");
            }
            return (Definition) action;
        }

        Definition(float seconds) {
            this(seconds, Channel.NONE);
        }

        Definition(float seconds, Channel channel) {
            this(seconds, channel.mask(), null);
            if (seconds < 0f || !Float.isFinite(seconds)) {
                throw new IllegalArgumentException("Expected a finite non-negative action duration.");
            }
        }

        Definition(double seconds, int channels, Definition[] children) {
            this(seconds, channels, children, null);
        }

        Definition(double seconds, int channels, Definition[] children, FloatSetter[] properties) {
            this.properties = properties;
            this.seconds = seconds;
            this.channels = channels;
            this.children = children;
        }

        @Override
        public final float duration() {
            return (float) seconds;
        }

        void validate(Object target, ECSAPI owner) {
        }

        /** Returns RUNNING or the unused seconds. Only internal transitions may supply zero. */
        double advance(Execution entry, double dt) {
            if (dt == 0 && seconds > 0) {
                return RUNNING;
            }
            boolean firstStep = entry.elapsed == 0;
            double elapsed = entry.elapsed + dt;
            boolean done = (float) elapsed >= duration();
            entry.elapsed = elapsed;
            apply(entry, done ? 1f : (float) (elapsed / seconds), firstStep, done);
            return done ? Math.max(0d, elapsed - seconds) : RUNNING;
        }

        void apply(Execution entry, float progress, boolean firstStep, boolean done) {
            // A plain timed definition is a delay.
        }

        /** Called after successful removal, with the unused portion of this step. */
        void finish(EntityRef target, float unusedSeconds) {
        }
    }

    static final class Execution implements Pool.Poolable {
        long token;
        double elapsed;
        float startX, startY;
        Object target;
        CoordinatesAPI coordinates;
        ActionExecutions clock;
        double lagX, lagY;
        final Vector2 point = new Vector2();
        final Vector2 scratch = new Vector2();
        float startZ, startW, endX, endY;
        boolean attached, destinationAttached;
        Definition definition;
        Execution previous, next;
        Execution previousOnTarget, nextOnTarget;
        // Only roots enter the scheduler. Children belong exclusively to this execution.
        Execution child, sibling, current;
        int cycles;
        boolean complete, synced;

        boolean live(long expected) {
            return token == expected && ActionTargets.alive(target, attached) && token == expected;
        }

        void rewind() {
            elapsed = lagX = lagY = 0;
            startX = startY = startZ = startW = endX = endY = 0f;
            cycles = 0;
            complete = synced = false;
            current = child;
            for (Execution part = child; part != null; part = part.sibling) {
                part.rewind();
            }
        }

        @Override
        public void reset() {
            token = 0;
            child = sibling = null;
            rewind();
            target = null;
            coordinates = null;
            clock = null;
            attached = destinationAttached = false;
            definition = null;
            previous = next = previousOnTarget = nextOnTarget = null;
        }
    }

    // One scalar allocator for all scenes and engines. A pooled slot never identifies an action.
    private static long lastToken;

    private static synchronized long nextToken() {
        if (lastToken == Long.MAX_VALUE) {
            throw new IllegalStateException("Action tokens exhausted.");
        }
        return ++lastToken;
    }

    private final Pool<Execution> pool = new Pool<Execution>() {
        @Override
        protected Execution newObject() {
            return new Execution();
        }
    };
    private final LongMap<Execution> byToken = new LongMap<>();
    // Only targets with running actions occupy this index. Removing a target costs O(its actions).
    private final IntMap<Execution> byTarget = new IntMap<>();
    private final IdentityMap<Object, Execution> objects = new IdentityMap<>();
    private final IdentityMap<FloatSetter, Execution> setters = new IdentityMap<>();
    private PixscapeAPI api;
    private ECSAPI owner;
    private EntitySubscription subscription;
    private Execution first, last, cursor;
    private boolean advancing;
    private int borrowed;

    ActionExecutions(PixscapeAPI api) {
        this.api = api;
        this.owner = api.ecs();
        subscription = owner.world().getAspectSubscriptionManager().get(Aspect.all());
        subscription.addSubscriptionListener(this);
    }

    void reserve(int count) {
        if (owner == null) {
            throw new IllegalStateException("The action context was retired.");
        }
        if (count < 0 || count > 1 << 29) {
            throw new IllegalArgumentException("Invalid action reserve.");
        }
        int missing = count - borrowed - pool.getFree();
        if (missing > 0) {
            pool.fill(missing);
        }
        int additional = count - byToken.size;
        if (additional > 0) {
            // LibGDX grows its maps on reaching the load threshold.
            byToken.ensureCapacity(additional + 1);
            objects.ensureCapacity(count + 1 - objects.size);
            setters.ensureCapacity(count + 1 - setters.size);
            byTarget.ensureCapacity(count + 1 - byTarget.size);
        }
    }

    long start(Object target, Definition definition) {
        if (owner == null) {
            throw new IllegalStateException("The action context was retired.");
        }
        if (target != this) {
            ActionTargets.requireLive(target, owner);
        }
        if (definition == null) {
            throw new IllegalArgumentException("An action definition is required.");
        }
        definition.validate(target, owner);
        long token = nextToken();
        if (definition.properties != null) {
            for (FloatSetter key : definition.properties) {
                Execution conflict = setters.get(key);
                if (conflict != null) {
                    release(conflict);
                }
            }
        }
        // Keep the exclusive channels ahead of delays. Neither lookup nor
        // insertion ever walks an unbounded list of simultaneous timers.
        Execution previous = null;
        Execution next = target instanceof EntityRef
                ? byTarget.get(((EntityRef) target).entityId()) : objects.get(target);
        while (next != null && next.definition.channels != 0) {
            if ((next.definition.channels & definition.channels) != 0) {
                Execution replaced = next;
                next = next.nextOnTarget;
                release(replaced);
                continue;
            }
            previous = next;
            next = next.nextOnTarget;
        }
        Execution entry = obtain(definition, target, token);
        if (definition.properties != null) {
            for (FloatSetter key : definition.properties) {
                setters.put(key, entry);
            }
        }
        entry.previous = last;
        if (last == null) {
            first = entry;
        } else {
            last.next = entry;
        }
        last = entry;
        byToken.put(token, entry);
        entry.previousOnTarget = previous;
        entry.nextOnTarget = next;
        if (previous == null) {
            indexHead(target, entry);
        } else {
            previous.nextOnTarget = entry;
        }
        if (next != null) {
            next.previousOnTarget = entry;
        }
        if (target instanceof PixscapeApiImpl.Emission) {
            ((PixscapeApiImpl.Emission) target).detachOnStop(detach);
        }
        if (target instanceof SceneCamera) {
            ((SceneCamera) target).started(this, definition.channels);
        }
        return token;
    }

    private void indexHead(Object target, Execution head) {
        if (target instanceof EntityRef) {
            int id = ((EntityRef) target).entityId();
            if (head == null) {
                byTarget.remove(id);
            } else {
                byTarget.put(id, head);
            }
        } else if (head == null) {
            objects.remove(target);
        } else {
            objects.put(target, head);
        }
    }

    private Execution obtain(Definition definition, Object target, long token) {
        Execution entry = pool.obtain();
        borrowed++;
        entry.token = token;
        entry.target = target;
        entry.attached = ActionTargets.attached(target);
        if (definition instanceof MotionAction) {
            entry.coordinates = api.coordinates();
            entry.clock = this;
            entry.destinationAttached = ActionTargets.attached(((MotionAction) definition).destination);
        }
        entry.definition = definition;
        if (definition.children != null) {
            for (int i = definition.children.length - 1; i >= 0; i--) {
                Execution part = obtain(definition.children[i], target, token);
                part.sibling = entry.child;
                entry.child = part;
            }
            entry.current = entry.child;
        }
        return entry;
    }

    boolean sync(long token) {
        Execution entry = running(token);
        if (entry == null) {
            return false;
        }
        if (!(entry.definition instanceof MotionAction) || !((MotionAction) entry.definition).directFollow()) {
            throw new IllegalArgumentException("Only a direct follow can be synchronized.");
        }
        entry.synced = true;
        stepLive(entry, 0);
        return isRunning(token) && entry.synced;
    }

    LayersAPI layers() {
        return api.layers();
    }

    boolean isRunning(long token) {
        return running(token) != null;
    }

    private Execution running(long token) {
        Execution entry = byToken.get(token);
        return entry != null && validate(entry, token) ? entry : null;
    }

    private boolean validate(Execution entry, long token) {
        boolean live = entry.live(token);
        // A custom target can cancel and recycle the execution from alive().
        if (entry.token != token) {
            return false;
        }
        if (!live) {
            release(entry);
        }
        return live;
    }

    void cancel(long token) {
        Execution entry = byToken.get(token);
        if (entry != null) {
            release(entry);
        }
    }

    private final java.util.function.Consumer<Object> detach = this::cancelTarget;

    void cancelTarget(Object target) {
        Execution head;
        while ((head = objects.get(target)) != null) {
            release(head);
        }
    }

    void advance(float dt) {
        if (first == null) {
            return;
        }
        if (dt <= 0f) {
            // A paused update consumes this frame's sample too.
            for (Execution entry = first; entry != null; entry = entry.next) {
                entry.synced = false;
            }
            return;
        }
        if (advancing) {
            throw new IllegalStateException("Cannot reenter the action clock.");
        }
        advancing = true;
        // A callback may cancel any pending entry and immediately reuse its slot.
        long boundary = last.token;
        cursor = first;
        try {
            while (cursor != null && cursor.token <= boundary) {
                Execution entry = cursor;
                cursor = entry.next;
                if (entry.synced) {
                    entry.synced = false;
                } else if (validate(entry, entry.token)) {
                    stepLive(entry, dt);
                }
            }
        } finally {
            cursor = null;
            advancing = false;
        }
    }

    private void stepLive(Execution entry, float dt) {
        Object target = entry.target;
        long token = entry.token;
        Definition definition = entry.definition;
        double unused;
        try {
            unused = definition.advance(entry, dt);
        } catch (RejectedSample | PixscapeApiImpl.RejectedTransform
                 | PixscapeApiImpl.UnavailableTransform invalidSample) {
            // A changed pose authority or rejected property must not stop unrelated actions.
            cancel(token);
            return;
        } catch (RuntimeException | Error failure) {
            cancel(token);
            throw failure;
        }
        if (entry.token == token && validate(entry, token) && unused >= 0) {
            release(entry);
            if (target instanceof EntityRef) {
                definition.finish((EntityRef) target, (float) unused);
            }
        }
    }

    private void release(Execution entry) {
        if (cursor == entry) {
            cursor = entry.next;
        }
        if (entry.previous == null) {
            first = entry.next;
        } else {
            entry.previous.next = entry.next;
        }
        if (entry.next == null) {
            last = entry.previous;
        } else {
            entry.next.previous = entry.previous;
        }
        if (entry.previousOnTarget != null) {
            entry.previousOnTarget.nextOnTarget = entry.nextOnTarget;
        } else {
            indexHead(entry.target, entry.nextOnTarget);
        }
        if (entry.definition.properties != null) {
            for (FloatSetter key : entry.definition.properties) {
                setters.remove(key);
            }
        }
        if (entry.nextOnTarget != null) {
            entry.nextOnTarget.previousOnTarget = entry.previousOnTarget;
        }
        if (entry.target instanceof SceneCamera) {
            ((SceneCamera) entry.target).ended(entry.definition.channels);
        }
        byToken.remove(entry.token);
        recycle(entry);
    }

    private void recycle(Execution entry) {
        Execution part = entry.child;
        while (part != null) {
            Execution next = part.sibling;
            recycle(part);
            part = next;
        }
        borrowed--;
        pool.free(entry);
    }

    @Override
    public void inserted(IntBag entities) {
        // Identity is captured by EntityRef. Inactive entities require no action state.
    }

    @Override
    public void removed(IntBag entities) {
        if (first == null) {
            return;
        }
        for (int i = 0; i < entities.size(); i++) {
            Execution entry = byTarget.get(entities.get(i));
            while (entry != null) {
                Execution next = entry.nextOnTarget;
                release(entry);
                entry = next;
            }
        }
    }

    void retire() {
        owner = null;
        api = null;
        subscription.removeSubscriptionListener(this);
        subscription = null;
        while (first != null) {
            release(first);
        }
    }
}
