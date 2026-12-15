package games.pixscape.runtime.service;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.AtlasRegion;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.TextureAtlasData;
import games.pixscape.runtime.api.AssetRegionRef;
import games.pixscape.runtime.api.AssetsAPI;
import games.pixscape.runtime.engine.PixscapeEngine;
import games.pixscape.runtime.render.SortKey64;
import games.pixscape.runtime.tiled.TileQuadTransforms;
import games.pixscape.runtime.tiled.TiledLayerData;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.lang.reflect.Field;

import static org.junit.Assert.*;

public class NativeCatalogueTest {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Before
    @After
    public void resetFixture() {
        TextureRegistry.clear();
    }

    private TextureAtlasData data(boolean flip) throws Exception {
        FileHandle file = new FileHandle(folder.newFile());
        file.writeString("left.png\nsize:16,16\n"
                + "walk__a7\nbounds:0,0,8,8\nindex:19\n"
                + "tiny__a1\nbounds:15,15,1,1\n"
                + "tile__a2\nbounds:0,8,8,8\n"
                + "dir/tile.png__a4\nbounds:8,8,2,3\nrotate:90\noffsets:1,2,6,7\n"
                + "__pixscape_internal__/__ps_internal_white_px\nbounds:2,2,1,1\n"
                + "internal\nbounds:4,4,1,1\n\n"
                + "right.png\nsize:16,16\nwalk__a7\nbounds:0,0,8,8\nindex:5\n", false);
        return new TextureAtlasData(file, file.parent(), flip);
    }

    @Test
    public void descriptorAloneNeedsNeitherGlNorPngAndDoesNotRetainParserState() throws Exception {
        TextureAtlasData source = data(false);
        assertNull(Gdx.gl);
        assertFalse(source.getPages().first().textureFile.exists());
        AtlasAssetIndex index = AtlasAssetIndex.fromDescriptor("scene", source);
        try {
            source.getPages().first().width = 0;
            source.getRegions().first().name = "changed";
            source.getRegions().clear();
            assertEquals(2, index.pageCount());
            assertEquals(4, index.size());
            assertEquals(2, index.unindexedCount());
            AtlasRegionMetadata white = index.unindexedAt(0);
            assertEquals("__pixscape_internal__/__ps_internal_white_px", white.regionName());
            assertTrue(index.pageHandle(white) > TextureRegistry.WHITE_HANDLE);
            assertEquals(2, white.page.layer());
            assertNull(index.getByName(white.regionName()));
            assertNull(index.getByName("internal"));
            assertNull(index.get(1234));
            assertEquals(2, index.getByName(" dir\\TiLe.png ").assetId());
            assertEquals("tile", index.get(4).name());
            AtlasAssetBinding walk = index.getByName("WALK");
            assertEquals(5, walk.frameAt(0).index);
            assertEquals(19, walk.frameAt(1).index);
            assertEquals(1, walk.frameAt(1).ordinal);
            assertSame(walk.metadata(), walk.frameAt(0));
            assertEquals(1, walk.metadata().page.layer());
            assertEquals("right.png", walk.metadata().page.source);
            assertSame(white.page, walk.frameAt(1).page);
            assertArrayEquals(uv(walk.metadata()), uv(walk.frameAt(1)), 0);
            assertEquals(.953125f, index.get(1).metadata().u1(), 0);
            assertEquals(.984375f, index.get(1).metadata().v2(), 0);
            assertThrows(IllegalArgumentException.class, () -> walk.frameAt(2));
            assertThrows(IllegalStateException.class, () -> walk.regionAt(0));
            assertThrows(IllegalStateException.class, () -> walk.metadata().textureHandle());
            assertNull(TextureRegistry.getByHandle(index.pageHandle(white)));
            for (int i = 0; i < 10000; i++) {
                assertSame(walk.reference(1), index.getByName(" /folder/WALK.png ").reference(1));
                assertSame(walk.frameAt(1), index.get(7).frameAt(1));
                assertNull(index.getByName("unavailable"));
            }
        } finally {
            index.dispose();
        }
    }

    private static float[] uv(AtlasRegionMetadata m) {
        return new float[]{m.u1(), m.v1(), m.u2(), m.v2()};
    }

