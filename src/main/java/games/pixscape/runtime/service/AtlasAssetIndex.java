package games.pixscape.runtime.service;

import com.badlogic.gdx.Application.ApplicationType;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.TextureAtlasData;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.ObjectMap;
import games.pixscape.runtime.service.AtlasRegionMetadata.Page;

import java.util.Locale;

/** One catalogue per publication. Use on the Runtime thread, including disposal. */
public final class AtlasAssetIndex implements Disposable {
    // A token has no back-reference to the owner, index, GPU resources or parser.
    static final class Publication {
        final boolean logical;
        boolean current = true;
        boolean uploaded;

        Publication(boolean logical) {
            this.logical = logical;
        }

        void requireCurrent() {
            if (!current) {
                throw new IllegalStateException("Retired atlas publication");
            }
        }
    }

    private final Publication publication;
    private final IntMap<AtlasAssetBinding> byAssetId;
    private final ObjectMap<NameKey, AtlasAssetBinding> byName;
    private final ObjectMap<String, AtlasRegionMetadata> exact;
    private final NameKey probe = new NameKey();
    private final Page[] pages;
    final IntMap<NormalMapBinding> normals = new IntMap<>();

    Page page(int index) {
        publication.requireCurrent();
        return pages[index];
    }

    boolean nativePages() {
        return publication.logical && publication.uploaded;
    }
    private final AtlasRegionMetadata[] unindexed;
    private final int buildRegionVisits;

    AtlasAssetIndex(Publication publication, Page[] pages, AtlasRegionMetadata[] unindexed,
                    AtlasAssetBinding[] ordered, ObjectMap<String, AtlasRegionMetadata> exact, int visits) {
        this.exact = exact;
        this.publication = publication;
        this.pages = pages;
        this.unindexed = unindexed;
        buildRegionVisits = visits;
        byAssetId = new IntMap<>(ordered.length);
        byName = new ObjectMap<>(ordered.length);
        for (AtlasAssetBinding binding : ordered) {
            byAssetId.put(binding.assetId(), binding);
            NameKey key = new NameKey();
            key.set(binding.name(), 0, binding.name().length());
            if (!byName.containsKey(key)) {
                byName.put(key, binding);
            }
        }
    }

    /**
     * Builds an independent CPU catalogue from parsed data without reading images.
     * The caller must dispose the catalogue at retirement, including abandoned candidates.
     */
    public static AtlasAssetIndex fromDescriptor(String tag, TextureAtlasData data) {
        return AtlasAssetIndexBuilder.fromDescriptor(tag, data);
    }

    /** Case-sensitive particle image names use the first occurrence in atlas order. */
    AtlasRegionMetadata image(String name) {
        publication.requireCurrent();
        return exact.get(name);
    }

    /** Average O(1), including misses. */
    public AtlasAssetBinding get(int assetId) {
        publication.requireCurrent();
        return byAssetId.get(assetId);
    }

    /** O(name length) normalization and average O(1) lookup, including misses. */
    public AtlasAssetBinding getByName(String name) {
        publication.requireCurrent();
        if (name == null) {
            return null;
        }
        int start = 0;
        int end = name.length();
        while (start < end && name.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && name.charAt(end - 1) <= ' ') {
            end--;
        }
        if (start == end) {
            return null;
        }
        start = basenameStart(name, start, end);
        probe.set(name, start, basenameEnd(name, start, end));
        AtlasAssetBinding result = byName.get(probe);
        probe.text = null;
        return result;
    }

    static String logicalName(String group) {
        int end = group.lastIndexOf("__a");
        if (end < 0) {
            end = group.length();
        }
        int start = basenameStart(group, 0, end);
        return group.substring(start, basenameEnd(group, start, end));
    }

    private static int basenameStart(String text, int start, int end) {
        for (int i = end - 1; i >= start; i--) {
            char c = text.charAt(i);
            if (c == '/' || c == '\\') {
                return i + 1 == end ? start : i + 1;
            }
        }
        return start;
    }

