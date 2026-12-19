package games.pixscape.runtime.spatial;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.utils.GdxNativesLoader;
import games.pixscape.runtime.AllocationCounter;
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

    private static final class Atlas extends AtlasRuntimeService {
        final AtlasAssetBinding first = AtlasBindingTestFactory.single(1, "a", 0, 0, .5f, .5f, 4, 160, 220);
        AtlasAssetBinding second;

        @Override
        public AtlasAssetBinding resolveBinding(int id, String tag) {
            return id == 1 ? first : second;
        }
    }

    private void check(boolean lit, boolean resize, boolean shadows) {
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
            profile.tileAssetIds = new int[]{1, 2};
            RuntimeTilesetProfiles profiles = RuntimeTilesetProfiles.empty();
            profiles.add(profile);
            TileAnimationDefData data = new TileAnimationDefData();
            data.id = 1;
            data.frameAssetIds = new int[]{1, 2};
            data.frameDurationsMs = new int[]{16, 16};
            TileAnimationDef def = new TileAnimationDef(data);
            TileAnimationLookup lookup = id -> id == 1 ? def : null;
            TileChunk chunk = f.map.getChunk(1, 1);
            chunk.setAnimationState(0, games.pixscape.runtime.tiled.animation.TileAnimationPlayback.PLAYING, 0, 0);
            TiledRenderState state = f.tiled;
            state.lightingEnabled = lit;
            FrameRenderQueue queue = new FrameRenderQueue(lit);
            TiledAnimationSystem animation = new TiledAnimationSystem(lookup);
            RenderTiledSyncSystem sync = new RenderTiledSyncSystem(camera, state, atlas, 1, lookup, profiles,
                    new SpatialLayerRuntimeRegistry());
            World world = new World(new WorldConfigurationBuilder().with(animation, sync,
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