    @Test
    public void bothInputsAgreeOnEveryFrameAndTileFlagsDoNotMutateTheSnapshot() throws Exception {
        for (boolean flip : new boolean[]{false, true}) {
            TextureAtlasData data = data(flip);
            AtlasAssetIndex nativeIndex = AtlasAssetIndex.fromDescriptor("main", data);
            try {
                for (TextureAtlasData.Page page : data.getPages()) {
                    page.texture = new Image();
                }
                TextureAtlas atlas = new TextureAtlas(data);
                AtlasAssetIndex classic = AtlasAssetIndexBuilder.build("main", atlas);
                for (int id : new int[]{1, 2, 4, 7}) {
                    AtlasAssetBinding binding = classic.get(id);
                    for (int i = 0; i < binding.regionCount(); i++) {
                        AtlasRegionMetadata m = nativeIndex.get(id).frameAt(i);
                        AtlasRegionMetadata c = binding.frameAt(i);
                        assertArrayEquals(uv(m), uv(c), 0);
                        assertEquals(m.index, c.index);
                        assertEquals(m.page.layer(), c.page.layer());
                        assertEquals(m.x, c.x);
                        assertEquals(m.y, c.y);
                        assertEquals(m.originalWidth, c.originalWidth);
                        assertEquals(m.originalHeight, c.originalHeight);
                        assertEquals(m.packedWidth, c.packedWidth);
                        assertEquals(m.packedHeight, c.packedHeight);
                        assertEquals(m.pixelWidth(), c.pixelWidth());
                        assertEquals(m.pixelHeight(), c.pixelHeight());
                        assertEquals(m.offsetX, c.offsetX, 0);
                        assertEquals(m.offsetY, c.offsetY, 0);
                        assertEquals(m.rotate, c.rotate);
                        assertEquals(m.degrees, c.degrees);
                        assertEquals(flip, c.flipY());
                    }
                }
                AtlasAssetBinding binding = classic.get(4);
                AtlasRegionMetadata frame = binding.metadata();
                float[] before = uv(frame);
                for (int mask = 1; mask < 4; mask++) {
                    var copy = new com.badlogic.gdx.graphics.g2d.TextureRegion(binding.firstRegion());
                    copy.flip((mask & 1) != 0, (mask & 2) != 0);
                    assertEquals((mask & 1) != 0, copy.isFlipX());
                    assertEquals(flip ^ ((mask & 2) != 0), copy.isFlipY());
                }
                TiledLayerData map = new TiledLayerData(1, 1, 16, 16, 1);
                for (byte flags = 0; flags < 16; flags++) {
                    TileQuadTransforms.buildSpriteQuad(map, 0, 0, frame.pixelWidth(), frame.pixelHeight(),
                            flags, new float[8]);
                }
                assertArrayEquals(before, uv(frame), 0);
                assertEquals(90, frame.degrees);
                assertEquals(3, frame.packedWidth);
                assertEquals(2, frame.packedHeight);
                classic.dispose();
            } finally {
                nativeIndex.dispose();
            }
        }
    }

    @Test
    public void malformedCandidatesDoNotConsumeSlots() throws Exception {
        TextureAtlasData data = data(false);
        TextureAtlasData.Page page = data.getPages().first();
        page.width = 0;
        assertThrows(IllegalStateException.class, () -> AtlasAssetIndex.fromDescriptor("bad", data));
        page.width = 16;
        data.getRegions().first().left = 16;
        assertThrows(IllegalStateException.class, () -> AtlasAssetIndex.fromDescriptor("bad", data));
        data.getRegions().first().left = 0;
        data.getRegions().first().index = 19;
        assertThrows(IllegalStateException.class, () -> AtlasAssetIndex.fromDescriptor("bad", data));
        assertEquals(2, TextureRegistry.handleOf(new Image()));
    }

    @Test
    public void particleNamesAreExactAndPreserveFirstEncounterSeparatelyFromOrdinalOrder() throws Exception {
        TextureAtlasData parsed = data(false);
        AtlasAssetIndex index = AtlasAssetIndex.fromDescriptor("scene", parsed);
        try {
            assertSame(index.unindexedAt(1), index.image("internal"));
            assertNull(index.image("Internal"));
            assertNull(index.image("walk"));
            AtlasRegionMetadata first = index.image("walk__a7");
            assertEquals(parsed.getRegions().first().index, first.index);
            assertSame(first, index.get(7).frameAt(first.ordinal));
            assertThrows(IllegalStateException.class, first::textureHandle);
        } finally {
            index.dispose();
        }
        assertThrows(IllegalStateException.class, () -> index.image("internal"));
    }

