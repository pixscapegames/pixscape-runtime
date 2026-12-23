package games.pixscape.runtime.service;

import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.MathUtils;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.hierarchy.WorldTransformState;
import games.pixscape.runtime.spatial.SpatialActorGeometry;

/** Shared allocation-free owner-pose reading for ordering and shadow anchors. */
public final class SpatialActorPose {
    private SpatialActorPose() {
    }

    /** Resolved owner origin in projected pixels, before either footprint or shadow-pivot offsets. */
    public static float originX(int owner, TransformComponent transform, WorldTransformState poses) {
        return poses != null && poses.isResolved(owner) ? poses.x[owner] : transform.x;
    }

    /** Resolved owner origin in projected pixels; altitude is not added to this coordinate. */
    public static float originY(int owner, TransformComponent transform, WorldTransformState poses) {
        return poses != null && poses.isResolved(owner) ? poses.y[owner] : transform.y;
    }

    public static boolean resolve(int owner, TransformComponent transform,
                                  SpatialFootprintComponent footprint, WorldTransformState poses,
                                  SpatialActorGeometry.Footprint out) {
        return resolve(owner, transform, footprint, poses, out, null);
    }

    public static boolean center(int owner, TransformComponent transform, SpatialFootprintComponent footprint,
                                 WorldTransformState poses, Vector2 out) {
        return resolve(owner, transform, footprint, poses, null, out);
    }

    private static boolean resolve(int owner, TransformComponent transform, SpatialFootprintComponent footprint,
                                   WorldTransformState poses, SpatialActorGeometry.Footprint out, Vector2 center) {
        if (transform == null || footprint == null || !Float.isFinite(footprint.radiusPx)
                || footprint.radiusPx <= 0f || !Float.isFinite(footprint.altitude)) {
            return false;
        }
        boolean resolved = poses != null && poses.isResolved(owner);
        float rotation = resolved ? poses.rotationRad[owner] : transform.rotationRad;
        float cos = MathUtils.cos(rotation), sin = MathUtils.sin(rotation);
        float x = originX(owner, transform, poses)
                + footprint.localOffsetXPx * cos - footprint.localOffsetYPx * sin;
        float y = originY(owner, transform, poses)
                + footprint.localOffsetXPx * sin + footprint.localOffsetYPx * cos;
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            return false;
        }
        if (center != null) {
            center.set(x, y);
        }
        if (out != null) {
            out.footX = x;
            out.footY = y;
            out.minX = x - footprint.radiusPx;
            out.maxX = x + footprint.radiusPx;
            out.minY = y - footprint.radiusPx;
            out.maxY = y + footprint.radiusPx;
            out.bottom = out.top = footprint.altitude;
            out.pointOnly = false;
        }
        return true;
    }
}
