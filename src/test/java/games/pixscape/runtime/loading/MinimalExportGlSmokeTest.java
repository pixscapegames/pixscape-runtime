package games.pixscape.runtime.loading;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import games.pixscape.runtime.engine.PixscapeEngine;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

/** Exercises the packaged example with the default camera and the real desktop renderer. */
public class MinimalExportGlSmokeTest {
    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    @Test(timeout = 60000)
    public void simpleDrawsTheAtlasSquare() throws Throwable {
        Path source = new File("examples/minimal-export").toPath();
        File assets = temp.newFolder("assets");
        Path project = assets.toPath().resolve("pixscape-project");
        try (var files = Files.walk(source)) {
            for (Path file : files.filter(Files::isRegularFile).toArray(Path[]::new)) {
                Path target = project.resolve(source.relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target);
            }
        }

        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setInitialVisible(false);
        config.disableAudio(true);
        config.useVsync(false);
        config.setWindowedMode(800, 600);
        config.setOpenGLEmulation(Lwjgl3ApplicationConfiguration.GLEmulation.GL30, 3, 2);
        config.setPreferencesConfig(temp.newFolder("prefs").getAbsolutePath(),
                com.badlogic.gdx.Files.FileType.Absolute);
        Probe probe = new Probe(new FileHandle(assets));
        new Lwjgl3Application(probe, config);
        if (probe.failure != null) {
            throw probe.failure;
        }
        assertEquals(12, probe.frame);
        assertEquals("Unexpected RGB pixels across frames 1 and 12", 0, probe.mismatches);
        assertEquals("Both frames must contain 256 non-background pixels", 2, probe.matchingFrames);
    }

    private static final class Probe extends ApplicationAdapter {
        private final FileHandle assets;
        private PixscapeEngine engine;
        private Pixmap square;
        private Throwable failure;
        private int frame;
        private int mismatches;
        private int matchingFrames;

        Probe(FileHandle assets) {
            this.assets = assets;
        }

        @Override
        public void create() {
            try {
                engine = new PixscapeEngine();
                engine.loadProject(assets);
                SceneLoadHandle load = engine.beginLoadScene("Simple");
                while (!load.isReady() && !load.isFailed()) {
                    load.update();
                }
                if (load.isFailed()) {
                    throw new AssertionError("Simple failed to load", load.failure());
                }
                assertEquals(SceneLoadPhase.READY, load.phase());
                engine.resize(Gdx.graphics.getBackBufferWidth(), Gdx.graphics.getBackBufferHeight());
                assertEquals(0f, engine.getCamera().position.x, 0f);
                assertEquals(0f, engine.getCamera().position.y, 0f);
                square = new Pixmap(assets.child("pixscape-project/atlases/scene1.png"));
                assertEquals(16, square.getWidth());
                assertEquals(16, square.getHeight());
                System.out.println("Simple READY, " + Gdx.graphics.getGLVersion().getDebugVersionString());
            } catch (Throwable error) {
                failure = error;
                Gdx.app.exit();
            }
        }

        @Override
        public void render() {
            if (failure != null) {
                return;
            }
            try {
                int width = Gdx.graphics.getBackBufferWidth();
                int height = Gdx.graphics.getBackBufferHeight();
                Gdx.gl.glViewport(0, 0, width, height);
                Gdx.gl.glClearColor(20f / 255, 20f / 255, 26f / 255, 1f);
                Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
                engine.update(1f / 60);
                engine.render();
                frame++;
                if (frame == 1 || frame == 12) {
                    checkFrame(width, height);
                }
                if (frame == 12) {
                    Gdx.app.exit();
                }
            } catch (Throwable error) {
                failure = error;
                Gdx.app.exit();
            }
        }

        private void checkFrame(int width, int height) {
            int left = width / 2 + 32;
            int bottom = height / 2 + 32;
            assertTrue(left + 16 <= width && bottom + 16 <= height);
            Pixmap pixels = Pixmap.createFromFrameBuffer(0, 0, width, height);
            try {
                int changed = 0;
                int errors = 0;
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int actual = pixels.getPixel(x, y) >>> 8;
                        boolean background = actual == 0x14141A;
                        if (!background) {
                            changed++;
                        }
                        if (x >= left && x < left + 16 && y >= bottom && y < bottom + 16) {
                            // GL reads from the bottom left, the PNG starts at the top left.
                            int expected = square.getPixel(x - left, 15 - (y - bottom)) >>> 8;
                            if (!matchesTexture(actual, expected)) {
                                errors++;
                            }
                        } else if (!background) {
                            errors++;
                        }
                    }
                }
                System.out.printf("frame=%d size=%dx%d expected=(%d,%d)..(%d,%d) changed=%d mismatches=%d%n",
                        frame, width, height, left, bottom, left + 15, bottom + 15, changed, errors);
                mismatches += errors;
                if (changed == 256) {
                    matchingFrames++;
                }
            } finally {
                pixels.dispose();
            }
        }

        // Normalized shader colors can round one level away from the original 8-bit channel.
        private static boolean matchesTexture(int actual, int expected) {
            for (int shift = 0; shift <= 16; shift += 8) {
                if (Math.abs(((actual >>> shift) & 255) - ((expected >>> shift) & 255)) > 1) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public void dispose() {
            try {
                if (square != null) {
                    square.dispose();
                }
            } finally {
                if (engine != null) {
                    engine.dispose();
                }
            }
        }
    }
}
