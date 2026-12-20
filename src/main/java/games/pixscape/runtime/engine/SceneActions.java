package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Interpolation;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.ActionsAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.api.TransformFacade;
import games.pixscape.runtime.component.TintComponent;
import games.pixscape.runtime.component.TransformComponent;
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
                throw new IllegalStateException("Action callback failed.", failure);
            }
        }
    }

    private static final class Tween extends Definition {
        private final Channel channel;
        private final boolean relative;
        private final float x, y;
        private final Interpolation curve;

        Tween(Channel channel, boolean relative, float x, float y, float seconds, Interpolation curve) {
            super(seconds, channel);
            if (!Float.isFinite(x) || !Float.isFinite(y) || curve == null) {
                throw new IllegalArgumentException("Expected finite action parameters and an interpolation.");
            }
            this.channel = channel;
            this.relative = relative;
            this.x = x;
            this.y = y;
            this.curve = curve;
        }

        @Override
        void validate(EntityRef target) {
            switch (channel) {
                case POSITION:
                    PixscapeApiImpl.requireActionPosition(target);
                    if (relative) {
                        endpoint(target.transform().x(), x);
                        endpoint(target.transform().y(), y);
                    }
                    break;
                case ROTATION:
                    PixscapeApiImpl.requireActionRotation(target, endpoint(target.transform().rotationRad(), x));
                    break;
                case SCALE:
                    PixscapeApiImpl.requireActionScale(target, x, y);
                    break;
                case ALPHA:
                    if (!target.sprite().exists()) {
                        throw new IllegalArgumentException("Alpha requires an existing sprite or animation.");
                    }
                    break;
                default:
                    throw new AssertionError(channel);
            }
        }

        private float endpoint(float start, float value) {
            float end = relative ? start + value : value;
            if (!Float.isFinite(end)) {
                throw new IllegalArgumentException("Non-finite action destination.");
            }
            return end;
        }

        private void capture(Execution entry) {
            EntityRef target = entry.target;
            if (channel == Channel.ALPHA) {
                TintComponent tint = target.ecs().world().getMapper(TintComponent.class).get(target.entityId());
                entry.startX = (tint.rgba & 255) / 255f;
                return;
            }
            TransformFacade pose = target.transform();
            if (channel == Channel.POSITION) {
                entry.startX = pose.x();
                entry.startY = pose.y();
            } else if (channel == Channel.ROTATION) {
                entry.startX = pose.rotationRad();
            } else {
                entry.startX = pose.scaleX();
                entry.startY = pose.scaleY();
            }
        }

        @Override
        void apply(Execution entry, float progress, boolean firstStep, boolean done) {
            EntityRef target = entry.target;
            if (firstStep) {
                validate(target);
                capture(entry);
            }
            long token = entry.token;
            float weight;
            try {
                weight = done ? 1f : curve.apply(progress);
            } catch (RuntimeException failure) {
                throw new IllegalArgumentException("Action interpolation failed.", failure);
            }
            // Custom curves can cancel or replace this execution, even reusing its slot.
            if (entry.token != token) {
                return;
            }
            if (!target.exists() || !Float.isFinite(weight)) {
                throw new IllegalArgumentException("Invalid action target or interpolation result.");
            }
            if (channel == Channel.ALPHA) {
                if (!target.sprite().exists()) {
                    throw new IllegalStateException("Sprite capability lost during alpha action.");
                }
            } else if (!target.ecs().world().getMapper(TransformComponent.class).has(target.entityId())) {
                throw new IllegalStateException("Transform lost during action.");
            }

            float a = sample(entry.startX, x, weight, done);
            switch (channel) {
                case POSITION:
                    target.transform().setPosition(a, sample(entry.startY, y, weight, done));
                    break;
                case ROTATION:
                    target.transform().setRotationRad(a);
                    break;
                case SCALE:
                    target.transform().setScale(a, sample(entry.startY, y, weight, done));
                    break;
                case ALPHA:
                    target.sprite().setAlpha(a);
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
