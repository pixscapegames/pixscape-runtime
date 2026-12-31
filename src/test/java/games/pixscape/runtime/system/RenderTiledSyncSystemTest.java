package games.pixscape.runtime.system;

import com.artemis.Aspect;
import com.artemis.Entity;
import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.GdxNativesLoader;
import com.badlogic.gdx.utils.IntMap;
import games.pixscape.runtime.api.TileAnimationControlFacade;
import games.pixscape.runtime.component.EntityIndexComponent;
import games.pixscape.runtime.component.LayerComponent;
import games.pixscape.runtime.component.TiledLayerComponent;
import games.pixscape.runtime.component.spatial.SpatialBlocksComponent;
import games.pixscape.runtime.engine.PixscapeEngine;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.render.lighting.*;
import games.pixscape.runtime.service.AtlasAssetBinding;
import games.pixscape.runtime.service.AtlasBindingTestFactory;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.spatial.SpatialBlockData;
import games.pixscape.runtime.spatial.SpatialLayerRuntimeRegistry;
import games.pixscape.runtime.spatial.SpatialProjectedFaceCache;
import games.pixscape.runtime.tiled.TileChunk;
import games.pixscape.runtime.tiled.TileTransformFlags;
import games.pixscape.runtime.tiled.TiledLayerData;
import games.pixscape.runtime.tiled.TiledProjection;
import games.pixscape.runtime.tiled.animation.TileAnimationDef;
import games.pixscape.runtime.tiled.animation.TileAnimationDefData;
import games.pixscape.runtime.tiled.profile.*;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

public class RenderTiledSyncSystemTest {
    @Test
    public void repeatedLayerResizeReusesRenderRefsWithoutOverwritingAnotherMap() {
        Fixture f = createSingleChunkFixture();
        try {
            f.map.setTile(1, 1, 0);
            f.map.setTile(0, 1, 0);
            Entity other = createTiledMapEntity(f.world, 0);
            TiledLayerComponent second = other.edit().create(TiledLayerComponent.class);
            second.atlasTag = "main";
            second.data = new TiledLayerData(1, 1, 16, 16, 2);
            second.data.setTile(0, 0, 2);
            f.world.process();
            int otherRef = refFor(second.data, 0, 0);
            int reserved = 0;
            int edge = -1;
            for (int cycle = 0; cycle < 3; cycle++) {
                f.map.rebuildWithNewSize(3, 2);
                f.map.setTile(2, 0, 3);
                f.world.process();
                edge = refFor(f.map, 2, 0);
                Assert.assertEquals(203, f.tiledState.textureHandle[edge]);
                f.map.rebuildWithNewSize(2, 2);
                f.world.process();
                Assert.assertEquals(2, f.tiledState.getVisibleRefCount());
                Assert.assertEquals(201, f.tiledState.textureHandle[refFor(f.map, 0, 0)]);
                Assert.assertEquals(otherRef, refFor(second.data, 0, 0));
                Assert.assertEquals(other.getId(), f.tiledState.entityForVisibleRef(otherRef));
                Assert.assertEquals(202, f.tiledState.textureHandle[otherRef]);
                if (cycle == 0) {
                    reserved = f.tiledState.getRefCount();
                }
                Assert.assertEquals(reserved, f.tiledState.getRefCount());
            }
            Assert.assertFalse(f.tiledState.enabled[edge]);
        } finally {
            f.world.dispose();
        }
    }

    @Test
    public void resizedBorderKeepsSpatialAnchorOnItsCell() {
        for (TiledProjection projection : TiledProjection.values()) {
            OrthographicCamera camera = new OrthographicCamera(512, 512);
            camera.update();
            TiledRenderState state = new TiledRenderState(16);
            state.lightingEnabled = false;
            SpatialLayerRuntimeRegistry registry = new SpatialLayerRuntimeRegistry();
            RenderTiledSyncSystem sync = new RenderTiledSyncSystem(camera, state,
                    new CountingAtlasRuntimeService(), 7, null, topCenterProfiles(16, 16, projection, 1, 2), registry);
            World world = new World(new WorldConfigurationBuilder().with(sync).build());
            try {
                Entity entity = createTiledMapEntity(world, 0);
                TiledLayerComponent layer = entity.edit().create(TiledLayerComponent.class);
                layer.atlasTag = "main";
                TiledLayerData map = layer.data = new TiledLayerData(4, 2, 16, 16, 4, projection);
                map.spatialEnabled = true;
                map.setTile(0, 1, 1);
                map.setTile(1, 1, 2);
                SpatialBlockData wall = new SpatialBlockData();
                wall.id = wall.structureId = 1;
                wall.y = wall.width = 1;
                wall.depth = .3f;
                wall.height = 90;
                wall.beginAuthoredLinkedTileRefs();
                wall.addLinkedTileRef(0, 1, 1);
                entity.edit().create(SpatialBlocksComponent.class).blocks.add(wall);
                world.process();

                var runtime = registry.forLayer(entity.getId(), map);
                int projections = runtime.projected.projectionCount();
                for (int width : new int[]{3, 4}) {
                    map.rebuildWithNewSize(width, 2);
                    if (width == 3) {
                        world.process();
                    } else {
                        sync.prepareRuntimeAvailability();
                    }
                    SpatialProjectedFaceCache fresh = new SpatialProjectedFaceCache();
                    fresh.ensure(runtime.compiled, map);
                    int ref = runtime.projected.anchorTiledRef[runtime.projected.anchorForCell(0, 1)];
                    Assert.assertEquals(fresh.anchorTiledRef[fresh.anchorForCell(0, 1)], ref);
                    Assert.assertEquals(201, state.textureHandle[ref]);
                    Assert.assertEquals(202, state.textureHandle[refFor(map, 1, 1)]);
                    Assert.assertEquals(projections, runtime.projected.projectionCount());
                }
            } finally {
                world.dispose();
            }
        }
    }

    @Test
    public void lightingRefusalAfterGridRebuildKeepsPreviousSurfaceUntilRetry() {
        for (boolean preparing : new boolean[]{false, true}) {
            Fixture f = roundedAnimationFixture(512);
            try {
                f.world.process();
                int ref = refFor(f.map, 0, 0);
                LightingSurface previous = f.tiledState.lightingSurfaces.get(ref);
                Assert.assertNotNull(previous);
                int texture = f.tiledState.textureHandle[ref];
                int owner = f.tiledState.entityForVisibleRef(ref);
                long revision = f.tiledState.lightingRevision;
                f.map.rebuildWithNewSize(f.map.mapWidth, f.map.mapHeight);
                SizedCountingAtlasRuntimeService atlas = (SizedCountingAtlasRuntimeService) f.atlas;
                atlas.secondHeight = 128;
                atlas.resources++;
                try {
                    if (preparing) {
                        f.tiledSync.prepareRuntimeAvailability();
                    } else {
                        f.world.process();
                    }
                    Assert.fail("Incompatible second frame");
                } catch (LightingAdmissionException expected) {
                    Assert.assertTrue(expected.getMessage().contains("asset 1 at (0,0) frame 1"));
                }
                Assert.assertSame(previous, f.tiledState.lightingSurfaces.get(ref));
                Assert.assertEquals(texture, f.tiledState.textureHandle[ref]);
                Assert.assertEquals(owner, f.tiledState.entityForVisibleRef(ref));
                Assert.assertEquals(revision, f.tiledState.lightingRevision);
                atlas.secondHeight = 512;
                atlas.resources++;
                if (preparing) {
                    f.tiledSync.prepareRuntimeAvailability();
                } else {
                    f.world.process();
                }
                Assert.assertEquals(ref, refFor(f.map, 0, 0));
                Assert.assertNotNull(f.tiledState.lightingSurfaces.get(ref));
                Assert.assertEquals(texture, f.tiledState.textureHandle[ref]);
            } finally {
                f.world.dispose();
            }
        }
    }

    @Test
    public void spatialChunksAreCheckedOncePerFrameIncludingOffscreenChunks() {
        Fixture f = createLargeMapFixture();
        try {
            f.map.mapWidth = 1000;
            f.map.mapHeight = 1;
            f.map.chunkSize = 1;
            f.map.initializeChunks();
            f.map.spatialEnabled = true;
            f.world.process();
            int[] visits = {0};
            f.tiledSync.setChunkRefVisitObserver(() -> visits[0]++);
            for (int i = 0; i < 10; i++) f.world.process();
            Assert.assertEquals(10000, visits[0]);
            Assert.assertTrue(f.map.getChunk(999, 0).renderRefStartIndex >= 0);
            visits[0] = 0;
            f.map.setTile(999, 0, 1);
            f.world.process();
            Assert.assertEquals(1000, visits[0]);
            Assert.assertTrue(f.map.getChunk(999, 0).renderRefStartIndex >= 0);
        } finally {
            f.world.dispose();
        }
    }

    @Test
    public void independentBodyInsertionPreservesMapChunksButRealGeometryStillInvalidates() {
        DirtyTrackerSystem dirty = new DirtyTrackerSystem(32);
        GameObjectHierarchySystem hierarchy = new GameObjectHierarchySystem();
        Fixture f = roundedAnimationFixture(640, dirty, hierarchy);
        try {
            f.world.process();
            int map = onlyMapEntity(f.world);
            f.world.getMapper(games.pixscape.runtime.component.TransformComponent.class).create(map);
            f.world.process();
            int ref = refFor(f.map, 0, 0);
            LightingSurface surface = f.tiledState.lightingSurfaces.get(ref);
            Assert.assertNotNull(surface);
            int compiled = f.tiledSync.persistentChunkCompilationCount();
            int rebuilt = hierarchy.rebuildCount();
            dirty.clearFrame();

            int body = f.world.create();
            f.world.getMapper(games.pixscape.runtime.component.TransformComponent.class).create(body).x = 900;
            f.world.getMapper(games.pixscape.runtime.component.physics.PhysicsBodyComponent.class).create(body);
            dirty.geometry(body, GeometryDirty.ALL);
            dirty.physics(body, PhysicsDirtyBits.ALL);
            f.world.process();

            Assert.assertEquals(rebuilt + 1, hierarchy.rebuildCount());
            Assert.assertEquals(0, dirty.geomSub(map));
            Assert.assertEquals(compiled, f.tiledSync.persistentChunkCompilationCount());
            Assert.assertSame(surface, f.tiledState.lightingSurfaces.get(ref));

            dirty.clearFrame();
            f.world.getMapper(games.pixscape.runtime.component.TransformComponent.class).get(map).x = 20;
            dirty.geometry(map, GeometryDirty.POSITION);
            f.world.process();
            Assert.assertEquals(20f, hierarchy.worldTransforms().x[map], 0f);
            Assert.assertTrue(f.tiledSync.persistentChunkCompilationCount() > compiled);
            Assert.assertNotSame(surface, f.tiledState.lightingSurfaces.get(ref));
        } finally {
            f.world.dispose();
        }
    }

    @Test
    public void allAnimationFramesAreAdmittedBeforePublicationAndCorrectionResumes() {
        Fixture f = roundedAnimationFixture(512);
        try {
            f.world.process();
            int e = onlyMapEntity(f.world), ref = refFor(f.map, 0, 0);
            LightingSurface previous = f.tiledState.lightingSurfaces.get(ref);
            TiledLayerLightingGeometry geometry = f.tiledState.lightingMaps.get(e);
            LightingSurface[] casters = geometry.casters.toArray(LightingSurface.class);
            long key = f.tiledState.sortKey[ref];
            SizedCountingAtlasRuntimeService atlas = (SizedCountingAtlasRuntimeService) f.atlas;
            atlas.secondHeight = 128;
            atlas.resources++;
            try {
                f.world.process();
                Assert.fail("Second frame must be rejected before it is displayed");
            } catch (LightingAdmissionException expected) {
                Assert.assertTrue(expected.getMessage(), expected.getMessage().contains("asset 1 at (0,0) frame 1"));
            }
            Assert.assertSame(previous, f.tiledState.lightingSurfaces.get(ref));
            Assert.assertArrayEquals(casters, geometry.casters.toArray(LightingSurface.class));
            Assert.assertEquals(key, f.tiledState.sortKey[ref]);
            Assert.assertEquals(0, f.map.getChunk(0, 0).getAnimFrameIndex(0));
            atlas.secondHeight = 512;
            atlas.resources++;
            f.world.process();
            Assert.assertNotNull(f.tiledState.lightingSurfaces.get(ref));
        } finally {
            f.world.dispose();
        }
    }

