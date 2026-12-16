package games.pixscape.runtime.engine;

import com.badlogic.gdx.graphics.GLTexture;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import static org.junit.Assert.assertEquals;

/** Read the actual sampler on the current texture unit and restore the caller's binding. */
public final class GpuAtlasFilters {
    private GpuAtlasFilters() {
    }

    public static void check(GLTexture texture, int min, int mag) {
        int target = texture.glTarget;
        int previous = GL11.glGetInteger(target == GL30.GL_TEXTURE_2D_ARRAY
                ? GL30.GL_TEXTURE_BINDING_2D_ARRAY : GL11.GL_TEXTURE_BINDING_2D);
        try {
            texture.bind();
            assertEquals(min, GL11.glGetTexParameteri(target, GL11.GL_TEXTURE_MIN_FILTER));
            assertEquals(mag, GL11.glGetTexParameteri(target, GL11.GL_TEXTURE_MAG_FILTER));
        } finally {
            GL11.glBindTexture(target, previous);
        }
    }
}
