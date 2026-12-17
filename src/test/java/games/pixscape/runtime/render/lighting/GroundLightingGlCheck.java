package games.pixscape.runtime.render.lighting;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import games.pixscape.runtime.render.InternalTextures;
import games.pixscape.runtime.service.ShaderRegistry;
import games.pixscape.runtime.service.TextureRegistry;

import java.util.Arrays;

import static games.pixscape.runtime.render.lighting.GroundGlScene.*;
import static org.junit.Assert.*;

public final class GroundLightingGlCheck {
    private static final String[] QUALITY = {"None", "Hard", "PCF"};

    public static void verify() {
        Throwable[] failure = {null};
        Lwjgl3ApplicationConfiguration cfg = new Lwjgl3ApplicationConfiguration();
        cfg.setInitialVisible(false);
        cfg.disableAudio(true);
        cfg.setWindowedMode(64, 64);
        cfg.setOpenGLEmulation(Lwjgl3ApplicationConfiguration.GLEmulation.GL30, 3, 3);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    ShaderRegistry.initDefaults();
                    InternalTextures.initIfNeeded();
                    System.out.println("Ground GL " + Gdx.gl.glGetString(GL20.GL_RENDERER) + " " + Gdx.gl.glGetString(GL20.GL_VERSION));
                    compileForwardEs();
                    Pixmap pair = new Pixmap(2048, 768, Pixmap.Format.RGBA8888);
                    try {
                        for (boolean forward : new boolean[]{true, false}) {
                            try (GroundGlScene s = new GroundGlScene(forward, true)) {
                                SpriteAltitudeGlCheck.verify(s);
                            }
                            try (GroundGlScene s = new GroundGlScene(forward)) {
                                matrix(s, pair);
                                GroundReceiverGlCheck.verify(s);
                                GroundBatchGlCheck.verify(s);
                            }
                        }
                        save("Forward-Legacy", pair);
                    } finally {
                        pair.dispose();
                    }
                } catch (Throwable t) {
                    failure[0] = t;
                } finally {
                    ShaderRegistry.disposeAll();
                    InternalTextures.dispose();
                    TextureRegistry.clear();
                    Gdx.app.exit();
                }
            }
        }, cfg);
        if (failure[0] != null) {
            throw new AssertionError("Ground lighting", failure[0]);
        }
    }

    private static void compileForwardEs() {
        String es = "#version 300 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\nprecision highp sampler2DArray;\n";
        for (boolean maps : new boolean[]{false, true}) {
            ShaderProgram program = new ShaderProgram(ForwardLightingRenderer.vertexSource(es, maps),
                    ForwardLightingRenderer.fragmentSource(es, maps));
            try {
                assertTrue(program.getLog(), program.isCompiled());
            } finally {
                program.dispose();
            }
        }
    }

    private static void matrix(GroundGlScene s, Pixmap pair) {
        s.material(s.actor).shadowCaster = true;
        Pixmap flat = null;
        Pixmap[] shadowed = new Pixmap[3];
        for (int map : new int[]{0, NEUTRAL, RELIEF}) {
            Pixmap lit = null;
            for (int quality = 0; quality <= 2; quality++) {
                String label = s.name + "-" + map + "-" + QUALITY[quality];
                s.point.shadowQuality = quality;
                s.layout(false, map, 0);
                s.publish();
                assertEquals(1, s.queue.size);
                Pixmap reference = s.read();
                s.layout(true, map, 0);
                s.publish();
                assertEquals(12, s.queue.size);
                assertEquals(1, s.queue.lighting.casters.size);
                assertNotNull(s.queue.lighting.casters.first().surface.actorShadowRectangle);
                Pixmap grid = s.read();
                save(label, grid);
                if (map == 0 && quality == 0) {
                    save(s.name + "-reference", reference);
                }
                boolean reliefPcf = map == RELIEF && quality == 2;
                compare(s, label, reference, grid, reliefPcf);
                if (reliefPcf) {
                    pair.drawPixmap(grid, s.forward ? 0 : 1024, 0);
                }
                reference.dispose();
                if (quality == 0) {
                    lit = grid;
                    if (map == 0) {
                        flat = grid;
                    } else {
                        int delta = maxDelta(flat, grid);
                        System.out.println(s.name + " relief " + map + " vs flat max=" + delta);
                        assertTrue(map == NEUTRAL ? delta <= 2 : delta > 40);
                    }
                } else {
                    int shadow = 0, crossing = 0, maskSamples = 0, maskErrors = 0;
                    for (int y = 0; y < grid.getHeight(); y++) {
                        for (int x = 0; x < grid.getWidth(); x++) {
                            // Recover visible PCF taps independently of diffuse brightness.
                            // At >=32 levels the 9 possible steps survive RGBA8 rounding.
                            if (map != 0 && red(lit, x, y) >= 32 && red(flat, x, y) >= 32) {
                                int taps = Math.round(9f * red(grid, x, y) / red(lit, x, y));
                                int expected = Math.round(9f * red(shadowed[quality], x, y) / red(flat, x, y));
                                maskSamples++;
                                if (expected != taps) {
                                    maskErrors++;
                                }
                            }
                            if (red(lit, x, y) - red(grid, x, y) > 24) {
                                shadow++;
                                if (Math.abs(x - 512) <= 1 && Math.abs(y - 512) <= 1) {
                                    crossing++;
                                }
                            }
                        }
                    }
                    System.out.println(label + " shadow=" + shadow + " intersection=" + crossing
                            + " maskErrors=" + maskErrors + "/" + maskSamples);
                    assertTrue(label, shadow > 1000 && crossing > 0);
                    if (map == 0) {
                        shadowed[quality] = grid;
                    } else {
                        assertTrue(maskSamples > 100000);
                        assertEquals(label, 0, maskErrors);
                        grid.dispose();
                    }
                }
            }
            if (lit != flat) {
                lit.dispose();
            }
        }
        flat.dispose();
        shadowed[1].dispose();
        shadowed[2].dispose();
    }

    static int red(Pixmap p, int x, int y) {
        return p.getPixel(x, y) >>> 24;
    }

    static int maxDelta(Pixmap a, Pixmap b) {
        int max = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                max = Math.max(max, Math.abs(red(a, x, y) - red(b, x, y)));
            }
        }
        return max;
    }

    static void save(String name, Pixmap pixels) {
        FileHandle dir = Gdx.files.local("build/ground-validation");
        dir.mkdirs();
        PixmapIO.writePNG(dir.child(name + ".png"), pixels, -1, true);
    }

    // RGBA8 backbuffer, bottom-left coordinates. Count long runs even at a single code value.
    static void compare(GroundGlScene s, String label, Pixmap reference, Pixmap grid, boolean captureDiff) {
        int w = grid.getWidth(), h = grid.getHeight();
        Pixmap diff = captureDiff ? new Pixmap(w, h, Pixmap.Format.RGBA8888) : null;
        int[] max = new int[4], columns = new int[w];
        int bad = 0, longest = 0, horizontal = 0, vertical = 0, intersections = 0, peak = 0;
        long sum = 0;
        double stepX = w / (s.camera.viewportWidth * s.camera.zoom);
        double stepY = h / (s.camera.viewportHeight * s.camera.zoom);
        double cx = w * .5 - s.camera.position.x * stepX;
        double cy = h * .5 - s.camera.position.y * stepY;
        for (int y = 0; y < h; y++) {
            int row = 0;
            for (int x = 0; x < w; x++) {
                int a = reference.getPixel(x, y), b = grid.getPixel(x, y), delta = 0;
                peak = Math.max(peak, b >>> 24);
                for (int c = 0; c < 4; c++) {
                    int shift = 24 - c * 8;
                    int d = Math.abs(((a >>> shift) & 255) - ((b >>> shift) & 255));
                    max[c] = Math.max(max[c], d);
                    delta = Math.max(delta, d);
                    sum += d;
                }
                if (diff != null) {
                    int value = Math.min(255, delta * 128);
                    diff.drawPixel(x, y, (value * 0x01010100) | 255);
                }
                if (delta > 1) {
                    bad++;
                }
                row = delta == 0 ? 0 : row + 1;
                columns[x] = delta == 0 ? 0 : columns[x] + 1;
                longest = Math.max(longest, Math.max(row, columns[x]));
                double dx = Math.abs(x + .5 - cx), dy = Math.abs(y + .5 - cy);
                boolean v = dx < 2 || Math.abs(dx - 1024 * stepX) < 2;
                boolean u = Math.abs(dy - 512 * stepY) < 2;
                if (v) {
                    vertical = Math.max(vertical, delta);
                }
                if (u) {
                    horizontal = Math.max(horizontal, delta);
                }
                if (u && v) {
                    intersections = Math.max(intersections, delta);
                }
            }
        }
        if (diff != null) {
            save(label + "-diff128", diff);
            diff.dispose();
        }
        System.out.println(label + " max=" + Arrays.toString(max) + " mean=" + sum / (4.0 * w * h)
                + " bad=" + bad + " H/V/X=" + horizontal + "/" + vertical + "/" + intersections
                + " longest=" + longest + " peak=" + peak);
        assertTrue("Light witness " + label, peak > 40);
        assertEquals(label, 0, bad);
        assertTrue("Structured difference " + label, longest < Math.min(w, h) / 8);
    }
}
