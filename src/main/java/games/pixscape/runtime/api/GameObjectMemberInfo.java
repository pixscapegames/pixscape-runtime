package games.pixscape.runtime.api;

/**
 * Read-only authored member of a prepared Game Object. Neither call spawns entities,
 * reads files or allocates on success. Both reject a retired scene or replaced definition.
 */
public interface GameObjectMemberInfo {
    /** Authored animation membership only, independent of clip selection and live instance edits. */
    boolean hasAnimation(int animationId);

    /**
     * Copies the initial authored pose at root position (0, 0), multiplying both initial
     * root scales by size. This does not predict later animation or simulation. Rejection leaves out intact.
     * @throws IllegalArgumentException for missing output, non-positive or non-finite size,
     *         forbidden Physics resizing, or a singular or non-finite placement
     */
    void copyPlacement(float size, MemberPlacement out);
}
