package games.pixscape.runtime.system;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.GdxNativesLoader;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.animation.AnimationClipDefData;
import games.pixscape.runtime.animation.AnimationDefData;
import games.pixscape.runtime.service.AnimationRegistry;
import games.pixscape.runtime.service.AtlasAssetBinding;
import games.pixscape.runtime.service.AtlasBindingTestFactory;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.component.light.ConeLightComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.render.lighting.LightingAdmissionException;
import games.pixscape.runtime.render.lighting.LightingCoordinates;
import games.pixscape.runtime.spatial.ActorSpatialRectangleData;
import games.pixscape.runtime.spatial.ActorSpatialRectangles;
import games.pixscape.runtime.service.Box2dWorldService;
import games.pixscape.runtime.service.IdentityRegistry;
import games.pixscape.runtime.service.PhysicsService;
import org.junit.*;

import java.lang.reflect.Proxy;

public class DynamicEntityRenderStateSystemTest {
    private GL20 previousGl;
    private Graphics previousGraphics;

    @BeforeClass
    public static void loadGdxNatives() {
        GdxNativesLoader.load();
    }

    @Before
    public void installGlProxy() {
        previousGl = Gdx.gl;
        previousGraphics = Gdx.graphics;
        Gdx.gl = (GL20) Proxy.newProxyInstance(
                GL20.class.getClassLoader(),
                new Class[]{GL20.class},
                (proxy, method, args) -> defaultValue(method.getReturnType())
        );
        Gdx.graphics = (Graphics) Proxy.newProxyInstance(
                Graphics.class.getClassLoader(),
                new Class[]{Graphics.class},
                (proxy, method, args) -> defaultValue(method.getReturnType())
        );
    }

    @After
    public void restoreGlProxy() {
        Gdx.gl = previousGl;
        Gdx.graphics = previousGraphics;
    }

    @Test
    public void classicTakeoffKeepsPhysicalXYAndGroundPoseFixed() {
        var state = new DynamicEntityRenderState(4);
        var queue = new FrameRenderQueue(4);
        var dirty = new DirtyTrackerSystem(16);
        var world = new World(new WorldConfigurationBuilder()
                .with(dirty, new GameObjectHierarchySystem(), new UpdateWorldGeometrySystem(),
                        new RenderSpriteSyncSystem(state), new GameObjectCompositionSystem(state),
                        new LightingGeometrySystem(state, new TiledRenderState(4), queue, new LayerStateSOA(1)),
                        new DirtyFlushSystem()).build());
        var ids = new IdentityRegistry();
        ids.bind(world, new SceneMetaRuntime());
        try {
            int root = world.create();
            ids.ensureStableId(root);
            world.getMapper(GameObjectComponent.class).create(root);
            world.getMapper(EntityIndexComponent.class).create(root);
            var parent = world.getMapper(TransformComponent.class).create(root);
            parent.rotationRad = .61f;
            parent.scaleX = parent.scaleY = 2;
            int e = createRenderableSprite(world);
            ids.ensureStableId(e);
            world.getMapper(GameObjectMemberComponent.class).create(e).parentStableId = ids.getStableId(root);
            var pose = world.getMapper(TransformComponent.class).get(e);
            pose.rotationRad = -.2f;
            pose.scaleX = -.75f;
            var a = world.getMapper(SurfaceLightingComponent.class).create(e);
            a.anchorU = .2f;
            a.anchorV = .25f;
            a.shadowCaster = true;
            world.process();
            int slot = state.renderSlotForEntity(e);
            float[] x = {state.x1[slot], state.x2[slot], state.x3[slot], state.x4[slot]};
            float[] y = {state.y1[slot], state.y2[slot], state.y3[slot], state.y4[slot]};
            var box = world.getMapper(AABBComponent.class).get(e);
            float bottom = box.minY, top = box.maxY;
            var caster = queue.lighting.casters.first();
            float[] base = caster.surface.vertices.clone();
            float minX = caster.minX, maxX = caster.maxX, minY = caster.minY, maxY = caster.maxY;
            float minZ = caster.minZ, maxZ = caster.maxZ;
            float eps = .0001f;
            for (int cycle = 0; cycle < 10; cycle++) {
                for (float height : new float[]{0, 50, 150, 150, 0, -20, 0}) {
                    if (a.altitude != height) {
                        a.altitude = height;
                        dirty.geometry(e, GeometryDirty.POSITION);
                    }
                    world.process();
                    Assert.assertEquals(-5, pose.x, 0);
                    Assert.assertEquals(-5, pose.y, 0);
                    Assert.assertEquals(bottom + height, box.minY, eps);
                    Assert.assertEquals(top + height, box.maxY, eps);
                    Assert.assertArrayEquals(x, new float[]{state.x1[slot], state.x2[slot], state.x3[slot], state.x4[slot]}, eps);
                    float[] actual = {state.y1[slot], state.y2[slot], state.y3[slot], state.y4[slot]};
                    for (int i = 0; i < 4; i++) {
                        Assert.assertEquals(y[i] + height, actual[i], eps);
                    }
                    caster = queue.lighting.casters.first();
                    Assert.assertSame(queue.lighting.entities.get(e), caster.surface);
                    Assert.assertNull(caster.surface.shadowVertices);
                    Assert.assertEquals(minX, caster.minX, eps);
                    Assert.assertEquals(maxX, caster.maxX, eps);
                    Assert.assertEquals(minY, caster.minY, eps);
                    Assert.assertEquals(maxY, caster.maxY, eps);
                    Assert.assertEquals(minZ + height, caster.minZ, eps);
                    Assert.assertEquals(maxZ + height, caster.maxZ, eps);
                    for (int i = 0; i < base.length; i++) {
                        Assert.assertEquals(base[i] + (i % 8 == 2 ? height : 0), caster.surface.vertices[i], eps);
                    }
                }
            }
            var rectangles = new ActorSpatialRectangles();
            rectangles.staticRectangle = new ActorSpatialRectangleData();
            world.getMapper(SpatialRepresentationComponent.class).create(e).rectangles = rectangles;
            a.altitude = 150;
            dirty.geometry(e, GeometryDirty.POSITION);
            world.process();
            for (int owner : new int[]{root, e}) {
                world.getMapper(SpatialFootprintComponent.class).create(owner).altitude = 40;
                world.process();
                Assert.assertEquals(y[0], state.y1[slot], eps);
                Assert.assertNotNull(queue.lighting.casters.first().surface.actorShadowRectangle);
                world.getMapper(SpatialFootprintComponent.class).remove(owner);
                world.process();
                Assert.assertEquals(y[0] + 150, state.y1[slot], eps);
                Assert.assertNull(queue.lighting.casters.first().surface.actorShadowRectangle);
            }
        } finally {
            ids.bind(null, null);
            world.dispose();
        }
    }

