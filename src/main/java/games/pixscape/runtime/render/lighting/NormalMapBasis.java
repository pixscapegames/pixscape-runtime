package games.pixscape.runtime.render.lighting;

import games.pixscape.runtime.service.NormalMapBinding;

/** Reused by each receiver batch. Columns transform the red and green normal components. */
final class NormalMapBasis {
    // The flat normal slot stays -1 for no map. Slots 0..3 and 4..7 address the
    // same four samplers in LightingShaderSources, with the upper bank selecting Ground.
    static final int GROUND_OFFSET = 4;
    float ux, uy, vx, vy;

    void set(NormalMapBinding map, float[] q, boolean ground, boolean second, boolean flipU, boolean flipV) {
        // Ground follows the actual two color triangles, even with a freely moved TR.
        // Historical sheets use BL->BR and BL->TL on both triangles.
        int u0 = ground && !second ? 2 : 0;
        int u1 = ground && !second ? 4 : 6;
        int v0 = ground && second ? 6 : 0;
        int v1 = ground && second ? 4 : 2;
        float ax = (q[u1] - q[u0]) / map.colorWidth;
        float ay = (q[u1 + 1] - q[u0 + 1]) / map.colorWidth;
        float bx = (q[v1] - q[v0]) / map.colorHeight;
        float by = (q[v1 + 1] - q[v0 + 1]) / map.colorHeight;
        if (ground) {
            // In the orthonormal Ground frame a projected pixel measures 1/sqrt(2)
            // across and sqrt(2) up. Conjugate the image transform by diag(1,2)
            // so that an untransformed image preserves the authored tangent normal.
            ay *= 2f;
            bx *= .5f;
        }
        float det = ax * by - ay * bx;
        if (ground ? det != 0f && Math.abs(det) < Float.POSITIVE_INFINITY : Math.abs(det) > .000001f) {
            // Inverse transpose relative to relief depth. Ground uses the geometric
            // mean stretch (no privileged upright axis). Sheets retain image-up.
            float scale = (float) Math.sqrt(ground ? Math.abs(det) : bx * bx + by * by) / det;
            ux = by * scale;
            uy = -bx * scale;
            vx = -ay * scale;
            vy = ax * scale;
        } else {
            ux = vy = 1f;
            uy = vx = 0f;
        }
        if (flipU) {
            ux = -ux;
            uy = -uy;
        }
        if (flipV) {
            vx = -vx;
            vy = -vy;
        }
    }
}
