package games.pixscape.runtime.render.lighting;

import org.junit.Test;

import static org.junit.Assert.*;

public class GroundGeometryTest {
    private static final int[] CORNERS = {0, 1, 2, 0, 2, 3};
    // Two inverse-projection operations and the forward projection at the largest fixture coordinate.
    private static final float EPS = 4 * Math.ulp(4096f);

    @Test
    public void onePlaneAndTwelveQuadsAgreeOnEveryEdgeAndIntersection() {
        for (float altitude : new float[]{0, 123, -200, 17.375f}) {
            float[] full = ground(-2048, -1536, 4096, 3072, altitude);
            for (int row = 0; row < 3; row++) {
                for (int column = 0; column < 4; column++) {
                    int x = column * 1024 - 2048, y = row * 1024 - 1536;
                    float[] tile = ground(x, y, 1024, 1024, altitude);
                    // Both incident quads (four at a crossing) sample the same reference point.
                    for (int j = 0; j <= 4; j++) {
                        for (int i = 0; i <= 4; i++) {
                            float u = i * .25f, v = j * .25f;
                            float ru = (column + u) / 4, rv = (row + v) / 3;
                            for (int axis = 0; axis < 3; axis++) {
                                float expected = sample(full, ru, rv, axis, rv >= ru);
                                assertEquals(expected, sample(tile, u, v, axis, v >= u), EPS);
                                if (i == j) {
                                    assertEquals(expected, sample(tile, u, v, axis, false), EPS);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private static float sample(float[] a, float u, float v, int axis, boolean upper) {
        // Independent barycentric weights for BL-TL-TR and BL-TR-BR.
        if (upper) {
            return (1 - v) * a[axis] + (v - u) * a[8 + axis] + u * a[16 + axis];
        }
        return (1 - u) * a[24 + axis] + v * a[32 + axis] + (u - v) * a[40 + axis];
    }

    private static float[] ground(int x, int y, int w, int h, float altitude) {
        float[] q = {x, y, x, y + h, x + w, y + h, x + w, y};
        float[] a = new float[48];
        SpriteSurfaceSupport.ground(a, q, altitude);
        assertGround(q, a, altitude);
        return a;
    }

    static void assertGround(float[] q, float[] a, float altitude) {
        assertEquals(48, a.length);
        for (int i = 0; i < CORNERS.length; i++) {
            int c = CORNERS[i], o = i * 8;
            float sx = q[c * 2], sy = q[c * 2 + 1];
            assertEquals(sy - altitude + sx / 2, a[o], EPS);
            assertEquals(sy - altitude - sx / 2, a[o + 1], EPS);
            assertEquals(altitude, a[o + 2], 0);
            assertEquals(sx, LightingCoordinates.screenX(a[o], a[o + 1]), EPS);
            assertEquals(sy, LightingCoordinates.screenY(a[o], a[o + 1], a[o + 2]), EPS);
            assertEquals(c >= 2 ? 1 : 0, a[o + 3], 0);
            assertEquals(c == 1 || c == 2 ? 1 : 0, a[o + 4], 0);
            assertEquals(0, a[o + 5], 0);
            assertEquals(0, a[o + 6], 0);
            assertEquals(1, a[o + 7], 0);
        }
    }

    @Test
    public void spriteStillRestartsAtItsFootWhileGroundSharesTheSamePhysicalEdge() {
        float[] bottom = {-512, -1024, -512, 0, 512, 0, 512, -1024};
        float[] top = {-512, 0, -512, 1024, 512, 1024, 512, 0};
        float[] a = new float[48], b = new float[48];
        SpriteSurfaceSupport.sheet(a, bottom, .5f, 0, 0, 1, -1);
        SpriteSurfaceSupport.sheet(b, top, .5f, 0, 0, 1, -1);
        assertEquals(1024, a[10], 0);
        assertEquals(0, b[2], 0);
        SpriteSurfaceSupport.ground(a, bottom, 33);
        SpriteSurfaceSupport.ground(b, top, 33);
        for (int axis = 0; axis < 3; axis++) {
            assertEquals(a[8 + axis], b[axis], 0);
            assertEquals(a[16 + axis], b[40 + axis], 0);
        }
    }

    @Test
    public void independentCornerOffsetsDoNotRequireAParallelogram() {
        float[] q = {-51.23f, -20.6f, -42, 8, 77, 12, 72, -21.1f};
        float[] a = new float[48];
        for (int i = 0; i < 8; i += 2) {
            q[i] += 1.375f;
            q[i + 1] -= 3.25f;
            float[] expected = q.clone();
            SpriteSurfaceSupport.ground(a, q, -7.375f);
            assertArrayEquals(expected, q, 0);
            assertGround(expected, a, -7.375f);
        }
    }
}
