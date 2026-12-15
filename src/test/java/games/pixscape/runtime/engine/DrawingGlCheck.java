package games.pixscape.runtime.engine;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.Disposable;
import games.pixscape.runtime.api.AssetRegionRef;
import games.pixscape.runtime.api.Quad;
import games.pixscape.runtime.api.RenderAPI;
import games.pixscape.runtime.api.ScreenBatch;
import games.pixscape.runtime.api.WorldBatch;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.SortKey64;
import org.junit.Assert;

/** Exercises the same engine boundaries as an application, including real GL submission. */
public final class DrawingGlCheck extends ApplicationAdapter {
    private Throwable failure;
    private WorldBatch borrowed;
    private ScreenBatch screen;
    private int calls;

    public static void verify() {
        DrawingGlCheck test = new DrawingGlCheck();
        Lwjgl3ApplicationConfiguration cfg = new Lwjgl3ApplicationConfiguration();
        cfg.setInitialVisible(false);
        cfg.disableAudio(true);
        cfg.setWindowedMode(128, 96);
        cfg.setOpenGLEmulation(Lwjgl3ApplicationConfiguration.GLEmulation.GL30, 3, 3);
        new Lwjgl3Application(test, cfg);
        if (test.failure != null) {
            throw new AssertionError(test.failure);
        }
    }

    @Override
    public void create() {
        try {
            exercise();
        } catch (Throwable problem) {
            failure = problem;
        } finally {
            Gdx.app.exit();
        }
    }

    private void exercise() throws Exception {
        FileHandle root = DrawingFixture.create(2);
        PixscapeEngine engine = new PixscapeEngine();
        try {
            Assert.assertThrows(IllegalStateException.class, () -> engine.api().render());
            engine.loadProject(root);
            engine.resize(128, 96);
            engine.loadScene("test");
            engine.setLightingEnabled(false);
            engine.getCamera().setToOrtho(false, 128, 96);
            RenderAPI render = engine.api().render();
            AssetRegionRef image = engine.api().assets().region(1);
            AssetRegionRef trim = engine.api().assets().region(500);
            Assert.assertThrows(IllegalArgumentException.class, () -> render.world(0, 32768, b -> {}));
            Assert.assertThrows(IllegalArgumentException.class, () -> render.beforeHud(null));
            Assert.assertThrows(RuntimeException.class, () -> render.world(499, b -> {}));
            Disposable[] hooks = new Disposable[4];
            hooks[0] = render.world(0, batch -> {
                borrowed = batch;
                java.util.concurrent.atomic.AtomicReference<Throwable> rejected =
                        new java.util.concurrent.atomic.AtomicReference<>();
                Thread other = new Thread(() -> {
                    try {
                        batch.reset();
                    } catch (IllegalStateException closed) {
                        rejected.set(closed);
                    }
                });
                other.start();
                try {
                    other.join();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                Assert.assertNotNull(rejected.get());
                hooks[0].dispose();
                hooks[1].dispose();
                hooks[2] = render.afterHud(b -> calls++);
                Assert.assertThrows(IllegalStateException.class, engine::render);
                Vector2 center = render.worldToScreen(0, 64, 48, new Vector2());
                Assert.assertEquals(64, center.x, .001f);
                Assert.assertEquals(48, center.y, .001f);
                batch.draw(image, -1000, -1000, 4, 4);
                batch.draw(trim, 100, 200, 160, 120);
                batch.draw(trim, 10, 20, 160, 120);
            });
            hooks[1] = render.world(0, b -> Assert.fail("Removed before invocation"));
            engine.update(0);
            engine.render();
            Assert.assertEquals(0, calls);
            FrameRenderQueue q = engine.getFrameQueue();
            Assert.assertEquals(1, q.size);
            Assert.assertEquals(2, SortKey64.localRank(q.sortKey[0]));
            Assert.assertEquals(22, q.drawX(0, 0), 0);
            Assert.assertEquals(38, q.drawY(0, 0), 0);
            Assert.assertEquals(122, q.drawX(0, 2), 0);
            Assert.assertEquals(98, q.drawY(0, 2), 0);
            Assert.assertThrows(IllegalStateException.class, borrowed::reset);
            hooks[0].dispose();
            Quad quad = new Quad().setBounds(1, 2, 8, 8);
            float[] values = new float[43];
            quad.setPackedColor(0, -0f).setPackedColor(1, 0f).copyVertices(values, 3);
            quad.copyVertices(values, 23);
            Disposable capture = render.world(0, -1, batch -> {
                values[41] = 2;
                Assert.assertThrows(IllegalArgumentException.class, () -> batch.drawQuads(image, values, 3, 40));
                Assert.assertThrows(IllegalArgumentException.class, () -> batch.drawQuads(image, values, Integer.MAX_VALUE, 20));
                values[41] = 1;
                batch.drawQuads(image, values, 43, 0);
                batch.drawQuads(image, values, 3, 40);
                values[3] = 90;
                batch.setColor(Color.RED);
                batch.draw(image, quad);
                quad.setPosition(400, 400);
            });
            engine.render();
            Assert.assertEquals(1, calls);
            Assert.assertEquals(3, q.size);
            Assert.assertEquals(1, q.drawX(0, 0), 0);
            Assert.assertEquals(1, q.drawX(2, 0), 0);
            Assert.assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(q.drawColor(0, 0)));
            Assert.assertEquals(0, Float.floatToRawIntBits(q.drawColor(0, 1)));
            capture.dispose();
            hooks[2].dispose();
            RuntimeException problem = new IllegalStateException("sentinel");
            Disposable failing = render.world(0, b -> {
                b.draw(image, 0, 0);
                throw problem;
            });
            Assert.assertSame(problem, Assert.assertThrows(RuntimeException.class, engine::render));
            Assert.assertEquals(3, q.size);
            Assert.assertEquals(0, engine.getVfxState().activeCount);
            Assert.assertEquals(1, q.drawX(0, 0), 0);
            failing.dispose();
            engine.render();
            Assert.assertEquals(0, q.size);
            screen(engine, render, image, problem);
            limits(engine, render, image);
            projection(engine, render, trim);
            render.world(0, b -> Assert.fail("Retired"));
            engine.loadScene("test");
            Assert.assertThrows(IllegalStateException.class, () -> render.world(0, b -> {}));
            engine.api().render().world(0, b -> {
                Assert.assertThrows(IllegalArgumentException.class, () -> b.draw(image, 1000, 1000));
                b.draw(engine.api().assets().region(1), 0, 0);
            });
            engine.render();
            Assert.assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        } finally {
            engine.dispose();
            // The next smoke test creates an independent GL context in the same JVM.
            games.pixscape.runtime.render.InternalTextures.dispose();
            games.pixscape.runtime.service.TextureRegistry.clear();
            root.deleteDirectory();
        }
    }

