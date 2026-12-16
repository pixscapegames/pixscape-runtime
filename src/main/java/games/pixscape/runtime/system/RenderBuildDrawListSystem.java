package games.pixscape.runtime.system;

import com.artemis.Aspect;
import com.artemis.BaseSystem;
import com.artemis.ComponentMapper;
import com.artemis.EntitySubscription;
import com.artemis.annotations.SkipWire;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.physics.PhysicsShapesComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.hierarchy.GameObjectCompositionState;
import games.pixscape.runtime.hierarchy.GameObjectTopologyState;
import games.pixscape.runtime.profiling.ProfiledSystem;
import games.pixscape.runtime.profiling.SystemProfilePhases;
import games.pixscape.runtime.profiling.SystemProfiler;
import games.pixscape.runtime.profiling.SystemProfilers;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.batch.performance.RenderStats;

import java.util.Arrays;

public final class RenderBuildDrawListSystem extends BaseSystem implements ProfiledSystem {
    private final DynamicEntityRenderState ecsState;
    @SkipWire
    private Runnable drawing;

    /** INTERNAL one-shot producer boundary, armed only by a normal engine render. */
    public void setFrameDrawing(Runnable drawing) {
        this.drawing = drawing;
    }
    private final TiledRenderState tiledState;
    private final VfxRenderState vfxState;
    private final LayerStateSOA layerState;
    private final DrawList drawList;
    private final RenderStats stats;

    private final int ecsEndExclusive;
    private final int vfxStartInclusive;
    private final int vfxEndExclusive;
    private ComponentMapper<TransformComponent> mTransform;
    private ComponentMapper<OrientedBoundsComponent> mBounds;
    private ComponentMapper<RenderMaterialComponent> mMaterial;
    private ComponentMapper<TextureRegionComponent> mTextureRegion;
    private ComponentMapper<VisibilityComponent> mVisibility;
    private ComponentMapper<PhysicsBodyComponent> mBody;
    private ComponentMapper<PhysicsShapesComponent> mShapes;
    private ComponentMapper<SpatialRepresentationComponent> mSpatialRepresentation;
    private EntitySubscription allEntities;
    private ComponentMapper<GameObjectComponent> mGameObject;
    private ComponentMapper<GameObjectMemberComponent> mGameObjectMember;
    private ComponentMapper<PixscapeIdentityComponent> mIdentity;
    private ComponentMapper<EntityIndexComponent> mEntityIndex;
    @SkipWire
    private GameObjectHierarchySystem hierarchySystem;
    @SkipWire
    private GameObjectCompositionSystem compositionSystem;
    private boolean[] rootsWithRenderWork = new boolean[16];
    private int vfxPeakCapacity;
    private SystemProfiler profiler = SystemProfilers.DISABLED;

    public RenderBuildDrawListSystem(DynamicEntityRenderState ecsState,
                                     TiledRenderState tiledState,
                                     LayerStateSOA layerState,
                                     DrawList drawList,
                                     RenderStats stats,
                                     int ecsEndExclusive,
                                     int vfxStartInclusive,
                                     int vfxEndExclusive) {
        this(ecsState, tiledState, null, layerState, drawList, stats, ecsEndExclusive, vfxStartInclusive, vfxEndExclusive);
    }

    public RenderBuildDrawListSystem(DynamicEntityRenderState ecsState,
                                     TiledRenderState tiledState,
                                     VfxRenderState vfxState,
                                     LayerStateSOA layerState,
                                     DrawList drawList,
                                     RenderStats stats,
                                     int ecsEndExclusive,
                                     int vfxStartInclusive,
                                     int vfxEndExclusive) {
        this.ecsState = ecsState;
        this.tiledState = tiledState;
        this.vfxState = vfxState;
        this.layerState = layerState;
        this.drawList = drawList;
        this.stats = stats;
        this.ecsEndExclusive = ecsEndExclusive;
        this.vfxStartInclusive = vfxStartInclusive;
        this.vfxEndExclusive = vfxEndExclusive;
    }

