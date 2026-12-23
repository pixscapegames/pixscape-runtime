package games.pixscape.runtime.engine;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.Disposable;
import games.pixscape.runtime.api.AssetRegionRef;
import games.pixscape.runtime.api.CoordinatesAPI;
import games.pixscape.runtime.api.LayersAPI;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.api.Quad;
import games.pixscape.runtime.api.RenderAPI;
import games.pixscape.runtime.api.ScreenBatch;
import games.pixscape.runtime.api.SpatialActorDef;
import games.pixscape.runtime.component.LayerComponent;
import games.pixscape.runtime.api.WorldBatch;
import games.pixscape.runtime.component.LayerParallaxComponent;
import games.pixscape.runtime.loading.SceneLoadHandle;
import games.pixscape.runtime.loading.SceneLoadPhase;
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
            new RepresentationGlCheck().verify();
            new SpatialActorGlCheck().verify();
            new RegionPixelsGlCheck().verify();
            new ParticleCopiesGlCheck().verify();
            NativeUploadGlCheck.verify();
        } catch (Throwable problem) {
            failure = problem;
        } finally {
            // The test owns this GL context. No global texture may survive its destruction.
            try {
                games.pixscape.runtime.render.InternalTextures.dispose();
                games.pixscape.runtime.service.TextureRegistry.clear();
            } catch (Throwable cleanup) {
                if (failure == null) {
                    failure = cleanup;
                } else {
                    failure.addSuppressed(cleanup);
                }
            } finally {
                Gdx.app.exit();
            }
        }
    }

    private void exercise() throws Exception {
        FileHandle root = DrawingFixture.create(2, false, true);
        PixscapeEngine engine = new PixscapeEngine();
        try {
            Assert.assertThrows(IllegalStateException.class, () -> engine.api().render());
            Assert.assertThrows(IllegalStateException.class, () -> engine.api().layers());
            engine.loadProject(root);
            engine.resize(128, 96);
            engine.loadScene("test");
            layerProjection(engine);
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
            Assert.assertEquals(2, SortKey64.rankOfLocal(q.sortKey[0]));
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
            screenLifetime(engine, render, image);
            limits(engine, render, image, false);
            var active = render.actor(actorDef(engine), (s, b) -> {});
            screenLifetime(engine, render, image);
            active.dispose();
            limits(engine, render, image, true);
            projection(engine, render, trim);
            render.world(0, b -> Assert.fail("Retired"));
            engine.loadScene("test");
            Assert.assertThrows(IllegalStateException.class, () -> render.world(0, b -> {}));
            engine.api().render().world(0, b -> {
                Assert.assertThrows(IllegalArgumentException.class, () -> b.draw(image, 1000, 1000));
                b.draw(engine.api().assets().region(1), 0, 0);
            });
            engine.render();
            for (float factor : new float[]{.5f, 1f}) {
                cameraLifetime(engine, factor, true, false);
                cameraLifetime(engine, factor, false, false);
                cameraLifetime(engine, factor, true, true);
                cameraLifetime(engine, factor, false, true);
            }
            RenderAPI previous = engine.api().render();
            Disposable stale = previous.afterHud(batch -> Assert.fail("Retired screen callback"));
            RenderAPI.Actor old = previous.actor(actorDef(engine), (s, b) -> Assert.fail());
            engine.rebuildWorldOnly(engine.config(), root);
            Assert.assertThrows(IllegalStateException.class, () -> old.move(0, 0, 0));
            old.dispose();
            Assert.assertThrows(IllegalStateException.class, () -> previous.afterHud(batch -> {}));
            Assert.assertThrows(IllegalStateException.class, () -> engine.api().render());
            stale.dispose();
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

    private void screenLifetime(PixscapeEngine engine, RenderAPI api, AssetRegionRef image) throws Exception {
        java.lang.reflect.Field pass = api.getClass().getDeclaredField("screen");
        pass.setAccessible(true);
        com.badlogic.gdx.graphics.TextureArray texture = engine.getAtlasRuntimeService()
                .bundle(engine.getCurrentSceneAtlasTag()).textureArray;
        Assert.assertNull(engine.getAtlasRuntimeService().getAtlas(engine.getCurrentSceneAtlasTag()));
        int handle = texture.getTextureObjectHandle();
        Object batch = engine.getMetricsBatch();
        Disposable world = api.world(0, b -> b.draw(image, 0, 0, 1, 1));
        Disposable before = api.beforeHud(b -> {
            for (int i = 0; i < 20000; i++) {
                b.draw(image, i % 100, i % 80, 1, 1);
            }
        });
        int[] calls = new int[2];
        Disposable after = api.afterHud(b -> {
            calls[0]++;
            b.draw(image, 0, 0, 1, 1);
        });
        engine.render();
        before.dispose();
        before.dispose();
        engine.render();
        Assert.assertEquals(2, calls[0]);
        Assert.assertNotNull(pass.get(api));
        after.dispose();
        after.dispose();
        Assert.assertNull("A world registration must not retain screen buffers", pass.get(api));

        Disposable[] self = new Disposable[2];
        self[0] = api.beforeHud(b -> {
            b.setColor(Color.GREEN);
            b.draw(image, 4, 4, 2, 2);
            self[0].dispose();
            b.draw(image, 0, 0, 1, 1);
        });
        Gdx.gl.glClearColor(0, 0, 0, 1);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        engine.render();
        Assert.assertEquals(0x00fe00, pixel() >>> 8);
        Assert.assertNull(pass.get(api));

        self[0] = api.afterHud(b -> {
            self[0].dispose();
            self[1] = api.beforeHud(next -> {
                calls[1]++;
                next.draw(image, 0, 0, 1, 1);
            });
            b.draw(image, 0, 0, 1, 1);
        });
        engine.render();
        Assert.assertEquals(0, calls[1]);
        Assert.assertNotNull(pass.get(api));
        engine.render();
        Assert.assertEquals(1, calls[1]);
        self[1].dispose();
        Assert.assertNull(pass.get(api));
        engine.render();
        Assert.assertEquals(1, engine.getFrameQueue().size);
        RuntimeException failure = new RuntimeException("Failed after removal");
        self[0] = api.afterHud(b -> {
            b.draw(image, 0, 0, 1, 1);
            self[0].dispose();
            throw failure;
        });
        Assert.assertSame(failure, Assert.assertThrows(RuntimeException.class, engine::render));
        Assert.assertNull(pass.get(api));
        engine.render();
        Assert.assertEquals(1, engine.getFrameQueue().size);
        Assert.assertSame(batch, engine.getMetricsBatch());
        Assert.assertEquals(handle, texture.getTextureObjectHandle());
        world.dispose();
    }

    private static SpatialActorDef actorDef(PixscapeEngine engine) {
        int layer = ((PixscapeApiImpl) engine.api()).requireGameObjectSpawnLayer(0, false);
        engine.getWorld().getMapper(LayerComponent.class).get(layer).spatialEnabled = true;
        return new SpatialActorDef().layer(0).footprint(1, 0, 0).representation(0, 0, 2, 2);
    }

    private void limits(PixscapeEngine engine, RenderAPI api, AssetRegionRef image, boolean actor) {
        Quad outside = new Quad().setBounds(500, 500, 4, 4);
        int[] holes = {1048575};
        RenderAPI.WorldProducer producer = b -> {
            for (int i = 0; i < holes[0]; i++) {
                b.draw(image, outside);
            }
            b.draw(image, 0, 0, 4, 4);
        };
        Disposable h = actor ? api.actor(actorDef(engine), (self, b) -> producer.draw(b)) : api.world(0, producer);
        engine.render();
        FrameRenderQueue queue = engine.getFrameQueue();
        Assert.assertEquals(1, queue.size);
        Assert.assertEquals(1048575, SortKey64.rankOfLocal(queue.sortKey[0]));
        holes[0]++;
        Assert.assertThrows(IllegalArgumentException.class, engine::render);
        Assert.assertEquals(1, queue.size);
        Assert.assertEquals(1048575, SortKey64.rankOfLocal(queue.sortKey[0]));
        holes[0] = 0;
        engine.render();
        Assert.assertEquals(0, SortKey64.rankOfLocal(queue.sortKey[0]));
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
        CoordinatesAPI coordinates = engine.api().coordinates();
        Vector2 result = new Vector2();
        Assert.assertTrue(coordinates.worldToScreen(0, 134, 219, result));
        Assert.assertEquals(expected.x, result.x, .001f);
        Assert.assertEquals(expected.y, result.y, .001f);
        Disposable h = api.world(0, batch -> {
            Vector2 point = api.worldToScreen(0, 134, 219, new Vector2());
            Assert.assertEquals(expected.x, point.x, .001f);
            Assert.assertEquals(expected.y, point.y, .001f);
            Assert.assertEquals(result, point);
            Assert.assertTrue(coordinates.screenToWorld(0, point.x, point.y, point));
            Assert.assertEquals(134, point.x, .001f);
            Assert.assertEquals(219, point.y, .001f);
            batch.draw(image, 100, 200, 160, 120);
            batch.draw(image, 100, 200, 80, 60, 160, 120, -1, 1, 90);
            batch.draw(image, new Quad().setBounds(-1000, -1000, 2000, 2000));
            batch.draw(image, new Quad().setBounds(100, 200, 1, 1));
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
        Assert.assertEquals(100, queue.drawX(3, 0), 0);
        Assert.assertEquals(201, queue.drawY(3, 2), 0);
        h.dispose();
        Gdx.gl.glViewport(0, 0, 128, 96);
    }

    private static void layerProjection(PixscapeEngine engine) {
        LayersAPI layers = engine.api().layers();
        RenderAPI render = engine.api().render();
        int air = layers.requireIndex("Air");
        PixscapeApiImpl api = (PixscapeApiImpl) engine.api();
        var factors = engine.getWorld().getMapper(LayerParallaxComponent.class);
        factors.create(api.requireGameObjectSpawnLayer(0, false)).factorY = .5f;
        LayerParallaxComponent target = factors.create(api.requireGameObjectSpawnLayer(air, false));
        target.factorX = .75f;
        target.factorY = 1.25f;
        OrthographicCamera active = engine.getCamera();
        active.setToOrtho(false, 128, 96);
        active.position.set(200, -80, 0);
        active.update();
        engine.setWorldCamera(camera(64, 48, 1));
        Vector2 point = new Vector2(100, 40);
        assertPoint(50, -20, layers.convertPoint(0, air, point));
        Assert.assertThrows(IllegalStateException.class, () -> render.worldToScreen(0, 100, 40, point));
        int[] frames = {0};
        render.afterHud(batch -> {
            Vector2 source = render.worldToScreen(0, 100, 40, new Vector2());
            Vector2 projected = render.worldToScreen(air, point.x, point.y, new Vector2());
            // Independent float products and projection can differ by a few ULPs at this viewport.
            Assert.assertEquals(source.x, projected.x, .001f);
            Assert.assertEquals(source.y, projected.y, .001f);
            frames[0]++;
        });
        engine.update(0);
        engine.render();
        active.position.set(127.3f, 35.6f, 0);
        active.update();
        target.factorX = .83f;
        layers.convertPoint(0, air, point.set(100, 40));
        engine.update(0);
        engine.render();
        Assert.assertEquals(2, frames[0]);
        engine.loadScene("test");
        Assert.assertThrows(IllegalStateException.class, () -> layers.isVisible(0));
        Assert.assertThrows(IllegalStateException.class, () -> layers.requireIndex("Air"));
        LayersAPI replacement = engine.api().layers();
        assertPoint(64, 48, replacement.cameraCenter(replacement.requireIndex("Air"), point));
    }

    private static void assertPoint(float x, float y, Vector2 actual) {
        Assert.assertEquals(x, actual.x, 0f);
        Assert.assertEquals(y, actual.y, 0f);
    }

    private static void cameraLifetime(PixscapeEngine engine, float factor, boolean lateA, boolean actor) {
        OrthographicCamera a = camera(64, 48, 1);
        OrthographicCamera b = camera(112, 56, .75f);
        OrthographicCamera built = lateA ? camera(64, 48, 1) : a;
        engine.setWorldCamera(built).loadScene("test");
        engine.setWorldCamera(a);
        CameraDrawing drawing = new CameraDrawing(engine, factor, actor);
        drawing.frame(built);
        engine.setWorldCamera(b);
        Assert.assertSame(b, engine.getCamera());
        drawing.frame(built);
        a.position.x = 88;
        a.update();
        drawing.frame(built);
        b.position.x = 96;
        b.update();
        drawing.frame(built);

        int calls = drawing.frames;
        b.position.x = 112;
        b.update();
        SceneLoadHandle load = engine.beginLoadScene("test");
        while (!load.isFailed() && !load.isReady() && load.phase() != SceneLoadPhase.RUNTIME) {
            load.update();
        }
        Assert.assertNull(load.failure());
        Assert.assertEquals(SceneLoadPhase.RUNTIME, load.phase());
        // The next World already owns B, even if configuration changes before READY.
        engine.setWorldCamera(a);
        while (!load.isFailed() && !load.isReady()) {
            load.update();
        }
        Assert.assertNull(load.failure());
        Assert.assertSame(a, engine.getCamera());
        CameraDrawing rebuilt = new CameraDrawing(engine, factor, actor);
        rebuilt.frame(b);
        engine.setWorldCamera(b);
        b.position.set(88, 52, 0);
        b.zoom = .9f;
        b.rotate(19);
        b.update();
        rebuilt.frame(b);
        engine.setWorldCamera(null);
        rebuilt.frame(b);
        Assert.assertEquals(calls, drawing.frames);
        if (actor) {
            RenderAPI.Actor old = (RenderAPI.Actor) drawing.registration;
            Assert.assertThrows(IllegalStateException.class, () -> old.localToWorld(0, 0, new Vector2()));
        }
        drawing.registration.dispose();
        Assert.assertThrows(IllegalStateException.class, () -> drawing.api.afterHud(batch -> {}));
    }

    private static OrthographicCamera camera(float x, float y, float zoom) {
        OrthographicCamera camera = new OrthographicCamera();
        camera.setToOrtho(false, 128, 96);
        camera.position.set(x, y, 0);
        camera.zoom = zoom;
        camera.update();
        return camera;
    }

    private static final class CameraDrawing {
        final PixscapeEngine engine;
        final RenderAPI api;
        final Disposable registration;
        final float factor, x, edge;
        final Vector2 marker = new Vector2();
        int frames;

        CameraDrawing(PixscapeEngine engine, float factor, boolean actor) {
            this.engine = engine;
            this.factor = factor;
            x = factor == 1 ? 93 : 52;
            edge = factor == 1 ? 159 : 103;
            engine.setLightingEnabled(false);
            api = engine.api().render();
            AssetRegionRef image = engine.api().assets().region(1);
            int layer = ((PixscapeApiImpl) engine.api()).requireGameObjectSpawnLayer(0, false);
            LayerParallaxComponent parallax = engine.getWorld().getMapper(LayerParallaxComponent.class).create(layer);
            parallax.factorX = factor;
            parallax.factorY = 1;
            RenderAPI.WorldProducer producer = batch -> {
                frames++;
                batch.setColor(Color.RED);
                batch.draw(image, x - 4, 44, 8, 8);
                batch.setColor(Color.GREEN);
                batch.draw(image, edge - 2, 36, 4, 4);
            };
            registration = actor ? api.actor(actorDef(engine), (s, b) -> producer.draw(b)) : api.world(0, producer);
            api.afterHud(batch -> {
                api.worldToScreen(0, x, 48, marker);
                batch.setColor(Color.BLUE);
                batch.draw(image, marker.x - 1, marker.y - 1, 2, 2);
            });
        }

        void frame(OrthographicCamera camera) {
            // Orthographic basis and conservative horizontal extent, independent of combined.
            double dx = x - factor * camera.position.x;
            double dy = 48 - camera.position.y;
            double ux = camera.up.x, uy = camera.up.y;
            double scale = .875 / camera.zoom;
            double px = 64 + (uy * dx - ux * dy) * scale;
            double py = 48 + (ux * dx + uy * dy) * scale;
            double halfWidth = (64 * Math.abs(uy) + 48 * Math.abs(ux)) * camera.zoom;
            boolean visible = Math.abs(edge - factor * camera.position.x) <= halfWidth + 2;
            engine.update(0);
            Gdx.gl.glViewport(8, 6, 112, 84);
            try {
                Gdx.gl.glClearColor(0, 0, 0, 1);
                Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
                engine.render(() -> assertCenter(24, px, py));
                Assert.assertEquals("World projection X", px, marker.x, .001);
                Assert.assertEquals("World projection Y", py, marker.y, .001);
                assertCenter(8, px, py);
                FrameRenderQueue queue = engine.getFrameQueue();
                Assert.assertEquals(visible ? 2 : 1, queue.size);
                if (visible) {
                    Assert.assertEquals(1, SortKey64.rankOfLocal(queue.sortKey[1]));
                }
            } finally {
                Gdx.gl.glViewport(0, 0, 128, 96);
            }
        }

        private static void assertCenter(int shift, double px, double py) {
            Pixmap pixels = Pixmap.createFromFrameBuffer(0, 0, 128, 96);
            try {
                int count = 0;
                double sx = 0, sy = 0;
                for (int y = 0; y < 96; y++) {
                    for (int x = 0; x < 128; x++) {
                        if ((pixels.getPixel(x, y) >>> shift & 255) > 200) {
                            count++;
                            sx += x + .5;
                            sy += y + .5;
                        }
                    }
                }
                Assert.assertTrue(count > 0);
                Assert.assertEquals(px, sx / count, .6);
                Assert.assertEquals(py, sy / count, .6);
            } finally {
                pixels.dispose();
            }
        }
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
