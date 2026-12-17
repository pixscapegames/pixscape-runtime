package games.pixscape.runtime.system;

import com.artemis.Aspect;
import com.artemis.BaseSystem;
import com.artemis.ComponentMapper;
import com.artemis.EntitySubscription;
import com.artemis.annotations.SkipWire;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.utils.IntSet;
import games.pixscape.runtime.component.GameObjectComponent;
import games.pixscape.runtime.component.GameObjectMemberComponent;
import games.pixscape.runtime.component.PixscapeIdentityComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.physics.PhysicsRuntimeBodyComponent;
import games.pixscape.runtime.hierarchy.GameObjectHierarchyValidator;
import games.pixscape.runtime.hierarchy.GameObjectPlacement;
import games.pixscape.runtime.hierarchy.GameObjectTopologyState;
import games.pixscape.runtime.hierarchy.GameObjectTransformMath;
import games.pixscape.runtime.hierarchy.WorldTransformState;
import games.pixscape.runtime.render.GeometryDirty;
import games.pixscape.runtime.service.IdentityRegistry;

import java.util.Arrays;

/**
 * Owns the single Runtime topology and derived world-transform authority.
 */
public final class GameObjectHierarchySystem extends BaseSystem {
    private static final int MIN_CAPACITY = 16;

    private final GameObjectTopologyState topology;
    private final WorldTransformState worldTransforms;
    private final IntArray stack = new IntArray(false, 32);
    private final IntArray children = new IntArray(false, 16);
    private final IntArray subtreeQueryStack = new IntArray(false, 16);

    private ComponentMapper<TransformComponent> transforms;
    private ComponentMapper<games.pixscape.runtime.component.TiledLayerComponent> tileLayers;
    private ComponentMapper<games.pixscape.runtime.component.TiledMapLayerComponent> tiledMembers;
    private ComponentMapper<GameObjectComponent> gameObjects;
    @SkipWire
    private GameObjectPlacement placementBuffer;

    /** Reserves World-owned command scratch; no entities, native resources or simulation. */
    public void reservePlacement(int nodes, int joints) {
        if (placementBuffer == null) {
            placementBuffer = GameObjectPlacement.buffer(world, nodes, joints);
        } else {
            placementBuffer.reserve(nodes, joints);
        }
    }

    /** Uses current topology on every call; snapshots never survive this gameplay operation. */
    public void placeComposition(IntArray roots, float pivotX, float pivotY, float dx, float dy,
                                 float rotation, boolean resetVelocities) {
        if (placementBuffer == null) {
            reservePlacement(0, 0);
        }
        placementBuffer.placeNow(roots, pivotX, pivotY, dx, dy, rotation, resetVelocities);
    }

    private ComponentMapper<GameObjectMemberComponent> members;
    private ComponentMapper<PixscapeIdentityComponent> identities;
    private ComponentMapper<PhysicsBodyComponent> physicsBodies;
    private ComponentMapper<PhysicsRuntimeBodyComponent> runtimeBodies;
    @SkipWire
    private PhysicsPoseAuthority poseAuthority;
    @SkipWire
    private Box2dSyncSystem physics;
    private DirtyTrackerSystem dirty;
    private EntitySubscription transformSubscription;
    private EntitySubscription memberSubscription;
    private EntitySubscription gameObjectSubscription;
    private EntitySubscription identitySubscription;
    private EntitySubscription allEntities;

    private int[] observedParentStableId = new int[MIN_CAPACITY];
    private int[] observedStableId = new int[MIN_CAPACITY];
    private final IntSet preparedInsertions = new IntSet();
    private long[] sortKeys = new long[MIN_CAPACITY];
    private boolean topologyDirty = true;
    private int rebuildCount;

    public GameObjectHierarchySystem() {
        this(MIN_CAPACITY);
    }

    public GameObjectHierarchySystem(int initialCapacity) {
        int capacity = Math.max(MIN_CAPACITY, initialCapacity);
        topology = new GameObjectTopologyState(capacity);
        worldTransforms = new WorldTransformState(capacity);
        observedParentStableId = new int[capacity];
        observedStableId = new int[capacity];
        sortKeys = new long[capacity];
        Arrays.fill(observedParentStableId, -1);
        Arrays.fill(observedStableId, -1);
    }

