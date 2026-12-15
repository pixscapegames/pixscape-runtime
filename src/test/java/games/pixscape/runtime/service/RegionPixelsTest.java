package games.pixscape.runtime.service;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.TextureAtlasData;
import com.badlogic.gdx.utils.GdxNativesLoader;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class RegionPixelsTest {
    private static final int A = 0x12345600, B = 0x743abc01, C = 0x31a05e7f;
    private static final int D = 0x638d41fe, E = 0xe02299ff, F = 0x113355ff;
    private static final int EDGE = 0xffff00ff;

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();
    private FileHandle atlas;
    private AtlasAssetIndex index;

    @Before
    public void prepare() throws Exception {
        GdxNativesLoader.load();
        atlas = new FileHandle(folder.newFile());
        atlas.writeString("sub/grid.png\nsize:5,4\n"
                + "turn__a1\nbounds:1,1,2,3\nrotate:90\noffsets:1,2,6,7\n"
                + "turn__a2\nbounds:1,1,2,3\nrotate:true\n"
                + "row__a3\nbounds:1,1,3,2\noffsets:2,1,6,7\n"
                + "last__a4\nbounds:4,3,1,1\n"
                + "strip__a5\nbounds:0,0,1,4\n"
                + "page__a6\nbounds:0,0,5,4\n"
                + "plain__a7\nbounds:1,1,3,2\n", false);
        Pixmap page = new Pixmap(5, 4, Pixmap.Format.RGBA8888);
        try {
            page.setBlending(Pixmap.Blending.None);
            page.setColor(EDGE);
            page.fill();
            page.drawPixel(1, 1, B);
            page.drawPixel(2, 1, D);
            page.drawPixel(3, 1, F);
            page.drawPixel(1, 2, A);
            page.drawPixel(2, 2, C);
            page.drawPixel(3, 2, E);
            page.drawPixel(4, 3, F);
            page.drawPixel(0, 0, C);
            PixmapIO.writePNG(atlas.sibling("sub/grid.png"), page);
        } finally {
            page.dispose();
        }
        index = catalogue(false);
    }

    private AtlasAssetIndex catalogue(boolean flip) {
        return AtlasAssetIndex.fromDescriptor("scene", new TextureAtlasData(atlas, atlas.parent(), flip));
    }

    @After
    public void release() {
        if (index != null) {
            index.dispose();
        }
    }

    private Pixmap copy(int id) {
        return RegionPixels.extract("scene", index.get(id).metadata());
    }

    private void check(int id, int width, int height, int left, int top, int stride, int... pixels) {
        Pixmap p = copy(id);
        try {
            assertEquals(Pixmap.Format.RGBA8888, p.getFormat());
            assertEquals(width, p.getWidth());
            assertEquals(height, p.getHeight());
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int u = x - left;
                    int v = y - top;
                    int expected = u >= 0 && u < stride && v >= 0 && v < pixels.length / stride
                            ? pixels[v * stride + u] : 0;
                    assertEquals(id + " at " + x + "," + y, expected, p.getPixel(x, y));
                }
            }
        } finally {
            p.dispose();
        }
    }

    @Test
    public void readsDescriptorWithoutTexturesOrRoundedUvs() {
        assertThrows(IllegalStateException.class, () -> index.get(1).reference(0).region());
        check(1, 6, 7, 1, 2, 2, A, B, C, D, E, F);
        check(2, 2, 3, 0, 0, 2, A, B, C, D, E, F);
        check(3, 6, 7, 2, 4, 3, B, D, F, A, C, E);
        check(4, 1, 1, 0, 0, 1, F);
        check(5, 1, 4, 0, 0, 1, C, EDGE, EDGE, EDGE);
        check(7, 3, 2, 0, 0, 3, B, D, F, A, C, E);
        index.dispose();
        index = catalogue(true);
        check(3, 6, 7, 2, 1, 3, A, C, E, B, D, F);
        check(2, 2, 3, 0, 0, 2, B, A, D, C, F, E);
    }

    @Test
    public void wholePageIsIndependentEvenAfterRetirement() {
        AtlasRegionMetadata old = index.get(6).metadata();
        Pixmap second = copy(6);
        try {
            Pixmap first = copy(6);
            try {
                assertNotSame(first, second);
                first.drawPixel(0, 0, F);
                assertEquals(F, first.getPixel(0, 0));
            } finally {
                first.dispose();
            }
            check(6, 5, 4, 0, 0, 5, C, EDGE, EDGE, EDGE, EDGE,
                    EDGE, B, D, F, EDGE, EDGE, A, C, E, EDGE, EDGE, EDGE, EDGE, EDGE, F);
            index.dispose();
            assertNull(old.page.file);
            assertThrows(IllegalStateException.class, () -> RegionPixels.extract("scene", old));
            assertEquals(C, second.getPixel(0, 0));
        } finally {
            second.dispose();
        }
    }

    @Test
    public void rejectsMalformedGeometryBeforeReadingThePage() {
        var f = index.get(1).metadata();
        f.page.file = new FileHandle("unreachable") {
            @Override
            public byte[] readBytes() {
                throw new AssertionError("Unexpected read");
            }
        };
        invalid(f, -1, 0, 6, 7, 0, 0, 90);
        invalid(f, 3, 0, 6, 7, 0, 0, 90);
        invalid(f, 0, Integer.MAX_VALUE, 6, 7, 0, 0, 90);
        invalid(f, 0, 0, 0, 7, 0, 0, 90);
        invalid(f, 0, 0, 65536, 65536, 0, 0, 90);
        invalid(f, 0, 0, 6, 7, .5f, 0, 90);
        invalid(f, 0, 0, 6, 7, 0, Float.NaN, 90);
        invalid(f, 0, 0, 6, 7, 5, 1, 90);
        invalid(f, 0, 0, 6, 7, 0, -1, 90);
        invalid(f, 0, 0, 6, 7, 0, 0, 270);
    }

    private void invalid(AtlasRegionMetadata f, int x, int y, int width, int height,
                         float left, float bottom, int degrees) {
        var bad = new AtlasRegionMetadata(f.page, "turn__a1", 0, -1, x, y, 3, 2, width, height,
                left, bottom, true, degrees, 0, 0, 1, 1, 3, 2);
        var failure = assertThrows(IllegalStateException.class, () -> RegionPixels.extract("scene", bad));
        assertTrue(failure.getCause().getMessage().contains("Invalid packing"));
    }

    @Test
    public void failureAfterAllocationReleasesOnlyTheOwnedDestination() {
        Pixmap broken = new Pixmap(5, 4, Pixmap.Format.RGBA8888) {
            @Override
            public int getPixel(int x, int y) {
                throw new IllegalStateException("Injected read failure");
            }
        };
        try {
            var out = new Pixmap(6, 7, Pixmap.Format.RGBA8888);
            assertThrows(IllegalStateException.class, () -> RegionPixels.restore(index.get(1).metadata(), broken, out));
            assertTrue(out.isDisposed());
            assertFalse(broken.isDisposed());
        } finally {
            broken.dispose();
        }
        check(1, 6, 7, 1, 2, 2, A, B, C, D, E, F);
    }

    @Test
    public void sourceFailuresAreContextualAndRecoverable() {
        var page = index.get(1).metadata().page;
        var file = page.file;
        page.file = null;
        assertThrows(UnsupportedOperationException.class, () -> copy(1));
        page.file = file;
        byte[] bytes = file.readBytes();
        file.delete();
        failure();
        file.writeBytes(new byte[8], false);
        failure();
        Pixmap changed = new Pixmap(2, 2, Pixmap.Format.RGBA8888);
        try {
            PixmapIO.writePNG(file, changed);
        } finally {
            changed.dispose();
        }
        failure();
        file.writeBytes(bytes, false);
        check(1, 6, 7, 1, 2, 2, A, B, C, D, E, F);
    }

    private void failure() {
        var ex = assertThrows(IllegalStateException.class, () -> copy(1));
        assertNotNull(ex.getCause());
        assertTrue(ex.getMessage().contains("turn__a1, ordinal 0, atlas scene, page sub/grid.png"));
    }
}
