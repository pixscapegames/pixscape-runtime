package games.pixscape.runtime.api;

/** Scene-owned immutable definition access; this factory is not an instance pool or reset policy. */
public interface GameObjectFactory {
    /** Uses scene-layer index 0 with the same destination, native-readiness and cleanup checks as GameObjectsAPI.spawn. */
    default GameObjectInstance spawn(float x, float y) {
        return spawn(x, y, 0);
    }

    /** Same destination/admission contract as {@link GameObjectsAPI#spawn(String, float, float, int)}. */
    GameObjectInstance spawn(float x, float y, int layerIndex);

    /**
     * Returns the prepared view using the same exact, non-root names as
     * {@link GameObjectInstance#requireMember(String)}. Runtime factories resolve
     * names by index and reuse views until the scene or definition is replaced.
     * @throws IllegalArgumentException if absent or ambiguous
     * @throws UnsupportedOperationException for third-party factories without metadata
     */
    default GameObjectMemberInfo requireMemberInfo(String name) {
        throw new UnsupportedOperationException("This Game Object factory has no prepared member metadata.");
    }

    /** Authored counts for reservation, not a membership list for existing instances. */
    int nodeCount();

    int jointCount();
}
