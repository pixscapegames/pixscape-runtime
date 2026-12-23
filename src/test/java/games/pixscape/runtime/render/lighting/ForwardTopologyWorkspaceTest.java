package games.pixscape.runtime.render.lighting;

import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.render.lighting.ForwardTopology.Fragments;
import games.pixscape.runtime.render.lighting.ForwardTopology.Polygon;
import games.pixscape.runtime.render.lighting.ForwardTopology.Workspace;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

import static org.junit.Assert.*;

public class ForwardTopologyWorkspaceTest {
    private static Polygon polygon(double... points) {
        Polygon result = new Polygon(points.length);
        System.arraycopy(points, 0, result.xy, 0, points.length);
        return result;
    }

    private static void assertBits(double[] expected, Polygon actual) {
        assertEquals(expected.length, actual.size);
        for (int i = 0; i < actual.size; i++) {
            assertEquals(Double.doubleToRawLongBits(expected[i]), Double.doubleToRawLongBits(actual.xy[i]));
        }
    }

    @Test
    public void exactContactsBorrowInputAndRejectsShareEmptyOutput() {
        Workspace work = new Workspace();
        Polygon square = polygon(-0d, +0d, 1, -0d, 1, 1, +0d, 1);
        double[] original = square.xy.clone();
        assertSame(square, work.clip(square, 0, 0, 0, 1, -1));
        assertSame(square, work.clip(square, 1, 0, 1, 1, 1));
        assertSame(square, work.clip(square, 0, 0, 0, 0, -1));
        Polygon rejected = work.clip(square, Math.nextDown(0d), 0, Math.nextDown(0d), 1, 1);
        assertEquals(0, rejected.size);
        assertSame(rejected, work.clip(square, Math.nextUp(1d), 0, Math.nextUp(1d), 1, -1));
        assertSame(rejected, work.clip(rejected, 0, 0, 1, 1, 1));
        Polygon half = work.clip(square, .5, 0, .5, 1, 1);
        double[] expected = {-0d, 0d, .5, 0d, .5, 1, 0d, 1};
        assertBits(expected, half);
        Polygon quarter = work.clip(half, 0, .5, 1, .5, 1);
        assertNotSame(half, quarter);
        assertBits(expected, half);
        assertBits(original, square);
    }

    @Test
    public void savedFragmentsSurviveScratchReuseAndListGrowth() {
        Workspace work = new Workspace();
        Fragments fragments = new Fragments();
        Polygon p = polygon(0, 0, 1, 0, 1, 1, 0, 1);
        double[] outside = {2, 0, 3, 0, 2, 1};
        double[] mixed = {.1, .2, .9, .2, .5, .8};
        Fragments input = new Fragments();
        input.save(p);
        Polygon originalSlot = input.slots.first();
        work.subtract(input, 0, outside, 1, fragments);
        assertSame(originalSlot, fragments.slots.first());
        assertNotSame(originalSlot, input.slots.first());
        assertTrue(fragments.size > 0);
        Polygon saved = fragments.slots.first();
        double[] original = java.util.Arrays.copyOf(saved.xy, saved.size);
        for (int i = 0; i < 50; i++) {
            input.size = 0;
            input.save(p);
            work.subtract(input, 0, mixed, 1, fragments);
        }
        assertTrue(fragments.size > 50);
        assertBits(original, saved);
        fragments.size = 0;
        fragments.save(polygon(0, 0, 1, 0, 1, 1, .5, 2, 0, 1));
        assertSame(saved, fragments.slots.first());
        double[] grown = saved.xy;
        fragments.size = 0;
        fragments.save(p);
        assertSame(grown, saved.xy);
        assertBits(p.xy, saved);
    }

    @Test
    public void preparedClippingAndSubtractionNeedNoTemporaryAllocation() {
        Workspace work = new Workspace();
        Polygon p = polygon(0, 0, 1, 0, 1, 1, 0, 1);
        double[] mask = {.1, .2, .9, .2, .5, .8};
        Fragments in = new Fragments();
        Fragments out = new Fragments();
        AllocationCounter counter = new AllocationCounter();
        int expected = exercise(work, p, mask, in, out);
        assertTrue(expected > 0);
        for (int i = 0; i < 20000; i++) {
            exercise(work, p, mask, in, out);
        }
        int total = 0;
        long before = counter.bytes();
        for (int i = 0; i < 1000; i++) {
            total += exercise(work, p, mask, in, out);
        }
        long bytes = counter.bytes() - before;
        assertEquals(1000 * expected, total);
        assertEquals(0, bytes);
    }

