package games.pixscape.runtime.engine;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.assets.AssetManager;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.TextureAtlasData;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.IntMap;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.TextureRegistry;
import games.pixscape.runtime.tiled.profile.RuntimeTilesetProfiles;

import java.nio.file.Files;

import static org.junit.Assert.*;

final class NativeUploadGlCheck {

    private static final String TAG = "test";

    static void verify() throws Exception {
        registry();
        FileHandle root = Gdx.files.absolute(Files.createTempDirectory("native-upload").toString());
        try {
            uploads(root);
        } finally {
            root.deleteDirectory();
        }
        borrowed();
        progressive();
    }

    private static void registry() throws Exception {
        var reverse = TextureRegistry.class.getDeclaredField("id2tex");
        reverse.setAccessible(true);
        var map = (IntMap<?>) reverse.get(null);
        var keys = IntMap.class.getDeclaredField("keyTable");
        keys.setAccessible(true);
        int size = map.size;
        int capacity = ((int[]) keys.get(map)).length;
        int last = 1;
        for (int i = 0; i < 8192; i++) {
            Texture t = new Texture(1, 1, Pixmap.Format.RGBA8888);
            try {
                int id = TextureRegistry.handleOf(t);
                assertTrue(id > last);
                assertSame(t, TextureRegistry.getByHandle(id));
                TextureRegistry.release(t);
                assertNull(TextureRegistry.getByHandle(id));
                assertEquals(0, TextureRegistry.findHandle(t));
                last = id;
            } finally {
                t.dispose();
            }
        }
        assertEquals(size, map.size);
        assertTrue(((int[]) keys.get(map)).length <= 2 * capacity);
    }

    private static void image(FileHandle file, int size) {
        Pixmap p = new Pixmap(size, size, Pixmap.Format.RGBA8888);
        try {
            p.setColor(0x2040a0ff);
            p.fill();
            PixmapIO.writePNG(file, p);
        } finally {
            p.dispose();
        }
    }

    private static int state(int key) {
        var out = BufferUtils.newIntBuffer(1);
        Gdx.gl30.glGetIntegerv(key, out);
        return out.get(0);
    }

    private static void load(AtlasRuntimeService service, TextureAtlasData data) {
        for (int step = 0; step < 4; step++) {
            assertFalse(service.hasCatalogue(TAG));
            float fraction = service.advanceNative(TAG, data, null, RuntimeTilesetProfiles.empty());
            assertEquals((step + 1) * .25f, fraction, 0f);
        }
    }

