package games.pixscape.runtime.engine;

import com.artemis.BaseSystem;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import games.pixscape.runtime.api.AssetRegionRef;
import games.pixscape.runtime.api.AssetsAPI;
import games.pixscape.runtime.render.InternalTextures;
import games.pixscape.runtime.service.TextureRegistry;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Exercises a live publication and the actual Runtime frame boundary. */
final class RegionPixelsGlCheck {
    private static FileHandle project(int color) throws Exception {
        FileHandle root = DrawingFixture.create(2);
        FileHandle atlas = root.child(PixscapeEngine.RUNTIME_DIR_NAME).child("atlases/test.atlas");
        atlas.writeString("last.png\nsize:2048,2048\ncycle__a501\nindex:19\nbounds:15,15,1,1\n\n"
                + "nested/first.png\nsize:2048,2048\npage1__a1\nbounds:0,0,8,8\n"
                + "cycle__a501\nindex:5\nbounds:3,4,2,3\nrotate:90\noffsets:1,2,6,7\n", false);
        write(atlas.sibling("nested/first.png"), color);
        write(atlas.sibling("last.png"), 0x445566ff);
        return root;
    }

    private static void write(FileHandle file, int color) {
        Pixmap page = new Pixmap(2048, 2048, Pixmap.Format.RGBA8888);
        try {
            page.setColor(color);
            page.fill();
            page.drawPixel(3, 5, 0x102030ff);
            page.drawPixel(5, 4, 0xabcdef7f);
            PixmapIO.writePNG(file, page);
        } finally {
            page.dispose();
        }
    }

    private static void load(PixscapeEngine engine, FileHandle root) {
        engine.loadProject(root);
        engine.resize(128, 96);
        engine.loadScene("test");
        engine.setLightingEnabled(false);
        engine.getCamera().setToOrtho(false, 128, 96);
    }

    private static void pixel(AssetsAPI assets, AssetRegionRef ref, int x, int y, int value) {
        Pixmap result = assets.createPixmap(ref);
        try {
            assertEquals(value, result.getPixel(x, y));
        } finally {
            result.dispose();
        }
    }

    void verify() throws Exception {
        FileHandle root = project(0x113355ff);
        FileHandle other = project(0x998877ff);
        PixscapeEngine engine = new PixscapeEngine();
        PixscapeEngine peer = new PixscapeEngine();
        AssetsAPI assets = engine.api().assets();
        Pixmap kept = null;
        try {
            assertThrows(IllegalStateException.class, () -> assets.createPixmap(null));
            int[] checks = {0};
            engine.setPreRenderSystemCustomizer(builder -> builder.with(new BaseSystem() {
                @Override
                protected void processSystem() {
                    refused(assets, checks);
                }
            }));
            load(engine, root);
            load(peer, other);
            AssetRegionRef first = assets.region("cycle");
            AssetRegionRef last = assets.region(501, 1);
            assertSame(first, assets.region(501, 0));
            assertEquals(5, first.declaredIndex());
            assertEquals(19, last.declaredIndex());
            pixel(assets, last, 0, 0, 0x445566ff);
            AssetsAPI foreign = peer.api().assets();
            pixel(foreign, foreign.region(501), 2, 2, 0x998877ff);
            assertThrows(IllegalArgumentException.class, () -> assets.createPixmap(foreign.region(501)));
            assertThrows(IllegalArgumentException.class, () -> assets.createPixmap(null));
            AssetRegionRef fake = (AssetRegionRef) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{AssetRegionRef.class}, (proxy, method, args) -> method.invoke(first, args));
            assertThrows(IllegalArgumentException.class, () -> assets.createPixmap(fake));
            AtomicReference<Throwable> outcome = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    assets.createPixmap(first).dispose();
                } catch (Throwable failure) {
                    outcome.set(failure);
                }
            });
            worker.start();
            worker.join();
            assertTrue(outcome.get() instanceof IllegalStateException);

            var render = engine.api().render();
            render.world(0, b -> {
                refused(assets, checks);
                b.draw(first, 10, 10, 6, 7);
            });
            render.beforeHud(b -> refused(assets, checks));
            render.afterHud(b -> refused(assets, checks));
            engine.render(() -> refused(assets, checks));
            assertEquals(5, checks[0]);
            int size = engine.getFrameQueue().size;
            assertTrue(size > 0);
            String tag = engine.getCurrentSceneAtlasTag();
            var service = engine.getAtlasRuntimeService();
            var classic = service.resolveBinding(501, tag).firstRegion();
            Texture texture = classic.getTexture();
            classic.setTexture(null);
            try {
                kept = assets.createPixmap(first);
            } finally {
                classic.setTexture(texture);
            }
            assertEquals(0x102030ff, kept.getPixel(1, 2));
            assertEquals(0, kept.getPixel(0, 0));
            pixel(assets, first, 2, 2, 0x113355ff);
            engine.render(() -> refused(assets, checks));
            assertEquals(10, checks[0]);
            assertEquals(size, engine.getFrameQueue().size);

            FileHandle dir = root.child(PixscapeEngine.RUNTIME_DIR_NAME).child("atlases");
            write(dir.child("nested/first.png"), 0x874523ff);
            pixel(assets, first, 2, 2, 0x874523ff);
            assertTrue(first.isCurrent());
            assertEquals(0x113355ff, kept.getPixel(2, 2));

            FileHandle next = dir.child("next.atlas");
            next.writeString("last.png\nsize:2048,2048\npage1__a1\nbounds:0,0,8,8\n"
                    + "cycle__a501\nindex:5\nbounds:0,0,2,3\n", false);
            service.load(tag, next);
            assertFalse(first.isCurrent());
            assertThrows(IllegalArgumentException.class, () -> assets.createPixmap(first));
            assertThrows(IllegalArgumentException.class, () -> assets.createPixmap(last));
            assertThrows(IllegalArgumentException.class, () -> assets.region(501, 1));
            AssetRegionRef moved = assets.region(501);
            pixel(assets, moved, 0, 0, 0x445566ff);
            var loading = engine.beginLoadScene("test");
            while (!loading.isReady() && !loading.isFailed()) {
                assertThrows(IllegalStateException.class, () -> assets.createPixmap(moved));
                loading.update();
            }
            assertTrue(loading.isReady());
            assertThrows(IllegalArgumentException.class, () -> assets.createPixmap(moved));
            pixel(assets, assets.region(501), 2, 2, 0x874523ff);

            TextureAtlas opaque = new TextureAtlas();
            try {
                opaque.addRegion("opaque__a1", new Texture(2048, 2048, Pixmap.Format.RGBA8888), 0, 0, 4, 4);
                service.loadBorrowed(tag, opaque);
                assertTrue(assets.region(1).isCurrent());
                assertNotNull(service.resolveBinding(1, tag).firstRegion().getTexture());
                assertThrows(UnsupportedOperationException.class, () -> assets.createPixmap(assets.region(1)));
                service.unload(tag);
            } finally {
                opaque.dispose();
            }
            engine.dispose();
            assertThrows(IllegalStateException.class, () -> assets.createPixmap(first));
            assertEquals(0x113355ff, kept.getPixel(2, 2));
        } finally {
            if (kept != null) {
                kept.dispose();
            }
            engine.dispose();
            peer.dispose();
            InternalTextures.dispose();
            TextureRegistry.clear();
            root.deleteDirectory();
            other.deleteDirectory();
        }
    }

    private static void refused(AssetsAPI assets, int[] checks) {
        assertThrows(IllegalStateException.class, () -> assets.createPixmap(assets.region(1)));
        checks[0]++;
    }
}
