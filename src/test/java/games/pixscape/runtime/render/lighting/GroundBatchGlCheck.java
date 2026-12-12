package games.pixscape.runtime.render.lighting;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.utils.BufferUtils;
import com.sun.management.ThreadMXBean;
import games.pixscape.runtime.component.SurfaceLightingComponent.Surface;
import games.pixscape.runtime.service.TextureRegistry;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.nio.IntBuffer;
import java.util.Arrays;

import static org.junit.Assert.*;

/** Deterministic batching checks. Set PIXSCAPE_GROUND_METRICS=1 for the desktop measurements. */
final class GroundBatchGlCheck {
    private static final int SAMPLES = 101;
    private static final int TIME_ELAPSED = 0x88bf;

    static void verify(GroundGlScene s) {
        s.camera.viewportWidth = 4096;
        s.camera.viewportHeight = 3072;
        s.illuminate(0, -500, 1300, 4000);
        s.d.enabled[s.actor] = false;
        int baseline = -1;
        Pixmap[] separate = new Pixmap[4];
        for (char scenario = 'A'; scenario <= 'H'; scenario++) {
            boolean disabled = scenario >= 'G';
            if (scenario == 'A' || scenario == 'G') {
                s.resize(640, 480, !disabled);
            }
            s.layout(true, scenario <= 'B' ? 0 : scenario == 'F' ? GroundGlScene.RELIEF : 6, 0);
            for (int i = 0; i < 12; i++) {
                int slot = s.floors[i];
                if (scenario == 'A' || scenario == 'C' || scenario == 'G' || scenario == 'E' && i % 2 == 0) {
                    s.material(slot).surface = Surface.SPRITE;
                }
                if (scenario == 'F') {
                    s.d.textureHandle[slot] = TextureRegistry.handleOf((i & 1) == 0 ? s.white : s.other);
                    if (i % 3 == 1) {
                        s.asset(slot).assetId = GroundGlScene.NEUTRAL;
                    }
                }
            }
            s.publish();
            Pixmap result = s.read();
            assertEquals(12, s.queue.size);
            int receiverDraws = s.forward ? s.submit.forwardRenderer().worldDraws : s.stats.receiverDraws;
            if (scenario == 'F' && s.forward) {
                assertEquals(8, s.submit.forwardRenderer().normalFlushes);
                assertEquals(9, receiverDraws);
            } else {
                assertEquals(1, receiverDraws);
            }
            if (scenario == 'C') {
                baseline = s.stats.flushes;
            }
            if (scenario == 'D' || scenario == 'E') {
                assertEquals(baseline, s.stats.flushes);
            }
            if (scenario <= 'D') {
                separate[scenario - 'A'] = result;
            } else {
                if (scenario == 'E') {
                    assertTrue(GroundLightingGlCheck.maxDelta(separate[2], separate[3]) > 10);
                    for (int y = 0; y < result.getHeight(); y++) {
                        for (int x = 0; x < result.getWidth(); x++) {
                            Pixmap expected = separate[2 + (x / 160) % 2];
                            if (expected.getPixel(x, y) != result.getPixel(x, y)) {
                                fail("Mixed batch changed the normal frame at " + x + ", " + y);
                            }
                        }
                    }
                } else if (disabled) {
                    assertEquals(0, GroundLightingGlCheck.maxDelta(separate[scenario - 'G'], result));
                }
                result.dispose();
            }
            if ("1".equals(System.getenv("PIXSCAPE_GROUND_METRICS"))) {
                measure(s, scenario);
            }
        }
        for (Pixmap image : separate) {
            image.dispose();
        }
    }

