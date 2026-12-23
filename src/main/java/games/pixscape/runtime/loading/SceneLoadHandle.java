package games.pixscape.runtime.loading;

/**
 * {@code HIGH_LEVEL} handle that drives one progressive scene load through READY.
 *
 * <p>Applications call {@link #update()} from their normal loop, normally on the LibGDX render
 * thread with a current GL context and the intended world target viewport. Each call performs a
 * bounded synchronous loading step; the handle does not create a
 * worker thread and Pixscape does not render a loading screen.</p>
 *
 * <p>{@link SceneLoadPhase#READY READY} means the requested scene is active and every known
 * dependency and explicitly declared Runtime Availability resource has completed acquisition and
 * heavyweight preparation. A declared default HUD is already materialized and attached to its
 * Stage. No update or render is required to access its borrowed actors. A scene without a default
 * starts without a HUD. After READY, normal gameplay uses that prepared state and does not
 * implicitly load or prepare scene resources.</p>
 *
 * <p>Initial composition targets, lighting shaders and batches are prepared before READY,
 * without advancing simulation or drawing the scene. Later viewport or light quality/resolution
 * changes are prepared at the existing frame boundary before submission.</p>
 *
 * <p>On failure, {@link #failure()} retains the original throwable, progress remains below one,
 * and later {@code update()} calls have no effect. A failure before scene construction leaves an
 * existing active scene untouched. A failure after construction begins, including failed default
 * HUD activation, leaves no active scene. A new load may be started on the same engine.</p>
 */
public interface SceneLoadHandle {
    /**
     * Advances this load once; calls after READY or failure have no effect.
     */
    void update();

    /**
     * Returns monotonic Pixscape-scoped progress in {@code [0, 1]}.
     */
    float progress();

    /**
     * Returns the current work phase; failure does not introduce a separate phase value.
     */
    SceneLoadPhase phase();

    /**
     * Returns whether the requested scene has been published active with progress {@code 1}.
     */
    boolean isReady();

    /**
     * Returns whether a loading step failed.
     */
    boolean isFailed();

    /**
     * Returns the original load failure, or {@code null} while no failure occurred.
     */
    Throwable failure();
}
