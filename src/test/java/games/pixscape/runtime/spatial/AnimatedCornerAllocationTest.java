package games.pixscape.runtime.spatial;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.utils.GdxNativesLoader;
import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.loading.SceneLoadingInvocationStrategy;
import games.pixscape.runtime.component.EntityIndexComponent;
import games.pixscape.runtime.component.TiledLayerComponent;
import games.pixscape.runtime.component.spatial.SpatialBlocksComponent;
import games.pixscape.runtime.render.DynamicEntityRenderState;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.LayerStateSOA;
import games.pixscape.runtime.render.TileCornerSplit;
import games.pixscape.runtime.render.TiledRenderState;
import games.pixscape.runtime.service.AtlasAssetBinding;
import games.pixscape.runtime.service.AtlasBindingTestFactory;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.NormalMapBinding;
import games.pixscape.runtime.tiled.animation.TileAnimationPlayback;
import games.pixscape.runtime.system.LightingGeometrySystem;
import games.pixscape.runtime.system.RenderTiledSyncSystem;
import games.pixscape.runtime.system.TiledAnimationSystem;
import games.pixscape.runtime.tiled.TileChunk;
import games.pixscape.runtime.tiled.animation.TileAnimationDef;
import games.pixscape.runtime.tiled.animation.TileAnimationDefData;
import games.pixscape.runtime.tiled.animation.TileAnimationLookup;
import games.pixscape.runtime.tiled.profile.RuntimeTilesetAnchor;
import games.pixscape.runtime.tiled.profile.RuntimeTilesetProfile;
import games.pixscape.runtime.tiled.profile.RuntimeTilesetProfiles;
import org.junit.Assert;
import org.junit.Test;

public class AnimatedCornerAllocationTest {
    @Test
    public void animatedUVsWithoutLighting() {
        check(false, false, false);
    }

    @Test
    public void animatedUVsWithLighting() {
        check(true, false, false);
    }

    @Test
    public void animatedReceiverGeometry() {
        check(true, true, false);
    }

    @Test
    public void animatedShadowCaster() {
        check(true, true, true);
    }

    @Test
    public void preparedBeforeCameraEntry() {
        check(true, true, true, true);
    }

    private static final class Atlas extends AtlasRuntimeService {
        final AtlasAssetBinding first = AtlasBindingTestFactory.single(1, "a", 0, 0, .5f, .5f, 4, 160, 220);
        AtlasAssetBinding second;
        final AtlasAssetBinding wideImage = AtlasBindingTestFactory.single(3, "c", 0, 0, 1, 1, 4, 640, 220);
        final NormalMapBinding normal = AtlasBindingTestFactory.normal(first);
        final NormalMapBinding alternate = AtlasBindingTestFactory.normal(wideImage);

        @Override
        public NormalMapBinding resolveNormal(int id, String tag) {
            return id == 1 ? normal : alternate;
        }

        @Override
        public AtlasAssetBinding resolveBinding(int id, String tag) {
            return id == 1 ? first : id == 2 ? second : wideImage;
        }
    }