    @Override
    protected void initialize() {
        poseAuthority = world.getSystem(PhysicsPoseAuthority.class);
        physics = world.getSystem(Box2dSyncSystem.class);
        allEntities = world.getAspectSubscriptionManager().get(Aspect.all());
        // Artemis publishes actual deletions here, including create/delete in one frame.
        // EntityManager.isActive remains true until the end-of-frame purge.
        allEntities.addSubscriptionListener(new EntitySubscription.SubscriptionListener() {
            @Override
            public void inserted(IntBag entities) {
            }

            @Override
            public void removed(IntBag entities) {
                for (int i = 0; i < entities.size(); i++) {
                    int entityId = entities.get(i);
                    if (entityId < topology.getEntityCapacity()) {
                        for (int child = topology.firstChildEntityId[entityId]; child >= 0;
                             child = topology.nextSiblingEntityId[child]) {
                            if (allEntities.getActiveEntityIds().get(child)) topologyDirty = true;
                        }
                        topology.unlinkDeletedEntity(entityId);
                        worldTransforms.clear(entityId);
                        observedParentStableId[entityId] = -1;
                        observedStableId[entityId] = -1;
                    }
                    preparedInsertions.remove(entityId);
                }
            }
        });
        transformSubscription = world.getAspectSubscriptionManager()
                .get(Aspect.all(TransformComponent.class));
        memberSubscription = world.getAspectSubscriptionManager()
                .get(Aspect.all(GameObjectMemberComponent.class));
        gameObjectSubscription = world.getAspectSubscriptionManager()
                .get(Aspect.all(GameObjectComponent.class));
        identitySubscription = world.getAspectSubscriptionManager()
                .get(Aspect.all(PixscapeIdentityComponent.class));

        EntitySubscription.SubscriptionListener structural =
                new EntitySubscription.SubscriptionListener() {
                    @Override
                    public void inserted(IntBag entities) {
                        for (int i = 0; i < entities.size(); i++) {
                            int entityId = entities.get(i);
                            if (!preparedInsertions.contains(entityId)
                                    || (transforms.has(entityId)
                                    && observedStableId[entityId] != stableId(entityId))) topologyDirty = true;
                        }
                    }

                    @Override
                    public void removed(IntBag entities) {
                        int[] data = entities.getData();
                        for (int i = 0, n = entities.size(); i < n; i++) {
                            int entityId = data[i];
                            // Actual deletion was already unlinked by Aspect.all(). A component
                            // removal on a surviving entity still needs structural validation.
                            if (allEntities.getActiveEntityIds().get(entityId)) {
                                topologyDirty = true;
                                preparedInsertions.remove(entityId);
                                worldTransforms.clear(entityId);
                            }
                        }
                    }
                };
        transformSubscription.addSubscriptionListener(structural);
        memberSubscription.addSubscriptionListener(structural);
        gameObjectSubscription.addSubscriptionListener(structural);
        identitySubscription.addSubscriptionListener(structural);
    }

    @Override
    protected void processSystem() {
        ensureCurrentTopology();
        resolveAllFromCurrentAuthoredTransforms();
        preparedInsertions.clear();
    }

    public void prepareRuntimeAvailability() {
        processSystem();
    }

    public GameObjectTopologyState topology() {
        return topology;
    }

    /**
     * INTERNAL indexed command lookup. Raw ECS structural edits must be synchronized first.
     */
    public GameObjectTopologyState topologyForRemoval() {
        if (topologyDirty) throw new IllegalStateException(
                "Synchronize ECS structural edits before removing a hierarchy.");
        return topology;
    }

    /**
     * INTERNAL cold reparenting boundary. Unlike removal, reparenting rebuilds from Artemis
     * subscriptions, so every prepared transform must have reached publication first.
     * Comparing the existing counts is O(1); resolved spawn poses alone are not sufficient.
     */
    public GameObjectTopologyState topologyForReparenting() {
        if (topology.traversalSize != transformSubscription.getEntities().size()) {
            throw new IllegalStateException(
                    "Reparenting requires Artemis publication of all spawned transforms before rebuilding the hierarchy.");
        }
        return topologyForRemoval();
    }