    private static void measure(GroundGlScene s, char scenario) {
        ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long thread = Thread.currentThread().threadId();
        long[] time = new long[SAMPLES], publish = new long[SAMPLES], gpu = new long[SAMPLES];
        boolean timer = Gdx.graphics.supportsExtension("GL_ARB_timer_query");
        int[] queries = new int[SAMPLES];
        if (timer) {
            Gdx.gl30.glGenQueries(SAMPLES, queries, 0);
        }
        s.output.begin();
        for (int i = 0; i < 300; i++) {
            s.publish();
            s.draw();
        }
        Gdx.gl.glFinish();
        long start = bean.getThreadAllocatedBytes(thread);
        for (int i = 0; i < SAMPLES; i++) {
            long t = System.nanoTime();
            s.publish();
            publish[i] = System.nanoTime() - t;
        }
        long prepBytes = bean.getThreadAllocatedBytes(thread) - start;
        start = bean.getThreadAllocatedBytes(thread);
        for (int i = 0; i < SAMPLES; i++) {
            if (timer) {
                Gdx.gl30.glBeginQuery(TIME_ELAPSED, queries[i]);
            }
            long t = System.nanoTime();
            s.draw();
            time[i] = System.nanoTime() - t;
            if (timer) {
                Gdx.gl30.glEndQuery(TIME_ELAPSED);
            }
        }
        long drawBytes = bean.getThreadAllocatedBytes(thread) - start;
        if (timer) {
            IntBuffer result = BufferUtils.newIntBuffer(1);
            for (int i = 0; i < SAMPLES; i++) {
                result.clear();
                Gdx.gl30.glGetQueryObjectuiv(queries[i], GL30.GL_QUERY_RESULT, result);
                gpu[i] = result.get(0) & 0xffffffffL;
            }
            Gdx.gl30.glDeleteQueries(SAMPLES, queries, 0);
        }
        Arrays.sort(publish);
        Arrays.sort(time);
        Arrays.sort(gpu);
        String switches = new Switches().count(s);
        s.output.end();
        assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        System.out.println("METRICS " + s.name + " " + scenario + " bytes=" + prepBytes + "/" + drawBytes
                + " calls=" + s.stats.drawCalls + " flush=" + s.stats.flushes + switches
                + " vertices=" + s.stats.uploadedVertices + " uploaded=" + s.stats.bufferUploadBytes
                + " publishNs=" + publish[50] + " submitNs=" + time[50] + " gpuNs=" + (timer ? gpu[50] : -1));
    }

    /** Separate untimed probe. Count effective changes on consecutive identical frames. */
    private static final class Switches {
        final int[] textures = new int[64];
        int unit, shader, textureChanges, shaderChanges, binds, uses;

        String count(GroundGlScene s) {
            GL30 gl = Gdx.gl30;
            GL20 gl20 = Gdx.gl20;
            GL20 original = Gdx.gl;
            GL30 proxy = (GL30) Proxy.newProxyInstance(GL30.class.getClassLoader(), new Class[]{GL30.class},
                    (obj, method, args) -> {
                        switch (method.getName()) {
                            case "glUseProgram":
                                uses++;
                                if (shader != (int) args[0]) {
                                    shaderChanges++;
                                    shader = (int) args[0];
                                }
                                break;
                            case "glActiveTexture":
                                unit = (int) args[0] - GL20.GL_TEXTURE0;
                                break;
                            case "glBindTexture":
                                binds++;
                                int slot = 2 * unit + ((int) args[0] == GL30.GL_TEXTURE_2D_ARRAY ? 1 : 0);
                                if (textures[slot] != (int) args[1]) {
                                    textureChanges++;
                                    textures[slot] = (int) args[1];
                                }
                                break;
                            default:
                                break;
                        }
                        return method.invoke(gl, args);
                    });
            try {
                Gdx.gl = Gdx.gl20 = Gdx.gl30 = proxy;
                s.draw();
                textureChanges = shaderChanges = binds = uses = 0;
                s.draw();
                return " textures=" + textureChanges + "/" + binds + " shaders=" + shaderChanges + "/" + uses;
            } finally {
                Gdx.gl = original;
                Gdx.gl20 = gl20;
                Gdx.gl30 = gl;
            }
        }
    }
}