    @Test
    public void compatibleAnimationReusesGeometryAndNeverDuplicatesCasters() {
        Fixture f = roundedAnimationFixture(512);
        try {
            f.world.process();
            int e = onlyMapEntity(f.world), ref = refFor(f.map, 0, 0);
            TiledLayerLightingGeometry geometry = f.tiledState.lightingMaps.get(e);
            LightingSurface surface = f.tiledState.lightingSurfaces.get(ref);
            int count = geometry.casters.size, compiled = geometry.roundedGeometryCompilationCount();
            Assert.assertEquals(1, compiled);
            for (int frame = 0; frame < 20; frame++) {
                int calls = f.atlas.resolveCalls;
                setFrame(f, frame % 2);
                f.world.process();
                Assert.assertSame(surface, f.tiledState.lightingSurfaces.get(ref));
                Assert.assertEquals(401 + frame % 2, f.tiledState.textureHandle[ref]);
                Assert.assertEquals(count, geometry.casters.size);
                Assert.assertEquals(compiled, geometry.roundedGeometryCompilationCount());
                Assert.assertEquals("Only the active binding is resolved on a hot update", 1, f.atlas.resolveCalls - calls);
            }
        } finally {
            f.world.dispose();
        }
    }

    @Test
    public void variantAdmissionRestoresActiveQuadReceiverAndCaster() {
        Fixture f = roundedAnimationFixture(640);
        try {
            f.world.process();
            int e = onlyMapEntity(f.world), ref = refFor(f.map, 0, 0);
            TiledLayerLightingGeometry geometry = f.tiledState.lightingMaps.get(e);
            int count = geometry.casters.size;
            LightingSurface first = f.tiledState.lightingSurfaces.get(ref);
            Assert.assertEquals(401, f.tiledState.textureHandle[ref]);
            int compiled = geometry.roundedGeometryCompilationCount();
            // A stale last-variant receiver would compile again here.
            setFrame(f, 0);
            f.world.process();
            Assert.assertSame(first, f.tiledState.lightingSurfaces.get(ref));
            Assert.assertEquals(compiled, geometry.roundedGeometryCompilationCount());
            setFrame(f, 1);
            f.world.process();
            Assert.assertNotSame(first, f.tiledState.lightingSurfaces.get(ref));
            Assert.assertEquals(402, f.tiledState.textureHandle[ref]);
            Assert.assertEquals(count, geometry.casters.size);
            geometry.invalidate();
            f.world.process();
            compiled = geometry.roundedGeometryCompilationCount();
            LightingSurface second = f.tiledState.lightingSurfaces.get(ref);
            setFrame(f, 1);
            f.world.process();
            Assert.assertSame(second, f.tiledState.lightingSurfaces.get(ref));
            Assert.assertEquals(compiled, geometry.roundedGeometryCompilationCount());
            Assert.assertEquals(count, geometry.casters.size);
        } finally {
            f.world.dispose();
        }
    }

    @Test
    public void lateFrameRefusalIsTypedAndDoesNotPartiallyWriteTheSlot() {
        Fixture f = roundedAnimationFixture(512);
        try {
            f.world.process();
            int e = onlyMapEntity(f.world), ref = refFor(f.map, 0, 0);
            LightingSurface previous = f.tiledState.lightingSurfaces.get(ref);
            TiledLayerLightingGeometry geometry = f.tiledState.lightingMaps.get(e);
            LightingSurface[] casters = geometry.casters.toArray(LightingSurface.class);
            long key = f.tiledState.sortKey[ref];
            // Simulate a late resource change, without its normal publication invalidation.
            ((SizedCountingAtlasRuntimeService) f.atlas).secondHeight = 128;
            setFrame(f, 1);
            try {
                f.world.process();
                Assert.fail();
            } catch (LightingAdmissionException expected) {
            }
            Assert.assertEquals(401, f.tiledState.textureHandle[ref]);
            Assert.assertEquals(key, f.tiledState.sortKey[ref]);
            Assert.assertSame(previous, f.tiledState.lightingSurfaces.get(ref));
            Assert.assertArrayEquals(casters, geometry.casters.toArray(LightingSurface.class));
        } finally {
            f.world.dispose();
        }
    }

    private static void setFrame(Fixture f, int frame) {
        TileChunk chunk = f.map.getChunk(0, 0);
        chunk.setAnimationFrameIndex(0, frame);
        chunk.dirtyLocalIndices.add(0);
        chunk.dirtyState = TileChunk.DirtyState.PARTIAL;
    }

    private static Fixture roundedAnimationFixture(int secondHeight, com.artemis.BaseSystem... preparation) {
        RuntimeTilesetProfile p = profile(1, RuntimeTilesetAnchor.BOTTOM_CENTER, 256, 128, 0, 0, TiledProjection.ISO);
        p.tileAssetIds = new int[]{1, 2};
        Fixture f = createProfilePlacementFixture(profilesWith(p), TiledProjection.ISO, 256, 128, 256, 512, 1, (byte) 0, 64, 64, 228, 264, preparation);
        ((SizedCountingAtlasRuntimeService) f.atlas).secondHeight = secondHeight;
        f.world.process();
        int e = onlyMapEntity(f.world);
        SpatialBlocksComponent blocks = f.world.getMapper(SpatialBlocksComponent.class).create(e);
        for (int i = 0; i < 2; i++) {
            SpatialBlockData b = new SpatialBlockData();
            b.id = blocks.allocateNextSpatialBlockId();
            b.width = i == 0 ? 3 : .25f;
            b.depth = i == 0 ? .25f : 3;
            b.height = 157.34424f;
            b.shadowCaster = true;
            SpatialBlockData.LinkedTileRef r = new SpatialBlockData.LinkedTileRef();
            r.tileAssetId = 1;
            b.linkedTileRefs.add(r);
            blocks.blocks.add(b);
        }
        TileSurfaceDescription d = new TileSurfaceDescription();
        d.assetId = 1;
        d.rounded = new RoundedWallDescription();
        TiledLayerComponent tiled = f.world.getMapper(TiledLayerComponent.class).get(e);
        tiled.lightingDescriptions = new com.badlogic.gdx.utils.Array<>();
        tiled.lightingDescriptions.add(d);
        TileAnimationDefData data = new TileAnimationDefData();
        data.id = 1;
        data.frameAssetIds = new int[]{1, 2};
        data.frameDurationsMs = new int[]{100, 100};
        TileAnimationDef def = new TileAnimationDef(data);
        f.tiledSync.setAnimatedTileLookup(id -> id == 1 ? def : null);
        return f;
    }

    @Test
    public void explicitCasterPublicationDoesNotDependOnCameraAndFailedCandidateKeepsReferences() {
        Fixture f = createProfilePlacementFixture(profilesWith(profile(1, RuntimeTilesetAnchor.BOTTOM_CENTER, 256, 128, 0, 0, games.pixscape.runtime.tiled.TiledProjection.ISO)),
                games.pixscape.runtime.tiled.TiledProjection.ISO, 256, 128, 256, 512, 1, (byte) 0, 64, 64, -10000, -10000);
        f.world.process();
        int e = onlyMapEntity(f.world);
        TiledLayerComponent t = f.world.getMapper(TiledLayerComponent.class).get(e);
        games.pixscape.runtime.component.spatial.SpatialBlocksComponent blocks = f.world.getMapper(games.pixscape.runtime.component.spatial.SpatialBlocksComponent.class).create(e);
        for (int i = 0; i < 2; i++) {
            games.pixscape.runtime.spatial.SpatialBlockData b = new games.pixscape.runtime.spatial.SpatialBlockData();
            b.id = blocks.allocateNextSpatialBlockId();
            b.width = i == 0 ? 3 : .25f;
            b.depth = i == 0 ? .25f : 3;
            b.height = 157.34424f;
            b.shadowCaster = true;
            games.pixscape.runtime.spatial.SpatialBlockData.LinkedTileRef r = new games.pixscape.runtime.spatial.SpatialBlockData.LinkedTileRef();
            r.tileAssetId = 1;
            b.linkedTileRefs.add(r);
            blocks.blocks.add(b);
        }
        games.pixscape.runtime.render.lighting.TileSurfaceDescription d = new games.pixscape.runtime.render.lighting.TileSurfaceDescription();
        d.assetId = 1;
        d.rounded = new games.pixscape.runtime.render.lighting.RoundedWallDescription();
        t.lightingDescriptions = new com.badlogic.gdx.utils.Array<>();
        t.lightingDescriptions.add(d);
        f.world.process();
        int ref = refFor(f.map, 0, 0);
        games.pixscape.runtime.render.lighting.LightingSurface first = f.tiledState.lightingSurfaces.get(ref);
        Assert.assertNotNull(first.casterSurface);
        Assert.assertEquals(0, f.tiledState.getVisibleRefCount());
        int opaqueCount = f.tiledState.lightingMaps.get(e).casters.size;
        for (games.pixscape.runtime.spatial.SpatialBlockData b : blocks.blocks) b.height += 20;
        blocks.revision++;
        f.world.process();
        games.pixscape.runtime.render.lighting.LightingSurface second = f.tiledState.lightingSurfaces.get(ref);
        Assert.assertNotSame(first, second);
        float max = 0;
        for (int i = 2; i < second.casterSurface.vertices.length; i += 8)
            max = Math.max(max, second.casterSurface.vertices[i]);
        Assert.assertEquals(177.34424f, max, .0001f);
        Assert.assertEquals(opaqueCount, f.tiledState.lightingMaps.get(e).casters.size);
        for (games.pixscape.runtime.spatial.SpatialBlockData b : blocks.blocks) b.height = 450;
        blocks.revision++;
        try {
            f.world.process();
            Assert.fail();
        } catch (games.pixscape.runtime.render.lighting.LightingAdmissionException expected) {
        }
        Assert.assertSame(second, f.tiledState.lightingSurfaces.get(ref));
        Assert.assertEquals(opaqueCount, f.tiledState.lightingMaps.get(e).casters.size);
        for (games.pixscape.runtime.spatial.SpatialBlockData b : blocks.blocks) b.height = 177.34424f;
        blocks.revision++;
        f.world.process();
        t.lightingDescriptions = new com.badlogic.gdx.utils.Array<>();
        f.world.process();
        Assert.assertNull(f.tiledState.lightingSurfaces.get(ref).casterSurface);
        t.lightingDescriptions = new com.badlogic.gdx.utils.Array<>();
        t.lightingDescriptions.add(d);
        f.world.process();
        games.pixscape.runtime.render.lighting.LightingSurface restored = f.tiledState.lightingSurfaces.get(ref);
        Assert.assertNotNull(restored.casterSurface);
        int compiled = f.tiledState.lightingMaps.get(e).roundedGeometryCompilationCount();
        f.camera.position.set(228, 264, 0);
        f.world.process();
        Assert.assertSame(restored, f.tiledState.lightingSurfaces.get(ref));
        Assert.assertEquals(compiled, f.tiledState.lightingMaps.get(e).roundedGeometryCompilationCount());
        f.world.dispose();
    }

