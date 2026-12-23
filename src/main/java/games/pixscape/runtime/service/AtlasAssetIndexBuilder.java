package games.pixscape.runtime.service;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.AtlasRegion;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.TextureAtlasData;
import com.badlogic.gdx.graphics.glutils.FileTextureData;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.ObjectMap;
import com.badlogic.gdx.utils.ObjectSet;
import games.pixscape.runtime.particle.MissingParticleAtlasRegionException;
import com.badlogic.gdx.utils.IntSet;
import games.pixscape.runtime.service.AtlasRegionMetadata.Page;

import java.util.Comparator;
import java.util.IdentityHashMap;

/** Both inputs share page ordering, grouping, validation, publication and indexing. */
final class AtlasAssetIndexBuilder {
    private static final String ASSET_MARKER = "__a";

    private final String tag;
    private final AtlasAssetIndex.Publication publication;
    private final IdentityHashMap<Object, Source> sources = new IdentityHashMap<>();
    private final Array<Source> pages = new Array<>();
    private final IntMap<MutableAssetGroup> groups = new IntMap<>();
    private final Array<MutableAssetGroup> orderedGroups = new Array<>();
    private final Array<Frame> normals = new Array<>();
    private final ObjectMap<String, Source> physical = new ObjectMap<>();
    private final Array<Frame> unindexed = new Array<>();
    private int visits;

    private AtlasAssetIndexBuilder(String tag, boolean logical) {
        if (tag == null || isBlank(tag)) {
            throw new IllegalArgumentException("Atlas tag must not be null or blank.");
        }
        this.tag = tag;
        publication = new AtlasAssetIndex.Publication(logical);
    }

    static AtlasAssetIndex build(String tag, TextureAtlas atlas) {
        return build(tag, atlas, null);
    }

    static AtlasAssetIndex build(String tag, TextureAtlas atlas, ObjectSet<String> required) {
        AtlasAssetIndexBuilder builder = new AtlasAssetIndexBuilder(tag, false);
        if (atlas == null) {
            throw new IllegalArgumentException("Atlas '" + tag + "' must not be null.");
        }
        Array<AtlasRegion> regions = atlas.getRegions();
        for (int i = 0; i < regions.size; i++) {
            AtlasRegion r = regions.get(i);
            builder.visits++;
            if (r == null) {
                continue;
            }
            Texture texture = r.getTexture();
            if (texture == null) {
                throw new IllegalStateException("Atlas '" + tag + "' missing texture for " + r.name);
            }
            Source source = builder.sources.get(texture);
            if (source == null) {
                FileHandle handle = null;
                if (texture.getTextureData() instanceof FileTextureData) {
                    FileTextureData file = (FileTextureData) texture.getTextureData();
                    handle = file.getFileHandle();
                }
                source = builder.addPage(texture, texture, handle == null ? null : handle.path(),
                        texture.getWidth(), texture.getHeight());
                source.file = handle;
            }
            if (NormalMapAtlas.isEmbedded(r.name)) continue;
            builder.add(new Frame(source, r, null, r.name, r.index));
            if (required != null && required.size > 0 && r.name != null) {
                required.remove(r.name);
            }
        }
        // Reject incomplete candidates before allocating any registry handles.
        if (required != null && required.size > 0) {
            throw new MissingParticleAtlasRegionException(required.first());
        }
        return builder.finish();
    }

    static AtlasAssetIndex fromDescriptor(String tag, TextureAtlasData data) {
        return fromDescriptor(tag, data, null, false);
    }

    static AtlasAssetIndex fromDescriptor(String tag, TextureAtlasData data, TextureAtlasData separate, boolean useNormals) {
        AtlasAssetIndexBuilder builder = new AtlasAssetIndexBuilder(tag, true);
        builder.readPages(data, false, useNormals);
        if (useNormals && separate != null) {
            builder.readPages(separate, true, true);
        }
        return builder.finish();
    }