    private static int exercise(Workspace work, Polygon polygon, double[] mask, Fragments in, Fragments out) {
        int count = work.intersect(polygon, mask).size;
        out.size = 0;
        in.size = 0;
        in.save(polygon);
        work.subtract(in, 0, mask, 1, out);
        return count + out.size;
    }

    @Test
    public void oppositeWindingAndTouchingEdgeDoNotDiscardThePolygon() {
        Workspace work = new Workspace();
        Fragments a = new Fragments();
        Fragments b = new Fragments();
        Polygon square = polygon(-0d, 0, 1, 0, 1, 1, 0, 1);
        a.save(square);
        work.subtract(a, 0, new double[]{1, 0, 1, 1, 2, 0}, -1, b);
        assertEquals(1, b.size);
        assertBits(square.xy, b.slots.first());
        a.size = 0;
        work.subtract(b, 0, new double[]{0, 0, 0, 1, 1, 1, 1, 0}, -1, a);
        assertEquals(0, a.size);
    }

    private static LightingSurface strips(int count, Workspace workspace) {
        float[] vertices = new float[count * 24];
        for (int i = 0; i < count; i++) {
            int offset = 24 * i;
            vertices[offset + 3] = vertices[offset + 19] = (float) i / count;
            vertices[offset + 11] = (float) (i + 1) / count;
            vertices[offset + 20] = 1;
        }
        return new LightingSurface(vertices, workspace);
    }

    private static void unchanged(ForwardTopology actual, int[] sources, float[] weights) {
        assertEquals(sources.length, actual.vertexCount);
        assertArrayEquals(sources, actual.source);
        assertEquals(weights.length, actual.weights.length);
        for (int i = 0; i < weights.length; i++) {
            assertEquals(Float.floatToRawIntBits(weights[i]), Float.floatToRawIntBits(actual.weights[i]));
        }
    }

    @Test
    public void largeSmallLargeUsesOnlyLivePrefixesAndPublishesIndependentArrays() {
        Workspace work = new Workspace();
        LightingSurface large = strips(16, work);
        LightingSurface small = strips(1, work);
        ForwardTopology first = ForwardTopology.compile(large);
        int[] sources = first.source.clone();
        float[] weights = first.weights.clone();
        ForwardTopology middle = ForwardTopology.compile(small);
        ForwardTopology fresh = ForwardTopology.compile(strips(1, new Workspace()));
        assertTrue(first.vertexCount > middle.vertexCount);
        assertEquals(first.vertexCount * 5, weights.length);
        unchanged(middle, fresh.source, fresh.weights);
        ForwardTopology last = ForwardTopology.compile(large);
        assertNotSame(first.source, last.source);
        assertNotSame(first.weights, last.weights);
        unchanged(last, sources, weights);
        unchanged(first, sources, weights);
        unchanged(middle, fresh.source, fresh.weights);
    }

    @Test
    public void degenerateSupportCompletesWithAmbientAndReleasesWorkspaceOnFailure() {
        Workspace work = new Workspace();
        LightingSurface flat = new LightingSurface(new float[24], work);
        try {
            ForwardTopology.compile(flat, new float[8]);
            fail("Expected singular image basis");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("singular"));
        }
        assertSame(work, work.acquire());
        try {
            Workspace nested = work.acquire();
            assertNotSame(work, nested);
            nested.release();
            ForwardTopology topology = ForwardTopology.compile(flat);
            assertEquals(6, topology.vertexCount);
            for (int source : topology.source) {
                assertEquals(-1, source);
            }
        } finally {
            work.release();
        }
    }

    @Test
    public void concurrentReceiversCannotOverwriteEachOther() throws Exception {
        Workspace shared = new Workspace();
        CountDownLatch start = new CountDownLatch(1);
        FutureTask<Void> other = new FutureTask<>(() -> {
            start.await();
            repeat(strips(8, shared));
            return null;
        });
        new Thread(other, "topology-test").start();
        start.countDown();
        repeat(strips(3, shared));
        other.get();
    }

    private static void repeat(LightingSurface surface) {
        ForwardTopology reference = ForwardTopology.compile(new LightingSurface(surface.vertices));
        for (int i = 0; i < 100; i++) {
            unchanged(ForwardTopology.compile(surface), reference.source, reference.weights);
        }
    }
}
