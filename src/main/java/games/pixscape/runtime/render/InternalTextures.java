package games.pixscape.runtime.render;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.Texture.TextureFilter;
import com.badlogic.gdx.graphics.glutils.PixmapTextureData;
import games.pixscape.runtime.service.TextureRegistry;

/**
 * Runtime implementation detail. Public Java visibility does not make this type part of the
 * supported compatibility API. Methods create or dispose GL resources and are GL-thread only.
 */
public final class InternalTextures {
    private InternalTextures() {
    }

    private static Texture white1x1;
    private static Object context = new Object();

    /** Identity of the last managed GL generation. Only LibGDX's reload changes it. */
    public static Object contextToken() {
        return context;
    }

    private static final class WhiteTexture extends Texture {
        WhiteTexture() {
            super(new PixmapTextureData(null, Pixmap.Format.RGBA8888, false, true, true) {
                @Override
                public int getWidth() {
                    return 1;
                }

                @Override
                public int getHeight() {
                    return 1;
                }

                @Override
                public Pixmap consumePixmap() {
                    Pixmap pixel = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
                    pixel.setColor(1f, 1f, 1f, 1f);
                    pixel.fill();
                    return pixel;
                }
            });
        }

        @Override
        protected void reload() {
            super.reload();
            context = new Object();
        }
    }

    public static void initIfNeeded() {
        // 1) Create the texture if needed (only once)
        if (white1x1 == null) {
            white1x1 = new WhiteTexture();
            white1x1.setFilter(TextureFilter.Linear, TextureFilter.Linear);
        }

        // 2) IMPORTANT: after TextureRegistry.clear(), mapping is lost.
        // So we re-reserve WHITE_HANDLE at EACH call, but only when necessary.
        Texture mapped = TextureRegistry.getByHandle(TextureRegistry.WHITE_HANDLE);
        if (mapped != white1x1) {
            TextureRegistry.reserveHandle(TextureRegistry.WHITE_HANDLE, white1x1);
        }
    }

    public static Texture whiteTexture() {
        initIfNeeded();
        return white1x1;
    }

    public static int whiteHandle() {
        initIfNeeded();
        return TextureRegistry.WHITE_HANDLE;
    }

    public static void dispose() {
        if (white1x1 != null) {
            white1x1.dispose();
            white1x1 = null;
        }
        // No clear here: TextureRegistry.clear() handles lifecycle side.
    }
}
