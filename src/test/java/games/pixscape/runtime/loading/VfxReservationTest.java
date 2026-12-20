package games.pixscape.runtime.loading;

import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import org.junit.Test;

import static org.junit.Assert.*;

public class VfxReservationTest {
    private static void configure(VfxRenderState state, FrameRenderQueue queue) {
        WorldConfigFactory.configureRenderStorageCapacities(new DynamicEntityRenderState(),
                new DrawList(), queue, state, new TiledRenderState(), 16);
    }

    private static int emit(VfxRenderState state, float[] v, int i, VfxAdmission.Priority priority) {
        return state.addParticleQuad(7, 0, 1, 0, 0, 0, 0, i, i, 0, i, 1, i + 1, 1, i + 1, 0,
                0, 0, 1, 1, 0, (byte) 0, i, v, null, -1, 1f, priority);
    }

    private static float[] corners() {
        return new float[]{0, 0, .25f, .125f, .5f, 0, 1, .25f, .25f, .5f,
                1, 1, .25f, .375f, .5f, 1, 0, .25f, .5f, .5f};
    }

    @Test
    public void explicitStorageAndCommandsSurviveFactoryConfiguration() {
        for (int n : new int[]{13, 4096, 16384, 20000}) {
            VfxRenderState state = new VfxRenderState(n);
            FrameRenderQueue queue = new FrameRenderQueue(false);
            float[] data = corners();
            data[17] = .75f;
            emit(state, data, 9, VfxAdmission.Priority.EXPLICIT);
            float[] before = state.x1;
            configure(state, queue);
            assertEquals(n, state.getCapacity());
            assertSame(before, state.x1);
            assertEquals(1, state.activeCount);
            assertEquals(4096, queue.getCapacity());
            VfxFrameCapacity.reserve(state, queue);
            queue.snapshotVfxUvs(state);
            queue.addVfxRange(state, 0, 1, 0, 0);
            assertEquals(9f, queue.x1[0], 0);
            assertEquals(.75f, queue.drawColor(0, 3), 0);
            assertEquals(.375f, queue.drawU(0, 2), 0);
            assertEquals(1, state.admission.append(state, new DrawList(4).composition(), new RenderStats()));
        }
    }

    private static void frame(VfxRenderState state, FrameRenderQueue queue, float[] data) {
        state.clearFrame();
        queue.clear();
        emit(state, data, 0, VfxAdmission.Priority.AUTOMATIC);
        queue.snapshotVfxUvs(state);
        queue.addVfxRange(state, 0, 1, 0, 0);
    }

    @Test
    public void firstUniformAndLateGradientHaveIndependentPreparedCopies() {
        VfxRenderState state = new VfxRenderState(17);
        FrameRenderQueue queue = new FrameRenderQueue(17);
        VfxFrameCapacity.reserve(state, queue);
        checkPreparedWorldDraws(state, queue);
    }

    public static void checkPreparedWorldDraws(VfxRenderState state, FrameRenderQueue queue) {
        AllocationCounter counter = new AllocationCounter();
        VfxRenderState warm = new VfxRenderState(17);
        FrameRenderQueue scratch = new FrameRenderQueue(17);
        float[] data = corners();
        VfxFrameCapacity.reserve(warm, scratch);
        for (int i = 0; i < 24000; i++) {
            data[17] = (i & 1) == 0 ? .25f : .75f;
            frame(warm, scratch, data);
        }
        data[17] = .25f;
        long before = counter.bytes();
        for (int i = 0; i < 6000; i++) {
            frame(state, queue, data);
        }
        long uniform = counter.bytes();
        assertFalse(queue.hasVertexColors(0));
        data[17] = .75f;
        long start = counter.bytes();
        frame(state, queue, data);
        VfxFrameCapacity.reserve(state, queue);
        state.clearFrame();
        data[13] = .875f;
        data[17] = .5f;
        emit(state, data, 0, VfxAdmission.Priority.AUTOMATIC);
        long end = counter.bytes();
        assertEquals(0, uniform - before);
        assertEquals(0, end - start);
        assertEquals(.375f, queue.drawU(0, 2), 0);
        assertEquals(.75f, queue.drawColor(0, 3), 0);
        queue.clear();
        queue.snapshotVfxUvs(state);
        queue.addVfxRange(state, 0, 1, 0, 0);
        assertEquals(.875f, queue.drawU(0, 2), 0);
        assertEquals(.5f, queue.drawColor(0, 3), 0);
        state.clearFrame();
        queue.clear();
    }

    @Test
    public void physicalSlotsAndLogicalBudgetGrowIndependentlyAndReusePeak() {
        VfxRenderState state = new VfxRenderState(4096);
        FrameRenderQueue queue = new FrameRenderQueue(4096);
        VfxFrameCapacity.reserve(state, queue);
        state.admission.configure(null, null, null, 3);
        RenderStats stats = new RenderStats();
        RenderCompositionList list = new DrawList(4).composition();
        float[] data = corners();
        int peakGrowth = -1;
        for (int n : new int[]{1, 1023, 1024, 1025, 4095, 4096, 4097, 16384, 16385, 1, 16385}) {
            state.clearFrame();
            queue.clear();
            list.clear();
            state.admission.rejectDrawing(false);
            for (int i = 0; i < n; i++) {
                data[17] = i == 0 ? .75f : .25f;
                VfxAdmission.Priority priority = i == 1 ? VfxAdmission.Priority.PARTICLE
                        : i == 2 ? VfxAdmission.Priority.EXPLICIT : VfxAdmission.Priority.AUTOMATIC;
                if (i == 1) {
                    assertTrue(state.admission.acceptParticle(7, 0, 0, 0, 0, 0, 1, 1, 1, 1, 0));
                }
                assertEquals(i, emit(state, data, i, priority));
            }
            assertEquals(Math.min(3, n), state.admission.append(state, list, stats));
            assertEquals(n + 1, stats.vfxProposed);
            assertEquals(1, stats.vfxRejectedCamera);
            assertEquals(Math.max(0, n - 3), stats.vfxOverflow);
            assertEquals(1, SortKey64.rankOfLocal(state.sortKey[0]));
            if (n > 2) {
                assertEquals(2, SortKey64.rankOfLocal(state.sortKey[1]));
                assertEquals(2, SortKey64.rankOfLocal(state.sortKey[2]));
            }
            queue.snapshotVfxUvs(state);
            queue.addVfxRange(state, 0, n, 0, 0);
            assertEquals(.75f, queue.drawColor(0, 3), 0);
            for (int i = 0; i < n; i++) {
                assertEquals(i, state.sourceEmitter[i]);
                assertEquals(i, queue.x1[i], 0);
                assertEquals(.375f, queue.drawU(i, 2), 0);
            }
            if (n == 16385 && peakGrowth == -1) {
                peakGrowth = state.getGrowthCount() + queue.getGrowthCount();
            }
            if (peakGrowth >= 0) {
                assertEquals(peakGrowth, state.getGrowthCount() + queue.getGrowthCount());
            }
        }
    }
}