    private static final DisplayOffsetResolverCreator RUNTIME_DISPLAY_OFFSETS =
            new DisplayOffsetResolverCreator() {
                @Override
                public LayerDisplayOffsetResolver create(LayerStateSOA layerState,
                                                         OrthographicCamera camera) {
                    return new LayerParallaxDisplayOffsetResolver(layerState, camera);
                }
            };
    private static final DisplayOffsetResolverCreator AUTHORED_DISPLAY_OFFSETS =
            new DisplayOffsetResolverCreator() {
                @Override
                public LayerDisplayOffsetResolver create(LayerStateSOA layerState,
                                                         OrthographicCamera camera) {
                    return new IdentityLayerDisplayOffsetResolver();
                }
            };

    @BeforeClass
    public static void loadNatives() {
        GdxNativesLoader.load();
    }

    @Test
    public void preparedOrderSurvivesPanZoomAndRebuildsAfterEditUndoRedoAndReplacement() {
        Fixture f = createTwoChunksFixture();
        f.world.process();
        f.tiledSync.prepareRuntimeAvailability();
        int entity = onlyMapEntity(f.world);
        TiledRenderOrder order = f.tiledState.orderForLayer(entity);
        int prepared = order.preparationCount();
        for (int i = 0; i < 20; i++) {
            f.camera.position.x = i % 2 == 0 ? 16 : 48;
            f.camera.zoom = i % 2 == 0 ? 1 : 2;
            f.camera.update();
            f.world.process();
        }
        Assert.assertEquals(prepared, order.preparationCount());
        f.map.setTile(0, 0, 0);
        f.world.process();
        Assert.assertEquals(++prepared, order.preparationCount());
        f.map.setTile(0, 0, 1);
        f.world.process(); // Restore authored content (undo).
        Assert.assertEquals(++prepared, order.preparationCount());
        f.map.setTile(0, 0, 0);
        f.world.process(); // Redo.
        Assert.assertEquals(++prepared, order.preparationCount());
        f.world.process();
        Assert.assertEquals(prepared, order.preparationCount());
        f.world.getMapper(TiledLayerComponent.class).get(entity).data = new TiledLayerData(2, 2, 16, 16, 2);
        f.world.process();
        Assert.assertNotSame(order, f.tiledState.orderForLayer(entity));
        f.world.delete(entity);
        f.world.process();
        Assert.assertNull(f.tiledState.orderForLayer(entity));
        f.world.dispose();
    }

    @Test
    public void partialVisualPublicationOnlyInvalidatesOrderWhenItsKeyChanges() {
        Fixture f = createSingleChunkFixture();
        games.pixscape.runtime.tiled.animation.TileAnimationDefData data =
                new games.pixscape.runtime.tiled.animation.TileAnimationDefData();
        data.id = 1;
        data.frameAssetIds = new int[]{1, 1, 2};
        data.frameDurationsMs = new int[]{100, 100, 100};
        games.pixscape.runtime.tiled.animation.TileAnimationDef animation =
                new games.pixscape.runtime.tiled.animation.TileAnimationDef(data);
        f.tiledSync.setAnimatedTileLookup(id -> id == 1 ? animation : null);
        f.world.process();
        TiledRenderOrder order = f.tiledState.orderForLayer(onlyMapEntity(f.world));
        int prepared = order.preparationCount();
        TileChunk chunk = f.map.getChunk(0, 0);
        chunk.setAnimationFrameIndex(0, 1);
        chunk.dirtyLocalIndices.add(0);
        chunk.dirtyState = TileChunk.DirtyState.PARTIAL;
        f.world.process();
        Assert.assertEquals(prepared, order.preparationCount());
        int ref = refFor(f.map, 0, 0);
        long oldKey = f.tiledState.sortKey[ref];
        int oldHandle = f.tiledState.textureHandle[ref];
        chunk.setAnimationFrameIndex(0, 2);
        chunk.dirtyLocalIndices.add(0);
        chunk.dirtyState = TileChunk.DirtyState.PARTIAL;
        f.world.process();
        Assert.assertEquals(prepared + 1, order.preparationCount());
        Assert.assertEquals(oldKey, f.tiledState.sortKey[ref]);
        Assert.assertNotEquals(oldHandle, f.tiledState.textureHandle[ref]);
        f.world.dispose();
    }

    @Test
    public void runtimeAvailabilityCompilesAllPersistentChunksBeforeFirstPan() {
        Fixture fixture = createTwoChunksFixture();
        fixture.world.process();
        fixture.map.markAllChunksContentDirty();

        fixture.tiledSync.prepareRuntimeAvailability();

        Assert.assertEquals(2, fixture.tiledSync.preparedPersistentChunkCount());
        for (IntMap.Values<TileChunk> chunks =
             fixture.map.getChunks(); chunks.hasNext(); ) {
            Assert.assertEquals(TileChunk.DirtyState.CLEAN,
                    chunks.next().dirtyState);
        }
        int compilations = fixture.tiledSync.persistentChunkCompilationCount();

        fixture.camera.position.set(48f, 16f, 0f);
        fixture.world.process();
        Assert.assertEquals(compilations,
                fixture.tiledSync.persistentChunkCompilationCount());
    }

    @Test
    public void visibleRefsFromMultipleChunksPublishOneContiguousMapGroup() {
        Fixture fixture = createTwoChunksFixture();
        fixture.camera.viewportWidth = 64f;
        fixture.camera.position.set(32f, 16f, 0f);
        fixture.camera.update();

        fixture.world.process();

        Assert.assertEquals(2, fixture.drawList.size);
        Assert.assertEquals(1, fixture.tiledState.getVisibleTileLayerCount());
        Assert.assertEquals(0, fixture.tiledState.visibleTileLayerRefStart(0));
        Assert.assertEquals(2, fixture.tiledState.visibleTileLayerRefCount(0));
        Assert.assertEquals(onlyMapEntity(fixture.world),
                fixture.tiledState.visibleTileLayerEntityId(0));
    }

    @Test
    public void mapZChangeUpdatesOnlyGroupOrderAndDoesNotRecompileChunks() {
        Fixture fixture = createSingleChunkFixture();
        fixture.world.process();
        int mapEntity = onlyMapEntity(fixture.world);
        int compilations = fixture.tiledSync.persistentChunkCompilationCount();
        int firstRef = fixture.tiledState.getVisibleRefs()[0];
        long internalKey = fixture.tiledState.sortKey[firstRef];

        fixture.world.getMapper(EntityIndexComponent.class).get(mapEntity).zIndex = 25;
        fixture.world.process();

        Assert.assertEquals(1, fixture.tiledState.getVisibleTileLayerCount());
        Assert.assertEquals(mapEntity, fixture.tiledState.visibleTileLayerEntityId(0));
        Assert.assertEquals(25, fixture.tiledState.visibleTileLayerZIndex(0));
        Assert.assertEquals(25, SortKey64.zOfLocal(
                fixture.tiledState.visibleTileLayerLocalKey(0)));
        Assert.assertEquals(internalKey, fixture.tiledState.sortKey[firstRef]);
        Assert.assertEquals(compilations, fixture.tiledSync.persistentChunkCompilationCount());
    }

    @Test
    public void mapCompositionAcceptsExactZBoundaries() {
        Fixture fixture = createSingleChunkFixture();
        int mapEntity = onlyMapEntity(fixture.world);
        EntityIndexComponent index = fixture.world.getMapper(EntityIndexComponent.class).get(mapEntity);

        index.zIndex = SortKey64.MIN_Z;
        fixture.world.process();
        Assert.assertEquals(SortKey64.MIN_Z, fixture.tiledState.visibleTileLayerZIndex(0));

        index.zIndex = SortKey64.MAX_Z;
        fixture.world.process();
        Assert.assertEquals(SortKey64.MAX_Z, fixture.tiledState.visibleTileLayerZIndex(0));
    }

    @Test(expected = IllegalStateException.class)
    public void mapCompositionRejectsZBelowSupportedRange() {
        Fixture fixture = createSingleChunkFixture();
        fixture.world.getMapper(EntityIndexComponent.class)
                .get(onlyMapEntity(fixture.world)).zIndex = SortKey64.MIN_Z - 1;
        fixture.world.process();
    }

    @Test(expected = IllegalStateException.class)
    public void mapCompositionRejectsZAboveSupportedRange() {
        Fixture fixture = createSingleChunkFixture();
        fixture.world.getMapper(EntityIndexComponent.class)
                .get(onlyMapEntity(fixture.world)).zIndex = SortKey64.MAX_Z + 1;
        fixture.world.process();
    }

