package games.pixscape.runtime.system;

import games.pixscape.runtime.service.TextureRegistry;
import com.artemis.Aspect;
import com.artemis.ComponentMapper;
import com.artemis.annotations.All;
import com.artemis.annotations.Exclude;
import com.artemis.systems.IteratingSystem;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.IntIntMap;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.IntSet;
import games.pixscape.runtime.component.EntityIndexComponent;
import games.pixscape.runtime.component.LayerComponent;
import games.pixscape.runtime.component.PixscapeIdentityComponent;
import games.pixscape.runtime.component.TiledLayerComponent;
import games.pixscape.runtime.component.spatial.SpatialBlocksComponent;
import games.pixscape.runtime.profiling.ProfiledSystem;
import games.pixscape.runtime.profiling.SystemProfilePhases;
import games.pixscape.runtime.profiling.SystemProfiler;
import games.pixscape.runtime.profiling.SystemProfilers;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.lighting.LightingAdmissionException;
import games.pixscape.runtime.render.lighting.LightingSurface;
import games.pixscape.runtime.render.lighting.TiledLayerLightingGeometry;
import games.pixscape.runtime.render.lighting.TileSurfaceDescription;
import games.pixscape.runtime.service.AtlasAssetBinding;
import games.pixscape.runtime.service.AtlasRegionMetadata;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.spatial.SpatialLayerFaceRuntime;
import games.pixscape.runtime.spatial.SpatialLayerRuntimeRegistry;
import games.pixscape.runtime.spatial.SpatialTileOrderCache;
import games.pixscape.runtime.spatial.SpatialTileSyncInvariantException;
import games.pixscape.runtime.tiled.TileChunk;
import games.pixscape.runtime.tiled.TileQuadTransforms;
import games.pixscape.runtime.tiled.TiledLayerData;
import games.pixscape.runtime.tiled.TiledProjection;
import games.pixscape.runtime.tiled.animation.TileAnimationLookup;
import games.pixscape.runtime.tiled.animation.TileAnimationResolver;
import games.pixscape.runtime.tiled.profile.RuntimeTilesetProfile;
import games.pixscape.runtime.tiled.profile.RuntimeTilesetProfiles;
import games.pixscape.runtime.tiled.profile.TileProfilePlacement;


@All({EntityIndexComponent.class, TiledLayerComponent.class})
@Exclude(LayerComponent.class)
public final class RenderTiledSyncSystem extends IteratingSystem implements ProfiledSystem {
    @Override
    protected void removed(int entityId) {
        discardAnimations(entityId);
        spatialRuntimeRegistry.remove(entityId);
        if (currentMapEntity == entityId) {
            currentRenderOrder = null;
            currentFaces = null;
            currentTileOrder = null;
            currentMapEntity = -1;
        }
        tiledState.removeOrderForLayer(entityId);
        tiledState.lightingMaps.remove(entityId);
        tiledState.lightingRevision++;
    }

    @Override
    protected void dispose() {
        currentRenderOrder = null;
        currentFaces = null;
        currentTileOrder = null;
        animatedCorners.clear();
        varyingCasters.clear();
        casterVariants.clear();
        spatialRuntimeRegistry.clear();
    }

    private static final int CHUNK_OUTSIDE = 0;
    private static final int CHUNK_FULLY_INSIDE = 1;
    private static final int CHUNK_PARTIAL = 2;

    private ComponentMapper<EntityIndexComponent> mEntityIndex;
    private ComponentMapper<TiledLayerComponent> mTiled;
    private ComponentMapper<SpatialBlocksComponent> mSpatialBlocks;
    private ComponentMapper<PixscapeIdentityComponent> mIdentity;
    @com.artemis.annotations.SkipWire
    private DirtyTrackerSystem lightingDirty;

    @Override
    protected void initialize() {
        lightingDirty = world.getSystem(DirtyTrackerSystem.class);
        CullingSystem culling = world.getSystem(CullingSystem.class);
        captureOwnView = culling == null;
        view = captureOwnView ? new WorldRenderView() : culling.frameView();
    }

    private final OrthographicCamera camera;
    private final TiledRenderState tiledState;
    private final AtlasRuntimeService atlasRuntimeService;
    private final int defaultShaderIdx;
    private final RuntimeTilesetProfiles tilesetProfiles;
    private final SpatialLayerRuntimeRegistry spatialRuntimeRegistry;
    private final LayerDisplayOffsetResolver displayOffsetResolver;
    private SpatialTileOrderCache currentTileOrder;
    private TiledRenderOrder currentRenderOrder;
    private int currentMapEntity = -1;
    private TileAnimationLookup tileAnimationLookup;
    private String lightingAtlasTag;
    private final TiledLayerLightingGeometry.NativeQuads lightingQuads = new TiledLayerLightingGeometry.NativeQuads() {
        public boolean resolve(TiledLayerData map, TileChunk chunk, int cell, float[] quad, boolean required) {
            return resolveLightingQuad(map, chunk, cell, chunk.getAnimFrameIndex(cell), quad, required);
        }

        public int frameCount(int assetId) {
            return TileAnimationResolver.frameCount(assetId, tileAnimationLookup);
        }

        public boolean resolveFrame(TiledLayerData map, TileChunk chunk, int cell, int frame, float[] quad) {
            return resolveLightingQuad(map, chunk, cell, frame, quad, false);
        }
    };

    private boolean resolveLightingQuad(TiledLayerData map, TileChunk chunk, int cell, int frame, float[] quad, boolean required) {
        int asset = TileAnimationResolver.resolveVisualAssetId(chunk.assetIds[cell], frame, tileAnimationLookup);
        AtlasAssetBinding binding = atlasRuntimeService.resolveBinding(asset, lightingAtlasTag);
        RuntimeTilesetProfile profile = tilesetProfiles.profileForTileAsset(asset);
        if (binding == null || profile == null) {
            if (required)
                throw new LightingAdmissionException("Tile asset " + asset + ": native image or tileset profile unavailable in atlas " + lightingAtlasTag);
            return false;
        }
        AtlasRegionMetadata metadata = binding.metadata();
        TileQuadTransforms.buildSpriteQuad(map, chunk.chunkX * map.chunkSize + cell % chunk.chunkWidth,
                chunk.chunkY * map.chunkSize + cell / chunk.chunkWidth, metadata.pixelWidth(), metadata.pixelHeight(),
                profile, chunk.transformFlags[cell], quad);
        return true;
    }

    /**
     * Shared cold preflight for commands, load and rendering. Does not publish render state.
     */
    public int lightingResourceRevision(String atlasTag) {
        return atlasRuntimeService.publicationRevision(atlasTag);
    }

    public void validateLighting(TiledLayerComponent tiled, SpatialBlocksComponent blocks,
                                 com.badlogic.gdx.utils.Array<TileSurfaceDescription> descriptions) {
        TiledLayerLightingGeometry candidate = new TiledLayerLightingGeometry();
        candidate.descriptions(descriptions);
        ensureLighting(candidate, tiled, blocks);
    }

    private boolean ensureLighting(TiledLayerLightingGeometry lighting, TiledLayerComponent tiled, SpatialBlocksComponent blocks) {
        lightingAtlasTag = tiled.atlasTag;
        return lighting.ensure(tiled.data, blocks, lightingQuads, tiled.atlasTag,
                atlasRuntimeService.publicationRevision(tiled.atlasTag));
    }