    private void readPages(TextureAtlasData data, boolean separate, boolean useNormals) {
        if (data == null) {
            throw new IllegalArgumentException("Missing descriptor for atlas '" + tag + "'");
        }
        for (TextureAtlasData.Region r : data.getRegions()) {
            visits++;
            TextureAtlasData.Page p = r.page;
            if (p == null) {
                throw new IllegalStateException("Atlas '" + tag + "' missing page for " + r.name);
            }
            if (p.useMipMaps || (p.format != null && p.format != com.badlogic.gdx.graphics.Pixmap.Format.RGBA8888
                    && p.format != com.badlogic.gdx.graphics.Pixmap.Format.RGB888)) {
                throw new IllegalStateException("Unsupported world page format for " + p.name
                        + " in " + tag + ". Repack and re-export the scene in Studio.");
            }
            Source source = sources.get(p);
            if (source == null) {
                String path = p.textureFile == null ? p.name : p.textureFile.path();
                source = physical.get(path);
                if (source == null) {
                    source = addPage(p, null, p.name, p.width, p.height);
                    source.file = p.textureFile;
                    physical.put(path, source);
                } else {
                    if (source.width != p.width || source.height != p.height) {
                        throw new IllegalStateException("Conflicting dimensions for page " + path + " in " + tag);
                    }
                    sources.put(p, source);
                }
            }
            int width = r.rotate ? r.height : r.width;
            int height = r.rotate ? r.width : r.height;
            if (width <= 0 || height <= 0 || r.left < 0 || r.top < 0
                    || r.left > source.width - width || r.top > source.height - height) {
                throw new IllegalStateException("Atlas '" + tag + "' invalid bounds for " + r.name
                        + " on " + p.name + " (" + source.width + "x" + source.height + ")");
            }
            boolean embedded = NormalMapAtlas.isEmbedded(r.name);
            if (embedded || separate) {
                if (useNormals) {
                    String name = embedded ? "normal__a" + r.name.substring(NormalMapAtlas.PREFIX.length()) : r.name;
                    normals.add(new Frame(source, null, r, name, r.index));
                }
            } else {
                add(new Frame(source, null, r, r.name, r.index));
            }
        }
    }

    private Source addPage(Object key, Texture texture, String path, float width, float height) {
        if (!(width > 0 && height > 0 && width == (int) width && height == (int) height)
                || width >= Integer.MAX_VALUE || height >= Integer.MAX_VALUE) {
            throw new IllegalStateException("Atlas '" + tag + "' requires explicit page dimensions for "
                    + path + ", got " + width + "x" + height);
        }
        Source source = new Source(texture, path, (int) width, (int) height, pages.size + 1);
        sources.put(key, source);
        pages.add(source);
        return source;
    }

    private void add(Frame frame) {
        int marker = frame.name == null ? -1 : frame.name.lastIndexOf(ASSET_MARKER);
        if (marker < 0) {
            unindexed.add(frame);
            return;
        }
        int id = parseAssetId(tag, frame.name, marker);
        MutableAssetGroup group = groups.get(id);
        if (group == null) {
            group = new MutableAssetGroup(id, frame.name);
            groups.put(id, group);
            orderedGroups.add(group);
        } else if (!group.regionGroup.equals(frame.name)) {
            throw new IllegalStateException("Atlas '" + tag + "' uses asset ID " + id
                    + " for multiple region groups: '" + group.regionGroup + "' and '" + frame.name + "'.");
        }
        group.add(tag, frame);
    }

