package games.pixscape.runtime.animation;

/**
 * Entity-owned creation pose. The support point is expressed in reference pixels.
 * Logical dimensions independently scale both the point and every source pixel.
 */
public final class AnimationReference {
    public int width, height;
    public float x, y;

    public AnimationReference() {
    }

    public AnimationReference(int width, int height, float x, float y) {
        this.width = width;
        this.height = height;
        this.x = x;
        this.y = y;
        validate();
    }

    public void validate() {
        if (width <= 0 || height <= 0 || !Float.isFinite(x) || !Float.isFinite(y)) {
            throw new IllegalArgumentException("Invalid animation reference dimensions or support point");
        }
    }

    public static AnimationReference copy(AnimationReference source) {
        return source == null ? null : new AnimationReference(source.width, source.height, source.x, source.y);
    }

    public static boolean same(AnimationReference a, AnimationReference b) {
        return a == b || (a != null && b != null && a.width == b.width && a.height == b.height
                && a.x == b.x && a.y == b.y);
    }
}
