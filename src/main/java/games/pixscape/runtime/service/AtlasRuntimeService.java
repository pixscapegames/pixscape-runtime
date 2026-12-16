package games.pixscape.runtime.service;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Pixmap.Format;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureArray;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.AtlasRegion;
import com.badlogic.gdx.utils.*;
import games.pixscape.runtime.configuration.AtlasFilter;
import games.pixscape.runtime.render.InternalTextures;
import games.pixscape.runtime.render.batch.GLCaps;

import java.util.IdentityHashMap;

/**
 * {@code SUPPORTED_EXPERT} scene-atlas publication, indexed lookup, and texture-array service.
 *
 * <p>Published atlas bindings are engine/scene derived state and all successful and failed asset
 * lookups are indexed. Returned atlases, bindings, metadata, textures, and bundles are borrowed;
 * do not dispose them and reacquire them after atlas publication or scene/Runtime rebuilds.</p>
 *
 * <p>{@link #load(String, FileHandle)} creates and owns its atlas. {@link #loadBorrowed(String,
 * TextureAtlas)} retains caller ownership, so the caller must keep that atlas alive until unload.
 * Loading, rebuilding, and disposal are GL/lifecycle operations and must run at an explicit safe
 * point on the LibGDX GL thread, never from render submission or asset lookup.</p>
 */
public class AtlasRuntimeService {

    private static boolean isBlank(String s) {
        if (s == null || s.length() == 0) return true;

        for (int i = 0; i < s.length(); i++) {
            if (!Character.isWhitespace(s.charAt(i))) {
                return false;
            }
        }

        return true;
    }

    private static final int ATLAS_SIZE = 2048;

    public static int fixedLayerSize() {
        return ATLAS_SIZE;
    }

    protected final ObjectMap<String, TextureAtlas> atlases = new ObjectMap<>();
    protected final ObjectMap<String, TextureArrayBundle> bundles = new ObjectMap<>();
    private final ObjectMap<String, NormalMapAtlas> normalAtlases = new ObjectMap<>();
    private final ObjectMap<String, AtlasAssetIndex> indexesByTag = new ObjectMap<>();
    private final ObjectIntMap<String> publicationRevisions = new ObjectIntMap<>();
    private final ObjectSet<String> pendingPublications = new ObjectSet<>();
    private final ObjectSet<String> ownedAtlasTags = new ObjectSet<>();
    private int nextPublicationRevision;
    private static final boolean DEBUG_BUNDLE_LIFECYCLE = false;

    /** Internal, Runtime-thread preflight for effects surviving a repack. */
    public interface ParticleImageGuard {
        void collectImageNames(String tag, ObjectSet<String> required);

        /** Apply only dependencies already validated by the candidate index. */
        default void published(String tag) {
        }
    }

    private final Array<ParticleImageGuard> particleGuards = new Array<>();

    public void addParticleImageGuard(ParticleImageGuard guard) {
        particleGuards.add(guard);
    }

    public void removeParticleImageGuard(ParticleImageGuard guard) {
        particleGuards.removeValue(guard, true);
    }

    private AtlasAssetIndex candidateIndex(String tag, TextureAtlas atlas) {
        ObjectSet<String> required = new ObjectSet<>();
        for (int i = 0; i < particleGuards.size; i++) {
            particleGuards.get(i).collectImageNames(tag, required);
        }
        return AtlasAssetIndexBuilder.build(tag, atlas, required);
    }

    protected boolean allowsNormalPreview() {
        return false;
    }

    public AtlasRuntimeService() {
    }

    private AtlasFilter.Pair sceneFilter = AtlasFilter.Pair.LINEAR_LINEAR;

    /** GL thread, outside submission. Applies to every live scene in this service. */
    public void setSceneFilters(AtlasFilter.Pair filter) {
        if (filter == null) {
            throw new IllegalArgumentException("Scene filter pair is required.");
        }
        if (filter == sceneFilter) {
            return;
        }
        sceneFilter = filter;
        for (TextureAtlas atlas : atlases.values()) {
            filterPages(atlas);
        }
        for (NormalMapAtlas normals : normalAtlases.values()) {
            normals.applyFilter(filter);
        }
        for (TextureArrayBundle bundle : bundles.values()) {
            filter.apply(bundle.textureArray);
        }
    }

