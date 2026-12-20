package games.pixscape.runtime.engine;

import com.artemis.Aspect;
import com.artemis.EntitySubscription;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.LongMap;
import com.badlogic.gdx.utils.Pool;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.ActionsAPI;
import games.pixscape.runtime.api.ECSAPI;
import games.pixscape.runtime.api.EntityRef;

/** Scene-local clock. Called on the engine thread, in start order, before HUD act. */
final class ActionExecutions implements EntitySubscription.SubscriptionListener {
    final ActionsAPI facade = new SceneActions(this);

    enum Channel {
        NONE, POSITION, ROTATION, SCALE, ALPHA
    }

    /** Reusable description. Elapsed time and target belong exclusively to an execution. */
    static class Definition implements ActionDefinition {
        static final double RUNNING = -1d;
        final double seconds;
        final int channels;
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
            this(seconds, channel == Channel.NONE ? 0 : 1 << channel.ordinal(), null);
            if (seconds < 0f || !Float.isFinite(seconds)) {
                throw new IllegalArgumentException("Expected a finite non-negative action duration.");
            }
        }

        Definition(double seconds, int channels, Definition[] children) {
            this.seconds = seconds;
            this.channels = channels;
            this.children = children;
        }

        @Override
        public final float duration() {
            return (float) seconds;
        }

        void validate(EntityRef target) {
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
        EntityRef target;
        Definition definition;
        Execution previous, next;
        Execution previousOnTarget, nextOnTarget;
        // Only roots enter the scheduler. Children belong exclusively to this execution.
        Execution child, sibling, current;
        int cycles;
        boolean complete;

        boolean live(long expected) {
            return token == expected && target.exists();
        }

        void rewind() {
            elapsed = 0;
            startX = startY = 0f;
            cycles = 0;
            complete = false;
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
    private ECSAPI owner;
    private EntitySubscription subscription;
    private Execution first, last, cursor;
    private boolean advancing;
    private int borrowed;

    ActionExecutions(ECSAPI owner) {
        this.owner = owner;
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
            byTarget.ensureCapacity(count + 1 - byTarget.size);
        }
    }

    long start(EntityRef target, Definition definition) {
        if (owner == null) {
            throw new IllegalStateException("The action context was retired.");
        }
        if (target == null || target.ecs() != owner || !target.exists()) {
            throw new IllegalArgumentException("Expected a live entity from this World.");
        }
        if (definition == null) {
            throw new IllegalArgumentException("An action definition is required.");
        }
        definition.validate(target);
        long token = nextToken();
        // Keep the four exclusive channels ahead of delays. Neither lookup nor
        // insertion ever walks an unbounded list of simultaneous timers.
        Execution previous = null;
        Execution next = byTarget.get(target.entityId());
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
            byTarget.put(target.entityId(), entry);
        } else {
            previous.nextOnTarget = entry;
        }
        if (next != null) {
            next.previousOnTarget = entry;
        }
        return token;
    }

    private Execution obtain(Definition definition, EntityRef target, long token) {
        Execution entry = pool.obtain();
        borrowed++;
        entry.token = token;
        entry.target = target;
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

    boolean isRunning(long token) {
        Execution entry = byToken.get(token);
        if (entry == null) {
            return false;
        }
        if (!entry.target.exists()) {
            release(entry);
            return false;
        }
        return true;
    }

    void cancel(long token) {
        Execution entry = byToken.get(token);
        if (entry != null) {
            release(entry);
        }
    }

    void advance(float dt) {
        if (first == null || !(dt > 0f) || !Float.isFinite(dt)) {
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
                step(entry, dt);
            }
        } finally {
            cursor = null;
            advancing = false;
        }
    }

    private void step(Execution entry, float dt) {
        EntityRef target = entry.target;
        if (!target.exists()) {
            release(entry);
            return;
        }
        long token = entry.token;
        Definition definition = entry.definition;
        double unused;
        try {
            unused = definition.advance(entry, dt);
        } catch (IllegalArgumentException | IllegalStateException invalidSample) {
            // A changed pose authority or rejected property must not stop unrelated actions.
            cancel(token);
            return;
        } catch (RuntimeException | Error failure) {
            cancel(token);
            throw failure;
        }
        if (entry.token != token) {
            return;
        }
        if (!target.exists()) {
            release(entry);
        } else if (unused >= 0) {
            release(entry);
            definition.finish(target, (float) unused);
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
        } else if (entry.nextOnTarget != null) {
            byTarget.put(entry.target.entityId(), entry.nextOnTarget);
        } else {
            byTarget.remove(entry.target.entityId());
        }
        if (entry.nextOnTarget != null) {
            entry.nextOnTarget.previousOnTarget = entry.previousOnTarget;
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
        subscription.removeSubscriptionListener(this);
        subscription = null;
        while (first != null) {
            release(first);
        }
    }
}
