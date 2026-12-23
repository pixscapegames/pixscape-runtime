package games.pixscape.runtime.render.lighting;

import com.badlogic.gdx.utils.FloatArray;
import games.pixscape.runtime.AllocationCounter;
import org.junit.Test;

import static org.junit.Assert.*;

public class TilePartitionTest {

    private static float[] polygon(float... uv) {
        float[] p = new float[uv.length * 4];
        for (int i = 0; i < uv.length / 2; i++) {
            int at = i * 8;
            p[at] = i * 2.75f;
            p[at + 1] = -i;
            p[at + 2] = 4;
            p[at + 3] = uv[i * 2];
            p[at + 4] = uv[i * 2 + 1];
            p[at + 5] = i == 0 ? -0f : i;
            p[at + 7] = 1;
        }
        return p;
    }

    private static void sameBits(float[] expected, float[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]));
        }
    }

    @Test
    public void bothClosedHalfPlanesIncludeTheEpsilonBand() {
        float epsilon = .000001f;
        FloatArray out = new FloatArray(0);
        for (float u : new float[]{Math.nextDown(-epsilon), -epsilon, Math.nextUp(-epsilon),
                -0f, 0f, Math.nextDown(epsilon), epsilon, Math.nextUp(epsilon)}) {
            float[] edge = polygon(u, 0, u, .5f, u, 1);
            for (boolean positive : new boolean[]{true, false}) {
                TilePartition.cut(edge, edge.length, 1, 0, -0f, positive, out);
                assertEquals((positive ? u : -u) >= -epsilon ? 24 : 0, out.size);
                if (out.size != 0) {
                    sameBits(edge, out.toArray());
                }
            }
        }
        float[] crossing = polygon(-1, 0, 1, 0, 0, 1);
        TilePartition.cut(crossing, 24, 1, 0, 0, true, out);
        assertEquals(32, out.size);
        for (int k = 0; k < 8; k++) {
            float expected = crossing[k] + .5f * (crossing[k + 8] - crossing[k]);
            assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(out.items[8 + k]));
        }
        TilePartition.cut(crossing, 16, 1, 0, 0, true, out);
        assertEquals(0, out.size);
        assertThrows(IllegalArgumentException.class, () -> TilePartition.addFanSize(Integer.MAX_VALUE, 24));
    }

    @Test
    public void maskOrientationContactDegeneracyAndGenerationOwnership() {
        TilePartition work = new TilePartition();
        float[] square = polygon(0, 0, 0, 1, 1, 1, 1, 0);
        float[] original = square.clone();
        for (float[] mask : new float[][]{polygon(.5f, 0, .5f, 1, 1, 1, 1, 0),
                polygon(1, 0, 1, 1, .5f, 1, .5f, 0)}) {
            work.start(square);
            float[] held = work.current.get(0).items;
            float[] saved = held.clone();
            work.subtract(mask, mask.length);
            sameBits(saved, held);
            assertEquals(1, work.current.size);
            FloatArray left = work.current.get(0);
            assertNotSame(left.items, held);
            assertEquals(.5f, TilePartition.uvArea(left.items, left.size), 0);
            work.visible.size = 0;
            work.visible.append(work.current);
            float[] visible = work.visible.get(0).toArray();
            float[] line = polygon(0, 0, .5f, 0, 1, 0);
            work.subtract(line, line.length);
            assertEquals(1, work.current.size);
            sameBits(visible, work.current.get(0).toArray());
            work.subtract(mask, mask.length);
            sameBits(visible, work.visible.get(0).toArray());
            work.start(line);
            work.subtract(square, square.length);
            assertEquals(0, work.current.size);
        }
        sameBits(original, square);
    }

    @Test
    public void nestedAndConcurrentBorrowersNeverOverwriteAnActiveSlice() throws Exception {
        TilePartition shared = new TilePartition();
        TilePartition outer = shared.acquire();
        try {
            outer.start(polygon(0, 0, 1, 0, 1, 1, 0, 1));
            float[] before = outer.current.get(0).toArray();
            TilePartition nested = shared.acquire();
            try {
                assertNotSame(outer, nested);
                nested.start(polygon(2, 0, 2, 1, 0, 1));
            } finally {
                nested.release();
            }
            var other = new java.util.concurrent.FutureTask<>(() -> {
                TilePartition borrowed = shared.acquire();
                try {
                    borrowed.start(polygon(0, 2, 3, 0, 4, 1));
                    return borrowed;
                } finally {
                    borrowed.release();
                }
            });
            new Thread(other).start();
            assertNotSame(outer, other.get());
            sameBits(before, outer.current.get(0).toArray());
        } finally {
            outer.release();
        }
        TilePartition again = shared.acquire();
        try {
            assertSame(outer, again);
            assertEquals(0, again.current.size);
        } finally {
            again.release();
        }
    }

    @Test
    public void largeSmallLargeFansAndPublishedResultsStayIndependent() {
        TilePartition work = new TilePartition();
        float[] triangle = polygon(0, 0, 0, 1, 1, 1);
        float[] large = new float[257 * 8];
        for (int i = 0; i < large.length; i++) {
            large[i] = (i % 31) / 31f;
        }
        float[] clipped = work.clipImage(large);
        float[] standalone = TilePartition.triangulate(clipped);
        float[] snapshot = standalone.clone();
        float[] completed = work.completeLocal(triangle);
        float[] saved = completed.clone();
        assertTrue(completed.length > triangle.length);
        assertThrows(IllegalArgumentException.class, () -> work.completeLocal(new float[24]));
        sameBits(triangle, work.clipImage(triangle));
        sameBits(large, work.clipImage(large));
        sameBits(large, clipped);
        float[] dest = new float[snapshot.length + 2];
        dest[0] = dest[dest.length - 1] = 17;
        assertEquals(dest.length - 1, TilePartition.writeFan(large, large.length, dest, 1));
        assertEquals(17f, dest[0], 0);
        assertEquals(17f, dest[dest.length - 1], 0);
        sameBits(snapshot, java.util.Arrays.copyOfRange(dest, 1, dest.length - 1));
        sameBits(snapshot, standalone);
        sameBits(saved, completed);
        sameBits(saved, work.completeLocal(triangle));
    }

    private static int partition(TilePartition work, float[] square, float[] hole, float[] out) {
        work.start(square);
        work.subtract(hole, hole.length);
        int cursor = 0;
        for (int i = 0; i < work.current.size; i++) {
            FloatArray p = work.current.get(i);
            cursor = TilePartition.writeFan(p.items, p.size, out, cursor);
        }
        return cursor;
    }

    @Test
    public void warmedSubtractionAndEmissionDoNotAllocate() {
        float[] square = polygon(0, 0, 0, 1, 1, 1, 1, 0);
        float[] hole = polygon(.25f, .25f, .25f, .75f, .75f, .75f, .75f, .25f);
        TilePartition work = new TilePartition();
        float[] output = new float[256];
        AllocationCounter counter = new AllocationCounter();
        for (int i = 0; i < 20000; i++) {
            partition(work, square, hole, output);
        }
        assertEquals(4, work.current.size);
        long before = counter.bytes();
        int count = 0;
        for (int i = 0; i < 1000; i++) {
            count += partition(work, square, hole, output);
        }
        long bytes = counter.bytes() - before;
        assertEquals(192000, count);
        assertEquals(0, bytes);
    }
}
