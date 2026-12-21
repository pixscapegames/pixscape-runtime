package games.pixscape.runtime.engine;

import com.badlogic.gdx.utils.IdentityMap;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.ActionsAPI.FloatSetter;
import games.pixscape.runtime.api.ECSAPI;
import games.pixscape.runtime.engine.ActionExecutions.Definition;
import games.pixscape.runtime.engine.ActionExecutions.Execution;

/** Immutable plan. Every occurrence has its own execution, even for identical definitions. */
final class ActionComposition extends Definition {
    private enum Kind {
        SEQUENCE, PARALLEL, LOOP
    }

    private final Kind kind;
    private final int count;

    private ActionComposition(Kind kind, Definition[] children, int count, double seconds, int channels) {
        super(seconds, channels, children, properties(children, kind == Kind.PARALLEL));
        if (Double.isFinite(seconds) && !Float.isFinite(duration())) {
            throw new IllegalArgumentException("Composition duration exceeds the supported range.");
        }
        this.kind = kind;
        this.count = count;
    }

    // Setter identity is a property channel independent of the animated mobile.
    private static FloatSetter[] properties(Definition[] children, boolean parallel) {
        IdentityMap<FloatSetter, Boolean> seen = null;
        for (Definition child : children) {
            if (child.properties == null) {
                continue;
            }
            if (seen == null) {
                seen = new IdentityMap<>();
            }
            for (FloatSetter setter : child.properties) {
                if (seen.put(setter, Boolean.TRUE) != null && parallel) {
                    throw new IllegalArgumentException("Parallel branches cannot share a setter.");
                }
            }
        }
        if (seen == null) {
            return null;
        }
        FloatSetter[] keys = new FloatSetter[seen.size];
        int i = 0;
        for (FloatSetter key : seen.keys()) {
            keys[i++] = key;
        }
        return keys;
    }

    static Definition group(boolean parallel, ActionDefinition[] actions) {
        if (actions == null) {
            throw new IllegalArgumentException("Missing action list.");
        }
        Definition[] children = new Definition[actions.length];
        int channels = 0;
        double seconds = 0;
        for (int i = 0; i < actions.length; i++) {
            Definition part = require(actions[i]);
            if (parallel && (channels & part.channels) != 0) {
                throw new IllegalArgumentException("Parallel branches cannot share a property channel.");
            }
            channels |= part.channels;
            seconds = parallel ? Math.max(seconds, part.seconds) : seconds + part.seconds;
            children[i] = part;
        }
        return new ActionComposition(parallel ? Kind.PARALLEL : Kind.SEQUENCE, children, 1, seconds, channels);
    }

    static Definition loop(int count, ActionDefinition action) {
        Definition part = require(action);
        if (count == 0) {
            return new Definition(0f);
        }
        if (count < 0 && part.seconds == 0) {
            throw new IllegalArgumentException("An endless cycle requires a positive duration.");
        }
        double seconds = count < 0 ? Double.POSITIVE_INFINITY : part.seconds * count;
        return new ActionComposition(Kind.LOOP, new Definition[]{part}, count, seconds, part.channels);
    }

    @Override
    void validate(Object target, ECSAPI owner) {
        for (Definition part : children) {
            part.validate(target, owner);
        }
    }

    @Override
    double advance(Execution entry, double dt) {
        // Match the public float boundary even when repeated child durations sum in double.
        if (dt > 0 && Double.isFinite(seconds)) {
            double elapsed = entry.elapsed + dt;
            if (elapsed < seconds && (float) elapsed >= duration()) {
                dt = seconds - entry.elapsed;
            }
            entry.elapsed = elapsed;
        }
        long token = entry.token;
        switch (kind) {
            case SEQUENCE:
                while (entry.current != null) {
                    Execution part = entry.current;
                    dt = part.definition.advance(part, dt);
                    // A callback or a custom curve may have recycled the entire tree.
                    if (!entry.live(token) || dt < 0) {
                        return RUNNING;
                    }
                    entry.current = part.sibling;
                }
                return dt;
            case PARALLEL:
                double unused = dt;
                for (Execution part = entry.child; part != null; part = part.sibling) {
                    if (!part.complete) {
                        double left = part.definition.advance(part, dt);
                        if (!entry.live(token)) {
                            return RUNNING;
                        }
                        part.complete = left >= 0;
                        unused = Math.min(unused, left);
                    }
                }
                return unused;
            case LOOP:
                Execution body = entry.child;
                while (true) {
                    double left = body.definition.advance(body, dt);
                    if (!entry.live(token) || left < 0) {
                        return RUNNING;
                    }
                    if (count > 0 && ++entry.cycles == count) {
                        return left;
                    }
                    body.rewind();
                    // A tiny positive cycle can disappear when subtracted from a huge delta.
                    if (count < 0 && left >= dt) {
                        return RUNNING;
                    }
                    dt = left;
                }
            default:
                throw new AssertionError(kind);
        }
    }
}
