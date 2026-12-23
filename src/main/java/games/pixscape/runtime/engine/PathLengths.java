package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Path;
import com.badlogic.gdx.math.Vector2;

/** Prepared once per speed definition. Only the baked curve data is shared. */
final class PathLengths {
    private static final int SEGMENTS = 1024;
    private final double[] length = new double[SEGMENTS + 1];

    PathLengths(Path<Vector2> path) {
        Vector2 previous = path.valueAt(new Vector2(), 0f);
        Vector2 point = new Vector2();
        for (int i = 1; i <= SEGMENTS; i++) {
            path.valueAt(point, (float) i / SEGMENTS);
            length[i] = length[i - 1] + previous.dst(point);
            previous.set(point);
        }
        if (!Double.isFinite(total())) {
            throw new IllegalArgumentException("Expected a finite path.");
        }
    }

    double total() {
        return length[SEGMENTS];
    }

    float parameter(double distance) {
        if (distance >= total()) {
            return 1f;
        }
        if (distance <= 0) {
            return 0f;
        }
        // Upper bound skips identically positioned samples, including an initial plateau.
        int lo = 0, hi = SEGMENTS;
        while (hi > lo + 1) {
            int mid = (lo + hi) >>> 1;
            if (length[mid] <= distance) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return (float) ((lo + (distance - length[lo]) / (length[hi] - length[lo])) / SEGMENTS);
    }
}
