package games.pixscape.runtime.api;

import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Affine2;

/**
 * Caller-owned snapshot, completely overwritten on success. Positions, dimensions,
 * offsets and radii are Pixscape pixels. Rotations are radians and scales are signed ratios.
 * The snapshot and its matrix can be edited without affecting the prepared definition.
 */
public final class MemberPlacement {
    public enum Footprint {
        NONE, OWN, INHERITED
    }

    /** Unscaled authored image dimensions (zero when absent) and local pivot. */
    public float width, height, originX, originY;
    /** Initial resolved world pose, before any Physics step. */
    public float x, y, rotationRad, scaleX, scaleY;
    /**
     * Same local-to-world frame as TransformFacade.localToWorld. For ordinary visuals,
     * subtract the image pivot before applying it. A hierarchy parent's frame already
     * includes its pivot.
     */
    public final Affine2 frame = new Affine2();

    /** Nearest authored footprint. All following fields are zero for NONE. */
    public Footprint footprint = Footprint.NONE;
    /** Resolved world pose of the footprint owner at the requested size. */
    public float ownerX, ownerY, ownerRotationRad;
    /**
     * Unscaled owner-local offsets and radius. Spatial rotates offsets about the owner
     * position and does not multiply these lengths by hierarchy scales or size.
     */
    public float footprintOffsetX, footprintOffsetY, footprintRadius;

    /**
     * Writes the OWN or INHERITED center in prepared placement pixels. The owner
     * pose already includes placement size. Pass that size to resize local lengths
     * once, or 1 for the original footprint. NONE leaves out unchanged.
     */
    public boolean footprintCenter(float size, Vector2 out) {
        if (out == null || !Float.isFinite(size) || size <= 0f) {
            throw new IllegalArgumentException("Expected a positive size and an output vector");
        }
        if (footprint == Footprint.NONE) {
            return false;
        }
        float dx = footprintOffsetX * size, dy = footprintOffsetY * size;
        float c = (float) Math.cos(ownerRotationRad), s = (float) Math.sin(ownerRotationRad);
        out.set(ownerX + dx * c - dy * s, ownerY + dx * s + dy * c);
        return true;
    }
}