    @Test
    public void pausedAnimationRebindsWithEqualUvsAndReversedLayerOrder() {
        Image a = new Image();
        Image b = new Image();
        TextureAtlas first = atlas(a, b);
        AtlasRuntimeService service = new AtlasRuntimeService();
        service.loadBorrowed("test", first);
        AtlasAssetBinding old = service.resolveBinding(7, "test");
        old.detach();
        first.getRegions().clear();
        TextureRegistry.release(a);
        TextureRegistry.release(b);
        com.artemis.World world = new com.artemis.World(new com.artemis.WorldConfigurationBuilder()
                .with(new games.pixscape.runtime.system.DirtyTrackerSystem(16),
                        new games.pixscape.runtime.system.AnimationSystem(NativeFrameGlCheck.clips(2), service)).build());
        try {
            int id = NativeFrameGlCheck.animated(world);
            var animation = world.getMapper(games.pixscape.runtime.component.AnimationComponent.class).get(id);
            var material = world.getMapper(games.pixscape.runtime.component.RenderMaterialComponent.class).get(id);
            world.setDelta(.125f);
            world.process();
            assertEquals(1, animation.frame);
            assertEquals(old.frameAt(1).textureHandle(), material.textureHandle);
            animation.playing = false;
            TextureAtlas next = atlas(b, a);
            next.getRegions().reverse();
            service.loadBorrowed("test", next);
            AtlasAssetBinding replacement = service.resolveBinding(7, "test");
            replacement.detach();
            next.getRegions().clear();
            TextureRegistry.release(a);
            TextureRegistry.release(b);
            world.process();
            assertThrows(IllegalStateException.class, old.frameAt(1)::textureHandle);
            assertEquals(.125, animation.stateTime, 0d);
            assertEquals(1, animation.frame);
            assertEquals(1, replacement.frameAt(1).page.layer());
            assertEquals(replacement.frameAt(1).textureHandle(), material.textureHandle);
            animation.playing = true;
            animation.loop = false;
            animation.currentClip = "reverse";
            world.setDelta(1f);
            world.process();
            assertEquals(0, animation.frame);
        } finally {
            world.dispose();
            service.unloadAll();
        }
    }

    private static final class Image extends Texture {
        @Override
        public int getWidth() {
            return 16;
        }

        @Override
        public int getHeight() {
            return 16;
        }

        @Override
        public void setWrap(TextureWrap u, TextureWrap v) {
        }

        @Override
        public void setFilter(TextureFilter min, TextureFilter mag) {
        }
    }

    private static TextureAtlas atlas(Texture... textures) {
        TextureAtlas atlas = new TextureAtlas();
        int i = 0;
        for (Texture texture : textures) {
            AtlasRegion frame = new AtlasRegion(texture, 0, 0, 16, 16);
            frame.name = "walk__a7";
            frame.index = 3 + 2 * i++;
            atlas.getRegions().add(frame);
        }
        return atlas;
    }

