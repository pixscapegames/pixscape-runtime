package games.pixscape.runtime.system;

import com.artemis.BaseSystem;
import com.artemis.ComponentMapper;
import com.artemis.Aspect;
import com.artemis.EntitySubscription;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.utils.IntArray;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.hierarchy.GameObjectCompositionState;
import games.pixscape.runtime.hierarchy.GameObjectTopologyState;
import games.pixscape.runtime.render.DynamicEntityRenderState;
import games.pixscape.runtime.render.GeometryDirty;
import games.pixscape.runtime.render.SortKey64;

import java.util.Arrays;

/**
 * Resolves effective layer, inherited visibility, local child order, and derived root bounds.
 */
public final class GameObjectCompositionSystem extends BaseSystem {
    private final DynamicEntityRenderState renderState;
    private final GameObjectCompositionState state;
    private GameObjectHierarchySystem hierarchy;

    private ComponentMapper<EntityIndexComponent> entityIndices;
    private ComponentMapper<PixscapeIdentityComponent> identities;
    private ComponentMapper<VisibilityComponent> visibility;
    private ComponentMapper<AABBComponent> bounds;
    private ComponentMapper<TiledMapLayerComponent> tiledLayers;
    private ComponentMapper<SpatialFootprintComponent> footprints;
    private ComponentMapper<PhysicsBodyComponent> bodies;
    private int[] observedBodyRoot = new int[0];
    private final IntArray capabilityStack = new IntArray(false, 16);
    private java.util.function.IntPredicate visibilityFilter;

    /**
     * Optional session-only restriction, evaluated in the existing composition traversal.
     * It must be O(1) and cannot make authored-hidden content visible. Null removes it.
     */
    public void setVisibilityFilter(java.util.function.IntPredicate filter) {
        visibilityFilter = filter;
    }

    private int[] orderA = new int[16];
    private int[] orderB = new int[16];
    private int[] observedParent = new int[0], observedFirst = new int[0], observedNext = new int[0];
    private int[] observedZ = new int[0], observedStableId = new int[0];
    private boolean[] orderPending = new boolean[0];
    private final com.badlogic.gdx.utils.IntArray pendingParents = new com.badlogic.gdx.utils.IntArray(false, 16);
    private transient Runnable keyVisitObserver;

    void setKeyVisitObserver(Runnable observer) {
        keyVisitObserver = observer;
    }

    public GameObjectCompositionSystem(DynamicEntityRenderState renderState) {
        this(renderState, 16);
    }

    public GameObjectCompositionSystem(DynamicEntityRenderState renderState, int initialCapacity) {
        this.renderState = renderState;
        this.state = new GameObjectCompositionState(initialCapacity);
    }

    @Override
    protected void initialize() {
        hierarchy = world.getSystem(GameObjectHierarchySystem.class);
        if (hierarchy == null) {
            throw new IllegalStateException("GameObjectCompositionSystem requires GameObjectHierarchySystem.");
        }
        world.getAspectSubscriptionManager().get(Aspect.all(TransformComponent.class))
                .addSubscriptionListener(new EntitySubscription.SubscriptionListener() {
                    @Override
                    public void inserted(IntBag entities) {
                    }

                    @Override
                    public void removed(IntBag entities) {
                        for (int i = 0; i < entities.size(); i++) {
                            discardEntity(entities.get(i));
                        }
                    }
                });
    }

    @Override
    protected void processSystem() {
        GameObjectTopologyState topology = hierarchy.topology();
        for (int entityId = topology.firstTraversalEntityId; entityId >= 0;
             entityId = topology.nextTraversalEntityId[entityId]) {
            state.ensureEntityCapacity(entityId);
            state.effectiveLayer[entityId] = -1;
            state.hierarchyVisible[entityId] = true;
            observeOrderInputs(entityId, topology);
            state.boundsResolved[entityId] = false;
        }

        resolveLayerAndVisibility(topology);
        rebuildLocalOrder(topology);
        rebuildDerivedBounds(topology);
    }

    public void prepareRuntimeAvailability() {
        processSystem();
    }

    public GameObjectCompositionState state() {
        return state;
    }

    /** O(1), including absence. Raw ECS edits must reach the normal publication boundary. */
    public int spatialOwner(int entity) {
        return state.spatialOwner(entity);
    }