    private WorldRenderView view;
    private boolean captureOwnView;
    private final Rectangle mapViewBounds = new Rectangle();
    private final Vector2 mapDisplayOffset = new Vector2();
    private final float[] tmpQuad = new float[8];
    private final float[] tmpSpriteBounds = new float[4];
    private final int[] tmpWindow = new int[4];
    private final IntSet reportedMissingProfileTileAssetIds = new IntSet();
    private int testedChunkCount;
    private int visibleChunkCount;
    private int shownChunkCount;
    private int hiddenChunkCount;
    private int dirtyFullChunkCount;
    private int dirtyPartialChunkCount;
    private int preparedPersistentChunkCount;
    private int persistentChunkCompilationCount;
    private SystemProfiler profiler = SystemProfilers.DISABLED;
    private boolean profiling;
    private long profileStartNs;

    public RenderTiledSyncSystem(OrthographicCamera camera,
                                 TiledRenderState tiledState,
                                 AtlasRuntimeService atlasRuntimeService,
                                 int defaultShaderIdx) {
        this(
                camera,
                tiledState,
                atlasRuntimeService,
                defaultShaderIdx,
                null,
                null,
                null,
                new IdentityLayerDisplayOffsetResolver()
        );
    }

    public RenderTiledSyncSystem(OrthographicCamera camera,
                                 TiledRenderState tiledState,
                                 AtlasRuntimeService atlasRuntimeService,
                                 int defaultShaderIdx,
                                 TileAnimationLookup tileAnimationLookup) {
        this(
                camera,
                tiledState,
                atlasRuntimeService,
                defaultShaderIdx,
                tileAnimationLookup,
                null,
                null,
                new IdentityLayerDisplayOffsetResolver()
        );
    }

    public RenderTiledSyncSystem(OrthographicCamera camera,
                                 TiledRenderState tiledState,
                                 AtlasRuntimeService atlasRuntimeService,
                                 int defaultShaderIdx,
                                 TileAnimationLookup tileAnimationLookup,
                                 RuntimeTilesetProfiles tilesetProfiles) {
        this(camera, tiledState, atlasRuntimeService, defaultShaderIdx, tileAnimationLookup,
                tilesetProfiles, null, new IdentityLayerDisplayOffsetResolver());
    }

    public RenderTiledSyncSystem(OrthographicCamera camera,
                                 TiledRenderState tiledState,
                                 AtlasRuntimeService atlasRuntimeService,
                                 int defaultShaderIdx,
                                 TileAnimationLookup tileAnimationLookup,
                                 RuntimeTilesetProfiles tilesetProfiles,
                                 SpatialLayerRuntimeRegistry spatialRuntimeRegistry) {
        this(camera, tiledState, atlasRuntimeService, defaultShaderIdx, tileAnimationLookup,
                tilesetProfiles, spatialRuntimeRegistry, new IdentityLayerDisplayOffsetResolver());
    }

    public RenderTiledSyncSystem(OrthographicCamera camera,
                                 TiledRenderState tiledState,
                                 AtlasRuntimeService atlasRuntimeService,
                                 int defaultShaderIdx,
                                 TileAnimationLookup tileAnimationLookup,
                                 RuntimeTilesetProfiles tilesetProfiles,
                                 SpatialLayerRuntimeRegistry spatialRuntimeRegistry,
                                 LayerDisplayOffsetResolver displayOffsetResolver) {

        this.camera = camera;
        this.tiledState = tiledState;
        this.atlasRuntimeService = atlasRuntimeService;
        this.defaultShaderIdx = defaultShaderIdx;
        this.tileAnimationLookup = tileAnimationLookup != null ? tileAnimationLookup : assetId -> null;
        this.tilesetProfiles = tilesetProfiles != null ? tilesetProfiles : RuntimeTilesetProfiles.empty();
        this.spatialRuntimeRegistry = spatialRuntimeRegistry != null
                ? spatialRuntimeRegistry : new SpatialLayerRuntimeRegistry();
        this.displayOffsetResolver = displayOffsetResolver;
    }

    @Override
    protected void begin() {
        profiling = profiler.enabled();
        if (profiling) {
            profileStartNs = profiler.begin(SystemProfilePhases.RENDER_TILED_SYNC);
        }
        if (captureOwnView) {
            view.capture(camera);
        }
        tiledState.clearVisibleSlots();
        testedChunkCount = 0;
        visibleChunkCount = 0;
        shownChunkCount = 0;
        hiddenChunkCount = 0;
        dirtyFullChunkCount = 0;
        dirtyPartialChunkCount = 0;
    }

    @Override
    protected void process(int e) {
        TiledLayerComponent tiled = mTiled.get(e);
        if (tiled == null || tiled.data == null) {
            discardAnimations(e);
            spatialRuntimeRegistry.remove(e);
            tiledState.removeOrderForLayer(e);
            currentRenderOrder = null;
            currentFaces = null;
            currentTileOrder = null;
            currentMapEntity = -1;
            return;
        }
        EntityIndexComponent index = mEntityIndex.get(e);

        TiledLayerData map = tiled.data;
        spatialRuntimeRegistry.discardReplacedMap(e, map);
        games.pixscape.runtime.render.lighting.TiledLayerLightingGeometry lighting = tiledState.lightingMaps.get(e);
        boolean lightingChanged = false;
        if (tiledState.lightingEnabled) {
            if (lighting == null) {
                lighting = new games.pixscape.runtime.render.lighting.TiledLayerLightingGeometry();
                tiledState.lightingMaps.put(e, lighting);
            }
            lighting.descriptions(tiled.lightingDescriptions);
            if (lightingDirty != null && (lightingDirty.coarseBits(e) & DirtyBits.GEOMETRY) != 0
                    && tiled.lightingDescriptions.size > 0) lighting.invalidate();
            lightingChanged = ensureLighting(lighting, tiled, mSpatialBlocks.getSafe(e, null));
            if (lightingChanged) {
                discardAnimations(e);
                tiledState.lightingRevision++;
                // Geometry changed: refresh image/receiver registration through the existing chunk boundary.
                for (TileChunk chunk : map.getChunks()) chunk.dirtyState = TileChunk.DirtyState.FULL;
            }
        }
        currentFaces = null;
        currentTileOrder = null;
        currentMapEntity = e;
        boolean allChunkRefsChecked = tiled.spatialEnabled || map.spatialEnabled || lightingChanged;
        prepareGrid(e, tiled, allChunkRefsChecked);
        if (tiled.spatialEnabled || map.spatialEnabled) {
            SpatialBlocksComponent blocks = mSpatialBlocks.getSafe(e, null);
            SpatialLayerFaceRuntime runtime = spatialRuntimeRegistry.forLayer(e, map);
            runtime.compiled.ensure(blocks);
            runtime.projected.ensure(runtime.compiled, map);
            currentFaces = runtime.projected;
            runtime.tileOrder.ensure(e, map, blocks, runtime.compiled);
            currentTileOrder = runtime.tileOrder;
            if (currentTileOrder.needsKeyRefresh()) refreshTileKeys(map, index.layerIndex, currentTileOrder);
        }
        currentRenderOrder.updateCornerGeometry(currentFaces);
        if (lightingChanged) {
            // Native quads were admitted together above. Publish all affected receivers and
            // caster bindings before camera culling, including removals and off-screen edits.
            for (TileChunk chunk : map.getChunks()) rebuildChunk(chunk, map, e, tiled.atlasTag);
        }
        if (!map.visible) return;
        validateCompositionZ(e, index.zIndex);
        int visibleRefStart = tiledState.getVisibleRefCount();
        refreshVisualPaddingIfDirty(map, tiled.atlasTag);
        computeMapViewBounds(index.layerIndex);
        computeChunkWindow(map, tmpWindow);
        int currentMinCx = tmpWindow[0];
        int currentMaxCx = tmpWindow[1];
        int currentMinCy = tmpWindow[2];
        int currentMaxCy = tmpWindow[3];

        hideChunksOutsideCurrentWindow(map, currentMinCx, currentMaxCx, currentMinCy, currentMaxCy);

        for (int cy = currentMinCy; cy <= currentMaxCy; cy++) {
            for (int cx = currentMinCx; cx <= currentMaxCx; cx++) {
                TileChunk chunk = map.getChunk(cx, cy);
                if (chunk == null) continue;

                testedChunkCount++;

                if (!allChunkRefsChecked) ensureChunkRenderRefs(chunk);
                if (chunk.dirtyState == TileChunk.DirtyState.FULL) {
                    dirtyFullChunkCount++;
                    rebuildChunk(chunk, map, e, tiled.atlasTag);
                } else if (chunk.dirtyState == TileChunk.DirtyState.PARTIAL) {
                    dirtyPartialChunkCount++;
                    updatePartialChunk(chunk, map, e, tiled.atlasTag);
                }

                if (chunk.renderMetadataDirty) {
                    recomputeChunkVisualBounds(chunk);
                }

                int classification = classifyChunk(chunk);
                tiledState.cullingChunksTested++;

                if (classification == CHUNK_OUTSIDE) {
                    tiledState.cullingChunksOutside++;
                    if (chunk.visibleLastFrame) {
                        hideChunkSlots(chunk);
                        chunk.visibleLastFrame = false;
                        hiddenChunkCount++;
                    }
                    continue;
                }

                visibleChunkCount++;
                if (!chunk.visibleLastFrame) {
                    shownChunkCount++;
                }
                chunk.visibleLastFrame = true;

                if (classification == CHUNK_FULLY_INSIDE) {
                    tiledState.cullingChunksFullyInside++;
                    publishFullyInsideChunk(chunk);
                } else {
                    tiledState.cullingChunksPartial++;
                    publishPartialChunk(chunk);
                }
            }
        }

        map.hasPreviousChunkWindow = true;
        map.previousChunkMinX = currentMinCx;
        map.previousChunkMaxX = currentMaxCx;
        map.previousChunkMinY = currentMinCy;
        map.previousChunkMaxY = currentMaxCy;

        int visibleRefCount = tiledState.getVisibleRefCount() - visibleRefStart;
        currentRenderOrder.prepare(tiledState);
        if (visibleRefCount > 0) {
            // Texture handle zero is an explicit sentinel: tile materials are internal to the
            // group and must not participate in global composition ordering.
            long localKey = SortKey64.packLocalForBlend(
                    defaultShaderIdx,
                    BlendMode.ALPHA.id,
                    index.layerIndex,
                    index.zIndex,
                    e
            );
            tiledState.addPreparedLocalTileLayer(
                    e,
                    index.layerIndex,
                    index.zIndex,
                    localKey,
                    visibleRefStart,
                    visibleRefCount,
                    currentRenderOrder
            );
        }
    }

