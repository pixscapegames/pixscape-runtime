package games.pixscape.runtime.api;

import com.badlogic.gdx.math.Vector2;

/**
 * Scene-thread coordinates from READY until retirement. Reacquire on a scene change.
 * All axes point right and up. Screen coordinates are logical pixels from the window's
 * bottom left (ScreenBatch), never framebuffer pixels or top-left input coordinates.
 * World points are layer pixels before parallax. HUD points are stage units from the
 * active HUD stage's bottom left, not widget-local coordinates.
 *
 * <p>Update the bound 2D camera matrices after moving it. In a drawing callback the
 * world viewport and layer offsets are those of the rendering frame. Outside rendering
 * apply the world GL viewport first. Each world conversion then reads that live viewport
 * and current layer properties. Viewport offsets and bars are preserved, without clipping.
 * HUD conversions use the active stage viewport at the time of the call.</p>
 *
 * <p>Reuse a caller-owned output. False means an unavailable viewport or projection
 * (including missing HUD for HUD operations), leaving the output unchanged. Invalid
 * arguments and retired scenes throw.</p>
 */
public interface CoordinatesAPI {
    /** Layer pixels to logical screen pixels through the world viewport. */
    boolean worldToScreen(int layer, float x, float y, Vector2 out);

    /** Logical screen pixels to layer pixels on the world Z=0 plane. */
    boolean screenToWorld(int layer, float x, float y, Vector2 out);

    /** Layer pixels to stage units through both viewports. */
    boolean worldToHud(int layer, float x, float y, Vector2 out);

    /** Stage units to layer pixels through both viewports. */
    boolean hudToWorld(int layer, float x, float y, Vector2 out);

    /** Stage units to logical screen pixels for ScreenBatch. */
    boolean hudToScreen(float x, float y, Vector2 out);

    /**
     * Logical screen pixels (bottom left) to HUD stage units. For top-left touch input use
     * {@code Gdx.graphics.getHeight() - inputY} as y. Viewport bars are not clipped.
     * Returns false without changing out if the HUD projection is unavailable.
     */
    default boolean screenToHud(float x, float y, Vector2 out) {
        return false;
    }

    /** True when the current HUD is attached and its stage viewport is usable. */
    boolean hudAvailable();
}
