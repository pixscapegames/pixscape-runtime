package games.pixscape.runtime.api;

/** Scene-owned immutable definition access; this factory is not an instance pool or reset policy. */
public interface GameObjectFactory {
    /** Local lengths belong to the footprint owner, independently of visual inheritance. */
    enum Footprints {
        KEEP_AUTHORED, SCALE_AUTHORED
    }

    /**
     * Spawns at the same root position as spawn. The positive finite multiplier applies
     * to the authored root scale. SCALE_AUTHORED also scales each authored footprint's
     * local offsets and radius once. No missing footprint is synthesized.
     * Hierarchies with authored Physics require size 1.
     * @throws UnsupportedOperationException for non-unit sizes on legacy factories
     */
    default GameObjectInstance spawnScaled(float x, float y, int layerIndex, float size, Footprints footprints) {
        if (footprints == null || !Float.isFinite(size) || size <= 0f) {
            throw new IllegalArgumentException("Expected a positive finite size and a footprint policy.");
        }
        if (size == 1f) {
            return spawn(x, y, layerIndex);
        }
        throw new UnsupportedOperationException("This Game Object factory cannot scale instances.");
    }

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
