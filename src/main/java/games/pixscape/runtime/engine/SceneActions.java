package games.pixscape.runtime.engine;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Path;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.ActionsAPI;
import games.pixscape.runtime.api.ActionTarget;
import games.pixscape.runtime.api.Arc;
import games.pixscape.runtime.api.ECSAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.ParticleSource;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.api.Motion;
import games.pixscape.runtime.engine.ActionExecutions.Channel;
import games.pixscape.runtime.engine.ActionExecutions.Definition;
import games.pixscape.runtime.engine.ActionExecutions.Execution;

/** One facade per scene. Definitions are static nested values and never retain this context. */
final class SceneActions implements ActionsAPI {
    private final ActionExecutions clock;

    SceneActions(ActionExecutions clock) {
        this.clock = clock;
    }

    @Override
    public void reserve(int count) {
        clock.reserve(count);
    }

    @Override
    public long start(EntityRef target, ActionDefinition action) {
        return clock.start(target, Definition.require(action));
    }

    @Override
    public long start(Object mobile, ActionDefinition action) {
        return clock.start(mobile, Definition.require(action));
    }

    @Override
    public long start(ActionDefinition action) {
        return clock.start(clock, Definition.require(action));
    }

    @Override
    public long start(ParticleSource source, long emission, ActionDefinition action) {
        return PixscapeApiImpl.startEmission(this, source, emission, action);
    }

    @Override
    public boolean sync(long action) {
        return clock.sync(action);
    }

    @Override
    public Motion moveTo(Object destination) {
        return new MotionAction(MotionAction.Kind.MOVE, destination);
    }

    @Override
    public Motion homeTo(Object destination) {
        return new MotionAction(MotionAction.Kind.HOME, destination);
    }

    @Override
    public Motion follow(Object destination) {
        return new MotionAction(MotionAction.Kind.FOLLOW, destination);
    }

    @Override
    public Motion face(Object destination) {
        return new MotionAction(MotionAction.Kind.FACE, destination);
    }

    @Override
    public Motion rotateTowards(Object destination, float radiansPerSecond) {
        return new MotionAction(MotionAction.Kind.TURN, destination).speed(radiansPerSecond);
    }

    @Override
    public Motion followPath(Path<Vector2> path, float seconds) {
        return new MotionAction(MotionAction.Kind.PATH, path).duration(seconds);
    }

    @Override
    public Motion arcTo(Object destination, Motion.Space space, Arc arc) {
        return new MotionAction(MotionAction.Kind.ARC, destination).arc(space, arc);
    }

    @Override
    public Motion orbitAround(Object center) {
        return new MotionAction(MotionAction.Kind.ORBIT, center);
    }

    @Override
    public boolean isRunning(long token) {
        return clock.isRunning(token);
    }

    @Override
    public void cancel(long token) {
        clock.cancel(token);
    }

    @Override
    public ActionDefinition moveTo(float x, float y, float duration, Interpolation interpolation) {
        return new Tween(Channel.POSITION, false, x, y, duration, interpolation);
    }

    @Override
    public ActionDefinition moveBy(float dx, float dy, float duration, Interpolation interpolation) {
        return new Tween(Channel.POSITION, true, dx, dy, duration, interpolation);
    }

    @Override
    public ActionDefinition rotateToRad(float angle, float duration, Interpolation interpolation) {
        return new Tween(Channel.ROTATION, false, angle, 0, duration, interpolation);
    }

    @Override
    public ActionDefinition rotateByRad(float delta, float duration, Interpolation interpolation) {
        return new Tween(Channel.ROTATION, true, delta, 0, duration, interpolation);
    }

    @Override
    public ActionDefinition scaleTo(float sx, float sy, float duration, Interpolation interpolation) {
        return new Tween(Channel.SCALE, false, sx, sy, duration, interpolation);
    }

    @Override
    public ActionDefinition alphaTo(float alpha, float duration, Interpolation interpolation) {
        return new Tween(Channel.ALPHA, false, alpha, 0, duration, interpolation);
    }

    @Override
    public ActionDefinition zoomTo(float zoom, float seconds, Interpolation curve) {
        if (!(zoom > 0) || !Float.isFinite(zoom)) {
            throw new IllegalArgumentException("Expected a finite positive zoom.");
        }
        return new Tween(Channel.ZOOM, false, zoom, 0, seconds, curve);
    }

    @Override
    public ActionDefinition shake(float amplitude, float seconds) {
        if (!Float.isFinite(amplitude) || amplitude < 0) {
            throw new IllegalArgumentException("Expected a finite non-negative amplitude.");
        }
        return new Shake(amplitude, seconds);
    }

    private static final class Shake extends Definition {
        private final float amplitude;

        Shake(float amplitude, float seconds) {
            super(seconds, Channel.SHAKE);
            this.amplitude = amplitude;
        }

        @Override
        void validate(Object target, ECSAPI owner) {
            requireCamera(target);
        }

