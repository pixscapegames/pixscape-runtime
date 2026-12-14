package games.pixscape.runtime.service;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.AtlasRegion;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.TextureAtlasData;
import com.badlogic.gdx.utils.IntIntMap;
import games.pixscape.runtime.render.InternalTextures;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A real descriptor with identical UVs across pages, a trimmed rotation and a name collision. */
public class AtlasRegionReferenceTest {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void frameSelectionPreservesPageIdentityAndPacking() throws Exception {
        FileHandle file = new FileHandle(folder.newFile("reference.atlas"));
        file.writeString("left.png\nsize:16,16\n"
                + "walk__a7\nbounds:0,0,8,8\nindex:1\n"
                + "tiny__a1\nbounds:15,15,1,1\n"
                + "tile__a2\nbounds:0,8,8,8\n"
                + "dir/tile.png__a4\nbounds:8,8,2,3\nrotate:90\noffsets:1,2,6,7\n\n"
                + "right.png\nsize:16,16\nwalk__a7\nbounds:0,0,8,8\nindex:0\n"
                + "spark__a3\nbounds:8,0,4,4\nindex:0\n"
                + "spark__a3\nbounds:12,0,4,4\nindex:1\n", false);
        TextureAtlasData data = new TextureAtlasData(file, file.parent(), false);
        AtlasRuntimeServiceTextureArrayMappingTest.loadNatives();
        AtlasRuntimeServiceTextureArrayMappingTest fixture = new AtlasRuntimeServiceTextureArrayMappingTest();
        fixture.installGl();
        AtlasRuntimeService service = new AtlasRuntimeService();
        try {
            for (TextureAtlasData.Page page : data.getPages()) {
                Pixmap pixels = new Pixmap(16, 16, Pixmap.Format.RGBA8888);
                try {
                    page.texture = new Texture(pixels);
                } finally {
                    pixels.dispose();
                }
            }
            Texture left = data.getPages().first().texture;
            Texture right = data.getPages().peek().texture;
            TextureAtlas atlas = new TextureAtlas(data);
            service.loadBorrowed("scene", atlas);
            AtlasAssetBinding walk = service.resolveBinding(7, "scene");
            Assert.assertSame(walk, service.resolveBindingByName(" WALK ", "scene"));
            Assert.assertEquals(2, walk.regionCount());
            Assert.assertSame(right, walk.regionAt(0).getTexture());
            Assert.assertSame(left, walk.regionAt(1).getTexture());
            for (int i = 0; i < walk.regionCount(); i++) {
                AtlasRegion frame = walk.regionAt(i);
                Assert.assertEquals(i, frame.index);
                Assert.assertArrayEquals(new float[]{0, 0, .5f, .5f}, uv(frame), 0);
            }
            IntIntMap layers = AtlasRuntimeService.buildHandleToLayer(AtlasRuntimeService.getPageTextures(atlas));
            Assert.assertEquals(0, layers.get(InternalTextures.whiteHandle(), -1));
            Assert.assertEquals(1, layers.get(TextureRegistry.findHandle(right), -1));
            Assert.assertEquals(2, layers.get(TextureRegistry.findHandle(left), -1));
            AtlasAssetBinding spark = service.resolveBinding(3, "scene");
            Assert.assertSame(spark.regionAt(0).getTexture(), spark.regionAt(1).getTexture());
            Assert.assertEquals(2, service.resolveBindingByName("tile", "scene").assetId());
            Assert.assertNull(service.resolveBinding(99, "scene"));
            Assert.assertNull(service.resolveBindingByName("missing", "scene"));
            AtlasRegion tiny = service.resolveBinding(1, "scene").firstRegion();
            Assert.assertEquals(1, tiny.getRegionWidth());
            Assert.assertEquals(15.25f / 16, tiny.getU(), 0);
            Assert.assertEquals(15.75f / 16, tiny.getU2(), 0);
            AtlasRegion rotated = service.resolveBinding(4, "scene").firstRegion();
            Assert.assertTrue(rotated.rotate);
            Assert.assertEquals(90, rotated.degrees);
            Assert.assertEquals(6, rotated.originalWidth);
            Assert.assertEquals(7, rotated.originalHeight);
            Assert.assertEquals(1, rotated.offsetX, 0);
            Assert.assertEquals(2, rotated.offsetY, 0);
            Assert.assertEquals(3, rotated.getRegionWidth());
            Assert.assertEquals(2, rotated.getRegionHeight());
            AtlasRegion copy = new AtlasRegion(rotated);
            copy.flip(true, true);
            Assert.assertTrue(copy.isFlipX() && copy.isFlipY());
            Assert.assertEquals(rotated.getU(), copy.getU2(), 0);
            Assert.assertEquals(rotated.getV(), copy.getV2(), 0);
            service.unload("scene");
            Assert.assertNull(service.resolveBinding(7, "scene"));
        } finally {
            service.unload("scene");
            for (TextureAtlasData.Page page : data.getPages()) {
                if (page.texture != null) {
                    page.texture.dispose();
                }
            }
            fixture.restoreGl();
        }
    }

    private static float[] uv(AtlasRegion region) {
        return new float[]{region.getU(), region.getV(), region.getU2(), region.getV2()};
    }
}
