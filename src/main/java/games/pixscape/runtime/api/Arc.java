package games.pixscape.runtime.api;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;

/** Immutable parabola in a single Y-up frame. Owns neither time nor endpoints. */
public final class Arc {
    private final float ratio;
    private final float height;

    private Arc(float ratio, float height) {
        if (!Float.isFinite(height) || !Float.isFinite(ratio)) {
            throw new IllegalArgumentException("Expected a finite arc.");
        }
        this.ratio = ratio;
        this.height = height;
    }

    public static Arc fixed(float height) {
        return new Arc(0, height);
    }

    public static Arc proportional(float ratio, float maximum) {
        if (ratio <= 0f || maximum < 0f) {
            throw new IllegalArgumentException("Expected a positive ratio and non-negative height cap.");
        }
        return new Arc(ratio, maximum);
    }

    /** Supply already eased progress. The caller can reproject both endpoints on every draw. */
    public Vector2 sample(float x, float y, float toX, float toY, float u, Vector2 out) {
        float rise = ratio == 0f ? height : Math.min(height, ratio * Vector2.dst(x, y, toX, toY));
        return out.set(MathUtils.lerp(x, toX, u),
                MathUtils.lerp(y, toY, u) + 4f * rise * u * (1f - u));
    }
}
