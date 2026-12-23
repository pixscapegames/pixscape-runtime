package games.pixscape.runtime.system;

import com.artemis.BaseSystem;
import com.artemis.annotations.SkipWire;
import com.badlogic.gdx.utils.IntArray;
import games.pixscape.runtime.hierarchy.GameObjectCompositionState;
import games.pixscape.runtime.profiling.ProfiledSystem;
import games.pixscape.runtime.profiling.SystemProfilePhases;
import games.pixscape.runtime.profiling.SystemProfiler;
import games.pixscape.runtime.profiling.SystemProfilers;
import games.pixscape.runtime.render.*;

/**
 * Stable LSD sort of 58-bit composition keys in six passes, followed by block expansion.
 * <p>
 * Important:
 * - drawList entries carry a source domain and a source slot/index.
 * - STABLE sort (LSD radix) => preserves relative order for equal keys
 * (useful for tie/runtimeOrder).
 */
public final class RenderSortSystem extends BaseSystem implements ProfiledSystem {

    private final DynamicEntityRenderState ecsState;
    private final TiledRenderState tiledState;
    private final VfxRenderState vfxState;
    private final DrawList drawList;

    // scratch buffers (reused)
    private int[] tmpSlots = new int[0];
    private byte[] tmpDomains = new byte[0];
    private long[] tmpKeys = new long[0];
    private int[] tmpTiledRefs = new int[0];
    private final int[] count = new int[1024];
    private final IntArray hierarchyStack = new IntArray(false, 32);
    private final IntArray childScratch = new IntArray(false, 16);
    @SkipWire
    private GameObjectCompositionSystem gameObjectComposition;
    private SystemProfiler profiler = SystemProfilers.DISABLED;

    public RenderSortSystem(DynamicEntityRenderState ecsState, DrawList drawList) {
        this(ecsState, null, null, drawList, -1, -1);
    }

    public RenderSortSystem(DynamicEntityRenderState ecsState,
                            TiledRenderState tiledState,
                            DrawList drawList) {
        this(ecsState, tiledState, null, drawList, -1, -1);
    }

    public RenderSortSystem(DynamicEntityRenderState ecsState,
                            TiledRenderState tiledState,
                            VfxRenderState vfxState,
                            DrawList drawList,
                            int vfxStartInclusive,
                            int vfxEndExclusive) {
        this.ecsState = ecsState;
        this.tiledState = tiledState;
        this.vfxState = vfxState;
        this.drawList = drawList;
    }

    @Override
    protected void initialize() {
        gameObjectComposition = world.getSystem(GameObjectCompositionSystem.class);
    }

    @Override
    protected void processSystem() {
        if (profiler.enabled()) {
            long startNs = profiler.begin(SystemProfilePhases.RENDER_SORT);
            try {
                processSystemInternal();
            } finally {
                profiler.end(SystemProfilePhases.RENDER_SORT, startNs);
            }
            return;
        }

        processSystemInternal();
    }

    void prepareRuntimeAvailability() {
        RenderTiledSyncSystem tiles = world.getSystem(RenderTiledSyncSystem.class);
        int tileCount = tiles == null ? 0 : tiles.preparedTileCount;
        int sprites = ecsState == null ? 0 : ecsState.activeCount;
        // The existing draw reserve also covers transient entries. A flattened layer can
        // exceed it even when the camera initially sees only a few of its cells.
        int draws = Math.max(drawList.data().length, sprites + tileCount);
        if (gameObjectComposition != null) {
            int entities = world.getAspectSubscriptionManager().get(com.artemis.Aspect.all()).getEntities().size();
            hierarchyStack.ensureCapacity(entities);
            childScratch.ensureCapacity(entities);
        }
        drawList.ensureCapacity(draws);
        drawList.composition().ensureCapacity(draws);
        ensureTmpCapacity(draws);
        if (tiles != null) ensureTiledTmpCapacity(tiles.largestLayer);
        SpatialRenderOrderSystem spatial = world.getSystem(SpatialRenderOrderSystem.class);
        if (spatial != null) {
            spatial.prepareRuntimeAvailability(draws, tiles == null ? 0 : tiles.largestAnchorCount);
        }
    }