    public boolean usesPhysicsParallax(int entity) {
        GameObjectTopologyState topology = hierarchy.topology();
        if (entity < 0 || entity >= topology.getEntityCapacity()) {
            return false;
        }
        int root = topology.rootEntityId[entity];
        if (root < 0) {
            root = entity;
        }
        return root < state.getEntityCapacity() && state.physicsBodyCount[root] > 0;
    }

    /** Publishes only new, parent-first entities; never visits existing scene roots. */
    public void registerPreparedSpawn(IntBag entities) {
        GameObjectTopologyState topology = hierarchy.topology();
        for (int i = 0; i < entities.size(); i++) {
            int entity = entities.get(i);
            if (world.getMapper(TransformComponent.class).has(entity)) {
                resolveCapabilities(entity, topology);
            }
        }
    }

    /** Explicit mutation boundary, O(affected subtree); getters never perform this traversal. */
    public void refreshSpatialOwners(int entity) {
        GameObjectTopologyState topology = hierarchy.topologyForRemoval();
        if (entity < 0 || entity >= topology.getEntityCapacity()) {
            return;
        }
        capabilityStack.clear();
        capabilityStack.add(entity);
        while (capabilityStack.size > 0) {
            int current = capabilityStack.pop();
            resolveCapabilities(current, topology);
            for (int child = topology.firstChildEntityId[current]; child >= 0;
                 child = topology.nextSiblingEntityId[child]) {
                capabilityStack.add(child);
            }
        }
    }

    public void discardEntity(int entity) {
        if (entity >= 0 && entity < observedParent.length) {
            markParent(observedParent[entity]);
            // Undo may restore the same stable identities and links on recycled ECS IDs.
            // Cleared published order must not be mistaken for unchanged cached inputs.
            observedParent[entity] = -1;
            observedFirst[entity] = -1;
            observedNext[entity] = -1;
            observedZ[entity] = 0;
            observedStableId[entity] = 0;
        }
        if (entity >= 0 && entity < observedBodyRoot.length) {
            int oldRoot = observedBodyRoot[entity];
            if (oldRoot >= 0 && state.physicsBodyCount[oldRoot] > 0) {
                state.physicsBodyCount[oldRoot]--;
            }
            observedBodyRoot[entity] = -1;
        }
        state.clearEntity(entity);
    }

    // Called in parent-first order before geometry, including for stationary reparented visuals.
    void resolveCapabilities(int entity, GameObjectTopologyState topology) {
        state.ensureEntityCapacity(entity);
        if (entity >= observedBodyRoot.length) {
            int old = observedBodyRoot.length;
            observedBodyRoot = Arrays.copyOf(observedBodyRoot, state.getEntityCapacity());
            Arrays.fill(observedBodyRoot, old, observedBodyRoot.length, -1);
        }
        int parent = topology.parentEntityId[entity];
        int owner = GameObjectCompositionState.resolveSpatialOwner(
                entity, footprints.has(entity), state.spatialOwner(parent));
        if ((state.spatialOwner[entity] < 0) != (owner < 0)) {
            SurfaceLightingComponent surface = world.getMapper(SurfaceLightingComponent.class).getSafe(entity, null);
            DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
            if (surface != null && surface.altitude != 0f && dirty != null) {
                dirty.geometry(entity, GeometryDirty.POSITION);
            }
        }
        state.spatialOwner[entity] = owner;
        int root = topology.rootEntityId[entity];
        int bodyRoot = bodies.has(entity) ? (root >= 0 ? root : entity) : -1;
        int oldRoot = observedBodyRoot[entity];
        if (oldRoot != bodyRoot) {
            if (oldRoot >= 0 && state.physicsBodyCount[oldRoot] > 0) {
                state.physicsBodyCount[oldRoot]--;
            }
            if (bodyRoot >= 0) {
                state.ensureEntityCapacity(bodyRoot);
                state.physicsBodyCount[bodyRoot]++;
            }
            observedBodyRoot[entity] = bodyRoot;
        }
    }

    /**
     * Returns whether the entity currently contributes drawable bounds to its Game Object.
     */
    public boolean contributesDrawableBounds(int entityId) {
        if (entityId < 0 || entityId >= state.hierarchyVisible.length
                || !state.hierarchyVisible[entityId]) {
            return false;
        }
        int slot = renderState != null
                ? renderState.renderSlotForEntity(entityId) : DynamicEntityRenderState.NO_SLOT;
        return slot != DynamicEntityRenderState.NO_SLOT
                && renderState.enabled[slot]
                && bounds.getSafe(entityId, null) != null;
    }

