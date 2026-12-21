package games.pixscape.runtime;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.utils.GdxNativesLoader;
import games.pixscape.runtime.render.InternalTextures;
import games.pixscape.runtime.service.TextureRegistry;
import org.junit.rules.ExternalResource;

import java.lang.reflect.Proxy;

/** Minimal GL bindings for worlds that initialize sprite textures without drawing. */
public final class HeadlessGl extends ExternalResource {
    private GL20 previousGl;
    private GL20 previousGl20;
    private Graphics previousGraphics;

    @Override
    protected void before() {
        GdxNativesLoader.load();
        GL20 gl = stub(GL20.class);
        Graphics graphics = stub(Graphics.class);
        previousGl = Gdx.gl;
        previousGl20 = Gdx.gl20;
        previousGraphics = Gdx.graphics;
        // GLTexture can use either alias after a real context has queried anisotropy.
        Gdx.gl = gl;
        Gdx.gl20 = gl;
        Gdx.graphics = graphics;
    }

    @Override
    protected void after() {
        try {
            InternalTextures.dispose();
            TextureRegistry.clear();
        } finally {
            Gdx.gl = previousGl;
            Gdx.gl20 = previousGl20;
            Gdx.graphics = previousGraphics;
        }
    }

    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> defaultValue(method.getReturnType())));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == char.class) return (char) 0;
        return null;
    }
}
