package games.pixscape.runtime.api;

/**
 * High-level API entry point for runtime code.
 */
public interface PixscapeAPI {
    /**
     * Entity-oriented access using stableId/entityId bridging facades.
     */
    EntitiesAPI entities();

    /** Orthographic scene camera. Requires READY. Reacquire on scene replacement. */
    default CameraAPI camera() {
        throw new UnsupportedOperationException("Camera control is not supported by this implementation.");
    }

    /** Scene actions. Requires READY. Third-party implementations may omit this capability. */
    default ActionsAPI actions() {
        throw new UnsupportedOperationException("Scene actions are not supported by this implementation.");
    }

    /** Read-only scene layers. Requires READY. Reacquire after scene replacement. */
    LayersAPI layers();

    /** Scene coordinate conversions. Requires READY. Reacquire after scene replacement. */
    default CoordinatesAPI coordinates() {
        throw new UnsupportedOperationException("Scene coordinates are not supported by this implementation.");
    }

    /** Scene drawing registrations. Requires a READY scene on its rendering thread. */
    RenderAPI render();

    /**
     * Runtime tile-layer access, tile definitions and tile animation APIs.
     */
    TiledAPI tiled();

    /**
     * Expert ECS access for low-level use cases.
     *
     * <p>This escape hatch coexists with the high-level API and does not replace it.</p>
     */
    ECSAPI ecs();

    /**
     * Asset lookup in the current scene atlas.
     *
     * <p>Assets must be direct scene dependencies or declared through Runtime Availability
     * and prepared before scene READY. Lookup does not load or repack resources.</p>
     */
    AssetsAPI assets();

    /**
     * Sprite entity factory API.
     */
    SpritesAPI sprites();

    /**
     * Sprite animation factory and control API.
     */
    AnimationsAPI animations();

    /**
     * Particle entity factory API.
     */
    ParticlesAPI particles();

    /**
     * Common physics queries and coordinate conversion with a borrowed native Box2D bridge.
     * Expert ECS, component, system, and service access remains available separately.
     */
    PhysicsAPI physics();

    /**
     * Game Object root queries, spawning and hierarchy operations.
     */
    GameObjectsAPI gameObjects();
}