    private static int basenameEnd(String text, int start, int end) {
        int dot = text.lastIndexOf('.', end - 1);
        return dot > start ? dot : end;
    }

    // One reusable query and immutable stored keys avoid substrings and lowercase copies
    // for ordinary names. Preserve GWT's length + whole-string case rule for Unicode.
    private static final class NameKey {
        String text;
        int start;
        int length;
        int hash;
        int webLength;

        void set(String value, int from, int to) {
            boolean web = Gdx.app != null && Gdx.app.getType() == ApplicationType.WebGL;
            webLength = web ? to - from : 0;
            text = value;
            start = from;
            length = to - from;
            for (int i = from; i < to; i++) {
                char c = value.charAt(i);
                if (web && c > 127) {
                    text = value.substring(from, to).toLowerCase(Locale.ROOT);
                    start = 0;
                    length = text.length();
                    break;
                }
                if (!web && Character.isHighSurrogate(c) && i + 1 < to
                        && Character.isLowSurrogate(value.charAt(i + 1))) {
                    // Fold only the surrogate pairs as strings. Whole-string uppercasing
                    // would incorrectly expand adjacent BMP letters such as sharp S.
                    StringBuilder normalized = new StringBuilder(length);
                    for (int k = from; k < to; k++) {
                        char unit = value.charAt(k);
                        if (Character.isHighSurrogate(unit) && k + 1 < to
                                && Character.isLowSurrogate(value.charAt(k + 1))) {
                            normalized.append(value.substring(k, k + 2).toUpperCase(Locale.ROOT)
                                    .toLowerCase(Locale.ROOT));
                            k++;
                        } else {
                            normalized.append(unit);
                        }
                    }
                    text = normalized.toString();
                    start = 0;
                    length = text.length();
                    break;
                }
            }
            hash = webLength;
            for (int i = 0; i < length; i++) {
                hash = 31 * hash + folded(i);
            }
        }

        private char folded(int i) {
            char c = text.charAt(start + i);
            if (webLength != 0) {
                return c >= 'A' && c <= 'Z' ? (char) (c + 32) : c;
            }
            return Character.toLowerCase(Character.toUpperCase(c));
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof NameKey)) {
                return false;
            }
            NameKey key = (NameKey) other;
            if (length != key.length || webLength != key.webLength || hash != key.hash) {
                return false;
            }
            for (int i = 0; i < length; i++) {
                if (folded(i) != key.folded(i)) {
                    return false;
                }
            }
            return true;
        }
    }

    public int size() {
        return byAssetId.size;
    }

    public int pageCount() {
        return pages.length;
    }

    public int unindexedCount() {
        return unindexed.length;
    }

    /** Unmarked entries, including the packed white pixel, never enter public asset lookup. */
    public AtlasRegionMetadata unindexedAt(int ordinal) {
        return unindexed[ordinal];
    }

    int buildRegionVisits() {
        return buildRegionVisits;
    }

    /** Attach a color bundle only to the exact page order used to build this catalogue. */
    Publication verifyLayers(com.badlogic.gdx.utils.IntIntMap layers) {
        publication.requireCurrent();
        for (Page page : pages) {
            if (page.handle != TextureRegistry.WHITE_HANDLE && layers.get(page.handle, -1) != page.layer()) {
                throw new IllegalStateException("Atlas layer mismatch for handle " + page.handle);
            }
        }
        return publication;
    }

    boolean owns(AtlasRegionMetadata frame) {
        return publication.current && frame != null && frame.page.publication == publication;
    }

    int pageHandle(AtlasRegionMetadata frame) {
        if (!owns(frame)) {
            throw new IllegalStateException("Foreign or retired atlas frame");
        }
        return frame.page.handle;
    }

    @Override
    public void dispose() {
        if (!publication.current) {
            return;
        }
        publication.current = false;
        for (Page page : pages) {
            page.file = null;
        }
        if (publication.logical) {
            for (Page page : pages) {
                TextureRegistry.retirePage(page.handle);
            }
        } else {
            for (AtlasAssetBinding binding : byAssetId.values()) {
                binding.detach();
            }
        }
    }
}