    public AtlasFilter.Pair sceneFilters() {
        return sceneFilter;
    }

    private void filterPages(TextureAtlas atlas) {
        for (Texture page : getPageTextures(atlas)) {
            sceneFilter.apply(page);
        }
    }

    private NativeArrayUpload pendingUpload;

    /** Engine loading step. Returns one only after the complete world publication is installed. */
    public float advanceNative(String tag, TextureAtlas.TextureAtlasData colors, TextureAtlas.TextureAtlasData normals,
                               games.pixscape.runtime.tiled.profile.RuntimeTilesetProfiles profiles) {
        if (pendingUpload == null) {
            if (hasCatalogue(tag)) {
                throw new IllegalStateException("Retire the scene before loading " + tag);
            }
            AtlasAssetIndex candidate = AtlasAssetIndexBuilder.fromDescriptor(tag, colors, normals, profiles != null);
            try {
                if (profiles != null) {
                    NormalMapAtlas.validateDeclarations(tag, candidate, profiles);
                }
                ObjectSet<String> required = new ObjectSet<>();
                for (ParticleImageGuard guard : particleGuards) {
                    guard.collectImageNames(tag, required);
                }
                for (String name : required) {
                    if (candidate.image(name) == null) {
                        throw new games.pixscape.runtime.particle.MissingParticleAtlasRegionException(name);
                    }
                }
                pendingUpload = new NativeArrayUpload(tag, candidate);
            } catch (RuntimeException failure) {
                candidate.dispose();
                throw failure;
            }
        }
        NativeArrayUpload upload = pendingUpload;
        if (!upload.tag.equals(tag)) {
            throw new IllegalStateException("Another atlas is loading: " + upload.tag);
        }
        try {
            if (!upload.advance(sceneFilter)) {
                return upload.progress();
            }
            TextureArrayBundle bundle = upload.finish();
            bundles.put(tag, bundle);
            replaceIndex(tag, upload.index);
            publicationRevisions.put(tag, nextPublicationRevision());
            pendingPublications.remove(tag);
            pendingUpload = null;
            upload.dispose();
            return 1f;
        } catch (RuntimeException failure) {
            unload(tag);
            throw failure;
        }
    }

    private void abandonUpload() {
        pendingUpload.dispose();
        pendingUpload.index.dispose();
        pendingUpload = null;
    }

    // ---------------- load/unload ----------------

    public void load(String tag, FileHandle atlasFile) {
        load(tag, atlasFile, true);
    }

    public void load(String tag, FileHandle atlasFile, boolean useNormalMaps) {
        TextureAtlas atlas = new TextureAtlas(atlasFile);
        NormalMapAtlas normals = null;
        try {
            FileHandle normalFile = atlasFile.sibling(tag + NormalMapAtlas.SUFFIX + ".atlas");
            if (useNormalMaps) {
                if (allowsNormalPreview() && normalFile.exists()) normals = new NormalMapAtlas(tag, normalFile, atlas);
                else normals = NormalMapAtlas.embedded(tag, atlas);
                if (normals == null && normalFile.exists()) normals = new NormalMapAtlas(tag, normalFile, atlas);
            }
        } catch (RuntimeException failure) {
            disposeOwned(atlas);
            if (normals != null) normals.dispose();
            throw failure;
        }
        load(tag, atlas, true, normals);
        Gdx.app.debug("AtlasService", "Loaded atlas '" + tag + "' from " + atlasFile.path());
    }

    /**
     * Publishes an already-created atlas and transfers its ownership to this service.
     */
    protected final void publishOwnedAtlas(String tag, TextureAtlas atlas) {
        load(tag, atlas, true);
    }

    protected final void publishOwnedAtlas(String tag, TextureAtlas atlas, NormalMapAtlas normals) {
        load(tag, atlas, true, normals);
    }