    private void processSystemInternal() {
        RenderCompositionList composition = drawList.composition();
        if (composition.size > 0) {
            sortComposition(composition);
            flattenComposition(composition);
            return;
        }

        sortFlatDrawList();
    }

    private void sortComposition(RenderCompositionList c) {
        int n = c.size;
        if (n < 2) {
            return;
        }
        ensureTmpCapacity(n);
        int[] slots = c.sourceIndex, destSlots = tmpSlots;
        byte[] domains = c.sourceDomain, destDomains = tmpDomains;
        long[] keys = c.compositionKey, destKeys = tmpKeys;
        for (int pass = 0; pass < 6; pass++) {
            int shift = 10 * pass;
            int bins = pass == 5 ? 256 : 1024;
            int mask = bins - 1;
            java.util.Arrays.fill(count, 0, bins, 0);
            for (int i = 0; i < n; i++) {
                count[(int) (keys[i] >>> shift) & mask]++;
            }
            int sum = 0;
            for (int b = 0; b < bins; b++) {
                int length = count[b];
                count[b] = sum;
                sum += length;
            }
            for (int i = 0; i < n; i++) {
                int b = (int) (keys[i] >>> shift) & mask;
                int to = count[b]++;
                destKeys[to] = keys[i];
                destSlots[to] = slots[i];
                destDomains[to] = domains[i];
            }
            int[] si = slots;
            slots = destSlots;
            destSlots = si;
            byte[] sd = domains;
            domains = destDomains;
            destDomains = sd;
            long[] sk = keys;
            keys = destKeys;
            destKeys = sk;
        }
    }

    private void flattenComposition(RenderCompositionList composition) {
        drawList.clearEntries();

        for (int i = 0; i < composition.size; i++) {
            byte domain = composition.sourceDomain[i];
            int source = composition.sourceIndex[i];
            if (domain == RenderSourceDomain.SOURCE_GAME_OBJECT) {
                flattenGameObject(source);
                continue;
            }
            if (domain != RenderSourceDomain.SOURCE_TILED) {
                drawList.add(domain, source);
                continue;
            }

            flattenTileLayer(source);
        }
    }

    private void flattenTileLayer(int source) {
        if (tiledState == null || source < 0 || source >= tiledState.getVisibleTileLayerCount()) {
            return;
        }
        int[] visibleRefs = tiledState.visibleTileLayerRefs(source);
        int start = tiledState.visibleTileLayerRefStart(source);
        int refCount = tiledState.visibleTileLayerRefCount(source);
        TiledRenderOrder prepared = tiledState.visibleTileLayerPreparedOrder(source);
        if (prepared != null && prepared.isPrepared()) {
            prepared.filterVisible(tiledState, visibleRefs, start, refCount);
        } else {
            sortTiledRefSlice(visibleRefs, start, refCount);
        }
        for (int refOffset = 0; refOffset < refCount; refOffset++) {
            int ref = visibleRefs[start + refOffset];
            if (tiledState.isRenderableRef(ref)) {
                drawList.addTiledSlot(ref);
                if (tiledState.cornerSplits.containsKey(ref)) {
                    drawList.add(RenderSourceDomain.SOURCE_TILED_FRONT, ref);
                }
            }
        }
    }

    private void flattenGameObject(int rootEntityId) {
        if (gameObjectComposition == null || ecsState == null) return;
        GameObjectCompositionState state = gameObjectComposition.state();
        if (rootEntityId < 0 || rootEntityId >= state.getEntityCapacity()
                || !state.hierarchyVisible[rootEntityId]) {
            return;
        }
        hierarchyStack.clear();
        hierarchyStack.add(rootEntityId);
        while (hierarchyStack.size > 0) {
            int entityId = hierarchyStack.pop();
            if (!state.hierarchyVisible[entityId]) continue;
            if (tiledState != null) {
                flattenTileLayer(tiledState.visibleLayerForEntity(entityId));
            }
            int slot = ecsState.renderSlotForEntity(entityId);
            if (slot != DynamicEntityRenderState.NO_SLOT
                    && slot < ecsState.activeCount
                    && ecsState.enabled[slot]
                    && ecsState.anchorVisible(slot)
                    && ecsState.kind[slot] == RenderKind.SPRITE) {
                drawList.addEcsSlot(slot);
            }
            pushChildrenReverse(entityId, state);
        }
    }