    private void screen(PixscapeEngine engine, RenderAPI api, AssetRegionRef image, RuntimeException failure) {
        Disposable background = api.beforeHud(batch -> {
            screen = batch;
            batch.setColor(Color.RED);
            batch.draw(image, 0, 0, batch.width(), batch.height());
        });
        Disposable bad = api.beforeHud(batch -> {
            Assert.assertThrows(IllegalStateException.class, screen::width);
            throw failure;
        });
        Gdx.gl.glClearColor(0, 0, 0, 1);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        Assert.assertSame(failure, Assert.assertThrows(RuntimeException.class, engine::render));
        Assert.assertEquals(0, pixel() >>> 8);
        bad.dispose();
        Disposable overlay = api.afterHud(batch -> {
            batch.setColor(Color.BLUE);
            batch.draw(image, 0, 0, 128, 96);
            throw failure;
        });
        Assert.assertSame(failure, Assert.assertThrows(RuntimeException.class, engine::render));
        Assert.assertEquals(0xfe0000, pixel() >>> 8);
        overlay.dispose();
        background.dispose();
        Assert.assertThrows(IllegalStateException.class, screen::height);
        engine.render();
    }

    private void limits(PixscapeEngine engine, RenderAPI api, AssetRegionRef image) {
        Quad outside = new Quad().setBounds(500, 500, 4, 4);
        int[] holes = {1048575};
        Disposable h = api.world(0, b -> {
            for (int i = 0; i < holes[0]; i++) {
                b.draw(image, outside);
            }
            b.draw(image, 0, 0, 4, 4);
        });
        engine.render();
        FrameRenderQueue queue = engine.getFrameQueue();
        Assert.assertEquals(1, queue.size);
        Assert.assertEquals(1048575, SortKey64.localRank(queue.sortKey[0]));
        holes[0]++;
        Assert.assertThrows(IllegalArgumentException.class, engine::render);
        Assert.assertEquals(1, queue.size);
        Assert.assertEquals(1048575, SortKey64.localRank(queue.sortKey[0]));
        holes[0] = 0;
        engine.render();
        Assert.assertEquals(0, SortKey64.localRank(queue.sortKey[0]));
        h.dispose();
    }

    private void projection(PixscapeEngine engine, RenderAPI api, AssetRegionRef image) {
        engine.resize(320, 480);
        com.badlogic.gdx.graphics.OrthographicCamera camera = engine.getCamera();
        camera.setToOrtho(false, 320, 480);
        camera.zoom = 1.15f;
        camera.rotate(26f);
        camera.update();
        Gdx.gl.glViewport(7, 9, 112, 78);
        com.badlogic.gdx.math.Vector3 expected = camera.project(
                new com.badlogic.gdx.math.Vector3(134, 219, 0), 7, 9, 112, 78);
        Disposable h = api.world(0, batch -> {
            Vector2 point = api.worldToScreen(0, 134, 219, new Vector2());
            Assert.assertEquals(expected.x, point.x, .001f);
            Assert.assertEquals(expected.y, point.y, .001f);
            batch.draw(image, 100, 200, 160, 120);
            batch.draw(image, 100, 200, 80, 60, 160, 120, -1, 1, 90);
            batch.draw(image, new Quad().setBounds(-1000, -1000, 2000, 2000));
            batch.draw(image.region().getTexture(), new Quad().setBounds(100, 200, 1, 1));
        });
        engine.render();
        FrameRenderQueue queue = engine.getFrameQueue();
        Assert.assertEquals(4, queue.size);
        Assert.assertEquals(112, queue.drawX(0, 0), 0);
        Assert.assertEquals(218, queue.drawY(0, 0), 0);
        Assert.assertEquals(212, queue.drawX(0, 2), 0);
        Assert.assertEquals(278, queue.drawY(0, 2), 0);
        Assert.assertEquals(222, queue.drawX(1, 0), .001f);
        Assert.assertEquals(328, queue.drawY(1, 0), .001f);
        Assert.assertEquals(-1000, queue.drawX(2, 0), 0);
        h.dispose();
        Gdx.gl.glViewport(0, 0, 128, 96);
    }

    private static int pixel() {
        Pixmap buffer = Pixmap.createFromFrameBuffer(4, 4, 1, 1);
        try {
            return buffer.getPixel(0, 0);
        } finally {
            buffer.dispose();
        }
    }
}