    @Test
    public void hideShowCleanChunkSkipsFullRebuildAndPreservesSlotValidity() {
        Fixture fixture = createSingleChunkFixture();

        // Initial frame in view => FULL build.
        fixture.world.process();
        Assert.assertEquals("Cold admission, padding and slot publication resolve non-empty tiles", 9, fixture.atlas.resolveCalls);
        Assert.assertEquals(2, fixture.drawList.size);
        Assert.assertEquals("Only renderable tiled refs should be published for draw-list extraction", 2, fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals(fixture.tiledState.getVisibleRefCount(), fixture.stats.tiledRenderableRefsVisible);
        Assert.assertEquals(fixture.tiledState.getVisibleRefCount(), fixture.stats.buildDrawListScannedTiledSlots);

        TileChunk chunk = findChunk(fixture.map, 0, 0);
        int refValidA = refFor(fixture.map, 0, 0);
        int refEmpty = refFor(fixture.map, 1, 0);
        int refInvalidAtlas = refFor(fixture.map, 0, 1);
        int refValidB = refFor(fixture.map, 1, 1);

        Assert.assertTrue(fixture.tiledState.visible[refValidA]);
        Assert.assertTrue(fixture.tiledState.visible[refValidB]);
        Assert.assertFalse(fixture.tiledState.visible[refEmpty]);
        Assert.assertFalse(fixture.tiledState.visible[refInvalidAtlas]);

        long sortKeyBeforeHide = fixture.tiledState.sortKey[refValidA];
        int textureBeforeHide = fixture.tiledState.textureHandle[refValidA];

        // Move camera out of chunk view => hide only.
        fixture.camera.position.set(96f, 16f, 0f);
        fixture.world.process();

        Assert.assertEquals("Out-of-view chunk should publish zero tiled candidates", 0, fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals("Hidden tiled slots must not be extracted", 0, fixture.drawList.size);

        // Move camera back => re-activate without FULL rebuild.
        int resolveCallsBeforeShow = fixture.atlas.resolveCalls;
        fixture.camera.position.set(16f, 16f, 0f);
        fixture.world.process();

        Assert.assertEquals(
                "Clean chunk re-activation should not trigger atlas resolves",
                resolveCallsBeforeShow,
                fixture.atlas.resolveCalls
        );
        Assert.assertEquals("Only valid slots should be rendered after show", 2, fixture.drawList.size);

        Assert.assertTrue(fixture.tiledState.visible[refValidA]);
        Assert.assertTrue(fixture.tiledState.visible[refValidB]);
        Assert.assertFalse("Empty tile must stay hidden", fixture.tiledState.visible[refEmpty]);
        Assert.assertFalse("Invalid atlas tile must stay hidden", fixture.tiledState.visible[refInvalidAtlas]);

        Assert.assertEquals("Sort key should be preserved across hide/show", sortKeyBeforeHide, fixture.tiledState.sortKey[refValidA]);
        Assert.assertEquals("Texture handle should be preserved across hide/show", textureBeforeHide, fixture.tiledState.textureHandle[refValidA]);
    }

    @Test
    public void hiddenDirtyChunkUsesPartialThenFullPathsWhenVisibleAgain() {
        Fixture fixture = createSingleChunkFixture();
        fixture.world.process();

        TileChunk chunk = findChunk(fixture.map, 0, 0);

        // Hide chunk.
        fixture.camera.position.set(96f, 16f, 0f);
        fixture.world.process();

        // Dirty while hidden (PARTIAL path).
        fixture.map.setTile(0, 0, 3);
        Assert.assertEquals(TileChunk.DirtyState.PARTIAL, chunk.dirtyState);

        int callsBeforePartial = fixture.atlas.resolveCalls;
        fixture.camera.position.set(16f, 16f, 0f);
        fixture.world.process();

        Assert.assertTrue("PARTIAL path should resolve changed tile", fixture.atlas.resolveCalls > callsBeforePartial);
        Assert.assertEquals(TileChunk.DirtyState.CLEAN, chunk.dirtyState);
        Assert.assertEquals(
                "Changed tile must be visible after partial refresh",
                203,
                fixture.tiledState.textureHandle[refFor(fixture.map, 0, 0)]
        );

        // Hide again.
        fixture.camera.position.set(96f, 16f, 0f);
        fixture.world.process();

        // Force FULL while hidden.
        chunk.dirtyState = TileChunk.DirtyState.FULL;
        chunk.dirtyLocalIndices.clear();
        chunk.contentDirty = true;

        int callsBeforeFull = fixture.atlas.resolveCalls;
        fixture.camera.position.set(16f, 16f, 0f);
        fixture.world.process();

        Assert.assertTrue(
                "FULL path should resolve all non-empty tiles when chunk comes back",
                fixture.atlas.resolveCalls >= callsBeforeFull + 3
        );
        Assert.assertEquals(TileChunk.DirtyState.CLEAN, chunk.dirtyState);
        Assert.assertEquals("Chunk should render valid tiles after FULL rebuild", 2, fixture.drawList.size);
    }

    @Test
    public void repeatedChunkBoundaryCrossingDoesNotCorruptStateOrTriggerExtraCleanRebuilds() {
        Fixture fixture = createTwoChunksFixture();

        // Build left chunk once.
        fixture.camera.position.set(16f, 16f, 0f);
        fixture.world.process();
        int callsAfterLeftBuild = fixture.atlas.resolveCalls;

        // Build right chunk once.
        fixture.camera.position.set(48f, 16f, 0f);
        fixture.world.process();
        int callsAfterRightBuild = fixture.atlas.resolveCalls;

        for (int i = 0; i < 6; i++) {
            fixture.camera.position.set(16f, 16f, 0f);
            fixture.world.process();
            Assert.assertEquals("Left chunk should expose exactly one valid tile", 1, fixture.drawList.size);

            fixture.camera.position.set(48f, 16f, 0f);
            fixture.world.process();
            Assert.assertEquals("Right chunk should expose exactly one valid tile", 1, fixture.drawList.size);
        }

        Assert.assertEquals(
                "Clean hide/show crossings should not trigger additional atlas resolves",
                callsAfterRightBuild,
                fixture.atlas.resolveCalls
        );
        Assert.assertTrue("Initial traversal should resolve at least the visible left tile", callsAfterLeftBuild > 0);
    }

    @Test
    public void largeMapSmallViewTraversesOnlyWindowChunks() {
        Fixture fixture = createLargeMapFixture();
        fixture.world.process();

        Assert.assertTrue("Windowed traversal must avoid full-map scan", fixture.tiledSync.getTestedChunkCount() < 16);
        Assert.assertEquals("Only one visible tile should be extracted", 1, fixture.drawList.size);
        Assert.assertEquals(1, fixture.tiledSync.getVisibleChunkCount());
    }

    @Test
    public void partialChunkPublishesOnlyOverlappingRenderableRefsAndExactStats() {
        Fixture fixture = createWideSingleChunkFixture();

        fixture.camera.position.set(8f, 8f, 0f);
        fixture.world.process();

        Assert.assertEquals(1, fixture.drawList.size);
        Assert.assertEquals(1, fixture.tiledState.getVisibleRefCount());
        Assert.assertTrue(containsVisibleRef(fixture.tiledState, refFor(fixture.map, 0, 0)));
        Assert.assertFalse(containsVisibleRef(fixture.tiledState, refFor(fixture.map, 3, 0)));

        Assert.assertEquals(1, fixture.stats.tiledChunksTested);
        Assert.assertEquals(0, fixture.stats.tiledChunksOutside);
        Assert.assertEquals(0, fixture.stats.tiledChunksFullyInside);
        Assert.assertEquals(1, fixture.stats.tiledChunksPartial);
        Assert.assertEquals(2, fixture.stats.tiledRenderableRefsConsidered);
        Assert.assertEquals(1, fixture.stats.tiledRenderableRefsVisible);
        Assert.assertEquals(1, fixture.stats.tiledRenderableRefsCulled);
        Assert.assertEquals(fixture.tiledState.getVisibleRefCount(), fixture.stats.buildDrawListScannedTiledSlots);
    }

    @Test
    public void emptyChunkHasNoVisualBoundsAndCountsAsOutside() {
        Fixture fixture = createEmptySingleChunkFixture();

        fixture.world.process();

        TileChunk chunk = findChunk(fixture.map, 0, 0);
        Assert.assertFalse(chunk.hasVisualBounds);
        Assert.assertEquals(0, chunk.getRenderableRefCount());
        Assert.assertEquals(0, fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals(0, fixture.drawList.size);
        Assert.assertEquals(1, fixture.stats.tiledChunksOutside);
    }

    @Test
    public void removingExtremeTileShrinksRenderableCacheAndVisualBounds() {
        Fixture fixture = createWideSingleChunkFixture();

        fixture.camera.position.set(32f, 8f, 0f);
        fixture.world.process();

        TileChunk chunk = findChunk(fixture.map, 0, 0);
        Assert.assertEquals(2, chunk.getRenderableRefCount());
        Assert.assertEquals(0f, chunk.visualMinX, 0.0001f);
        Assert.assertEquals(64f, chunk.visualMaxX, 0.0001f);

        fixture.map.setTile(3, 0, 0);
        fixture.world.process();

        Assert.assertEquals(1, chunk.getRenderableRefCount());
        Assert.assertEquals(0f, chunk.visualMinX, 0.0001f);
        Assert.assertEquals(16f, chunk.visualMaxX, 0.0001f);
    }

    @Test
    public void repeatedPartialDirtyDoesNotDuplicateRenderableLocalIndices() {
        Fixture fixture = createWideSingleChunkFixture();
        fixture.world.process();

        TileChunk chunk = findChunk(fixture.map, 0, 0);
        chunk.markLocalDirty(0);
        chunk.markLocalDirty(0);
        fixture.world.process();

        Assert.assertEquals(2, chunk.getRenderableRefCount());
        Assert.assertEquals(0, chunk.renderableLocalIndices.get(0));
        Assert.assertEquals(3, chunk.renderableLocalIndices.get(1));
    }

    @Test
    public void hiddenPartialUpdateThatBecomesEmptyOrInvalidDoesNotLeaveStaleVisibleSlots() {
        Fixture fixture = createSingleChunkFixture();
        fixture.world.process();

        TileChunk chunk = findChunk(fixture.map, 0, 0);
        int refValidA = refFor(fixture.map, 0, 0);
        int refValidB = refFor(fixture.map, 1, 1);

        Assert.assertTrue(fixture.tiledState.visible[refValidA]);
        Assert.assertTrue(fixture.tiledState.visible[refValidB]);
        Assert.assertEquals(2, fixture.drawList.size);

        // Hide the chunk.
        fixture.camera.position.set(96f, 16f, 0f);
        fixture.world.process();

        // Dirty while hidden: valid -> empty, valid -> invalid atlas.
        fixture.map.setTile(0, 0, 0);
        fixture.map.setTile(1, 1, 99);
        Assert.assertEquals(TileChunk.DirtyState.PARTIAL, chunk.dirtyState);

        // Show chunk again: partial update must clear both slots without stale visibility.
        fixture.camera.position.set(16f, 16f, 0f);
        fixture.world.process();

        Assert.assertFalse("Tile changed to empty must remain hidden", fixture.tiledState.visible[refValidA]);
        Assert.assertFalse("Tile changed to invalid atlas must remain hidden", fixture.tiledState.visible[refValidB]);
        Assert.assertFalse("Tile changed to empty must be disabled", fixture.tiledState.enabled[refValidA]);
        Assert.assertFalse("Tile changed to invalid atlas must be disabled", fixture.tiledState.enabled[refValidB]);
        Assert.assertEquals("No stale tiled slot must be extracted", 0, fixture.drawList.size);
        Assert.assertEquals(TileChunk.DirtyState.CLEAN, chunk.dirtyState);
    }

    @Test
    public void chunksLeavingPreviousWindowAreExplicitlyHidden() {
        Fixture fixture = createTwoChunksFixture();
        TileChunk left = findChunk(fixture.map, 0, 0);
        TileChunk right = findChunk(fixture.map, 1, 0);

        fixture.camera.position.set(16f, 16f, 0f);
        fixture.world.process();
        Assert.assertTrue(left.visibleLastFrame);
        Assert.assertFalse(right.visibleLastFrame);

        fixture.camera.position.set(48f, 16f, 0f);
        fixture.world.process();

        Assert.assertFalse("Left chunk should be hidden when leaving previous window", left.visibleLastFrame);
        Assert.assertTrue("Right chunk should now be visible", right.visibleLastFrame);
        Assert.assertTrue("Hide metric should count leaving chunk", fixture.tiledSync.getHiddenChunkCount() > 0);
    }

    @Test
    public void chunkInsideConservativeWindowButFailingFinalOverlapIsHiddenImmediately() {
        Fixture fixture = createTwoChunksFixture();
        TileChunk right = findChunk(fixture.map, 1, 0);
        int rightRef;

        // Frame N: right chunk is truly visible.
        fixture.camera.position.set(48f, 16f, 0f);
        fixture.world.process();
        rightRef = refFor(fixture.map, 2, 0);
        Assert.assertTrue(right.visibleLastFrame);
        Assert.assertTrue(fixture.tiledState.visible[rightRef]);
        Assert.assertEquals(1, fixture.drawList.size);

        // Frame N+1: right chunk remains in conservative window (due expansion),
        // but final overlap check should fail and force immediate hide.
        fixture.camera.position.set(8f, 16f, 0f);
        fixture.world.process();

        Assert.assertFalse("Chunk must be hidden when final overlap fails", right.visibleLastFrame);
        Assert.assertFalse("No stale right chunk ref should be published", containsVisibleRef(fixture.tiledState, rightRef));
        Assert.assertTrue("Hidden counter should include this case", fixture.tiledSync.getHiddenChunkCount() > 0);
        Assert.assertEquals("Draw list must not include stale right chunk tile", 1, fixture.drawList.size);
    }

    @Test
    public void orthographicWindowClampingKeepsEdgeChunksVisible() {
        Fixture fixture = createLargeMapFixture();
        fixture.camera.position.set(2f, 2f, 0f);
        fixture.world.process();
        Assert.assertEquals("Top-left edge chunk tile should render", 1, fixture.drawList.size);

        fixture.camera.position.set(158f, 158f, 0f);
        fixture.world.process();
        Assert.assertEquals("Bottom-right edge chunk tile should render", 1, fixture.drawList.size);
        Assert.assertTrue("Edge window should remain clamped and non-empty", fixture.tiledSync.getTestedChunkCount() >= 1);
    }

    @Test
    public void isometricWindowTraversalUsesConservativeWindowAndOverlapSafety() {
        Fixture fixture = createIsometricFixture();
        fixture.world.process();

        Assert.assertEquals("Exactly one center diamond tile should be visible", 1, fixture.drawList.size);
        Assert.assertTrue("ISO path should test only a small window", fixture.tiledSync.getTestedChunkCount() <= 9);
        Assert.assertTrue("At least one chunk should be visible", fixture.tiledSync.getVisibleChunkCount() >= 1);
    }

    @Test
    public void isometricWindowIncludesTallSpritesNearViewportTopEdge() {
        Fixture fixture = createTallIsometricFixture(
                1920f,
                1000f,
                -1240f,
                600f,
                32,
                41
        );

        fixture.world.process();

        Assert.assertEquals("Tall ISO tile entering from the top edge should render immediately", 1, fixture.drawList.size);
        Assert.assertTrue("The owning chunk must be considered visible", fixture.tiledSync.getVisibleChunkCount() >= 1);
    }

    @Test
    public void isometricFinalOverlapAllowsTallSpritesExtendingPastChunkBounds() {
        Fixture fixture = createTallIsometricFixture(
                62f,
                8f,
                32f,
                -92f,
                0,
                0
        );

        fixture.world.process();

        Assert.assertEquals("Tall ISO tile extending past chunk bounds should not be culled", 1, fixture.drawList.size);
        Assert.assertTrue("The padded final overlap should keep the chunk visible", fixture.tiledSync.getVisibleChunkCount() >= 1);
    }

    @Test
    public void multiLayerWindowsRemainIsolated() {
        OrthographicCamera camera = new OrthographicCamera(32f, 32f);
        camera.position.set(16f, 16f, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;
        layerState.enabled[1] = true;

        DrawList drawList = new DrawList(512);
        RenderStats stats = new RenderStats();
        CountingAtlasRuntimeService atlas = new CountingAtlasRuntimeService();
        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                topCenterProfiles(
                        16,
                        16,
                        games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                        1,
                        2
                )
        );

        World world = new World(new WorldConfigurationBuilder()
                .with(
                        tiledSync,
                        new RenderBuildDrawListSystem(new DynamicEntityRenderState(64), tiledState, layerState, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList)
                )
                .build());

        Entity layerA = world.createEntity();
        LayerComponent layerCompA = layerA.edit().create(LayerComponent.class);
        layerCompA.layerIndex = 0;
        TiledLayerComponent tiledA = createTiledMapEntity(world, layerCompA.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiledA.atlasTag = "main";
        tiledA.data = new TiledLayerData(4, 2, 16, 16, 2);
        tiledA.data.setTile(0, 0, 1);

        Entity layerB = world.createEntity();
        LayerComponent layerCompB = layerB.edit().create(LayerComponent.class);
        layerCompB.layerIndex = 1;
        TiledLayerComponent tiledB = createTiledMapEntity(world, layerCompB.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiledB.atlasTag = "main";
        tiledB.data = new TiledLayerData(4, 2, 16, 16, 2);
        tiledB.data.originX = 128f;
        tiledB.data.setTile(2, 0, 2);

        // First camera position: layer A visible, layer B offscreen
        camera.position.set(16f, 16f, 0f);
        world.process();

        TileChunk aChunk = findChunk(tiledA.data, 0, 0);
        TileChunk bChunk = findChunk(tiledB.data, 1, 0);

        Assert.assertTrue(aChunk.visibleLastFrame);
        Assert.assertFalse(bChunk.visibleLastFrame);

        // Second camera position: move toward layer B
        camera.position.set(176f, 16f, 0f);
        world.process();

        Assert.assertFalse("Layer A chunk should now be hidden", aChunk.visibleLastFrame);
        Assert.assertTrue("Layer B chunk should now be visible", bChunk.visibleLastFrame);
    }

    @Test
    public void unitParallaxPreservesAuthoredOrthogonalCulling() {
        ParallaxFixture fixture = createParallaxFixture(
                games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                1f,
                1f,
                RUNTIME_DISPLAY_OFFSETS,
                64f,
                0f,
                64f,
                16f
        );

        fixture.world.process();

        Assert.assertEquals(1, fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals(1, fixture.drawList.size);
        Assert.assertEquals(64f, fixture.firstMap.originX, 0f);
        Assert.assertEquals(0f, fixture.firstMap.originY, 0f);
    }

    @Test
    public void farParallaxUsesInverseDisplayOffsetForOrthogonalChunkAndTileCulling() {
        ParallaxFixture fixture = createParallaxFixture(
                games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                .5f,
                1f,
                RUNTIME_DISPLAY_OFFSETS,
                0f,
                0f,
                60f,
                16f
        );

        fixture.world.process();
        Assert.assertEquals("Rendered Map overlaps the display viewport", 1,
                fixture.tiledState.getVisibleRefCount());

        fixture.camera.position.set(-60f, 16f, 0f);
        fixture.world.process();
        Assert.assertEquals("Moving left moves the far Map out of the display viewport", 0,
                fixture.tiledState.getVisibleRefCount());

        fixture.camera.position.set(60f, 16f, 0f);
        fixture.world.process();
        Assert.assertEquals("Moving right restores the same clean chunk", 1,
                fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals("Culling must not mutate the authored Map origin", 0f,
                fixture.firstMap.originX, 0f);
    }

    @Test
    public void tiledExtractionAndCullingShareTheExactDisplayOffsetAuthority() {
        ParallaxFixture fixture = createParallaxFixture(
                games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                .5f,
                1.75f,
                RUNTIME_DISPLAY_OFFSETS,
                0f,
                64f,
                60f,
                40f
        );

        fixture.world.process();

        Vector2 expectedOffset = new Vector2();
        fixture.displayOffsetResolver.resolveLayer(0, expectedOffset);
        int ref = fixture.tiledState.getVisibleRefs()[0];
        Assert.assertEquals(1, fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals(fixture.tiledState.x1[ref] + expectedOffset.x,
                fixture.frameQueue.x1[0], 0.0001f);
        Assert.assertEquals(fixture.tiledState.y1[ref] + expectedOffset.y,
                fixture.frameQueue.y1[0], 0.0001f);
    }

    @Test
    public void parallaxCullingUsesTheZoomedDisplayViewport() {
        ParallaxFixture fixture = createParallaxFixture(
                games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                .5f,
                1f,
                RUNTIME_DISPLAY_OFFSETS,
                50f,
                0f,
                100f,
                16f
        );
        fixture.camera.zoom = 2f;

        fixture.world.process();

        Assert.assertEquals(1, fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals(1, fixture.drawList.size);
    }

    @Test
    public void asymmetricParallaxUsesBothAxesForChunkAndTileCulling() {
        ParallaxFixture fixture = createParallaxFixture(
                games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                .25f,
                1.75f,
                RUNTIME_DISPLAY_OFFSETS,
                0f,
                64f,
                80f,
                40f
        );

        fixture.world.process();
        Assert.assertEquals(1, fixture.tiledState.getVisibleRefCount());

        fixture.camera.position.set(80f, -40f, 0f);
        fixture.world.process();
        Assert.assertEquals("Y display offset must participate independently", 0,
                fixture.tiledState.getVisibleRefCount());

        fixture.camera.position.set(-80f, 40f, 0f);
        fixture.world.process();
        Assert.assertEquals("X display offset must participate independently", 0,
                fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals(0f, fixture.firstMap.originX, 0f);
        Assert.assertEquals(64f, fixture.firstMap.originY, 0f);
    }

    @Test
    public void extremeParallaxFactorsKeepVisibleOrthogonalMapsInTheirDisplayRange() {
        float[] factors = {.1f, .5f, 1f, 2f, 3f};
        for (float factor : factors) {
            ParallaxFixture fixture = createParallaxFixture(
                    games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                    factor,
                    1f,
                    RUNTIME_DISPLAY_OFFSETS,
                    50f * factor,
                    0f,
                    50f,
                    16f
            );

            fixture.world.process();

            Assert.assertEquals("factor=" + factor, 1, fixture.tiledState.getVisibleRefCount());
        }
    }

    @Test
    public void isometricCullingUsesTheSameInverseDisplayOffsetWithoutChangingProjectionOrder() {
        ParallaxFixture fixture = createParallaxFixture(
                games.pixscape.runtime.tiled.TiledProjection.ISO,
                2f,
                2f,
                RUNTIME_DISPLAY_OFFSETS,
                64f,
                64f,
                30f,
                30f
        );

        fixture.world.process();

        Assert.assertEquals(1, fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals(1, fixture.drawList.size);
        Assert.assertEquals(games.pixscape.runtime.tiled.TiledProjection.ISO,
                fixture.firstMap.projection);
        Assert.assertEquals(64f, fixture.firstMap.originX, 0f);
        Assert.assertEquals(64f, fixture.firstMap.originY, 0f);
    }

    @Test
    public void mapsUseTheirOwnLayerDisplayOffsetsAndSameLayerMapsStayIndependent() {
        ParallaxFixture fixture = createParallaxFixture(
                games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                .5f,
                1f,
                RUNTIME_DISPLAY_OFFSETS,
                0f,
                0f,
                50f,
                16f
        );
        TiledLayerData sameLayerMap = addParallaxMap(
                fixture.world, 0, 16f, 0f,
                games.pixscape.runtime.tiled.TiledProjection.ORTHO);
        fixture.layerState.enabled[1] = true;
        fixture.layerState.parallaxX[1] = 2f;
        fixture.layerState.parallaxY[1] = 1f;
        TiledLayerData otherLayerMap = addParallaxMap(
                fixture.world, 1, 96f, 0f,
                games.pixscape.runtime.tiled.TiledProjection.ORTHO);

        fixture.world.process();

        Assert.assertEquals(3, fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals(3, fixture.tiledState.getVisibleTileLayerCount());
        Assert.assertEquals(3, fixture.drawList.size);
        Assert.assertEquals(16f, sameLayerMap.originX, 0f);
        Assert.assertEquals(96f, otherLayerMap.originX, 0f);
    }

    @Test
    public void identityDisplayOffsetsRetainAuthoredMapCullingForAuthoringWorlds() {
        ParallaxFixture fixture = createParallaxFixture(
                games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                .5f,
                1f,
                AUTHORED_DISPLAY_OFFSETS,
                0f,
                0f,
                50f,
                16f
        );

        fixture.world.process();

        Assert.assertEquals(0, fixture.tiledState.getVisibleRefCount());
        Assert.assertEquals(0, fixture.drawList.size);
    }

    @Test
    public void missingProfileDisablesTileWithoutCrash() {
        Fixture fixture = createProfilePlacementFixture(
                RuntimeTilesetProfiles.empty(),
                games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                64,
                32,
                64,
                32,
                1,
                TileTransformFlags.NONE
        );

        fixture.world.process();

        int ref = refFor(fixture.map, 0, 0);
        Assert.assertFalse(fixture.tiledState.enabled[ref]);
        Assert.assertFalse(fixture.tiledState.visible[ref]);
    }

    @Test
    public void topCenterProfileMatchesDefaultAnchorPlacementInRenderSync() {
        RuntimeTilesetProfiles profiles = profilesWith(profile(
                1,
                RuntimeTilesetAnchor.TOP_CENTER,
                64,
                32,
                0,
                0,
                games.pixscape.runtime.tiled.TiledProjection.ORTHO
        ));
        Fixture fixture = createProfilePlacementFixture(
                profiles,
                games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                64,
                32,
                64,
                32,
                1,
                TileTransformFlags.NONE
        );

        fixture.world.process();

        float[] expected = new float[8];
        TileProfilePlacement.buildTopCenterDefaultSpriteQuad(100f, 200f, 64, 32, 64, 32, expected);
        assertRefQuad(fixture.tiledState, refFor(fixture.map, 0, 0), expected);
    }

    @Test
    public void tallIsometricTopCenterProfileUsesProfilePlacement() {
        RuntimeTilesetProfile profile = profile(
                1,
                RuntimeTilesetAnchor.TOP_CENTER,
                256,
                128,
                0,
                0,
                games.pixscape.runtime.tiled.TiledProjection.ISO
        );
        Fixture fixture = createProfilePlacementFixture(
                profilesWith(profile),
                games.pixscape.runtime.tiled.TiledProjection.ISO,
                256,
                128,
                256,
                512,
                1,
                TileTransformFlags.NONE
        );

        fixture.world.process();

        float[] expected = expectedProfileQuad(fixture.map, profile, 256, 512);
        assertRefQuad(fixture.tiledState, refFor(fixture.map, 0, 0), expected);
        assertVisualPadding(fixture.map, 0f, 0f, 0f, 384f);
    }

    @Test
    public void bottomCenterProfileChangesRenderedPlacement() {
        RuntimeTilesetProfile profile = profile(
                1,
                RuntimeTilesetAnchor.BOTTOM_CENTER,
                256,
                128,
                0,
                0,
                games.pixscape.runtime.tiled.TiledProjection.ISO
        );
        Fixture fixture = createProfilePlacementFixture(
                profilesWith(profile),
                games.pixscape.runtime.tiled.TiledProjection.ISO,
                256,
                128,
                256,
                512,
                1,
                TileTransformFlags.NONE
        );

        fixture.world.process();

        float[] topCenterDefault = new float[8];
        TileProfilePlacement.buildTopCenterDefaultSpriteQuad(100f, 200f, 256, 128, 256, 512, topCenterDefault);
        float[] expected = expectedProfileQuad(fixture.map, profile, 256, 512);

        assertRefQuad(fixture.tiledState, refFor(fixture.map, 0, 0), expected);
        Assert.assertNotEquals("bottom-center should move the sprite away from top-center default", topCenterDefault[1], expected[1], 0.0001f);
        assertVisualPadding(fixture.map, 0f, 0f, 384f, 0f);
    }

    @Test
    public void profileOffsetAffectsRenderedQuad() {
        RuntimeTilesetProfile profile = profile(
                1,
                RuntimeTilesetAnchor.BOTTOM_CENTER,
                256,
                128,
                10,
                -20,
                games.pixscape.runtime.tiled.TiledProjection.ISO
        );
        Fixture fixture = createProfilePlacementFixture(
                profilesWith(profile),
                games.pixscape.runtime.tiled.TiledProjection.ISO,
                256,
                128,
                256,
                512,
                1,
                TileTransformFlags.NONE
        );

        fixture.world.process();

        float[] expected = expectedProfileQuad(fixture.map, profile, 256, 512);
        assertRefQuad(fixture.tiledState, refFor(fixture.map, 0, 0), expected);
        assertVisualPadding(fixture.map, 0f, 10f, 364f, 20f);
    }

    @Test
    public void missingProfileDoesNotContributeVisualPadding() {
        RuntimeTilesetProfile unrelatedProfile = profile(
                2,
                RuntimeTilesetAnchor.BOTTOM_CENTER,
                256,
                128,
                0,
                0,
                games.pixscape.runtime.tiled.TiledProjection.ISO
        );
        Fixture fixture = createProfilePlacementFixture(
                profilesWith(unrelatedProfile),
                games.pixscape.runtime.tiled.TiledProjection.ISO,
                256,
                128,
                256,
                512,
                1,
                TileTransformFlags.NONE
        );

        fixture.world.process();

        int ref = refFor(fixture.map, 0, 0);
        Assert.assertFalse(fixture.tiledState.enabled[ref]);
        Assert.assertFalse(fixture.tiledState.visible[ref]);
        assertVisualPadding(fixture.map, 0f, 0f, 0f, 0f);
    }

    @Test
    public void pausedFrameCanReachTheViewAcrossAChunkBoundary() throws Exception {
        assertManualFrameVisibility(TiledProjection.ORTHO, TileTransformFlags.NONE, 1f);
        assertManualFrameVisibility(TiledProjection.ISO, TileTransformFlags.FLIP_H, .5f);
    }

    private static void assertManualFrameVisibility(TiledProjection projection, byte flags, float parallax)
            throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        engine.api().tiled().animations().put(100, new int[]{1, 2, 2}, new int[]{80, 80, 80});
        OrthographicCamera camera = new OrthographicCamera(8, 8);
        if (projection == TiledProjection.ISO) {
            camera.rotate(90);
        }
        LayerStateSOA layers = new LayerStateSOA(4);
        layers.enabled[0] = true;
        layers.parallaxX[0] = layers.parallaxY[0] = parallax;
        LayerDisplayOffsetResolver offsets = new LayerParallaxDisplayOffsetResolver(layers, camera);
        SizedCountingAtlasRuntimeService atlas = new SizedCountingAtlasRuntimeService(16, 16);
        atlas.secondHeight = 160;
        TiledRenderState state = new TiledRenderState(16);
        state.lightingEnabled = false;
        DynamicEntityRenderState dynamic = new DynamicEntityRenderState(16);
        RenderStats stats = new RenderStats();
        DrawList list = new DrawList(16);
        FrameRenderQueue queue = new FrameRenderQueue(16);
        queue.setLightingEnabled(false);
        RenderTiledSyncSystem sync = new RenderTiledSyncSystem(camera, state, atlas, 7,
                engine.getAnimatedTileRegistry(), topCenterProfiles(16, 16, projection, 1, 2), null, offsets);
        World world = new World(new WorldConfigurationBuilder().with(
                sync, new RenderBuildDrawListSystem(dynamic, state, layers, list, stats, 16, -1, -1),
                new RenderSortSystem(null, state, list),
                new RenderExtractFrameQueueSystem(dynamic, state, null, offsets, list, queue, stats, 16, -1, -1)
        ).build());
        try {
            var field = PixscapeEngine.class.getDeclaredField("world");
            field.setAccessible(true);
            field.set(engine, world);
            Entity entity = createTiledMapEntity(world, 0);
            TiledLayerComponent tiled = entity.edit().create(TiledLayerComponent.class);
            tiled.atlasTag = "main";
            TiledLayerData map = new TiledLayerData(32, 32, 16, 16, 4, projection);
            tiled.data = map;
            map.setTile(16, 16, 100, flags);
            TileAnimationControlFacade animation = engine.api().tiled().requireEntityId(entity.getId()).tileAnimations();
            animation.pause(16, 16);
            float x = map.tileToWorldX(16, 16) + 8;
            float y = map.tileToWorldY(16, 16);
            camera.position.set(x / parallax, (y + 8) / parallax, 0);
            world.process();
            world.process();
            Assert.assertEquals(1, queue.size);
            Assert.assertEquals(401, queue.textureHandle[0]);
            assertVisualPadding(map, 0, 0, 0, 0);

            // The camera is now six rows below the cell. Only frame 1's overhang can reach it.
            camera.position.set(x / parallax, (y - 96) / parallax, 0);
            world.process();
            Assert.assertEquals(0, queue.size);
            TileChunk owner = map.getChunk(4, 4);
            Assert.assertFalse(owner.visibleLastFrame);
            animation.setFrame(16, 16, 1);
            world.process();
            Assert.assertTrue(animation.isPaused(16, 16));
            Assert.assertEquals(1, queue.size);
            Assert.assertEquals(402, queue.textureHandle[0]);
            Assert.assertEquals(1, state.getVisibleRefCount());
            Assert.assertTrue(owner.visibleLastFrame);
            assertVisualPadding(map, 0, 0, 0, 144);
            float[] overhang = queuedTile(queue);
            animation.setFrame(16, 16, 2);
            Assert.assertFalse(map.visualBoundsDirty);
            Assert.assertEquals(TileChunk.DirtyState.CLEAN, owner.dirtyState);
            world.process();
            Assert.assertArrayEquals(overhang, queuedTile(queue), 0);
            map.markAllChunksContentDirty();
            world.process();
            Assert.assertArrayEquals(overhang, queuedTile(queue), 0);

            animation.setFrame(16, 16, 0);
            world.process();
            assertVisualPadding(map, 0, 0, 0, 0);
            Assert.assertEquals(0, queue.size);
            Assert.assertFalse(owner.visibleLastFrame);
            animation.setFrame(16, 16, 1);
            world.process();
            Assert.assertArrayEquals(overhang, queuedTile(queue), 0);
            animation.stop(16, 16);
            world.process();
            Assert.assertEquals(0, queue.size);
            animation.play(16, 16).setFrame(16, 16, 1);
            world.process();
            Assert.assertArrayEquals(overhang, queuedTile(queue), 0);
        } finally {
            world.dispose();
        }
    }

    private static float[] queuedTile(FrameRenderQueue queue) {
        Assert.assertEquals(1, queue.size);
        return new float[]{queue.textureHandle[0], queue.x1[0], queue.y1[0], queue.x2[0], queue.y2[0],
                queue.x3[0], queue.y3[0], queue.x4[0], queue.y4[0], queue.u1[0], queue.u2[0]};
    }

    @Test
    public void profileVisualPaddingKeepsChunkVisibleWhenViewOnlyOverlapsSprite() {
        RuntimeTilesetProfile profile = profile(
                1,
                RuntimeTilesetAnchor.TOP_CENTER,
                256,
                128,
                0,
                0,
                games.pixscape.runtime.tiled.TiledProjection.ISO
        );
        Fixture fixture = createProfilePlacementFixture(
                profilesWith(profile),
                games.pixscape.runtime.tiled.TiledProjection.ISO,
                256,
                128,
                256,
                512,
                1,
                TileTransformFlags.NONE,
                32f,
                32f,
                228f,
                -100f
        );

        fixture.world.process();

        Assert.assertEquals("View overlapping only the sprite should still render the tile", 1, fixture.drawList.size);
        Assert.assertTrue("Profile-expanded overlap should keep the owning chunk visible", fixture.tiledSync.getVisibleChunkCount() >= 1);
        assertVisualPadding(fixture.map, 0f, 0f, 0f, 384f);
    }

    @Test
    public void transformFlagsStillApplyAfterProfilePlacement() {
        RuntimeTilesetProfile profile = profile(
                1,
                RuntimeTilesetAnchor.BOTTOM_CENTER,
                256,
                128,
                0,
                0,
                games.pixscape.runtime.tiled.TiledProjection.ISO
        );
        Fixture fixture = createProfilePlacementFixture(
                profilesWith(profile),
                games.pixscape.runtime.tiled.TiledProjection.ISO,
                256,
                128,
                256,
                512,
                1,
                TileTransformFlags.FLIP_H
        );

        fixture.world.process();

        float[] expected = new float[8];
        games.pixscape.runtime.tiled.TileQuadTransforms.buildSpriteQuad(
                fixture.map,
                0,
                0,
                256,
                512,
                profile,
                TileTransformFlags.FLIP_H,
                expected
        );
        assertRefQuad(fixture.tiledState, refFor(fixture.map, 0, 0), expected);
    }

    private static Fixture createSingleChunkFixture() {
        OrthographicCamera camera = new OrthographicCamera(32f, 32f);
        camera.position.set(16f, 16f, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;

        DrawList drawList = new DrawList(256);
        RenderStats stats = new RenderStats();

        CountingAtlasRuntimeService atlas = new CountingAtlasRuntimeService();

        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                topCenterProfiles(
                        16,
                        16,
                        games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                        1,
                        2,
                        3
                )
        );

        World world = new World(new WorldConfigurationBuilder()
                .with(
                        tiledSync,
                        new RenderBuildDrawListSystem(new DynamicEntityRenderState(64), tiledState, layerState, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList)
                )
                .build());

        Entity layerEntity = world.createEntity();
        LayerComponent layer = layerEntity.edit().create(LayerComponent.class);
        layer.layerIndex = 0;

        TiledLayerComponent tiled = createTiledMapEntity(world, layer.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiled.atlasTag = "main";

        TiledLayerData map = new TiledLayerData(2, 2, 16, 16, 2);
        map.setTile(0, 0, 1);
        map.setTile(1, 0, 0);
        map.setTile(0, 1, 99);
        map.setTile(1, 1, 2);
        tiled.data = map;

        return new Fixture(world, camera, tiledState, drawList, atlas, map, tiledSync, stats);
    }

    private static Fixture createTwoChunksFixture() {
        OrthographicCamera camera = new OrthographicCamera(32f, 32f);
        camera.position.set(16f, 16f, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;

        DrawList drawList = new DrawList(256);
        RenderStats stats = new RenderStats();

        CountingAtlasRuntimeService atlas = new CountingAtlasRuntimeService();

        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                topCenterProfiles(
                        16,
                        16,
                        games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                        1,
                        2
                )
        );

        World world = new World(new WorldConfigurationBuilder()
                .with(
                        tiledSync,
                        new RenderBuildDrawListSystem(new DynamicEntityRenderState(64), tiledState, layerState, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList)
                )
                .build());

        Entity layerEntity = world.createEntity();
        LayerComponent layer = layerEntity.edit().create(LayerComponent.class);
        layer.layerIndex = 0;

        TiledLayerComponent tiled = createTiledMapEntity(world, layer.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiled.atlasTag = "main";

        TiledLayerData map = new TiledLayerData(4, 2, 16, 16, 2);

        // Left chunk has a single valid tile.
        map.setTile(0, 0, 1);

        // Right chunk has one valid and one invalid tile.
        map.setTile(2, 0, 2);
        map.setTile(3, 0, 99);

        tiled.data = map;

        return new Fixture(world, camera, tiledState, drawList, atlas, map, tiledSync, stats);
    }

    private static Fixture createLargeMapFixture() {
        OrthographicCamera camera = new OrthographicCamera(32f, 32f);
        camera.position.set(16f, 16f, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;

        DrawList drawList = new DrawList(4096);
        RenderStats stats = new RenderStats();
        CountingAtlasRuntimeService atlas = new CountingAtlasRuntimeService();
        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                topCenterProfiles(
                        16,
                        16,
                        games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                        1,
                        2
                )
        );

        World world = new World(new WorldConfigurationBuilder()
                .with(tiledSync,
                        new RenderBuildDrawListSystem(new DynamicEntityRenderState(64), tiledState, layerState, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList))
                .build());

        Entity layerEntity = world.createEntity();
        LayerComponent layer = layerEntity.edit().create(LayerComponent.class);
        layer.layerIndex = 0;

        TiledLayerComponent tiled = createTiledMapEntity(world, layer.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiled.atlasTag = "main";

        TiledLayerData map = new TiledLayerData(10, 10, 16, 16, 2);
        map.setTile(0, 0, 1);
        map.setTile(9, 9, 2);
        tiled.data = map;

        return new Fixture(world, camera, tiledState, drawList, atlas, map, tiledSync, stats);
    }

    private static Fixture createWideSingleChunkFixture() {
        OrthographicCamera camera = new OrthographicCamera(16f, 16f);
        camera.position.set(8f, 8f, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;

        DrawList drawList = new DrawList(256);
        RenderStats stats = new RenderStats();
        CountingAtlasRuntimeService atlas = new CountingAtlasRuntimeService();
        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                topCenterProfiles(
                        16,
                        16,
                        games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                        1,
                        2
                )
        );

        World world = new World(new WorldConfigurationBuilder()
                .with(tiledSync,
                        new RenderBuildDrawListSystem(new DynamicEntityRenderState(64), tiledState, layerState, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList))
                .build());

        Entity layerEntity = world.createEntity();
        LayerComponent layer = layerEntity.edit().create(LayerComponent.class);
        layer.layerIndex = 0;

        TiledLayerComponent tiled = createTiledMapEntity(world, layer.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiled.atlasTag = "main";

        TiledLayerData map = new TiledLayerData(4, 1, 16, 16, 4);
        map.setTile(0, 0, 1);
        map.setTile(3, 0, 2);
        tiled.data = map;

        return new Fixture(world, camera, tiledState, drawList, atlas, map, tiledSync, stats);
    }

    private static Fixture createEmptySingleChunkFixture() {
        OrthographicCamera camera = new OrthographicCamera(16f, 16f);
        camera.position.set(8f, 8f, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;

        DrawList drawList = new DrawList(256);
        RenderStats stats = new RenderStats();
        CountingAtlasRuntimeService atlas = new CountingAtlasRuntimeService();
        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                topCenterProfiles(
                        16,
                        16,
                        games.pixscape.runtime.tiled.TiledProjection.ORTHO,
                        1
                )
        );

        World world = new World(new WorldConfigurationBuilder()
                .with(tiledSync,
                        new RenderBuildDrawListSystem(new DynamicEntityRenderState(64), tiledState, layerState, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList))
                .build());

        Entity layerEntity = world.createEntity();
        LayerComponent layer = layerEntity.edit().create(LayerComponent.class);
        layer.layerIndex = 0;

        TiledLayerComponent tiled = createTiledMapEntity(world, layer.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiled.atlasTag = "main";
        tiled.data = new TiledLayerData(2, 2, 16, 16, 2);

        return new Fixture(world, camera, tiledState, drawList, atlas, tiled.data, tiledSync, stats);
    }

    private static Fixture createIsometricFixture() {
        OrthographicCamera camera = new OrthographicCamera(32f, 32f);
        camera.position.set(16f, 16f, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;

        DrawList drawList = new DrawList(512);
        RenderStats stats = new RenderStats();
        CountingAtlasRuntimeService atlas = new CountingAtlasRuntimeService();
        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                topCenterProfiles(
                        16,
                        16,
                        games.pixscape.runtime.tiled.TiledProjection.ISO,
                        1
                )
        );

        World world = new World(new WorldConfigurationBuilder()
                .with(tiledSync,
                        new RenderBuildDrawListSystem(new DynamicEntityRenderState(64), tiledState, layerState, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList))
                .build());

        Entity layerEntity = world.createEntity();
        LayerComponent layer = layerEntity.edit().create(LayerComponent.class);
        layer.layerIndex = 0;
        TiledLayerComponent tiled = createTiledMapEntity(world, layer.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiled.atlasTag = "main";
        TiledLayerData map = new TiledLayerData(4, 4, 16, 16, 2,
                games.pixscape.runtime.tiled.TiledProjection.ISO);
        map.setTile(1, 1, 1);
        tiled.data = map;

        return new Fixture(world, camera, tiledState, drawList, atlas, map, tiledSync, stats);
    }

    private static Fixture createTallIsometricFixture(float viewportWidth,
                                                      float viewportHeight,
                                                      float cameraX,
                                                      float cameraY,
                                                      int tileX,
                                                      int tileY) {
        OrthographicCamera camera = new OrthographicCamera(viewportWidth, viewportHeight);
        camera.position.set(cameraX, cameraY, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;

        DrawList drawList = new DrawList(20000);
        RenderStats stats = new RenderStats();
        CountingAtlasRuntimeService atlas = new TallCountingAtlasRuntimeService();
        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                topCenterProfiles(
                        64,
                        32,
                        games.pixscape.runtime.tiled.TiledProjection.ISO,
                        1
                )
        );

        World world = new World(new WorldConfigurationBuilder()
                .with(tiledSync,
                        new RenderBuildDrawListSystem(new DynamicEntityRenderState(64), tiledState, layerState, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList))
                .build());

        Entity layerEntity = world.createEntity();
        LayerComponent layer = layerEntity.edit().create(LayerComponent.class);
        layer.layerIndex = 0;

        TiledLayerComponent tiled = createTiledMapEntity(world, layer.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiled.atlasTag = "main";
        TiledLayerData map = new TiledLayerData(100, 100, 64, 32, 16,
                games.pixscape.runtime.tiled.TiledProjection.ISO);
        map.setTile(tileX, tileY, 1);
        tiled.data = map;

        return new Fixture(world, camera, tiledState, drawList, atlas, map, tiledSync, stats);
    }

    private static Fixture createProfilePlacementFixture(RuntimeTilesetProfiles profiles,
                                                         games.pixscape.runtime.tiled.TiledProjection projection,
                                                         int cellWidth,
                                                         int cellHeight,
                                                         int spriteWidth,
                                                         int spriteHeight,
                                                         int tileId,
                                                         byte transformFlags) {
        return createProfilePlacementFixture(
                profiles,
                projection,
                cellWidth,
                cellHeight,
                spriteWidth,
                spriteHeight,
                tileId,
                transformFlags,
                1024f,
                1024f,
                228f,
                264f
        );
    }

    private static Fixture createProfilePlacementFixture(RuntimeTilesetProfiles profiles,
                                                         games.pixscape.runtime.tiled.TiledProjection projection,
                                                         int cellWidth,
                                                         int cellHeight,
                                                         int spriteWidth,
                                                         int spriteHeight,
                                                         int tileId,
                                                         byte transformFlags,
                                                         float viewportWidth,
                                                         float viewportHeight,
                                                         float cameraX,
                                                         float cameraY,
                                                         com.artemis.BaseSystem... preparation) {
        OrthographicCamera camera = new OrthographicCamera(viewportWidth, viewportHeight);
        camera.position.set(cameraX, cameraY, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;

        DrawList drawList = new DrawList(512);
        RenderStats stats = new RenderStats();
        CountingAtlasRuntimeService atlas = new SizedCountingAtlasRuntimeService(spriteWidth, spriteHeight);
        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                profiles);

        World world = new World(new WorldConfigurationBuilder()
                .with(preparation)
                .with(tiledSync,
                        new RenderBuildDrawListSystem(new DynamicEntityRenderState(64), tiledState, layerState, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList))
                .build());

        Entity layerEntity = world.createEntity();
        LayerComponent layer = layerEntity.edit().create(LayerComponent.class);
        layer.layerIndex = 0;

        TiledLayerComponent tiled = createTiledMapEntity(world, layer.layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiled.atlasTag = "main";

        TiledLayerData map = new TiledLayerData(1, 1, cellWidth, cellHeight, 1, projection);
        map.originX = 100f;
        map.originY = 200f;
        map.setTile(0, 0, tileId, transformFlags);
        tiled.data = map;

        return new Fixture(world, camera, tiledState, drawList, atlas, map, tiledSync, stats);
    }

    private static TileChunk findChunk(TiledLayerData map, int cx, int cy) {
        IntMap.Values<TileChunk> values = map.getChunks();
        while (values.hasNext()) {
            TileChunk chunk = values.next();
            if (chunk.chunkX == cx && chunk.chunkY == cy) {
                return chunk;
            }
        }
        throw new AssertionError("Chunk not found: (" + cx + "," + cy + ")");
    }

    private static RuntimeTilesetProfile profile(int tileAssetId,
                                                 RuntimeTilesetAnchor anchor,
                                                 int referenceCellWidth,
                                                 int referenceCellHeight,
                                                 int offsetX,
                                                 int offsetY,
                                                 games.pixscape.runtime.tiled.TiledProjection projection) {
        RuntimeTilesetProfile profile = new RuntimeTilesetProfile();
        profile.tilesetId = 1;
        profile.referenceCellWidth = referenceCellWidth;
        profile.referenceCellHeight = referenceCellHeight;
        profile.projection = projection;
        profile.anchor = anchor;
        profile.offsetX = offsetX;
        profile.offsetY = offsetY;
        profile.renderSize = RuntimeTilesetRenderSize.NATIVE;
        profile.tileAssetIds = new int[]{tileAssetId};
        return profile;
    }

    private static RuntimeTilesetProfiles profilesWith(RuntimeTilesetProfile profile) {
        RuntimeTilesetProfiles profiles = RuntimeTilesetProfiles.empty();
        profiles.add(profile);
        return profiles;
    }

    private static RuntimeTilesetProfiles topCenterProfiles(int referenceCellWidth,
                                                            int referenceCellHeight,
                                                            games.pixscape.runtime.tiled.TiledProjection projection,
                                                            int... tileAssetIds) {
        RuntimeTilesetProfiles profiles = RuntimeTilesetProfiles.empty();
        if (tileAssetIds.length > 0) {
            RuntimeTilesetProfile profile = profile(
                    tileAssetIds[0],
                    RuntimeTilesetAnchor.TOP_CENTER,
                    referenceCellWidth,
                    referenceCellHeight,
                    0,
                    0,
                    projection
            );
            profile.tileAssetIds = tileAssetIds.clone();
            profiles.add(profile);
        }
        return profiles;
    }

    private static float[] expectedProfileQuad(TiledLayerData map,
                                               RuntimeTilesetProfile profile,
                                               int spriteWidth,
                                               int spriteHeight) {
        float[] expected = new float[8];
        TileProfilePlacement.buildSpriteQuad(
                map.tileToWorldX(0, 0),
                map.tileToWorldY(0, 0),
                map.tileWidth,
                map.tileHeight,
                spriteWidth,
                spriteHeight,
                profile,
                expected
        );
        return expected;
    }

    private static int refFor(TiledLayerData map, int gx, int gy) {
        int ref = map.tiledRenderRefForTile(gx, gy);
        Assert.assertTrue("tile should have a render ref", ref >= 0);
        return ref;
    }

    private static int onlyMapEntity(World world) {
        IntBag maps = world.getAspectSubscriptionManager().get(
                Aspect.all(EntityIndexComponent.class, TiledLayerComponent.class)).getEntities();
        Assert.assertEquals(1, maps.size());
        return maps.get(0);
    }

    private static Entity createTiledMapEntity(World world, int layerIndex) {
        Entity mapEntity = world.createEntity();
        EntityIndexComponent index = mapEntity.edit().create(EntityIndexComponent.class);
        index.layerIndex = layerIndex;
        index.zIndex = 0;
        return mapEntity;
    }

    private static boolean containsVisibleRef(TiledRenderState state, int ref) {
        int[] refs = state.getVisibleRefs();
        for (int i = 0; i < state.getVisibleRefCount(); i++) {
            if (refs[i] == ref) return true;
        }
        return false;
    }

    private static void assertRefQuad(TiledRenderState state, int ref, float[] expected) {
        Assert.assertTrue("ref should be enabled", state.enabled[ref]);
        Assert.assertTrue("ref should be visible", state.visible[ref]);
        Assert.assertEquals(expected[0], state.x1[ref], 0.0001f);
        Assert.assertEquals(expected[1], state.y1[ref], 0.0001f);
        Assert.assertEquals(expected[2], state.x2[ref], 0.0001f);
        Assert.assertEquals(expected[3], state.y2[ref], 0.0001f);
        Assert.assertEquals(expected[4], state.x3[ref], 0.0001f);
        Assert.assertEquals(expected[5], state.y3[ref], 0.0001f);
        Assert.assertEquals(expected[6], state.x4[ref], 0.0001f);
        Assert.assertEquals(expected[7], state.y4[ref], 0.0001f);
    }

    private static void assertVisualPadding(TiledLayerData map,
                                            float left,
                                            float right,
                                            float top,
                                            float bottom) {
        Assert.assertEquals(left, map.visualPaddingLeft, 0.0001f);
        Assert.assertEquals(right, map.visualPaddingRight, 0.0001f);
        Assert.assertEquals(top, map.visualPaddingTop, 0.0001f);
        Assert.assertEquals(bottom, map.visualPaddingBottom, 0.0001f);
        Assert.assertFalse("visual padding should be cached after processing", map.visualBoundsDirty);
    }

    private static ParallaxFixture createParallaxFixture(
            games.pixscape.runtime.tiled.TiledProjection projection,
            float parallaxX,
            float parallaxY,
            DisplayOffsetResolverCreator displayOffsetResolverCreator,
            float originX,
            float originY,
            float cameraX,
            float cameraY) {
        OrthographicCamera camera = new OrthographicCamera(32f, 32f);
        camera.position.set(cameraX, cameraY, 0f);

        TiledRenderState tiledState = new TiledRenderState(16);
        FrameRenderQueue frameQueue = new FrameRenderQueue(16);
        LayerStateSOA layerState = new LayerStateSOA(4);
        layerState.enabled[0] = true;
        layerState.parallaxX[0] = parallaxX;
        layerState.parallaxY[0] = parallaxY;
        LayerDisplayOffsetResolver displayOffsetResolver = displayOffsetResolverCreator.create(
                layerState, camera);
        DrawList drawList = new DrawList(32);
        RenderStats stats = new RenderStats();
        CountingAtlasRuntimeService atlas = new CountingAtlasRuntimeService();
        RuntimeTilesetProfiles profiles = topCenterProfiles(16, 16, projection, 1);
        RenderTiledSyncSystem tiledSync = new RenderTiledSyncSystem(
                camera,
                tiledState,
                atlas,
                7,
                null,
                profiles,
                null,
                displayOffsetResolver
        );
        World world = new World(new WorldConfigurationBuilder()
                .with(
                        tiledSync,
                        new RenderBuildDrawListSystem(
                                new DynamicEntityRenderState(16), tiledState, layerState,
                                drawList, stats, 16, -1, -1),
                        new RenderSortSystem(null, tiledState, drawList),
                        new RenderExtractFrameQueueSystem(
                                new DynamicEntityRenderState(16), tiledState, null,
                                displayOffsetResolver, drawList, frameQueue, stats,
                                16, -1, -1)
                )
                .build());

        TiledLayerData firstMap = addParallaxMap(world, 0, originX, originY, projection);
        return new ParallaxFixture(
                world, camera, tiledState, drawList, frameQueue, layerState,
                displayOffsetResolver, firstMap);
    }

    private static TiledLayerData addParallaxMap(World world,
                                                    int layerIndex,
                                                    float originX,
                                                    float originY,
                                                    games.pixscape.runtime.tiled.TiledProjection projection) {
        TiledLayerComponent tiled = createTiledMapEntity(world, layerIndex)
                .edit().create(TiledLayerComponent.class);
        tiled.atlasTag = "main";
        TiledLayerData map = new TiledLayerData(1, 1, 16, 16, 1, projection);
        map.originX = originX;
        map.originY = originY;
        map.setTile(0, 0, 1);
        tiled.data = map;
        return map;
    }

    private interface DisplayOffsetResolverCreator {
        LayerDisplayOffsetResolver create(LayerStateSOA layerState, OrthographicCamera camera);
    }

    private static final class Fixture {
        final World world;
        final OrthographicCamera camera;
        final TiledRenderState tiledState;
        final DrawList drawList;
        final CountingAtlasRuntimeService atlas;
        final TiledLayerData map;
        final RenderTiledSyncSystem tiledSync;
        final RenderStats stats;

        Fixture(World world,
                OrthographicCamera camera,
                TiledRenderState tiledState,
                DrawList drawList,
                CountingAtlasRuntimeService atlas,
                TiledLayerData map,
                RenderTiledSyncSystem tiledSync,
                RenderStats stats) {
            this.world = world;
            this.camera = camera;
            this.tiledState = tiledState;
            this.drawList = drawList;
            this.atlas = atlas;
            this.map = map;
            this.tiledSync = tiledSync;
            this.stats = stats;
        }
    }

    private static final class ParallaxFixture {
        final World world;
        final OrthographicCamera camera;
        final TiledRenderState tiledState;
        final DrawList drawList;
        final FrameRenderQueue frameQueue;
        final LayerStateSOA layerState;
        final LayerDisplayOffsetResolver displayOffsetResolver;
        final TiledLayerData firstMap;

        private ParallaxFixture(World world,
                                OrthographicCamera camera,
                                TiledRenderState tiledState,
                                DrawList drawList,
                                FrameRenderQueue frameQueue,
                                LayerStateSOA layerState,
                                LayerDisplayOffsetResolver displayOffsetResolver,
                                TiledLayerData firstMap) {
            this.world = world;
            this.camera = camera;
            this.tiledState = tiledState;
            this.drawList = drawList;
            this.frameQueue = frameQueue;
            this.layerState = layerState;
            this.displayOffsetResolver = displayOffsetResolver;
            this.firstMap = firstMap;
        }
    }

    private static class CountingAtlasRuntimeService extends AtlasRuntimeService {
        int resolveCalls = 0;

        @Override
        public AtlasAssetBinding resolveBinding(int assetId, String tag) {
            resolveCalls++;
            if (assetId == 1 || assetId == 2 || assetId == 3) {
                return AtlasBindingTestFactory.single(
                        assetId,
                        "tile-" + assetId,
                        0f,
                        0f,
                        1f,
                        1f,
                        200 + assetId,
                        16,
                        16
                );
            }
            return null;
        }
    }

    private static final class TallCountingAtlasRuntimeService extends CountingAtlasRuntimeService {
        @Override
        public AtlasAssetBinding resolveBinding(int assetId, String tag) {
            resolveCalls++;
            if (assetId == 1) {
                return AtlasBindingTestFactory.single(
                        assetId,
                        "tall-tile",
                        0f,
                        0f,
                        1f,
                        1f,
                        301,
                        64,
                        128
                );
            }
            return null;
        }
    }

    private static final class SizedCountingAtlasRuntimeService extends CountingAtlasRuntimeService {
        private final int spriteWidth;
        private final int spriteHeight;
        int secondHeight, resources;

        @Override
        public int publicationRevision(String tag) {
            return resources;
        }

        private SizedCountingAtlasRuntimeService(int spriteWidth, int spriteHeight) {
            this.spriteWidth = spriteWidth;
            this.spriteHeight = spriteHeight;
        }

        @Override
        public AtlasAssetBinding resolveBinding(int assetId, String tag) {
            resolveCalls++;
            if (assetId == 2 && secondHeight > 0)
                return AtlasBindingTestFactory.single(2, "frame-2", 0, 0, 1, 1, 402, spriteWidth, secondHeight);
            if (assetId == 1) {
                return AtlasBindingTestFactory.single(
                        assetId,
                        "tile-" + assetId,
                        0f,
                        0f,
                        1f,
                        1f,
                        400 + assetId,
                        spriteWidth,
                        spriteHeight
                );
            }
            return null;
        }
    }

    @Test
    public void cameraRollExpandsTheChunkWindowWithoutRecompilingTiles() {
        for (games.pixscape.runtime.tiled.TiledProjection projection : new games.pixscape.runtime.tiled.TiledProjection[]{
                games.pixscape.runtime.tiled.TiledProjection.ORTHO, games.pixscape.runtime.tiled.TiledProjection.ISO}) {
            ParallaxFixture f = createParallaxFixture(projection, .5f, 1f, RUNTIME_DISPLAY_OFFSETS,
                    32, 54, 64, 0);
            try {
                f.camera.viewportWidth = 160;
                f.camera.viewportHeight = 32;
                f.world.process();
                Assert.assertEquals(0, f.frameQueue.size);
                f.camera.rotate(90);
                f.world.process();
                Assert.assertEquals(1, f.frameQueue.size);
                RenderTiledSyncSystem sync = f.world.getSystem(RenderTiledSyncSystem.class);
                int builds = sync.persistentChunkCompilationCount();
                f.camera.rotate(-90);
                f.world.process();
                Assert.assertEquals(0, f.frameQueue.size);
                f.camera.rotate(-90);
                f.world.process();
                Assert.assertEquals(1, f.frameQueue.size);
                Assert.assertEquals(builds, sync.persistentChunkCompilationCount());
            } finally {
                f.world.dispose();
            }
        }
    }

}
