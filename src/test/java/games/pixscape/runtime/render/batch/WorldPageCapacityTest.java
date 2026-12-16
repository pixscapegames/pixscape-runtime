package games.pixscape.runtime.render.batch;

import games.pixscape.runtime.service.TextureRegistry;
import org.junit.Test;

import static org.junit.Assert.assertThrows;

public class WorldPageCapacityTest {
    @Test
    public void whiteAlsoConsumesOneLayerAndTheRegistryCannotWrap() {
        GLCaps caps = new GLCaps(true, 16, 2048, 3);
        caps.validateTextureArray(2048, 2048, 3);
        assertThrows(IllegalStateException.class, () -> caps.validateTextureArray(2048, 2048, 4));
        assertThrows(IllegalStateException.class,
                () -> TextureRegistry.requireCapacity("world", TextureRegistry.MAX_TEXTURE_HANDLE + 1));
    }
}