    @Override
    protected void initialize() {
        allEntities = world.getAspectSubscriptionManager().get(Aspect.all());
        hierarchySystem = world.getSystem(GameObjectHierarchySystem.class);
        compositionSystem = world.getSystem(GameObjectCompositionSystem.class);
        if (vfxState != null) {
            CullingSystem culling = world.getSystem(CullingSystem.class);
            RenderExtractFrameQueueSystem extraction = world.getSystem(RenderExtractFrameQueueSystem.class);
            vfxState.admission.configure(culling == null ? null : culling.frameView(),
                    extraction == null ? null : extraction.layerOffsets(), layerState,
                    vfxEndExclusive - vfxStartInclusive);
        }
    }

    @Override
    protected void begin() {
        drawList.clear();
        stats.reset();
        Arrays.fill(rootsWithRenderWork, false);
    }

    @Override
    protected void processSystem() {
        if (profiler.enabled()) {
            long startNs = profiler.begin(SystemProfilePhases.RENDER_BUILD_DRAW_LIST);
            try {
                processSystemInternal();
            } finally {
                profiler.end(SystemProfilePhases.RENDER_BUILD_DRAW_LIST, startNs);
            }
            return;
        }

        processSystemInternal();
    }

    private void processSystemInternal() {
        RenderCompositionList composition = drawList.composition();
        boolean collectVfx = vfxState != null && vfxStartInclusive >= 0 && vfxEndExclusive > vfxStartInclusive;
        boolean grouped = collectVfx && ecsState != null && ecsState.drawings != null;
        // An admitted accessory can be the only visible part of an otherwise culled anchor.
        int extractedQuads = grouped ? recordVfx(composition) : 0;
        int activeEcsSlots = ecsState != null ? ecsState.activeCount : 0;
        for (int slot = 0; slot < activeEcsSlots; slot++) {
            boolean renderable = isRenderableSlot(slot);
            if (renderable) {
                int entityId = ecsState.entityIdForSlot(slot);
                boolean activeEntity = entityId >= 0
                        && allEntities.getActiveEntityIds().get(entityId);
                if (hierarchySystem != null && activeEntity && mGameObjectMember.has(entityId)) {
                    GameObjectTopologyState topology = hierarchySystem.topology();
                    int rootEntityId = topology.rootEntityId[entityId];
                    ensureRootCapacity(rootEntityId);
                    rootsWithRenderWork[rootEntityId] = true;
                } else if (activeEntity && mGameObject.has(entityId)) {
                    ensureRootCapacity(entityId);
                    rootsWithRenderWork[entityId] = true;
                } else {
                    composition.captureLocal(RenderSourceDomain.SOURCE_ECS, slot, ecsState.layerIndex[slot], ecsState.sortKey[slot]);
                }
                if (!grouped || ecsState.drawings.drawsNative(entityId, ecsState.visible[slot])) {
                    stats.ecsEmittedRenderSlots++;
                    extractedQuads++;
                }
            }
        }
        stats.buildDrawListScannedEcsSlots = activeEcsSlots;
        if (ecsState != null) {
            stats.ecsActiveRenderSlots = ecsState.activeCount;
            stats.ecsRenderCapacity = ecsState.getRenderCapacity();
            stats.ecsEntityMappingCapacity = ecsState.getEntityMappingCapacity();
        }

        int tiledVisibleRefCount = tiledState.getVisibleRefCount();
        int visibleTileLayerCount = tiledState.getVisibleTileLayerCount();
        for (int group = 0; group < visibleTileLayerCount; group++) {
            if (!isRenderableTiledGroup(group)) continue;
            int entityId = tiledState.visibleTileLayerEntityId(group);
            if (hierarchySystem != null && allEntities.getActiveEntityIds().get(entityId)
                    && mGameObjectMember.has(entityId)) {
                int root = hierarchySystem.topology().rootEntityId[entityId];
                ensureRootCapacity(root);
                rootsWithRenderWork[root] = true;
                extractedQuads += tiledState.visibleTileLayerRefCount(group);
                continue;
            }
            composition.captureLocal(
                    RenderSourceDomain.SOURCE_TILED,
                    group,
                    tiledState.visibleTileLayerLayerIndex(group),
                    tiledState.visibleTileLayerLocalKey(group)
            );
            extractedQuads += tiledState.visibleTileLayerRefCount(group);
        }
        emitGameObjectBlocks(composition);

        if (collectVfx) {
            if (grouped) {
                for (int i = 0; i < drawList.size; i++) {
                    int slot = drawList.get(i);
                    composition.captureLocal(RenderSourceDomain.SOURCE_VFX, slot, vfxState.layerIndex[slot], vfxState.sortKey[slot]);
                }
                drawList.clearEntries();
            } else {
                extractedQuads += recordVfx(composition);
            }
        }

        stats.buildDrawListScannedTiledSlots = tiledVisibleRefCount;
        stats.tiledChunksTested = tiledState.cullingChunksTested;
        stats.tiledChunksOutside = tiledState.cullingChunksOutside;
        stats.tiledChunksFullyInside = tiledState.cullingChunksFullyInside;
        stats.tiledChunksPartial = tiledState.cullingChunksPartial;
        stats.tiledRenderableRefsConsidered = tiledState.cullingRenderableRefsConsidered;
        stats.tiledRenderableRefsVisible = tiledState.cullingRenderableRefsVisible;
        stats.tiledRenderableRefsCulled = tiledState.cullingRenderableRefsCulled;
        stats.extractedQuads = extractedQuads;
        if (vfxState != null) {
            vfxPeakCapacity = Math.max(vfxPeakCapacity, vfxState.getCapacity());
            stats.vfxActiveParticles = vfxState.activeCount;
            stats.vfxPeakCapacity = vfxPeakCapacity;
            stats.vfxGrowthCount = vfxState.getGrowthCount();
        }
    }