    private static void validateCompositionZ(int mapEntityId, int zIndex) {
        if (zIndex < SortKey64.MIN_Z || zIndex > SortKey64.MAX_Z) {
            throw new IllegalStateException("Tiled Map entity " + mapEntityId + " has zIndex "
                    + zIndex + " outside supported render-order range [" + SortKey64.MIN_Z
                    + ", " + SortKey64.MAX_Z + "].");
        }
    }

    int getTestedChunkCount() {
        return testedChunkCount;
    }

    int getVisibleChunkCount() {
        return visibleChunkCount;
    }

    int getShownChunkCount() {
        return shownChunkCount;
    }

    int getHiddenChunkCount() {
        return hiddenChunkCount;
    }

    int getDirtyFullChunkCount() {
        return dirtyFullChunkCount;
    }

    int getDirtyPartialChunkCount() {
        return dirtyPartialChunkCount;
    }

    /**
     * Compiles every authored persistent chunk and Spatial layer cache without
     * evaluating camera visibility or publishing a frame-local visible list.
     */
    public void invalidateLighting() {
        for (TiledLayerLightingGeometry geometry : tiledState.lightingMaps.values()) geometry.invalidate();
    }

    int preparedTileCount;
    int largestLayer;
    int largestAnchorCount;

    public void prepareRuntimeAvailability() {
        preparedTileCount = largestLayer = largestAnchorCount = 0;
        preparedPersistentChunkCount = 0;
        IntBag entities = world.getAspectSubscriptionManager()
                .get(Aspect.all(EntityIndexComponent.class, TiledLayerComponent.class))
                .getEntities();
        // Resolve the mapper used by the offset resolver without invoking a camera callback.
        if (entities.size() > 0) {
            if (world.getSystem(GameObjectCompositionSystem.class) == null) {
                world.getMapper(games.pixscape.runtime.component.physics.PhysicsBodyComponent.class);
            } else {
                world.getMapper(games.pixscape.runtime.component.LayerParallaxComponent.class);
            }
        }
        int[] data = entities.getData();
        for (int i = 0, n = entities.size(); i < n; i++) {
            int entityId = data[i];
            EntityIndexComponent index = mEntityIndex.get(entityId);
            TiledLayerComponent tiled = mTiled.get(entityId);
            if (index == null || tiled == null || tiled.data == null) continue;

            TiledLayerData map = tiled.data;
            currentMapEntity = entityId;
            int layerSize = 0;
            if (tiledState.lightingEnabled) {
                games.pixscape.runtime.render.lighting.TiledLayerLightingGeometry lighting = tiledState.lightingMaps.get(entityId);
                if (lighting == null) {
                    lighting = new games.pixscape.runtime.render.lighting.TiledLayerLightingGeometry();
                    tiledState.lightingMaps.put(entityId, lighting);
                }
                lighting.descriptions(tiled.lightingDescriptions);
                if (ensureLighting(lighting, tiled, mSpatialBlocks.getSafe(entityId, null))) {
                    discardAnimations(entityId);
                    tiledState.lightingRevision++;
                    for (TileChunk chunk : map.getChunks()) chunk.dirtyState = TileChunk.DirtyState.FULL;
                }
            }
            currentFaces = null;
            currentTileOrder = null;
            prepareGrid(entityId, tiled, true);
            if (tiled.spatialEnabled || map.spatialEnabled) {
                SpatialBlocksComponent blocks = mSpatialBlocks.getSafe(entityId, null);
                SpatialLayerFaceRuntime runtime = spatialRuntimeRegistry.forLayer(entityId, map);
                runtime.compiled.ensure(blocks);
                runtime.projected.ensure(runtime.compiled, map);
                currentFaces = runtime.projected;
                runtime.tileOrder.ensure(entityId, map, blocks, runtime.compiled);
                currentTileOrder = runtime.tileOrder;
            }
            currentRenderOrder.updateCornerGeometry(currentFaces);
            refreshVisualPaddingIfDirty(map, tiled.atlasTag);
            for (com.badlogic.gdx.utils.IntMap.Values<TileChunk> chunks =
                 map.getChunks(); chunks.hasNext(); ) {
                TileChunk chunk = chunks.next();
                if (chunk.dirtyState == TileChunk.DirtyState.FULL) {
                    rebuildChunk(chunk, map, entityId, tiled.atlasTag);
                } else if (chunk.dirtyState == TileChunk.DirtyState.PARTIAL) {
                    updatePartialChunk(chunk, map, entityId, tiled.atlasTag);
                } else if (chunk.renderMetadataDirty) {
                    recomputeChunkVisualBounds(chunk);
                }
                layerSize += chunk.getRenderableRefCount();
                prepareVariants(map, chunk, tiled.atlasTag);
                preparedPersistentChunkCount++;
            }
            if (currentTileOrder != null && currentTileOrder.needsKeyRefresh()) {
                refreshTileKeys(map, index.layerIndex, currentTileOrder);
            }
            currentRenderOrder.prepare(tiledState);
            preparedTileCount += layerSize;
            largestLayer = Math.max(largestLayer, layerSize);
            if (currentFaces != null) {
                largestAnchorCount = Math.max(largestAnchorCount, currentFaces.anchorCount);
            }
        }
        // Each split contributes a second draw. A currently unsplit image can split later.
        preparedTileCount += tiledState.cornerSplits.size;
        cornerKeys.reset();
        while (cornerKeys.hasNext) {
            if (!tiledState.cornerSplits.containsKey(cornerKeys.next())) {
                preparedTileCount++;
            }
        }
        tiledState.cornerSplits.ensureCapacity(animatedCorners.size);
    }

