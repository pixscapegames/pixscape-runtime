package games.pixscape.runtime.render;

import games.pixscape.runtime.render.batch.performance.RenderStats;
import org.junit.Test;

import static games.pixscape.runtime.render.VfxAdmission.Priority.*;
import static org.junit.Assert.*;

public class VfxAdmissionContractTest {
    private final VfxRenderState vfx = new VfxRenderState(1);
    private final RenderCompositionList out = new DrawList(1).composition();
    private final RenderStats stats = new RenderStats();

    @Test
    public void rejectInvalidResourcesAndReservedPassBeforePublishing() {
        int slot = insert(EXPLICIT, 0);
        for (int handle : new int[]{-1, Integer.MIN_VALUE}) {
            vfx.textureHandle[slot] = handle;
            assertThrows(IllegalArgumentException.class, () -> vfx.admission.append(vfx, out, stats));
        }
        vfx.textureHandle[slot] = 1;
        vfx.sortKey[slot] = SortKey64.packLocalMaterialFirst(3, 0, 1, 0, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> vfx.admission.append(vfx, out, stats));
        assertEquals(0, out.size);
    }

    @Test
    public void acceptsTheFullPositiveHandleDomain() {
        int slot = insert(EXPLICIT, 0);
        for (int handle : new int[]{4095, 4096, 65536, 16777217, Integer.MAX_VALUE}) {
            out.clear();
            vfx.textureHandle[slot] = handle;
            vfx.admission.append(vfx, out, stats);
            assertEquals(1, out.size);
            assertEquals(handle, vfx.textureHandle[slot]);
        }
    }

    private int insert(VfxAdmission.Priority priority, int rank) {
        return vfx.addParticleQuad(1, 0, 1, 0, 0, 0, 0, rank,
                0, 0, 0, 1, 1, 1, 1, 0, 0, 0, 1, 1, 1, (byte) 0, -1, priority);
    }

    @Test
    public void declaredPriorityIsIndependentOfPhysicalSlotEvenAfterRejection() {
        for (VfxAdmission.Priority mode : new VfxAdmission.Priority[]{EXPLICIT, AUTOMATIC}) {
            vfx.clearFrame();
            out.clear();
            vfx.admission.rejectDrawing(false);
            assertEquals(0, insert(mode, 0));
            assertEquals(1, insert(EXPLICIT, 1));
            insert(EXPLICIT, 65537);
            assertEquals(3, vfx.admission.append(vfx, out, stats));
            assertEquals(4, stats.vfxProposed);
            assertEquals(mode == EXPLICIT ? 0 : 1, SortKey64.rankOfComposition(out.compositionKey[0]));
            assertEquals(1, SortKey64.rankOfComposition(out.compositionKey[1]));
            assertEquals(65537, SortKey64.rankOfComposition(out.compositionKey[2]));
        }
    }

    @Test
    public void automaticLimitUsesLogicalProposalsWithoutPreallocatingSlots() {
        for (int i = 0; i < 1048575; i++) {
            vfx.admission.rejectDrawing(false);
        }
        insert(AUTOMATIC, 0);
        vfx.admission.append(vfx, out, stats);
        assertEquals(1048575, SortKey64.rankOfComposition(out.compositionKey[0]));
        assertEquals(1, vfx.getCapacity());
        out.clear();
        insert(AUTOMATIC, 0);
        assertThrows(IllegalArgumentException.class, () -> vfx.admission.append(vfx, out, stats));
        vfx.clearFrame();
        out.clear();
        insert(EXPLICIT, 1048575);
        assertEquals(1, vfx.admission.append(vfx, out, stats));
        assertEquals(1048575, SortKey64.rankOfComposition(out.compositionKey[0]));
    }

    @Test
    public void invalidInsertionsAndGrowthCannotConsumeAPosition() {
        assertThrows(IllegalArgumentException.class, () -> insert(null, 0));
        assertThrows(IllegalArgumentException.class, () -> insert(PARTICLE, 0));
        assertThrows(IllegalArgumentException.class, () -> vfx.ensureCapacity(Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> insert(EXPLICIT, -1));
        assertThrows(IllegalArgumentException.class, () -> insert(EXPLICIT, 1048576));
        assertEquals(0, insert(AUTOMATIC, 0));
        vfx.admission.append(vfx, out, stats);
        assertEquals(1, stats.vfxProposed);
        assertEquals(0, SortKey64.rankOfComposition(out.compositionKey[0]));
    }

    @Test
    public void budgetCountsOnlyEligibleSlotsAndValidatesLateEdits() {
        vfx.admission.configure(null, null, null, 16384);
        for (int i = 0; i < 16390; i++) {
            insert(AUTOMATIC, 0);
        }
        for (int i = 0; i < 4; i++) {
            vfx.textureHandle[i] = 0;
        }
        assertEquals(16384, vfx.admission.append(vfx, out, stats));
        assertEquals(16390, stats.vfxProposed);
        assertEquals(4, stats.vfxRejectedHandle);
        assertEquals(2, stats.vfxOverflow);
        assertEquals(4, out.sourceIndex[0]);
        assertEquals(16387, SortKey64.rankOfComposition(out.compositionKey[16383]));
        vfx.shader[0] = 128;
        assertThrows(IllegalArgumentException.class, () -> vfx.admission.append(vfx, out, stats));
    }
}
