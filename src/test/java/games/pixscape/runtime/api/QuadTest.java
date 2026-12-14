package games.pixscape.runtime.api;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.utils.NumberUtils;
import org.junit.Test;

import static org.junit.Assert.*;

public class QuadTest {
    private static Quad sample() {
        return new Quad().setBounds(3, -9, 20, 10).setOrigin(5, 2).setScale(-2, .5f).setRotation(37)
                .setVertices(-1, 2, 4, 17, 23, 8, 19, -6)
                .setUVs(.33f, .29f, .94f, .68f, .14f, .11f, .55f, .98f)
                .setColors(Color.BLUE, Color.ORANGE, Color.WHITE, Color.RED)
                .setAlpha(0, .1f).setAlpha(1, .2f).setAlpha(2, .3f).setAlpha(3, .4f);
    }

    private static float[] export(Quad q) {
        float[] result = new float[Quad.FLOATS];
        q.copyVertices(result, 0);
        return result;
    }

    private static void bits(float expected, float actual) {
        assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual));
    }

    private static void same(Quad a, Quad b) {
        bits(a.getX(), b.getX());
        bits(a.getY(), b.getY());
        bits(a.getWidth(), b.getWidth());
        bits(a.getHeight(), b.getHeight());
        bits(a.getOriginX(), b.getOriginX());
        bits(a.getOriginY(), b.getOriginY());
        bits(a.getScaleX(), b.getScaleX());
        bits(a.getScaleY(), b.getScaleY());
        bits(a.getRotation(), b.getRotation());
        for (int i = 0; i < 4; i++) {
            bits(a.getLocalX(i), b.getLocalX(i));
            bits(a.getLocalY(i), b.getLocalY(i));
        }
        float[] left = export(a);
        float[] right = export(b);
        for (int i = 0; i < left.length; i++) {
            bits(left[i], right[i]);
        }
    }

    @Test
    public void unitDefaultsAndPoolReuse() {
        Quad q = new Quad();
        assertArrayEquals(new int[]{0, 1, 2, 3, 5, 20}, new int[]{Quad.BOTTOM_LEFT, Quad.TOP_LEFT,
                Quad.TOP_RIGHT, Quad.BOTTOM_RIGHT, Quad.VERTEX_SIZE, Quad.FLOATS});
        float w = Color.WHITE.toFloatBits();
        assertArrayEquals(new float[]{0, 0, w, 0, 1, 0, 1, w, 0, 0, 1, 1, w, 1, 0, 1, 0, w, 1, 1}, export(q), 0);
        Quad reused = sample();
        for (int i = 0; i < 1000; i++) {
            assertSame(reused, reused.set(sample()).rotate(i).flipX().reset());
            same(q, reused);
        }
    }

    @Test
    public void copiesOwnLocalGeometryCacheAndAppearanceEvenWhenDirty() {
        for (boolean clean : new boolean[]{true, false}) {
            Quad a = sample();
            if (clean) {
                export(a);
            }
            Quad b = new Quad(a);
            Quad c = new Quad().set(a);
            assertSame(a, a.set(a));
            same(sample(), a);
            a.reset();
            same(sample(), b);
            b.setVertex(1, 0, 9).translate(1, 2).flipX().setColor(Color.RED);
            same(sample(), c);
            same(sample().rotate(4), c.rotate(4));
        }
    }

    @Test
    public void rectangularPositionsMatchSpriteWithPivotAndReflections() {
        Sprite sprite = new Sprite();
        sprite.setBounds(-7, 11, 64, 13);
        sprite.setOrigin(7, -3);
        Quad q = new Quad().setBounds(-7, 11, 64, 13).setOrigin(7, -3);
        for (float angle : new float[]{0, 37, -71, 90, 180, 270, 313.75f}) {
            for (float sx : new float[]{-2, 0, .25f, 1}) {
                sprite.setScale(sx, .75f);
                sprite.setRotation(angle);
                q.setScaleX(sx).setScaleY(.75f).setRotation(angle);
                float[] expected = sprite.getVertices();
                for (int i = 0; i < 4; i++) {
                    // Sprite derives corner 3 by subtraction in single precision.
                    assertEquals(expected[i * 5], q.getTransformedX(i), 4 * Math.ulp(128f));
                    assertEquals(expected[i * 5 + 1], q.getTransformedY(i), 4 * Math.ulp(128f));
                }
            }
        }
    }

    @Test
    public void logicalBoxAndLocalCoordinatesAreIndependent() {
        Quad q = sample().setPosition(7, 11).setX(9).setY(13).translate(3, 5).translateX(1).translateY(-2);
        bits(13, q.getX());
        bits(16, q.getY());
        q.setCenter(41, 12);
        bits(31, q.getX());
        bits(7, q.getY());
        q.setCenterX(22).setCenterY(35).setOriginCenter();
        bits(22, q.getCenterX());
        bits(35, q.getCenterY());
        bits(10, q.getOriginX());
        bits(5, q.getOriginY());
        q.setOrigin(2, -3).setOriginBasedPosition(20, 30).setRotation(90);
        bits(18, q.getX());
        bits(33, q.getY());
        bits(23, q.getLocalX(2));
        bits(8, q.getLocalY(2));
        // T + O = (20,30). Scaled displacement = (-42,5.5).
        assertEquals(14.5, q.getTransformedX(2), .00001);
        assertEquals(-12, q.getTransformedY(2), .00001);
        q.setSize(40, 5);
        bits(46, q.getLocalX(2));
        bits(4, q.getLocalY(2));
        bits(4, q.getOriginX());
        bits(-1.5f, q.getOriginY());
        q.setWidth(20).setHeight(10);
        same(sample().setOrigin(2, -3).setPosition(18, 33).setRotation(90), q);
        q.setBounds(4, 8, 32, 63);
        same(sample().setOrigin(2, -3).setRotation(90).setPosition(4, 8).setSize(32, 63)
                .setOrigin(2, -3).setVertices(0, 0, 0, 63, 32, 63, 32, 0), q);
    }

    @Test
    public void arbitraryTopologySurvivesRepeatedChangesWithoutAccumulatingTransforms() {
        Quad q = new Quad().setVertex(0, -6, 8).setVertex(1, 3, -5)
                .setVertex(2, -1, 2).setVertex(3, 8, 14);
        Quad ref = new Quad(q);
        for (int round = 0; round < 360; round++) {
            q.rotate(1).setScale(round - 90, round + 1).setPosition(round, -round);
            export(q);
        }
        q.setRotation(0).setPosition(0, 0).setScale(1);
        same(ref, q);
        bits(-6, q.getMinX());
        bits(8, q.getMaxX());
        bits(-5, q.getMinY());
        bits(14, q.getMaxY());
        q.setVertices(0, 0, 3, 3, 0, 3, 3, 0);
        bits(3, q.getTransformedX(1));
        bits(0, q.getTransformedX(2));
        q.setVertex(2, 3, 3).setScale(0).setPosition(-3, 1);
        bits(-3, q.getMaxX());
        bits(1, q.getMinY());
    }

    @Test
    public void arbitraryPairsMoveTogetherInEightOrientations() {
        int[][] permutations = {{0,1,2,3}, {3,0,1,2}, {2,3,0,1}, {1,2,3,0},
                {3,2,1,0}, {0,3,2,1}, {1,0,3,2}, {2,1,0,3}};
        Quad source = sample();
        for (int i = 0; i < 8; i++) {
            Quad q = new Quad(source);
            if (i >= 4) {
                q.flipX();
            }
            for (int turn = 0; turn < i % 4; turn++) {
                q.rotateUV90(true);
            }
            Quad expected = new Quad(source);
            for (int c = 0; c < 4; c++) {
                expected.setUV(c, source.getU(permutations[i][c]), source.getV(permutations[i][c]));
            }
            same(expected, q);
            if (i == 6) {
                same(expected, new Quad(source).flipY());
            }
            same(q, new Quad(q).rotateUV90(false).rotateUV90(true).flipX().flipX().flipY().flipY());
        }
        same(new Quad(), new Quad().setUV(1, .2f, .1f).flipX().resetUVs());
    }

    @Test
    public void colorsAreCopiedAndDecodedWithLibGdxRules() {
        Color mutable = new Color(.3f, .8f, .21f, .7f);
        float packed = mutable.toFloatBits();
        Quad q = sample().setColor(mutable);
        mutable.set(Color.BLACK);
        for (int c = 0; c < 4; c++) {
            bits(packed, q.getPackedColor(c));
            assertSame(mutable, q.getColor(c, mutable));
            bits(mutable.a, q.getAlpha(c));
            bits(packed, mutable.toFloatBits());
        }
        q.setColor(1, Color.RED).setColor(2, 0, 0, 1, 0).setAlpha(1, .5f);
        bits(packed, q.getPackedColor(0));
        bits(Color.toFloatBits(1f, 0f, 0f, .5f), q.getPackedColor(1));
        bits(Color.toFloatBits(0f, 0f, 1f, 0f), q.getPackedColor(2));
        for (int alpha = 0; alpha < 256; alpha += 2) {
            float word = NumberUtils.intToFloatColor(alpha << 24 | 0x372fad);
            q.setPackedColor(word);
            bits(word, q.getPackedColor(3));
            bits((NumberUtils.floatToIntColor(word) >>> 24) / 255f, q.getAlpha(3));
            bits(q.getColor(3, mutable).a, q.getAlpha(3));
        }
        same(new Quad(), new Quad().setColor(1, 0, 0, 1).resetColor());
    }

    @Test
    public void gradientsFollowLogicalCornersAndKeepIndependentRgb() {
        Quad q = sample().setHorizontalGradient(Color.BLUE, Color.WHITE).setVerticalAlphaGradient(1, 0);
        same(sample().setColors(Color.BLUE, Color.BLUE, Color.WHITE, Color.WHITE)
                .setAlpha(1, 0).setAlpha(2, 0), q);
        q.setVerticalGradient(Color.RED, Color.YELLOW).setHorizontalAlphaGradient(0, 1);
        same(sample().setColors(Color.RED, Color.YELLOW, Color.YELLOW, Color.RED)
                .setAlpha(0, 0).setAlpha(1, 0), q);
        q = sample().setHorizontalAlphaGradient(0, 1).rotate(27).setScale(-3).flipY();
        for (int c = 0; c < 4; c++) {
            int rgb = Float.floatToRawIntBits(sample().getPackedColor(c)) & 0xffffff;
            assertEquals(rgb | (c < 2 ? 0 : 0xfe000000), Float.floatToRawIntBits(export(q)[5 * c + 2]));
        }
        same(sample().setAlpha(0), sample().setVerticalAlphaGradient(0, 0));
        same(sample().setColor(Color.WHITE), sample().setHorizontalGradient(Color.WHITE, Color.WHITE));
    }

    @Test
    public void layoutAndImportFreezeFinalPositionsWithoutAliasing() {
        Quad q = sample().setPackedColor(0, 0f).setPackedColor(1, -0f);
        float[] data = new float[24];
        data[2] = data[23] = 45;
        q.copyVertices(data, 3);
        bits(45, data[2]);
        bits(45, data[23]);
        int[] columns = {Batch.X1, Batch.Y1, Batch.C1, Batch.U1, Batch.V1,
                Batch.X2, Batch.Y2, Batch.C2, Batch.U2, Batch.V2, Batch.X3, Batch.Y3, Batch.C3, Batch.U3, Batch.V3,
                Batch.X4, Batch.Y4, Batch.C4, Batch.U4, Batch.V4};
        for (int i = 0; i < columns.length; i++) {
            assertEquals(i, columns[i]);
        }
        Quad imported = sample().setVertices(data, 3);
        bits(0, imported.getRotation());
        bits(0, imported.getX());
        bits(0, imported.getY());
        bits(0, imported.getOriginX());
        bits(0, imported.getOriginY());
        bits(1, imported.getWidth());
        bits(1, imported.getHeight());
        bits(1, imported.getScaleX());
        bits(1, imported.getScaleY());
        for (int c = 0; c < 4; c++) {
            int i = 3 + c * 5;
            bits(q.getTransformedX(c), data[i]);
            bits(q.getTransformedY(c), data[i + 1]);
            bits(q.getPackedColor(c), data[i + 2]);
            bits(q.getU(c), data[i + 3]);
            bits(q.getV(c), data[i + 4]);
            bits(data[i], imported.getLocalX(c));
            bits(data[i + 1], imported.getLocalY(c));
        }
        java.util.Arrays.fill(data, 9);
        imported.translateX(1).translateX(-1);
        for (int i = 0; i < Quad.FLOATS; i++) {
            bits(export(q)[i], export(imported)[i]);
        }
        bits(0f, imported.getPackedColor(0));
        bits(-0f, imported.getPackedColor(1));
    }

    private static void rejects(Quad q, Runnable action) {
        Quad before = new Quad(q);
        assertThrows(IllegalArgumentException.class, action::run);
        same(before, q);
    }

    @Test
    public void invalidChangesAreAtomicIncludingLastComponentAndOffsetOverflow() {
        Quad q = sample();
        for (int i : new int[]{Integer.MIN_VALUE, -1, 4, Integer.MAX_VALUE}) {
            rejects(q, () -> q.setVertex(i, 1, 2));
            rejects(q, () -> q.getTransformedY(i));
            rejects(q, () -> q.setUV(i, .2f, .2f));
            rejects(q, () -> q.setColor(i, Color.RED));
            rejects(q, () -> q.setAlpha(i, .3f));
        }
        for (int offset : new int[]{-1, 1, Integer.MAX_VALUE}) {
            rejects(q, () -> q.copyVertices(new float[20], offset));
            rejects(q, () -> q.setVertices(new float[20], offset));
        }
        rejects(q, () -> q.copyVertices(null, 0));
        rejects(q, () -> q.setVertices(null, 0));
        rejects(q, () -> q.copyVertices(new float[19], 0));
        rejects(q, () -> q.setVertices(new float[19], 0));
        rejects(q, () -> q.set(null));
        rejects(q, () -> q.setColors(Color.RED, Color.RED, Color.RED, null));
        rejects(q, () -> q.getColor(0, null));
        rejects(q, () -> q.setPackedColor(Float.intBitsToFloat(0x01000000)));
        for (float v : new float[]{Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY}) {
            rejects(q, () -> q.setVertices(1, 2, 3, 4, 5, 6, 7, v));
            rejects(q, () -> q.setPosition(3, v));
            rejects(q, () -> q.setOrigin(0, v));
            rejects(q, () -> q.setScale(2, v));
            rejects(q, () -> q.rotate(v));
            rejects(q, () -> q.setPackedColor(0, v));
            for (int index = 15; index < 20; index++) {
                float[] data = export(new Quad());
                data[index] = v;
                rejects(q, () -> q.setVertices(data, 0));
            }
        }
        for (float v : new float[]{0, -1, Float.NaN, Float.POSITIVE_INFINITY}) {
            rejects(q, () -> q.setBounds(4, 5, 6, v));
            rejects(q, () -> q.setSize(v, 7));
        }
        for (float v : new float[]{-Float.MIN_VALUE, Math.nextUp(1f), Float.NaN, Float.POSITIVE_INFINITY}) {
            rejects(q, () -> q.setUVs(1, 1, 0, 0, 1, 0, 1, v));
            rejects(q, () -> q.setColor(0, 0, v, 1));
            rejects(q, () -> q.setVerticalAlphaGradient(.3f, v));
            Color invalid = new Color();
            invalid.g = v;
            rejects(q, () -> q.setHorizontalGradient(Color.WHITE, invalid));
        }
    }

    @Test
    public void arithmeticFailuresDoNotPublishPartialData() {
        Quad q = new Quad().setVertex(3, Float.MAX_VALUE, 2);
        rejects(q, () -> q.setWidth(2));
        float[] target = new float[20];
        q.setScale(2);
        assertThrows(IllegalStateException.class, () -> q.copyVertices(target, 0));
        assertArrayEquals(new float[20], target, 0);
        bits(Float.MAX_VALUE, q.setScale(1).getTransformedX(3));
        q.reset().setX(Float.MAX_VALUE);
        rejects(q, () -> q.translateX(Float.MAX_VALUE));
        q.reset().setRotation(Float.MAX_VALUE);
        rejects(q, () -> q.rotate(Float.MAX_VALUE));
    }
}