        @Override
        void apply(Execution entry, float progress, boolean firstStep, boolean done) {
            float radius = amplitude * (1f - progress);
            float phase = (float) entry.elapsed * MathUtils.PI2 * 17f;
            ((SceneCamera) entry.target).shake(radius * MathUtils.cos(phase), radius * MathUtils.sin(phase));
        }
    }

    private static void requireCamera(Object target) {
        if (!(target instanceof SceneCamera)) {
            throw new IllegalArgumentException("Expected the scene camera.");
        }
    }

    @Override
    public ActionDefinition delay(float duration) {
        return new Definition(duration);
    }

    @Override
    public ActionDefinition sequence(ActionDefinition... actions) {
        return ActionComposition.group(false, actions);
    }

    @Override
    public ActionDefinition parallel(ActionDefinition... actions) {
        return ActionComposition.group(true, actions);
    }

    @Override
    public ActionDefinition repeat(int count, ActionDefinition action) {
        if (count < 0) {
            throw new IllegalArgumentException("Negative action count.");
        }
        return ActionComposition.loop(count, action);
    }

    @Override
    public ActionDefinition forever(ActionDefinition action) {
        return ActionComposition.loop(-1, action);
    }

    @Override
    public ActionDefinition run(Runnable task) {
        if (task == null) {
            throw new IllegalArgumentException("Missing action callback.");
        }
        return new Callback(task);
    }

    @Override
    public ActionDefinition remove() {
        return new Removal();
    }

    private static final class Removal extends Definition {
        Removal() {
            super(0f, Channel.REMOVE);
        }

        @Override
        void validate(Object target, ECSAPI owner) {
            ActionTargets.require(target, Channel.REMOVE, 0, 0);
        }

        @Override
        void apply(Execution entry, float progress, boolean firstStep, boolean done) {
            ActionTargets.remove(entry.target);
        }
    }

    @Override
    public ActionDefinition tintTo(Color color, float seconds, Interpolation curve) {
        if (color == null || !Float.isFinite(color.r) || !Float.isFinite(color.g) || !Float.isFinite(color.b)) {
            throw new IllegalArgumentException("Expected a finite tint.");
        }
        return new Tween(Channel.ALPHA, false, color.a, 0, seconds, curve, new Color(color));
    }

    @Override
    public ActionDefinition pulse(float factor, float seconds, Interpolation curve) {
        return new Tween(Channel.SCALE, true, factor, factor, seconds, curve);
    }

    @Override
    public ActionDefinition interpolate(float from, float to, float seconds, Interpolation curve, FloatSetter setter) {
        if (setter == null || !Float.isFinite(from) || !Float.isFinite(to)
                || !Float.isFinite(seconds) || seconds < 0 || curve == null) {
            throw new IllegalArgumentException("Expected a finite tween and property setter.");
        }
        return new Property(from, to, seconds, curve, setter);
    }

    private static final class Property extends Definition {
        private final float from, to;
        private final Interpolation curve;

        Property(float from, float to, float seconds, Interpolation curve, FloatSetter setter) {
            super(seconds, 0, null, new FloatSetter[]{setter});
            this.from = from;
            this.to = to;
            this.curve = curve;
        }

        @Override
        void apply(Execution entry, float progress, boolean firstStep, boolean done) {
            long token = entry.token;
            float weight = weight(curve, progress, done);
            float value = done ? to : (float) (from + ((double) to - from) * weight);
            if (!Float.isFinite(value)) {
                throw new ActionExecutions.RejectedSample("Invalid property sample.");
            }
            if (entry.live(token)) {
                try {
                    properties[0].set(value);
                } catch (RuntimeException failure) {
                    throw new ActionExecutions.RejectedSample(failure);
                }
            }
        }
    }

    static float weight(Interpolation curve, float progress, boolean done) {
        if (done) {
            return 1f;
        }
        float weight;
        try {
            weight = curve.apply(progress);
        } catch (RuntimeException failure) {
            throw new ActionExecutions.RejectedSample(failure);
        }
        if (!Float.isFinite(weight)) {
            throw new ActionExecutions.RejectedSample("Invalid action interpolation result.");
        }
        return weight;
    }

    private static final class Callback extends Definition {
        private final Runnable task;

        Callback(Runnable task) {
            super(0f);
            this.task = task;
        }

        @Override
        void apply(Execution entry, float progress, boolean firstStep, boolean done) {
            try {
                task.run();
            } catch (RuntimeException failure) {
                throw new ActionExecutions.RejectedSample(failure);
            }
        }
    }

    private static final class Tween extends Definition {
        private final Channel channel;
        private final boolean relative;
        private final float x, y;
        private final Interpolation curve;

        private final Color tint;

        Tween(Channel channel, boolean relative, float x, float y, float seconds, Interpolation curve) {
            this(channel, relative, x, y, seconds, curve, null);
        }