    /**
     * Uses an externally owned atlas without taking disposal ownership.
     *
     * <p>This is the object-reuse seam for AssetManager integration. The owner
     * must keep the atlas alive until it is unloaded from this service. Finish region and
     * name edits before publication. After editing an externally owned atlas, publish it
     * again at a safe point to replace both the ID and name indexes atomically.</p>
     */
    public void loadBorrowed(String tag, TextureAtlas atlas) {
        load(tag, atlas, false);
    }

    public void loadBorrowed(String tag, TextureAtlas atlas, NormalMapAtlas normals) {
        load(tag, atlas, false, normals);
    }

    private void load(String tag, TextureAtlas atlas, boolean owned) {
        load(tag, atlas, owned, null);
    }

    private void load(String tag, TextureAtlas atlas, boolean owned, NormalMapAtlas normals) {
        if (atlas == null) {
            throw new IllegalArgumentException(
                    "Atlas '" + tag + "' must not be null.");
        }
        AtlasAssetIndex index;
        try {
            index = candidateIndex(tag, atlas);
            filterPages(atlas);
            if (normals != null) {
                normals.applyFilter(sceneFilter);
            }
        } catch (RuntimeException failure) {
            if (owned && (tag == null || atlas != atlases.get(tag))) {
                disposeOwned(atlas);
            }
            if (normals != null && (tag == null || normals != normalAtlases.get(tag))) {
                normals.dispose();
            }
            throw failure;
        }

        TextureAtlas previousAtlas = atlases.get(tag);
        boolean ownedPreviousAtlas = ownedAtlasTags.contains(tag);
        TextureArrayBundle previousBundle = bundles.remove(tag);
        NormalMapAtlas previousNormals = normalAtlases.remove(tag);
        if (normals != null) normalAtlases.put(tag, normals);
        replaceIndex(tag, index);
        atlases.put(tag, atlas);
        publicationRevisions.put(tag, nextPublicationRevision());
        pendingPublications.remove(tag);
        if (owned) {
            ownedAtlasTags.add(tag);
        } else {
            ownedAtlasTags.remove(tag);
        }

        if (previousAtlas != null && previousAtlas != atlas && ownedPreviousAtlas) {
            disposeOwned(previousAtlas);
        }
        if (previousNormals != null && previousNormals != normals) previousNormals.dispose();
        if (previousBundle != null) {
            logBundleEvent("dispose", tag, previousBundle.textureArray);
            previousBundle.textureArray.dispose();
        }
    }

    private static void disposeOwned(TextureAtlas atlas) {
        for (Texture page : atlas.getTextures()) {
            TextureRegistry.release(page);
        }
        atlas.dispose();
    }

    public void unload(String tag) {
        if (pendingUpload != null && pendingUpload.tag.equals(tag)) {
            abandonUpload();
        }
        NormalMapAtlas normals = normalAtlases.remove(tag);
        if (normals != null) normals.dispose();
        replaceIndex(tag, null);
        boolean ownedAtlas = ownedAtlasTags.remove(tag);
        TextureAtlas a = atlases.remove(tag);
        if (a != null && ownedAtlas) disposeOwned(a);
        TextureArrayBundle b = bundles.remove(tag);
        if (b != null) {
            logBundleEvent("dispose", tag, b.textureArray);
            b.textureArray.dispose();
        }
    }

    private void replaceIndex(String tag, AtlasAssetIndex next) {
        AtlasAssetIndex retired = next == null ? indexesByTag.remove(tag) : indexesByTag.put(tag, next);
        if (next != null) {
            for (int i = 0; i < particleGuards.size; i++) {
                particleGuards.get(i).published(tag);
            }
        }
        if (retired != null) {
            retired.dispose();
        }
    }

    /** Checks both the owning service and the exact color publication in average O(1). */
    public boolean isCurrent(String tag, AtlasRegionMetadata frame) {
        AtlasAssetIndex index = tag == null ? null : indexesByTag.get(tag);
        return index != null && index.owns(frame);
    }