    private int recordVfx(RenderCompositionList composition) {
        if (drawing == null) {
            return vfxState.admission.append(vfxState, composition, stats);
        }
        Runnable current = drawing;
        drawing = null;
        try {
            current.run();
            return vfxState.admission.append(vfxState, composition, stats,
                    ecsState == null ? null : ecsState.drawings, drawList);
        } catch (RuntimeException | Error failure) {
            vfxState.clearFrame();
            drawList.clear();
            stats.reset();
            throw failure;
        }
    }

    /** INTERNAL. Logical visibility only. Each attached quad has its own camera test. */
    public boolean canRepresent(int slot) {
        if (slot < 0 || slot >= ecsState.activeCount || !ecsState.enabled[slot]
                || ecsState.kind[slot] != RenderKind.SPRITE || ecsState.light[slot] != 0
                || ecsState.textureHandle[slot] == 0) {
            return false;
        }
        int entity = ecsState.entityIdForSlot(slot);
        int layer = ecsState.layerIndex[slot];
        VisibilityComponent visibility = mVisibility.getSafe(entity, null);
        if (visibility == null || !visibility.visible || layer < 0 || layer >= layerState.enabled.length
                || !layerState.enabled[layer]) {
            return false;
        }
        return compositionSystem == null || (!mGameObject.has(entity) && !mGameObjectMember.has(entity))
                || compositionSystem.state().hierarchyVisible[entity];
    }

    private boolean isRenderableSlot(int slot) {
        if (ecsState == null || slot < 0 || slot >= ecsState.activeCount) return false;
        if (!ecsState.enabled[slot]) {
            stats.ecsSkippedDisabledSlots++;
            recordFirstEcsSkip(slot, RenderStats.ECS_SKIP_DISABLED);
            return false;
        }
        if (!ecsState.anchorVisible(slot)) {
            stats.ecsSkippedNotVisibleSlots++;
            recordFirstEcsSkip(slot, RenderStats.ECS_SKIP_NOT_VISIBLE);
            return false;
        }

        if (layerState != null) {
            int layerIdx = ecsState.layerIndex[slot];

            if (layerIdx < 0 || layerIdx >= layerState.enabled.length) {
                stats.ecsSkippedInvalidLayerSlots++;
                recordFirstEcsSkip(slot, RenderStats.ECS_SKIP_INVALID_LAYER);
                return false;
            }

            if (!layerState.enabled[layerIdx]) {
                stats.ecsSkippedDisabledLayerSlots++;
                recordFirstEcsSkip(slot, RenderStats.ECS_SKIP_DISABLED_LAYER);
                return false;
            }
        }

        if (ecsState.kind[slot] != RenderKind.SPRITE) {
            stats.ecsSkippedNonSpriteSlots++;
            recordFirstEcsSkip(slot, RenderStats.ECS_SKIP_NOT_SPRITE);
            return false;
        }
        return true;
    }

