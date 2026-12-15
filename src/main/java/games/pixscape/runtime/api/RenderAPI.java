package games.pixscape.runtime.api;

import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.Disposable;

/**
 * Scene-owned registrations, valid from READY until replacement or disposal.
 * Use only on the rendering thread. Each render invokes active producers once
 * in registration order within their phase, even without an update or a HUD.
 * World callbacks for hidden layers are skipped. The normal material and
 * transparent ordering rules apply after recording.
 * <p>Disposal is idempotent and skips pending invocations immediately. A callback
 * removing itself can complete. Additions during render start next frame.
 * Callbacks must only record drawing, never change the scene, camera, publications,
 * GL state or gameplay. Do not retain the batch or reenter rendering.</p>
 * <p>An uncaught exception propagates, discarding the current recording. A world
 * callback failure leaves the previous queue intact. Each screen phase records
 * completely before drawing. Earlier passes and already submitted pixels cannot
 * be undone.</p>
 */
public interface RenderAPI {
    /** Handle owned by one scene. Disposal is idempotent on the rendering thread. */
    interface Actor extends Disposable {
        /**
         * Set the absolute origin before parallax and the counterclockwise angle
         * in radians about that origin. The initial pose is (0, 0, 0).
         * Only valid between renders. Invalid geometry leaves the pose unchanged.
         */
        void move(float x, float y, float radians);

        /**
         * Transform a finite local point before parallax and return the supplied output.
         * Transform all four corners to rotate a quad. A producer disposing itself
         * may keep using this method until its callback returns.
         */
        Vector2 localToWorld(float x, float y, Vector2 out);
    }

    /** Receives its actor and a batch borrowed for this call only. */
    @FunctionalInterface
    interface ActorProducer {
        /** Record world coordinates. A callback can have no admitted members. */
        void draw(Actor actor, WorldBatch batch);
    }

    /**
     * Register a scene-owned Spatial actor without a sprite or entity, after READY.
     * Copies a complete definition. The game supplies its pose and owns simulation.
     * Producers run after entity drawings, in registration order. Only ordered
     * blends are allowed. Each member is culled and admitted independently.
     * Admitted members stay together in local order and follow VFX lighting rules.
     * A group without admitted members has no effect on ordering.
     * <p>Faces constrain placement. Within a bucket, descending foot Y precedes
     * global order. At equal layer, Z and ordered pass, the actor prefix sorts
     * before nonzero material suffixes. Equal actor keys preserve registration order.</p>
     * @throws IllegalArgumentException for an incomplete definition, invalid geometry,
     *         missing or non-Spatial layer, or null producer
     */
    Actor actor(SpatialActorDef def, ActorProducer producer);

    /** A world drawing callback. */
    @FunctionalInterface
    interface WorldProducer {
        /** Record the current frame's commands. */
        void draw(WorldBatch batch);
    }

    /** A screen drawing callback. */
    @FunctionalInterface
    interface ScreenProducer {
        /** Record this phase in painter order. */
        void draw(ScreenBatch batch);
    }

    /** Position within one existing sprite's resolved order. */
    enum Placement {
        BEFORE, REPLACE, AFTER
    }

    /**
     * Adds world-space drawing at the current scene's sprite or animated sprite.
     * Each render invokes free producers first, then BEFORE, REPLACE and AFTER in
     * registration order within each category. Admission follows that order.
     * Drawing follows the target's resolved position, including hierarchy and Spatial.
     * Use {@link TransformFacade#localToWorld} for local points before parallax.
     * The producer runs even if the native sprite is outside the camera, but skips
     * hidden targets, disabled layers and unavailable sprite slots.
     *
     * <p>One replacement is allowed. Once invoked it suppresses only the native
     * image for this render, even when empty, rejected or disposed in the callback.
     * Disposal before invocation cancels it. Animation, occlusion and native shadow
     * geometry continue. Accessories use ordinary world drawing lighting and must
     * match the native blend pass. Removal or World retirement ends the binding.</p>
     * @throws IllegalArgumentException for invalid arguments, foreign or stale
     *     references, lights, structural tiles or targets without a sprite
     * @throws IllegalStateException for a second live replacement
     */
    Disposable represent(EntityRef target, Placement placement, WorldProducer producer);

    /** Register at signed Z zero on an existing scene layer. */
    Disposable world(int layer, WorldProducer producer);

    /** Register at signed Z in [-32768,32767] on an existing scene layer. */
    Disposable world(int layer, int z, WorldProducer producer);

    /** Register after the composed world and the engine's afterWorld hook, before HUD. */
    Disposable beforeHud(ScreenProducer producer);

    /** Register after the HUD. */
    Disposable afterHud(ScreenProducer producer);

    /**
     * Project a layer point through this frame's parallax, camera and GL viewport
     * into logical bottom-left screen units. Valid only inside a drawing callback.
     * Uses the camera borrowed when this World was built, even if a different camera
     * is configured before READY or registration. Move that instance and update its
     * matrices between frames. A replacement takes effect on the next World build.
     * Returns the supplied non-null vector. No Y inversion is needed for ScreenBatch.
     */
    Vector2 worldToScreen(int layer, float x, float y, Vector2 out);
}
