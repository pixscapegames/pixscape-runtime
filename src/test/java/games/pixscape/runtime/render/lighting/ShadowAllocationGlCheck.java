package games.pixscape.runtime.render.lighting;

import com.artemis.World;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Texture;
import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.render.InternalTextures;
import games.pixscape.runtime.service.ShaderRegistry;
import games.pixscape.runtime.service.TextureRegistry;
import org.junit.Assert;

import java.lang.reflect.Proxy;
import java.nio.IntBuffer;

public final class ShadowAllocationGlCheck {
    private ShadowAllocationGlCheck() {
    }

    public static void verify() {
        Throwable[] failure = {null};
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setInitialVisible(false);
        config.disableAudio(true);
        config.setWindowedMode(64, 32);
        config.setOpenGLEmulation(Lwjgl3ApplicationConfiguration.GLEmulation.GL30, 3, 3);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    check();
                } catch (Throwable error) {
                    failure[0] = error;
                } finally {
                    Gdx.app.exit();
                }
            }
        }, config);
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }
    }

    private static void check() {
        GL20 original = Gdx.gl;
        int[] queries = {0};
        boolean[] reject = {false};
        GL20 observing = (GL20) Proxy.newProxyInstance(GL20.class.getClassLoader(),
                new Class<?>[]{GL20.class}, (proxy, method, args) -> {
                    if (method.getName().equals("glGetIntegerv") && (int) args[0] == GL30.GL_MAX_DRAW_BUFFERS) {
                        queries[0]++;
                        if (reject[0]) {
                            ((IntBuffer) args[1]).put(0, 1);
                            return null;
                        }
                    }
                    return method.invoke(original, args);
                });
        World world = new World();
        LightingRenderer renderer = new LightingRenderer();
        try {
            InternalTextures.dispose();
            TextureRegistry.clear();
            ShaderRegistry.initDefaults();
            InternalTextures.initIfNeeded();
            world.getMapper(PointLightComponent.class).create(world.create()).shadowResolution = 256;
            world.process();
            Gdx.gl = observing;
            renderer.prepareShadows(world);
            int initial = queries[0];
            renderer.prepareShadows(world);
            int repeated = queries[0] - initial;
            Gdx.gl = original;
            var counter = new AllocationCounter();
            for (int i = 0; i < 30000; i++) {
                renderer.prepareShadows(world);
            }
            long start = counter.bytes();
            for (int i = 0; i < 1000; i++) {
                renderer.prepareShadows(world);
            }
            long bytes = counter.bytes() - start;
            Assert.assertEquals("Repeated shadow preparation", 0, bytes);
            Assert.assertEquals(1, initial);
            Assert.assertEquals(0, repeated);

            Object old = InternalTextures.contextToken();
            Texture.invalidateAllTextures(Gdx.app);
            Assert.assertNotSame(old, InternalTextures.contextToken());
            Gdx.gl = observing;
            reject[0] = true;
            Assert.assertThrows(LightingAdmissionException.class, () -> renderer.prepareShadows(world));
            Assert.assertThrows(LightingAdmissionException.class, () -> renderer.prepareShadows(world));
            reject[0] = false;
            renderer.prepareShadows(world);
            renderer.prepareShadows(world);
            Assert.assertEquals(initial + 3, queries[0]);
        } finally {
            Gdx.gl = original;
            renderer.dispose();
            world.dispose();
            ShaderRegistry.disposeAll();
            InternalTextures.dispose();
            TextureRegistry.clear();
        }
    }
}