    private void recordFirstEcsSkip(int slot, int reason) {
        if (stats.ecsFirstSkippedReason != RenderStats.ECS_SKIP_NONE) return;
        int entity = ecsState.entityIdForSlot(slot);
        int flags = 0;
        boolean active = entity >= 0 && allEntities.getActiveEntityIds().get(entity);
        if (active) {
            flags |= RenderStats.ECS_COMPONENT_ACTIVE;
            if (mTransform.has(entity)) flags |= RenderStats.ECS_COMPONENT_TRANSFORM;
            if (mBounds.has(entity)) flags |= RenderStats.ECS_COMPONENT_BOUNDS;
            if (mMaterial.has(entity)) flags |= RenderStats.ECS_COMPONENT_MATERIAL;
            if (mTextureRegion.has(entity)) flags |= RenderStats.ECS_COMPONENT_TEXTURE_REGION;
            if (mVisibility.has(entity)) flags |= RenderStats.ECS_COMPONENT_VISIBILITY;
            if (mBody.has(entity)) flags |= RenderStats.ECS_COMPONENT_BODY;
            if (mShapes.has(entity)) flags |= RenderStats.ECS_COMPONENT_FIXTURES;
            if (mSpatialRepresentation.has(entity)) {
                flags |= RenderStats.ECS_COMPONENT_SPATIAL_HEIGHT;
            }
        }

        stats.ecsFirstSkippedReason = reason;
        stats.ecsFirstSkippedEntityId = entity;
        stats.ecsFirstSkippedRenderSlot = slot;
        stats.ecsFirstSkippedMappedSlot = entity >= 0
                ? ecsState.renderSlotForEntity(entity) : DynamicEntityRenderState.NO_SLOT;
        stats.ecsFirstSkippedKind = ecsState.kind[slot];
        stats.ecsFirstSkippedLayer = ecsState.layerIndex[slot];
        stats.ecsFirstSkippedComponentFlags = flags;
    }

    private boolean isRenderableTiledGroup(int groupIndex) {
        int refCount = tiledState.visibleTileLayerRefCount(groupIndex);
        if (refCount <= 0) return false;

        if (layerState != null) {
            int layerIdx = tiledState.visibleTileLayerLayerIndex(groupIndex);
            if (layerIdx < 0 || layerIdx >= layerState.enabled.length || !layerState.enabled[layerIdx]) {
                return false;
            }
        }
        return true;
    }

    private void emitGameObjectBlocks(RenderCompositionList composition) {
        if (hierarchySystem == null || compositionSystem == null) return;
        GameObjectTopologyState topology = hierarchySystem.topology();
        GameObjectCompositionState compositionState = compositionSystem.state();
        for (int rootEntityId = topology.firstTraversalEntityId; rootEntityId >= 0;
             rootEntityId = topology.nextTraversalEntityId[rootEntityId]) {
            if (!mGameObject.has(rootEntityId) || topology.parented[rootEntityId]) continue;
            ensureRootCapacity(rootEntityId);
            if (!rootsWithRenderWork[rootEntityId]) continue;
            rootsWithRenderWork[rootEntityId] = false;
            if (!compositionState.hierarchyVisible[rootEntityId]) continue;
            EntityIndexComponent index = mEntityIndex.getSafe(rootEntityId, null);
            PixscapeIdentityComponent identity = mIdentity.getSafe(rootEntityId, null);
            if (index == null || identity == null) continue;
            if (layerState != null && (index.layerIndex < 0
                    || index.layerIndex >= layerState.enabled.length
                    || !layerState.enabled[index.layerIndex])) {
                continue;
            }
            long key = SortKey64.packLocalOrdered(
                    BlendMode.PASS_ORDERED, 0, 0,
                    index.layerIndex, index.zIndex, identity.stableId);
            composition.captureLocal(RenderSourceDomain.SOURCE_GAME_OBJECT, rootEntityId, index.layerIndex, key);
        }
    }

    private void ensureRootCapacity(int entityId) {
        if (entityId < 0 || entityId < rootsWithRenderWork.length) return;
        int next = rootsWithRenderWork.length;
        while (next <= entityId) next <<= 1;
        boolean[] expanded = new boolean[next];
        System.arraycopy(rootsWithRenderWork, 0, expanded, 0, rootsWithRenderWork.length);
        rootsWithRenderWork = expanded;
    }

    public DynamicEntityRenderState getDynamicEntityRenderState() {
        return ecsState;
    }

    public void setSystemProfiler(SystemProfiler profiler) {
        this.profiler = SystemProfilers.orDisabled(profiler);
    }
}
