package games.pixscape.runtime.service;

import com.badlogic.gdx.graphics.g2d.TextureAtlas.AtlasRegion;

/**
 * Immutable asset-owned normal UV mapping, independent of color packing and aliasing.
 */
public final class NormalMapBinding {
    private transient NormalMapBinding[] frames;
    public final int textureHandle;
    public final float u0, ux, uy, v0, vx, vy;
    public final float colorWidth, colorHeight;

    /**
     * Diagnostic snapshot deserialization only; does not create or register a GPU resource.
     */
    private NormalMapBinding() {
        textureHandle = 0;
        u0 = ux = uy = v0 = vx = vy = colorWidth = colorHeight = 0;
    }

    NormalMapBinding(AtlasRegion color, AtlasRegion normal) {
        this(color.rotate ? color.getRegionHeight() : color.getRegionWidth(),
                color.rotate ? color.getRegionWidth() : color.getRegionHeight(), color.offsetX, color.offsetY, normal);
    }

    static NormalMapBinding fromFrame(AtlasRegionMetadata color, AtlasRegion normal) {
        if (color == null) {
            // Standalone authoring uses the original untrimmed color image.
            return new NormalMapBinding(normal.originalWidth, normal.originalHeight, 0, 0, normal);
        }
        return new NormalMapBinding(color.rotate ? color.pixelHeight() : color.pixelWidth(),
                color.rotate ? color.pixelWidth() : color.pixelHeight(), color.offsetX, color.offsetY, normal);
    }

    /** Cold publication only. The existing single normal image must match a frame's original size. */
    NormalMapBinding prepareFrames(AtlasAssetBinding colors, AtlasRegion classic, AtlasRegionMetadata nativeNormal) {
        if (colors != null && colors.regionCount() > 1) {
            AtlasRegionMetadata first = colors.metadata();
            frames = new NormalMapBinding[colors.regionCount()];
            for (int i = 1; i < frames.length; i++) {
                AtlasRegionMetadata frame = colors.frameAt(i);
                if (frame.originalWidth == first.originalWidth && frame.originalHeight == first.originalHeight) {
                    frames[i] = classic != null ? fromFrame(frame, classic) : nativeFrame(frame, nativeNormal);
                }
            }
        }
        return this;
    }

    /** O(1). Incompatible frame sizes have no registered normal. */
    public NormalMapBinding forFrame(int index) {
        if (frames == null || index <= 0) {
            return this;
        }
        return index < frames.length ? frames[index] : null;
    }

    private NormalMapBinding(float cw, float ch, float offsetX, float offsetY, AtlasRegion normal) {
        this(cw, ch, offsetX, offsetY, TextureRegistry.handleOf(normal.getTexture()), normal.offsetX, normal.offsetY,
                normal.getRegionWidth(), normal.getRegionHeight(), normal.rotate,
                normal.getU(), normal.getV(), normal.getU2(), normal.getV2());
    }

    static NormalMapBinding nativeFrame(AtlasRegionMetadata color, AtlasRegionMetadata normal) {
        return new NormalMapBinding(color.rotate ? color.pixelHeight() : color.pixelWidth(),
                color.rotate ? color.pixelWidth() : color.pixelHeight(), color.offsetX, color.offsetY,
                normal.page.handle, normal.offsetX, normal.offsetY, normal.pixelWidth(), normal.pixelHeight(),
                normal.rotate, normal.u1(), normal.v1(), normal.u2(), normal.v2());
    }

    private NormalMapBinding(float cw, float ch, float offsetX, float offsetY, int handle, float nx, float ny,
                             int width, int height, boolean rotated, float u, float v, float u2, float v2) {
        textureHandle = handle;
        colorWidth = cw;
        colorHeight = ch;
        float nw = rotated ? height : width;
        float nh = rotated ? width : height;
        float x = (offsetX - nx) / nw;
        float y = (offsetY - ny) / nh;
        float sx = cw / nw, sy = ch / nh;
        float du = u2 - u, dv = v2 - v;
        if (rotated) {
            u0 = u + y * du;
            ux = 0;
            uy = sy * du;
            v0 = v + x * dv;
            vx = sx * dv;
            vy = 0;
        } else {
            u0 = u + x * du;
            ux = sx * du;
            uy = 0;
            v0 = v2 - y * dv;
            vx = 0;
            vy = -sy * dv;
        }
    }
}
