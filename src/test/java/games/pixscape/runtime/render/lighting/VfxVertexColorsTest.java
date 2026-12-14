package games.pixscape.runtime.render.lighting;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.NumberUtils;
import games.pixscape.runtime.render.BlendMode;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.VfxRenderState;
import org.junit.Test;

import static org.junit.Assert.*;

public class VfxVertexColorsTest {
    private final VfxRenderState source = new VfxRenderState(1);
    private final FrameRenderQueue queue = new FrameRenderQueue(1);
    private final float[] vertices = new float[20];

    private void add(int blend, int tint, float opacity, float a, float b, float c, float d) {
        vertices[2] = a;
        vertices[7] = b;
        vertices[12] = c;
        vertices[17] = d;
        vertices[18] = source.activeCount;
        int slot = source.addParticleQuad(7, 0, blend, 0, 0, 0, 0, 0L,
                0, 0, 0, 1, 1, 1, 1, 0, 0, 0, 1, 1, 0, (byte) 3, 5,
                vertices, null, tint, opacity, games.pixscape.runtime.render.VfxAdmission.Priority.EXPLICIT);
        queue.addQuad(7, 0, blend, 0, 0, 0, 0L, 0, 0, 0, 1, 1, 1, 1, 0,
                0, 0, 1, 1, source.colorPacked[slot], (byte) 3, FrameRenderQueue.SOURCE_VFX, slot, 5);
    }

    private int bits(int i, int corner) {
        return NumberUtils.floatToRawIntBits(queue.drawColor(i, corner));
    }

    @Test
    public void gradientsFollowSlotsAcrossGrowthSwapMutationAndReuse() {
        for (int i = 0; i < 80; i++) {
            float color = NumberUtils.intToFloatColor(0xfe000000 | i);
            add(1, -1, 1f, color, i % 2 == 0 ? color : -0f, color, color);
        }
        queue.snapshotVfxUvs(source);
        queue.swap(0, 79);
        source.reset();
        source.setCapacity(1);
        assertEquals(0xfe00004f, bits(0, 0));
        assertEquals(0x80000000, bits(0, 1));
        assertEquals(79, queue.drawU(0, 3), 0);
        assertEquals(0xfe000000, bits(79, 1));
        assertEquals(0xfe00004e, bits(78, 1));
        queue.reset();
        add(1, -1, 1f, 0f, -0f, 0f, -0f);
        queue.snapshotVfxUvs(source);
        assertEquals(0, bits(0, 0));
        assertEquals(0x80000000, bits(0, 3));
        source.clearFrame();
        queue.clear();
        add(1, -1, 1f, 0f, 0f, 0f, 0f);
        queue.snapshotVfxUvs(source);
        assertFalse(queue.hasVertexColors(0));
        assertEquals(0, bits(0, 3));
    }

    @Test
    public void opacityScalesPremultipliedRgbOnlyOnce() {
        float white = Color.WHITE.toFloatBits();
        for (BlendMode mode : new BlendMode[]{BlendMode.ALPHA, BlendMode.PREMULT_ALPHA}) {
            add(mode.id, 0xff804080, 0.5f, white, Color.BLUE.toFloatBits(), 0f, Color.RED.toFloatBits());
        }
        queue.snapshotVfxUvs(source);
        assertEquals(0x404080ff, bits(0, 0));
        assertEquals(0x40102040, bits(1, 0));
        assertEquals(0x40100000, bits(1, 1));
        assertEquals(0, bits(1, 2));
        assertEquals(0x40000040, bits(1, 3));
    }

    @Test
    public void subdivisionInterpolatesChannelsAndPreservesNativeCorners() {
        add(1, -1, 1f, Color.RED.toFloatBits(), Color.GREEN.toFloatBits(), Color.BLUE.toFloatBits(), 0f);
        queue.snapshotVfxUvs(source);
        float packed = ForwardLightingRenderer.vertexColor(queue, 0, 0, 1, 2, .5f, .25f, .25f);
        assertEquals(0xfe404080, NumberUtils.floatToRawIntBits(packed));
        assertEquals(bits(0, 2), NumberUtils.floatToRawIntBits(
                ForwardLightingRenderer.vertexColor(queue, 0, 0, 2, 3, 0f, 1f, 0f)));
    }
}