    public void unloadAll() {
        if (pendingUpload != null) {
            abandonUpload();
        }
        for (AtlasAssetIndex index : indexesByTag.values()) {
            index.dispose();
        }
        for (NormalMapAtlas normal : normalAtlases.values()) normal.dispose();
        normalAtlases.clear();
        // ObjectMap caches its Entries iterator and thus its last borrowed atlas even after clear().
        for (String tag : ownedAtlasTags) {
            disposeOwned(atlases.get(tag));
        }
        atlases.clear();
        ownedAtlasTags.clear();
        for (ObjectMap.Values<TextureArrayBundle> it = bundles.values(); it.hasNext(); ) {
            TextureArrayBundle b = it.next();
            logBundleEvent("dispose", "__all__", b.textureArray);
            b.textureArray.dispose();
        }
        bundles.clear();
        indexesByTag.clear();
        pendingPublications.clear();
        flushDeferredDisposals();
    }

    // ---------------- access ----------------

    /**
     * Returns the precomputed first-region metadata in O(1) average time.
     */
    public AtlasRegionMetadata resolveCached(int assetId, String tag) {
        requirePositiveAssetId(assetId);
        if (tag == null || isBlank(tag)) return null;
        AtlasAssetBinding binding = resolveBinding(assetId, tag);
        return binding != null ? binding.metadata() : null;
    }

    /** Returns the borrowed classic atlas, or null for a native scene or an absent tag. */
    public TextureAtlas getAtlas(String tag) {
        return atlases.get(tag);
    }

    /**
     * O(1), including absent normal data; preparation never happens during lookup.
     */
    public NormalMapBinding resolveNormal(int assetId, String tag) {
        if (assetId <= 0 || tag == null || isBlank(tag)) return null;
        NormalMapAtlas atlas = normalAtlases.get(tag);
        if (atlas != null) {
            return atlas.resolve(assetId);
        }
        AtlasAssetIndex index = indexesByTag.get(tag);
        return index == null ? null : index.normals.get(assetId);
    }

    public long normalTextureBytes() {
        long bytes = 0;
        for (NormalMapAtlas atlas : normalAtlases.values()) bytes += atlas.textureBytes();
        return bytes;
    }

    /**
     * Editor preview only. A null descriptor releases just this tag’s normal lease.
     */
    public void replaceNormalMaps(String tag, FileHandle descriptor) {
        if (!allowsNormalPreview()) throw new IllegalStateException("Publish the complete scene atlas for " + tag);
        AtlasAssetIndex colors = indexesByTag.get(tag);
        if (colors == null) {
            return;
        }
        NormalMapAtlas next = descriptor != null && descriptor.exists()
                ? NormalMapAtlas.withCatalogue(tag, descriptor, colors) : null;
        NormalMapAtlas previous = normalAtlases.remove(tag);
        if (next != null) {
            next.applyFilter(sceneFilter);
            normalAtlases.put(tag, next);
        }
        publicationRevisions.put(tag, nextPublicationRevision());
        if (previous != null) previous.dispose();
    }

    /**
     * Editor preview only. Native scenes must publish a complete atlas.
     */
    public void publishNormalMaps(String tag, NormalMapAtlas next) {
        if (!allowsNormalPreview()) throw new IllegalStateException("Publish the complete scene atlas for " + tag);
        NormalMapAtlas previous = normalAtlases.remove(tag);
        if (next != null) {
            next.applyFilter(sceneFilter);
            normalAtlases.put(tag, next);
        }
        publicationRevisions.put(tag, nextPublicationRevision());
        if (previous != null && previous != next) previous.dispose();
    }

    /**
     * Returns whether at least one successfully published atlas is currently usable.
     */
    public boolean hasPublishedAtlases() {
        return indexesByTag.size > 0;
    }

    /**
     * Returns the revision of the latest successfully published atlas for {@code tag}.
     * Zero means that this service has not published that atlas tag yet.
     */
    public int publicationRevision(String tag) {
        return tag != null ? publicationRevisions.get(tag, 0) : 0;
    }

    /**
     * Stamp for consecutive revision reads on the engine thread. Every successful
     * color or normal publication advances the same allocator. Unload retains
     * the last successful revision, not the retired binding. Zero forbids reuse.
     */
    public final int publicationReadStamp() {
        return usesStandardPublicationRevisions() ? nextPublicationRevision : 0;
    }

