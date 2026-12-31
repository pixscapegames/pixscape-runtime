package games.pixscape.runtime.api;

import com.artemis.Aspect;
import com.artemis.BaseSystem;
import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.ObjectIntMap;
import static games.pixscape.runtime.system.ParticlePoolFixture.prepareParticlePool;
import games.pixscape.runtime.animation.AnimationClipDef;
import games.pixscape.runtime.animation.AnimationClipDefData;
import games.pixscape.runtime.animation.AnimationDef;
import games.pixscape.runtime.animation.AnimationDefData;
import games.pixscape.runtime.animation.AnimationGeometry;
import games.pixscape.runtime.HeadlessGl;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.light.ConeLightComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.engine.PixscapeEngine;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.service.AtlasAssetBinding;
import games.pixscape.runtime.service.AtlasBindingTestFactory;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.ShaderRegistry;
import games.pixscape.runtime.system.*;
import games.pixscape.runtime.tiled.TileChunk;
import games.pixscape.runtime.tiled.TiledLayerData;
import games.pixscape.runtime.tiled.animation.TileAnimationDefData;
import games.pixscape.runtime.tiled.animation.TileAnimationPlayback;
import org.junit.*;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

public class PixscapeApiV1Test {
    @Rule
    public final HeadlessGl gl = new HeadlessGl();