    private void resolveLayerAndVisibility(GameObjectTopologyState topology) {
        for (int entityId = topology.firstTraversalEntityId; entityId >= 0;
             entityId = topology.nextTraversalEntityId[entityId]) {
            EntityIndexComponent ownIndex = entityIndices.getSafe(entityId, null);
            int parentEntityId = topology.parentEntityId[entityId];
            state.tiledLayerOwner[entityId] = tiledLayers.has(entityId) ? entityId
                    : parentEntityId >= 0 ? state.tiledLayerOwner[parentEntityId] : -1;
            if (parentEntityId >= 0) {
                int rootEntityId = topology.rootEntityId[entityId];
                EntityIndexComponent rootIndex = entityIndices.getSafe(rootEntityId, null);
                state.effectiveLayer[entityId] = rootIndex != null ? rootIndex.layerIndex : -1;
                state.hierarchyVisible[entityId] = state.hierarchyVisible[parentEntityId]
                        && authoredVisible(entityId) && sessionVisible(entityId);
            } else {
                state.effectiveLayer[entityId] = ownIndex != null ? ownIndex.layerIndex : -1;
                state.hierarchyVisible[entityId] = authoredVisible(entityId) && sessionVisible(entityId);
            }

            if (renderState != null) {
                int slot = renderState.renderSlotForEntity(entityId);
                if (slot != DynamicEntityRenderState.NO_SLOT) {
                    renderState.layerIndex[slot] = state.effectiveLayer[entityId];
                }
            }
            if (tiledLayers.has(entityId) && ownIndex != null
                    && ownIndex.layerIndex != state.effectiveLayer[entityId]) {
                ownIndex.layerIndex = state.effectiveLayer[entityId];
                DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
                if (dirty != null) {
                    dirty.layer(entityId);
                }
                TiledLayerComponent tiles = world.getMapper(TiledLayerComponent.class).getSafe(entityId, null);
                if (tiles != null && tiles.data != null) {
                    tiles.data.markAllChunksContentDirty();
                }
            }
        }
    }

    private boolean sessionVisible(int entityId) {
        return visibilityFilter == null || visibilityFilter.test(entityId);
    }

    // Observe direct authored mutations in the traversal already needed for frame composition.
    // No second source of authored order and no additional World traversal are introduced.
    private void observeOrderInputs(int entity, GameObjectTopologyState topology) {
        ensureObservedCapacity(entity + 1);
        int parent = topology.parentEntityId[entity];
        int first = topology.firstChildEntityId[entity];
        int next = topology.nextSiblingEntityId[entity];
        EntityIndexComponent index = entityIndices.getSafe(entity, null);
        PixscapeIdentityComponent identity = identities.getSafe(entity, null);
        int z = index != null ? index.zIndex : 0;
        int stable = identity != null ? identity.stableId : 0;
        if (observedFirst[entity] != first) markParent(entity);
        if (observedParent[entity] != parent || observedNext[entity] != next
                || observedZ[entity] != z || observedStableId[entity] != stable) {
            markParent(observedParent[entity]);
            markParent(parent);
        }
        observedParent[entity] = parent;
        observedFirst[entity] = first;
        observedNext[entity] = next;
        observedZ[entity] = z;
        observedStableId[entity] = stable;
    }

    private void markParent(int parent) {
        if (parent < 0) return;
        ensureObservedCapacity(parent + 1);
        if (orderPending[parent]) return;
        orderPending[parent] = true;
        pendingParents.add(parent);
    }

    private void ensureObservedCapacity(int required) {
        int old = observedParent.length;
        if (required <= old) return;
        int capacity = (int) Math.min(Integer.MAX_VALUE, Math.max(required, Math.max(16L, 2L * old)));
        observedParent = Arrays.copyOf(observedParent, capacity);
        observedFirst = Arrays.copyOf(observedFirst, capacity);
        observedNext = Arrays.copyOf(observedNext, capacity);
        observedZ = Arrays.copyOf(observedZ, capacity);
        observedStableId = Arrays.copyOf(observedStableId, capacity);
        orderPending = Arrays.copyOf(orderPending, capacity);
        Arrays.fill(observedParent, old, capacity, -1);
        Arrays.fill(observedFirst, old, capacity, -1);
        Arrays.fill(observedNext, old, capacity, -1);
    }

