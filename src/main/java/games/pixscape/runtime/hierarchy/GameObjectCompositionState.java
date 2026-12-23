package games.pixscape.runtime.hierarchy;

import java.util.Arrays;

/**
 * Derived, non-serialized hierarchy composition data indexed by Artemis entity ID.
 */
public final class GameObjectCompositionState {
    private static final int MIN_CAPACITY = 16;

    public int[] effectiveLayer;
    public int[] tiledLayerOwner;
    /** Nearest footprint owner, including self; -1 is a published absence. */
    public int[] spatialOwner;
    /** Authored Body count on each top-level composition root. */
    public int[] physicsBodyCount;
    public boolean[] hierarchyVisible;
    public int[] orderedFirstChildEntityId;
    public int[] orderedNextSiblingEntityId;
    public boolean[] boundsResolved;
    public float[] minX, minY, maxX, maxY;

    private int entityCapacity;

    public GameObjectCompositionState() {
        this(MIN_CAPACITY);
    }

    public GameObjectCompositionState(int initialCapacity) {
        setCapacity(Math.max(MIN_CAPACITY, initialCapacity));
    }

    public void ensureEntityCapacity(int entityId) {
        if (entityId < entityCapacity) return;
        int old = entityCapacity;
        int next = GameObjectTopologyState.grownCapacity(old, entityId);
        effectiveLayer = Arrays.copyOf(effectiveLayer, next);
        tiledLayerOwner = Arrays.copyOf(tiledLayerOwner, next);
        Arrays.fill(tiledLayerOwner, old, next, -1);
        spatialOwner = Arrays.copyOf(spatialOwner, next);
        Arrays.fill(spatialOwner, old, next, -1);
        physicsBodyCount = Arrays.copyOf(physicsBodyCount, next);
        hierarchyVisible = Arrays.copyOf(hierarchyVisible, next);
        orderedFirstChildEntityId = Arrays.copyOf(orderedFirstChildEntityId, next);
        orderedNextSiblingEntityId = Arrays.copyOf(orderedNextSiblingEntityId, next);
        boundsResolved = Arrays.copyOf(boundsResolved, next);
        minX = Arrays.copyOf(minX, next);
        minY = Arrays.copyOf(minY, next);
        maxX = Arrays.copyOf(maxX, next);
        maxY = Arrays.copyOf(maxY, next);
        Arrays.fill(effectiveLayer, old, next, -1);
        Arrays.fill(orderedFirstChildEntityId, old, next, -1);
        Arrays.fill(orderedNextSiblingEntityId, old, next, -1);
        entityCapacity = next;
    }

    public int getEntityCapacity() {
        return entityCapacity;
    }

    public int spatialOwner(int entity) {
        return entity >= 0 && entity < entityCapacity ? spatialOwner[entity] : -1;
    }

    /** Structural rule for both authored graphs and runtime publication. IDs may be asset-local. */
    public static int resolveSpatialOwner(int entity, boolean ownFootprint, int inheritedOwner) {
        return ownFootprint ? entity : inheritedOwner;
    }

    public void clearEntity(int entity) {
        if (entity < 0 || entity >= entityCapacity) {
            return;
        }
        spatialOwner[entity] = -1;
        physicsBodyCount[entity] = 0;
        effectiveLayer[entity] = -1;
        tiledLayerOwner[entity] = -1;
        hierarchyVisible[entity] = false;
        boundsResolved[entity] = false;
        orderedFirstChildEntityId[entity] = -1;
        orderedNextSiblingEntityId[entity] = -1;
    }

    private void setCapacity(int capacity) {
        entityCapacity = capacity;
        effectiveLayer = new int[capacity];
        tiledLayerOwner = new int[capacity];
        Arrays.fill(tiledLayerOwner, -1);
        spatialOwner = new int[capacity];
        Arrays.fill(spatialOwner, -1);
        physicsBodyCount = new int[capacity];
        hierarchyVisible = new boolean[capacity];
        orderedFirstChildEntityId = new int[capacity];
        orderedNextSiblingEntityId = new int[capacity];
        boundsResolved = new boolean[capacity];
        minX = new float[capacity];
        minY = new float[capacity];
        maxX = new float[capacity];
        maxY = new float[capacity];
        Arrays.fill(effectiveLayer, -1);
        Arrays.fill(orderedFirstChildEntityId, -1);
        Arrays.fill(orderedNextSiblingEntityId, -1);
    }
}
