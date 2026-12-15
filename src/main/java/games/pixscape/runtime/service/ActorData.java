package games.pixscape.runtime.service;

import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.api.SpatialActorDef;

/** INTERNAL. Read-only access for Spatial during frame composition. */
public final class ActorData {
    final int layer;
    final long serial;
    final Vector2 offset = new Vector2();
    private final float dx, dy, radius, altitude, left, bottom, right, top;
    private float x, y, cos, sin;
    private float footX, footY, minX, minY, maxX, maxY;

    ActorData(SpatialActorDef def, long serial) {
        this.serial = serial;
        layer = def.layer();
        radius = def.radius();
        dx = def.footX();
        dy = def.footY();
        altitude = def.altitude();
        left = def.left();
        bottom = def.bottom();
        right = left + def.width();
        top = bottom + def.height();
        move(0, 0, 0);
    }

    void move(float x, float y, float radians) {
        float c = (float) Math.cos(radians);
        float s = (float) Math.sin(radians);
        float fx = x + dx * c - dy * s;
        float fy = y + dx * s + dy * c;
        // Extrema of the four transformed corners, using the same arithmetic as transform.
        float xl = x + left * c;
        float xr = x + right * c;
        float yl = y + left * s;
        float yr = y + right * s;
        float x0 = Math.min(xl, xr) - Math.max(bottom * s, top * s);
        float x1 = Math.max(xl, xr) - Math.min(bottom * s, top * s);
        float y0 = Math.min(yl, yr) + Math.min(bottom * c, top * c);
        float y1 = Math.max(yl, yr) + Math.max(bottom * c, top * c);
        float low = altitude + y0 - fy;
        if (!(x1 > x0 && y1 > y0) || !Float.isFinite(x1 - x0) || !Float.isFinite(y1 - y0)
                || !Float.isFinite(low) || !Float.isFinite(low + (y1 - y0))
                || !Float.isFinite(Math.max(Math.abs(fx), Math.abs(fy)) + radius)
                || !(fx + radius > fx - radius && fy + radius > fy - radius)
                || !Float.isFinite((fx + radius) - (fx - radius))) {
            throw new IllegalArgumentException("Invalid pose or bounds for Spatial actor " + serial);
        }
        this.x = x;
        this.y = y;
        cos = c;
        sin = s;
        footX = fx;
        footY = fy;
        minX = x0;
        minY = y0;
        maxX = x1;
        maxY = y1;
    }

    Vector2 transform(float u, float v, Vector2 out) {
        float wx = x + u * cos - v * sin;
        float wy = y + u * sin + v * cos;
        if (out == null || !Float.isFinite(wx) || !Float.isFinite(wy)) {
            throw new IllegalArgumentException("Invalid point or output for Spatial actor " + serial);
        }
        return out.set(wx, wy);
    }

    public int layer() {
        return layer;
    }

    public long serial() {
        return serial;
    }

    public float offsetX() {
        return offset.x;
    }

    public float offsetY() {
        return offset.y;
    }

    public float footX() {
        return footX;
    }

    public float footY() {
        return footY;
    }

    public float altitude() {
        return altitude;
    }

    public float radius() {
        return radius;
    }

    public float minX() {
        return minX;
    }

    public float maxX() {
        return maxX;
    }

    public float minY() {
        return minY;
    }

    public float maxY() {
        return maxY;
    }
}