    /** Cold authoring/API boundary; publishes topology and capabilities without processing or stepping. */
    public void publishAuthoredHierarchyMutation() {
        topologyDirty = true;
        rebuildTopology();
        resolveAllFromCurrentAuthoredTransforms();
        GameObjectCompositionSystem composition = world.getSystem(GameObjectCompositionSystem.class);
        if (composition != null) {
            composition.prepareRuntimeAvailability();
        }
    }

    public WorldTransformState worldTransforms() {
        return worldTransforms;
    }

    public int rebuildCount() {
        return rebuildCount;
    }

    /**
     * Adds a detached, validated hierarchy in parent-first order. Existing roots keep their
     * order because fresh scene identities are monotonic. Uncontrolled ECS structural edits
     * still use the normal validation/rebuild boundary on the next synchronization.
     */
    public void registerPreparedSpawn(IntBag created) {
        for (int i = 0; i < created.size(); i++) {
            registerPreparedSpawn(created.get(i));
        }
    }

    /**
     * INTERNAL: publishes one freshly created entity, including a prepared standalone particle.
     */
    public void registerPreparedSpawn(int entityId) {
        // Joint entities have identities but no transform and must also skip insertion dirtiness.
        preparedInsertions.add(entityId);
        ensureCapacity(entityId);
        if (!transforms.has(entityId)) return;
        topology.clearEntity(entityId);
        observedStableId[entityId] = stableId(entityId);
        GameObjectMemberComponent member = members.getSafe(entityId, null);
        observedParentStableId[entityId] = member != null ? member.parentStableId : -1;
        if (member != null) {
            int parent = IdentityRegistry.boundTo(world).findByStableId(member.parentStableId);
            topology.parented[entityId] = true;
            topology.parentEntityId[entityId] = parent;
            topology.depth[entityId] = topology.depth[parent] + 1;
            topology.rootEntityId[entityId] = topology.rootEntityId[parent];
            // Composition sorts children by authored order independently of this sibling chain.
            topology.prependChild(parent, entityId);
        } else if (gameObjects.has(entityId)) {
            topology.rootEntityId[entityId] = entityId;
        }
        topology.appendTraversal(entityId);
    }

    /**
     * Resolves only a newly registered detached hierarchy, in its prepared parent-first order.
     */
    public void resolvePreparedSpawn(IntBag created) {
        for (int i = 0; i < created.size(); i++) {
            resolveEntityFromCurrentAuthoredTransform(created.get(i));
        }
    }

    /**
     * Unpublishes one failed, newly allocated entity without visiting existing hierarchies.
     */
    public void discardPreparedSpawn(int entityId) {
        GameObjectCompositionSystem composition = world.getSystem(GameObjectCompositionSystem.class);
        if (composition != null) {
            composition.discardEntity(entityId);
        }
        if (entityId < topology.getEntityCapacity()) {
            topology.unlinkDeletedEntity(entityId);
            worldTransforms.clear(entityId);
            observedParentStableId[entityId] = -1;
            observedStableId[entityId] = -1;
        }
        preparedInsertions.remove(entityId);
    }

    /**
     * Returns whether an entity or its current hierarchy subtree has a Physics Body.
     * This API/command-boundary query is O(subtree size), not a frame-hot path.
     */
    public boolean containsPhysicsInSubtree(int entityId) {
        return containsPhysics(entityId, true);
    }

    /**
     * Returns whether a strict hierarchy descendant has a Physics Body; the entity itself is ignored.
     * This API/command-boundary query is O(subtree size), not a frame-hot path.
     */
    public boolean containsPhysicsInDescendants(int entityId) {
        return containsPhysics(entityId, false);
    }