    private static void uploads(FileHandle dir) {
        var service = new AtlasRuntimeService();
        var file = dir.child("test.atlas");
        var last = dir.child("third.png");
        image(dir.child("first.png"), 4);
        image(dir.child("second.png"), 4);
        String txt = "first.png\nsize:4,4\n__pixscape_normal__/1\nbounds:2,2,2,2\none__a1\nbounds:0,0,2,2\n\n"
                + "second.png\nsize:4,4\n__pixscape_normal__/2\nbounds:0,0,2,2\n\n"
                + "third.png\nsize:4,4\ntwo__a2\nbounds:1,1,2,2\n";
        file.writeString(txt, false);
        var data = new TextureAtlasData(file, dir, false);
        int original = state(GL20.GL_UNPACK_ALIGNMENT);
        int previous = state(GL30.GL_TEXTURE_BINDING_2D_ARRAY);
        int sentinel = Gdx.gl.glGenTexture();
        Gdx.gl.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, sentinel);
        Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 8);
        try {
            for (int i = 0; i < 3; i++) {
                if (i == 1) last.writeString("corrupt", false);
                if (i == 2) image(last, 2);
                var ex = assertThrows(IllegalStateException.class, () -> load(service, data));
                assertTrue(ex.getMessage(), ex.getMessage().contains("third.png"));
                assertFalse(service.hasCatalogue(TAG));
                assertNull(service.bundle(TAG));
                assertEquals(sentinel, state(GL30.GL_TEXTURE_BINDING_2D_ARRAY));
                assertEquals(8, state(GL20.GL_UNPACK_ALIGNMENT));
            }
            image(last, 4);
            file.writeString(txt.replace("/2\n", "/42\n"), false);
            GL30 originalGl = Gdx.gl30;
            try {
                boolean[] failed = {false};
                Gdx.gl30 = (GL30) java.lang.reflect.Proxy.newProxyInstance(GL30.class.getClassLoader(),
                        new Class<?>[]{GL30.class}, (proxy, method, args) -> {
                            if (method.getName().equals("glTexSubImage3D") && (int) args[4] == 3) {
                                failed[0] = true;
                            }
                            if (method.getName().equals("glGetError") && failed[0]) {
                                failed[0] = false;
                                return GL20.GL_INVALID_VALUE;
                            }
                            return method.invoke(originalGl, args);
                        });
                var error = assertThrows(IllegalStateException.class, () -> load(service, data));
                assertTrue(error.getMessage(), error.getMessage().contains("GL error 1281"));
                assertFalse(service.hasCatalogue(TAG));
                assertNull(service.bundle(TAG));
                assertEquals(sentinel, state(GL30.GL_TEXTURE_BINDING_2D_ARRAY));
            } finally {
                Gdx.gl30 = originalGl;
            }
            var orphan = new TextureAtlasData(file, dir, false);
            assertThrows(IllegalArgumentException.class, () -> load(service, orphan));
            assertFalse(service.hasCatalogue(TAG));
            service.advanceNative(TAG, data, null, RuntimeTilesetProfiles.empty());
            service.advanceNative(TAG, data, null, RuntimeTilesetProfiles.empty());
            service.unload(TAG);
            int highest = 1;
            for (int i = 0; i < 3; i++) {
                load(service, data);
                var frame = service.resolveCached(1, TAG);
                var array = service.bundle(TAG);
                assertEquals(4, array.textureArray.getDepth());
                assertEquals(0, array.handle2layer.get(1, -1));
                assertTrue(frame.textureHandle() > highest);
                highest = service.resolveCached(2, TAG).textureHandle();
                assertEquals(frame.textureHandle(), service.resolveNormal(1, TAG).textureHandle);
                assertEquals(2, array.normalLayer(service.resolveNormal(2, TAG).textureHandle));
                last.delete();
                assertThrows(IllegalStateException.class, () -> service.rebuildBundle(TAG));
                assertSame(array, service.bundle(TAG));
                array.publicationToken();
                image(last, 4);
                var next = service.rebuildBundle(TAG);
                assertThrows(IllegalStateException.class, array::publicationToken);
                assertEquals(2, next.normalLayer(service.resolveNormal(2, TAG).textureHandle));
                assertEquals(1, next.handle2layer.get(frame.textureHandle(), -1));
                service.flushDeferredDisposals();
                assertEquals(0, array.textureArray.getTextureObjectHandle());
                service.unload(TAG);
                assertThrows(IllegalStateException.class, frame::textureHandle);
                assertThrows(IllegalStateException.class, next::publicationToken);
            }
            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        } finally {
            service.unloadAll();
            Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, original);
            Gdx.gl.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, previous);
            Gdx.gl.glDeleteTexture(sentinel);
        }
    }

    private static void progressive() throws Exception {
        FileHandle root = DrawingFixture.create(2);
        FileHandle page = root.child(PixscapeEngine.RUNTIME_DIR_NAME).child("atlases/2.png");
        PixscapeEngine engine = new PixscapeEngine();
        try {
            byte[] original = page.readBytes();
            page.writeString("corrupt", false);
            engine.loadProject(root);
            engine.resize(128, 96);
            var failed = engine.beginLoadScene(TAG);
            while (!failed.isReady() && !failed.isFailed()) {
                failed.update();
            }
            assertTrue(failed.isFailed());
            assertTrue(failed.failure().getMessage(), failed.failure().getMessage().contains("2.png"));
            assertFalse(engine.getAtlasRuntimeService().hasCatalogue(TAG));
            page.writeBytes(original, false);
            engine.loadScene(TAG);
            var image = engine.api().assets().region(2);
            assertTrue(image.isCurrent());
            var loading = engine.beginLoadScene(TAG);
            while (loading.phase() != games.pixscape.runtime.loading.SceneLoadPhase.RUNTIME) {
                assertFalse(loading.isFailed());
                loading.update();
            }
            loading.update();
            loading.update();
            assertFalse(loading.isReady());
            assertFalse(image.isCurrent());
            assertFalse(engine.getAtlasRuntimeService().hasCatalogue(TAG));
            engine.dispose();
            assertTrue(loading.isFailed());
            assertTrue(loading.failure().getMessage().contains("cancelled"));
            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        } finally {
            engine.dispose();
            root.deleteDirectory();
        }
    }

    private static void borrowed() throws Exception {
        FileHandle root = DrawingFixture.create(2);
        var manager = new AssetManager(Gdx.files::absolute);
        try {
            var loader = manager.getLoader(TextureAtlas.class);
            String key = root.child(PixscapeEngine.RUNTIME_DIR_NAME).child("atlases/test.atlas").path();
            manager.load(key, TextureAtlas.class);
            manager.finishLoading();
            TextureAtlas classic = manager.get(key);
            var texture = classic.getRegions().first().getTexture();
            texture.setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
            var engine = new PixscapeEngine().setAssetManager(manager);
            try {
                engine.loadProject(root);
                engine.resize(128, 96);
                int handle = 1;
                for (int i = 0; i < 3; i++) {
                    engine.loadScene(TAG);
                    var service = engine.getAtlasRuntimeService();
                    assertNull(service.getAtlas(TAG));
                    int next = service.resolveCached(1, TAG).textureHandle();
                    assertTrue(next > handle);
                    handle = next;
                    assertEquals(1, manager.getReferenceCount(key));
                }
            } finally {
                engine.dispose();
            }
            assertSame(loader, manager.getLoader(TextureAtlas.class));
            assertSame(classic, manager.get(key));
            assertEquals(1, manager.getReferenceCount(key));
            assertEquals(Texture.TextureFilter.Nearest, texture.getMinFilter());
            assertTrue(Gdx.gl.glIsTexture(texture.getTextureObjectHandle()));
        } finally {
            manager.dispose();
            root.deleteDirectory();
        }
    }
}
