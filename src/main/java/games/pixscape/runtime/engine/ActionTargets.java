package games.pixscape.runtime.engine;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import games.pixscape.runtime.api.ActionTarget;
import games.pixscape.runtime.api.ActionTarget.*;
import games.pixscape.runtime.api.ECSAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.component.TintComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.engine.ActionExecutions.Channel;
import games.pixscape.runtime.engine.ActionExecutions.Execution;

/** Direct dispatch keeps identity stable and avoids allocating per-start adapters. */
final class ActionTargets {
    private ActionTargets() {
    }

    static boolean attached(Object target) {
        return target instanceof Actor && ((Actor) target).getParent() != null;
    }

    static boolean alive(Object target, boolean attached) {
        if (target instanceof EntityRef) {
            return ((EntityRef) target).exists();
        }
        return (!attached || attached(target)) && (!(target instanceof ActionTarget) || ((ActionTarget) target).alive());
    }

    static void requireLive(Object target, ECSAPI owner) {
        if (!(target instanceof EntityRef || target instanceof Vector2 || target instanceof Actor
                || target instanceof ActionTarget) || !alive(target, false)
                || (target instanceof SceneCamera && !((SceneCamera) target).belongsTo(owner))
                || (target instanceof EntityRef && ((EntityRef) target).ecs() != owner)) {
            throw new IllegalArgumentException("Expected a live action target from this scene.");
        }
    }

    static void require(Object target, Channel channel, float x, float y) {
        if (target instanceof Actor) {
            return;
        }
        if (target instanceof EntityRef) {
            EntityRef entity = (EntityRef) target;
            switch (channel) {
                case POSITION:
                    PixscapeApiImpl.requireActionPosition(entity);
                    return;
                case ROTATION:
                    PixscapeApiImpl.requireActionRotation(entity, x);
                    return;
                case SCALE:
                    PixscapeApiImpl.requireActionScale(entity, x, y);
                    return;
                case ALPHA:
                    if (!entity.sprite().exists()) {
                        throw new ActionExecutions.RejectedSample("Expected a sprite or animation.");
                    }
                    return;
                case REMOVE:
                    return;
                default:
                    throw new AssertionError(channel);
            }
        }
        if (channel == Channel.POSITION && (target instanceof Vector2 || target instanceof Position)
                || channel == Channel.ROTATION && target instanceof Rotation
                || channel == Channel.SCALE && target instanceof Scale
                || channel == Channel.ALPHA && target instanceof Alpha
                || channel == Channel.REMOVE && target instanceof Removable) {
            return;
        }
        throw new IllegalArgumentException("Missing action capability: " + channel);
    }

    static void checkTransform(Object target) {
        if (target instanceof EntityRef) {
            EntityRef entity = (EntityRef) target;
            if (!entity.ecs().world().getMapper(TransformComponent.class).has(entity.entityId())) {
                throw new ActionExecutions.RejectedSample("Transform lost during action.");
            }
        }
    }

    static void requirePoint(Object target) {
        if (!(target instanceof EntityRef || target instanceof Actor || target instanceof Point || target instanceof Vector2)) {
            throw new IllegalArgumentException("Expected a readable position.");
        }
    }

    static float x(Object target) {
        if (target instanceof EntityRef) {
            return ((EntityRef) target).transform().x();
        }
        if (target instanceof Actor) {
            return ((Actor) target).getX();
        }
        return target instanceof Vector2 ? ((Vector2) target).x : ((Point) target).x();
    }

    static float y(Object target) {
        if (target instanceof EntityRef) {
            return ((EntityRef) target).transform().y();
        }
        if (target instanceof Actor) {
            return ((Actor) target).getY();
        }
        return target instanceof Vector2 ? ((Vector2) target).y : ((Point) target).y();
    }

    static void applyPose(EntityRef entity, boolean move, float x, float y, boolean rotate, float angle,
                          boolean resize, float sx, float sy) {
        // Entity facade writes have no callbacks. Check the rigid pose first, then let setScale
        // run its hierarchy check once, before its own write. It cannot change pose authority.
        if (rotate) {
            PixscapeApiImpl.requireActionRotation(entity, angle);
        } else if (move) {
            PixscapeApiImpl.requireActionPosition(entity);
        } else if (resize) {
            checkTransform(entity);
        }
        if (resize) {
            entity.transform().setScale(sx, sy);
        }
        if (move && rotate) {
            entity.transform().setPose(x, y, angle);
        } else if (move) {
            entity.transform().setPosition(x, y);
        } else if (rotate) {
            entity.transform().setRotationRad(angle);
        }
    }