    private boolean containsPhysics(int entityId, boolean includeSelf) {
        ensureCurrentTopology();
        if (entityId < 0) return false;
        if (includeSelf && physicsBodies.has(entityId)) return true;
        if (entityId >= topology.getEntityCapacity()) return false;

        subtreeQueryStack.clear();
        for (int child = topology.firstChildEntityId[entityId]; child >= 0;
             child = topology.nextSiblingEntityId[child]) {
            if (physicsBodies.has(child)) return true;
            subtreeQueryStack.add(child);
        }
        while (subtreeQueryStack.size > 0) {
            int current = subtreeQueryStack.pop();
            for (int child = topology.firstChildEntityId[current]; child >= 0;
                 child = topology.nextSiblingEntityId[child]) {
                if (physicsBodies.has(child)) return true;
                subtreeQueryStack.add(child);
            }
        }
        return false;
    }

    /**
     * Refreshes the derived hierarchy topology at the cold structural boundary when needed.
     * Package-private so the post-Physics writeback phase can reuse the single hierarchy authority.
     */
    void ensureCurrentTopology() {
        detectInPlaceStructuralMutation();
        if (topologyDirty) rebuildTopology();
    }

    /**
     * Resolves the complete parent-first traversal from current authored transforms.
     */
    void resolveAllFromCurrentAuthoredTransforms() {
        GameObjectCompositionSystem composition = world.getSystem(GameObjectCompositionSystem.class);
        for (int entityId = topology.firstTraversalEntityId; entityId >= 0;
             entityId = topology.nextTraversalEntityId[entityId]) {
            resolveEntityFromCurrentAuthoredTransform(entityId);
            if (composition != null) {
                composition.resolveCapabilities(entityId, topology);
            }
        }
    }

    private void detectInPlaceStructuralMutation() {
        IntBag memberBag = memberSubscription.getEntities();
        int[] memberData = memberBag.getData();
        for (int i = 0, n = memberBag.size(); i < n; i++) {
            int entityId = memberData[i];
            ensureCapacity(entityId);
            GameObjectMemberComponent member = members.get(entityId);
            PixscapeIdentityComponent identity = identities.getSafe(entityId, null);
            int stableId = identity != null ? identity.stableId : -1;
            // A published detach removes the component before Artemis removes its subscription entry.
            int parentStableId = member != null ? member.parentStableId : -1;
            if (observedParentStableId[entityId] != parentStableId
                    || observedStableId[entityId] != stableId) {
                topologyDirty = true;
                return;
            }
        }
        IntBag rootBag = gameObjectSubscription.getEntities();
        int[] rootData = rootBag.getData();
        for (int i = 0, n = rootBag.size(); i < n; i++) {
            int entityId = rootData[i];
            ensureCapacity(entityId);
            PixscapeIdentityComponent identity = identities.getSafe(entityId, null);
            int stableId = identity != null ? identity.stableId : -1;
            if (observedStableId[entityId] != stableId) {
                topologyDirty = true;
                return;
            }
        }
    }

