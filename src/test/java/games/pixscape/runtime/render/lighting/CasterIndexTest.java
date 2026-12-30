package games.pixscape.runtime.render.lighting;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

public class CasterIndexTest {
    @Test
    public void extremeQueriesAndRebuildsTerminateInAnIsolatedJvm() throws Exception {
        File bin = new File(System.getProperty("java.home"), "bin");
        File java = new File(bin, File.separatorChar == '\\' ? "java.exe" : "java");
        Process child = new ProcessBuilder(java.getAbsolutePath(), "-Xmx96m", "-cp",
                System.getProperty("java.class.path"), CasterIndexTest.class.getName()).inheritIO().start();
        try {
            Assert.assertTrue("Caster grid traversal did not terminate", child.waitFor(30, TimeUnit.SECONDS));
            Assert.assertEquals("Caster comparison failed", 0, child.exitValue());
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor();
            }
        }
    }

    // Never run an extreme inclusive traversal on the test worker itself.
    public static void main(String[] args) {
        LightingFrame frame = new LightingFrame();
        LightingFrame.Light light = new LightingFrame.Light();
        light.quality = 1;
        light.resolution = 256;
        CasterIndex index = frame.casterIndex;
        float far = 1e12f;
        frame.casters.add(box(-300, -300, 300, 300));
        frame.casters.add(box(450, 0, 500, 60));
        frame.casters.add(box(0, 0, 4095 * 256, 1));
        frame.casters.add(box(0, 0, 4096 * 256, 1));
        frame.casters.add(box(-5, -5, 5, 5)); // Moving caster after the four statics.
        index.rebuild(frame, 4);
        compare(frame, light, 4, 0, 0, 400, 50);
        compare(frame, light, 4, 0, 0, 8191, 0); // 64 x 64
        compare(frame, light, 4, 0, 0, 8192, 0); // 65 x 65
        compare(frame, light, 4, 0, 0, 10, 0);
        if (args.length == 0 || args[0].equals("radius")) {
            compare(frame, light, 4, 0, 0, far, 0);
        }
        compare(frame, light, 4, -far, -far, 1, 0);
        compare(frame, light, 4, far, far, 1, 0);
        compare(frame, light, 4, far, 0, 1, 0);
        compare(frame, light, 4, far, 0, 524287, 0); // Saturated X, 1 x 4096
        compare(frame, light, 4, far, 0, 524288, 0); // Saturated X, 1 x 4097
        compare(frame, light, 4, 0, far, 1, 0);
        compare(frame, light, 4, 0, 0, 400, 50);
        frame.casters.clear();
        frame.casters.add(box(-far, -far, far, far));
        frame.casters.add(box(-far, -far, -far, -far));
        frame.casters.add(box(far, far, far, far));
        frame.casters.add(box(-far, 0, far, 1));
        index.rebuild(frame, 4);
        compare(frame, light, 4, far, far, 1, 0);
        compare(frame, light, 4, -far, -far, 1, 0);
        compare(frame, light, 4, 0, 0, far, 0);
        compare(frame, light, 4, 0, 0, 100, 8);
        index.rebuild(frame, 0);
        compare(frame, light, 0, 0, 0, far, 0);
        frame.casters.clear();
        index.rebuild(frame, 0);
        compare(frame, light, 0, far, far, 1, 0);
    }

    private static LightingFrame.Caster box(float left, float bottom, float right, float top) {
        LightingFrame.Caster caster = new LightingFrame.Caster();
        caster.minX = left;
        caster.minY = bottom;
        caster.maxX = right;
        caster.maxY = top;
        return caster;
    }

    private static void compare(LightingFrame frame, LightingFrame.Light light, int count,
                                float x, float y, float radius, float margin) {
        light.x = x;
        light.y = y;
        light.radius = radius;
        int[] expected = new int[frame.casters.size];
        int n = 0;
        for (int i = 0; i < frame.casters.size; i++) {
            if (frame.casters.get(i).affects(light, margin)) {
                expected[n++] = i;
            }
        }
        frame.casterIndex.query(frame, light, margin, count);
        int[] actual = frame.casterIndex.candidates.toArray();
        Arrays.sort(actual);
        Assert.assertArrayEquals(Arrays.copyOf(expected, n), actual);
    }

    @Test
    public void candidatesBelongToOneQueryEvenWhenTheResultWasEmpty() {
        LightingFrame frame = new LightingFrame();
        LightingFrame.Light left = new LightingFrame.Light(), right = new LightingFrame.Light();
        left.radius = right.radius = 5;
        right.x = 100;
        LightingFrame.Caster a = new LightingFrame.Caster(), b = new LightingFrame.Caster();
        b.minX = b.maxX = 100;
        frame.casters.add(a);
        frame.casters.add(b);
        CasterIndex index = frame.casterIndex;
        index.rebuild(frame, 0);
        index.query(frame, left, 0, 0);
        Assert.assertArrayEquals(new int[]{0}, index.candidates.toArray());
        index.query(frame, right, 0, 0);
        Assert.assertArrayEquals(new int[]{1}, index.candidates.toArray());
        b.minX = b.maxX = 20;
        index.query(frame, right, 0, 0);
        Assert.assertEquals(0, index.candidates.size);
        right.x = 20;
        index.query(frame, right, 0, 0);
        Assert.assertArrayEquals(new int[]{1}, index.candidates.toArray());
    }

    @Test
    public void emptyGridStillQueriesMovingCastersAcrossRebuilds() {
        LightingFrame frame = new LightingFrame();
        LightingFrame.Light light = new LightingFrame.Light();
        light.radius = 300;
        LightingFrame.Caster moving = new LightingFrame.Caster();
        frame.casters.add(moving);
        CasterIndex index = frame.casterIndex;
        index.rebuild(frame, 0);
        index.query(frame, light, 0, 0);
        Assert.assertArrayEquals(new int[]{0}, index.candidates.toArray());
        moving.minX = moving.maxX = 400;
        index.query(frame, light, 0, 0);
        Assert.assertEquals(0, index.candidates.size);

        LightingFrame.Caster large = new LightingFrame.Caster();
        large.minX = large.minY = -100000;
        large.maxX = large.maxY = 100000;
        LightingFrame.Caster small = new LightingFrame.Caster();
        small.minX = -200;
        small.maxX = 200;
        frame.casters.clear();
        frame.casters.add(small);
        frame.casters.add(large);
        frame.casters.add(moving);
        index.rebuild(frame, 2);
        index.query(frame, light, 100, 2);
        Assert.assertArrayEquals(new int[]{0, 1, 2}, index.candidates.toArray());
        light.x = 1000;
        index.query(frame, light, 0, 2);
        Assert.assertArrayEquals(new int[]{1}, index.candidates.toArray());

        frame.casters.clear();
        frame.casters.add(moving);
        index.rebuild(frame, 0);
        index.query(frame, light, 0, 0);
        Assert.assertEquals(0, index.candidates.size);
        moving.minX = moving.maxX = light.x;
        index.query(frame, light, 0, 0);
        Assert.assertArrayEquals(new int[]{0}, index.candidates.toArray());
    }
}
