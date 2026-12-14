package games.pixscape.runtime.service;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.TextureAtlasData;
import games.pixscape.runtime.api.Quad;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.Random;

import static org.junit.Assert.*;

public class QuadRegionMathTest {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private AtlasAssetIndex descriptor(boolean flip) throws Exception {
        FileHandle file = new FileHandle(folder.newFile());
        file.writeString("absent.png\nsize:2048,2048\n"
                + "image__a1\nbounds:113,61,13,7\nrotate:90\noffsets:3,2,23,14\n"
                + "tiny__a2\nbounds:2047,2047,1,1\n"
                + "strip__a3\nbounds:511,13,1,19\n", false);
        return AtlasAssetIndex.fromDescriptor("scene", new TextureAtlasData(file, file.parent(), flip));
    }

    private static AtlasRegionMetadata frame(int mask, int size) {
        AtlasRegionMetadata.Page page = new AtlasRegionMetadata.Page(
                new AtlasAssetIndex.Publication(true), "test", 2048, 2048, 1, 0);
        boolean x = (mask & 1) != 0;
        boolean y = (mask & 2) != 0;
        boolean rotated = (mask & 4) != 0;
        float a = 1131 / 2048f;
        float b = 1253 / 2048f;
        float c = a + size / 2048f;
        float d = b + 17 / 2048f;
        return new AtlasRegionMetadata(page, "image", 0, -1, 1131, 1253, size, 17,
                800, 800, 3, 5, rotated, rotated ? 90 : 0, x ? c : a, y ? d : b, x ? a : c, y ? b : d, size, 17);
    }

    @Test
    public void parserTrimAndPackingAreAppliedOnceAroundOriginalPivot() throws Exception {
        for (boolean flip : new boolean[]{true, false}) {
            AtlasAssetIndex index = descriptor(flip);
            try {
                AtlasRegionMetadata m = index.get(1).metadata();
                assertEquals(7, m.pixelWidth());
                assertEquals(13, m.pixelHeight());
                assertTrue(m.rotate);
                assertEquals(flip, m.flipY());
                Quad q = new Quad().setOrigin(8, 9).setScale(-2, .5f).setRotation(90);
                QuadRegionMath.setTrimmedBounds(m, q, 10, 20, 46, 42);
                float bottom = flip ? 15 : 6;
                float[] xs = {6, 6, 32, 32};
                float[] ys = {bottom, bottom + 21, bottom + 21, bottom};
                float[] buffer = new float[20];
                QuadRegionMath.toAtlas(m, q, buffer, 0);
                assertEquals(46, q.getWidth(), 0);
                assertEquals(42, q.getHeight(), 0);
                for (int i = 0; i < 4; i++) {
                    assertEquals(xs[i], q.getLocalX(i), 0);
                    assertEquals(ys[i], q.getLocalY(i), 0);
                    assertEquals(18 - (ys[i] - 9) * .5, buffer[i * 5], .00001);
                    assertEquals(29 - (xs[i] - 8) * 2, buffer[i * 5 + 1], .00001);
                    assertEquals((i == 0 || i == 3 ? 120 : 113) / 2048f, buffer[5 * i + 3], 0);
                    assertEquals(((i < 2) ^ flip ? 74 : 61) / 2048f, buffer[5 * i + 4], 0);
                }
                Quad explicit = new Quad().setVertices(4, 9, 6, 7, 1, 2, 20, 5);
                QuadRegionMath.toAtlas(m, explicit, buffer, 0);
                assertEquals(4, buffer[0], 0);
                assertEquals(9, buffer[1], 0);
                assertEquals(20, buffer[15], 0);
                assertEquals(5, buffer[16], 0);
                assertEquals(2047.25f / 2048, index.get(2).metadata().u1(), 0);
                assertEquals(2047.75f / 2048, index.get(2).metadata().u2(), 0);
                assertEquals(511f / 2048, index.get(3).metadata().u1(), 0);
            } finally {
                index.dispose();
            }
        }
    }

    private double localError;
    private double pageError;
    private int count;

