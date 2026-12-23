package games.pixscape.runtime.service;

import com.badlogic.gdx.files.FileHandle;

/** Immutable snapshot of one frame. No parser, texture or atlas is retained. */
public final class AtlasRegionMetadata {
    /** Object identity distinguishes pages within and across publications. */
    public static final class Page {
        final AtlasAssetIndex.Publication publication;
        final int handle;
        public final String source;
        // Resolved at publication. Detached on retirement, even for custom handles.
        FileHandle file;
        public final int width;
        public final int height;
        private final int layer;

        Page(AtlasAssetIndex.Publication publication, String source, int width, int height, int layer, int handle) {
            this.publication = publication;
            this.source = source;
            this.width = width;
            this.height = height;
            this.layer = layer;
            this.handle = handle;
        }

        /** First encounter order in this publication, with layer zero reserved for white. */
        public int layer() {
            publication.requireCurrent();
            return layer;
        }
    }

    public final Page page;
    public final int ordinal;
    public final int index;
    public final int x;
    public final int y;
    public final int packedWidth;
    public final int packedHeight;
    public final int originalWidth;
    public final int originalHeight;
    public final float offsetX;
    public final float offsetY;
    public final boolean rotate;
    public final int degrees;
    // Assigned once during catalogue construction. Zero for exact-only images.
    int groupId;
    private final String regionName;
    private final float u1;
    private final float v1;
    private final float u2;
    private final float v2;
    private final int pixelWidth;
    private final int pixelHeight;

    AtlasRegionMetadata(Page page, String name, int ordinal, int index, int x, int y,
                        int packedWidth, int packedHeight, int originalWidth, int originalHeight,
                        float offsetX, float offsetY, boolean rotate, int degrees,
                        float u1, float v1, float u2, float v2, int width, int height) {
        this.page = page;
        this.regionName = name;
        this.ordinal = ordinal;
        this.index = index;
        this.x = x;
        this.y = y;
        this.packedWidth = packedWidth;
        this.packedHeight = packedHeight;
        this.originalWidth = originalWidth;
        this.originalHeight = originalHeight;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.rotate = rotate;
        this.degrees = degrees;
        this.u1 = u1;
        this.v1 = v1;
        this.u2 = u2;
        this.v2 = v2;
        this.pixelWidth = width;
        this.pixelHeight = height;
    }

    // Package-local standalone bindings used by Runtime and Studio service doubles.
    AtlasRegionMetadata(String name, float u1, float v1, float u2, float v2, int handle, int width, int height) {
        this(new Page(new AtlasAssetIndex.Publication(false), null, width, height, 1, handle),
                name, 0, -1, 0, 0, width, height, width, height, 0, 0, false, 0,
                u1, v1, u2, v2, width, height);
    }

    public boolean isCurrent() {
        return page.publication.current;
    }

    public String regionName() {
        return regionName;
    }

    public float u1() {
        return u1;
    }

    public float v1() {
        return v1;
    }

    public float u2() {
        return u2;
    }

    public float v2() {
        return v2;
    }

    public boolean flipX() {
        return u1 > u2;
    }

    public boolean flipY() {
        return v1 > v2;
    }

    /** Stable internal render handle, independent of classic page lookup. CPU-only slots cannot escape. */
    public int textureHandle() {
        page.publication.requireCurrent();
        if (page.publication.logical && !page.publication.uploaded) {
            throw new IllegalStateException("Descriptor page has no classic texture: " + regionName);
        }
        return page.handle;
    }

    /** Useful extent in source axes, before the atlas quarter turn. */
    public int sourceWidth() {
        return rotate ? pixelHeight : pixelWidth;
    }

    public int sourceHeight() {
        return rotate ? pixelWidth : pixelHeight;
    }

    public boolean sourceFlipX() {
        return rotate ? flipY() : flipX();
    }

    public boolean sourceFlipY() {
        return rotate ? flipX() : flipY();
    }

    public int pixelWidth() {
        return pixelWidth;
    }

    public int pixelHeight() {
        return pixelHeight;
    }
}