    private void rebuildTopology() {
        IdentityRegistry registry = IdentityRegistry.boundTo(world);
        if (memberSubscription.getEntities().size() > 0 && registry == null) {
            throw new IllegalStateException(
                    "Game Object topology requires the World-bound IdentityRegistry.");
        }
        if (registry != null) {
            new GameObjectHierarchyValidator(world, registry)
                    .validateEntities(world.getAspectSubscriptionManager().get(Aspect.all()).getEntities());
        }

        for (int entityId = topology.firstTraversalEntityId; entityId >= 0; ) {
            int next = topology.nextTraversalEntityId[entityId];
            topology.clearEntity(entityId);
            // Topology replacement does not invalidate an unchanged entity's last pose.
            // Deletion/component-removal listeners clear retired states before ID reuse;
            // also discard any old traversal entry that no longer has a Transform.
            // The parent-first resolution below compares the new frame with the retained
            // one, so reparenting and ancestor edits dirty only poses that really change.
            if (!transforms.has(entityId)) worldTransforms.clear(entityId);
            entityId = next;
        }
        topology.firstTraversalEntityId = topology.lastTraversalEntityId = -1;
        topology.traversalSize = 0;

        IntBag transformBag = transformSubscription.getEntities();
        int count = transformBag.size();
        ensureSortCapacity(count);
        int[] transformData = transformBag.getData();
        for (int i = 0; i < count; i++) {
            int entityId = transformData[i];
            ensureCapacity(entityId);
            topology.clearEntity(entityId);
            int stableId = stableId(entityId);
            long order = stableId > 0 ? stableId : (0x7fffffffL + entityId);
            sortKeys[i] = (order << 32) | (entityId & 0xffffffffL);
            observedStableId[entityId] = stableId;
            GameObjectMemberComponent member = members.getSafe(entityId, null);
            observedParentStableId[entityId] = member != null ? member.parentStableId : -1;
        }
        Arrays.sort(sortKeys, 0, count);

        for (int i = count - 1; i >= 0; i--) {
            int entityId = (int) sortKeys[i];
            GameObjectMemberComponent member = members.getSafe(entityId, null);
            if (member == null) continue;
            int parentEntityId = registry.findByStableId(member.parentStableId);
            if (parentEntityId < 0 || !transforms.has(parentEntityId)) {
                throw topologyFailure(entityId, "parent stableId " + member.parentStableId
                        + " does not resolve to an active entity with TransformComponent");
            }
            ensureCapacity(parentEntityId);
            topology.parented[entityId] = true;
            topology.parentEntityId[entityId] = parentEntityId;
            topology.prependChild(parentEntityId, entityId);
        }

        stack.clear();
        for (int i = count - 1; i >= 0; i--) {
            int entityId = (int) sortKeys[i];
            if (!topology.parented[entityId]) stack.add(entityId);
        }
        while (stack.size > 0) {
            int entityId = stack.pop();
            topology.appendTraversal(entityId);
            int parentEntityId = topology.parentEntityId[entityId];
            if (parentEntityId >= 0) {
                topology.depth[entityId] = topology.depth[parentEntityId] + 1;
                int parentRoot = topology.rootEntityId[parentEntityId];
                topology.rootEntityId[entityId] = parentRoot >= 0 ? parentRoot : parentEntityId;
            } else if (gameObjects.has(entityId)) {
                topology.rootEntityId[entityId] = entityId;
            }

            children.clear();
            for (int child = topology.firstChildEntityId[entityId]; child >= 0;
                 child = topology.nextSiblingEntityId[child]) {
                children.add(child);
            }
            for (int i = children.size - 1; i >= 0; i--) stack.add(children.get(i));
        }
        if (topology.traversalSize != count) {
            throw new IllegalStateException("Game Object topology traversal did not include every transform; "
                    + "the hierarchy is cyclic or structurally invalid.");
        }
        topologyDirty = false;
        rebuildCount++;
    }

    /**
     * Publishes one entity's resolved frame. Callers must invoke this in {@link
     * GameObjectTopologyState#firstTraversalEntityId} order so a parent frame is already current.
     */
    void resolveEntityFromCurrentAuthoredTransform(int entityId) {
        resolveEntityFromCurrentAuthoredTransform(entityId, true);
    }

    /**
     * Publishes one entity's resolved frame, optionally leaving geometry dirtiness to a caller
     * that has already marked this entity with a more precise authored transform mask.
     */
    void resolveEntityFromCurrentAuthoredTransform(int entityId, boolean publishGeometryDirty) {
        resolveEntity(entityId, publishGeometryDirty, false, 0f, 0f, 0f);
    }

    /** Reuses the post-step snapshot instead of reading the same native pose a second time. */
    void resolveEntityFromPhysicsPose(int entityId, float x, float y, float rotation) {
        resolveEntity(entityId, false, true, x, y, rotation);
    }