    /**
     * Subclasses may opt in only if publicationRevision follows this service's
     * publication sequence. An independent revision source must not be cached.
     */
    protected boolean usesStandardPublicationRevisions() {
        return getClass() == AtlasRuntimeService.class;
    }

    /**
     * Marks that a replacement atlas publication has been requested for {@code tag}.
     */
    public void markPublicationPending(String tag) {
        if (tag == null || isBlank(tag)) {
            throw new IllegalArgumentException("Atlas tag is blank.");
        }
        pendingPublications.add(tag);
    }

    /**
     * Returns whether a requested replacement has not yet been successfully published.
     */
    public boolean isPublicationPending(String tag) {
        return tag != null && pendingPublications.contains(tag);
    }

    private int nextPublicationRevision() {
        nextPublicationRevision++;
        if (nextPublicationRevision == 0) nextPublicationRevision++;
        return nextPublicationRevision;
    }

    public boolean hasCatalogue(String tag) {
        return tag != null && indexesByTag.containsKey(tag);
    }

    public AtlasRegionMetadata particleImage(String tag, String name) {
        AtlasAssetIndex index = indexesByTag.get(tag);
        return index == null ? null : index.image(name);
    }

    /**
     * Resolves the complete binding for an asset in O(1) average time.
     */
    public AtlasAssetBinding resolveBinding(int assetId, String tag) {
        requirePositiveAssetId(assetId);
        if (tag == null || isBlank(tag)) return null;
        AtlasAssetIndex index = indexesByTag.get(tag);
        return index != null ? index.get(assetId) : null;
    }

    /**
     * Resolves a case-insensitive logical name without directory or extension in O(1)
     * average index time, plus normalization proportional to the input name length.
     * Homonyms resolve to the first group encountered in the published atlas; use an ID
     * to disambiguate. Returns null for an absent name or atlas, without loading resources.
     */
    public AtlasAssetBinding resolveBindingByName(String name, String tag) {
        if (tag == null || isBlank(tag)) return null;
        AtlasAssetIndex index = indexesByTag.get(tag);
        return index != null ? index.getByName(name) : null;
    }

    private static void requirePositiveAssetId(int assetId) {
        if (assetId <= 0) {
            throw new IllegalArgumentException(
                    "Asset id must be > 0, got " + assetId + ".");
        }
    }

    int indexBuildRegionVisits(String tag) {
        AtlasAssetIndex index = indexesByTag.get(tag);
        return index != null ? index.buildRegionVisits() : -1;
    }

    /**
     * Returns unique page textures from the atlas, preserving first region encounter order.
     * TextureAtlas regions use the atlas-data order, so this avoids the unspecified iteration
     * order of {@link TextureAtlas#getTextures()}.
     * This explicit cold collection visits the regions once, with identity-based deduplication.
     *
     * @param atlas source atlas
     * @return unique texture pages referenced by the atlas
     */
    public static Array<Texture> getPageTextures(TextureAtlas atlas) {
        Array<Texture> out = new Array<>();
        if (atlas == null) return out;
        IdentityHashMap<Texture, Boolean> seen = new IdentityHashMap<>();
        Array<AtlasRegion> regions = atlas.getRegions();
        for (int i = 0, n = regions.size; i < n; i++) {
            AtlasRegion r = regions.get(i);
            Texture t = r.getTexture();
            if (seen.put(t, Boolean.TRUE) == null) {
                out.add(t);
            }
        }
        return out;
    }

    // ---------------- TextureArray bundle ----------------

    public static final class TextureArrayBundle {
        public final TextureArray textureArray;
        public final IntIntMap handle2layer; // handle(Texture) -> layer

        // Snapshots built by Studio have their own publication barrier, independent of atlas tags.
        private final Object identity = new Object();
        private final IntIntMap publishedLayers;

        /** Detect stale handles, layer zero, and mutations of the borrowed map before drawing. */
        public int normalLayer(int handle) {
            int layer = handle2layer.get(handle, -1);
            if (layer <= 0 || layer >= textureArray.getDepth() || publishedLayers.get(handle, -1) != layer)
                throw new games.pixscape.runtime.render.lighting.LightingAdmissionException(
                        "Invalid normal layer " + layer + " for handle " + handle + " in active publication");
            return layer;
        }
        private AtlasAssetIndex.Publication catalogue;
        private boolean superseded;

