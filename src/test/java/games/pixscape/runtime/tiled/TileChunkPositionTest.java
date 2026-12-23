package games.pixscape.runtime.tiled;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TileChunkPositionTest {
    @Test
    public void fullChunksPreserveOneBasedPositionsAcrossUnsignedLimit() {
        for (int count : new int[]{256, 32768, 65535, 65536, 65537}) {
            TileChunk chunk = new TileChunk(0, 0, count, 1);
            for (int i = 0; i < count; i++) chunk.setRenderableLocalIndex(i, true);
            assertEquals(count, chunk.renderablePosition(count - 1));
            chunk.setRenderableLocalIndex(0, false);
            assertEquals(1, chunk.renderablePosition(count - 1));
            assertEquals(0, chunk.renderablePosition(0));
            chunk.setRenderableLocalIndex(0, true);
            assertEquals(count, chunk.renderablePosition(0));
            chunk.clearRenderableRefs();
            assertEquals(0, chunk.renderablePosition(0));
        }
    }
}