    @Test
    public void engineApiReturnsFacadeAndDirectMethodsStillWork() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        PixscapeAPI api = engine.api();
        Assert.assertNotNull(api);
        Assert.assertSame(api, engine.api());
        Assert.assertNotNull(engine.getWorld());
        Assert.assertNotNull(engine.mapper(TransformComponent.class));
    }

    @Test
    public void spatialFootprintAndRepresentationHaveIndependentLifetimes() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = world.create();
        DimensionsComponent size = world.getMapper(DimensionsComponent.class).create(entity);
        size.width = 20;
        size.height = 10;
        world.process();
        SpatialEntityFacade spatial = engine.api().entities().ofEntityId(entity).spatial();
        Assert.assertFalse(spatial.hasOwnFootprint());
        Assert.assertNull(spatial.resolvedOwner());
        Assert.assertThrows(IllegalStateException.class, spatial::rectangleWidth);
        Assert.assertFalse(world.getMapper(SpatialRepresentationComponent.class).has(entity));
        spatial.addFootprint().setAltitude(3f).setRectangle(2, 1, 14, 7);
        Assert.assertEquals(entity, spatial.resolvedOwner().entityId());
        Assert.assertEquals(3f, spatial.altitude(), 0);
        Assert.assertEquals(7f, spatial.rectangleHeight(), .0001f);
        SpatialRepresentationComponent settings = world.getMapper(SpatialRepresentationComponent.class).get(entity);
        Assert.assertEquals(.7f, settings.rectangles.staticRectangle.height, .0001f);
        Assert.assertThrows(IllegalArgumentException.class, () -> spatial.setRectangle(0, 0, 1, -10));
        spatial.removeFootprint();
        Assert.assertFalse(spatial.hasOwnFootprint());
        Assert.assertNull(spatial.resolvedOwner());
        Assert.assertSame(settings, world.getMapper(SpatialRepresentationComponent.class).get(entity));
        Assert.assertEquals(7f, spatial.rectangleHeight(), .0001f);
        spatial.addFootprint();
        Assert.assertEquals(14f, spatial.rectangleWidth(), .0001f);
    }

    @Test
    public void spatialParticipationUsesEffectiveRuntimeEligibility() throws Exception {
        DynamicEntityRenderState state = new DynamicEntityRenderState(8);
        SpatialRenderOrderSystem spatialSystem = new SpatialRenderOrderSystem(state, new DrawList(8));
        DirtyTrackerSystem dirty = new DirtyTrackerSystem(64);
        World world = new World(new WorldConfigurationBuilder().with(dirty, spatialSystem).build());
        PixscapeEngine engine = new PixscapeEngine();
        setField(engine, "world", world);

        int layerEntity = world.create();
        LayerComponent layer = world.getMapper(LayerComponent.class).create(layerEntity);
        layer.layerIndex = 4;

        int actor = world.create();
        world.getMapper(TransformComponent.class).create(actor);
        world.getMapper(EntityIndexComponent.class).create(actor).layerIndex = 4;
        games.pixscape.runtime.spatial.SpatialRectangleTestData.setHeight(world.getMapper(SpatialRepresentationComponent.class).create(actor), 2f);
        int slot = state.acquireSlotForEntity(actor);
        state.kind[slot] = RenderKind.SPRITE;
        state.enabled[slot] = true;
        state.visible[slot] = true;
        state.textureHandle[slot] = 1;
        state.layerIndex[slot] = 4;
        world.process();

        SpatialEntityFacade facade = engine.api().entities().ofEntityId(actor).spatial();
        Assert.assertFalse("Positive height without a footprint is ineligible",
                facade.participatesInRenderOrder());

        SpatialFootprintComponent footprint =
                world.getMapper(SpatialFootprintComponent.class).create(actor);
        footprint.radiusPx = 8f;
        footprint.radiusPx = 3f;
        Assert.assertTrue("A valid footprint needs no layer activation",
                facade.participatesInRenderOrder());

        Assert.assertTrue("A renderable sprite with volume, footprint, and Spatial layer participates",
                facade.participatesInRenderOrder());

        state.visible[slot] = false;
        Assert.assertFalse("A renderer-hidden actor is ineligible",
                facade.participatesInRenderOrder());
        state.visible[slot] = true;

        footprint.radiusPx = 0f;
        Assert.assertFalse("Invalidating the footprint takes effect immediately",
                facade.participatesInRenderOrder());
        footprint.radiusPx = 8f;
        Assert.assertTrue("Restoring the footprint takes effect immediately",
                facade.participatesInRenderOrder());

        facade.removeFootprint();
        Assert.assertFalse("Zero height is ineligible", facade.participatesInRenderOrder());
        facade.addFootprint();
        Assert.assertTrue("Restoring positive height takes effect immediately",
                facade.participatesInRenderOrder());

        world.delete(actor);
        world.process();
        state.releaseSlotForEntity(actor);
        int replacement = world.create();
        Assert.assertEquals("The regression must exercise Artemis ID reuse", actor, replacement);
        world.getMapper(TransformComponent.class).create(replacement);
        world.getMapper(EntityIndexComponent.class).create(replacement).layerIndex = 4;
        games.pixscape.runtime.spatial.SpatialRectangleTestData.setHeight(world.getMapper(SpatialRepresentationComponent.class).create(replacement), 2f);
        SpatialFootprintComponent replacementFootprint =
                world.getMapper(SpatialFootprintComponent.class).create(replacement);
        replacementFootprint.radiusPx = 8f;
        replacementFootprint.radiusPx = 3f;
        int replacementSlot = state.acquireSlotForEntity(replacement);
        state.kind[replacementSlot] = RenderKind.SPRITE;
        state.enabled[replacementSlot] = true;
        state.visible[replacementSlot] = true;
        state.textureHandle[replacementSlot] = 1;
        state.layerIndex[replacementSlot] = 4;

        Assert.assertFalse("A stale facade must not resolve a recycled entity ID",
                facade.participatesInRenderOrder());
        Assert.assertTrue("A fresh facade may resolve the eligible replacement",
                engine.api().entities().ofEntityId(replacement).spatial().participatesInRenderOrder());
    }

    @Test
    public void renderOrderApiSurfaceIsIndexOnly() throws Exception {
        Assert.assertEquals(RenderOrderFacade.class,
                EntityRef.class.getMethod("renderOrder").getReturnType());
        Assert.assertEquals(RenderOrderFacade.class,
                RenderOrderFacade.class.getMethod("layerIndex", int.class).getReturnType());
        Assert.assertEquals(RenderOrderFacade.class,
                RenderOrderFacade.class.getMethod("zIndex", int.class).getReturnType());
        Assert.assertEquals(RenderOrderFacade.class,
                RenderOrderFacade.class.getMethod("set", int.class, int.class).getReturnType());

        Method[] methods = RenderOrderFacade.class.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Method method = methods[i];
            Class<?>[] parameters = method.getParameterTypes();
            for (int p = 0; p < parameters.length; p++) {
                Assert.assertNotEquals("RenderOrderFacade must not expose layer-name parameters",
                        String.class, parameters[p]);
            }
        }
    }

    @Test
    public void tiledApiSurfaceUsesMapEntityAndStableIdentityOnly() throws Exception {
        Assert.assertEquals(TiledLayerRef.class,
                TiledAPI.class.getMethod("ofEntityId", int.class).getReturnType());
        Assert.assertEquals(TiledLayerRef.class,
                TiledAPI.class.getMethod("ofStableId", int.class).getReturnType());
        Assert.assertEquals(TiledLayerRef.class,
                TiledAPI.class.getMethod("requireEntityId", int.class).getReturnType());
        Assert.assertEquals(TiledLayerRef.class,
                TiledAPI.class.getMethod("requireStableId", int.class).getReturnType());
        Assert.assertEquals(TiledAnimationsAPI.class,
                TiledAPI.class.getMethod("animations").getReturnType());
        Assert.assertEquals(TileDefinition.class,
                TiledAPI.class.getMethod("tile", int.class, int.class).getReturnType());
        Assert.assertEquals(CustomProperties.class,
                TiledAPI.class.getMethod("tilesetProperties", int.class).getReturnType());
        Assert.assertEquals(7, TiledAPI.class.getDeclaredMethods().length);

        Method[] methods = TiledAPI.class.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Class<?>[] parameters = methods[i].getParameterTypes();
            for (int p = 0; p < parameters.length; p++) {
                Assert.assertNotEquals("TiledAPI must not expose layer-name parameters",
                        String.class, parameters[p]);
            }
        }
    }

    @Test
    public void tiledSpatialFacadeControlsDefaultsAndTileOverrides() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        int e = createTiledMapWithLayer(engine, 3);
        World world = engine.getWorld();
        TiledLayerComponent tiled = world.getMapper(TiledLayerComponent.class).get(e);
        EntityIndexComponent index = world.getMapper(EntityIndexComponent.class).get(e);
        SceneLayerResolver resolver = new SceneLayerResolver();
        resolver.bind(world);
        LayerComponent layer = world.getMapper(LayerComponent.class)
                .get(resolver.findLayerEntityId(index.layerIndex));
        TiledLayerRef ref = engine.api().tiled().requireEntityId(e);

        Assert.assertFalse(ref.spatial().enabled());
        ref.spatial().setEnabled(true).setDefaultVolume(2f, 5f);

        Assert.assertTrue(ref.spatial().enabled());
        Assert.assertTrue(tiled.spatialEnabled);
        Assert.assertTrue(tiled.data.spatialEnabled);
        Assert.assertEquals(2f, ref.spatial().defaultAltitude(), 0.0001f);
        Assert.assertEquals(5f, ref.spatial().defaultHeight(), 0.0001f);
        Assert.assertEquals(2f, ref.spatial().tileAltitude(1, 1), 0.0001f);
        Assert.assertEquals(5f, ref.spatial().tileHeight(1, 1), 0.0001f);
        Assert.assertFalse(ref.spatial().hasTileOverride(1, 1));

        ref.spatial().setTileVolume(1, 1, 9f, 4f);
        Assert.assertTrue(ref.spatial().hasTileOverride(1, 1));
        Assert.assertEquals(9f, ref.spatial().tileAltitude(1, 1), 0.0001f);
        Assert.assertEquals(4f, ref.spatial().tileHeight(1, 1), 0.0001f);

        ref.spatial().clearTileOverride(1, 1);
        Assert.assertFalse(ref.spatial().hasTileOverride(1, 1));
        Assert.assertEquals(2f, ref.spatial().tileAltitude(1, 1), 0.0001f);
        Assert.assertEquals(5f, ref.spatial().tileHeight(1, 1), 0.0001f);

        ref.spatial().setEnabled(false);
        Assert.assertFalse(tiled.spatialEnabled);
        Assert.assertFalse(tiled.data.spatialEnabled);
    }

    @Test
    public void tiledSpatialFacadeDoesNotChangeOrdinaryLayerSpatialActors() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int host = createAuthoredLayer(engine, 4);
        int map = createTiledMap(world, 4);
        world.process();

        LayerComponent layer = world.getMapper(LayerComponent.class).get(host);
        TiledLayerComponent tiled = world.getMapper(TiledLayerComponent.class).get(map);
        TiledSpatialFacade spatial = engine.api().tiled().requireEntityId(map).spatial();

        spatial.setEnabled(true);
        Assert.assertTrue(tiled.spatialEnabled);
        Assert.assertTrue(tiled.data.spatialEnabled);

        spatial.setEnabled(false);
        Assert.assertFalse(tiled.spatialEnabled);
        Assert.assertFalse(tiled.data.spatialEnabled);

        spatial.setEnabled(true);
        spatial.setEnabled(false);
        Assert.assertFalse(tiled.spatialEnabled);
        Assert.assertFalse(tiled.data.spatialEnabled);

        spatial.setEnabled(true);
        Assert.assertTrue(tiled.spatialEnabled);
        Assert.assertTrue(tiled.data.spatialEnabled);
    }

    @Test
    public void tiledSpatialFacadeRejectsSecondParticipatingMapWithoutMutation() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int host = createAuthoredLayer(engine, 5);
        int mapA = createTiledMap(world, 5);
        int mapB = createTiledMap(world, 5);
        world.process();

        LayerComponent layer = world.getMapper(LayerComponent.class).get(host);
        TiledLayerComponent tiledA = world.getMapper(TiledLayerComponent.class).get(mapA);
        TiledLayerComponent tiledB = world.getMapper(TiledLayerComponent.class).get(mapB);
        TiledSpatialFacade spatialA = engine.api().tiled().requireEntityId(mapA).spatial();
        TiledSpatialFacade spatialB = engine.api().tiled().requireEntityId(mapB).spatial();

        spatialA.setEnabled(true);
        Assert.assertTrue(tiledA.spatialEnabled);
        Assert.assertTrue(tiledA.data.spatialEnabled);
        Assert.assertFalse(tiledB.spatialEnabled);
        Assert.assertFalse(tiledB.data.spatialEnabled);

        Assert.assertThrows(IllegalArgumentException.class, () -> spatialB.setEnabled(true));
        Assert.assertTrue(tiledA.spatialEnabled);
        Assert.assertFalse(tiledB.spatialEnabled);
        Assert.assertFalse(tiledB.data.spatialEnabled);

        spatialA.setEnabled(false);
        spatialB.setEnabled(true);
        Assert.assertFalse(tiledA.spatialEnabled);
        Assert.assertFalse(tiledA.data.spatialEnabled);
        Assert.assertTrue(tiledB.spatialEnabled);
        Assert.assertTrue(tiledB.data.spatialEnabled);
    }

    @Test
    public void entitiesApiIdentityBridgeAndDestroyWorks() throws Exception {
        ProcessCounterSystem counter = new ProcessCounterSystem();
        PixscapeEngine engine = setupEngineWithWorld(counter);
        World world = engine.getWorld();
        int e = world.create();
        world.getMapper(PixscapeIdentityComponent.class).create(e).name = "hero";
        world.getMapper(PixscapeTagComponent.class).create(e).tags.add("player");
        world.process();

        EntitiesAPI entities = engine.api().entities();
        int stableId = entities.ensureStableId(e);

        Assert.assertEquals(e, entities.entityIdOf(stableId));
        Assert.assertEquals(stableId, entities.stableIdOf(e));
        Assert.assertEquals(e, entities.requireStableId(stableId).entityId());
        Assert.assertEquals(e, entities.requireEntityId(e).entityId());
        Assert.assertEquals(e, entities.requireName("hero").entityId());
        Assert.assertEquals(e, entities.requireTag("player").entityId());

        entities.destroyStableId(stableId);
        Assert.assertEquals("destroy should not force a world.process()", 1, counter.processCount);
        Assert.assertTrue(world.getEntityManager().isActive(e));

        world.process();
        Assert.assertFalse(world.getEntityManager().isActive(e));
        Assert.assertFalse(entities.existsStableId(stableId));
    }

    @Test
    public void transformAndSpriteAndShaderFacadesMarkDirty() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int e = world.create();
        world.edit(e).create(TransformComponent.class);
        world.edit(e).create(DimensionsComponent.class);
        world.edit(e).create(VisibilityComponent.class);
        world.edit(e).create(AssetRefComponent.class);
        world.edit(e).create(RenderMaterialComponent.class);
        world.edit(e).create(TintComponent.class);
        world.edit(e).create(EntityIndexComponent.class);
        world.process();

        EntityRef ref = engine.api().entities().ofEntityId(e);
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);

        ref.transform().setPosition(10f, 20f).setRotationRad(1f).setScale(2f).setOrigin(1f, 2f);
        Assert.assertTrue((dirty.geomSub(e) & GeometryDirty.POSITION) != 0);
        Assert.assertTrue((dirty.geomSub(e) & GeometryDirty.ROTATION) != 0);
        Assert.assertTrue((dirty.geomSub(e) & GeometryDirty.SCALE) != 0);
        Assert.assertTrue((dirty.geomSub(e) & GeometryDirty.ORIGIN) != 0);

        ref.sprite().setTint(1f, 0f, 0f, 0.5f).setSize(5f, 7f).setVisible(false);
        Assert.assertTrue(dirty.isDirty(e, games.pixscape.runtime.render.DirtyBits.COLOR));

        ref.shader().setFloat("u_time", 2f);
        Assert.assertEquals(2f, ref.shader().getFloat("u_time", 0f), 0.0001f);
        Assert.assertTrue(ref.shader().hasFloat("u_time"));
        ref.shader().removeFloat("u_time");
        Assert.assertFalse(ref.shader().hasFloat("u_time"));
    }

    @Test
    public void transformXyReturnsIndependentSnapshotsAndReusesOutput() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = world.create();
        world.process();
        TransformFacade facade = engine.api().entities().ofEntityId(entity).transform();
        facade.setPosition(12.5f, -7f);
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        Vector2 first = facade.xy();
        Vector2 second = facade.xy();
        Assert.assertNotSame(first, second);
        Assert.assertEquals(facade.x(), first.x, 0f);
        Assert.assertEquals(facade.y(), first.y, 0f);
        Assert.assertEquals(first, second);

        Vector2 out = new Vector2(99f, 99f);
        Assert.assertSame(out, facade.xy(out));
        Assert.assertEquals(first, out);
        first.set(1f, 2f);
        out.set(3f, 4f);
        Assert.assertEquals(12.5f, facade.x(), 0f);
        Assert.assertEquals(-7f, facade.y(), 0f);
        Assert.assertEquals(new Vector2(12.5f, -7f), second);
        Assert.assertEquals(0, dirty.packedBits(entity));

        facade.setPosition(-8f, 9f);
        Assert.assertEquals(new Vector2(3f, 4f), out);
        dirty.clearAll();
        Assert.assertSame(out, facade.xy(out));
        Assert.assertEquals(new Vector2(-8f, 9f), out);
        Assert.assertEquals(new Vector2(12.5f, -7f), second);
        Assert.assertThrows(IllegalArgumentException.class, () -> facade.xy(null));
        Assert.assertEquals(0, dirty.packedBits(entity));
    }

    @Test
    public void transformXyWithoutComponentReturnsZeroWithoutCreatingTransform() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = world.create();
        world.process();
        TransformFacade facade = engine.api().entities().ofEntityId(entity).transform();
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        Vector2 result = facade.xy();
        Assert.assertEquals(0f, result.x, 0f);
        Assert.assertEquals(0f, result.y, 0f);
        Assert.assertEquals(facade.x(), result.x, 0f);
        Assert.assertEquals(facade.y(), result.y, 0f);
        Vector2 out = new Vector2(5f, 6f);
        Assert.assertSame(out, facade.xy(out));
        Assert.assertEquals(result, out);
        Assert.assertFalse(world.getMapper(TransformComponent.class).has(entity));
        Assert.assertThrows(IllegalArgumentException.class, () -> facade.xy(null));
        Assert.assertEquals(0, dirty.packedBits(entity));
    }

    @Test
    public void transformXyKeepsGameObjectMemberCoordinatesLocal() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int parent = world.create();
        world.getMapper(GameObjectComponent.class).create(parent);
        TransformComponent parentTransform = world.getMapper(TransformComponent.class).create(parent);
        parentTransform.x = 100f;
        parentTransform.y = 200f;
        parentTransform.rotationRad = 1f;
        parentTransform.scaleX = parentTransform.scaleY = 2f;
        int member = world.create();
        world.getMapper(GameObjectMemberComponent.class).create(member).parentStableId =
                engine.api().entities().ensureStableId(parent);
        TransformComponent local = world.getMapper(TransformComponent.class).create(member);
        local.x = 3f;
        local.y = -4f;
        world.process();

        TransformFacade facade = engine.api().entities().ofEntityId(member).transform();
        Assert.assertEquals(new Vector2(3f, -4f), facade.xy());
        Vector2 out = new Vector2();
        Assert.assertSame(out, facade.xy(out));
        Assert.assertEquals(facade.x(), out.x, 0f);
        Assert.assertEquals(facade.y(), out.y, 0f);
    }

    @Test
    public void transformRejectsNonFiniteGeometryWithoutMutationOrDirtyState() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = world.create();
        TransformComponent transform = world.edit(entity).create(TransformComponent.class);
        transform.x = 1f;
        transform.y = 2f;
        transform.rotationRad = 0.5f;
        transform.scaleX = 3f;
        transform.scaleY = 4f;
        transform.originX = 5f;
        transform.originY = 6f;
        world.process();
        TransformFacade facade = engine.api().entities().ofEntityId(entity).transform();
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                facade.setPosition(Float.NaN, 9f);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                facade.setScale(Float.POSITIVE_INFINITY);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                facade.setOrigin(9f, Float.NEGATIVE_INFINITY);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                facade.setRotationRad(Float.NaN);
            }
        });

        Assert.assertEquals(1f, transform.x, 0f);
        Assert.assertEquals(2f, transform.y, 0f);
        Assert.assertEquals(0.5f, transform.rotationRad, 0f);
        Assert.assertEquals(3f, transform.scaleX, 0f);
        Assert.assertEquals(4f, transform.scaleY, 0f);
        Assert.assertEquals(5f, transform.originX, 0f);
        Assert.assertEquals(6f, transform.originY, 0f);
        Assert.assertFalse(dirty.isDirty(
                entity, games.pixscape.runtime.render.DirtyBits.GEOMETRY));

        facade.setScale(-2f, -3f);
        Assert.assertEquals(-2f, transform.scaleX, 0f);
        Assert.assertEquals(-3f, transform.scaleY, 0f);
    }

    @Test
    public void spriteSizeRejectsNonFiniteValuesWithoutMutationOrDirtyState() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));
        World world = engine.getWorld();
        SpriteRef sprite = engine.api().sprites().spawn(42, 0f, 0f);
        int entity = sprite.entityId();
        DimensionsComponent dimensions = world.getMapper(DimensionsComponent.class).get(entity);
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                sprite.sprite().setSize(Float.NaN, 10f);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                sprite.sprite().setSize(10f, Float.POSITIVE_INFINITY);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                sprite.sprite().setSize(Float.NEGATIVE_INFINITY, 10f);
            }
        });

        Assert.assertEquals(16f, dimensions.width, 0f);
        Assert.assertEquals(24f, dimensions.height, 0f);
        Assert.assertFalse(dirty.isDirty(
                entity, games.pixscape.runtime.render.DirtyBits.GEOMETRY));
    }

    @Test
    public void spatialRectangleHeightRejectsNonpositiveAndNonFiniteValuesAtomically() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = world.create();
        SpatialRepresentationComponent spatial = world.edit(entity).create(SpatialRepresentationComponent.class);
        world.getMapper(games.pixscape.runtime.component.spatial.SpatialFootprintComponent.class).create(entity).altitude = 2f;
        games.pixscape.runtime.spatial.SpatialRectangleTestData.setHeight(spatial, 5f);
        world.process();
        SpatialEntityFacade facade = engine.api().entities().ofEntityId(entity).spatial();
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                facade.setRectangle(0, 0, 1, Float.NaN);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                facade.setRectangle(0, 0, 1, Float.POSITIVE_INFINITY);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                facade.setRectangle(0, 0, 1, Float.NEGATIVE_INFINITY);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                facade.setAltitude(Float.NaN);
            }
        });

        Assert.assertEquals(2f, world.getMapper(games.pixscape.runtime.component.spatial.SpatialFootprintComponent.class).get(entity).altitude, 0f);
        Assert.assertEquals(5f, spatial.rectangles.staticRectangle.height, 0f);
        Assert.assertFalse(dirty.isDirty(entity,
                games.pixscape.runtime.render.DirtyBits.COARSE_MASK));

        Assert.assertThrows(IllegalArgumentException.class, () -> facade.setRectangle(0, 0, 1, -4f));
        Assert.assertEquals(5f, spatial.rectangles.staticRectangle.height, 0f);
    }

    @Test
    public void spriteFacadeDoesNotCompleteArbitraryOrPartialEntities() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int ordinary = world.create();
        int partial = world.create();
        VisibilityComponent visibility = world.edit(partial).create(VisibilityComponent.class);
        visibility.visible = true;
        TintComponent tint = world.edit(partial).create(TintComponent.class);
        int originalTint = tint.rgba;
        world.process();

        SpriteFacade ordinarySprite = engine.api().entities().ofEntityId(ordinary).sprite();
        Assert.assertFalse(ordinarySprite.exists());
        ordinarySprite.setVisible(false)
                .setTint(1f, 0f, 0f, 1f)
                .setSize(42f, 24f)
                .setRepeat(true, true)
                .setAsset(42, "main");

        Assert.assertFalse(world.getMapper(VisibilityComponent.class).has(ordinary));
        Assert.assertFalse(world.getMapper(TintComponent.class).has(ordinary));
        Assert.assertFalse(world.getMapper(DimensionsComponent.class).has(ordinary));
        Assert.assertFalse(world.getMapper(RenderRepeatComponent.class).has(ordinary));
        Assert.assertFalse(world.getMapper(AssetRefComponent.class).has(ordinary));
        Assert.assertFalse(world.getMapper(TextureRegionComponent.class).has(ordinary));
        Assert.assertFalse(world.getMapper(RenderMaterialComponent.class).has(ordinary));

        SpriteFacade partialSprite = engine.api().entities().ofEntityId(partial).sprite();
        Assert.assertFalse(partialSprite.exists());
        partialSprite.setVisible(false)
                .setTint(1f, 0f, 0f, 1f)
                .setSize(42f, 24f)
                .setRepeat(true, true)
                .setAssetId(42);

        Assert.assertTrue(visibility.visible);
        Assert.assertEquals(originalTint, tint.rgba);
        Assert.assertFalse(world.getMapper(DimensionsComponent.class).has(partial));
        Assert.assertFalse(world.getMapper(RenderRepeatComponent.class).has(partial));
        Assert.assertFalse(world.getMapper(AssetRefComponent.class).has(partial));
        Assert.assertFalse(world.getMapper(TextureRegionComponent.class).has(partial));
        Assert.assertFalse(world.getMapper(RenderMaterialComponent.class).has(partial));
    }

    @Test
    public void validSpriteSettersStillMutateAndMarkDirty() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));
        World world = engine.getWorld();
        SpriteRef sprite = engine.api().sprites().spawn(42, 0f, 0f);
        Assert.assertTrue(sprite.sprite().exists());
        int e = sprite.entityId();
        DimensionsComponent dimensions = world.getMapper(DimensionsComponent.class).get(e);

        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);

        sprite.sprite().setVisible(false)
                .setTint(1f, 0f, 0f, 0.5f)
                .setSize(42f, 24f)
                .setRepeat(true, false)
                .setAssetId(42);

        Assert.assertFalse(world.getMapper(VisibilityComponent.class).get(e).visible);
        Assert.assertEquals(42f, dimensions.width, 0.0001f);
        Assert.assertEquals(24f, dimensions.height, 0.0001f);
        Assert.assertTrue(world.getMapper(RenderRepeatComponent.class).get(e).repeatX);
        Assert.assertTrue((dirty.geomSub(e) & GeometryDirty.SIZE) != 0);
        Assert.assertTrue(dirty.isDirty(e, games.pixscape.runtime.render.DirtyBits.COLOR));
    }

    @Test
    public void validSpriteAssetReassignmentPublishesPreparedBinding() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
        World world = engine.getWorld();
        SpriteRef sprite = engine.api().sprites().spawn(42, 0f, 0f);
        int entity = sprite.entityId();
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        sprite.sprite().setAsset(43, "main");

        AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(entity);
        TextureRegionComponent region = world.getMapper(TextureRegionComponent.class).get(entity);
        RenderMaterialComponent material = world.getMapper(RenderMaterialComponent.class).get(entity);
        DimensionsComponent dimensions = world.getMapper(DimensionsComponent.class).get(entity);
        Assert.assertEquals(43, asset.assetId);
        Assert.assertEquals("main", asset.atlasTag);
        Assert.assertTrue(region.valid);
        Assert.assertEquals(32, region.pixW);
        Assert.assertEquals(48, region.pixH);
        Assert.assertEquals(8, material.textureHandle);
        Assert.assertEquals(16f, dimensions.width, 0f);
        Assert.assertEquals(24f, dimensions.height, 0f);
        Assert.assertTrue(dirty.isDirty(
                entity, games.pixscape.runtime.render.DirtyBits.MATERIAL));
    }

    @Test
    public void missingSpriteAssetReassignmentIsFailureAtomicForBothPaths() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
        World world = engine.getWorld();
        SpriteRef sprite = engine.api().sprites().spawn(42, 0f, 0f);
        int entity = sprite.entityId();
        AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(entity);
        TextureRegionComponent region = world.getMapper(TextureRegionComponent.class).get(entity);
        RenderMaterialComponent material = world.getMapper(RenderMaterialComponent.class).get(entity);
        DimensionsComponent dimensions = world.getMapper(DimensionsComponent.class).get(entity);
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        assertMissingSpriteAssetRejected(sprite.sprite(), false);
        assertSpriteBindingAUnchanged(asset, region, material, dimensions);
        Assert.assertFalse(dirty.isDirty(
                entity, games.pixscape.runtime.render.DirtyBits.MATERIAL));

        assertMissingSpriteAssetRejected(sprite.sprite(), true);
        assertSpriteBindingAUnchanged(asset, region, material, dimensions);
        Assert.assertFalse(dirty.isDirty(
                entity, games.pixscape.runtime.render.DirtyBits.MATERIAL));
    }

    @Test
    public void manualAnimationInvalidatesPaddingOnlyWhenTheVisualChanges() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        try {
            int id = world.create();
            TiledLayerData map = new TiledLayerData(4, 4, 16, 16, 2);
            world.edit(id).create(TiledLayerComponent.class).data = map;
            world.process();
            engine.api().tiled().animations().put(100, new int[]{101, 101, 102}, new int[]{40, 50, 60});
            TiledLayerRef ref = engine.api().tiled().requireEntityId(id);
            ref.tiles().set(1, 1, 100);
            TileAnimationControlFacade animation = ref.tileAnimations();
            TileChunk chunk = map.getChunk(0, 0);
            chunk.dirtyState = TileChunk.DirtyState.CLEAN;
            chunk.contentDirty = false;
            chunk.dirtyLocalIndices.clear();
            map.visualBoundsDirty = false;
            animation.pause(1, 1).setFrame(1, 1, 1);
            Assert.assertEquals(1, animation.currentFrame(1, 1));
            Assert.assertFalse(map.visualBoundsDirty);
            Assert.assertFalse(chunk.contentDirty);

            animation.setFrame(1, 1, 2);
            Assert.assertTrue(animation.isPaused(1, 1));
            Assert.assertTrue(map.visualBoundsDirty);
            Assert.assertEquals(TileChunk.DirtyState.PARTIAL, chunk.dirtyState);
            Assert.assertEquals(1, chunk.dirtyLocalIndices.size);
            map.visualBoundsDirty = false;
            animation.stop(1, 1);
            Assert.assertTrue(map.visualBoundsDirty);
            animation.play(1, 1).setFrame(1, 1, 2);
            map.visualBoundsDirty = false;
            animation.restart(1, 1);
            Assert.assertTrue(map.visualBoundsDirty);
            animation.setFrame(1, 1, 2);
            map.visualBoundsDirty = false;
            animation.playOnce(1, 1);
            Assert.assertTrue(map.visualBoundsDirty);
            Assert.assertTrue(animation.isPlaying(1, 1));
        } finally {
            world.dispose();
        }
    }

    @Test
    public void tiledMapTileEditAnimationsAndControlWork() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int e = world.create();
        TiledLayerComponent layer = world.edit(e).create(TiledLayerComponent.class);
        layer.data = new TiledLayerData(4, 4, 16, 16, 2);
        world.process();

        engine.api().tiled().animations().put(100, new int[]{101, 102}, new int[]{100, 100});

        TiledLayerRef ref = engine.api().tiled().ofEntityId(e);
        ref.tiles().set(1, 1, 100);
        Assert.assertEquals(100, ref.tiles().get(1, 1));
        Assert.assertTrue(ref.tileAnimations().isAnimated(1, 1));

        layer.data.markAllChunksContentDirty();
        ref.layer().setAtlasTag("alt");
        Assert.assertEquals(TileChunk.DirtyState.FULL, layer.data.getChunk(0, 0).dirtyState);

        layer.data.getChunk(0, 0).dirtyState = TileChunk.DirtyState.CLEAN;
        layer.data.getChunk(0, 0).dirtyLocalIndices.clear();
        layer.data.getChunk(0, 0).contentDirty = false;

        ref.layer().setOrigin(3f, 4f);
        Assert.assertEquals(TileChunk.DirtyState.FULL, layer.data.getChunk(0, 0).dirtyState);

        ref.tileAnimations().pause(1, 1);
        Assert.assertTrue(ref.tileAnimations().isPaused(1, 1));
        ref.tileAnimations().play(1, 1);
        Assert.assertTrue(ref.tileAnimations().isPlaying(1, 1));

        int cx = 1 / layer.data.chunkSize;
        int cy = 1 / layer.data.chunkSize;
        TileChunk chunk = layer.data.getChunk(cx, cy);
        int local = chunk.localIndexFor(
                1 - cx * layer.data.chunkSize,
                1 - cy * layer.data.chunkSize
        );

        // Reset chunk dirty state so local dirty tracking can be observed precisely.
        chunk.dirtyState = TileChunk.DirtyState.CLEAN;
        chunk.dirtyLocalIndices.clear();
        chunk.contentDirty = false;

        ref.tileAnimations().setFrame(1, 1, 1).setElapsedMs(1, 1, 50);
        ref.tileAnimations().stop(1, 1);

        Assert.assertEquals(TileAnimationPlayback.NONE, chunk.getAnimPlaybackState(local));
        Assert.assertEquals(TileChunk.DirtyState.PARTIAL, chunk.dirtyState);
        Assert.assertTrue("Stopping from a non-zero frame should dirty when visual frame changes",
                chunk.dirtyLocalIndices.contains(local));

        // Reset again to verify the no-dirty case from frame 0.
        chunk.dirtyState = TileChunk.DirtyState.CLEAN;
        chunk.dirtyLocalIndices.clear();
        chunk.contentDirty = false;

        ref.tileAnimations().restart(1, 1).setFrame(1, 1, 0);
        ref.tileAnimations().stop(1, 1);

        Assert.assertEquals("Stopping from frame 0 should keep same visual frame and not dirty",
                0, chunk.dirtyLocalIndices.size);
        Assert.assertEquals(TileChunk.DirtyState.CLEAN, chunk.dirtyState);

        ref.tiles().fillRect(0, 0, 2, 2, 100).clearRect(0, 0, 1, 1);
        ref.tiles().hLine(0, 2, 3, 100).vLine(2, 0, 3, 100).markAllDirty();
        ref.layer().setOrigin(3f, 4f).setVisible(false).setCollisionEnabled(false).resize(3, 3);
        Assert.assertEquals(3, ref.layer().width());
    }

    @Test
    public void invalidTiledRefSetterCannotPartiallyConstructCapability() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = world.create();
        world.process();

        TiledLayerRef ref = engine.api().tiled().ofEntityId(entity);
        Assert.assertFalse(ref.exists());
        ref.layer().setAtlasTag("partial");
        ref.layer().setAtlasTag("partial-again");

        Assert.assertFalse(world.getMapper(TiledLayerComponent.class).has(entity));
        Assert.assertEquals("", ref.layer().atlasTag());
        try {
            engine.api().tiled().requireEntityId(entity);
            Assert.fail("Expected a deterministic invalid-ref failure");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("entityId=" + entity));
        }
    }

    @Test
    public void ordinaryMultiMapLayerRequiresMapIdentityAndNeverChoosesArbitrarily() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int layer = createAuthoredLayer(engine, 6);
        int first = createTiledMap(world, 6);
        int second = createTiledMap(world, 6);
        world.process();

        Assert.assertTrue(engine.api().tiled().ofEntityId(first).exists());
        Assert.assertTrue(engine.api().tiled().ofEntityId(second).exists());
        Assert.assertFalse(engine.api().tiled().ofEntityId(layer).exists());
    }

    @Test
    public void tiledMapIsInsideDistinguishesEmptyCellsFromInvalidCoordinates() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        int entity = createTiledMapWithLayer(engine, 3);
        TiledLayerRef ref = engine.api().tiled().ofEntityId(entity);

        Assert.assertEquals(0, ref.tiles().get(0, 0));
        Assert.assertTrue(ref.layer().isInside(0, 0));
        Assert.assertTrue(ref.layer().isInside(3, 3));
        Assert.assertFalse(ref.layer().isInside(-1, 0));
        Assert.assertFalse(ref.layer().isInside(0, -1));
        Assert.assertFalse(ref.layer().isInside(4, 0));
        Assert.assertFalse(ref.layer().isInside(0, 4));
        Assert.assertFalse(engine.api().tiled().ofEntityId(999).layer().isInside(0, 0));

        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                ref.layer().setOrigin(Float.NaN, 2f);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                ref.spatial().setDefaultVolume(1f, Float.POSITIVE_INFINITY);
            }
        });
        TiledLayerData data = engine.getWorld().getMapper(TiledLayerComponent.class)
                .get(entity).data;
        Assert.assertEquals(0f, data.originX, 0f);
        Assert.assertEquals(0f, data.originY, 0f);
        Assert.assertEquals(0f, data.defaultTileAltitude, 0f);
        Assert.assertEquals(0f, data.defaultTileHeight, 0f);
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                ref.layer().resize(0, 4);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                ref.layer().resize(4, -1);
            }
        });
        Assert.assertEquals(4, ref.layer().width());
        Assert.assertEquals(4, ref.layer().height());

        engine.getWorld().delete(entity);
        engine.getWorld().process();
        Assert.assertFalse(ref.layer().isInside(0, 0));
    }

    @Test
    public void tiledMapApiSetsStaticTileId() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        int map = createTiledMapWithLayer(engine, 3);

        engine.api().tiled().requireEntityId(map).tiles().set(0, 0, 5);

        Assert.assertEquals(5, engine.api().tiled().requireEntityId(map).tiles().get(0, 0));
    }

    @Test
    public void tiledMapApiSetsAnimationByName() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        int entity = createTiledMapWithLayer(engine, 3);
        engine.getAnimatedTileRegistry().put(tileAnimationData(100, "test", new int[]{101, 102}, new int[]{100, 100}));

        engine.api().tiled().requireEntityId(entity).tiles().set(1, 0, "test");

        TiledLayerRef ref = engine.api().tiled().requireEntityId(entity);
        Assert.assertEquals(100, ref.tiles().get(1, 0));
        Assert.assertTrue(ref.tileAnimations().isAnimated(1, 0));
        Assert.assertEquals(100, engine.api().tiled().animations().animationId("test"));
    }

    @Test
    public void tiledMapApiRejectsUnknownAnimationName() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        int entity = createTiledMapWithLayer(engine, 3);

        try {
            engine.api().tiled().requireEntityId(entity).tiles().set(1, 0, "missing");
            Assert.fail("Expected unknown tiled animation name to fail");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("Unknown tiled animation name 'missing'"));
        }
    }

    @Test
    public void tiledAnimationPlayOnceHoldsLastFrameAndCanReplay() throws Exception {
        PixscapeEngine engine = setupEngineWithTiledAnimationSystem();
        int entity = createTiledMapWithLayer(engine, 3);
        engine.getAnimatedTileRegistry().put(tileAnimationData(
                100, "door_open_anim", new int[]{101, 102, 103}, new int[]{100, 100, 100}
        ));

        TiledLayerRef layer = engine.api().tiled().requireEntityId(entity);
        layer.tiles().set(1, 0, "door_open_anim");

        layer.tileAnimations().playOnce(1, 0);
        Assert.assertTrue(layer.tileAnimations().isPlaying(1, 0));
        Assert.assertFalse(layer.tileAnimations().isFinished(1, 0));
        Assert.assertEquals(0, layer.tileAnimations().currentFrame(1, 0));
        Assert.assertEquals(0, layer.tileAnimations().elapsedMs(1, 0));

        engine.getWorld().setDelta(0.299f);
        engine.getWorld().process();

        Assert.assertTrue(layer.tileAnimations().isPlaying(1, 0));
        Assert.assertFalse(layer.tileAnimations().isFinished(1, 0));
        Assert.assertEquals(2, layer.tileAnimations().currentFrame(1, 0));
        Assert.assertEquals(99, layer.tileAnimations().elapsedMs(1, 0));

        engine.getWorld().setDelta(0.002f);
        engine.getWorld().process();

        Assert.assertFalse(layer.tileAnimations().isPlaying(1, 0));
        Assert.assertTrue(layer.tileAnimations().isPaused(1, 0));
        Assert.assertTrue(layer.tileAnimations().isFinished(1, 0));
        Assert.assertEquals(2, layer.tileAnimations().currentFrame(1, 0));
        Assert.assertEquals(0, layer.tileAnimations().elapsedMs(1, 0));

        layer.tileAnimations().restart(1, 0);
        Assert.assertTrue(layer.tileAnimations().isPlaying(1, 0));
        Assert.assertFalse(layer.tileAnimations().isFinished(1, 0));
        Assert.assertEquals(0, layer.tileAnimations().currentFrame(1, 0));

        engine.getWorld().setDelta(0.301f);
        engine.getWorld().process();

        Assert.assertTrue(layer.tileAnimations().isFinished(1, 0));
        Assert.assertEquals(2, layer.tileAnimations().currentFrame(1, 0));
    }

    @Test
    public void tiledAnimationPlayOnceWithoutHoldUsesStopVisualButKeepsFinishedQuery() throws Exception {
        PixscapeEngine engine = setupEngineWithTiledAnimationSystem();
        int entity = createTiledMapWithLayer(engine, 3);
        engine.getAnimatedTileRegistry().put(tileAnimationData(
                100, "door_open_anim", new int[]{101, 102}, new int[]{100, 100}
        ));

        TiledLayerRef layer = engine.api().tiled().requireEntityId(entity);
        layer.tiles().set(1, 0, "door_open_anim");
        layer.tileAnimations().playOnce(1, 0, false);

        engine.getWorld().setDelta(0.201f);
        engine.getWorld().process();

        Assert.assertFalse(layer.tileAnimations().isPlaying(1, 0));
        Assert.assertFalse(layer.tileAnimations().isPaused(1, 0));
        Assert.assertTrue(layer.tileAnimations().isFinished(1, 0));
        Assert.assertEquals("Non-holding one-shots return to the same visual frame as stop().",
                0, layer.tileAnimations().currentFrame(1, 0));
    }

    @Test
    public void tiledAnimationLoopingCellsStillLoopByDefault() throws Exception {
        PixscapeEngine engine = setupEngineWithTiledAnimationSystem();
        int entity = createTiledMapWithLayer(engine, 3);
        engine.getAnimatedTileRegistry().put(tileAnimationData(
                100, "water_loop", new int[]{101, 102}, new int[]{100, 100}
        ));

        TiledLayerRef layer = engine.api().tiled().requireEntityId(entity);
        layer.tiles().set(1, 0, "water_loop");

        engine.getWorld().setDelta(0.25f);
        engine.getWorld().process();

        Assert.assertTrue(layer.tileAnimations().isPlaying(1, 0));
        Assert.assertFalse(layer.tileAnimations().isFinished(1, 0));
        Assert.assertEquals(0, layer.tileAnimations().currentFrame(1, 0));
        Assert.assertEquals(50, layer.tileAnimations().elapsedMs(1, 0));
    }

    @Test
    public void tiledAnimationPauseAndSetFrameKeepWorkingWithOneShotMode() throws Exception {
        PixscapeEngine engine = setupEngineWithTiledAnimationSystem();
        int entity = createTiledMapWithLayer(engine, 3);
        engine.getAnimatedTileRegistry().put(tileAnimationData(
                100, "door_open_anim", new int[]{101, 102, 103}, new int[]{100, 100, 100}
        ));

        TiledLayerRef layer = engine.api().tiled().requireEntityId(entity);
        layer.tiles().set(1, 0, "door_open_anim");
        layer.tileAnimations().playOnce(1, 0).setFrame(1, 0, 1).setElapsedMs(1, 0, 25).pause(1, 0);

        Assert.assertTrue(layer.tileAnimations().isPaused(1, 0));
        Assert.assertFalse(layer.tileAnimations().isFinished(1, 0));
        Assert.assertEquals(1, layer.tileAnimations().currentFrame(1, 0));
        Assert.assertEquals(25, layer.tileAnimations().elapsedMs(1, 0));

        engine.getWorld().setDelta(0.5f);
        engine.getWorld().process();

        Assert.assertEquals("Paused cells should not advance.",
                1, layer.tileAnimations().currentFrame(1, 0));
        Assert.assertEquals(25, layer.tileAnimations().elapsedMs(1, 0));
    }

    @Test
    public void tiledAnimationCellsUsingSameAssetHaveIndependentPlaybackState() throws Exception {
        PixscapeEngine engine = setupEngineWithTiledAnimationSystem();
        int entity = createTiledMapWithLayer(engine, 3);
        engine.getAnimatedTileRegistry().put(tileAnimationData(
                100, "door_open_anim", new int[]{101, 102, 103}, new int[]{100, 100, 100}
        ));

        TiledLayerRef layer = engine.api().tiled().requireEntityId(entity);
        layer.tiles().set(1, 0, "door_open_anim");
        layer.tiles().set(2, 0, "door_open_anim");

        layer.tileAnimations().playOnce(1, 0, true);
        layer.tileAnimations().pause(2, 0).setFrame(2, 0, 1);

        engine.getWorld().setDelta(0.301f);
        engine.getWorld().process();

        Assert.assertTrue(layer.tileAnimations().isFinished(1, 0));
        Assert.assertEquals(2, layer.tileAnimations().currentFrame(1, 0));

        Assert.assertFalse(layer.tileAnimations().isFinished(2, 0));
        Assert.assertTrue(layer.tileAnimations().isPaused(2, 0));
        Assert.assertEquals(1, layer.tileAnimations().currentFrame(2, 0));
    }

    @Test
    public void ecsExpertAccessAndLightFacade() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int e = world.create();
        world.edit(e).create(PointLightComponent.class);
        world.edit(e).create(ConeLightComponent.class);
        world.process();

        ECSAPI ecs = engine.api().ecs();
        Assert.assertSame(world, ecs.world());
        Assert.assertNotNull(ecs.mapper(TransformComponent.class));
        Assert.assertNotNull(ecs.system(DirtyTrackerSystem.class));
        Assert.assertNotNull(ecs.identityRegistry());
        Assert.assertNotNull(ecs.tagRegistry());

        EntityRef ref = engine.api().entities().ofEntityId(e);
        Assert.assertTrue(ref.light().hasPoint());
        Assert.assertTrue(ref.light().hasCone());
    }

    @Test
    public void shaderFacadeDoesNotCreateRenderCapabilityOrOrphanParams() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int ordinary = world.create();
        int orphanParams = world.create();
        ShaderParamsComponent existingParams =
                world.getMapper(ShaderParamsComponent.class).create(orphanParams);
        existingParams.floats.add(new ShaderFloatParam("existing", 3f));
        world.process();

        ShaderFacade ordinaryShader = engine.api().entities().ofEntityId(ordinary).shader();
        Assert.assertFalse(ordinaryShader.exists());
        ordinaryShader.use("texture-array-default").setFloat("u_time", 1f).clear();

        Assert.assertFalse(world.getMapper(RenderMaterialComponent.class).has(ordinary));
        Assert.assertFalse(world.getMapper(ShaderParamsComponent.class).has(ordinary));

        ShaderFacade orphanShader = engine.api().entities().ofEntityId(orphanParams).shader();
        Assert.assertFalse(orphanShader.exists());
        orphanShader.setFloat("u_time", 2f).clearFloats();

        Assert.assertFalse(world.getMapper(RenderMaterialComponent.class).has(orphanParams));
        Assert.assertEquals(1, existingParams.floats.size);
        Assert.assertEquals("existing", existingParams.floats.first().name);

        ordinaryShader.use(" ").setFloat(" ", 2f);
        Assert.assertFalse(world.getMapper(ShaderParamsComponent.class).has(ordinary));
    }

    @Test
    public void shaderUseValidatesBeforePublishingMaterialOrDirtyState() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int e = world.create();
        RenderMaterialComponent material = world.edit(e).create(RenderMaterialComponent.class);
        world.edit(e).create(ShaderParamsComponent.class);
        world.process();

        EntityRef ref = engine.api().entities().ofEntityId(e);
        Assert.assertTrue(ref.shader().exists());
        String valid = "__valid_shader_for_facade_test__";
        String unknown = "__missing_shader_for_test__";
        ObjectIntMap<String> shaderNames = shaderNameIndex();
        shaderNames.put(valid, 4242);
        try {
            ref.shader().use(valid).setFloat("u_time", 1f);
            Assert.assertEquals(4242, material.shaderIdx);
            Assert.assertEquals(valid, ref.shader().shader());
            Assert.assertEquals(1f, ref.shader().getFloat("u_time", 0f), 0.0001f);

            DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
            dirty.clearAll();
            assertInvalidShaderRejected(ref.shader(), unknown);
            Assert.assertEquals(4242, material.shaderIdx);
            Assert.assertTrue(ref.shader().hasFloat("u_time"));
            Assert.assertEquals(1f, ref.shader().getFloat("u_time", 0f), 0.0001f);
            Assert.assertFalse(dirty.isDirty(
                    e, games.pixscape.runtime.render.DirtyBits.MATERIAL));

            assertInvalidShaderRejected(ref.shader(), "   ");
            Assert.assertEquals(4242, material.shaderIdx);
        } finally {
            shaderNames.remove(valid, -1);
        }
    }

    @Test
    public void blankShaderUniformMutationFailsBeforeParameterMutation() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int withoutParams = world.create();
        world.edit(withoutParams).create(RenderMaterialComponent.class);
        int withParams = world.create();
        world.edit(withParams).create(RenderMaterialComponent.class);
        ShaderParamsComponent existing = world.edit(withParams).create(ShaderParamsComponent.class);
        existing.floats.add(new ShaderFloatParam("existing", 3f));
        world.process();

        assertInvalidUniformRejected(
                engine.api().entities().ofEntityId(withoutParams).shader(), " ", false);
        Assert.assertFalse(world.getMapper(ShaderParamsComponent.class).has(withoutParams));

        ShaderFacade shader = engine.api().entities().ofEntityId(withParams).shader();
        assertInvalidUniformRejected(shader, null, false);
        assertInvalidUniformRejected(shader, "", true);
        Assert.assertEquals(1, existing.floats.size);
        Assert.assertEquals("existing", existing.floats.first().name);
        Assert.assertEquals(3f, existing.floats.first().value, 0f);
    }

    @Test
    public void tiledAnimationsGetReturnsEphemeralReusedView() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        TiledAnimationsAPI animations = engine.api().tiled().animations();

        animations.put(100, new int[]{1, 2}, new int[]{10, 20});
        animations.put(200, new int[]{3, 4, 5}, new int[]{11, 22, 33});

        TileAnimationDefView first = animations.get(100);
        Assert.assertNotNull(first);
        Assert.assertEquals(100, first.id());
        Assert.assertEquals(2, first.frameCount());

        TileAnimationDefView second = animations.get(200);
        Assert.assertNotNull(second);
        Assert.assertSame("View is intentionally reused/ephemeral", first, second);
        Assert.assertEquals(200, first.id());
        Assert.assertEquals(3, first.frameCount());
        Assert.assertEquals(5, first.frameAssetId(2));
    }

    @Test
    public void assetsRegionResolvesKnownAssetId() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));

        AssetRegionRef region = engine.api().assets().region(42);

        Assert.assertEquals(42, region.assetId());
        Assert.assertNotNull(region);
        Assert.assertTrue(region.isCurrent());
        Assert.assertEquals(16f, region.width(), 0.0001f);
        Assert.assertEquals(24f, region.height(), 0.0001f);
        Assert.assertTrue(engine.api().assets().contains(42));
        Assert.assertFalse(engine.api().assets().contains(99));
    }

    @Test
    public void assetsByIdUseOneBindingLookupAndNoGlobalRegionInspection() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        FakeAtlasRuntimeService atlas = new FakeAtlasRuntimeService(42);
        setField(engine, "atlasRuntimeService", atlas);

        for (int i = 0; i < 10000; i++) {
            Assert.assertNotNull(engine.api().assets().region(42));
        }
        Assert.assertEquals(10000, atlas.resolveBindingCalls);

        for (int i = 0; i < 10000; i++) {
            Assert.assertTrue(engine.api().assets().contains(42));
        }
        Assert.assertEquals(20000, atlas.resolveBindingCalls);

        for (int i = 0; i < 10000; i++) {
            Assert.assertFalse(engine.api().assets().contains(99));
        }
        Assert.assertEquals(30000, atlas.resolveBindingCalls);
    }

    @Test
    public void publicAssetMetadataIsStableAcrossLookupsAndSpawn() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        FakeAtlasRuntimeService atlas = new FakeAtlasRuntimeService(42);
        setField(engine, "atlasRuntimeService", atlas);

        AssetRegionRef first = engine.api().assets().region(42);
        Assert.assertSame(atlas.binding.reference(0), first);
        Assert.assertTrue(first.isCurrent());

        Assert.assertEquals(0f, atlas.binding.firstRegion().getU(), 0f);
        Assert.assertEquals(1f, atlas.binding.firstRegion().getU2(), 0f);
        AssetRegionRef second = engine.api().assets().region(42);
        Assert.assertEquals(0f, second.u1(), 0f);
        Assert.assertEquals(1f, second.u2(), 0f);

        SpriteRef sprite = engine.api().sprites().spawn(42, 0f, 0f);
        TextureRegionComponent rendered = engine.getWorld()
                .getMapper(TextureRegionComponent.class)
                .get(sprite.entityId());
        Assert.assertEquals(0f, rendered.u1, 0f);
        Assert.assertEquals(1f, rendered.u2, 0f);
    }

    @Test
    public void massiveSpriteSpawnUsesOneBindingLookupPerEntity() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        FakeAtlasRuntimeService atlas = new FakeAtlasRuntimeService(42);
        setField(engine, "atlasRuntimeService", atlas);

        for (int i = 0; i < 2000; i++) {
            engine.api().sprites().spawn(42, i, i);
        }

        Assert.assertEquals(2000, atlas.resolveBindingCalls);
    }

    @Test
    public void spritesSpawnCreatesRenderableEntity() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));
        World world = engine.getWorld();

        SpriteRef ref = engine.api().sprites().spawn(42, 10f, 20f);

        Assert.assertTrue(world.getEntityManager().isActive(ref.entityId()));
        Assert.assertTrue(world.getMapper(TransformComponent.class).has(ref.entityId()));
        Assert.assertTrue(world.getMapper(DimensionsComponent.class).has(ref.entityId()));
        Assert.assertTrue(world.getMapper(AssetRefComponent.class).has(ref.entityId()));
        Assert.assertTrue(world.getMapper(TextureRegionComponent.class).has(ref.entityId()));
        Assert.assertTrue(world.getMapper(RenderMaterialComponent.class).has(ref.entityId()));
        Assert.assertTrue(world.getMapper(VisibilityComponent.class).has(ref.entityId()));
        Assert.assertFalse(world.getMapper(LayerComponent.class).has(ref.entityId()));
        Assert.assertTrue(world.getMapper(EntityIndexComponent.class).has(ref.entityId()));

        Assert.assertEquals(10f, ref.transform().x(), 0.0001f);
        Assert.assertEquals(20f, ref.transform().y(), 0.0001f);
        Assert.assertEquals(42, ref.sprite().assetId());
        Assert.assertTrue(world.getMapper(TextureRegionComponent.class).get(ref.entityId()).valid);
        Assert.assertEquals(7, world.getMapper(RenderMaterialComponent.class).get(ref.entityId()).textureHandle);
    }

    @Test
    public void spriteAltitudeYieldsToSpatialOwnerUntilFootprintRemoval() throws Exception {
        var rendered = new DynamicEntityRenderState(8);
        var world = new World(new WorldConfigurationBuilder().with(new DirtyTrackerSystem(16),
                new GameObjectHierarchySystem(), new UpdateWorldGeometrySystem(), new RenderSpriteSyncSystem(rendered),
                new GameObjectCompositionSystem(rendered), new DirtyFlushSystem()).build());
        var ids = new games.pixscape.runtime.service.IdentityRegistry();
        ids.bind(world, new SceneMetaRuntime());
        try {
            var engine = new PixscapeEngine();
            setField(engine, "world", world);
            int root = world.create();
            world.getMapper(GameObjectComponent.class).create(root);
            world.getMapper(TransformComponent.class).create(root);
            world.getMapper(EntityIndexComponent.class).create(root);
            ids.ensureStableId(root);
            int e = createRenderableSprite(world);
            ids.ensureStableId(e);
            world.getMapper(GameObjectMemberComponent.class).create(e).parentStableId = ids.getStableId(root);
            world.process();
            int slot = rendered.renderSlotForEntity(e);
            float baseline = rendered.y1[slot];
            var sprite = engine.api().entities().ofEntityId(e).sprite();
            sprite.setAltitude(150);
            world.process();
            for (int owner : new int[]{root, e}) {
                var spatial = engine.api().entities().ofEntityId(owner).spatial();
                spatial.setAltitude(40);
                Assert.assertThrows(IllegalStateException.class, () -> sprite.setAltitude(45));
                Assert.assertEquals(0, sprite.altitude(), 0);
                Assert.assertEquals(40, spatial.altitude(), 0);
                world.process();
                Assert.assertEquals(baseline, rendered.y1[slot], 0);
                spatial.removeFootprint();
                Assert.assertEquals(150, sprite.altitude(), 0);
                world.process();
                Assert.assertEquals(baseline + 150, rendered.y1[slot], 0);
            }
        } finally {
            ids.bind(null, null);
            world.dispose();
        }
    }

    @Test
    public void animationAltitudeUpdatesCullingAndCasterOnTheNextFrame() throws Exception {
        var state = new DynamicEntityRenderState(8);
        var dirty = new DirtyTrackerSystem(64);
        var camera = new OrthographicCamera(64, 64);
        camera.update();
        var queue = new FrameRenderQueue(4);
        var engine = new PixscapeEngine();
        var atlas = new AtlasRuntimeService() {
            final AtlasAssetBinding frames = AtlasBindingTestFactory.trimmedFrames();

            @Override
            public AtlasAssetBinding resolveBinding(int assetId, String tag) {
                return frames;
            }
        };
        var world = new World(new WorldConfigurationBuilder().with(dirty, new UpdateWorldGeometrySystem(),
                new AnimationSystem(engine.getAnimationRegistry(), atlas),
                new RenderSpriteSyncSystem(state), new CullingSystem(camera, state),
                new LightingGeometrySystem(state, new TiledRenderState(4), queue, new LayerStateSOA(1)),
                new DirtyFlushSystem()).build());
        try {
            setField(engine, "world", world);
            int e = createAnimatedSprite(engine, world, "flight", 0, 1);
            world.setDelta(0f);
            SpriteFacade bird = engine.api().entities().ofEntityId(e).sprite();
            var surfaces = world.getMapper(SurfaceLightingComponent.class);
            world.process();
            int slot = state.renderSlotForEntity(e);
            float baseline = state.y1[slot];
            Assert.assertEquals(0, bird.altitude(), 0);
            bird.setAltitude(0);
            for (float invalid : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
                Assert.assertThrows(IllegalArgumentException.class, () -> bird.setAltitude(invalid));
            }
            Assert.assertFalse(surfaces.has(e));
            Assert.assertTrue(state.visible[slot]);
            Assert.assertSame(bird, bird.setAltitude(150));
            var settings = surfaces.get(e);
            settings.receiveLight = false;
            settings.shadowCaster = true;
            settings.anchorU = .3f;
            world.process();
            Assert.assertEquals(150, bird.altitude(), 0);
            Assert.assertEquals(baseline + 150, state.y1[slot], 0);
            Assert.assertFalse(state.visible[slot]);
            Assert.assertFalse(queue.lighting.casters.first().surface.receiveLight);
            float[] first = queue.lighting.casters.first().surface.vertices.clone();
            world.setDelta(.5f);
            world.process();
            Assert.assertEquals(1, world.getMapper(AnimationComponent.class).get(e).frame);
            Assert.assertEquals(8, world.getMapper(TextureRegionComponent.class).get(e).pixW);
            Assert.assertEquals(.5f, state.u1[slot], 0);
            Assert.assertArrayEquals(first, queue.lighting.casters.first().surface.vertices, 0);
            bird.setAltitude(150);
            Assert.assertEquals(0, dirty.coarseBits(e));
            settings.shadowCaster = false;
            bird.setAltitude(-7);
            world.process();
            Assert.assertTrue(state.visible[slot]);
            Assert.assertEquals(0, queue.lighting.casters.size);
            Assert.assertEquals(.3f, settings.anchorU, 0);
            Assert.assertFalse(settings.receiveLight);
            queue.lightingEnabled = false;
            bird.setAltitude(50);
            world.process();
            Assert.assertEquals(baseline + 50, state.y1[slot], 0);
            Assert.assertFalse(world.getMapper(SpatialFootprintComponent.class).has(e));
            settings.surface = SurfaceLightingComponent.Surface.GROUND;
            Assert.assertThrows(IllegalStateException.class, () -> bird.setAltitude(0));
            settings.surface = SurfaceLightingComponent.Surface.SPRITE;
            settings.description = new games.pixscape.runtime.render.lighting.LocalSurfaceDescription();
            Assert.assertThrows(IllegalStateException.class, () -> bird.setAltitude(0));
            settings.description = null;
            world.getMapper(SpatialFootprintComponent.class).create(e);
            Assert.assertThrows(IllegalStateException.class, () -> bird.setAltitude(0));
            Assert.assertEquals(50, settings.altitude, 0);
            world.delete(e);
            world.process();
            Assert.assertSame(bird, bird.setAltitude(10));
            Assert.assertEquals(0, bird.altitude(), 0);
        } finally {
            world.dispose();
        }
    }

    @Test
    public void spriteRepeatFacadeSynchronizesAuthoredAndDerivedState() throws Exception {
        DynamicEntityRenderState state = new DynamicEntityRenderState(8);
        DirtyTrackerSystem dirty = new DirtyTrackerSystem(64);
        World world = new World(new WorldConfigurationBuilder()
                .with(dirty, new UpdateWorldGeometrySystem(),
                        new RenderSpriteSyncSystem(state), new DirtyFlushSystem())
                .build());
        PixscapeEngine engine = new PixscapeEngine();
        setField(engine, "world", world);
        int entity = createRenderableSprite(world);
        SpriteFacade sprite = engine.api().entities().ofEntityId(entity).sprite();

        Assert.assertFalse(sprite.repeatsX());
        Assert.assertFalse(sprite.repeatsY());
        Assert.assertFalse(world.getMapper(RenderRepeatComponent.class).has(entity));
        world.process();
        int slot = state.renderSlotForEntity(entity);
        Assert.assertEquals(RenderRepeatFlags.NONE, state.repeatFlags[slot]);

        assertRepeat(world, state, entity, sprite, true, false, RenderRepeatFlags.REPEAT_X);
        assertRepeat(world, state, entity, sprite, false, true, RenderRepeatFlags.REPEAT_Y);
        assertRepeat(world, state, entity, sprite, true, true, RenderRepeatFlags.ANY);
        assertRepeat(world, state, entity, sprite, false, false, RenderRepeatFlags.NONE);
    }

    @Test
    public void animatedSpriteStoresRepeatButRendererSuppressesIt() throws Exception {
        DynamicEntityRenderState state = new DynamicEntityRenderState(8);
        World world = new World(new WorldConfigurationBuilder()
                .with(new DirtyTrackerSystem(64), new UpdateWorldGeometrySystem(),
                        new RenderSpriteSyncSystem(state), new DirtyFlushSystem())
                .build());
        PixscapeEngine engine = new PixscapeEngine();
        setField(engine, "world", world);
        int entity = createRenderableSprite(world);
        world.getMapper(AnimationComponent.class).create(entity);

        SpriteFacade sprite = engine.api().entities().ofEntityId(entity).sprite();
        sprite.setRepeat(true, true);
        world.process();

        int slot = state.renderSlotForEntity(entity);
        Assert.assertTrue(sprite.repeatsX());
        Assert.assertTrue(sprite.repeatsY());
        Assert.assertEquals(RenderRepeatFlags.NONE, state.repeatFlags[slot]);
    }

    @Test
    public void spritesSpawnMissingAssetGivesClearError() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));

        try {
            engine.api().sprites().spawn(99, 0f, 0f);
            Assert.fail("Expected missing asset to fail");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("Runtime Availability"));
            Assert.assertTrue(expected.getMessage().contains("current scene atlas"));
        }
    }

    @Test
    public void spriteRefDelegatesTransformSpriteAndShader() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));
        SpriteRef ref = engine.api().sprites().spawn(42, 0f, 0f)
                .position(2f, 3f)
                .scale(2f)
                .rotationRad(1f)
                .tint(1f, 0f, 0f, 1f)
                .alpha(0.5f);

        Assert.assertEquals(2f, ref.transform().x(), 0.0001f);
        Assert.assertEquals(3f, ref.transform().y(), 0.0001f);
        Assert.assertEquals(2f, ref.transform().scaleX(), 0.0001f);
        Assert.assertEquals(1f, ref.transform().rotationRad(), 0.0001f);
        Assert.assertSame(ref.entity(), ref.entity());
        Assert.assertNotNull(ref.shader());
    }

    @Test
    public void highLevelRefsRemoveThroughEntityRefAndAreIdempotent() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));
        engine.getAnimationRegistry().put(animationDef(42, "hero"));
        World world = engine.getWorld();

        SpriteRef sprite = engine.api().sprites().spawn(42, 0f, 0f);
        int spriteEntity = sprite.entityId();
        sprite.remove();
        sprite.remove();
        world.process();
        Assert.assertFalse(world.getEntityManager().isActive(spriteEntity));

        AnimationRef animation = engine.api().animations().spawn(42, 0f, 0f);
        int animationEntity = animation.entityId();
        animation.remove();
        animation.remove();
        world.process();
        Assert.assertFalse(world.getEntityManager().isActive(animationEntity));

        ParticleRef particle = engine.api().particles().spawn("impact", 0f, 0f);
        int particleEntity = particle.entityId();
        particle.remove();
        particle.remove();
        world.process();
        Assert.assertFalse(world.getEntityManager().isActive(particleEntity));
    }

    @Test
    public void particlesSpawnCreatesParticleEntity() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        ParticleRef ref = engine.api().particles().spawn("impact", 5f, 6f);
        World world = engine.getWorld();

        Assert.assertTrue(world.getMapper(TransformComponent.class).has(ref.entityId()));
        Assert.assertTrue(world.getMapper(ParticleEmitterComponent.class).has(ref.entityId()));
        Assert.assertFalse(world.getMapper(DimensionsComponent.class).has(ref.entityId()));
        Assert.assertFalse(world.getMapper(AABBComponent.class).has(ref.entityId()));
        Assert.assertFalse(world.getMapper(OrientedBoundsComponent.class).has(ref.entityId()));
        ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class).get(ref.entityId());
        Assert.assertEquals("impact.p", emitter.effectPath);
        Assert.assertTrue(emitter.looping);
        Assert.assertFalse(emitter.autoRemoveWhenComplete);
        Assert.assertTrue(emitter.playRequested);

        ref.loop(false).pause().play().scale(3f);
        Assert.assertFalse(emitter.looping);
        Assert.assertEquals(3f, ref.transform().scaleX(), 0.0001f);
    }

    @Test
    public void persistentParticleCompletesWithoutRemovingEntityAndCanRestart() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        ParticleRef ref = engine.api().particles().spawn("impact", 5f, 6f);
        ParticleEmitterComponent emitter = engine.getWorld()
                .getMapper(ParticleEmitterComponent.class).get(ref.entityId());

        ref.loop(false).stop();
        Assert.assertSame(ref, ref.restart());
        Assert.assertTrue(emitter.restartRequested);
        Assert.assertFalse(emitter.paused);
        Assert.assertFalse(emitter.looping);
        Assert.assertFalse(emitter.autoRemoveWhenComplete);
        Assert.assertEquals("impact.p", emitter.effectPath);
        engine.getWorld().process();

        Assert.assertTrue(ref.entity().exists());
        Assert.assertTrue(ref.particles().exists());

        ref.restart();
        engine.getWorld().process();
        Assert.assertTrue(ref.entity().exists());
    }

    @Test
    public void staleParticleRestartIsSafeAndInert() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        ParticleRef ref = engine.api().particles().spawn("impact", 5f, 6f);

        ref.remove();
        engine.getWorld().process();

        Assert.assertFalse(ref.entity().exists());
        Assert.assertSame(ref, ref.restart());
        Assert.assertFalse(ref.entity().exists());
    }

    @Test
    public void particlesSpawnRejectsUndeclaredResourceWithoutCreatingEntity()
            throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entitiesBefore = world.getAspectSubscriptionManager()
                .get(Aspect.all()).getEntities().size();

        IllegalStateException unavailable = Assert.assertThrows(
                IllegalStateException.class,
                () -> engine.api().particles().spawn("undeclared.p", 0f, 0f));

        Assert.assertTrue(unavailable.getMessage().contains("Runtime Availability"));
        Assert.assertEquals(entitiesBefore,
                world.getAspectSubscriptionManager()
                        .get(Aspect.all()).getEntities().size());
    }

    @Test
    public void particlesOneshotCreatesNonLoopingParticleEntity() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        ParticleRef ref = engine.api().particles().oneshot("impact.p", 1f, 2f);
        ParticleEmitterComponent emitter = engine.getWorld().getMapper(ParticleEmitterComponent.class).get(ref.entityId());
        World world = engine.getWorld();

        Assert.assertEquals("impact.p", emitter.effectPath);
        Assert.assertFalse(emitter.looping);
        Assert.assertTrue(emitter.autoRemoveWhenComplete);
        Assert.assertTrue(emitter.restartRequested);
        Assert.assertFalse(world.getMapper(DimensionsComponent.class).has(ref.entityId()));
        Assert.assertFalse(world.getMapper(AABBComponent.class).has(ref.entityId()));
        Assert.assertFalse(world.getMapper(OrientedBoundsComponent.class).has(ref.entityId()));
    }

    @Test
    public void completedOneshotRemovesItsEntity() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        ParticleRef ref = engine.api().particles().oneshot("impact.p", 1f, 2f);

        engine.getWorld().process();
        engine.getWorld().process();

        Assert.assertFalse(ref.entity().exists());
    }

    @Test
    public void spawnedParticleCanFinishEmissionAndRetire() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        ParticleRef ref = engine.api().particles().spawn("impact.p", 1f, 2f);
        ParticleEmitterComponent emitter = engine.getWorld().getMapper(ParticleEmitterComponent.class)
                .get(ref.entityId());

        ref.complete();
        Assert.assertFalse(emitter.looping);
        Assert.assertTrue(emitter.autoRemoveWhenComplete);
        Assert.assertTrue(emitter.completionRequested);
        engine.getWorld().process();

        Assert.assertFalse(emitter.completionRequested);
        engine.getWorld().process();
        Assert.assertFalse(ref.entity().exists());
    }

    @Test
    public void particleFacadeCreationAlsoRequiresTransformWithoutProxies() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = world.create();
        world.process();

        engine.api().entities().ofEntityId(entity).particles().setEffect("fire.p", "main");

        Assert.assertTrue(world.getMapper(ParticleEmitterComponent.class).has(entity));
        Assert.assertTrue(world.getMapper(TransformComponent.class).has(entity));
        Assert.assertFalse(world.getMapper(DimensionsComponent.class).has(entity));
        Assert.assertFalse(world.getMapper(AABBComponent.class).has(entity));
        Assert.assertFalse(world.getMapper(OrientedBoundsComponent.class).has(entity));
    }

    @Test
    public void particleFacadeRejectsMalformedIdentityBeforeAuthoredMutation() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = world.create();
        world.edit(entity).create(TransformComponent.class);
        ParticleEmitterComponent emitter = world.edit(entity).create(ParticleEmitterComponent.class);
        emitter.effectPath = "live-a.p";
        emitter.atlasTag = "atlas-a";
        int arbitrary = world.create();
        world.process();

        ParticleFacade facade = engine.api().entities().ofEntityId(entity).particles();
        assertInvalidParticleIdentityRejected(facade, " ", "atlas-b");
        assertInvalidParticleIdentityRejected(facade, "b.p", null);
        Assert.assertEquals("live-a.p", emitter.effectPath);
        Assert.assertEquals("atlas-a", emitter.atlasTag);

        ParticleFacade arbitraryFacade = engine.api().entities().ofEntityId(arbitrary).particles();
        assertInvalidParticleIdentityRejected(arbitraryFacade, "", "main");
        Assert.assertFalse(world.getMapper(TransformComponent.class).has(arbitrary));
        Assert.assertFalse(world.getMapper(ParticleEmitterComponent.class).has(arbitrary));

        IllegalStateException unavailable = Assert.assertThrows(
                IllegalStateException.class,
                () -> facade.setEffect("unavailable-but-well-formed.p", "missing-atlas"));
        Assert.assertTrue(unavailable.getMessage().contains("Runtime Availability"));
        Assert.assertEquals("live-a.p", emitter.effectPath);
        Assert.assertEquals("atlas-a", emitter.atlasTag);
        Assert.assertTrue(facade.exists());
    }

    @Test
    public void transformAndSpatialFacadesRemainAuthoredBuilders() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int transformEntity = world.create();
        int spatialEntity = world.create();
        world.process();

        engine.api().entities().ofEntityId(transformEntity).transform().setPosition(3f, 4f);
        engine.api().entities().ofEntityId(spatialEntity).spatial().setAltitude(2f);

        TransformComponent transform =
                world.getMapper(TransformComponent.class).get(transformEntity);
        SpatialRepresentationComponent spatial =
                world.getMapper(SpatialRepresentationComponent.class).get(spatialEntity);
        Assert.assertEquals(3f, transform.x, 0f);
        Assert.assertEquals(4f, transform.y, 0f);
        Assert.assertEquals(2f, world.getMapper(games.pixscape.runtime.component.spatial.SpatialFootprintComponent.class).get(spatialEntity).altitude, 0f);
        Assert.assertNull(spatial);
    }

    @Test
    public void animationsSpawnCreatesAnimatedEntityFromAuthoredDefinition() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));
        AnimationDefData definition = animationDef(42, "hero");
        definition.currentClip = "default";
        definition.clips.clear();
        definition.clips.add(animationClip("default", 0, 7, false));
        engine.getAnimationRegistry().put(definition);
        AnimationRef ref = engine.api().animations().spawn(42, 7f, 8f)
                .fps(18f)
                .loop(false)
                .play();

        World world = engine.getWorld();
        Assert.assertTrue(world.getMapper(AnimationComponent.class).has(ref.entityId()));
        AnimationComponent animation = world.getMapper(AnimationComponent.class).get(ref.entityId());
        Assert.assertEquals("default", animation.currentClip);
        Assert.assertArrayEquals(new int[]{42}, animation.animationAssetIds.toArray());
        Assert.assertNotNull(engine.getAnimationRegistry().getByAssetId(42).clip("default"));
        Assert.assertEquals(18f, animation.fps, 0.0001f);
        Assert.assertFalse(animation.loop);
        Assert.assertTrue(animation.playing);
        Assert.assertSame(ref.animation(), engine.api().animations().get(ref.entity()));

        ref.animation().setClip("default").setStateTime(2f);
        Assert.assertEquals("default", ref.animation().clip());
        Assert.assertEquals(2f, ref.animation().stateTime(), 0f);
    }

    @Test
    public void animationsSpawnRejectsUnknownAnimationAssetsWithoutAtlasFallback() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));

        assertUnknownAnimationRejected(new Runnable() {
            @Override
            public void run() {
                engine.api().animations().spawn(42, 0f, 0f);
            }
        }, "id: 42");
        assertUnknownAnimationRejected(new Runnable() {
            @Override
            public void run() {
                engine.api().animations().spawn("hero", 0f, 0f);
            }
        }, "name: 'hero'");

        Assert.assertEquals(0, engine.getAnimationRegistry().size());
    }

    @Test
    public void animationClipSelectionIsStrictAndFailureAtomic() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = createAnimatedSprite(
                engine, world, "idle", 0, 2,
                animationClip("walk", 3, 5, false));
        AnimationComponent animation = world.getMapper(AnimationComponent.class).get(entity);
        animation.currentClip = "idle";
        animation.frame = 2;
        animation.stateTime = 1.5f;
        animation.playing = false;
        animation.loop = true;
        world.process();
        AnimationFacade facade = engine.api().entities().ofEntityId(entity).animation();
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        assertInvalidClipRejected(facade, "missing", false);
        assertAnimationIdleStateUnchanged(animation);
        assertInvalidClipRejected(facade, "missing", true);
        assertAnimationIdleStateUnchanged(animation);
        assertInvalidClipRejected(facade, null, false);
        assertInvalidClipRejected(facade, "   ", true);
        assertAnimationIdleStateUnchanged(animation);
        Assert.assertEquals(7,
                world.getMapper(RenderMaterialComponent.class).get(entity).textureHandle);
        Assert.assertFalse(dirty.isDirty(
                entity, games.pixscape.runtime.render.DirtyBits.MATERIAL));

        facade.setClip("walk");
        Assert.assertEquals("walk", animation.currentClip);
        Assert.assertEquals(-1, animation.frame);
        Assert.assertEquals(0f, animation.stateTime, 0f);
        Assert.assertFalse(animation.playing);
        facade.play("idle");
        Assert.assertEquals("idle", animation.currentClip);
        Assert.assertTrue(animation.playing);
    }

    @Test
    public void animationFpsAcceptsZeroAndRejectsInvalidValuesAtomically() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = createAnimatedSprite(engine, world, "idle", 0, 2);
        world.process();
        AnimationFacade facade = engine.api().entities().ofEntityId(entity).animation();

        facade.setFps(0f);
        Assert.assertEquals(0f, facade.fps(), 0f);
        facade.setFps(12f);
        assertInvalidFpsRejected(facade, -1f);
        assertInvalidFpsRejected(facade, Float.NaN);
        assertInvalidFpsRejected(facade, Float.POSITIVE_INFINITY);
        assertInvalidFpsRejected(facade, Float.NEGATIVE_INFINITY);
        Assert.assertEquals(12f, facade.fps(), 0f);

        facade.setStateTime(2f);
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                facade.setStateTime(Float.NaN);
            }
        });
        Assert.assertEquals(2f, facade.stateTime(), 0f);
        facade.setStateTime(-1f);
        Assert.assertEquals(0f, facade.stateTime(), 0f);
    }

    @Test
    public void animationFacadeRejectsMissingAndBareAnimationCapabilities() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int ordinary = world.create();
        int bare = world.create();
        AnimationComponent bareAnimation =
                world.getMapper(AnimationComponent.class).create(bare);
        bareAnimation.fps = 7f;
        bareAnimation.playing = false;
        bareAnimation.loop = false;
        bareAnimation.currentClip = "";
        world.process();

        AnimationFacade ordinaryAnimation =
                engine.api().entities().ofEntityId(ordinary).animation();
        ordinaryAnimation.play("missing").setLoop(true).setFps(20f).setStateTime(3f);

        Assert.assertFalse(ordinaryAnimation.exists());
        Assert.assertFalse(world.getMapper(AnimationComponent.class).has(ordinary));
        Assert.assertFalse(world.getMapper(AssetRefComponent.class).has(ordinary));
        Assert.assertFalse(world.getMapper(RenderMaterialComponent.class).has(ordinary));

        AnimationFacade bareFacade = engine.api().entities().ofEntityId(bare).animation();
        Assert.assertFalse(bareFacade.exists());
        bareFacade.play().setClip("missing").setLoop(true).setFps(20f).setStateTime(3f);

        Assert.assertEquals(7f, bareAnimation.fps, 0f);
        Assert.assertFalse(bareAnimation.playing);
        Assert.assertFalse(bareAnimation.loop);
        Assert.assertEquals("", bareAnimation.currentClip);
        Assert.assertFalse(world.getMapper(AssetRefComponent.class).has(bare));
        Assert.assertFalse(world.getMapper(TextureRegionComponent.class).has(bare));
        Assert.assertFalse(world.getMapper(RenderMaterialComponent.class).has(bare));
    }

    @Test
    public void manualSamplingUsesPublicBoundariesEvenForFractionalDescendingClips() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        AnimationDefData data = singleClipAnimation(1, "hero", 29.97f, "back");
        data.frameCount = 8;
        data.clips.clear();
        data.clips.add(animationClip("back", 6, 4, true));
        data.clips.add(animationClip("still", 3, 3, false));
        engine.getAnimationRegistry().put(data);
        AnimationDef def = engine.getAnimationRegistry().getByAssetId(1);
        AnimationClipDef clip = def.clip("back");
        for (int i = 1; i <= 3; i++) {
            float boundary = i / data.fps;
            Assert.assertEquals(7 - i, AnimationGeometry.sample(clip, data.fps, Math.nextDown(boundary), true));
            for (float time : new float[]{boundary, Math.nextUp(boundary)}) {
                Assert.assertEquals(i == 3 ? 6 : 6 - i, AnimationGeometry.sample(clip, data.fps, time, true));
                Assert.assertEquals(Math.max(4, 6 - i), AnimationGeometry.sample(clip, data.fps, time, false));
            }
        }
        Assert.assertEquals(6, AnimationGeometry.sample(clip, data.fps, 2 * clip.duration(), true));
        Assert.assertEquals(4, AnimationGeometry.sample(clip, data.fps, Float.MAX_VALUE, false));
        Assert.assertEquals(3, AnimationGeometry.sample(def.clip("still"), data.fps, Float.MAX_VALUE, true));
    }

    @Test
    public void fractionalClipDurationMatchesCompletionAndPreservesReaderRounding() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        AnimationDefData data = singleClipAnimation(1, "hero", 29.97f, "back");
        data.frameCount = 8;
        data.clips.clear();
        data.clips.add(animationClip("back", 6, 4, true));
        engine.getAnimationRegistry().put(data);
        int id = createRenderableSprite(world);
        AnimationComponent state = world.getMapper(AnimationComponent.class).create(id);
        state.currentClip = "back";
        state.animationAssetIds.add(1);
        state.fps = data.fps;
        state.loop = false;
        EntityRef actor = engine.api().entities().requireEntityId(id);
        AnimationFacade player = actor.animation();
        AnimationDefinition asset = engine.api().animations().definition(actor.sprite().assetId());
        AnimationClipInfo clip = asset.clipInfo(player.clip());
        float duration = clip.duration();
        Assert.assertEquals(3f / 29.97f, duration, 0f);
        player.setStateTime(Math.nextDown(duration));
        Assert.assertFalse(player.isFinished());
        player.setStateTime(duration);
        Assert.assertTrue(player.isFinished());
        player.setStateTime(Math.nextUp(duration));
        Assert.assertTrue(player.isFinished());

        // The frame sampler divides the double clock by a float interval. At this rate
        // the first loop wraps one float after the non-looping completion boundary.
        player.setLoop(true);
        float interval = 1f / data.fps;
        player.setStateTime(Math.nextDown(interval));
        Assert.assertEquals(6, AnimationGeometry.advance(state, 6, 4, 0));
        player.setStateTime(interval);
        Assert.assertEquals(5, AnimationGeometry.advance(state, 6, 4, 0));
        player.setStateTime(duration);
        Assert.assertEquals(4, AnimationGeometry.advance(state, 6, 4, 0));
        player.setStateTime(Math.nextUp(duration));
        Assert.assertEquals(6, AnimationGeometry.advance(state, 6, 4, 0));
        player.setLoop(false).setFps(10f).setStateTime(duration);
        Assert.assertFalse(player.isFinished());
        player.setStateTime(.3f);
        Assert.assertTrue(player.isFinished());
        Assert.assertEquals(duration, clip.duration(), 0f);
    }

    @Test
    public void animationFacadeQueriesRuntimeStateAndCompletionBoundaries() throws Exception {
        FixedFramesAtlasRuntimeService atlas = new FixedFramesAtlasRuntimeService(3);
        PixscapeEngine engine = new PixscapeEngine();
        World world = new World(new WorldConfigurationBuilder()
                .with(new DirtyTrackerSystem(64),
                        new AnimationSystem(engine.getAnimationRegistry(), atlas))
                .build());
        setField(engine, "world", world);
        int entity = createAnimatedSprite(
                engine, world, "forward", 0, 2,
                animationClip("reverse", 2, 0, false));
        AnimationFacade animation = engine.api().entities().ofEntityId(entity).animation();

        Assert.assertEquals("forward", animation.clip());
        Assert.assertTrue(animation.hasClip("forward"));
        Assert.assertFalse(animation.hasClip("missing"));
        Assert.assertFalse(animation.hasClip(null));
        Assert.assertFalse(animation.hasClip("   "));
        Assert.assertEquals(-1, animation.frame());
        Assert.assertEquals(0f, animation.stateTime(), 0f);

        world.setDelta(0.5f);
        world.process();
        Assert.assertEquals(1, animation.frame());
        Assert.assertEquals(0.5f, animation.stateTime(), 0f);
        Assert.assertFalse(animation.isFinished());

        world.process();
        Assert.assertEquals("Final frame is visible before its full duration is consumed",
                2, animation.frame());
        Assert.assertFalse(animation.isFinished());

        world.process();
        Assert.assertEquals(1.5f, animation.stateTime(), 0f);
        Assert.assertTrue("Exact full-duration boundary is finished", animation.isFinished());

        world.process();
        Assert.assertTrue("Playback after the boundary remains finished", animation.isFinished());

        AnimationComponent component = world.getMapper(AnimationComponent.class).get(entity);
        component.currentClip = "reverse";
        component.stateTime = 1.5f;
        Assert.assertTrue("Reverse clips use the same inclusive frame count", animation.isFinished());

        component.loop = true;
        Assert.assertFalse(animation.isFinished());
        component.loop = false;
        component.fps = 0f;
        Assert.assertFalse(animation.isFinished());
        component.fps = 2f;
        component.currentClip = "missing";
        Assert.assertFalse(animation.isFinished());

        int missingEntity = world.create();
        world.process();
        AnimationFacade missing = engine.api().entities().ofEntityId(missingEntity).animation();
        Assert.assertEquals("", missing.clip());
        Assert.assertFalse(missing.hasClip("forward"));
        Assert.assertEquals(-1, missing.frame());
        Assert.assertEquals(0f, missing.stateTime(), 0f);
        Assert.assertFalse(missing.isFinished());
    }

    @Test
    public void visualFlipIsPerInstanceIdempotentAndInertWithoutCapability() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        TwoAssetAtlasRuntimeService atlas = new TwoAssetAtlasRuntimeService();
        setField(engine, "atlasRuntimeService", atlas);
        World world = engine.getWorld();
        try {
            SpriteRef a = engine.api().sprites().spawn(42, 7f, 9f);
            SpriteRef b = engine.api().sprites().spawn(42, 7f, 9f);
            SpriteFacade visual = a.entity().sprite();
            DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
            dirty.clearFrame();
            Assert.assertFalse(visual.flipX());
            Assert.assertFalse(visual.flipY());
            visual.setFlip(false, false);
            Assert.assertFalse(world.getMapper(VisualFlipComponent.class).has(a.entityId()));
            Assert.assertEquals(0, dirty.coarseBits(a.entityId()));
            Assert.assertSame(visual, visual.setFlip(true, true));
            Assert.assertEquals(DirtyBits.MATERIAL, dirty.coarseBits(a.entityId()));
            VisualFlipComponent state = world.getMapper(VisualFlipComponent.class).get(a.entityId());
            dirty.clearFrame();
            for (int i = 0; i < 100; i++) {
                visual.setFlip(true, true);
            }
            Assert.assertSame(state, world.getMapper(VisualFlipComponent.class).get(a.entityId()));
            Assert.assertEquals(0, dirty.coarseBits(a.entityId()));
            Assert.assertFalse(b.entity().sprite().flipX());
            Assert.assertFalse(b.entity().sprite().flipY());
            visual.setAssetId(43).setAsset(42, "main");
            world.process();
            java.lang.reflect.Method rebuild = PixscapeEngine.class
                    .getDeclaredMethod("rebuildSceneAssets", String.class);
            rebuild.setAccessible(true);
            rebuild.invoke(engine, "main");
            Assert.assertTrue(visual.flipX());
            Assert.assertTrue(visual.flipY());
            Assert.assertEquals(0f, atlas.bindingA.firstRegion().getU(), 0f);
            Assert.assertEquals(.5f, atlas.bindingA.firstRegion().getU2(), 0f);
            int bare = world.create();
            world.process();
            SpriteFacade missing = engine.api().entities().ofEntityId(bare).sprite();
            missing.setFlip(true, true);
            Assert.assertFalse(missing.flipX());
            Assert.assertFalse(missing.flipY());
            Assert.assertFalse(world.getMapper(VisualFlipComponent.class).has(bare));
            world.delete(a.entityId());
            world.process();
            visual.setFlip(true, true);
            Assert.assertFalse(visual.flipX());
            Assert.assertFalse(visual.flipY());
            SpriteRef fresh = engine.api().sprites().spawn(42, 0, 0);
            Assert.assertFalse(fresh.entity().sprite().flipX());
            Assert.assertFalse(fresh.entity().sprite().flipY());
        } finally {
            world.dispose();
        }
    }

    @Test
    public void longRunningLoopPreservesPauseResumeClipSwitchAndRestart() throws Exception {
        FixedFramesAtlasRuntimeService atlas = new FixedFramesAtlasRuntimeService(3);
        PixscapeEngine engine = new PixscapeEngine();
        DynamicEntityRenderState rendered = new DynamicEntityRenderState(4);
        World world = new World(new WorldConfigurationBuilder()
                .with(new DirtyTrackerSystem(64), new UpdateWorldGeometrySystem(),
                        new AnimationSystem(engine.getAnimationRegistry(), atlas),
                        new RenderSpriteSyncSystem(rendered)).build());
        setField(engine, "world", world);
        try {
            int entity = createAnimatedSprite(engine, world, "forward", 0, 2,
                    animationClip("reverse", 2, 0, true));
            world.getMapper(TransformComponent.class).get(entity).scaleX = -1;
            AnimationFacade animation = engine.api().entities().ofEntityId(entity).animation();
            SpriteFacade visual = engine.api().entities().ofEntityId(entity).sprite();
            visual.setFlip(true, true);
            AnimationComponent component = world.getMapper(AnimationComponent.class).get(entity);
            animation.setLoop(true).setStateTime(100344.64f);
            world.setDelta(0f);
            world.process();
            int slot = rendered.renderSlotForEntity(entity);
            Assert.assertTrue(rendered.u1[slot] < rendered.u2[slot]); // Requested X cancels signed scale.
            Assert.assertTrue(rendered.v1[slot] > rendered.v2[slot]);
            animation.pause();
            double pausedTime = component.stateTime;
            int pausedFrame = component.frame;
            world.setDelta(0.0025f);
            for (int i = 0; i < 400; i++) world.process();
            Assert.assertEquals(pausedTime, component.stateTime, 0d);
            Assert.assertEquals(pausedFrame, component.frame);

            animation.play();
            for (int i = 0; i < 400; i++) world.process();
            Assert.assertEquals(pausedTime + 400 * (double) world.getDelta(),
                    component.stateTime, 0.000001);
            Assert.assertFalse(animation.isFinished());

            animation.play("reverse");
            world.setDelta(0f);
            world.process();
            Assert.assertEquals(2, animation.frame());
            Assert.assertEquals(0d, component.stateTime, 0d);
            Assert.assertTrue(rendered.u1[slot] > rendered.u2[slot]); // Clip X remains after cancellation.
            world.setDelta(0.5f);
            world.process();
            Assert.assertEquals(1, animation.frame());
            animation.restart();
            world.setDelta(0f);
            world.process();
            Assert.assertEquals(2, animation.frame());

            animation.setClip("forward").setLoop(false);
            world.setDelta(0.5f);
            for (int i = 0; i < 4; i++) world.process();
            Assert.assertEquals(2, animation.frame());
            Assert.assertTrue(animation.isFinished());
            Assert.assertTrue(visual.flipX());
            Assert.assertTrue(visual.flipY());
            Assert.assertTrue(rendered.u1[slot] < rendered.u2[slot]);
            Assert.assertTrue(rendered.v1[slot] > rendered.v2[slot]);
        } finally {
            world.dispose();
        }
    }

    @Test
    public void authoredSceneActorAnimationDoesNotRequireLayerComponent() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        World world = engine.getWorld();
        int entity = createAnimatedSprite(
                engine, world, "run_000", 0, 19,
                animationClip("run_090", 40, 59, false));
        world.getMapper(LayerComponent.class).remove(entity);
        world.process();

        AnimationFacade animation = engine.api().entities().ofEntityId(entity).animation();

        Assert.assertTrue(animation.exists());
        Assert.assertTrue(animation.hasClip("run_090"));
        animation.play("run_090");
        Assert.assertEquals("run_090", animation.clip());
    }

    @Test
    public void animationsSpawnAssetIdUsesRegistryClips() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));
        engine.getAnimationRegistry().put(animationDef(42, "hero"));

        AnimationRef ref = engine.api().animations().spawn(42, 7f, 8f);

        AnimationComponent animation = engine.getWorld().getMapper(AnimationComponent.class).get(ref.entityId());
        Assert.assertEquals("idle", animation.currentClip);
        Assert.assertEquals(12f, animation.fps, 0.0001f);
        Assert.assertArrayEquals(new int[]{42}, animation.animationAssetIds.toArray());
        AnimationClipDef attack = engine.getAnimationRegistry().getByAssetId(42).clip("attack");
        Assert.assertNotNull(attack);
        Assert.assertEquals(4, attack.start());
        Assert.assertEquals(7, attack.end());
        Assert.assertTrue(attack.flipX());
    }

    @Test
    public void animationsSpawnNameUsesRegistryClipsAndPlaySelectsClip() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(42));
        engine.getAnimationRegistry().put(animationDef(42, "hero"));

        AnimationRef ref = engine.api().animations().spawn("hero", 7f, 8f).play("attack");

        AnimationComponent animation = engine.getWorld().getMapper(AnimationComponent.class).get(ref.entityId());
        Assert.assertEquals("attack", animation.currentClip);
        Assert.assertTrue(animation.playing);
        Assert.assertEquals(4, engine.getAnimationRegistry()
                .getByAssetId(42).clip("attack").start());
    }

    @Test
    public void animationsSpawnRegistryNameMissingFromAtlasGivesAnimationError() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new FakeAtlasRuntimeService(99));
        engine.getAnimationRegistry().put(animationDef(42, "hero"));

        try {
            engine.api().animations().spawn("hero", 0f, 0f);
            Assert.fail("Expected unavailable registered animation to fail");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("Animation 'hero'"));
            Assert.assertTrue(expected.getMessage().contains("Runtime Availability"));
        }
    }

    @Test
    public void animationSwitchByIdAndNameRestoresAuthoredDefaultsAndFps() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
        World world = engine.getWorld();
        int entity = createMultiAnimationEntity(engine, world);
        AnimationComponent state = world.getMapper(AnimationComponent.class).get(entity);
        AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(entity);
        AnimationFacade animation = engine.api().entities().ofEntityId(entity).animation();
        SpriteFacade visual = engine.api().entities().ofEntityId(entity).sprite();
        visual.setFlip(true, false);

        state.playing = false;
        state.loop = false;
        state.stateTime = 2f;
        state.frame = 3;
        animation.setFps(30f).setAnimation(43);

        assertAnimationState(asset, state, 43, "attack", 18f, false, false, 0f, -1);

        animation.setAnimation("idle-animation");
        assertAnimationState(asset, state, 42, "idle", 6f, false, false, 0f, -1);
        Assert.assertTrue(visual.flipX());
        Assert.assertFalse(visual.flipY());
    }

    @Test
    public void hasAnimationMatchesPlayValidationWithoutChangingStateOrDirtyMarkers() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
        World world = engine.getWorld();
        int entity = createMultiAnimationEntity(engine, world);
        AnimationComponent state = world.getMapper(AnimationComponent.class).get(entity);
        AnimationFacade facade = engine.api().entities().ofEntityId(entity).animation();
        engine.getAnimationRegistry().put(singleClipAnimation(44, "unauthorized", 24f, "cast"));
        engine.getAnimationRegistry().put(singleClipAnimation(45, "unavailable", 30f, "jump"));
        state.animationAssetIds.add(45);
        state.playing = false;
        state.loop = false;
        state.stateTime = 2f;
        state.frame = 3;
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        for (int pass = 0; pass < 2; pass++) {
            int dirtyBefore = dirty.packedBits(entity);
            for (int repeat = 0; repeat < 20; repeat++) {
                assertAnimationProbe(facade, 42, "idle-animation", "idle", true);
                assertAnimationProbe(facade, 43, "attack-animation", "attack_alt", true);
                assertAnimationProbe(facade, 43, "attack-animation", null, true);
                assertAnimationProbe(facade, 99, "missing", "idle", false);
                assertAnimationProbe(facade, 0, "", "idle", false);
                assertAnimationProbe(facade, -1, null, "idle", false);
                assertAnimationProbe(facade, 44, "unauthorized", "cast", false);
                assertAnimationProbe(facade, 45, "unavailable", "jump", false);
                for (String clip : new String[]{"missing", "", " \t", "Attack", " attack", "attack "}) {
                    assertAnimationProbe(facade, 43, "attack-animation", clip, false);
                }
                for (String name : new String[]{" \t", "Attack-animation", " attack-animation", "attack-animation "}) {
                    Assert.assertFalse(facade.hasAnimation(name, "attack"));
                }
            }
            assertAnimationState(world.getMapper(AssetRefComponent.class).get(entity), state,
                    42, "idle", 6f, false, false, 2f, 3);
            Assert.assertArrayEquals(new int[]{42, 43, 45}, state.animationAssetIds.toArray());
            Assert.assertEquals(dirtyBefore, dirty.packedBits(entity));
            dirty.material(entity);
        }

        // Strict failures still leave playback, asset selection and dirty state untouched.
        int dirtyBefore = dirty.packedBits(entity);
        for (int id : new int[]{44, 45, 99}) {
            Assert.assertThrows(IllegalArgumentException.class, () -> facade.play(id, null));
        }
        for (String name : new String[]{"unauthorized", "unavailable", "missing", null, "", " \t"}) {
            Assert.assertThrows(IllegalArgumentException.class, () -> facade.play(name, null));
        }
        for (String clip : new String[]{"missing", "", " \t", "Attack", " attack", "attack "}) {
            Assert.assertThrows(IllegalArgumentException.class, () -> facade.play(43, clip));
            Assert.assertThrows(IllegalArgumentException.class, () -> facade.play("attack-animation", clip));
        }
        assertAnimationState(world.getMapper(AssetRefComponent.class).get(entity), state,
                42, "idle", 6f, false, false, 2f, 3);
        Assert.assertEquals(dirtyBefore, dirty.packedBits(entity));

        Assert.assertTrue(facade.hasAnimation(43, "attack_alt"));
        facade.play(43, "attack_alt");
        Assert.assertEquals("attack_alt", facade.clip());
        Assert.assertTrue(facade.hasAnimation("idle-animation", "walk"));
        facade.play("idle-animation", "walk");
        Assert.assertEquals("walk", facade.clip());
        Assert.assertFalse(facade.hasClip(null));
        Assert.assertThrows(IllegalArgumentException.class, () -> facade.play((String) null));
        Assert.assertTrue(facade.hasAnimation(42, null));
        facade.play(42, null);
        Assert.assertEquals("idle", facade.clip());
        Assert.assertTrue(facade.hasAnimation("attack-animation", null));
        facade.play("attack-animation", null);
        Assert.assertEquals("attack", facade.clip());
    }

    @Test
    public void hasAnimationUsesExactAuthoredNamesIncludingSurroundingWhitespace() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
        int entity = createRenderableSprite(engine.getWorld());
        AnimationComponent state = engine.getWorld().getMapper(AnimationComponent.class).create(entity);
        state.animationAssetIds.add(43);
        engine.getWorld().getMapper(AssetRefComponent.class).get(entity).atlasTag = "main";
        engine.getAnimationRegistry().put(singleClipAnimation(43, " Attack ", 18f, " Hit "));
        AnimationFacade facade = engine.api().entities().ofEntityId(entity).animation();

        assertAnimationProbe(facade, 43, " Attack ", " Hit ", true);
        assertAnimationProbe(facade, 43, " Attack ", null, true);
        Assert.assertFalse(facade.hasAnimation("Attack", " Hit "));
        Assert.assertFalse(facade.hasAnimation(" attack ", " Hit "));
        assertAnimationProbe(facade, 43, " Attack ", "Hit", false);
        facade.play(" Attack ", null);
        Assert.assertEquals(" Hit ", facade.clip());
    }

    @Test
    public void addAnimationValidatesBeforeAppendingAndDoesNotDirtyPlayback() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        TwoAssetAtlasRuntimeService atlas = new TwoAssetAtlasRuntimeService();
        setField(engine, "atlasRuntimeService", atlas);
        engine.getAnimationRegistry().put(singleClipAnimation(42, "idle", 6f, "rest"));
        engine.getAnimationRegistry().put(singleClipAnimation(43, "attack", 18f, "strike"));
        engine.getAnimationRegistry().put(singleClipAnimation(44, "absent", 12f, "other"));
        AnimationRef ref = engine.api().animations().spawn("idle", 3, 5);
        AnimationFacade a = ref.animation().setFps(4).setLoop(false).setStateTime(.15f).pause();
        World world = engine.getWorld();
        int id = ref.entityId();
        AnimationComponent state = world.getMapper(AnimationComponent.class).get(id);
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        dirty.clearAll();

        for (String invalid : new String[]{null, "", " ", "Attack", " attack", "attack ", "missing", "absent"}) {
            Assert.assertThrows(IllegalArgumentException.class, () -> a.addAnimation(invalid));
        }
        for (int invalid : new int[]{-1, 0, 44, 99}) {
            Assert.assertThrows(IllegalArgumentException.class, () -> a.addAnimation(invalid));
        }
        Assert.assertArrayEquals(new int[]{42}, state.animationAssetIds.toArray());
        Assert.assertFalse(a.hasAnimation(43, null));
        Assert.assertSame(a, a.addAnimation("attack"));
        Assert.assertTrue(a.hasAnimation(43, "strike"));
        Assert.assertTrue(a.hasAnimation("attack", null));
        Assert.assertFalse(a.hasClip("strike"));
        Assert.assertSame(a, a.addAnimation(43).addAnimation("attack").addAnimation(42));
        Assert.assertThrows(IllegalArgumentException.class, () -> a.addAnimation(43).play(43, "wrong"));
        Assert.assertFalse(a.hasAnimation(43, "wrong"));
        Assert.assertArrayEquals(new int[]{42, 43}, state.animationAssetIds.toArray());
        Assert.assertEquals(42, ref.sprite().assetId());
        Assert.assertEquals("rest", a.clip());
        Assert.assertEquals(.15f, a.stateTime(), 0);
        Assert.assertEquals(4, a.fps(), 0);
        Assert.assertFalse(a.isPlaying());
        Assert.assertFalse(a.isLooping());
        Assert.assertEquals(0, dirty.packedBits(id));
    }

    @Test
    public void samplingRechecksUnversionedBindingsAndChangedServices() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        TwoAssetAtlasRuntimeService atlas = new TwoAssetAtlasRuntimeService();
        setField(engine, "atlasRuntimeService", atlas);
        int entity = createMultiAnimationEntity(engine, engine.getWorld());
        AnimationFacade a = engine.api().entities().ofEntityId(entity).animation();
        AnimationFacade.Playback loop = AnimationFacade.Playback.LOOP;
        Assert.assertEquals(0, atlas.publicationReadStamp());
        a.sampleClip(42, "idle", .1f, loop);
        atlas.available = false;
        Assert.assertThrows(IllegalArgumentException.class, () -> a.sampleClip(42, "idle", 0, loop));
        Assert.assertEquals(.1f, a.stateTime(), 0);
        setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
        a.sampleClip(42, "idle", .2f, loop);
        Assert.assertEquals(.2f, a.stateTime(), 0);
    }

    @Test
    public void hasAnimationRequiresBindingInTheEntityAtlasWithoutLoadingIt() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        TwoAssetAtlasRuntimeService atlas = new TwoAssetAtlasRuntimeService();
        setField(engine, "atlasRuntimeService", atlas);
        World world = engine.getWorld();
        int entity = createMultiAnimationEntity(engine, world);
        AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(entity);
        AnimationFacade facade = engine.api().entities().ofEntityId(entity).animation();
        AnimationComponent state = world.getMapper(AnimationComponent.class).get(entity);
        state.animationAssetIds.removeValue(43);
        Assert.assertNotNull("The unowned animation is available in the atlas", atlas.resolveBinding(43, "main"));
        assertAnimationProbe(facade, 43, "attack-animation", null, false);
        Assert.assertThrows(IllegalArgumentException.class, () -> facade.play(43, null));
        Assert.assertThrows(IllegalArgumentException.class, () -> facade.play("attack-animation", null));
        state.animationAssetIds.add(43);
        for (String tag : new String[]{null, "", " ", "other"}) {
            asset.atlasTag = tag;
            Assert.assertThrows(IllegalArgumentException.class, () -> facade.addAnimation(43));
            Assert.assertThrows(IllegalArgumentException.class, () -> facade.addAnimation("attack-animation"));
            Assert.assertArrayEquals(new int[]{42, 43}, state.animationAssetIds.toArray());
            assertAnimationProbe(facade, 43, "attack-animation", null, false);
            Assert.assertThrows(IllegalArgumentException.class, () -> facade.play(43, null));
            Assert.assertThrows(IllegalArgumentException.class, () -> facade.play("attack-animation", null));
            Assert.assertEquals(tag, asset.atlasTag);
            Assert.assertEquals(42, asset.assetId);
        }
        asset.atlasTag = "main";
        assertAnimationProbe(facade, 43, "attack-animation", null, true);
        setField(engine, "atlasRuntimeService", null);
        assertAnimationProbe(facade, 43, "attack-animation", null, false);
        Assert.assertThrows(IllegalArgumentException.class, () -> facade.play(43, null));
        Assert.assertThrows(IllegalArgumentException.class, () -> facade.play("attack-animation", null));
        Assert.assertNull(atlas.bundle("main"));
    }

    @Test
    public void hasAnimationRejectsEveryIncompleteCapabilityWithoutCreatingComponents() throws Exception {
        for (Class<? extends com.artemis.Component> missing : java.util.Arrays.asList(
                TransformComponent.class, DimensionsComponent.class, AssetRefComponent.class,
                VisibilityComponent.class, EntityIndexComponent.class, TintComponent.class,
                AnimationComponent.class, TextureRegionComponent.class, RenderMaterialComponent.class)) {
            PixscapeEngine engine = setupEngineWithWorld();
            setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
            World world = engine.getWorld();
            int entity = createMultiAnimationEntity(engine, world);
            AnimationFacade facade = engine.api().entities().ofEntityId(entity).animation();
            world.getMapper(missing).remove(entity);
            DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
            dirty.clearAll();

            assertAnimationProbe(facade, 43, "attack-animation", null, false);
            Assert.assertFalse(facade.exists());
            Assert.assertSame(facade, facade.addAnimation((String) null).addAnimation(-1));
            Assert.assertFalse(missing.getSimpleName(), world.getMapper(missing).has(entity));
            Assert.assertEquals(0, dirty.packedBits(entity));
            int bare = world.create();
            assertAnimationProbe(engine.api().entities().ofEntityId(bare).animation(),
                    43, "attack-animation", null, false);
            Assert.assertFalse(world.getMapper(AnimationComponent.class).has(bare));
        }
    }

    @Test
    public void hasAnimationRejectsDeletedRecycledAndReplacedWorldHandles() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
        World world = engine.getWorld();
        int entity = createMultiAnimationEntity(engine, world);
        world.process();
        AnimationFacade stale = engine.api().entities().ofEntityId(entity).animation();
        assertAnimationProbe(stale, 43, "attack-animation", null, true);
        AnimationFacade.Playback loop = AnimationFacade.Playback.LOOP;
        stale.sampleClip(43, "attack", .1f, loop);
        world.delete(entity);
        world.process();
        assertAnimationProbe(stale, 43, "attack-animation", null, false);
        engine.getAnimationRegistry().clear();
        int replacement = createMultiAnimationEntity(engine, world);
        Assert.assertEquals(entity, replacement);
        world.process();
        assertAnimationProbe(stale, 43, "attack-animation", null, false);
        AnimationFacade fresh = engine.api().entities().ofEntityId(replacement).animation();
        assertAnimationProbe(fresh, 43, "attack-animation", null, true);
        stale.sampleClip(43, "attack", .2f, loop);
        Assert.assertEquals("idle", fresh.clip());
        Assert.assertEquals(0, fresh.stateTime(), 0);
        setField(engine, "world", new World());
        assertAnimationProbe(fresh, 43, "attack-animation", null, false);
    }

    private static void assertAnimationProbe(AnimationFacade facade, int id, String name,
                                             String clip, boolean expected) {
        Assert.assertEquals("ID " + id + ", clip '" + clip + "'", expected, facade.hasAnimation(id, clip));
        Assert.assertEquals("Name '" + name + "', clip '" + clip + "'", expected, facade.hasAnimation(name, clip));
    }

    @Test
    public void animationSwitchRejectsUnknownUnauthorizedAndUnavailableTargetsAtomically()
            throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
        World world = engine.getWorld();
        int entity = createMultiAnimationEntity(engine, world);
        AnimationComponent state = world.getMapper(AnimationComponent.class).get(entity);
        AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(entity);
        AnimationFacade animation = engine.api().entities().ofEntityId(entity).animation();
        state.playing = false;
        state.loop = false;
        state.stateTime = 2f;
        state.frame = 3;

        engine.getAnimationRegistry().put(singleClipAnimation(44, "unauthorized", 24f, "cast"));
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                animation.setAnimation(44);
            }
        });
        assertAnimationState(asset, state, 42, "idle", 6f, false, false, 2f, 3);

        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                animation.setAnimation("missing");
            }
        });
        assertAnimationState(asset, state, 42, "idle", 6f, false, false, 2f, 3);

        state.animationAssetIds.add(45);
        engine.getAnimationRegistry().put(singleClipAnimation(45, "unavailable", 30f, "jump"));
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                animation.setAnimation(45);
            }
        });
        assertAnimationState(asset, state, 42, "idle", 6f, false, false, 2f, 3);
    }

    @Test
    public void animationSwitchAndPlayIsStrictToTargetAndFailureAtomic() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        setField(engine, "atlasRuntimeService", new TwoAssetAtlasRuntimeService());
        World world = engine.getWorld();
        int entity = createMultiAnimationEntity(engine, world);
        AnimationComponent state = world.getMapper(AnimationComponent.class).get(entity);
        AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(entity);
        AnimationFacade animation = engine.api().entities().ofEntityId(entity).animation();
        state.playing = false;
        state.loop = false;
        state.stateTime = 2f;
        state.frame = 3;

        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                animation.play(43, "walk");
            }
        });
        assertAnimationState(asset, state, 42, "idle", 6f, false, false, 2f, 3);

        animation.play("attack-animation", "attack_alt");
        assertAnimationState(asset, state, 43, "attack_alt", 18f, true, false, 0f, -1);
    }

    @Test
    public void animationDefinitionsAreReadOnlyMetadataResolvedByIdAndName() throws Exception {
        PixscapeEngine engine = setupEngineWithWorld();
        AnimationDefData def = singleClipAnimation(42, "hero", 18f, "attack");
        def.frameCount = 4;
        def.clips.clear();
        def.clips.add(animationClip("attack", 0, 3, false));
        engine.getAnimationRegistry().put(def);

        AnimationDefinition byId = engine.api().animations().definition(42);
        AnimationDefinition byName = engine.api().animations().definition("hero");
        Assert.assertSame(byId, byName);
        Assert.assertEquals(42, byId.assetId());
        Assert.assertEquals("hero", byId.name());
        Assert.assertEquals(18f, byId.fps(), 0f);
        Assert.assertEquals("attack", byId.currentClip());
        Assert.assertEquals(4, byId.frameCount());
        Assert.assertEquals(1, byId.clipCount());
        Assert.assertTrue(byId.hasClip("attack"));
        Assert.assertFalse(byId.hasClip("missing"));
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                engine.api().animations().definition(99);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                engine.api().animations().definition("missing");
            }
        });
    }

    @Test
    public void pausedAnimationSwitchResolvesNewVisualOnNextUpdate() throws Exception {
        TwoAssetAtlasRuntimeService atlas = new TwoAssetAtlasRuntimeService();
        PixscapeEngine engine = new PixscapeEngine();
        World world = new World(new WorldConfigurationBuilder()
                .with(new DirtyTrackerSystem(64),
                        new AnimationSystem(engine.getAnimationRegistry(), atlas))
                .build());
        setField(engine, "world", world);
        setField(engine, "atlasRuntimeService", atlas);
        int entity = createMultiAnimationEntity(engine, world);
        AnimationComponent state = world.getMapper(AnimationComponent.class).get(entity);
        state.playing = false;
        state.frame = 0;

        engine.api().entities().ofEntityId(entity).animation().setAnimation(43);
        world.process();

        Assert.assertFalse(state.playing);
        Assert.assertEquals(0, state.frame);
        Assert.assertNotEquals(7,
                world.getMapper(RenderMaterialComponent.class).get(entity).textureHandle);
    }

    private static PixscapeEngine setupEngineWithWorld() throws Exception {
        return setupEngineWithWorld(null);
    }

    private static void assertMissingSpriteAssetRejected(SpriteFacade sprite,
                                                         boolean assetIdOnly) {
        try {
            if (assetIdOnly) sprite.setAssetId(99);
            else sprite.setAsset(99, "main");
            Assert.fail("Expected missing sprite asset to fail");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("Asset #99"));
        }
    }

    private static void assertIllegalArgument(Runnable action) {
        try {
            action.run();
            Assert.fail("Expected invalid facade input to fail");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    private static void assertUnknownAnimationRejected(Runnable action, String identity) {
        try {
            action.run();
            Assert.fail("Expected unknown Animation asset to fail");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains(identity));
        }
    }

    private static void assertSpriteBindingAUnchanged(AssetRefComponent asset,
                                                      TextureRegionComponent region,
                                                      RenderMaterialComponent material,
                                                      DimensionsComponent dimensions) {
        Assert.assertEquals(42, asset.assetId);
        Assert.assertEquals("main", asset.atlasTag);
        Assert.assertTrue(region.valid);
        Assert.assertEquals(16, region.pixW);
        Assert.assertEquals(24, region.pixH);
        Assert.assertEquals(7, material.textureHandle);
        Assert.assertEquals("main", material.debugAtlasTag);
        Assert.assertEquals(16f, dimensions.width, 0f);
        Assert.assertEquals(24f, dimensions.height, 0f);
    }

    private static void assertInvalidClipRejected(AnimationFacade animation,
                                                  String clipName,
                                                  boolean play) {
        try {
            if (play) animation.play(clipName);
            else animation.setClip(clipName);
            Assert.fail("Expected invalid animation clip to fail");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("animation clip"));
        }
    }

    private static void assertAnimationIdleStateUnchanged(AnimationComponent animation) {
        Assert.assertEquals("idle", animation.currentClip);
        Assert.assertEquals(2, animation.frame);
        Assert.assertEquals(1.5f, animation.stateTime, 0f);
        Assert.assertFalse(animation.playing);
        Assert.assertTrue(animation.loop);
    }

    private static void assertInvalidFpsRejected(AnimationFacade animation, float fps) {
        try {
            animation.setFps(fps);
            Assert.fail("Expected invalid animation fps to fail: " + fps);
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("fps"));
        }
        Assert.assertEquals(12f, animation.fps(), 0f);
    }

    private static void assertInvalidParticleIdentityRejected(ParticleFacade particles,
                                                              String effectPath,
                                                              String atlasTag) {
        try {
            particles.setEffect(effectPath, atlasTag);
            Assert.fail("Expected malformed particle identity to fail");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("must not be blank"));
        }
    }

    private static void assertInvalidShaderRejected(ShaderFacade shader, String shaderName) {
        try {
            shader.use(shaderName);
            Assert.fail("Expected invalid shader name to fail");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().toLowerCase().contains("shader"));
        }
    }

    private static void assertInvalidUniformRejected(ShaderFacade shader,
                                                     String uniform,
                                                     boolean remove) {
        try {
            if (remove) shader.removeFloat(uniform);
            else shader.setFloat(uniform, 1f);
            Assert.fail("Expected blank uniform name to fail");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("uniform name"));
        }
    }

    @SuppressWarnings("unchecked")
    private static ObjectIntMap<String> shaderNameIndex() throws Exception {
        Field field = ShaderRegistry.class.getDeclaredField("nameToIdx");
        field.setAccessible(true);
        return (ObjectIntMap<String>) field.get(null);
    }

    private static PixscapeEngine setupEngineWithTiledAnimationSystem() throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        DirtyTrackerSystem dirty = new DirtyTrackerSystem(64);
        TiledAnimationSystem tiledAnimationSystem = new TiledAnimationSystem(engine.getAnimatedTileRegistry());
        tiledAnimationSystem.setAdvanceOnlyVisibleChunks(false);
        World world = new World(new WorldConfigurationBuilder()
                .with(dirty, tiledAnimationSystem)
                .build());
        setField(engine, "world", world);
        engine.getIdentityRegistry().bind(world, new SceneMetaRuntime());
        engine.getTagRegistry().bind(world);
        return engine;
    }

    private static int createAuthoredLayer(PixscapeEngine engine, int layerIndex) {
        World world = engine.getWorld();
        int e = world.create();
        LayerComponent layer = world.edit(e).create(LayerComponent.class);
        layer.layerIndex = layerIndex;
        world.process();
        return e;
    }

    private static int createTiledMapWithLayer(PixscapeEngine engine, int layerIndex) {
        World world = engine.getWorld();
        int host = world.create();
        LayerComponent layer = world.edit(host).create(LayerComponent.class);
        layer.layerIndex = layerIndex;

        int map = world.create();
        EntityIndexComponent index = world.edit(map).create(EntityIndexComponent.class);
        index.layerIndex = layerIndex;
        index.zIndex = 0;
        TiledLayerComponent tiled = world.edit(map).create(TiledLayerComponent.class);
        tiled.data = new TiledLayerData(4, 4, 16, 16, 2);
        attachTiledMap(world, map, layerIndex);

        world.process();
        return map;
    }

    private static void attachTiledMap(World world, int tiles, int layerIndex) {
        var ids = games.pixscape.runtime.service.IdentityRegistry.boundTo(world);
        var tiled = world.getMapper(TiledLayerComponent.class).get(tiles);
        tiled.projection = games.pixscape.runtime.tiled.TiledProjection.ORTHO;
        tiled.tileWidth = tiled.tileHeight = 16;
        world.getMapper(TransformComponent.class).create(tiles);
        int root = games.pixscape.runtime.tiled.TiledMapHierarchy.createMap(world, ids,
                "Map", layerIndex, 0, tiled.projection, 16, 16, 4, 4);
        games.pixscape.runtime.tiled.TiledMapHierarchy.attachLayer(world, ids, root, tiles,
                games.pixscape.runtime.component.TiledMapLayerComponent.Kind.TILE, 0);
    }

    private static int createTiledMap(World world, int layerIndex) {
        int map = world.create();
        EntityIndexComponent index = world.edit(map).create(EntityIndexComponent.class);
        index.layerIndex = layerIndex;
        TiledLayerComponent tiled = world.edit(map).create(TiledLayerComponent.class);
        tiled.data = new TiledLayerData(4, 4, 16, 16, 2);
        attachTiledMap(world, map, layerIndex);
        return map;
    }

    private static int createRenderableSprite(World world) {
        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        DimensionsComponent dimensions = world.getMapper(DimensionsComponent.class).create(entity);
        dimensions.width = 16f;
        dimensions.height = 16f;
        world.getMapper(OrientedBoundsComponent.class).create(entity);
        world.getMapper(AABBComponent.class).create(entity);
        world.getMapper(EntityIndexComponent.class).create(entity);
        world.getMapper(VisibilityComponent.class).create(entity);
        world.getMapper(TintComponent.class).create(entity);
        AssetRefComponent asset = world.getMapper(AssetRefComponent.class).create(entity);
        asset.assetId = 1;
        asset.atlasTag = "main";
        TextureRegionComponent region = world.getMapper(TextureRegionComponent.class).create(entity);
        region.valid = true;
        region.u2 = 1f;
        region.v2 = 1f;
        world.getMapper(RenderMaterialComponent.class).create(entity).textureHandle = 7;
        return entity;
    }

    private static void assertRepeat(World world,
                                     DynamicEntityRenderState state,
                                     int entity,
                                     SpriteFacade sprite,
                                     boolean repeatX,
                                     boolean repeatY,
                                     byte expectedFlags) {
        sprite.setRepeat(repeatX, repeatY);
        RenderRepeatComponent authored = world.getMapper(RenderRepeatComponent.class).get(entity);
        Assert.assertEquals(repeatX, authored.repeatX);
        Assert.assertEquals(repeatY, authored.repeatY);
        Assert.assertEquals(repeatX, sprite.repeatsX());
        Assert.assertEquals(repeatY, sprite.repeatsY());

        world.process();

        int slot = state.renderSlotForEntity(entity);
        Assert.assertEquals(expectedFlags, state.repeatFlags[slot]);
    }

    private static int createAnimatedSprite(PixscapeEngine engine,
                                            World world,
                                            String clipName,
                                            int start,
                                            int end,
                                            AnimationClipDefData... additionalClips) {
        AnimationDefData def = new AnimationDefData();
        def.assetId = 1;
        def.name = "test-animation";
        def.fps = 2f;
        def.currentClip = clipName;
        def.frameCount = Math.max(Math.max(start, end) + 1, 1);
        def.clips.add(animationClip(clipName, start, end, false));
        for (int i = 0; i < additionalClips.length; i++) {
            AnimationClipDefData clip = additionalClips[i];
            def.clips.add(clip);
            def.frameCount = Math.max(def.frameCount, Math.max(clip.start, clip.end) + 1);
        }
        engine.getAnimationRegistry().put(def);

        int entity = createRenderableSprite(world);
        AnimationComponent animation = world.getMapper(AnimationComponent.class).create(entity);
        animation.animationAssetIds.add(1);
        animation.currentClip = clipName;
        animation.fps = 2f;
        animation.loop = false;
        animation.playing = true;
        animation.frame = -1;
        AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(entity);
        asset.assetId = 1;
        asset.atlasTag = "main";
        return entity;
    }

    private static TileAnimationDefData tileAnimationData(int id,
                                                          String name,
                                                          int[] frameAssetIds,
                                                          int[] frameDurationsMs) {
        TileAnimationDefData def = new TileAnimationDefData();
        def.id = id;
        def.name = name;
        def.frameAssetIds = frameAssetIds;
        def.frameDurationsMs = frameDurationsMs;
        return def;
    }

    private static PixscapeEngine setupEngineWithWorld(ProcessCounterSystem processCounter) throws Exception {
        DirtyTrackerSystem dirty = new DirtyTrackerSystem(64);
        RenderParticleSyncSystem particles = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                new AtlasRuntimeService(), null);
        prepareParticlePool(particles, "main", "impact.p");
        prepareParticlePool(particles, "main", "fire.p");
        WorldConfigurationBuilder builder = new WorldConfigurationBuilder().with(dirty, particles);
        if (processCounter != null) {
            builder.with(processCounter);
        }
        World world = new World(builder.build());
        PixscapeEngine engine = new PixscapeEngine();
        setField(engine, "world", world);
        engine.getIdentityRegistry().bind(world, new SceneMetaRuntime());
        engine.getTagRegistry().bind(world);
        return engine;
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Class<?> type = target.getClass();
        Field field = null;
        while (type != null && field == null) {
            try {
                field = type.getDeclaredField(fieldName);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        if (field == null) throw new NoSuchFieldException(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static AnimationDefData animationDef(int assetId, String name) {
        AnimationDefData def = new AnimationDefData();
        def.assetId = assetId;
        def.name = name;
        def.fps = 12f;
        def.currentClip = "idle";
        def.frameCount = 8;
        def.clips.add(animationClip("idle", 0, 3, false));
        def.clips.add(animationClip("attack", 4, 7, true));
        return def;
    }

    private static AnimationDefData singleClipAnimation(
            int assetId, String name, float fps, String clipName) {
        AnimationDefData def = new AnimationDefData();
        def.assetId = assetId;
        def.name = name;
        def.fps = fps;
        def.currentClip = clipName;
        def.frameCount = 1;
        def.clips.add(animationClip(clipName, 0, 0, false));
        return def;
    }

    private static int createMultiAnimationEntity(
            PixscapeEngine engine, World world) {
        AnimationDefData idle = singleClipAnimation(42, "idle-animation", 6f, "idle");
        idle.clips.add(animationClip("walk", 0, 0, false));
        AnimationDefData attack = singleClipAnimation(43, "attack-animation", 18f, "attack");
        attack.clips.add(animationClip("attack_alt", 0, 0, false));
        engine.getAnimationRegistry().put(idle);
        engine.getAnimationRegistry().put(attack);

        int entity = createRenderableSprite(world);
        AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(entity);
        asset.assetId = 42;
        asset.atlasTag = "main";
        AnimationComponent animation = world.getMapper(AnimationComponent.class).create(entity);
        animation.animationAssetIds.add(42);
        animation.animationAssetIds.add(43);
        animation.currentClip = "idle";
        animation.fps = 6f;
        animation.playing = true;
        animation.loop = true;
        animation.stateTime = 0f;
        animation.frame = -1;
        return entity;
    }

    private static void assertAnimationState(
            AssetRefComponent asset,
            AnimationComponent animation,
            int expectedAssetId,
            String expectedClip,
            float expectedFps,
            boolean expectedPlaying,
            boolean expectedLoop,
            float expectedStateTime,
            int expectedFrame) {
        Assert.assertEquals(expectedAssetId, asset.assetId);
        Assert.assertEquals(expectedClip, animation.currentClip);
        Assert.assertEquals(expectedFps, animation.fps, 0f);
        Assert.assertEquals(expectedPlaying, animation.playing);
        Assert.assertEquals(expectedLoop, animation.loop);
        Assert.assertEquals(expectedStateTime, animation.stateTime, 0f);
        Assert.assertEquals(expectedFrame, animation.frame);
    }

    private static AnimationClipDefData animationClip(String name, int start, int end, boolean flipX) {
        AnimationClipDefData clip = new AnimationClipDefData();
        clip.name = name;
        clip.start = start;
        clip.end = end;
        clip.flipX = flipX;
        return clip;
    }

    private static final class FakeAtlasRuntimeService extends AtlasRuntimeService {
        private final int availableAssetId;
        private final AtlasAssetBinding binding;
        int resolveBindingCalls;

        FakeAtlasRuntimeService(int availableAssetId) {
            this.availableAssetId = availableAssetId;
            this.binding = AtlasBindingTestFactory.single(
                    availableAssetId,
                    "crate__a" + availableAssetId,
                    0f,
                    0f,
                    1f,
                    1f,
                    7,
                    16,
                    24);
        }

        @Override
        public AtlasAssetBinding resolveBinding(int assetId, String tag) {
            resolveBindingCalls++;
            if (assetId != availableAssetId) return null;
            return binding;
        }
    }

    private static final class TwoAssetAtlasRuntimeService extends AtlasRuntimeService {
        boolean available = true;
        private final AtlasAssetBinding bindingA = AtlasBindingTestFactory.single(
                42, "crate__a42", 0f, 0f, 0.5f, 0.5f, 7, 16, 24);
        private final AtlasAssetBinding bindingB = AtlasBindingTestFactory.single(
                43, "barrel__a43", 0.5f, 0.5f, 1f, 1f, 8, 32, 48);

        @Override
        public AtlasAssetBinding resolveBinding(int assetId, String tag) {
            if (!available || !"main".equals(tag)) return null;
            if (assetId == 42) return bindingA;
            if (assetId == 43) return bindingB;
            return null;
        }
    }

    private static final class FixedFramesAtlasRuntimeService extends AtlasRuntimeService {
        private final AtlasAssetBinding binding;

        FixedFramesAtlasRuntimeService(int frameCount) {
            binding = AtlasBindingTestFactory.frames(
                    1, "animation__a1", frameCount, 7, 16, 16);
        }

        @Override
        public AtlasAssetBinding resolveBinding(int assetId, String tag) {
            return assetId == 1 ? binding : null;
        }
    }

    private static final class ProcessCounterSystem extends BaseSystem {
        int processCount = 0;

        @Override
        protected void processSystem() {
            processCount++;
        }
    }
}