    static void position(Object target, float x, float y) {
        if (target instanceof EntityRef) {
            ((EntityRef) target).transform().setPosition(x, y);
        } else if (target instanceof Actor) {
            ((Actor) target).setPosition(x, y);
        } else if (target instanceof Vector2) {
            ((Vector2) target).set(x, y);
        } else {
            ((Position) target).setPosition(x, y);
        }
    }

    static float rotation(Object target) {
        if (target instanceof EntityRef) {
            return ((EntityRef) target).transform().rotationRad();
        }
        return target instanceof Actor ? ((Actor) target).getRotation() * MathUtils.degreesToRadians
                : ((Rotation) target).rotationRad();
    }

    static void checkRotation(Object target, float angle) {
        boolean degrees = target instanceof Actor || target instanceof PixscapeApiImpl.Emission;
        if (!Float.isFinite(degrees ? angle * MathUtils.radiansToDegrees : angle)) {
            throw new ActionExecutions.RejectedSample("Invalid action rotation.");
        }
    }

    static void rotate(Object target, float angle) {
        checkRotation(target, angle);
        if (target instanceof EntityRef) {
            ((EntityRef) target).transform().setRotationRad(angle);
        } else if (target instanceof Actor) {
            ((Actor) target).setRotation(angle * MathUtils.radiansToDegrees);
        } else {
            ((Rotation) target).setRotationRad(angle);
        }
    }

    static float scaleX(Object target) {
        if (target instanceof EntityRef) {
            return ((EntityRef) target).transform().scaleX();
        }
        return target instanceof Actor ? ((Actor) target).getScaleX() : ((Scale) target).scaleX();
    }

    static float scaleY(Object target) {
        if (target instanceof EntityRef) {
            return ((EntityRef) target).transform().scaleY();
        }
        return target instanceof Actor ? ((Actor) target).getScaleY() : ((Scale) target).scaleY();
    }

    static void scale(Object target, float x, float y) {
        if (target instanceof EntityRef) {
            ((EntityRef) target).transform().setScale(x, y);
        } else if (target instanceof Actor) {
            ((Actor) target).setScale(x, y);
        } else {
            ((Scale) target).setScale(x, y);
        }
    }

    static void captureColor(Execution entry, boolean rgb) {
        Object target = entry.target;
        if (target instanceof EntityRef) {
            EntityRef entity = (EntityRef) target;
            int bits = entity.ecs().world().getMapper(TintComponent.class).get(entity.entityId()).rgba;
            entry.startX = (bits & 255) / 255f;
            entry.startY = (bits >>> 24) / 255f;
            entry.startZ = ((bits >>> 16) & 255) / 255f;
            entry.startW = ((bits >>> 8) & 255) / 255f;
        } else if (target instanceof Actor) {
            Color color = ((Actor) target).getColor();
            entry.startX = color.a;
            entry.startY = color.r;
            entry.startZ = color.g;
            entry.startW = color.b;
        } else {
            entry.startX = ((Alpha) target).alpha();
            if (rgb) {
                Tint tint = (Tint) target;
                entry.startY = tint.red();
                entry.startZ = tint.green();
                entry.startW = tint.blue();
            }
        }
    }

    static void alpha(Object target, float a) {
        if (target instanceof EntityRef) {
            ((EntityRef) target).sprite().setAlpha(a);
        } else if (target instanceof Actor) {
            ((Actor) target).getColor().a = a;
        } else {
            ((Alpha) target).setAlpha(a);
        }
    }

    static void tint(Object target, float r, float g, float b, float a) {
        if (target instanceof EntityRef) {
            ((EntityRef) target).sprite().setTint(r, g, b, a);
        } else if (target instanceof Actor) {
            ((Actor) target).setColor(r, g, b, a);
        } else {
            ((Tint) target).setTint(r, g, b, a);
        }
    }

    static void remove(Object target) {
        if (target instanceof EntityRef) {
            ((EntityRef) target).remove();
        } else if (target instanceof Actor) {
            ((Actor) target).remove();
        } else {
            ((Removable) target).remove();
        }
    }
}