    private void pushChildrenReverse(int parentEntityId, GameObjectCompositionState state) {
        childScratch.clear();
        for (int child = state.orderedFirstChildEntityId[parentEntityId]; child >= 0;
             child = state.orderedNextSiblingEntityId[child]) {
            childScratch.add(child);
        }
        for (int i = childScratch.size - 1; i >= 0; i--) {
            hierarchyStack.add(childScratch.get(i));
        }
    }

    private void sortTiledRefSlice(int[] refs, int start, int refCount) {
        if (refs == null || refCount <= 1) return;
        ensureTiledTmpCapacity(refCount);

        TiledRenderOrder.sortRefs(tiledState, refs, start, refCount, tmpTiledRefs, count);
    }

    private void sortFlatDrawList() {
        int n = drawList.size;
        if (n <= 1) {
            return;
        }
        RenderCompositionList snapshot = drawList.composition();
        for (int i = 0; i < n; i++) {
            byte domain = drawList.getDomain(i);
            int slot = drawList.get(i);
            int layer = 0;
            if (domain == RenderSourceDomain.SOURCE_ECS && ecsState != null && slot >= 0 && slot < ecsState.activeCount) {
                layer = ecsState.layerIndex[slot];
            } else if (domain == RenderSourceDomain.SOURCE_VFX && vfxState != null && slot >= 0 && slot < vfxState.activeCount) {
                layer = vfxState.layerIndex[slot];
            } else if (domain == RenderSourceDomain.SOURCE_TILED && tiledState != null && slot >= 0 && slot < tiledState.getRefCount()) {
                layer = tiledState.layerIndex[slot];
            }
            if (domain == RenderSourceDomain.SOURCE_ECS && layer == DynamicEntityRenderState.NO_SLOT) {
                layer = 0;
            }
            snapshot.captureLocal(domain, slot, layer, sortKeyForEntry(domain, slot));
        }
        sortComposition(snapshot);
        System.arraycopy(snapshot.sourceDomain, 0, drawList.domainData(), 0, n);
        System.arraycopy(snapshot.sourceIndex, 0, drawList.data(), 0, n);
        snapshot.clear();
    }

    private long sortKeyForEntry(byte domain, int slot) {
        if (domain == RenderSourceDomain.SOURCE_VFX) {
            return vfxState != null && slot >= 0 && slot < vfxState.activeCount
                    ? vfxState.sortKey[slot]
                    : 0L;
        }
        if (domain == RenderSourceDomain.SOURCE_TILED) {
            return tiledState != null && slot >= 0 && slot < tiledState.getRefCount()
                    ? tiledState.sortKey[slot]
                    : 0L;
        }
        if (domain == RenderSourceDomain.SOURCE_ECS && ecsState != null && slot >= 0 && slot < ecsState.activeCount) {
            return ecsState.sortKey[slot];
        }
        return 0L;
    }

    private void ensureTmpCapacity(int n) {
        if (tmpSlots.length < n) {
            int next = Math.max(n, tmpSlots.length * 2 + 16);
            tmpSlots = new int[next];
            tmpDomains = new byte[next];
            tmpKeys = new long[next];
        }
    }

    private void ensureTiledTmpCapacity(int n) {
        if (tmpTiledRefs.length < n) {
            int next = Math.max(n, tmpTiledRefs.length * 2 + 16);
            tmpTiledRefs = new int[next];
        }
    }

    public void setSystemProfiler(SystemProfiler profiler) {
        this.profiler = SystemProfilers.orDisabled(profiler);
    }
}