    private AtlasAssetIndex finish() {
        for (MutableAssetGroup group : orderedGroups) {
            group.validateAndOrder(tag);
        }
        int required = 0;
        for (Source source : pages) {
            if (TextureRegistry.findHandle(source.texture) == TextureRegistry.INVALID_HANDLE) {
                required++;
            }
        }
        TextureRegistry.requireCapacity(tag, required);
        // Preserve first-frame registration order for classic consumers.
        if (!publication.logical) {
            for (MutableAssetGroup group : orderedGroups) {
                TextureRegistry.handleOf(group.regions.first().source.texture);
            }
        }
        Page[] published = new Page[pages.size];
        boolean complete = false;
        try {
            for (int i = 0; i < pages.size; i++) {
                Source s = pages.get(i);
                int handle = publication.logical ? TextureRegistry.acquirePage() : TextureRegistry.handleOf(s.texture);
                s.page = new Page(publication, s.path, s.width, s.height, s.layer, handle);
                s.page.file = s.file;
                published[i] = s.page;
            }
            ObjectMap<String, AtlasRegionMetadata> exact = new ObjectMap<>();
            AtlasAssetBinding[] ordered = new AtlasAssetBinding[orderedGroups.size];
            for (int i = 0; i < ordered.length; i++) {
                MutableAssetGroup group = orderedGroups.get(i);
                AtlasRegionMetadata[] metadata = new AtlasRegionMetadata[group.regions.size];
                AtlasRegion[] classic = publication.logical ? null : new AtlasRegion[metadata.length];
                for (int k = 0; k < metadata.length; k++) {
                    Frame frame = group.regions.get(k);
                    metadata[k] = frame.snapshot(k);
                    if (frame == group.firstSeen) {
                        exact.put(frame.name, metadata[k]);
                    }
                    if (classic != null) {
                        classic[k] = frame.classic;
                    }
                }
                ordered[i] = new AtlasAssetBinding(group.assetId, group.regionGroup, metadata, classic);
            }
            AtlasRegionMetadata[] extras = new AtlasRegionMetadata[unindexed.size];
            for (int i = 0; i < extras.length; i++) {
                extras[i] = unindexed.get(i).snapshot(0);
                String name = extras[i].regionName();
                if (name != null && !exact.containsKey(name)) {
                    exact.put(name, extras[i]);
                }
            }
            AtlasAssetIndex index = new AtlasAssetIndex(publication, published, extras, ordered, exact, visits);
            for (Frame frame : normals) {
                int marker = frame.name == null ? -1 : frame.name.lastIndexOf(ASSET_MARKER);
                if (marker < 0) {
                    throw new IllegalArgumentException("Invalid normal identity " + frame.name + " in " + tag);
                }
                int id = parseAssetId(tag, frame.name, marker);
                AtlasAssetBinding binding = index.get(id);
                if (binding == null || index.normals.containsKey(id)) {
                    throw new IllegalArgumentException("Orphan or duplicate normal for asset " + id + " in " + tag);
                }
                AtlasRegionMetadata color = binding.metadata();
                AtlasRegionMetadata normal = frame.snapshot(0);
                if (color.originalWidth != normal.originalWidth || color.originalHeight != normal.originalHeight) {
                    throw new IllegalArgumentException("Normal/color original dimensions differ for asset " + id + " in " + tag);
                }
                index.normals.put(id, NormalMapBinding.nativeFrame(color, normal).prepareFrames(binding, null, normal));
            }
            complete = true;
            return index;
        } finally {
            if (!complete && publication.logical) {
                publication.current = false;
                for (Page page : published) {
                    if (page != null) {
                        TextureRegistry.retirePage(page.handle);
                    }
                }
            }
        }
    }

    static AtlasRegionMetadata snapshot(Page page, AtlasRegion r, int ordinal) {
        return new AtlasRegionMetadata(page, r.name, ordinal, r.index,
                Math.round(Math.min(r.getU(), r.getU2()) * page.width),
                Math.round(Math.min(r.getV(), r.getV2()) * page.height),
                r.packedWidth, r.packedHeight, r.originalWidth, r.originalHeight, r.offsetX, r.offsetY,
                r.rotate, r.degrees, r.getU(), r.getV(), r.getU2(), r.getV2(), r.getRegionWidth(), r.getRegionHeight());
    }

    private static final class Source {
        final Texture texture;
        final String path;
        final int width, height, layer;
        Page page;
        FileHandle file;

        Source(Texture texture, String path, int width, int height, int layer) {
            this.texture = texture;
            this.path = path;
            this.width = width;
            this.height = height;
            this.layer = layer;
        }
    }

    // Only the cold builder retains input objects.
    private static final class Frame {
        final Source source;
        final AtlasRegion classic;
        final TextureAtlasData.Region data;
        final String name;
        final int index;

        Frame(Source source, AtlasRegion classic, TextureAtlasData.Region data, String name, int index) {
            this.source = source;
            this.classic = classic;
            this.data = data;
            this.name = name;
            this.index = index;
        }