        public boolean contextLost() {
            return textureArray instanceof ContextTextureArray && ((ContextTextureArray) textureArray).lost();
        }

        /** Native queues require immutable mappings even for a direct, unlit pass. */
        public boolean nativePages() {
            return catalogue != null && catalogue.logical;
        }

        public void requireColor(int handle) {
            int layer = handle2layer.get(handle, -1);
            if (layer < 0 || layer != publishedLayers.get(handle, -1)) {
                throw new games.pixscape.runtime.render.lighting.LightingAdmissionException(
                        "Missing or stale native color mapping for handle " + handle);
            }
        }

        void attachNative(AtlasAssetIndex index) {
            catalogue = index.verifyLayers(handle2layer);
            catalogue.uploaded = true;
        }

        /** Borrowed immutable mapping. Replacing the GPU snapshot always changes this token. */
        public Object publicationToken() {
            if (contextLost()) {
                throw new IllegalStateException("World array belongs to a lost GL context");
            }
            if (superseded) throw new IllegalStateException("Retired world array");
            if (catalogue != null) {
                catalogue.requireCurrent();
            }
            if (textureArray == null || textureArray.getTextureObjectHandle() == 0 || handle2layer == null) {
                throw new IllegalStateException("Color array publication is not live");
            }
            return identity;
        }

        public TextureArrayBundle(TextureArray ta, IntIntMap map) {
            this.textureArray = ta;
            this.handle2layer = map;
            publishedLayers = map == null ? null : new IntIntMap(map);
        }
    }

    public static TextureArrayBundle buildTextureArrayFromAtlas(TextureAtlas atlas) {
        return buildTextureArrayFromTextures(getPageTextures(atlas));
    }

    /**
     * Builds a {@link TextureArrayBundle} from atlas page textures.
     *
     * @param textures atlas page textures in stable order
     * @return texture-array bundle with a {@code textureHandle -> layer} mapping
     */
    public static TextureArrayBundle buildTextureArrayFromTextures(Array<Texture> textures) {
        return buildTextureArrayFromTextures(
                textures, ATLAS_SIZE, ATLAS_SIZE, GLCaps.detect());
    }

    /**
     * Builds an independent fixed-page bundle without publishing world atlas state.
     */
    public static TextureArrayBundle buildTextureArrayFromTextures(
            Array<Texture> textures, int arrayWidth, int arrayHeight, GLCaps caps) {
        InternalTextures.initIfNeeded();

        // 0) Build source list without the internal white texture.
        Array<Texture> sources = new Array<>(textures != null ? textures.size : 0);
        if (textures != null) {
            Texture whiteTex = InternalTextures.whiteTexture();
            for (int i = 0; i < textures.size; i++) {
                Texture t = textures.get(i);
                if (t == null) continue;
                if (t == whiteTex) continue;
                sources.add(t);
            }
        }

        if (caps == null) throw new IllegalArgumentException("GLCaps must not be null.");
        caps.validateTextureArray(arrayWidth, arrayHeight, 1 + sources.size);
        int missing = 0;
        for (Texture source : sources)
            if (TextureRegistry.findHandle(source) == TextureRegistry.INVALID_HANDLE) missing++;
        TextureRegistry.requireCapacity("world array", missing);

        Array<Pixmap> srcs = new Array<>(sources.size);
        Array<Pixmap> uploadLayers = new Array<>(1 + sources.size);
        TextureArray textureArray = null;
        boolean completed = false;
        boolean uploadOwnershipTransferred = false;
        try {
            // Copy each source texture and require exact fixed-page dimensions.
            for (int i = 0; i < sources.size; i++) {
                Texture texture = sources.get(i);
                Pixmap pixmap = obtainPixmapCopy(texture);
                srcs.add(pixmap);
                validateTextureArrayPageDimensions(
                        pixmap.getWidth(), pixmap.getHeight(),
                        arrayWidth, arrayHeight, "atlas page " + i);
            }

            // Layer 0 is the fixed-size internal white texture.
            Pixmap white = new Pixmap(arrayWidth, arrayHeight, Format.RGBA8888);
            uploadLayers.add(white);
            white.setBlending(Pixmap.Blending.None);
            white.setColor(1f, 1f, 1f, 1f);
            white.fill();

            for (int i = 0; i < srcs.size; i++) {
                uploadLayers.add(normalizeTo(srcs.get(i), arrayWidth, arrayHeight));
            }

            IntIntMap handle2layer = buildHandleToLayer(sources);

            uploadOwnershipTransferred = true;
            textureArray = TextureArrayUploads.uploadOwned(uploadLayers);

            completed = true;
            return new TextureArrayBundle(textureArray, handle2layer);
        } finally {
            disposePixmaps(srcs);
            if (!uploadOwnershipTransferred) disposePixmaps(uploadLayers);
            if (!completed && textureArray != null) textureArray.dispose();
        }
    }


