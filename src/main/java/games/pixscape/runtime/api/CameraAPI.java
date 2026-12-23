package games.pixscape.runtime.api;

import com.badlogic.gdx.math.Interpolation;

/**
 * Scene-owned orthographic view, available from READY. Use on the engine thread.
 * Positions are logical world centers before shake. Read the actual visible rectangle
 * in a particular layer with {@link LayersAPI#visibleBounds}. Reacquire on scene change.
 * Position actions own the camera for their entire composition. Only the latest valid
 * follow configuration resumes on the next sync or update. Zoom and shake can coexist.
 */
public interface CameraAPI extends ActionTarget.Position {
    /** Follow a Java point such as a current gameplay pose. */
    default CameraAPI follow(ActionTarget.Point target) {
        return follow((Object) target);
    }

    /** Follow a world-space Point, Vector2 or EntityRef. Snap on activation unless a tour owns position. */
    default CameraAPI follow(Object target) {
        return follow(target, Motion.Anchor.ORIGIN);
    }

    /** Entity anchors use the same pose rules as ActionsAPI. Each new target clears follow options. */
    CameraAPI follow(Object target, Motion.Anchor anchor);

    /** World units added to the target before applying the dead zone. */
    CameraAPI offset(float dx, float dy);

    /** Full width and height in world units. Zero tracks the corresponding axis exactly. */
    CameraAPI deadZone(float width, float height);

    /** Ease the first gap, then track moving samples as in Motion.smoothing. Zero seconds disables it. */
    CameraAPI smoothing(Interpolation curve, float seconds);

    /** Forget the target even during a camera action. Keep the current center and limits. */
    void stopFollowing();
    boolean isFollowing();

    /** Refresh direct follow and constraints now, even when paused. Never advances time.
     * Smoothed tracking advances only in engine.update, after actions and before the HUD. */
    void sync();

    /** Instant logical center, subject to limits. Does not stop tracking. */
    CameraAPI center(float x, float y);

    /** Full world rectangle, in min/max order. An axis smaller than the view is centered. */
    CameraAPI bounds(float minX, float minY, float maxX, float maxY);

    /** Already inset limits of the center. Never subtracts a second half-viewport. */
    CameraAPI centerBounds(float minX, float minY, float maxX, float maxY);

    /** Snapshot the resolved world extent of an orthogonal Tiled layer. Reapply after editing the map. */
    CameraAPI boundsFromLayer(TiledLayerFacade layer);
    CameraAPI clearBounds();

    /** Positive LibGDX zoom. Visible spans are viewport spans multiplied by zoom. */
    CameraAPI zoom(float zoom);
    float zoom();

    /** Cancel camera actions, clear follow and limits and restore the pose and zoom at first access. */
    void reset();
}