    private static AssetsAPI api(AtlasRuntimeService service) throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        Field field = PixscapeEngine.class.getDeclaredField("atlasRuntimeService");
        field.setAccessible(true);
        field.set(engine, service);
        return engine.api().assets();
    }

    @Test
    public void sharedTexturesDoNotSharePublicationValidityOrAliasRetiredViews() throws Exception {
        AtlasRuntimeService a = new AtlasRuntimeService(), b = new AtlasRuntimeService();
        Image left = new Image(), right = new Image();
        assertEquals(left.getTextureObjectHandle(), right.getTextureObjectHandle());
        TextureAtlas shared = atlas(left, right);
        a.loadBorrowed("main", shared);
        b.loadBorrowed("main", shared);
        AssetsAPI api = api(a);
        AssetRegionRef first = api.region(7);
        AssetRegionRef second = api.region(7, 1);
        assertSame(first, api.region("walk"));
        assertSame(second, api.region(7, 1));
        assertEquals(2, second.frameCount());
        assertEquals(5, second.declaredIndex());
        assertEquals(1, second.frameIndex());
        assertSame(right, a.resolveBinding(7, "main").regionAt(second.frameIndex()).getTexture());
        assertThrows(IllegalArgumentException.class, () -> api.region(7, -1));
        assertThrows(IllegalArgumentException.class, () -> api.region(7, 2));
        AtlasRegionMetadata old = a.resolveCached(7, "main");
        assertFalse(b.isCurrent("main", old));
        assertEquals(old.textureHandle(), b.resolveCached(7, "main").textureHandle());
        a.loadBorrowed("other", shared);
        assertFalse(a.isCurrent("other", old));
        TextureAtlas invalid = atlas(new Image());
        invalid.getRegions().first().name = "bad__a0";
        assertThrows(IllegalStateException.class, () -> a.loadBorrowed("main", invalid));
        assertSame(first, api.region(7));
        assertTrue(first.isCurrent());
        TextureAtlas reordered = atlas(left, right);
        reordered.getRegions().reverse();
        a.loadBorrowed("main", reordered);
        assertEquals(2, a.resolveCached(7, "main").page.layer());
        assertFalse(first.isCurrent());
        assertEquals(16, second.width(), 0);
        assertFalse(second.isCurrent());
        assertThrows(IllegalArgumentException.class, () -> AtlasAssetBinding.resolveFrame(a, "main", second));
        assertThrows(IllegalStateException.class, old::textureHandle);
        assertThrows(IllegalStateException.class, old.page::layer);
        assertTrue(b.resolveCached(7, "main").isCurrent());
        assertNull(a.bundle("main"));
        a.unloadAll();
        assertTrue(api(b).region(7).isCurrent());
        b.unloadAll();
    }

    @Test
    public void unloadAllRetiresBothCataloguesButDisposesOnlyTransferredAtlases() {
        class Tracked extends TextureAtlas {
            int disposals;

            Tracked() {
                getRegions().add(atlas(new Image()).getRegions().first());
            }

            @Override
            public void dispose() {
                disposals++;
            }
        }
        AtlasRuntimeService owner = new AtlasRuntimeService();
        Tracked transferred = new Tracked(), external = new Tracked();
        owner.publishOwnedAtlas("owned", transferred);
        owner.loadBorrowed("host", external);
        AssetRegionRef first = owner.resolveBinding(7, "owned").reference(0);
        AssetRegionRef second = owner.resolveBinding(7, "host").reference(0);
        owner.unloadAll();
        owner.unloadAll();
        assertFalse(first.isCurrent());
        assertFalse(second.isCurrent());
        assertEquals(1, transferred.disposals);
        assertEquals(0, external.disposals);
        assertNull(owner.getAtlas("host"));
        assertNull(owner.getAtlas("owned"));
    }

    private static TextureAtlasData pages(int count) {
        TextureAtlasData data = new TextureAtlasData();
        for (int i = 0; i < count; i++) {
            TextureAtlasData.Page page = new TextureAtlasData.Page();
            page.name = i + ".png";
            page.width = page.height = 16;
            data.getPages().add(page);
            TextureAtlasData.Region r = new TextureAtlasData.Region();
            r.page = page;
            r.name = "item__a" + (i + 1);
            r.width = r.height = r.originalWidth = r.originalHeight = 16;
            data.getRegions().add(r);
        }
        return data;
    }

    @Test
    public void repeatedRetirementReusesOnlyLogicalSlotsAndRejectsOldTokens() {
        TextureAtlasData data = pages(1);
        Image standalone = new Image();
        int pinned = TextureRegistry.handleOf(standalone);
        AtlasAssetIndex active = AtlasAssetIndex.fromDescriptor("scene", data);
        AtlasRegionMetadata live = active.get(1).metadata();
        int held = active.pageHandle(live);
        AtlasRegionMetadata old = null;
        int previous = 0;
        try {
            for (int i = 0; i < 5000; i++) {
                AtlasAssetIndex candidate = AtlasAssetIndex.fromDescriptor("scene", data);
                try {
                    int handle = candidate.pageHandle(candidate.get(1).metadata());
                    assertNotEquals(pinned, handle);
                    assertNotEquals(held, handle);
                    if (old != null) {
                        assertEquals(previous, handle);
                        assertFalse(old.isCurrent());
                        assertFalse(candidate.owns(old));
                    }
                    previous = handle;
                    old = candidate.get(1).metadata();
                } finally {
                    candidate.dispose();
                    candidate.dispose();
                }
            }
            assertEquals(held, active.pageHandle(live));
            AtlasRegionMetadata stale = old;
            assertThrows(IllegalStateException.class, () -> active.pageHandle(stale));
            assertSame(standalone, TextureRegistry.getByHandle(pinned));
        } finally {
            active.dispose();
        }
    }

    @Test
    public void realCapacityFailureIsAtomicForBothInputs() {
        AtlasRuntimeService service = new AtlasRuntimeService();
        Image original = new Image(), next = new Image();
        service.loadBorrowed("scene", atlas(original));
        AtlasRegionMetadata current = service.resolveCached(7, "scene");
        int revision = service.publicationRevision("scene");
        int remaining = SortKey64.MAX_TEXTURE_HANDLE - 2;
        AtlasAssetIndex full = AtlasAssetIndex.fromDescriptor("full", pages(remaining));
        try {
            boolean[] used = new boolean[4096];
            used[current.textureHandle()] = true;
            for (int id = 1; id <= remaining; id++) {
                int handle = full.pageHandle(full.get(id).metadata());
                assertTrue(handle >= 2 && handle <= 4095);
                assertFalse(used[handle]);
                used[handle] = true;
            }
            assertThrows(IllegalStateException.class, () -> AtlasAssetIndex.fromDescriptor("overflow", pages(1)));
            assertThrows(IllegalStateException.class, () -> service.loadBorrowed("scene", atlas(next)));
            assertThrows(IllegalArgumentException.class, () -> TextureRegistry.reserveHandle(2, next));
            assertEquals(0, TextureRegistry.findHandle(next));
            assertTrue(service.isCurrent("scene", current));
            assertEquals(revision, service.publicationRevision("scene"));
            assertSame(original, TextureRegistry.getByHandle(current.textureHandle()));
        } finally {
            full.dispose();
        }
        service.loadBorrowed("scene", atlas(next));
        assertFalse(current.isCurrent());
        service.unloadAll();
    }
}