    // --------------- bundle cache + active tag ---------------

    private TextureArrayBundle buildPublishedBundle(TextureAtlas atlas, AtlasAssetIndex index, NormalMapAtlas normals) {
        Array<Texture> pages = getPageTextures(atlas);
        if (normals != null) {
            for (Texture page : normals.pages()) {
                if (pages.contains(page, true)) continue;
                if (page.getWidth() != fixedLayerSize() || page.getHeight() != fixedLayerSize())
                    throw new IllegalStateException("Incompatible normal page " + page.getWidth() + "x"
                            + page.getHeight() + ". Repack and re-export the scene in Studio.");
                pages.add(page);
            }
        }
        TextureArrayBundle bundle = buildTextureArrayFromTextures(pages);
        try {
            bundle.catalogue = index.verifyLayers(bundle.handle2layer);
            // Rebuilding just the array also ends any one-shot override on retained pages.
            filterPages(atlas);
            sceneFilter.apply(bundle.textureArray);
            return bundle;
        } catch (RuntimeException failure) {
            bundle.textureArray.dispose();
            throw failure;
        }
    }

    public TextureArrayBundle getOrBuildBundle(String tag) {
        TextureArrayBundle b = bundles.get(tag);
        if (b != null) return b;
        TextureAtlas a = atlases.get(tag);
        if (a == null) throw new IllegalStateException("No atlas for tag: " + tag);
        b = buildPublishedBundle(a, indexesByTag.get(tag), normalAtlases.get(tag));
        bundles.put(tag, b);
        logBundleEvent("build", tag, b.textureArray);
        return b;
    }

    /**
     * Rebuilds the cached texture-array bundle for an atlas tag.
     * Call this only at explicit safe points such as atlas reload barriers.
     *
     * @param tag atlas tag to rebuild
     * @return rebuilt bundle, or {@code null} when {@code tag} is empty
     */
    public TextureArrayBundle rebuildBundle(String tag) {
        if (tag == null || tag.isEmpty()) return null;
        AtlasAssetIndex index = indexesByTag.get(tag);
        if (index != null && index.nativePages()) {
            NativeArrayUpload upload = new NativeArrayUpload(tag, index);
            try {
                while (!upload.advance(sceneFilter)) {
                    // Explicit synchronous reconstruction at a safe boundary.
                }
                TextureArrayBundle rebuilt = upload.finish();
                TextureArrayBundle retired = bundles.put(tag, rebuilt);
                // A lost context only replaces GPU storage. A logical republish would
                // rebind live animations and particles despite the unchanged catalogue.
                if (retired == null || !retired.contextLost()) {
                    publicationRevisions.put(tag, nextPublicationRevision());
                }
                if (retired != null) {
                    retired.superseded = true;
                deferDispose(retired);
                }
                return rebuilt;
            } finally {
                upload.dispose();
            }
        }
        TextureAtlas atlas = atlases.get(tag);
        if (atlas == null) {
            throw new IllegalStateException("No atlas for tag: " + tag);
        }

        TextureArrayBundle previous = bundles.get(tag);
        // An explicit replacement can change layer order while keeping the same tag and IDs.
        AtlasAssetIndex next = candidateIndex(tag, atlas);
        TextureArrayBundle rebuilt;
        try {
            rebuilt = buildPublishedBundle(atlas, next, normalAtlases.get(tag));
        } catch (RuntimeException failure) {
            next.dispose();
            throw failure;
        }
        replaceIndex(tag, next);
        publicationRevisions.put(tag, nextPublicationRevision());
        bundles.put(tag, rebuilt);
        logBundleEvent(previous == null ? "build" : "rebuild", tag, rebuilt.textureArray);
        return rebuilt;
    }

