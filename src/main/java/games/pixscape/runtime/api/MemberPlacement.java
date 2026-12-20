package games.pixscape.runtime.api;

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
}
