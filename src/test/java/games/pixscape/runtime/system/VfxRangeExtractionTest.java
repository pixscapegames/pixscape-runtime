package games.pixscape.runtime.system;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.*;

public class VfxRangeExtractionTest {
    private final DynamicEntityRenderState ecs = new DynamicEntityRenderState(16);
    private final VfxRenderState vfx = new VfxRenderState(16);
    private final DrawList list = new DrawList(16);
    private final FrameRenderQueue queue = new FrameRenderQueue(16);
    private final RenderStats stats = new RenderStats();
    private World world;
    private RenderExtractFrameQueueSystem extract;

    private void start(LayerDisplayOffsetResolver offsets) {
        extract = new RenderExtractFrameQueueSystem(ecs, null, vfx, offsets, list, queue, stats, 16, 0, 16384);
        world = new World(new WorldConfigurationBuilder()
                .with(new SpatialRenderOrderSystem(ecs, list), extract).build());
    }

    @After
    public void dispose() {
        if (world != null) {
            world.dispose();
        }
    }

    private static int color(int slot, int corner, int first) {
        if (slot < first || (slot - first) % 3 != 0) {
            return 0x7e001200 + slot;
        }
        if (corner < 2) {
            return corner == 0 ? 0 : Integer.MIN_VALUE;
        }
        return 0x4e220000 + slot * 4 + corner;
    }

    private static long key(int i) {
        return SortKey64.packLocalForBlend(i % 5, 1, i % 7 + 1, i / 48, 3, 0);
    }

    private void populate(int size, int first) {
        vfx.clearFrame();
        list.clear();
        float[] vertices = new float[20];
        for (int i = 0; i < size; i++) {
            for (int c = 0; c < 4; c++) {
                vertices[c * 5 + 2] = Float.intBitsToFloat(color(i, c, first));
                vertices[c * 5 + 3] = (i + c * 3) / 512f;
                vertices[c * 5 + 4] = (255 - i - c * 7) / 512f;
            }
            int slot = vfx.addParticleQuad(i % 7 + 1, i % 5, 1, i / 48, 3, i + 10, i + 20, key(i),
                    i, -i, i + 1, 1 - i, i + 2, 2 - i, i + 3, 3 - i,
                    0.125f, 0.25f, 0.75f, 0.875f, 0, (byte) 0, i, vertices, null, -1, 1f, games.pixscape.runtime.render.VfxAdmission.Priority.EXPLICIT);
            vfx.ignoreAmbientLighting[slot] = (i & 1) != 0;
            vfx.repeatFlags[slot] = (byte) (i | 64);
            list.addVfxSlot(slot);
        }
    }

    private static void verify(FrameRenderQueue q, int p, int i, int first, float dx, float dy) {
        assertEquals(FrameRenderQueue.SOURCE_VFX, q.sourceDomain[p]);
        assertEquals(i, q.sourceSlot[p]);
        assertEquals(-1, q.sourceEntity[p]);
        assertEquals(i % 7 + 1, q.textureHandle[p]);
        assertEquals(i / 48, q.layerIndex[p]);
        assertEquals(i % 5, q.shader[p]);
        assertEquals(1, q.blend[p]);
        assertEquals(i + 10, q.paramsId[p]);
        assertEquals(i + 20, q.customParamsId[p]);
        assertEquals(key(i), q.sortKey[p]);
        assertEquals(i & 3, q.repeatFlags[p]);
        assertEquals((i & 1) != 0, q.ignoreAmbientLighting[p]);
        assertEquals(0, q.ambientMaterial[p]);
        assertEquals(0, q.light[p]);
        assertNull(q.tilePiece[p]);
        assertNull(q.shaderParameters[p]);
        assertEquals(0.125f, q.u1[p], 0);
        assertEquals(0.75f, q.u2[p], 0);
        assertEquals(0.25f, q.atlasTopV(p), 0);
        assertEquals(0.875f, q.atlasBottomV(p), 0);
        assertTrue(q.hasVfxUvs(p));
        assertEquals(i >= first, q.hasVertexColors(p));
        for (int c = 0; c < 4; c++) {
            assertEquals(i + c + dx, q.drawX(p, c), 0);
            assertEquals(c - i + dy, q.drawY(p, c), 0);
            assertEquals((i + c * 3) / 512f, q.drawU(p, c), 0);
            assertEquals((255 - i - c * 7) / 512f, q.drawV(p, c), 0);
            assertEquals(color(i, c, first), Float.floatToRawIntBits(q.drawColor(p, c)));
        }
    }

    @Test
    public void preservesFinalSpatialOrderAcrossRunsHolesDuplicatesAndInvalidSlots() {
        start(new IdentityLayerDisplayOffsetResolver());
        populate(144, 9);
        list.clear();
        list.addVfxSlot(-1);
        list.addVfxSlot(87);
        for (int i = 0; i < 48; i++) {
            list.addVfxSlot(i);
        }
        for (int i : new int[]{99, 98, 97, 63, 63, 144, Integer.MAX_VALUE, 1}) {
            list.addVfxSlot(i);
        }
        for (int i = 48; i < 144; i++) {
            list.addVfxSlot(i);
        }
        world.getSystem(SpatialRenderOrderSystem.class).process();
        int[] order = java.util.Arrays.copyOf(list.sourceSlot, list.size);
        extract.process();
        int p = 0;
        for (int i : order) {
            if (i >= 0 && i < 144) {
                verify(queue, p++, i, 9, 0, 0);
            }
        }
        assertEquals(p, queue.size);
        assertEquals(p, stats.frameQueueQuads);
        assertArrayEquals(order, java.util.Arrays.copyOf(list.sourceSlot, list.size));
    }