    // Visit declared images without touching playback, visibility, dirty lists or published UVs.
    private void prepareVariants(TiledLayerData map, TileChunk chunk, String tag) {
        TiledLayerLightingGeometry lighting = tiledState.lightingEnabled ? tiledState.lightingMaps.get(currentMapEntity) : null;
        for (int i = 0; i < chunk.getRenderableRefCount(); i++) {
            int local = chunk.renderableLocalIndices.get(i);
            int asset = chunk.assetIds[local];
            int frames = TileAnimationResolver.frameCount(asset, tileAnimationLookup);
            if (frames <= 1) continue;
            int ref = chunk.renderRefStartIndex + local;
            int gx = chunk.chunkX * map.chunkSize + local % chunk.chunkWidth;
            int gy = chunk.chunkY * map.chunkSize + local / chunk.chunkWidth;
            byte flags = chunk.transformFlags[local];
            int anchor = currentFaces == null ? -1 : currentFaces.anchorForCell(gx, gy);
            int front = anchor < 0 ? -1 : currentFaces.frontCornerFace(anchor);
            CornerFrames cache = front >= 0 && flags == 0 ? cornerFrames(ref, frames) : null;
            if (lighting == null && cache == null) continue;
            LightingSurface displayed = lighting == null ? null : tiledState.lightingSurfaces.get(ref);
            LightingSurface[] variants = null;
            int current = TileAnimationResolver.clampFrameIndex(chunk.getAnimFrameIndex(local), frames);
            // Visit the displayed image last: identical quads can share a receiver but differ in normals.
            for (int step = 1; step <= frames; step++) {
                int slot = (current + step) % frames;
                int visual = TileAnimationResolver.resolveVisualAssetId(asset, slot, tileAnimationLookup);
                AtlasAssetBinding binding = atlasRuntimeService.resolveBinding(visual, tag);
                RuntimeTilesetProfile profile = tilesetProfiles.profileForTileAsset(visual);
                if (binding == null || profile == null) continue;
                AtlasRegionMetadata image = binding.metadata();
                TileQuadTransforms.buildSpriteQuad(map, gx, gy, image.pixelWidth(), image.pixelHeight(), profile, flags, tmpQuad);
                LightingSurface surface = null;
                if (lighting != null) {
                    surface = lighting.receiver(map, gx, gy, asset, flags, tmpQuad);
                    surface.ownerEntity = currentMapEntity;
                    surface.normalMap = atlasRuntimeService.resolveNormal(visual, tag);
                    if (surface != displayed && (surface.shadowCaster || displayed.shadowCaster)) {
                        if (variants == null) variants = new LightingSurface[frames];
                        variants[slot] = surface;
                    }
                }
                if (cache != null) {
                    cache.resolve(slot, currentFaces, front, tmpQuad, image, surface);
                }
            }
            if (variants != null) {
                variants[current] = displayed;
                casterVariants.put(ref, variants);
                if (!varyingCasters.containsKey(ref)) tiledState.lightingRevision++;
                varyingCasters.put(ref, currentMapEntity);
            } else {
                casterVariants.remove(ref);
                if (varyingCasters.remove(ref, -1) >= 0) tiledState.lightingRevision++;
            }
        }
    }

    public int preparedPersistentChunkCount() {
        return preparedPersistentChunkCount;
    }

    public int persistentChunkCompilationCount() {
        return persistentChunkCompilationCount;
    }

    private void updatePartialChunk(TileChunk chunk,
                                    TiledLayerData map,
                                    int entityId,
                                    String atlasTag) {

        persistentChunkCompilationCount++;

        int layerIndex = mEntityIndex.get(entityId).layerIndex;

        for (int i = 0; i < chunk.dirtyLocalIndices.size; i++) {

            int localIndex = chunk.dirtyLocalIndices.get(i);
            int tiledRenderRef = chunk.renderRefStartIndex + localIndex;

            int lx = localIndex % chunk.chunkWidth;
            int ly = localIndex / chunk.chunkWidth;

            int gx = chunk.chunkX * map.chunkSize + lx;
            int gy = chunk.chunkY * map.chunkSize + ly;

            writeTileSlot(
                    chunk,
                    localIndex,
                    tiledRenderRef,
                    gx,
                    gy,
                    chunk.assetIds[localIndex],
                    chunk.transformFlags[localIndex],
                    map,
                    atlasTag,
                    layerIndex
            );
        }

        chunk.dirtyLocalIndices.clear();
        chunk.dirtyState = TileChunk.DirtyState.CLEAN;
        chunk.contentDirty = false;
        recomputeChunkVisualBounds(chunk);
    }

    private transient Runnable chunkRefVisitObserver;

    void setChunkRefVisitObserver(Runnable observer) {
        chunkRefVisitObserver = observer;
    }

    private void ensureChunkRenderRefs(TileChunk chunk) {
        if (chunkRefVisitObserver != null) chunkRefVisitObserver.run();
        int cellCount = chunk.cellCount();
        if (chunk.renderRefStartIndex < 0 || chunk.renderRefCount != cellCount) {
            chunk.renderRefStartIndex = currentRenderOrder.reserveChunk(tiledState, cellCount);
            chunk.renderRefCount = cellCount;
        }
    }