    @Test
    public void groundFollowsAllTransformedCornersUntilAnAncestorAcquiresAFootprint() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(4);
        FrameRenderQueue queue = new FrameRenderQueue(4);
        LightingGeometrySystem lighting = new LightingGeometrySystem(state, new TiledRenderState(4), queue, new LayerStateSOA(1));
        GameObjectCompositionSystem composition = new GameObjectCompositionSystem(state);
        DirtyTrackerSystem dirty = new DirtyTrackerSystem(16);
        World world = new World(new WorldConfigurationBuilder()
                .with(dirty, new GameObjectHierarchySystem(16), new UpdateWorldGeometrySystem(),
                        new RenderSpriteSyncSystem(state), composition, lighting, new DirtyFlushSystem()).build());
        IdentityRegistry identities = new IdentityRegistry();
        try {
            SceneMetaRuntime meta = new SceneMetaRuntime();
            meta.nextEntityStableId = 100;
            identities.bind(world, meta);
            world.getMapper(LayerComponent.class).create(world.create()).spatialEnabled = true;
            int root = world.create();
            world.getMapper(PixscapeIdentityComponent.class).create(root).stableId = 10;
            world.getMapper(GameObjectComponent.class).create(root);
            world.getMapper(EntityIndexComponent.class).create(root);
            TransformComponent parent = world.getMapper(TransformComponent.class).create(root);
            parent.x = -123.125f;
            parent.y = 31.5f;
            parent.rotationRad = .61f;
            parent.scaleX = parent.scaleY = 2;
            int child = createRenderableSprite(world);
            world.getMapper(PixscapeIdentityComponent.class).create(child).stableId = 11;
            world.getMapper(GameObjectMemberComponent.class).create(child).parentStableId = 10;
            TransformComponent t = world.getMapper(TransformComponent.class).get(child);
            t.originX = 7.5f;
            t.originY = 1.25f;
            t.rotationRad = -.2f;
            t.scaleX = .75f;
            t.scaleY = 1.5f;
            QuadDeformComponent deform = world.getMapper(QuadDeformComponent.class).create(child);
            deform.trX = 2.5f;
            deform.blY = -.75f;
            ActorSpatialRectangles rectangles = new ActorSpatialRectangles();
            rectangles.staticRectangle = new ActorSpatialRectangleData();
            world.getMapper(SpatialRepresentationComponent.class).create(child).rectangles = rectangles;
            SurfaceLightingComponent a = world.getMapper(SurfaceLightingComponent.class).create(child);
            a.surface = SurfaceLightingComponent.Surface.GROUND;
            a.altitude = 42.375f;
            a.anchorU = .95f;
            a.anchorV = .25f;
            identities.rebuild();
            world.process();
            Assert.assertEquals(-1, composition.spatialOwner(child));
            int slot = state.renderSlotForEntity(child);
            float[] x = {state.x1[slot], state.x2[slot], state.x3[slot], state.x4[slot]};
            float[] y = {state.y1[slot], state.y2[slot], state.y3[slot], state.y4[slot]};
            Assert.assertTrue(x[0] < -100);
            Assert.assertNotEquals(x[0], x[1], .01f);
            float[] v = queue.lighting.entities.get(child).vertices;
            int[] corners = {0, 1, 2, 0, 2, 3};
            for (int i = 0; i < corners.length; i++) {
                int o = i * 8;
                Assert.assertEquals(a.altitude, v[o + 2], 0);
                Assert.assertEquals(x[corners[i]], LightingCoordinates.screenX(v[o], v[o + 1]), .0001f);
                Assert.assertEquals(y[corners[i]], LightingCoordinates.screenY(v[o], v[o + 1], v[o + 2]), .0001f);
            }
            world.getMapper(SpatialFootprintComponent.class).create(root);
            composition.refreshSpatialOwners(root);
            dirty.order(root);
            Assert.assertEquals(root, composition.spatialOwner(child));
            for (Runnable pass : new Runnable[]{lighting::prepareRuntimeAvailability, world::process}) {
                LightingAdmissionException error = Assert.assertThrows(LightingAdmissionException.class, pass::run);
                Assert.assertTrue(error.getMessage(), error.getMessage().contains("stableId 11"));
                Assert.assertTrue(error.getMessage(), error.getMessage().contains("Spatial owner " + root));
            }
            Assert.assertEquals(SurfaceLightingComponent.Surface.GROUND, a.surface);
        } finally {
            identities.bind(null, null);
            world.dispose();
        }
    }

    @Test
    public void parentedSpritePublishesResolvedWorldPoseWithoutRenderGrouping() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(4);
        GameObjectHierarchySystem hierarchy = new GameObjectHierarchySystem(16);
        World world = new World(new WorldConfigurationBuilder()
                .with(new DirtyTrackerSystem(16), hierarchy,
                        new UpdateWorldGeometrySystem(),
                        new RenderSpriteSyncSystem(state), new DirtyFlushSystem())
                .build());
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 10;
        IdentityRegistry identities = new IdentityRegistry();
        identities.bind(world, meta);

        int root = world.create();
        world.getMapper(PixscapeIdentityComponent.class).create(root).stableId = 1;
        world.getMapper(GameObjectComponent.class).create(root);
        world.getMapper(EntityIndexComponent.class).create(root);
        TransformComponent rootTransform = world.getMapper(TransformComponent.class).create(root);
        rootTransform.x = 10f;
        rootTransform.y = 20f;
        rootTransform.rotationRad = (float) (Math.PI * 0.5);
        rootTransform.scaleX = rootTransform.scaleY = 2f;

        int child = createRenderableSprite(world);
        world.getMapper(PixscapeIdentityComponent.class).create(child).stableId = 2;
        world.getMapper(GameObjectMemberComponent.class).create(child).parentStableId = 1;
        TransformComponent local = world.getMapper(TransformComponent.class).get(child);
        local.x = 3f;
        local.y = 0f;
        local.rotationRad = 0f;
        local.scaleX = local.scaleY = 1f;

        world.process();

        int slot = state.renderSlotForEntity(child);
        Assert.assertEquals(10f, state.x1[slot], 0.0001f);
        Assert.assertEquals(26f, state.y1[slot], 0.0001f);
        Assert.assertEquals(-10f, state.x2[slot], 0.0001f);
        Assert.assertEquals(26f, state.y2[slot], 0.0001f);
        Assert.assertEquals(-10f, state.x3[slot], 0.0001f);
        Assert.assertEquals(46f, state.y3[slot], 0.0001f);
        Assert.assertEquals(10f, state.x4[slot], 0.0001f);
        Assert.assertEquals(46f, state.y4[slot], 0.0001f);
        Assert.assertEquals(3f, local.x, 0f);
        Assert.assertEquals(0f, local.y, 0f);

        identities.bind(null, null);
        world.dispose();
    }

    @Test
    public void spriteSyncPublishesDeformedCornersInRenderOrder() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(4);
        World world = new World(new WorldConfigurationBuilder()
                .with(
                        new DirtyTrackerSystem(16),
                        new UpdateWorldGeometrySystem(),
                        new RenderSpriteSyncSystem(state),
                        new DirtyFlushSystem()
                )
                .build());

        int entity = createRenderableSprite(world);
        QuadDeformComponent deform = world.getMapper(QuadDeformComponent.class).create(entity);
        deform.blX = 1f;
        deform.brY = 2f;
        deform.trX = 3f;
        deform.trY = 4f;
        deform.tlX = -2f;
        deform.tlY = 1f;

        world.process();

        int renderSlot = state.renderSlotForEntity(entity);
        Assert.assertNotEquals(DynamicEntityRenderState.NO_SLOT, renderSlot);
        Assert.assertEquals(-4f, state.x1[renderSlot], 0.0001f);
        Assert.assertEquals(-5f, state.y1[renderSlot], 0.0001f);
        Assert.assertEquals(-7f, state.x2[renderSlot], 0.0001f);
        Assert.assertEquals(6f, state.y2[renderSlot], 0.0001f);
        Assert.assertEquals(8f, state.x3[renderSlot], 0.0001f);
        Assert.assertEquals(9f, state.y3[renderSlot], 0.0001f);
        Assert.assertEquals(5f, state.x4[renderSlot], 0.0001f);
        Assert.assertEquals(-3f, state.y4[renderSlot], 0.0001f);
    }

    @Test
    public void cullingUpdatesDenseRenderSlotWhenEntityIdDiffersFromSlot() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(4);
        OrthographicCamera camera = new OrthographicCamera(100f, 100f);
        camera.position.set(0f, 0f, 0f);

        World world = new World(new WorldConfigurationBuilder()
                .with(new CullingSystem(camera, state))
                .build());

        state.acquireSlotForEntity(1000);
        int entity = world.create();
        AABBComponent aabb = world.getMapper(AABBComponent.class).create(entity);
        aabb.minX = -1f;
        aabb.minY = -1f;
        aabb.maxX = 1f;
        aabb.maxY = 1f;
        VisibilityComponent visibility = world.getMapper(VisibilityComponent.class).create(entity);

        int renderSlot = state.acquireSlotForEntity(entity);
        state.kind[renderSlot] = RenderKind.SPRITE;
        state.enabled[renderSlot] = true;
        state.visible[renderSlot] = false;

        world.process();

        Assert.assertNotEquals(entity, renderSlot);
        Assert.assertTrue(state.visible[renderSlot]);
        Assert.assertTrue(visibility.inView);
        Assert.assertFalse(visibility.culledByFrustum);
    }

    @Test
    public void parallaxWritesOffsetByDenseRenderSlot() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(4);
        LayerStateSOA layers = new LayerStateSOA(4);
        layers.enabled[2] = true;
        layers.parallaxX[2] = 0.5f;
        layers.parallaxY[2] = 0.25f;
        OrthographicCamera camera = new OrthographicCamera(100f, 100f);
        camera.position.set(20f, 40f, 0f);

        World world = new World(new WorldConfigurationBuilder()
                .with(new ParallaxDisplaySystem(state, layers, camera))
                .build());

        state.acquireSlotForEntity(1000);
        int entity = world.create();
        world.getMapper(OrientedBoundsComponent.class).create(entity);
        world.getMapper(RenderMaterialComponent.class).create(entity);
        world.getMapper(EntityIndexComponent.class).create(entity);
        world.getMapper(VisibilityComponent.class).create(entity);
        TextureRegionComponent region = world.getMapper(TextureRegionComponent.class).create(entity);
        region.valid = true;

        int renderSlot = state.acquireSlotForEntity(entity);
        state.kind[renderSlot] = RenderKind.SPRITE;
        state.enabled[renderSlot] = true;
        state.layerIndex[renderSlot] = 2;

        world.process();

        Assert.assertNotEquals(entity, renderSlot);
        Assert.assertEquals(10f, state.offsetX[renderSlot], 0.0001f);
        Assert.assertEquals(30f, state.offsetY[renderSlot], 0.0001f);
    }

    @Test
    public void authoredPhysicsBodyUsesSceneParallaxInsteadOfOwningLayerParallax() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(4);
        LayerStateSOA layers = new LayerStateSOA(2);
        layers.enabled[0] = true;
        layers.parallaxX[0] = 0.5f;
        layers.parallaxY[0] = 0.25f;
        layers.physicsParallaxX = 0.8f;
        layers.physicsParallaxY = 0.6f;
        OrthographicCamera camera = new OrthographicCamera(100f, 100f);
        camera.position.set(20f, 40f, 0f);

        World world = new World(new WorldConfigurationBuilder()
                .with(new ParallaxDisplaySystem(state, layers, camera))
                .build());

        int ordinary = createParallaxRenderable(world, state, 0, false);
        int physical = createParallaxRenderable(world, state, 0, true);

        world.process();

        int ordinarySlot = state.renderSlotForEntity(ordinary);
        int physicalSlot = state.renderSlotForEntity(physical);
        Assert.assertEquals(10f, state.offsetX[ordinarySlot], 0.0001f);
        Assert.assertEquals(30f, state.offsetY[ordinarySlot], 0.0001f);
        Assert.assertEquals(4f, state.offsetX[physicalSlot], 0.0001f);
        Assert.assertEquals(16f, state.offsetY[physicalSlot], 0.0001f);
    }

    @Test
    public void authoredPhysicsBodiesInDifferentLayersShareSceneParallax() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(4);
        LayerStateSOA layers = new LayerStateSOA(2);
        layers.enabled[0] = true;
        layers.enabled[1] = true;
        layers.parallaxX[0] = 0.25f;
        layers.parallaxY[0] = 0.5f;
        layers.parallaxX[1] = 1.5f;
        layers.parallaxY[1] = 1.25f;
        layers.physicsParallaxX = 0.75f;
        layers.physicsParallaxY = 0.8f;
        OrthographicCamera camera = new OrthographicCamera(100f, 100f);
        camera.position.set(20f, 40f, 0f);

        World world = new World(new WorldConfigurationBuilder()
                .with(new ParallaxDisplaySystem(state, layers, camera))
                .build());

        int first = createParallaxRenderable(world, state, 0, true);
        int second = createParallaxRenderable(world, state, 1, true);

        world.process();

        int firstSlot = state.renderSlotForEntity(first);
        int secondSlot = state.renderSlotForEntity(second);
        Assert.assertEquals(state.offsetX[firstSlot], state.offsetX[secondSlot], 0.0001f);
        Assert.assertEquals(state.offsetY[firstSlot], state.offsetY[secondSlot], 0.0001f);
        Assert.assertEquals(5f, state.offsetX[firstSlot], 0.0001f);
        Assert.assertEquals(8f, state.offsetY[firstSlot], 0.0001f);
    }

    @Test
    public void addingAndRemovingPhysicsPreservesSpriteRenderDomainRecord() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(4);
        TiledRenderState tiledState = new TiledRenderState(4);
        LayerStateSOA layers = new LayerStateSOA(1);
        layers.enabled[0] = true;
        DrawList drawList = new DrawList(4);
        RenderStats stats = new RenderStats();
        OrthographicCamera camera = new OrthographicCamera(100f, 100f);
        camera.position.set(0f, 0f, 0f);
        Box2dWorldService box2d = new Box2dWorldService(100f, new Vector2(0f, -9.8f));

        World world = new World(new WorldConfigurationBuilder()
                .with(
                        new DirtyTrackerSystem(64),
                        new Box2dSyncSystem(box2d),
                        new UpdateWorldGeometrySystem(),
                        new RenderSpriteSyncSystem(state),
                        new CullingSystem(camera, state),
                        new RenderBuildDrawListSystem(state, tiledState, layers, drawList, stats, 64, -1, -1),
                        new RenderSortSystem(state, tiledState, drawList),
                        new DirtyFlushSystem()
                )
                .build());
        PhysicsService physics = new PhysicsService(world, box2d, new games.pixscape.runtime.loading.SceneMetaRuntime());

        int entity = createRenderableSprite(world);
        world.process();
        assertOnlySpriteIsDrawable(entity, state, drawList);

        state.releaseSlotForEntity(entity);
        physics.ensurePhysics(entity);
        world.process();
        assertOnlySpriteIsDrawable(entity, state, drawList);

        var animation = world.getMapper(AnimationComponent.class).create(entity);
        animation.reference = new games.pixscape.runtime.animation.AnimationReference(128, 170, 64, 12);
        var bodies = world.getMapper(games.pixscape.runtime.component.physics.PhysicsRuntimeBodyComponent.class);
        var fixture = bodies.get(entity).body.getFixtureList().first();
        AnimationSystem.publish(entity, animation, world.getMapper(TextureRegionComponent.class).get(entity),
                world.getMapper(RenderMaterialComponent.class).get(entity), world.getSystem(DirtyTrackerSystem.class),
                null, 384, 192, 0, 0, 1, 1, 7, 160f, 12f, false, true);
        world.process();
        Assert.assertSame(fixture, bodies.get(entity).body.getFixtureList().first());
        Assert.assertEquals(30, state.x3[0] - state.x1[0], .001f);
        world.getMapper(AnimationComponent.class).remove(entity);
        physics.removePhysics(entity);
        world.process();
        assertOnlySpriteIsDrawable(entity, state, drawList);

        world.dispose();
        box2d.dispose();
    }

    @Test
    public void classicLayerMixedSpritesAndLightsReachPipelineInAuthoredZOrder() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(8);
        TiledRenderState tiledState = new TiledRenderState(1);
        LayerStateSOA layers = new LayerStateSOA(1);
        layers.enabled[0] = true;
        DrawList drawList = new DrawList(8);
        RenderStats stats = new RenderStats();

        World world = new World(new WorldConfigurationBuilder()
                .with(
                        new DirtyTrackerSystem(32),
                        new UpdateWorldGeometrySystem(),
                        new RenderSpriteSyncSystem(state),
                        new RenderBuildDrawListSystem(
                                state, tiledState, layers, drawList, stats, 32, -1, -1),
                        new RenderSortSystem(state, tiledState, drawList),
                        new DirtyFlushSystem()
                )
                .build());

        int point = createRenderableLight(world, false, 2);
        int sprite = createRenderableSprite(world);
        world.getMapper(EntityIndexComponent.class).get(sprite).zIndex = 1;
        int cone = createRenderableLight(world, true, 3);
        world.process();

        Assert.assertEquals(3, drawList.size);
        Assert.assertEquals(sprite, state.entityIdForSlot(drawList.get(0)));
        Assert.assertEquals(point, state.entityIdForSlot(drawList.get(1)));
        Assert.assertEquals(cone, state.entityIdForSlot(drawList.get(2)));
        Assert.assertNotEquals(DynamicEntityRenderState.NO_SLOT, state.renderSlotForEntity(point));
        Assert.assertNotEquals(DynamicEntityRenderState.NO_SLOT, state.renderSlotForEntity(cone));
        world.dispose();
    }

    @Test
    public void indexedSpriteOrderChangeReachesDrawListAfterSystemsUpdate() {
        DynamicEntityRenderState state = new DynamicEntityRenderState(4);
        TiledRenderState tiled = new TiledRenderState(1);
        LayerStateSOA layers = new LayerStateSOA(1);
        layers.enabled[0] = true;
        DrawList drawList = new DrawList(4);
        DirtyTrackerSystem dirty = new DirtyTrackerSystem(16);
        World world = new World(new WorldConfigurationBuilder()
                .with(dirty, new UpdateWorldGeometrySystem(),
                        new RenderSpriteSyncSystem(state),
                        new RenderBuildDrawListSystem(state, tiled, layers, drawList,
                                new RenderStats(), 16, -1, -1),
                        new RenderSortSystem(state, tiled, drawList),
                        new DirtyFlushSystem())
                .build());
        int first = createRenderableSprite(world);
        int second = createRenderableSprite(world);
        world.getMapper(EntityIndexComponent.class).get(first).zIndex = 1;
        world.getMapper(EntityIndexComponent.class).get(second).zIndex = 2;
        world.process();
        Assert.assertEquals(first, state.entityIdForSlot(drawList.get(0)));

        world.getMapper(EntityIndexComponent.class).get(first).zIndex = 3;
        dirty.order(first);
        world.process();

        Assert.assertEquals(second, state.entityIdForSlot(drawList.get(0)));
        Assert.assertEquals(first, state.entityIdForSlot(drawList.get(1)));
        Assert.assertFalse(world.getMapper(LayerComponent.class).has(first));
        world.dispose();
    }

    private static AnimationDefData definition(int id, String name, float anchor, boolean mirror) {
        AnimationDefData data = new AnimationDefData();
        data.assetId = id;
        data.name = name;
        data.currentClip = "right";
        data.frameCount = 2;
        for (String key : new String[]{"right", "left", "shift"}) {
            AnimationClipDefData clip = new AnimationClipDefData();
            clip.name = key;
            clip.anchorX = anchor + ("shift".equals(key) ? 5 : 0);
            clip.anchorY = 12f;
            clip.flipX = mirror && "left".equals(key);
            clip.end = 1;
            data.clips.add(clip);
        }
        return data;
    }

    @Test
    public void changingFrameUnderRotatedParentPreservesSupportAndChildWorldPose() {
        for (float scale : new float[]{.5f, 2f}) {
            var state = new DynamicEntityRenderState(8);
            var dirty = new DirtyTrackerSystem(16);
            var hierarchy = new GameObjectHierarchySystem(16);
            var world = new World(new WorldConfigurationBuilder().with(dirty, hierarchy,
                    new UpdateWorldGeometrySystem(), new RenderSpriteSyncSystem(state), new DirtyFlushSystem()).build());
            var identities = new IdentityRegistry();
            identities.bind(world, new SceneMetaRuntime());
            try {
                int root = world.create();
                identities.ensureStableId(root);
                world.getMapper(GameObjectComponent.class).create(root);
                world.getMapper(EntityIndexComponent.class).create(root);
                var parent = world.getMapper(TransformComponent.class).create(root);
                parent.rotationRad = .61f;
                parent.x = 280;
                parent.y = -10;
                parent.scaleX = parent.scaleY = scale;
                int e = createRenderableSprite(world);
                identities.ensureStableId(e);
                world.getMapper(GameObjectComponent.class).create(e);
                world.getMapper(GameObjectMemberComponent.class).create(e).parentStableId = identities.getStableId(root);
                var t = world.getMapper(TransformComponent.class).get(e);
                t.originX = 29;
                t.originY = 37;
                t.rotationRad = -.24f;
                int child = createRenderableSprite(world);
                identities.ensureStableId(child);
                world.getMapper(GameObjectMemberComponent.class).create(child).parentStableId = identities.getStableId(e);
                var dim = world.getMapper(DimensionsComponent.class).get(e);
                dim.width = 128;
                dim.height = 170;
                var foot = world.getMapper(SpatialFootprintComponent.class).create(e);
                foot.localOffsetYPx = -25;
                var animation = world.getMapper(AnimationComponent.class).create(e);
                animation.currentClip = "idle";
                world.getMapper(AssetRefComponent.class).create(e).assetId = 1;
                var zones = new ActorSpatialRectangles();
                zones.put(1, "idle", new ActorSpatialRectangleData());
                zones.put(1, "attack", new ActorSpatialRectangleData());
                world.getMapper(SpatialRepresentationComponent.class).create(e).rectangles = zones;
                var childZones = new ActorSpatialRectangles();
                childZones.staticRectangle = new ActorSpatialRectangleData();
                world.getMapper(SpatialRepresentationComponent.class).create(child).rectangles = childZones;
                var tr = world.getMapper(TextureRegionComponent.class).get(e);
                var mat = world.getMapper(RenderMaterialComponent.class).get(e);
                AnimationSystem.publish(e, animation, tr, mat, dirty, null, 128, 170, 0, 0, 1, 1, 7, 64f, 12f, false, true);
                world.process();
                int slot = state.renderSlotForEntity(e);
                float childX = hierarchy.worldTransforms().x[child], childY = hierarchy.worldTransforms().y[child];
                float x = state.x1[slot], y = state.y1[slot];
                var b = world.getMapper(OrientedBoundsComponent.class).get(e);
                animation.currentClip = "attack";
                AnimationSystem.publish(e, animation, tr, mat, dirty, null, 384, 192, 0, 0, 1, 1, 7, 160f, 12f, false, true);
                world.process();
                Assert.assertEquals(x, state.x1[slot] + 96 * scale * b.ux, .001f);
                Assert.assertEquals(y, state.y1[slot] + 96 * scale * b.uy, .001f);
                Assert.assertEquals(384 * scale, 2 * b.hx, .001f);
                Assert.assertEquals(childX, hierarchy.worldTransforms().x[child], 0);
                Assert.assertEquals(childY, hierarchy.worldTransforms().y[child], 0);
                Assert.assertEquals(-25, foot.localOffsetYPx, 0);
                Assert.assertEquals(29, t.originX, 0);
                var deform = world.getMapper(QuadDeformComponent.class).create(e);
                float top = state.y3[slot];
                deform.trY = 5;
                dirty.geometry(e, GeometryDirty.QUAD);
                world.process();
                Assert.assertEquals(top + 5 * scale * b.vy, state.y3[slot], .001f);
                parent.scaleX = -scale;
                dirty.geometry(root, GeometryDirty.SCALE);
                Assert.assertThrows(IllegalStateException.class, world::process);
            } finally {
                identities.bind(null, null);
                world.dispose();
            }
        }
    }

    @Test
    public void firstRenderUsesNativePixelsAndOnlyTheStaffEntersTheCamera() {
        AnimationRegistry clips = new AnimationRegistry();
        clips.put(definition(1, "idle", 64, false));
        clips.put(definition(2, "attack", 160, true));
        AtlasRuntimeService atlas = new AtlasRuntimeService() {
            final AtlasAssetBinding idle = AtlasBindingTestFactory.frames(1, "idle__a1", 2, 7, 128, 170);
            final AtlasAssetBinding attack = AtlasBindingTestFactory.frames(2, "attack__a2", 2, 8, 384, 192);

            @Override
            public AtlasAssetBinding resolveBinding(int id, String tag) {
                return id == 1 ? idle : attack;
            }
        };
        var camera = new OrthographicCamera(12, 12);
        camera.position.set(282, 85, 0);
        camera.update();
        var state = new DynamicEntityRenderState(4);
        var dirty = new DirtyTrackerSystem(16);
        World world = new World(new WorldConfigurationBuilder().with(dirty, new AnimationSystem(clips, atlas),
                new UpdateWorldGeometrySystem(), new RenderSpriteSyncSystem(state), new CullingSystem(camera, state)).build());
        try {
            int e = createRenderableSprite(world);
            var src = world.getMapper(AssetRefComponent.class).create(e);
            src.atlasTag = "scene";
            var a = world.getMapper(AnimationComponent.class).create(e);
            a.playing = false;
            var t = world.getMapper(TransformComponent.class).get(e);
            t.x = t.originX = 64;
            t.y = t.originY = 85;
            var dim = world.getMapper(DimensionsComponent.class).get(e);
            dim.width = 128;
            dim.height = 170;
            var zone = new ActorSpatialRectangleData();
            for (int i = 0; i <= 1000; i++) {
                boolean idle = (i & 1) == 0;
                boolean left = !idle && (i & 2) != 0;
                src.assetId = idle ? 1 : 2;
                a.currentClip = left ? "left" : "right";
                world.process();
                int slot = state.renderSlotForEntity(e);
                float x = idle ? 0 : left ? -160 : -96;
                float right = x + (idle ? 128 : 384);
                float top = idle ? 170 : 192;
                Assert.assertArrayEquals(new float[]{x, 0, x, top, right, top, right, 0},
                        new float[]{state.x1[slot], state.y1[slot], state.x2[slot], state.y2[slot],
                                state.x3[slot], state.y3[slot], state.x4[slot], state.y4[slot]}, .0001f);
                Assert.assertEquals(64, state.x1[slot] + (idle ? 64 : left ? 224 : 160), .0001f);
                Assert.assertEquals(12, state.y1[slot] + 12, .0001f);
                Assert.assertEquals(64 + (idle ? 0 : left ? -32 : 32), (x + right) / 2, 0);
                Assert.assertEquals(85 + (idle ? 0 : 11), top / 2, 0);
                Assert.assertEquals(left, state.u1[slot] > state.u2[slot]);
                Assert.assertEquals(!idle && !left, state.visible[slot]);
                Assert.assertEquals(128, dim.width, 0);
                Assert.assertEquals(170, dim.height, 0);
                var geometry = state.prepareActorSpatialGeometry(slot, zone);
                Assert.assertEquals(0, geometry.minX, .0001f);
                Assert.assertEquals(128, geometry.maxX, .0001f);
                dirty.clearFrame();
            }
            a.frame = 1;
            world.process();
            Assert.assertTrue(dirty.isDirty(e, DirtyBits.MATERIAL));
            Assert.assertFalse(dirty.isDirty(e, DirtyBits.GEOMETRY));
            a.currentClip = "shift";
            world.process();
            Assert.assertEquals(-5, state.x1[0], .0001f);
            src.assetId = 2;
            a.currentClip = "left";
            t.scaleX = -2f;
            t.scaleY = .5f;
            dim.width = 64;
            dirty.geometry(e, GeometryDirty.ALL);
            world.process();
            Assert.assertEquals(-32, state.x1[0], .0001f);
            Assert.assertEquals(352, state.x3[0], .0001f);
            Assert.assertEquals(96, state.y3[0] - state.y1[0], .0001f);
            Assert.assertTrue(state.u1[0] < state.u2[0]);
            dirty.clearFrame();
            world.getMapper(AnimationComponent.class).remove(e);
            world.process();
            Assert.assertEquals(128, state.x3[0] - state.x1[0], .0001f);
            Assert.assertNull(state.referenceQuad[0]);
        } finally {
            world.dispose();
        }
    }

    @Test
    public void signedAnimationCullsTheVisualQuadButLightsAndSortsTheLogicalZone() {
        var state = new DynamicEntityRenderState(4);
        var queue = new FrameRenderQueue(4);
        var dirty = new DirtyTrackerSystem(16);
        var camera = new OrthographicCamera(12, 12);
        camera.position.set(-282, 85, 0);
        camera.update();
        var world = new World(new WorldConfigurationBuilder().with(dirty,
                new GameObjectHierarchySystem(), new UpdateWorldGeometrySystem(),
                new RenderSpriteSyncSystem(state), new GameObjectCompositionSystem(state),
                new CullingSystem(camera, state),
                new LightingGeometrySystem(state, new TiledRenderState(4), queue, new LayerStateSOA(1)),
                new DirtyFlushSystem()).build());
        var ids = new IdentityRegistry();
        ids.bind(world, new SceneMetaRuntime());
        try {
            int e = createRenderableSprite(world);
            ids.ensureStableId(e);
            var t = world.getMapper(TransformComponent.class).get(e);
            t.x = t.originX = 64;
            t.y = t.originY = 85;
            var size = world.getMapper(DimensionsComponent.class).get(e);
            size.width = -128;
            size.height = 170;
            var animation = world.getMapper(AnimationComponent.class).create(e);
            animation.currentClip = "attack";
            animation.reference = new games.pixscape.runtime.animation.AnimationReference(128, 170, 64, 12);
            world.getMapper(AssetRefComponent.class).create(e).assetId = 2;
            var zone = new ActorSpatialRectangleData();
            var zones = new ActorSpatialRectangles();
            zones.put(2, "attack", zone);
            world.getMapper(SpatialRepresentationComponent.class).create(e).rectangles = zones;
            world.getMapper(SpatialFootprintComponent.class).create(e);
            world.getMapper(SurfaceLightingComponent.class).create(e).shadowCaster = true;
            for (boolean mirror : new boolean[]{false, true, false}) {
                animation.visual.resolve(animation.reference, null, 384, 192, 160f, 12f, mirror);
                dirty.geometry(e, GeometryDirty.ALL);
                world.process();
                int slot = state.renderSlotForEntity(e);
                Assert.assertEquals(!mirror, state.visible[slot]);
                Assert.assertEquals(mirror ? 160 : 96, state.x1[slot], .001f);
                Assert.assertEquals(-64, state.x1[slot] - (mirror ? 224 : 160), .001f);
                var geometry = state.prepareActorSpatialGeometry(slot, zone);
                Assert.assertEquals(-128, geometry.minX, .001f);
                Assert.assertEquals(0, geometry.maxX, .001f);
                var surface = queue.lighting.entities.get(e);
                var clipped = surface.actorShadowRectangle.clippedGeometry();
                Assert.assertEquals(clipped.vertexCount, surface.actorShadowRectangle.vertexCount);
                Assert.assertTrue(clipped.vertexCount >= 6);
                Assert.assertEquals(0, clipped.minY, .001f);
                Assert.assertEquals(-128, clipped.minX, .001f);
                Assert.assertEquals(0, clipped.maxX, .001f);
                Assert.assertEquals(170, clipped.maxY, .001f);
            }
        } finally {
            ids.bind(null, null);
            world.dispose();
        }
    }

    private static int createRenderableSprite(World world) {
        int entity = world.create();
        TransformComponent transform = world.getMapper(TransformComponent.class).create(entity);
        transform.x = -5f;
        transform.y = -5f;
        DimensionsComponent dimensions = world.getMapper(DimensionsComponent.class).create(entity);
        dimensions.width = 10f;
        dimensions.height = 10f;
        world.getMapper(OrientedBoundsComponent.class).create(entity);
        world.getMapper(AABBComponent.class).create(entity);
        world.getMapper(EntityIndexComponent.class).create(entity);
        world.getMapper(VisibilityComponent.class).create(entity);
        TextureRegionComponent region = world.getMapper(TextureRegionComponent.class).create(entity);
        region.valid = true;
        region.u2 = 1f;
        region.v2 = 1f;
        RenderMaterialComponent material = world.getMapper(RenderMaterialComponent.class).create(entity);
        material.textureHandle = 7;
        return entity;
    }

    private static int createParallaxRenderable(World world,
                                                DynamicEntityRenderState state,
                                                int layerIndex,
                                                boolean physical) {
        int entity = world.create();
        world.getMapper(OrientedBoundsComponent.class).create(entity);
        world.getMapper(RenderMaterialComponent.class).create(entity);
        world.getMapper(EntityIndexComponent.class).create(entity).layerIndex = layerIndex;
        world.getMapper(VisibilityComponent.class).create(entity);
        world.getMapper(TextureRegionComponent.class).create(entity).valid = true;
        if (physical) world.getMapper(PhysicsBodyComponent.class).create(entity);

        int renderSlot = state.acquireSlotForEntity(entity);
        state.kind[renderSlot] = RenderKind.SPRITE;
        state.enabled[renderSlot] = true;
        state.layerIndex[renderSlot] = layerIndex;
        return entity;
    }

    private static int createRenderableLight(World world, boolean cone, int zIndex) {
        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        DimensionsComponent dimensions = world.getMapper(DimensionsComponent.class).create(entity);
        dimensions.width = 100f;
        dimensions.height = 100f;
        world.getMapper(OrientedBoundsComponent.class).create(entity);
        world.getMapper(AABBComponent.class).create(entity);
        EntityIndexComponent index = world.getMapper(EntityIndexComponent.class).create(entity);
        index.layerIndex = 0;
        index.zIndex = zIndex;
        world.getMapper(VisibilityComponent.class).create(entity);
        RenderMaterialComponent material = world.getMapper(RenderMaterialComponent.class).create(entity);
        material.shaderIdx = cone ? 5 : 4;
        if (cone) {
            world.getMapper(ConeLightComponent.class).create(entity).radius = 50f;
        } else {
            world.getMapper(PointLightComponent.class).create(entity).radius = 50f;
        }
        return entity;
    }

    private static void assertOnlySpriteIsDrawable(int entity,
                                                   DynamicEntityRenderState state,
                                                   DrawList drawList) {
        int renderSlot = state.renderSlotForEntity(entity);
        Assert.assertNotEquals(DynamicEntityRenderState.NO_SLOT, renderSlot);
        Assert.assertEquals(entity, state.entityIdForSlot(renderSlot));
        Assert.assertEquals(RenderKind.SPRITE, state.kind[renderSlot]);
        Assert.assertTrue(state.enabled[renderSlot]);
        Assert.assertTrue(state.visible[renderSlot]);
        Assert.assertEquals(1, drawList.size);
        Assert.assertEquals(renderSlot, drawList.get(0));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == char.class) return (char) 0;
        return null;
    }
}
