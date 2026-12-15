package games.pixscape.runtime.api;

import games.pixscape.runtime.render.SortKey64;

/**
 * Reusable configuration for {@link RenderAPI#actor}. Set a Spatial layer, a
 * circular footprint and a local representation before registering. The scene
 * copies the values on registration. Distances are in world pixels before parallax.
 * This definition holds no scene, asset or pose and is not thread-safe.
 */
public final class SpatialActorDef {
    private int layer = -1;
    private int z;
    private float radius, dx, dy, altitude, left, bottom, width, height;

    /** Select an existing Spatial actor layer (0 through 511). */
    public SpatialActorDef layer(int value) {
        if (value < 0 || value > 511) {
            throw new IllegalArgumentException("Invalid actor layer " + value);
        }
        layer = value;
        return this;
    }

    /** Set the signed 16-bit ordering hint. Defaults to zero. */
    public SpatialActorDef z(int value) {
        if (value < SortKey64.MIN_Z || value > SortKey64.MAX_Z) {
            throw new IllegalArgumentException("Invalid actor Z " + value);
        }
        z = value;
        return this;
    }

    /** Set the positive radius and the foot offset relative to the local origin. */
    public SpatialActorDef footprint(float radius, float offsetX, float offsetY) {
        if (!(radius > 0) || !Float.isFinite(Math.max(Math.abs(offsetX), Math.abs(offsetY)) + radius)) {
            throw new IllegalArgumentException("Expected a finite footprint with positive radius");
        }
        this.radius = radius;
        dx = offsetX;
        dy = offsetY;
        return this;
    }

    /** Set the absolute foot altitude, independent of world Y. Defaults to zero. */
    public SpatialActorDef altitude(float value) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("Expected finite actor altitude");
        }
        altitude = value;
        return this;
    }

    /** Set the lower left corner and positive size of the local occlusion rectangle. */
    public SpatialActorDef representation(float left, float bottom, float width, float height) {
        float right = left + width;
        float top = bottom + height;
        if (!(width > 0 && height > 0 && right > left && top > bottom)
                || !Float.isFinite(right) || !Float.isFinite(top)) {
            throw new IllegalArgumentException("Expected a finite, nondegenerate actor representation");
        }
        this.left = left;
        this.bottom = bottom;
        this.width = width;
        this.height = height;
        return this;
    }

    /** Layer index or -1 until configured. */
    public int layer() {
        return layer;
    }

    /** Signed order within the layer. */
    public int z() {
        return z;
    }

    /** Radius, zero until configured. */
    public float radius() {
        return radius;
    }

    /** Local horizontal foot offset. */
    public float footX() {
        return dx;
    }

    /** Local vertical foot offset. */
    public float footY() {
        return dy;
    }

    /** Absolute foot altitude. */
    public float altitude() {
        return altitude;
    }

    /** Left edge of the local rectangle. */
    public float left() {
        return left;
    }

    /** Bottom edge of the local rectangle. */
    public float bottom() {
        return bottom;
    }

    /** Rectangle width, zero until configured. */
    public float width() {
        return width;
    }

    /** Rectangle height, zero until configured. */
    public float height() {
        return height;
    }
}
