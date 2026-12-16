package games.pixscape.runtime.service;

import com.badlogic.gdx.graphics.TextureArray;
import com.badlogic.gdx.graphics.TextureArrayData;
import games.pixscape.runtime.render.InternalTextures;

/** An unmanaged name belongs to one context, even when the driver reuses the number. */
final class ContextTextureArray extends TextureArray {
    private final Object context = InternalTextures.contextToken();

    ContextTextureArray(TextureArrayData data) {
        super(data);
    }

    boolean lost() {
        return context != InternalTextures.contextToken();
    }

    @Override
    public void dispose() {
        if (lost()) {
            glHandle = 0;
        } else {
            super.dispose();
        }
    }
}