    private void rebuildLocalOrder(GameObjectTopologyState topology) {
        while (pendingParents.size > 0) {
            int parent = pendingParents.pop();
            orderPending[parent] = false;
            state.ensureEntityCapacity(parent);
            state.orderedFirstChildEntityId[parent] = -1;
            int count = 0;
            for (int child = topology.firstChildEntityId[parent]; child >= 0;
                 child = topology.nextSiblingEntityId[child]) {
                ensureOrderCapacity(count + 1);
                orderA[count++] = child;
            }
            // Stable bottom-up merge: bounded O(k log k) for this parent's k children,
            // without fixed radix-bucket work for every small sibling group.
            int[] source = orderA, target = orderB;
            for (int width = 1; width < count; width *= 2) {
                for (int start = 0; start < count; start += 2 * width) {
                    int middle = Math.min(start + width, count), end = Math.min(start + 2 * width, count);
                    int left = start, right = middle;
                    for (int out = start; out < end; out++) {
                        target[out] = right >= end || (left < middle && compareOrder(source[left], source[right]) <= 0)
                                ? source[left++] : source[right++];
                    }
                }
                int[] swap = source;
                source = target;
                target = swap;
            }
            for (int i = count - 1; i >= 0; i--) {
                int child = source[i];
                state.orderedNextSiblingEntityId[child] = state.orderedFirstChildEntityId[parent];
                state.orderedFirstChildEntityId[parent] = child;
            }
        }
    }

    private int compareOrder(int left, int right) {
        if (keyVisitObserver != null) {
            keyVisitObserver.run();
            keyVisitObserver.run();
        }
        // Preserve the former radix keys, including their unsigned 16/32-bit interpretation.
        int lz = (observedZ[left] - SortKey64.MIN_Z) & 0xffff;
        int rz = (observedZ[right] - SortKey64.MIN_Z) & 0xffff;
        if (lz != rz) return lz < rz ? -1 : 1;
        int li = observedStableId[left] ^ Integer.MIN_VALUE;
        int ri = observedStableId[right] ^ Integer.MIN_VALUE;
        return li == ri ? 0 : li < ri ? -1 : 1;
    }

    private void rebuildDerivedBounds(GameObjectTopologyState topology) {
        for (int entityId = topology.lastTraversalEntityId; entityId >= 0;
             entityId = topology.previousTraversalEntityId[entityId]) {
            int parentEntityId = topology.parentEntityId[entityId];
            if (contributesDrawableBounds(entityId)) {
                AABBComponent aabb = bounds.get(entityId);
                union(entityId, aabb.minX, aabb.minY, aabb.maxX, aabb.maxY);
            }
            if (parentEntityId >= 0 && state.hierarchyVisible[entityId] && state.boundsResolved[entityId]) {
                union(parentEntityId, state.minX[entityId], state.minY[entityId],
                        state.maxX[entityId], state.maxY[entityId]);
            }
        }
    }

    private void union(int rootEntityId, float minX, float minY, float maxX, float maxY) {
        if (!state.boundsResolved[rootEntityId]) {
            state.boundsResolved[rootEntityId] = true;
            state.minX[rootEntityId] = minX;
            state.minY[rootEntityId] = minY;
            state.maxX[rootEntityId] = maxX;
            state.maxY[rootEntityId] = maxY;
            return;
        }
        state.minX[rootEntityId] = Math.min(state.minX[rootEntityId], minX);
        state.minY[rootEntityId] = Math.min(state.minY[rootEntityId], minY);
        state.maxX[rootEntityId] = Math.max(state.maxX[rootEntityId], maxX);
        state.maxY[rootEntityId] = Math.max(state.maxY[rootEntityId], maxY);
    }

    private boolean authoredVisible(int entityId) {
        VisibilityComponent component = visibility.getSafe(entityId, null);
        return component == null || component.visible;
    }

    private void ensureOrderCapacity(int required) {
        if (required <= orderA.length) return;
        int next = (int) Math.min(Integer.MAX_VALUE, Math.max(required, 2L * orderA.length));
        orderA = Arrays.copyOf(orderA, next);
        orderB = Arrays.copyOf(orderB, next);
    }
}
