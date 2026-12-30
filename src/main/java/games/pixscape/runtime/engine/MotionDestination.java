package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.api.ActionTarget.LayerPoint;
import games.pixscape.runtime.api.ActionTarget.Pose;
import games.pixscape.runtime.api.ActionTarget.Point;
import games.pixscape.runtime.api.CoordinatesAPI;
import games.pixscape.runtime.api.ECSAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.Motion.Anchor;
import games.pixscape.runtime.api.Motion.Space;
import games.pixscape.runtime.api.TransformFacade;
import games.pixscape.runtime.engine.ActionExecutions.Execution;

/** Read-only endpoint. Conversion precedes offsets and never advances the scene. */
final class MotionDestination {
    private MotionDestination() {
    }

    static void validate(Object source, Object mobile, ECSAPI owner, Anchor anchor, Space space) {
        ActionTargets.requireLive(source, owner);
        if (source instanceof EntityRef) {
            EntityRef entity = (EntityRef) source;
            if (anchor == Anchor.FOOTPRINT) {
                if (entity.spatial().resolvedOwner() == null) {
                    throw new IllegalArgumentException("A Spatial anchor requires a footprint.");
                }
            } else {
                ActionTargets.checkTransform(entity);
            }
        } else if (source instanceof Actor) {
            if (anchor == Anchor.FOOTPRINT) {
                throw new IllegalArgumentException("Scene2D actors have no Spatial footprint.");
            }
        } else if (!(anchor == null && source instanceof Pose)
                && (anchor != Anchor.ORIGIN || !(source instanceof Vector2 || source instanceof Point))) {
            throw new IllegalArgumentException("Expected a readable position with the requested anchor.");
        }
        if (space == Space.WORLD && source instanceof Actor && !(mobile instanceof EntityRef || mobile instanceof LayerPoint)) {
            throw new IllegalArgumentException("A world projection needs a destination layer.");
        }
        if (((mobile instanceof EntityRef || mobile instanceof LayerPoint) && space == Space.HUD) || (mobile instanceof Actor && space == Space.WORLD)) {
            throw new IllegalArgumentException("Arc space must match the mobile.");
        }
    }

    static boolean read(Execution entry, Object source, Anchor anchor, float imageX, float imageY,
                        Space space, float angle, float sx, float sy) {
        long token = entry.token;
        Vector2 out = entry.point;
        Object mobile = entry.target;
        CoordinatesAPI coordinates = entry.coordinates;
        boolean hud = mobile instanceof Actor || space == Space.HUD;
        if (source instanceof EntityRef || source instanceof LayerPoint) {
            int from;
            if (source instanceof EntityRef) {
                EntityRef entity = (EntityRef) source;
                readEntity(entity, anchor, imageX, imageY, out);
                from = entity.renderOrder().layerIndex();
            } else {
                LayerPoint point = (LayerPoint) source;
                if (anchor == null) {
                    PixscapeApiImpl.actionImageToWorld((Pose) source, imageX, imageY, angle, sx, sy, out);
                } else {
                    out.set(point.x(), point.y());
                }
                from = point.layer();
            }
            if (entry.token != token) {
                return false;
            }
            MotionAction.checkPoint(out);
            int to = mobile instanceof LayerPoint ? ((LayerPoint) mobile).layer()
                    : mobile instanceof EntityRef ? ((EntityRef) mobile).renderOrder().layerIndex() : from;
            if (entry.token != token) {
                return false;
            }
            try {
                if (hud) {
                    if (!coordinates.worldToHud(from, out.x, out.y, out)) {
                        return false;
                    }
                } else if (from != to) {
                    if (mobile instanceof LayerPoint || source instanceof LayerPoint) {
                        entry.clock.layers().convertPoint(from, to, out);
                    } else if (!coordinates.worldToScreen(from, out.x, out.y, out)
                            || !coordinates.screenToWorld(to, out.x, out.y, out)) {
                        return false;
                    }
                }
            } catch (IllegalArgumentException invalidLayer) {
                throw new ActionExecutions.RejectedSample(invalidLayer);
            }
        } else if (source instanceof Actor) {
            Actor actor = (Actor) source;
            if (anchor == null) {
                out.set(imageX, imageY);
            } else if (anchor == Anchor.ORIGIN) {
                out.set(actor.getOriginX(), actor.getOriginY());
            } else {
                out.set(actor.getWidth() * .5f, anchor == Anchor.CENTER ? actor.getHeight() * .5f : 0f);
            }
            actor.localToStageCoordinates(out);
            if (mobile instanceof EntityRef || mobile instanceof LayerPoint) {
                int layer = mobile instanceof LayerPoint ? ((LayerPoint) mobile).layer()
                        : ((EntityRef) mobile).renderOrder().layerIndex();
                if (entry.token != token) {
                    return false;
                }
                MotionAction.checkPoint(out);
                try {
                    if (!coordinates.hudToWorld(layer, out.x, out.y, out)) {
                        return false;
                    }
                } catch (IllegalArgumentException invalidLayer) {
                    throw new ActionExecutions.RejectedSample(invalidLayer);
                }
            }
        } else {
            out.set(ActionTargets.x(source), ActionTargets.y(source));
            return true;
        }
        if (mobile instanceof Actor) {
            Actor parent = ((Actor) mobile).getParent();
            if (parent != null) {
                parent.stageToLocalCoordinates(out);
            }
        } else if (mobile instanceof EntityRef) {
            EntityRef parent = ((EntityRef) mobile).parent();
            if (parent != null) {
                MotionAction.checkPoint(out);
                parent.transform().worldToLocal(out.x, out.y, out);
            }
        }
        return true;
    }

    static void readEntity(EntityRef entity, Anchor anchor, float imageX, float imageY, Vector2 out) {
        TransformFacade pose = entity.transform();
        if (anchor == null) {
            pose.imageToWorld(imageX, imageY, out);
        } else if (anchor == Anchor.CENTER) {
            pose.center(out);
        } else if (anchor == Anchor.BOTTOM_CENTER) {
            pose.bottomCenter(out);
        } else if (anchor == Anchor.FOOTPRINT) {
            if (!entity.spatial().center(out)) {
                throw new ActionExecutions.RejectedSample("Spatial anchor was lost.");
            }
        } else if (entity.parent() == null) {
            ActionTargets.checkTransform(entity);
            pose.xy(out);
        } else {
            pose.origin(out);
        }
    }
}