    private void roundTrips(AtlasRegionMetadata m, Random random) {
        Quad q = new Quad().setBounds(2, 3, 7, 11).setRotation(29).setPackedColor(1, -0f);
        Quad decoded = new Quad();
        float[] page = new float[25];
        float[] restored = new float[20];
        float[] scratch = new float[20];
        float[] initial = new float[20];
        for (int sample = 0; sample < 256; sample++) {
            if (sample > 0) {
                for (int c = 0; c < 4; c++) {
                    q.setUV(c, random.nextFloat(), random.nextFloat());
                }
            }
            q.copyVertices(initial, 0);
            QuadRegionMath.toAtlas(m, q, page, 3);
            QuadRegionMath.fromAtlas(m, page, 3, decoded, scratch);
            for (int i = 0; i < 20; i++) {
                if (i % 5 < 3) {
                    assertEquals(Float.floatToRawIntBits(initial[i]), Float.floatToRawIntBits(page[i + 3]));
                    continue;
                }
                boolean horizontal = i % 5 == 3;
                float start = horizontal ? m.u1() : m.v1();
                float end = horizontal ? m.u2() : m.v2();
                int c = i / 5;
                float local = horizontal ^ m.rotate ? q.getU(c) : q.getV(c);
                double t = m.rotate && !horizontal ? 1.0 - local : local;
                float expected = (float) ((1 - t) * start + t * end);
                assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(page[3 + i]));
                float actual = horizontal ^ m.rotate ? decoded.getU(c) : decoded.getV(c);
                double span = Math.abs((double) end - start);
                double error = Math.abs((double) actual - local);
                localError = Math.max(localError, error);
                assertTrue(error <= .5 * Math.ulp(expected) / span + Math.ulp(actual));
                if (sample == 0) {
                    assertEquals(Float.floatToRawIntBits(local), Float.floatToRawIntBits(actual));
                }
                // Independent page inputs, including exact endpoints, rather than only forward outputs.
                if (sample != 0) {
                    page[i + 3] = (float) (start + ((double) end - start) * random.nextDouble());
                }
            }
            float[] original = page.clone();
            QuadRegionMath.fromAtlas(m, page, 3, decoded, scratch);
            assertArrayEquals(original, page, 0);
            QuadRegionMath.toAtlas(m, decoded, restored, 0);
            for (int i = 0; i < 20; i++) {
                if (i % 5 < 3 || sample == 0) {
                    assertEquals(Float.floatToRawIntBits(original[3 + i]), Float.floatToRawIntBits(restored[i]));
                } else {
                    double span = i % 5 == 3 ? Math.abs(m.u2() - m.u1()) : Math.abs(m.v2() - m.v1());
                    double error = Math.abs((double) original[3 + i] - restored[i]);
                    pageError = Math.max(pageError, error);
                    assertTrue(error <= Math.ulp(1f) * span + .5 * Math.ulp(restored[i]));
                }
            }
            count += 8;
        }
    }

    @Test
    public void signedAxesPackingAndTinyFramesRespectFloatQuantization() throws Exception {
        Random random = new Random(610054);
        for (int mask = 0; mask < 8; mask++) {
            for (int width : new int[]{1, 31, 613}) {
                roundTrips(frame(mask, width), random);
            }
        }
        for (boolean flip : new boolean[]{true, false}) {
            AtlasAssetIndex index = descriptor(flip);
            try {
                for (int id = 1; id <= 3; id++) {
                    roundTrips(index.get(id).metadata(), random);
                }
            } finally {
                index.dispose();
            }
        }
        System.out.println("UV components each way=" + count + " maxLocal=" + localError + " maxPage=" + pageError);
    }

    @Test
    public void rejectsEvenOneFloatOutsideWithoutChangingDestination() {
        float[] data = new float[20];
        Quad out = new Quad().setPosition(5, 6);
        for (int mask = 0; mask < 8; mask++) {
            AtlasRegionMetadata m = frame(mask, 3);
            QuadRegionMath.toAtlas(m, new Quad(), data, 0);
            for (float v : new float[]{Math.nextDown(Math.min(m.v1(), m.v2())),
                    Math.nextUp(Math.max(m.v1(), m.v2())), Float.NaN, Float.POSITIVE_INFINITY}) {
                data[19] = v;
                assertThrows(IllegalArgumentException.class,
                        () -> QuadRegionMath.fromAtlas(m, data, 0, out, new float[20]));
                assertEquals(5, out.getX(), 0);
                assertEquals(6, out.getY(), 0);
            }
            assertThrows(IllegalArgumentException.class,
                    () -> QuadRegionMath.fromAtlas(m, data, Integer.MAX_VALUE, out, new float[20]));
            assertThrows(IllegalArgumentException.class, () -> QuadRegionMath.fromAtlas(m, data, 0, out, data));
        }
        AtlasRegionMetadata flat = new AtlasRegionMetadata("flat", 0, 0, 0, 1, 1, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> QuadRegionMath.toAtlas(flat, out, data, 0));
    }
}
