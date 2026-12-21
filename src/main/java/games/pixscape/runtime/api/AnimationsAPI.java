package games.pixscape.runtime.api;

/**
 * Factory and facade access API for sprite animations.
 *
 * <p>Animation spawning requires a registered animation definition whose backing visual asset
 * is present in the current scene atlas through Runtime Availability.</p>
 */
public interface AnimationsAPI {
    /**
     * Returns read-only authored metadata for a registered animation.
     *
     * @throws IllegalArgumentException when the animation is unknown
     */
    AnimationDefinition definition(int assetId);

    /**
     * Returns read-only authored metadata for a registered animation.
     *
     * @throws IllegalArgumentException when the animation name is blank or unknown
     */
    AnimationDefinition definition(String name);

    /**
     * Creates an animated entity from a registered animation asset id.
     *
     * @param assetId registered animation asset id
     * @param x       initial world x position
     * @param y       initial world y position
     * @return fluent reference to the created animation entity
     * @throws IllegalArgumentException when the animation is unknown or unavailable
     */
    AnimationRef spawn(int assetId, float x, float y);

    /**
     * Creates an animated entity from a registered animation name.
     *
     * @param name registered animation name
     * @param x    initial world x position
     * @param y    initial world y position
     * @return fluent reference to the created animation entity
     * @throws IllegalArgumentException when the animation is unknown or unavailable
     */
    AnimationRef spawn(String name, float x, float y);

    /** A single looping visual driven by a gameplay clock. Idle effects own no entity. */
    interface Effect {
        /** Replace the previous instance and return its new attachment action token. */
        long start(ActionDefinition attachment);
        /** Sample a direct follow without advancing the clip. False when no attachment is active. */
        default boolean sync() {
            return false;
        }

        void time(float seconds);
        int entityId();
        void stop();
    }

    /** Prepare once per visit. Each start still creates a fresh, independently observable entity. */
    default Effect prepareEffect(String name, int layer, int order, float originX, float originY, float scale) {
        throw new UnsupportedOperationException("Prepared effects are unavailable.");
    }

    /**
     * Returns animation controls for an existing entity.
     *
     * @param entity entity reference to control
     * @return animation facade bound to the entity
     * @throws IllegalArgumentException when {@code entity} is {@code null}
     */
    AnimationFacade get(EntityRef entity);
}