        Tween(Channel channel, boolean relative, float x, float y, float seconds, Interpolation curve, Color tint) {
            super(seconds, channel);
            if (!Float.isFinite(x) || !Float.isFinite(y) || curve == null) {
                throw new IllegalArgumentException("Expected finite action parameters and an interpolation.");
            }
            this.tint = tint;
            this.channel = channel;
            this.relative = relative;
            this.x = x;
            this.y = y;
            this.curve = curve;
        }

        @Override
        void validate(Object target, ECSAPI owner) {
            if (channel == Channel.ZOOM) {
                requireCamera(target);
                return;
            }
            ActionTargets.require(target, channel, x, y);
            if (tint != null && !(target instanceof EntityRef || target instanceof Actor || target instanceof ActionTarget.Tint)) {
                throw new IllegalArgumentException("Expected a color target.");
            }
            if (relative) {
                if (channel == Channel.POSITION) {
                    endpoint(ActionTargets.x(target), x);
                    endpoint(ActionTargets.y(target), y);
                } else if (channel == Channel.ROTATION) {
                    ActionTargets.require(target, channel, endpoint(ActionTargets.rotation(target), x), 0);
                } else {
                    float sx = ActionTargets.scaleX(target) * x;
                    float sy = ActionTargets.scaleY(target) * y;
                    finite(sx, sy);
                    ActionTargets.require(target, channel, sx, sy);
                }
            }
        }

        private static void finite(float x, float y) {
            if (!Float.isFinite(x) || !Float.isFinite(y)) {
                throw new ActionExecutions.RejectedSample("Invalid tween sample.");
            }
        }

        private float endpoint(float start, float value) {
            float end = relative ? start + value : value;
            if (!Float.isFinite(end)) {
                throw new ActionExecutions.RejectedSample("Non-finite action destination.");
            }
            return end;
        }

        private void capture(Execution entry) {
            Object target = entry.target;
            switch (channel) {
                case ZOOM:
                    entry.startX = ((SceneCamera) target).zoom();
                    break;
                case POSITION:
                    entry.startX = ActionTargets.x(target);
                    entry.startY = ActionTargets.y(target);
                    break;
                case ROTATION:
                    entry.startX = ActionTargets.rotation(target);
                    break;
                case SCALE:
                    entry.startX = ActionTargets.scaleX(target);
                    entry.startY = ActionTargets.scaleY(target);
                    break;
                case ALPHA:
                    ActionTargets.captureColor(entry, tint != null);
                    break;
                default:
                    throw new AssertionError(channel);
            }
        }

        @Override
        void apply(Execution entry, float progress, boolean firstStep, boolean done) {
            Object target = entry.target;
            long token = entry.token;
            if (firstStep) {
                // Both validation and capture can call a mobile's getters and recycle this slot.
                validate(target, null);
                if (entry.token != token) {
                    return;
                }
                capture(entry);
                if (entry.token != token) {
                    return;
                }
            }
            boolean pulse = channel == Channel.SCALE && relative;
            float fraction = pulse ? 1f - Math.abs(2f * progress - 1f) : progress;
            float weight = weight(curve, fraction, pulse ? fraction == 1f || done : done);
            if (!entry.live(token)) {
                return;
            }
            if (channel == Channel.ALPHA) {
                if (target instanceof EntityRef entity && !entity.sprite().exists()) {
                    throw new ActionExecutions.RejectedSample("Sprite lost during action.");
                }
                float alpha = sample(entry.startX, x, weight, done);
                if (tint == null) {
                    ActionTargets.alpha(target, alpha);
                } else {
                    ActionTargets.tint(target, sample(entry.startY, tint.r, weight, done),
                            sample(entry.startZ, tint.g, weight, done), sample(entry.startW, tint.b, weight, done), alpha);
                }
                return;
            }
            ActionTargets.checkTransform(target);
            if (pulse) {
                float multiplier = done ? 1f : MathUtils.lerp(1f, x, weight);
                float sx = entry.startX * multiplier, sy = entry.startY * multiplier;
                finite(sx, sy);
                ActionTargets.scale(target, sx, sy);
                return;
            }
            float a = sample(entry.startX, x, weight, done);
            float b = sample(entry.startY, y, weight, done);
            finite(a, b);
            switch (channel) {
                case ZOOM:
                    if (a <= 0f) {
                        throw new ActionExecutions.RejectedSample("Invalid zoom sample.");
                    }
                    ((SceneCamera) target).zoom(a);
                    break;
                case POSITION:
                    ActionTargets.position(target, a, b);
                    break;
                case ROTATION:
                    ActionTargets.rotate(target, a);
                    break;
                case SCALE:
                    ActionTargets.scale(target, a, b);
                    break;
                default:
                    throw new AssertionError(channel);
            }
        }

        private float sample(float start, float value, float weight, boolean done) {
            if (done) {
                return endpoint(start, value);
            }
            // Widen before subtracting opposite finite extremes. Relative changes retain
            // the authored delta instead of subtracting two rounded positions.
            double delta = relative ? value : (double) value - start;
            double result = start + delta * weight;
            return channel == Channel.ALPHA ? (float) Math.max(0d, Math.min(1d, result)) : (float) result;
        }
    }
}