    @Test
    public void equalEndpointsDoNotHideDomainOrSlotChangesInsideARun() {
        start(new IdentityLayerDisplayOffsetResolver());
        populate(96, 7);
        int entity = world.create();
        int ecsSlot = ecs.acquireSlotForEntity(entity);
        ecs.textureHandle[ecsSlot] = 87;
        ecs.light[ecsSlot] = 5;
        list.set(12, FrameRenderQueue.SOURCE_ECS, ecsSlot);
        list.set(22, FrameRenderQueue.SOURCE_VFX, 7);
        extract.process();
        assertEquals(96, queue.size);
        for (int i = 0; i < queue.size; i++) {
            if (i == 12) {
                assertEquals(FrameRenderQueue.SOURCE_ECS, queue.sourceDomain[i]);
                assertEquals(entity, queue.sourceEntity[i]);
                assertEquals(87, queue.textureHandle[i]);
                assertEquals(5, queue.light[i]);
            } else {
                verify(queue, i, i == 22 ? 7 : i, 7, 0, 0);
            }
        }
        for (int i = 0; i < 96; i += 2) {
            list.set(i, FrameRenderQueue.SOURCE_ECS, ecsSlot);
        }
        extract.process();
        for (int i = 0; i < 96; i += 2) {
            assertEquals(entity, queue.sourceEntity[i]);
            verify(queue, i + 1, i + 1, 7, 0, 0);
        }
        populate(96, 96);
        extract.process();
        for (int i = 0; i < queue.size; i++) {
            verify(queue, i, i, 96, 0, 0);
        }
    }

    @Test
    public void parallaxChangesAtLayerBoundariesAndBetweenFrames() {
        LayerStateSOA layers = new LayerStateSOA(2);
        layers.touchLayerIndex(1);
        layers.enabled[0] = layers.enabled[1] = true;
        layers.parallaxX[0] = 0.5f;
        layers.parallaxY[0] = 1f;
        layers.parallaxX[1] = 1f;
        layers.parallaxY[1] = 0.25f;
        OrthographicCamera camera = new OrthographicCamera();
        start(new LayerParallaxDisplayOffsetResolver(layers, camera));
        populate(96, 32);
        for (int position : new int[]{16, -24}) {
            camera.position.set(position, 8, 0);
            extract.process();
            assertEquals(96, queue.size);
            for (int i = 0; i < 96; i++) {
                verify(queue, i, i, 32, i < 48 ? position / 2f : 0, i < 48 ? 0 : 6);
            }
        }
    }

    @Test
    public void customResolverRunsOncePerValidOccurrenceInListOrder() {
        int[] calls = {0};
        start(new LayerDisplayOffsetResolver() {
            @Override
            public void resolveLayer(int layer, Vector2 out) {
                out.set(++calls[0], -layer);
            }

            @Override
            public void resolvePhysics(Vector2 out) {
                fail();
            }
        });
        populate(96, 0);
        list.addVfxSlot(96);
        list.addVfxSlot(1);
        extract.process();
        assertEquals(97, calls[0]);
        for (int p = 0; p < 97; p++) {
            int i = p == 96 ? 1 : p;
            verify(queue, p, i, 0, p + 1, -(i / 48));
        }
    }

    @Test
    public void replaySurvivesGrowthResetAndChangingGradientSuffixesInAnotherQueue() {
        start(new IdentityLayerDisplayOffsetResolver());
        populate(96, 2);
        extract.process();
        FrameRenderQueue next = new FrameRenderQueue(16);
        RenderExtractFrameQueueSystem other = new RenderExtractFrameQueueSystem(
                ecs, null, vfx, list, next, null, 16, 0, 16384);
        vfx.x1[0] = vfx.paramsId[0] = 999;
        vfx.uvs.set(0, new float[20]);
        vfx.colorPacked[0] = 1;
        vfx.ensureCapacity(512);
        vfx.reset();
        for (int first : new int[]{0, 31, 47, 100, 19, 100}) {
            populate(100, first);
            other.process();
            assertEquals(100, next.size);
            for (int i = 0; i < 100; i++) {
                verify(next, i, i, first, 0, 0);
            }
            for (int i = 0; i < 96; i++) {
                verify(queue, i, i, 2, 0, 0);
            }
        }
        int capacity = next.getCapacity();
        list.clear();
        other.process();
        assertEquals(0, next.size);
        assertEquals(capacity, next.getCapacity());
        list.addVfxSlot(99);
        other.process();
        assertEquals(1, next.size);
        verify(next, 0, 99, 100, 0, 0);
    }
}
