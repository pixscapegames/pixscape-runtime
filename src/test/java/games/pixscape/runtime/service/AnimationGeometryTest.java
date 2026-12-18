package games.pixscape.runtime.service;

import games.pixscape.runtime.animation.AnimationGeometry;
import games.pixscape.runtime.animation.AnimationReference;
import org.junit.Test;

import static org.junit.Assert.*;

public class AnimationGeometryTest {
    @Test
    public void asymmetricTrimAndReflectedCatalogOffsetsAreAppliedOnce() {
        AnimationReference ref = new AnimationReference(128, 170, 64, 12);
        AnimationGeometry g = new AnimationGeometry();
        AtlasRegionMetadata.Page page = new AtlasRegionMetadata("test", 0, 0, 1, 1, 1, 512, 512).page;
        for (boolean rotated : new boolean[]{true, false}) {
            int w = rotated ? 160 : 300;
            int h = rotated ? 300 : 160;
            for (boolean catalog : new boolean[]{true, false}) {
                int offset = catalog ? 64 : 20;
                AtlasRegionMetadata frame = new AtlasRegionMetadata(page, "a", 0, 0, 0, 0,
                        w, h, 384, 192, offset, 9, rotated, rotated ? 90 : 0,
                        catalog && !rotated ? 1 : 0, catalog && rotated ? 1 : 0,
                        catalog && !rotated ? 0 : 1, catalog && rotated ? 0 : 1, w, h);
                for (boolean flip : new boolean[]{true, false}) {
                    g.resolve(ref, frame, w, h, 160f, 12f, flip);
                    assertEquals(catalog ^ flip ? -96 : -76, g.left * 128, .0001f);
                    assertEquals(9, g.bottom * 170, .0001f);
                    assertEquals(300, g.width * 128, .0001f);
                    assertEquals(160, g.height * 170, .0001f);
                    assertFalse(g.resolve(ref, frame, w, h, 160f, 12f, flip));
                }
            }
        }
    }

    @Test
    public void autoUsesEachFrameCenterAndExplicitZeroIsFixed() {
        AnimationReference ref = new AnimationReference(128, 170, 64, 85);
        AnimationGeometry g = new AnimationGeometry();
        assertFalse(g.resolve(ref, null, 128, 170, null, null, false));
        assertTrue(g.resolve(ref, null, 384, 192, null, null, false));
        assertEquals(-128, g.left * 128, 0);
        assertEquals(-11, g.bottom * 170, .0001f);
        assertTrue(g.resolve(ref, null, 384, 192, 0f, 0f, false));
        assertEquals(64, g.left * 128, 0);
        assertEquals(85, g.bottom * 170, 0);
        assertThrows(IllegalArgumentException.class, () -> g.resolve(ref, null, 0, 170, null, null, false));
        assertThrows(IllegalArgumentException.class, () -> g.resolve(ref, null, 8, 8, 0f, null, false));
    }
}
