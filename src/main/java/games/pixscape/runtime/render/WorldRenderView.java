package games.pixscape.runtime.render;

import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Matrix4;
import games.pixscape.runtime.service.ShaderRegistry;

/** Internal frame-local bounds in the same display space as the submitted XY positions. */
public final class WorldRenderView {
    public float minX, minY, maxX, maxY;
    public boolean bounded;
    private float minCandidateX, minCandidateY, maxCandidateX, maxCandidateY;

    /** Invert the affine XY part of the actual clip transform at z=0.
     * Absolute row sums give the extrema of all four inverse-transformed corners.
     */
    public void capture(OrthographicCamera camera) {
        camera.update(false);
        float[] m = camera.combined.val;
        double a = m[Matrix4.M00], b = m[Matrix4.M01], tx = m[Matrix4.M03];
        double c = m[Matrix4.M10], d = m[Matrix4.M11], ty = m[Matrix4.M13];
        double det = a * d - b * c;
        bounded = false;
        minX = minY = maxX = maxY = 0;
        if (det == 0 || m[Matrix4.M30] != 0 || m[Matrix4.M31] != 0 || m[Matrix4.M33] != 1) {
            return;
        }
        double x = (b * ty - d * tx) / det;
        double y = (c * tx - a * ty) / det;
        double hx = (Math.abs(d) + Math.abs(b)) / Math.abs(det);
        double hy = (Math.abs(c) + Math.abs(a)) / Math.abs(det);
        // Inflate inclusive tests for float roundoff at large translations and rotated edges.
        double px = (Math.abs(x) + hx) * 0.0000005;
        double py = (Math.abs(y) + hy) * 0.0000005;
        minCandidateX = (float) (x - hx - px);
        minCandidateY = (float) (y - hy - py);
        maxCandidateX = (float) (x + hx + px);
        maxCandidateY = (float) (y + hy + py);
        // Preserve the exact axis-aligned window for half-open tile and repeat ranges.
        boolean aligned = b == 0 && c == 0;
        minX = aligned ? (float) (x - hx) : minCandidateX;
        minY = aligned ? (float) (y - hy) : minCandidateY;
        maxX = aligned ? (float) (x + hx) : maxCandidateX;
        maxY = aligned ? (float) (y + hy) : maxCandidateY;
        bounded = minX > -Float.MAX_VALUE && maxX < Float.MAX_VALUE
                && minY > -Float.MAX_VALUE && maxY < Float.MAX_VALUE;
    }

    /** Registered custom vertex programs have no declared displacement bound. */
    static boolean unboundedShader(int shader) {
        ShaderOrigin origin = ShaderRegistry.getOrigin(shader);
        return origin != null && origin != ShaderOrigin.CORE;
    }

    public boolean overlaps(float left, float bottom, float right, float top, byte repeat, int shader) {
        if (!bounded || !(left <= right && bottom <= top)) {
            return true;
        }
        boolean outside = ((repeat & RenderRepeatFlags.REPEAT_X) == 0 && (right < minCandidateX || left > maxCandidateX))
                || ((repeat & RenderRepeatFlags.REPEAT_Y) == 0 && (top < minCandidateY || bottom > maxCandidateY));
        return !outside || unboundedShader(shader);
    }

    boolean overlapsQuad(float x1, float y1, float x2, float y2, float x3, float y3, float x4, float y4,
                         float dx, float dy, byte repeat, int shader) {
        return overlaps(Math.min(Math.min(x1, x2), Math.min(x3, x4)) + dx,
                Math.min(Math.min(y1, y2), Math.min(y3, y4)) + dy,
                Math.max(Math.max(x1, x2), Math.max(x3, x4)) + dx,
                Math.max(Math.max(y1, y2), Math.max(y3, y4)) + dy, repeat, shader);
    }
}