    private static void assertPreparedReceivers(TiledRenderState state, int entity) {
        try {
            var geometry = state.lightingMaps.get(entity);
            var variants = geometry.getClass().getDeclaredField("receiverVariants");
            variants.setAccessible(true);
            var cells = (com.badlogic.gdx.utils.LongMap<?>) variants.get(geometry);
            Assert.assertEquals(3, cells.size);
            for (Object images : cells.values()) {
                Assert.assertEquals(3, ((com.badlogic.gdx.utils.ObjectMap<?, ?>) images).size);
            }
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    // Inspect the cached entries directly. Iterating the map here would overwrite the evidence.
    private static void assertNoRetiredCorner(RenderTiledSyncSystem sync) {
        try {
            var caches = RenderTiledSyncSystem.class.getDeclaredField("animatedCorners");
            caches.setAccessible(true);
            var map = (com.badlogic.gdx.utils.IntMap<?>) caches.get(sync);
            for (String name : new String[]{"entries1", "entries2"}) {
                var field = map.getClass().getDeclaredField(name);
                field.setAccessible(true);
                Object iterator = field.get(map);
                if (iterator != null) {
                    var current = iterator.getClass().getDeclaredField("entry");
                    current.setAccessible(true);
                    var entry = (com.badlogic.gdx.utils.IntMap.Entry<?>) current.get(iterator);
                    if (entry.value != null) {
                        Assert.assertSame("Retired CornerFrames in " + name, map.get(entry.key), entry.value);
                    }
                }
            }
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    public void removingOneOwnerPreservesOtherVariantsAndReleasesLastOwner() throws Exception {
        var sync = new RenderTiledSyncSystem(null, new TiledRenderState(), null, 0);
        var type = RenderTiledSyncSystem.class;
        var owner = type.getDeclaredField("currentMapEntity");
        var frames = type.getDeclaredMethod("cornerFrames", int.class, int.class);
        var discard = type.getDeclaredMethod("discardAnimations", int.class);
        var caches = type.getDeclaredField("animatedCorners");
        owner.setAccessible(true);
        frames.setAccessible(true);
        discard.setAccessible(true);
        caches.setAccessible(true);
        var map = (com.badlogic.gdx.utils.IntMap<?>) caches.get(sync);
        for (int pass = 0; pass < 3; pass++) {
            owner.setInt(sync, 5);
            Object keep = frames.invoke(sync, 0, 2);
            owner.setInt(sync, 6);
            for (int key = 1; key <= 25; key++) {
                frames.invoke(sync, key, 2);
            }
            discard.invoke(sync, 6);
            assertNoRetiredCorner(sync);
            Assert.assertEquals(1, map.size);
            Assert.assertSame(keep, map.get(0));
            discard.invoke(sync, 5);
            assertNoRetiredCorner(sync);
            Assert.assertEquals(0, map.size);
        }
    }

    private static Object[] preparedSlots(RenderTiledSyncSystem sync, int ref) {
        try {
            var caches = RenderTiledSyncSystem.class.getDeclaredField("animatedCorners");
            caches.setAccessible(true);
            Object cache = ((com.badlogic.gdx.utils.IntMap<?>) caches.get(sync)).get(ref);
            var slots = cache.getClass().getDeclaredField("slots");
            slots.setAccessible(true);
            return (Object[]) slots.get(cache);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private void check(boolean lit, boolean resize, boolean shadows) {
        check(lit, resize, shadows, false);
    }

    private void check(boolean lit, boolean resize, boolean shadows, boolean cold) {
        GdxNativesLoader.load();
        try (SpatialCornerFixture f = new SpatialCornerFixture(2)) {
            OrthographicCamera camera = new OrthographicCamera(512, 512);
            camera.position.set(f.vx, f.vy, 0);
            camera.update();
            Atlas atlas = new Atlas();
            atlas.second = AtlasBindingTestFactory.single(2, "b", .5f, .5f, 1, 1, 4, resize ? 180 : 160, 220);
            RuntimeTilesetProfile profile = new RuntimeTilesetProfile();
            profile.tilesetId = 1;
            profile.referenceCellWidth = 200;
            profile.referenceCellHeight = 100;
            profile.anchor = RuntimeTilesetAnchor.BOTTOM_CENTER;
            profile.projection = f.map.projection;
            profile.tileAssetIds = new int[]{1, 2, 3};
            RuntimeTilesetProfiles profiles = RuntimeTilesetProfiles.empty();
            profiles.add(profile);
            TileAnimationDefData data = new TileAnimationDefData();
            data.id = 1;
            data.frameAssetIds = new int[]{1, 2};
            data.frameDurationsMs = new int[]{16, 16};
            if (cold) {
                data.frameAssetIds = new int[]{1, 2, 3};
                data.frameDurationsMs = new int[]{16, 16, 16};
                f.map.setTile(5, 4, 1);
                f.map.setTile(6, 4, 1);
            }
            TileAnimationDef def = new TileAnimationDef(data);
            TileAnimationLookup lookup = id -> id == 1 ? def : null;
            TileChunk chunk = f.map.getChunk(1, 1);
            chunk.setAnimationState(0, TileAnimationPlayback.PLAYING, 0, 0);
            TiledRenderState state = f.tiled;
            state.lightingEnabled = lit;
            FrameRenderQueue queue = new FrameRenderQueue(lit);
            TiledAnimationSystem animation = new TiledAnimationSystem(lookup);
            RenderTiledSyncSystem sync = new RenderTiledSyncSystem(camera, state, atlas, 1, lookup, profiles,
                    new SpatialLayerRuntimeRegistry());
            World world = new World(new WorldConfigurationBuilder().register(new SceneLoadingInvocationStrategy()).with(animation, sync,
                    new LightingGeometrySystem(new DynamicEntityRenderState(1), state, queue, new LayerStateSOA(1))).build());
            try {
                int id = world.create();
                world.getMapper(EntityIndexComponent.class).create(id).layerIndex = 0;
                TiledLayerComponent layer = world.getMapper(TiledLayerComponent.class).create(id);
                layer.atlasTag = "main";
                layer.spatialEnabled = true;
                layer.data = f.map;
                layer.data.spatialEnabled = true;
                SpatialBlocksComponent blocks = world.getMapper(SpatialBlocksComponent.class).create(id);
                blocks.blocks.addAll(f.blocks.blocks);
                for (SpatialBlockData wall : blocks.blocks) {
                    wall.shadowCaster = shadows;
                }
                if (cold) {
                    SpatialBlockData straight = new SpatialBlockData();
                    straight.id = 3;
                    straight.structureId = 2;
                    straight.x = 5.25f;
                    straight.y = 4.5f;
                    straight.width = .5f;
                    straight.depth = .002f;
                    straight.height = 80;
                    straight.beginAuthoredLinkedTileRefs();
                    straight.addLinkedTileRef(5, 4, 1);
                    blocks.blocks.add(straight);
                    for (int local = 0; local < 3; local++) {
                        chunk.setAnimationState(local, TileAnimationPlayback.PAUSED, 0, 3);
                    }
                    camera.position.x += 5000;
                    camera.update();
                    ((SceneLoadingInvocationStrategy) world.getInvocationStrategy()).synchronizeEntitySubscriptions();
                    sync.prepareRuntimeAvailability();
                    LightingGeometrySystem geometry = world.getSystem(LightingGeometrySystem.class);
                    geometry.prepareRuntimeAvailability();
                    int ref = f.map.tiledRenderRefForTile(4, 4);
                    int revision = state.lightingRevision;
                    TileCornerSplit initial = state.cornerSplits.get(ref);
                    Assert.assertNotNull(initial);
                    Assert.assertEquals(0, chunk.getAnimFrameIndex(0));
                    Assert.assertEquals(revision, queue.lighting.staticCasterRevision);
                    Assert.assertEquals(0, queue.lighting.staticCasterCount);
                    Assert.assertSame(atlas.normal, initial.front.receiver.normalMap);
                    Assert.assertEquals(3, chunk.getAnimFrameElapsedMs(0));
                    assertPreparedReceivers(state, id);
                    Object[] entries = preparedSlots(sync, ref);
                    Assert.assertNotNull(entries[1]);
                    Assert.assertNotNull(entries[2]);
                    Object other = entries[1], unsplit = entries[2];
                    int compiled = sync.persistentChunkCompilationCount();
                    world.setDelta(.016f);
                    world.process();
                    Assert.assertSame(initial, state.cornerSplits.get(ref));
                    camera.position.x = f.vx;
                    camera.update();
                    world.process();
                    Assert.assertSame(initial, state.cornerSplits.get(ref));
                    Assert.assertEquals(compiled, sync.persistentChunkCompilationCount());
                    for (int local = 0; local < 3; local++) {
                        chunk.setAnimationState(local, TileAnimationPlayback.PLAYING, 0, 3);
                    }
                    world.process();
                    Assert.assertSame(other, entries[1]);
                    Assert.assertNotSame(initial, state.cornerSplits.get(ref));
                    Assert.assertSame(atlas.alternate, state.cornerSplits.get(ref).front.receiver.normalMap);
                    Assert.assertEquals(.5f, state.v1[ref], 0f);
                    for (int i = 1; i < 3; i++) {
                        Assert.assertSame(atlas.alternate, state.lightingSurfaces.get(ref + i).normalMap);
                    }
                    Assert.assertEquals(2, queue.lighting.casters.size);
                    world.process();
                    Assert.assertNull(state.cornerSplits.get(ref));
                    Assert.assertSame(unsplit, entries[2]);
                    Assert.assertEquals(revision, state.lightingRevision);
                    world.process();
                    Assert.assertSame(initial, state.cornerSplits.get(ref));
                    Assert.assertEquals(revision, state.lightingRevision);
                    Assert.assertSame(atlas.normal, initial.back.receiver.normalMap);
                    sync.invalidateLighting();
                    sync.prepareRuntimeAvailability();
                    assertNoRetiredCorner(sync);
                    geometry.prepareRuntimeAvailability();
                    Assert.assertNotSame(initial, state.cornerSplits.get(ref));
                    Assert.assertEquals(state.lightingRevision, queue.lighting.staticCasterRevision);
                    assertPreparedReceivers(state, id);
                    Object[] replacement = preparedSlots(sync, ref);
                    Assert.assertNotSame(entries, replacement);
                    Object next = replacement[1];
                    world.process();
                    Assert.assertSame(next, replacement[1]);
                    world.delete(id);
                    ((SceneLoadingInvocationStrategy) world.getInvocationStrategy()).synchronizeEntitySubscriptions();
                    Assert.assertFalse(state.lightingMaps.containsKey(id));
                    geometry.prepareRuntimeAvailability();
                    Assert.assertEquals(0, queue.lighting.casters.size);
                    return;
                }
                world.setDelta(.016f);
                world.process();
                int ref = f.map.tiledRenderRefForTile(4, 4);
                TileCornerSplit first = state.cornerSplits.get(ref);
                Assert.assertNotNull(first);
                world.process();
                TileCornerSplit second = state.cornerSplits.get(ref);
                Assert.assertNotNull(second);
                Assert.assertNotEquals(first.back.v[1], second.back.v[1], 0);
                Assert.assertEquals(state.v1[ref], second.back.v[1], 0);
                if (lit) {
                    Assert.assertSame(state.lightingSurfaces.get(ref), second.front.receiver.sourceReceiver);
                    Assert.assertEquals(resize, first.front.receiver.sourceReceiver != second.front.receiver.sourceReceiver);
                }
                var counter = new AllocationCounter();
                for (int i = 0; i < 20000; i++) {
                    world.process();
                }
                int revision = state.lightingRevision;
                long start = counter.bytes();
                for (int i = 0; i < 1000; i++) {
                    world.process();
                }
                long bytes = counter.bytes() - start;
                System.out.println("Animated corner lit=" + lit + " resize=" + resize + " bytes=" + bytes
                        + " lighting revisions=" + (state.lightingRevision - revision));
                Assert.assertEquals(0, bytes);
                Assert.assertSame(second, state.cornerSplits.get(ref));
                world.process();
                Assert.assertSame(first, state.cornerSplits.get(ref));
                Assert.assertEquals(revision, state.lightingRevision);
                if (shadows) {
                    Assert.assertEquals(2, queue.lighting.casters.size);
                    Assert.assertSame(first.front.receiver.sourceReceiver.casterContributions.first(),
                            queue.lighting.casters.first().surface);
                    Assert.assertEquals(state.v1[ref], queue.lighting.casters.first().v1, 0);
                    Assert.assertTrue(queue.lighting.casters.first().surface.casterShadowGroup() > 0);
                }
                atlas.second = AtlasBindingTestFactory.single(2, "b", 0, .25f, .5f, .75f, 4, 160, 220);
                world.process();
                Assert.assertEquals(.25f, state.cornerSplits.get(ref).back.v[1], 0);
                for (SpatialBlockData wall : blocks.blocks) {
                    wall.height += 5;
                }
                blocks.revision++;
                world.process();
                TileCornerSplit edited = state.cornerSplits.get(ref);
                Assert.assertNotSame(first, edited);
                Assert.assertNotEquals(first.front.y[1], edited.front.y[1], 0);
                if (lit) {
                    Assert.assertNotSame(first.front.receiver.sourceReceiver, edited.front.receiver.sourceReceiver);
                }
                blocks.blocks.clear();
                blocks.revision++;
                world.process();
                Assert.assertNull(state.cornerSplits.get(ref));
                f.map.setTile(4, 4, 0);
                world.process();
                Assert.assertNull(state.cornerSplits.get(ref));
            } finally {
                world.dispose();
            }
        }
    }
}