    private void resolveEntity(int entityId, boolean publishGeometryDirty, boolean capturedPose,
                               float capturedX, float capturedY, float capturedRotation) {
        TransformComponent authored = transforms.getSafe(entityId, null);
        if (authored == null) {
            worldTransforms.clear(entityId);
            return;
        }
        if (gameObjects.has(entityId)
                && !GameObjectTransformMath.isPositiveUniformParentScale(authored)) {
            throw topologyFailure(entityId,
                    "Game Object transform must keep a finite positive uniform scale");
        }

        boolean gameObject = gameObjects.has(entityId);
        int parentEntityId = topology.parentEntityId[entityId];
        if (parentEntityId >= 0 && !worldTransforms.isResolved(parentEntityId)) {
            throw topologyFailure(entityId, "parent world transform is unresolved");
        }
        PhysicsRuntimeBodyComponent runtime = runtimeBodies.getSafe(entityId, null);
        boolean nativePose = poseAuthority != null && poseAuthority.isRuntimePhysics()
                && physics != null && physics.getBox2d() != null
                && runtime != null && runtime.body != null;
        float rotation, scaleX, scaleY, cos, sin, x, y;
        float worldM00, worldM01, worldM02, worldM10, worldM11, worldM12;
        if (nativePose) {
            // A native boundary needs its effective scale, not an authored matrix that would
            // immediately be discarded. Keep expert-mutation validation and read the live pose.
            float parentScale = parentEntityId < 0 ? 1f : worldTransforms.scaleX[parentEntityId];
            scaleX = parentScale * authored.scaleX;
            scaleY = parentScale * authored.scaleY;
            if (capturedPose) {
                x = capturedX;
                y = capturedY;
                rotation = capturedRotation;
            } else {
                com.badlogic.gdx.math.Vector2 position = runtime.body.getPosition();
                x = physics.getBox2d().mToPx(position.x);
                y = physics.getBox2d().mToPx(position.y);
                rotation = runtime.body.getAngle();
            }
            cos = (float) Math.cos(rotation);
            sin = (float) Math.sin(rotation);
            worldM00 = cos * scaleX;
            worldM01 = -sin * scaleY;
            worldM10 = sin * scaleX;
            worldM11 = cos * scaleY;
            worldM02 = gameObject ? x + authored.originX
                    - worldM00 * authored.originX - worldM01 * authored.originY : x;
            worldM12 = gameObject ? y + authored.originY
                    - worldM10 * authored.originX - worldM11 * authored.originY : y;
        } else {
            rotation = authored.rotationRad;
            scaleX = authored.scaleX;
            scaleY = authored.scaleY;
            cos = (float) Math.cos(rotation);
            sin = (float) Math.sin(rotation);
            float localM00 = cos * scaleX;
            float localM01 = -sin * scaleY;
            float localM10 = sin * scaleX;
            float localM11 = cos * scaleY;
            float localM02 = authored.x;
            float localM12 = authored.y;
            if (gameObject) {
                localM02 = authored.x + authored.originX
                        - localM00 * authored.originX - localM01 * authored.originY;
                localM12 = authored.y + authored.originY
                        - localM10 * authored.originX - localM11 * authored.originY;
            }

            worldM00 = localM00;
            worldM01 = localM01;
            worldM02 = localM02;
            worldM10 = localM10;
            worldM11 = localM11;
            worldM12 = localM12;
            if (parentEntityId >= 0) {
                float p00 = worldTransforms.m00[parentEntityId];
                float p01 = worldTransforms.m01[parentEntityId];
                float p02 = worldTransforms.m02[parentEntityId];
                float p10 = worldTransforms.m10[parentEntityId];
                float p11 = worldTransforms.m11[parentEntityId];
                float p12 = worldTransforms.m12[parentEntityId];
                worldM00 = p00 * localM00 + p01 * localM10;
                worldM01 = p00 * localM01 + p01 * localM11;
                worldM02 = p00 * localM02 + p01 * localM12 + p02;
                worldM10 = p10 * localM00 + p11 * localM10;
                worldM11 = p10 * localM01 + p11 * localM11;
                worldM12 = p10 * localM02 + p11 * localM12 + p12;
                rotation = worldTransforms.rotationRad[parentEntityId] + rotation;
                float parentScale = worldTransforms.scaleX[parentEntityId];
                scaleX = parentScale * scaleX;
                scaleY = parentScale * scaleY;
            }

            x = gameObject
                    ? worldM02 - authored.originX
                    + worldM00 * authored.originX + worldM01 * authored.originY
                    : worldM02;
            y = gameObject
                    ? worldM12 - authored.originY
                    + worldM10 * authored.originX + worldM11 * authored.originY
                    : worldM12;
        }

        boolean changed = publishGeometryDirty && (!worldTransforms.isResolved(entityId)
                || Float.compare(worldTransforms.x[entityId], x) != 0
                || Float.compare(worldTransforms.y[entityId], y) != 0
                || Float.compare(worldTransforms.rotationRad[entityId], rotation) != 0
                || Float.compare(worldTransforms.scaleX[entityId], scaleX) != 0
                || Float.compare(worldTransforms.scaleY[entityId], scaleY) != 0
                || Float.compare(worldTransforms.m00[entityId], worldM00) != 0
                || Float.compare(worldTransforms.m01[entityId], worldM01) != 0
                || Float.compare(worldTransforms.m02[entityId], worldM02) != 0
                || Float.compare(worldTransforms.m10[entityId], worldM10) != 0
                || Float.compare(worldTransforms.m11[entityId], worldM11) != 0
                || Float.compare(worldTransforms.m12[entityId], worldM12) != 0);
        int geometryMask = GeometryDirty.ALL;
        if (changed && nativePose && worldTransforms.isResolved(entityId)) {
            geometryMask = GeometryDirty.NONE;
            if (Float.compare(worldTransforms.x[entityId], x) != 0
                    || Float.compare(worldTransforms.y[entityId], y) != 0) {
                geometryMask |= GeometryDirty.POSITION;
            }
            if (Float.compare(worldTransforms.rotationRad[entityId], rotation) != 0) {
                geometryMask |= GeometryDirty.ROTATION;
            }
            if (Float.compare(worldTransforms.scaleX[entityId], scaleX) != 0
                    || Float.compare(worldTransforms.scaleY[entityId], scaleY) != 0) {
                geometryMask |= GeometryDirty.SCALE;
            }
        }
        worldTransforms.setResolvedFrame(
                entityId, x, y, rotation, scaleX, scaleY,
                worldM00, worldM01, worldM02, worldM10, worldM11, worldM12);
        if (tiledMembers.has(entityId) && tileLayers.has(entityId)) {
            games.pixscape.runtime.component.TiledLayerComponent tiled = tileLayers.get(entityId);
            tiled.originX = authored.x;
            tiled.originY = authored.y;
            if (tiled.data != null && (tiled.data.originX != x || tiled.data.originY != y)) {
                tiled.data.originX = x;
                tiled.data.originY = y;
                for (games.pixscape.runtime.tiled.TileChunk chunk : tiled.data.getChunks()) {
                    tiled.data.updateChunkBounds(chunk);
                }
                tiled.data.markAllChunksContentDirty();
            }
        }
        if (changed && publishGeometryDirty && dirty != null) {
            dirty.geometry(entityId, geometryMask);
        }
    }

    private int stableId(int entityId) {
        PixscapeIdentityComponent identity = identities.getSafe(entityId, null);
        return identity != null ? identity.stableId : -1;
    }

    private void ensureCapacity(int entityId) {
        topology.ensureEntityCapacity(entityId);
        worldTransforms.ensureEntityCapacity(entityId);
        if (entityId < observedStableId.length) return;
        int old = observedStableId.length;
        int next = old;
        while (next <= entityId) next <<= 1;
        observedStableId = Arrays.copyOf(observedStableId, next);
        observedParentStableId = Arrays.copyOf(observedParentStableId, next);
        Arrays.fill(observedStableId, old, next, -1);
        Arrays.fill(observedParentStableId, old, next, -1);
    }

    private void ensureSortCapacity(int count) {
        if (count <= sortKeys.length) return;
        int next = sortKeys.length;
        while (next < count) next <<= 1;
        sortKeys = Arrays.copyOf(sortKeys, next);
    }

    private IllegalStateException topologyFailure(int entityId, String detail) {
        return new IllegalStateException("Invalid Runtime Game Object topology at entityId "
                + entityId + ", stableId " + stableId(entityId) + ": " + detail + ".");
    }
}
