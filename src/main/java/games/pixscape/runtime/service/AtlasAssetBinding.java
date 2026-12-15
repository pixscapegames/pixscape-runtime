package games.pixscape.runtime.service;

import com.badlogic.gdx.graphics.g2d.TextureAtlas.AtlasRegion;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Array;
import games.pixscape.runtime.api.AssetRegionRef;

/** One indexed asset. Frame and view resolution are allocation-free by ordinal. */
public final class AtlasAssetBinding {
    private final int assetId;
    private final String regionGroup;
    private final String name;
    private final View[] frames;
    // Temporary classic bridge. Absent for descriptors and detached on retirement.
    private AtlasRegion[] classic;

    AtlasAssetBinding(int assetId, String regionGroup, AtlasRegionMetadata[] metadata, AtlasRegion[] classic) {
        this.assetId = assetId;
        this.regionGroup = regionGroup;
        this.name = AtlasAssetIndex.logicalName(regionGroup);
        this.classic = classic;
        this.frames = new View[metadata.length];
        for (int i = 0; i < metadata.length; i++) {
            metadata[i].groupId = assetId;
            frames[i] = new View(metadata[i]);
        }
    }

    // Package-local standalone bindings for Runtime and Studio service doubles.
    AtlasAssetBinding(int id, String group, AtlasRegion first, Array<AtlasRegion> regions, AtlasRegionMetadata metadata) {
        this(id, group, standalone(regions, metadata), regions.toArray(AtlasRegion.class));
    }

    private static AtlasRegionMetadata[] standalone(Array<AtlasRegion> regions, AtlasRegionMetadata first) {
        AtlasRegionMetadata[] frames = new AtlasRegionMetadata[Math.max(1, regions.size)];
        frames[0] = first;
        for (int i = 1; i < regions.size; i++) {
            frames[i] = AtlasAssetIndexBuilder.snapshot(first.page, regions.get(i), i);
        }
        return frames;
    }

    void detach() {
        classic = null;
    }

    public int assetId() {
        return assetId;
    }

    public String regionGroup() {
        return regionGroup;
    }

    public String name() {
        return name;
    }

    public AtlasRegion firstRegion() {
        return regionAt(0);
    }

    public int regionCount() {
        return frames.length;
    }

    /** Borrowed classic object for explicitly texture-backed consumers. */
    public AtlasRegion regionAt(int ordinal) {
        frameAt(ordinal).page.publication.requireCurrent();
        if (classic == null || ordinal >= classic.length) {
            throw new IllegalStateException("No classic region for " + regionGroup);
        }
        return classic[ordinal];
    }

    public AtlasRegionMetadata metadata() {
        return frames[0].frame;
    }

    public AtlasRegionMetadata frameAt(int ordinal) {
        return view(ordinal).frame;
    }

    public AssetRegionRef reference(int ordinal) {
        return view(ordinal);
    }

    private View view(int ordinal) {
        if (ordinal < 0 || ordinal >= frames.length) {
            throw new IllegalArgumentException("Invalid frame ordinal " + ordinal + " for "
                    + regionGroup + " (" + frames.length + " frames)");
        }
        return frames[ordinal];
    }

    static AtlasRegionMetadata resolveFrame(AtlasRuntimeService atlas, String tag, AssetRegionRef image) {
        if (!(image instanceof View)) {
            throw new IllegalArgumentException("Expected a published asset region");
        }
        View view = (View) image;
        AtlasAssetBinding binding = atlas.resolveBinding(view.assetId(), tag);
        if (binding == null || view.frame.ordinal >= binding.frames.length
                || binding.frames[view.frame.ordinal] != view || !view.frame.isCurrent()) {
            throw new IllegalArgumentException("Foreign or retired asset region " + view.assetId());
        }
        return view.frame;
    }

    private final class View implements AssetRegionRef {
        final AtlasRegionMetadata frame;

        View(AtlasRegionMetadata frame) {
            this.frame = frame;
        }

        @Override
        public int assetId() {
            return assetId;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public int frameIndex() {
            return frame.ordinal;
        }

        @Override
        public int declaredIndex() {
            return frame.index;
        }

        @Override
        public int frameCount() {
            return frames.length;
        }

        @Override
        public boolean isCurrent() {
            return frame.isCurrent();
        }

        @Override
        public TextureRegion region() {
            return new TextureRegion(regionAt(frame.ordinal));
        }

        @Override
        public float width() {
            return frame.pixelWidth();
        }

        @Override
        public float height() {
            return frame.pixelHeight();
        }

        @Override
        public float u1() {
            return frame.u1();
        }

        @Override
        public float v1() {
            return frame.v1();
        }

        @Override
        public float u2() {
            return frame.u2();
        }

        @Override
        public float v2() {
            return frame.v2();
        }
    }
}
