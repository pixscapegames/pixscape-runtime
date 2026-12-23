package games.pixscape.runtime.helper;

import com.badlogic.gdx.math.Vector2;

public final class ParallaxHelper {

    private ParallaxHelper() {
    }

    /**
     * Convention:
     * - {@code factor = 1} means no parallax ({@code offset 0,0})
     * - {@code factor < 1} means a "far" layer (moves slower than the camera)
     * - {@code factor > 1} means a "near" layer (moves faster than the camera)
     */
    public static void computeParallaxOffset(
            float cameraX,
            float cameraY,
            float factorX,
            float factorY,
            Vector2 out
    ) {
        out.set(offsetBetween(factorX, 1f, cameraX), offsetBetween(factorY, 1f, cameraY));
    }

    /** Source display offset minus destination display offset, subtracting before scaling. */
    public static float offsetBetween(float from, float to, float camera) {
        return (to - from) * camera;
    }

    public static float factor(float value) {
        return Float.isNaN(value) ? 1f : value;
    }

}