        AtlasRegionMetadata snapshot(int ordinal) {
            Page page = source.page;
            if (classic != null) {
                return AtlasAssetIndexBuilder.snapshot(page, classic, ordinal);
            }
            // Mirror TextureAtlas.load and TextureRegion.setRegion, including float operation order.
            int w = data.rotate ? data.height : data.width;
            int h = data.rotate ? data.width : data.height;
            float dx = 1f / page.width, dy = 1f / page.height;
            float u = data.left * dx, v = data.top * dy;
            float u2 = (data.left + w) * dx, v2 = (data.top + h) * dy;
            if (w == 1 && h == 1) {
                u += .25f / page.width;
                u2 -= .25f / page.width;
                v += .25f / page.height;
                v2 -= .25f / page.height;
            }
            float oy = data.flip ? data.originalHeight - data.offsetY - data.height : data.offsetY;
            return new AtlasRegionMetadata(page, name, ordinal, index, data.left, data.top, w, h,
                    data.originalWidth, data.originalHeight, data.offsetX, oy, data.rotate, data.degrees,
                    u, data.flip ? v2 : v, u2, data.flip ? v : v2, w, h);
        }
    }

    private static final Comparator<Frame> FRAME_ORDER = new Comparator<Frame>() {
        @Override
        public int compare(Frame left, Frame right) {
            return Integer.compare(left.index, right.index);
        }
    };

    private static int parseAssetId(String atlasTag, String regionName, int marker) {
        int suffixStart = marker + ASSET_MARKER.length();
        if (suffixStart == regionName.length()) {
            throw invalidAssetId(atlasTag, regionName, "empty suffix");
        }

        int value = 0;
        for (int i = suffixStart; i < regionName.length(); i++) {
            char c = regionName.charAt(i);
            if (c < '0' || c > '9') {
                throw invalidAssetId(atlasTag, regionName, "non-numeric suffix");
            }
            int digit = c - '0';
            if (value > (Integer.MAX_VALUE - digit) / 10) {
                throw invalidAssetId(atlasTag, regionName, "integer overflow");
            }
            value = value * 10 + digit;
        }
        if (value <= 0) {
            throw invalidAssetId(atlasTag, regionName, "asset ID must be positive");
        }
        return value;
    }

    private static IllegalStateException invalidAssetId(
            String atlasTag,
            String regionName,
            String reason) {
        return new IllegalStateException(
                "Atlas '" + atlasTag + "' has invalid Pixscape asset suffix in region '"
                        + regionName + "': " + reason + ".");
    }

    private static boolean isBlank(String value) {
        if (value.length() == 0) {
            return true;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isWhitespace(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static final class MutableAssetGroup {
        final int assetId;
        final String regionGroup;
        final Array<Frame> regions = new Array<>();
        final IntSet frameIndexes = new IntSet();
        Frame firstSeen;
        int unindexedCount;

        MutableAssetGroup(int assetId, String regionGroup) {
            this.assetId = assetId;
            this.regionGroup = regionGroup;
        }

        void add(String atlasTag, Frame region) {
            if (region.index < -1) {
                throw new IllegalStateException(
                        "Atlas '" + atlasTag + "', asset ID " + assetId
                                + ", group '" + regionGroup
                                + "' has invalid negative frame index " + region.index + ".");
            }
            if (region.index == -1) {
                unindexedCount++;
            } else if (!frameIndexes.add(region.index)) {
                throw new IllegalStateException(
                        "Atlas '" + atlasTag + "', asset ID " + assetId
                                + ", group '" + regionGroup
                                + "' has duplicate frame index " + region.index + ".");
            }
            if (regions.size == 0) {
                firstSeen = region;
            }
            regions.add(region);
        }

        void validateAndOrder(String atlasTag) {
            if (regions.size > 1 && unindexedCount > 0) {
                throw new IllegalStateException(
                        "Atlas '" + atlasTag + "', asset ID " + assetId
                                + ", group '" + regionGroup
                                + "' mixes indexed and unindexed regions or contains "
                                + "multiple unindexed regions.");
            }
            if (regions.size > 1) {
                regions.sort(FRAME_ORDER);
            }
        }
    }
}