    private void computeMapViewBounds(int layerIndex) {
        displayOffsetResolver.resolveEntity(world, currentMapEntity, layerIndex, mapDisplayOffset);
        // Tile refs remain in authored map space until frame extraction shifts
        // the atomic Map group into display space. Invert that one group offset
        // once to query authored chunks against the display camera viewport.
        if (!view.bounded) {
            mapViewBounds.set(-Float.MAX_VALUE, -Float.MAX_VALUE, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
            return;
        }
        mapViewBounds.set(view.minX - mapDisplayOffset.x, view.minY - mapDisplayOffset.y,
                view.maxX - view.minX, view.maxY - view.minY);
    }

    private void hideChunksOutsideCurrentWindow(TiledLayerData map,
                                                int currentMinCx,
                                                int currentMaxCx,
                                                int currentMinCy,
                                                int currentMaxCy) {
        if (!map.hasPreviousChunkWindow) return;

        int prevMinCx = map.previousChunkMinX;
        int prevMaxCx = map.previousChunkMaxX;
        int prevMinCy = map.previousChunkMinY;
        int prevMaxCy = map.previousChunkMaxY;

        for (int cy = prevMinCy; cy <= prevMaxCy; cy++) {
            for (int cx = prevMinCx; cx <= prevMaxCx; cx++) {
                if (cx >= currentMinCx && cx <= currentMaxCx
                        && cy >= currentMinCy && cy <= currentMaxCy) {
                    continue;
                }

                TileChunk chunk = map.getChunk(cx, cy);
                if (chunk == null || !chunk.visibleLastFrame) continue;

                hideChunkSlots(chunk);
                chunk.visibleLastFrame = false;
                hiddenChunkCount++;
            }
        }
    }

    private void computeChunkWindow(TiledLayerData map, int[] outWindow) {
        if (!view.bounded) {
            outWindow[0] = outWindow[2] = 0;
            outWindow[1] = map.getChunksX() - 1;
            outWindow[3] = map.getChunksY() - 1;
            return;
        }
        int minTx = Integer.MAX_VALUE;
        int maxTx = Integer.MIN_VALUE;
        int minTy = Integer.MAX_VALUE;
        int maxTy = Integer.MIN_VALUE;

        float queryMinX = mapViewBounds.x - map.visualPaddingRight;
        float queryMaxX = mapViewBounds.x + mapViewBounds.width + map.visualPaddingLeft;
        float queryMinY = mapViewBounds.y - map.visualPaddingTop;
        float queryMaxY = mapViewBounds.y + mapViewBounds.height + map.visualPaddingBottom;

        int tx = map.worldToTileX(queryMinX, queryMinY);
        int ty = map.worldToTileY(queryMinX, queryMinY);
        minTx = Math.min(minTx, tx);
        maxTx = Math.max(maxTx, tx);
        minTy = Math.min(minTy, ty);
        maxTy = Math.max(maxTy, ty);

        tx = map.worldToTileX(queryMaxX, queryMinY);
        ty = map.worldToTileY(queryMaxX, queryMinY);
        minTx = Math.min(minTx, tx);
        maxTx = Math.max(maxTx, tx);
        minTy = Math.min(minTy, ty);
        maxTy = Math.max(maxTy, ty);

        tx = map.worldToTileX(queryMinX, queryMaxY);
        ty = map.worldToTileY(queryMinX, queryMaxY);
        minTx = Math.min(minTx, tx);
        maxTx = Math.max(maxTx, tx);
        minTy = Math.min(minTy, ty);
        maxTy = Math.max(maxTy, ty);

        tx = map.worldToTileX(queryMaxX, queryMaxY);
        ty = map.worldToTileY(queryMaxX, queryMaxY);
        minTx = Math.min(minTx, tx);
        maxTx = Math.max(maxTx, tx);
        minTy = Math.min(minTy, ty);
        maxTy = Math.max(maxTy, ty);

        // Conservative expansion avoids edge misses; overlap test filters extras.
        int tilePadding = 1;
        minTx -= tilePadding;
        minTy -= tilePadding;
        maxTx += tilePadding;
        maxTy += tilePadding;

        int clampedMinTx = clamp(minTx, 0, map.mapWidth - 1);
        int clampedMaxTx = clamp(maxTx, 0, map.mapWidth - 1);
        int clampedMinTy = clamp(minTy, 0, map.mapHeight - 1);
        int clampedMaxTy = clamp(maxTy, 0, map.mapHeight - 1);

        int minCx = clampedMinTx / map.chunkSize;
        int maxCx = clampedMaxTx / map.chunkSize;
        int minCy = clampedMinTy / map.chunkSize;
        int maxCy = clampedMaxTy / map.chunkSize;

        minCx = clamp(minCx, 0, map.getChunksX() - 1);
        maxCx = clamp(maxCx, 0, map.getChunksX() - 1);
        minCy = clamp(minCy, 0, map.getChunksY() - 1);
        maxCy = clamp(maxCy, 0, map.getChunksY() - 1);

        outWindow[0] = Math.min(minCx, maxCx);
        outWindow[1] = Math.max(minCx, maxCx);
        outWindow[2] = Math.min(minCy, maxCy);
        outWindow[3] = Math.max(minCy, maxCy);
    }

    private static int clamp(int value, int min, int max) {
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }

    private void refreshVisualPaddingIfDirty(TiledLayerData map, String atlasTag) {
        if (!map.visualBoundsDirty) return;

        map.updateAllChunkBounds();

        float left = 0f;
        float right = 0f;
        float top = 0f;
        float bottom = 0f;

        for (int cy = 0; cy < map.getChunksY(); cy++) {
            for (int cx = 0; cx < map.getChunksX(); cx++) {
                TileChunk chunk = map.getChunk(cx, cy);
                if (chunk == null) continue;

                for (int ly = 0; ly < chunk.chunkHeight; ly++) {
                    for (int lx = 0; lx < chunk.chunkWidth; lx++) {
                        int localIndex = ly * chunk.chunkWidth + lx;
                        int assetId = chunk.assetIds[localIndex];
                        if (assetId <= 0) continue;

                        int frameIndex = chunk.getAnimFrameIndex(localIndex);
                        int visualAssetId = TileAnimationResolver.resolveVisualAssetId(
                                assetId,
                                frameIndex,
                                tileAnimationLookup
                        );

                        AtlasAssetBinding binding =
                                atlasRuntimeService.resolveBinding(visualAssetId, atlasTag);
                        if (binding == null) continue;
                        AtlasRegionMetadata metadata = binding.metadata();

                        int gx = chunk.chunkX * map.chunkSize + lx;
                        int gy = chunk.chunkY * map.chunkSize + ly;
                        RuntimeTilesetProfile profile = tilesetProfiles.profileForTileAsset(visualAssetId);
                        if (profile == null) {
                            reportMissingProfileOnce(visualAssetId, assetId, atlasTag);
                            continue;
                        }

                        TileQuadTransforms.buildSpriteQuad(
                                map,
                                gx,
                                gy,
                                metadata.pixelWidth(),
                                metadata.pixelHeight(),
                                profile,
                                chunk.transformFlags[localIndex],
                                tmpQuad
                        );
                        TileProfilePlacement.computeSpriteBounds(tmpQuad, tmpSpriteBounds);

                        float cellX = map.tileToWorldX(gx, gy);
                        float cellY = map.tileToWorldY(gx, gy);
                        float cellRight = cellX + map.tileWidth;
                        float cellTop = cellY + map.tileHeight;

                        left = Math.max(left, cellX - tmpSpriteBounds[0]);
                        right = Math.max(right, tmpSpriteBounds[2] - cellRight);
                        bottom = Math.max(bottom, cellY - tmpSpriteBounds[1]);
                        top = Math.max(top, tmpSpriteBounds[3] - cellTop);
                    }
                }
            }
        }

        map.setVisualPadding(left, right, top, bottom);
    }

    private void hideChunkSlots(TileChunk chunk) {
        // Visibility is frame-local through TiledRenderState.visibleRefs.
        // Keep persistent ref render data intact so clean chunks can reappear
        // without a rebuild.
    }

    private int classifyChunk(TileChunk chunk) {
        if (chunk == null || !chunk.hasVisualBounds || chunk.getRenderableRefCount() == 0) {
            return CHUNK_OUTSIDE;
        }

        float viewMinX = mapViewBounds.x;
        float viewMinY = mapViewBounds.y;
        float viewMaxX = mapViewBounds.x + mapViewBounds.width;
        float viewMaxY = mapViewBounds.y + mapViewBounds.height;

        if (!boundsOverlap(
                chunk.visualMinX,
                chunk.visualMinY,
                chunk.visualMaxX,
                chunk.visualMaxY,
                viewMinX,
                viewMinY,
                viewMaxX,
                viewMaxY)) {
            return CHUNK_OUTSIDE;
        }

        if (viewMinX <= chunk.visualMinX
                && viewMaxX >= chunk.visualMaxX
                && viewMinY <= chunk.visualMinY
                && viewMaxY >= chunk.visualMaxY) {
            return CHUNK_FULLY_INSIDE;
        }

        return CHUNK_PARTIAL;
    }

    private void publishFullyInsideChunk(TileChunk chunk) {
        int count = chunk.getRenderableRefCount();
        tiledState.cullingRenderableRefsConsidered += count;
        tiledState.cullingRenderableRefsVisible += count;

        for (int i = 0; i < count; i++) {
            tiledState.addVisibleRef(chunk.renderRefStartIndex + chunk.renderableLocalIndices.get(i));
        }
    }

    private void publishPartialChunk(TileChunk chunk) {
        int count = chunk.getRenderableRefCount();
        tiledState.cullingRenderableRefsConsidered += count;

        float viewMinX = mapViewBounds.x;
        float viewMinY = mapViewBounds.y;
        float viewMaxX = mapViewBounds.x + mapViewBounds.width;
        float viewMaxY = mapViewBounds.y + mapViewBounds.height;

        for (int i = 0; i < count; i++) {
            int ref = chunk.renderRefStartIndex + chunk.renderableLocalIndices.get(i);
            float minX = min4(tiledState.x1[ref], tiledState.x2[ref], tiledState.x3[ref], tiledState.x4[ref]);
            float maxX = max4(tiledState.x1[ref], tiledState.x2[ref], tiledState.x3[ref], tiledState.x4[ref]);
            float minY = min4(tiledState.y1[ref], tiledState.y2[ref], tiledState.y3[ref], tiledState.y4[ref]);
            float maxY = max4(tiledState.y1[ref], tiledState.y2[ref], tiledState.y3[ref], tiledState.y4[ref]);

            if (boundsOverlap(minX, minY, maxX, maxY, viewMinX, viewMinY, viewMaxX, viewMaxY)) {
                tiledState.addVisibleRef(ref);
                tiledState.cullingRenderableRefsVisible++;
            } else {
                tiledState.cullingRenderableRefsCulled++;
            }
        }
    }

    private void recomputeChunkVisualBounds(TileChunk chunk) {
        int count = chunk.getRenderableRefCount();
        if (count == 0 || chunk.renderRefStartIndex < 0) {
            chunk.hasVisualBounds = false;
            chunk.renderMetadataDirty = false;
            return;
        }

        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;

        for (int i = 0; i < count; i++) {
            int ref = chunk.renderRefStartIndex + chunk.renderableLocalIndices.get(i);

            float refMinX = min4(tiledState.x1[ref], tiledState.x2[ref], tiledState.x3[ref], tiledState.x4[ref]);
            float refMaxX = max4(tiledState.x1[ref], tiledState.x2[ref], tiledState.x3[ref], tiledState.x4[ref]);
            float refMinY = min4(tiledState.y1[ref], tiledState.y2[ref], tiledState.y3[ref], tiledState.y4[ref]);
            float refMaxY = max4(tiledState.y1[ref], tiledState.y2[ref], tiledState.y3[ref], tiledState.y4[ref]);

            if (refMinX < minX) minX = refMinX;
            if (refMaxX > maxX) maxX = refMaxX;
            if (refMinY < minY) minY = refMinY;
            if (refMaxY > maxY) maxY = refMaxY;
        }

        chunk.visualMinX = minX;
        chunk.visualMinY = minY;
        chunk.visualMaxX = maxX;
        chunk.visualMaxY = maxY;
        chunk.hasVisualBounds = true;
        chunk.renderMetadataDirty = false;
    }

    private static boolean boundsOverlap(float minX,
                                         float minY,
                                         float maxX,
                                         float maxY,
                                         float otherMinX,
                                         float otherMinY,
                                         float otherMaxX,
                                         float otherMaxY) {
        return minX < otherMaxX
                && maxX > otherMinX
                && minY < otherMaxY
                && maxY > otherMinY;
    }

    private static float min4(float a, float b, float c, float d) {
        return Math.min(Math.min(a, b), Math.min(c, d));
    }

    private static float max4(float a, float b, float c, float d) {
        return Math.max(Math.max(a, b), Math.max(c, d));
    }

    private void rebuildChunk(TileChunk chunk,
                              TiledLayerData map,
                              int entityId,
                              String atlasTag) {

        persistentChunkCompilationCount++;
        currentRenderOrder.invalidate();

        int layerIndex = mEntityIndex.get(entityId).layerIndex;

        chunk.clearRenderableRefs();

        // Slot storage remains row-major.
        // The final visual order is ensured by the sortKey:
        // - ORTHO: stable order of slots
        // - ISO: z = gx + gy, tie = gx
        for (int ly = 0; ly < chunk.chunkHeight; ly++) {
            for (int lx = 0; lx < chunk.chunkWidth; lx++) {

                int localIndex = ly * chunk.chunkWidth + lx;
                int tiledRenderRef = chunk.renderRefStartIndex + localIndex;

                int gx = chunk.chunkX * map.chunkSize + lx;
                int gy = chunk.chunkY * map.chunkSize + ly;

                writeTileSlot(
                        chunk,
                        localIndex,
                        tiledRenderRef,
                        gx,
                        gy,
                        chunk.assetIds[localIndex],
                        chunk.transformFlags[localIndex],
                        map,
                        atlasTag,
                        layerIndex
                );
            }
        }

        chunk.contentDirty = false;
        chunk.dirtyLocalIndices.clear();
        chunk.dirtyState = TileChunk.DirtyState.CLEAN;
        recomputeChunkVisualBounds(chunk);
    }

    private games.pixscape.runtime.spatial.SpatialProjectedFaceCache currentFaces;

    private void writeTileSlot(TileChunk chunk,
                               int localIndex,
                               int tiledRenderRef,
                               int gx,
                               int gy,
                               int assetId,
                               byte transformFlags,
                               TiledLayerData map,
                               String atlasTag,
                               int layerIndex) {

        if (assetId <= 0) {
            if (tiledState.enabled[tiledRenderRef]) currentRenderOrder.invalidate();
            animatedCorners.remove(tiledRenderRef);
            varyingCasters.remove(tiledRenderRef, -1);
            casterVariants.remove(tiledRenderRef);
            tiledState.disableRef(tiledRenderRef);
            chunk.setRenderableLocalIndex(localIndex, false);
            return;
        }

        int frameIndex = chunk.getAnimFrameIndex(localIndex);

        int visualAssetId = TileAnimationResolver.resolveVisualAssetId(
                assetId,
                frameIndex,
                tileAnimationLookup
        );

        AtlasAssetBinding binding =
                atlasRuntimeService.resolveBinding(visualAssetId, atlasTag);

        if (binding == null) {
            if (tiledState.enabled[tiledRenderRef]) currentRenderOrder.invalidate();
            animatedCorners.remove(tiledRenderRef);
            varyingCasters.remove(tiledRenderRef, -1);
            casterVariants.remove(tiledRenderRef);
            tiledState.disableRef(tiledRenderRef);
            chunk.setRenderableLocalIndex(localIndex, false);
            return;
        }
        AtlasRegionMetadata metadata = binding.metadata();

        RuntimeTilesetProfile profile = tilesetProfiles.profileForTileAsset(visualAssetId);
        if (profile == null) {
            if (tiledState.enabled[tiledRenderRef]) currentRenderOrder.invalidate();
            reportMissingProfileOnce(visualAssetId, assetId, atlasTag);
            animatedCorners.remove(tiledRenderRef);
            varyingCasters.remove(tiledRenderRef, -1);
            casterVariants.remove(tiledRenderRef);
            tiledState.disableRef(tiledRenderRef);
            chunk.setRenderableLocalIndex(localIndex, false);
            return;
        }

        TileQuadTransforms.buildSpriteQuad(
                map,
                gx,
                gy,
                metadata.pixelWidth(),
                metadata.pixelHeight(),
                profile,
                transformFlags,
                tmpQuad
        );

        int z = 0;
        int tie = 0;

        // Tiled-compatible isometric depth: farther cells must render first,
        // so depth is the negative diagonal index.
        if (map.projection == TiledProjection.ISO) {
            z = clampSortZ(-(gx + gy));
            tie = clampSortTie(gx);
        }

        long sortKey;
        if (currentTileOrder != null) {
            int rank = currentTileOrder.rank(gx, gy);
            if (rank < 0) throw missingRequiredRank(map, gx, gy, assetId, layerIndex,
                    "missing-during-slot-write");
            sortKey = SortKey64.packLocalForBlendOrder30(defaultShaderIdx, BlendMode.ALPHA.id, layerIndex, rank);
        } else {
            sortKey = SortKey64.packLocalForBlend(defaultShaderIdx, BlendMode.ALPHA.id, layerIndex, z, tie);
        }

        // Admission must complete before publishing any quad, binding or renderable flag.
        TiledLayerLightingGeometry lighting = tiledState.lightingEnabled ? tiledState.lightingMaps.get(currentMapEntity) : null;
        LightingSurface surface = lighting == null ? null
                : lighting.receiver(map, gx, gy, assetId, transformFlags, tmpQuad);
        games.pixscape.runtime.service.NormalMapBinding normal = lighting == null ? null
                : atlasRuntimeService.resolveNormal(visualAssetId, atlasTag);
        if (!tiledState.enabled[tiledRenderRef] || tiledState.textureHandle[tiledRenderRef] != metadata.textureHandle()
                || tiledState.layerIndex[tiledRenderRef] != layerIndex
                || tiledState.sortKey[tiledRenderRef] != sortKey) {
            currentRenderOrder.invalidate();
        }
        tiledState.setLocalRenderDataForRef(
                tiledRenderRef,
                metadata.textureHandle(),
                defaultShaderIdx,
                BlendMode.ALPHA.id,
                layerIndex,
                0,
                0,
                sortKey,
                tmpQuad[0],
                tmpQuad[1],
                tmpQuad[2],
                tmpQuad[3],
                tmpQuad[4],
                tmpQuad[5],
                tmpQuad[6],
                tmpQuad[7],
                metadata.u1(),
                metadata.v1(),
                metadata.u2(),
                metadata.v2(),
                Color.WHITE.toFloatBits(),
                1f,
                RenderRepeatFlags.NONE
        );
        int anchor = currentFaces == null ? -1 : currentFaces.anchorForCell(gx, gy);
        if (surface != null) {
            surface.ownerEntity = currentMapEntity;
            surface.normalMap = normal;
        }
        int front = anchor < 0 ? -1 : currentFaces.frontCornerFace(anchor);
        int frames = TileAnimationResolver.frameCount(assetId, tileAnimationLookup);
        TileCornerSplit split = null;
        if (front >= 0 && transformFlags == 0 && frames > 1) {
            CornerFrames cache = cornerFrames(tiledRenderRef, frames);
            int slot = TileAnimationResolver.clampFrameIndex(frameIndex, frames);
            split = cache.resolve(slot, currentFaces, front, tmpQuad, metadata, surface);
        } else {
            animatedCorners.remove(tiledRenderRef);
            if (front >= 0 && transformFlags == 0) {
                split = TileCornerSplit.prepare(currentFaces, front, tmpQuad, metadata.v1(), metadata.v2(), surface);
            }
        }
        if (split == null) {
            tiledState.cornerSplits.remove(tiledRenderRef);
        } else {
            tiledState.cornerSplits.put(tiledRenderRef, split);
        }
        chunk.setRenderableLocalIndex(localIndex, true);
        if (lighting != null) {
            LightingSurface previous = tiledState.lightingSurfaces.put(tiledRenderRef, surface);
            if (frames <= 1) {
                casterVariants.remove(tiledRenderRef);
                if (varyingCasters.remove(tiledRenderRef, -1) >= 0 || previous != surface) {
                    tiledState.lightingRevision++;
                }
            } else if (previous == null || previous.ownerEntity != currentMapEntity) {
                tiledState.lightingRevision++;
            } else if (previous != surface && (previous.shadowCaster || surface.shadowCaster)
                    && !varyingCasters.containsKey(tiledRenderRef)) {
                // Only changing silhouettes leave the static broad phase. UV-only changes
                // keep the same physical receiver and the same indexed caster.
                varyingCasters.put(tiledRenderRef, currentMapEntity);
                tiledState.lightingRevision++;
            }
        }
        chunk.markRenderMetadataDirty();
    }

    private CornerFrames cornerFrames(int ref, int frames) {
        CornerFrames cache = animatedCorners.get(ref);
        if (cache == null || cache.owner != currentMapEntity || cache.slots.length != frames) {
            cache = new CornerFrames(currentMapEntity, frames);
            animatedCorners.put(ref, cache);
        }
        return cache;
    }

    private final IntMap<LightingSurface[]> casterVariants = new IntMap<>();

    LightingSurface[] casterVariants(int ref) {
        return casterVariants.get(ref);
    }

    private final IntMap<CornerFrames> animatedCorners = new IntMap<>();
    // A cached Entries iterator would keep its last CornerFrames alive after removal.
    private final IntMap.Keys cornerKeys = new IntMap.Keys(animatedCorners);
    private final IntIntMap varyingCasters = new IntIntMap();

    boolean hasVaryingCaster(int ref) {
        return varyingCasters.containsKey(ref);
    }

    // Cold layer removal. Render refs are local to the lifetime of the tiled domain.
    private void discardAnimations(int owner) {
        cornerKeys.reset();
        while (cornerKeys.hasNext) {
            if (animatedCorners.get(cornerKeys.next()).owner == owner) {
                cornerKeys.remove();
            }
        }
        IntIntMap.Entries casters = varyingCasters.entries();
        while (casters.hasNext()) {
            IntIntMap.Entry caster = casters.next();
            if (caster.value == owner) {
                casterVariants.remove(caster.key);
                casters.remove();
            }
        }
    }

    /** One replaceable result per declared frame. No history of edits or atlas publications. */
    private static final class CornerFrames {
        final int owner;
        final Corner[] slots;

        CornerFrames(int owner, int count) {
            this.owner = owner;
            slots = new Corner[count];
        }

        TileCornerSplit resolve(int slot, games.pixscape.runtime.spatial.SpatialProjectedFaceCache faces,
                                int front, float[] quad, AtlasRegionMetadata image, LightingSurface surface) {
            Corner entry = slots[slot];
            float slope = faces.slope[front];
            float top = faces.intercept[front] + faces.faceHeight[front];
            // U is taken directly from the current native quad. Only V is baked into the pieces.
            if (entry == null || entry.surface != surface || entry.slope != slope || entry.top != top
                    || entry.v1 != image.v1() || entry.v2 != image.v2() || !entry.matches(quad)) {
                entry = new Corner();
                entry.surface = surface;
                entry.slope = slope;
                entry.top = top;
                entry.v1 = image.v1();
                entry.v2 = image.v2();
                System.arraycopy(quad, 0, entry.quad, 0, 8);
                entry.split = TileCornerSplit.prepare(faces, front, quad, entry.v1, entry.v2, surface);
                slots[slot] = entry;
            }
            if (entry.split != null && surface != null) {
                entry.split.front.receiver.normalMap = surface.normalMap;
                entry.split.back.receiver.normalMap = surface.normalMap;
            }
            return entry.split;
        }
    }

    private static final class Corner {
        final float[] quad = new float[8];
        float slope, top, v1, v2;
        LightingSurface surface;
        TileCornerSplit split;

        boolean matches(float[] other) {
            for (int i = 0; i < 8; i++) {
                if (quad[i] != other[i]) {
                    return false;
                }
            }
            return true;
        }
    }

    private void reportMissingProfileOnce(int visualAssetId, int logicalAssetId, String atlasTag) {
        if (visualAssetId <= 0 || reportedMissingProfileTileAssetIds.contains(visualAssetId)) {
            return;
        }
        reportedMissingProfileTileAssetIds.add(visualAssetId);

        String message = "Missing tileset profile for tile asset " + visualAssetId
                + " (logical tile asset " + logicalAssetId
                + ", atlasTag " + (atlasTag != null ? atlasTag : "<none>") + ")";
        if (Gdx.app != null) {
            Gdx.app.error("RenderTiledSyncSystem", message);
        } else {
            System.err.println("[RenderTiledSyncSystem] " + message);
        }
    }

    private static int clampSortZ(int value) {
        if (value < -32768) return -32768;
        if (value > 32767) return 32767;
        return value;
    }

    private static int clampSortTie(int value) {
        if (value < 0) return 0;
        return value;
    }

    private void refreshTileKeys(TiledLayerData map, int layerIndex, SpatialTileOrderCache order) {
        for (com.badlogic.gdx.utils.IntMap.Values<TileChunk> values = map.getChunks(); values.hasNext(); ) {
            TileChunk chunk = values.next();
            if (chunk.renderRefStartIndex < 0) continue;
            for (int local = 0; local < chunk.cellCount(); local++) {
                if (chunk.assetIds[local] <= 0) continue;
                int ref = chunk.renderRefStartIndex + local;
                if (ref < 0 || ref >= tiledState.getRefCount() || !tiledState.enabled[ref]) continue;
                int gx = chunk.chunkX * map.chunkSize + local % chunk.chunkWidth;
                int gy = chunk.chunkY * map.chunkSize + local / chunk.chunkWidth;
                int rank = order.rank(gx, gy);
                if (rank < 0) {
                    throw missingRequiredRank(map, gx, gy, chunk.assetIds[local], layerIndex,
                            "missing-during-key-refresh");
                }
                TextureRegistry.checkHandleRange(tiledState.textureHandle[ref]);
                long key = SortKey64.packLocalForBlendOrder30(
                        tiledState.shader[ref], tiledState.blend[ref],
                        layerIndex, rank);
                if (key != tiledState.sortKey[ref] || layerIndex != tiledState.layerIndex[ref]) {
                    currentRenderOrder.invalidate();
                }
                tiledState.layerIndex[ref] = layerIndex;
                tiledState.sortKey[ref] = key;
            }
        }
        order.markKeysApplied();
    }

    private SpatialTileSyncInvariantException missingRequiredRank(TiledLayerData map,
                                                                  int gx,
                                                                  int gy,
                                                                  int assetId,
                                                                  int layerIndex,
                                                                  String lookupState) {
        int chunkX = map.chunkSize > 0 ? gx / map.chunkSize : -1;
        int chunkY = map.chunkSize > 0 ? gy / map.chunkSize : -1;
        PixscapeIdentityComponent identity = mIdentity.getSafe(currentMapEntity, null);
        String layerName = identity != null && identity.name != null ? identity.name : "<unnamed>";
        int owner = currentTileOrder != null ? currentTileOrder.ownerBlockId(gx, gy) : 0;
        int anchor = currentTileOrder != null ? currentTileOrder.anchorStructureId(gx, gy) : 0;
        boolean spatialLayer = mTiled.get(currentMapEntity).spatialEnabled || map.spatialEnabled;
        return new SpatialTileSyncInvariantException("Spatial tiled sync could not resolve canonical rank: cell=("
                + gx + "," + gy + "), mapEntity=" + currentMapEntity + ", mapName=" + layerName
                + ", layerIndex=" + layerIndex + ", chunk=(" + chunkX + "," + chunkY + ")"
                + ", tileAssetId=" + assetId + ", spatialLayer=" + spatialLayer
                + ", projection=" + map.projection + ", mapRevision=" + map.contentStateRevision()
                + ", tileOrderRevision=" + (currentTileOrder != null ? currentTileOrder.orderRevision() : -1)
                + ", ownerBlockId=" + (owner != 0 ? owner + " (lowest linked ID)" : "<none>")
                + ", anchorStructureId=" + describeAnchor(gx, gy, anchor)
                + ", explicitSpatialMetadata=" + map.hasTileSpatialOverride(gx, gy)
                + ", canonicalRankState=" + lookupState + ".");
    }

    private String describeAnchor(int gx, int gy, int sample) {
        // Projected memberships retain contributors even when the order merged equal segments.
        int anchor = currentFaces == null ? -1 : currentFaces.anchorForCell(gx, gy);
        if (anchor >= 0) {
            for (int i = currentFaces.anchorMembershipHead[anchor]; i >= 0; i = currentFaces.membershipNext[i]) {
                int id = currentFaces.faceStructureId[currentFaces.membershipFace[i]];
                if (sample == 0) {
                    sample = id;
                } else if (sample != id) {
                    return "<multiple, including " + Math.min(sample, id) + " and " + Math.max(sample, id) + ">";
                }
            }
        }
        return sample != 0 ? String.valueOf(sample) : "<none>";
    }

    private void prepareGrid(int entityId, TiledLayerComponent tiled, boolean admitAll) {
        currentRenderOrder = tiledState.prepareOrderForLayer(entityId, tiled.data);
        boolean replaced = currentRenderOrder.beginGrid(tiledState);
        if (admitAll) {
            ensureAllChunkRenderRefs(tiled.data);
        }
        if (!replaced) {
            return;
        }
        if (tiled.spatialEnabled || tiled.data.spatialEnabled) {
            spatialRuntimeRegistry.forLayer(entityId, tiled.data).projected.rebindAnchors(tiled.data);
        } else {
            spatialRuntimeRegistry.remove(entityId);
        }
    }

    private void ensureAllChunkRenderRefs(TiledLayerData map) {
        for (com.badlogic.gdx.utils.IntMap.Values<TileChunk> values = map.getChunks(); values.hasNext(); ) {
            ensureChunkRenderRefs(values.next());
        }
    }

    public void setAnimatedTileLookup(TileAnimationLookup tileAnimationLookup) {
        this.tileAnimationLookup = tileAnimationLookup != null ? tileAnimationLookup : assetId -> null;
        for (TiledLayerLightingGeometry lighting : tiledState.lightingMaps.values()) lighting.invalidate();
    }

    @Override
    protected void end() {
        if (profiling) {
            profiler.end(SystemProfilePhases.RENDER_TILED_SYNC, profileStartNs);
            profiling = false;
        }
    }

    public void setSystemProfiler(SystemProfiler profiler) {
        this.profiler = SystemProfilers.orDisabled(profiler);
    }
}
