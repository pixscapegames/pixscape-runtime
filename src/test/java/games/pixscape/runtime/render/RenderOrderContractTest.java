package games.pixscape.runtime.render;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.utils.GdxNativesLoader;
import games.pixscape.runtime.system.RenderSortSystem;
import org.junit.Test;

import static org.junit.Assert.*;

public class RenderOrderContractTest {
    @Test
    public void localLayoutsAgreeWithMixedRadixArithmetic() {
        int cases = 0;
        for (int layer : new int[]{0, 1, 3, 4, 7, 8, 255, 256, 511}) {
            for (int z : new int[]{-32768, 32767}) {
                for (int pass = 0; pass <= 3; pass++) {
                    for (int shader : new int[]{0, 127}) {
                        for (int blend : new int[]{0, 15}) {
                            for (int rank : new int[]{0, 1, 16383, 16384, 16385, 65535, 65536, 65537, 1048574, 1048575}) {
                                checkFields(layer, z, pass, shader, blend, rank);
                                cases++;
                            }
                        }
                    }
                }
            }
        }
        assertEquals(2880, cases);
    }

    private static void checkFields(int layer, int z, int pass, int shader, int blend, int rank) {
        long prefix = (z + 32768L) * 4 + pass;
        long material = shader * 16L + blend;
        long expected = pass == 1
                ? (prefix * 1048576 + rank) * 2048 + material
                : (prefix * 2048 + material) * 1048576 + rank;
        long local = pass == 1
                ? SortKey64.packLocalOrdered(pass, shader, blend, layer, z, rank)
                : SortKey64.packLocalMaterialFirst(pass, shader, blend, layer, z, rank);
        assertEquals(expected, local);
        assertEquals(rank, SortKey64.rankOfLocal(local));
        assertEquals(0, local >>> 49);
    }

    @Test
    public void refusesInvalidFieldsAndConflictingLayouts() {
        int[] min = {0, 0, 0, 0, -32768, 0};
        int[] max = {3, 127, 15, 511, 32767, 1048575};
        for (int i = 0; i < min.length; i++) {
            for (int invalid : new int[]{min[i] - 1, max[i] + 1}) {
                int[] f = min.clone();
                f[i] = invalid;
                assertThrows(IllegalArgumentException.class, () ->
                        SortKey64.packLocalMaterialFirst(f[0], f[1], f[2], f[3], f[4], f[5]));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> SortKey64.packLocalOrdered(3, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> SortKey64.packLocalMaterialFirst(1, 0, 0, 0, 0, 0));
        RenderCompositionList list = new DrawList(1).composition();
        assertThrows(IllegalArgumentException.class, () -> list.captureLocal((byte) 1, 0, 512, 0));
        assertThrows(IllegalArgumentException.class, () -> list.captureLocal((byte) 1, 0, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> list.captureLocal((byte) 1, 0, 0, 1L << 49));
        assertThrows(IllegalArgumentException.class, () -> list.captureLocal((byte) 1, 0, 0, -1L));
        assertEquals(0, list.size);
    }

    @Test
    public void layerDominatesLocalWordAndTiesStayStableThroughGrowthAndReuse() {
        GdxNativesLoader.load();
        DrawList list = new DrawList(1);
        RenderCompositionList c = list.composition();
        RenderSortSystem sort = new RenderSortSystem(new DynamicEntityRenderState(16), list);
        World world = new World(new WorldConfigurationBuilder().with(sort).build());
        try {
            for (int i = 0; i < 1024; i++) {
                c.captureLocal((byte) (1 + 2 * (i % 2)), i, 511 - i / 2, i / 2);
            }
            sort.process();
            for (int i = 0; i < 1024; i++) {
                assertEquals(i / 2, SortKey64.layerOfComposition(c.compositionKey[i]));
                assertEquals(511 - i / 2, SortKey64.rankOfComposition(c.compositionKey[i]));
                assertEquals((511 - i / 2) * 2 + i % 2, list.sourceSlot[i]);
                assertEquals(1 + 2 * (i % 2), list.sourceDomain[i]);
            }
            list.clear();
            c.captureLocal((byte) 1, 0, 511, (1L << 49) - 1);
            c.captureLocal((byte) 1, 1, 0, 1L << 32);
            c.captureLocal((byte) 3, 2, 4, 0);
            c.captureLocal((byte) 1, 3, 0, 1L << 31);
            c.captureLocal((byte) 3, 4, 8, 0);
            sort.process();
            int[] expected = {3, 1, 2, 4, 0};
            for (int i = 0; i < expected.length; i++) {
                assertEquals(expected[i], list.sourceSlot[i]);
            }
        } finally {
            world.dispose();
        }
    }

    @Test
    public void detachedLayerSurvivesAChangeToTheOnlyOrderingDifference() {
        RenderCompositionList c = new DrawList(1).composition();
        long k = SortKey64.packLocalForBlend(0, 1, 256, 0, 16384);
        c.captureLocal((byte) 1, 0, 256, k);
        long previous = c.compositionKey[0];
        c.clear();
        c.captureLocal((byte) 1, 0, 255, k);
        assertTrue(previous > c.compositionKey[0]);
        assertEquals(1L << 49, previous - c.compositionKey[0]);
        assertThrows(IllegalArgumentException.class, () -> SortKey64.rankOfLocal(previous));
    }
}
