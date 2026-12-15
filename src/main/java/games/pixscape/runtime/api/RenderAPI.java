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