    public TextureArrayBundle bundle(String tag) {
        return bundles.get(tag);
    }

    private final Array<TextureArrayBundle> deferredDisposals = new Array<>();

    public void deferDispose(TextureArrayBundle bundle) {
        if (bundle == null) return;
        deferredDisposals.add(bundle);
    }

    public void flushDeferredDisposals() {
        if (deferredDisposals.isEmpty()) return;
        for (int i = 0, n = deferredDisposals.size; i < n; i++) {
            TextureArrayBundle bundle = deferredDisposals.get(i);
            if (bundle != null && bundle.textureArray != null) {
                logBundleEvent("dispose", "__deferred__", bundle.textureArray);
                bundle.textureArray.dispose();
            }
        }
        deferredDisposals.clear();
    }

    // ---------------- pixmap helpers ----------------

    private static Pixmap obtainPixmapCopy(Texture tex) {
        TextureData td = tex.getTextureData();
        if (!td.isPrepared()) td.prepare();

        Pixmap src = td.consumePixmap();
        Pixmap copy = null;
        boolean completed = false;
        try {
            copy = new Pixmap(src.getWidth(), src.getHeight(), src.getFormat());
            copy.setBlending(Pixmap.Blending.None);
            copy.drawPixmap(src, 0, 0);
            completed = true;
            return copy;
        } finally {
            if (td.disposePixmap()) src.dispose();
            if (!completed && copy != null) copy.dispose();
        }
    }

    static IntIntMap buildHandleToLayer(Array<Texture> sources) {
        IntIntMap handle2layer = new IntIntMap();
        handle2layer.put(InternalTextures.whiteHandle(), 0);
        for (int i = 0; i < sources.size; i++) {
            handle2layer.put(TextureRegistry.handleOf(sources.get(i)), i + 1);
        }
        return handle2layer;
    }

    private static Pixmap normalizeTo(Pixmap pm, int W, int H) {
        Pixmap out = new Pixmap(W, H, Format.RGBA8888);
        boolean completed = false;
        try {
            out.setBlending(Pixmap.Blending.None);
            out.drawPixmap(pm, 0, 0);
            completed = true;
            return out;
        } finally {
            if (!completed) out.dispose();
        }
    }

    private static void disposePixmaps(Array<Pixmap> pixmaps) {
        for (int i = 0; i < pixmaps.size; i++) {
            Pixmap pixmap = pixmaps.get(i);
            if (pixmap != null) pixmap.dispose();
        }
    }

    public static void validateTextureArrayPageDimensions(
            int actualWidth, int actualHeight,
            int expectedWidth, int expectedHeight,
            String pageContext) {
        if (actualWidth != expectedWidth || actualHeight != expectedHeight) {
            String context = pageContext == null || pageContext.length() == 0
                    ? "" : " for " + pageContext;
            throw new IllegalStateException(
                    "TextureArray page has invalid dimensions" + context
                            + ": expected " + expectedWidth + "x" + expectedHeight
                            + ", got " + actualWidth + "x" + actualHeight + ".");
        }
    }

    public Array<String> listTags() {
        Array<String> out = new Array<>(indexesByTag.size);
        for (ObjectMap.Keys<String> it = indexesByTag.keys(); it.hasNext; ) {
            out.add(it.next());
        }
        out.sort();
        return out;
    }

    private void logBundleEvent(String action, String tag, TextureArray textureArray) {
        if (!DEBUG_BUNDLE_LIFECYCLE || textureArray == null) return;
        Gdx.app.debug("AtlasService", action
                + " bundle tag=" + tag
                + " textureArray@" + System.identityHashCode(textureArray));
    }

}
