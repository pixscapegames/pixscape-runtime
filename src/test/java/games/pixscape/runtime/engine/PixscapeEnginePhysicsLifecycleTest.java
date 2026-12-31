package games.pixscape.runtime.engine;

import com.artemis.BaseSystem;
import com.artemis.World;
import com.artemis.WorldConfiguration;
import com.artemis.WorldConfigurationBuilder;
import com.artemis.io.JsonArtemisSerializer;
import com.artemis.io.SaveFileFormat;
import com.artemis.managers.WorldSerializationManager;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.assets.AssetLoaderParameters;
import com.badlogic.gdx.assets.AssetManager;
import com.badlogic.gdx.assets.loaders.FileHandleResolver;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.physics.box2d.Body;
import com.badlogic.gdx.physics.box2d.BodyDef;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.GdxNativesLoader;
import games.pixscape.runtime.animation.AnimationGeometry;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.GameObjectInstance;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.physics.PhysicsCompiledFixturesComponent;
import games.pixscape.runtime.component.physics.PhysicsShapesComponent;
import games.pixscape.runtime.component.spatial.SpatialBlocksComponent;
import games.pixscape.runtime.configuration.RuntimeConfig;
import games.pixscape.runtime.gameobject.GameObjectAsset;
import games.pixscape.runtime.gameobject.GameObjectAssetLoader;
import games.pixscape.runtime.gameobject.GameObjectRuntimeFragment;
import games.pixscape.runtime.hud.*;
import games.pixscape.runtime.loading.SceneAvailabilityPlan;
import games.pixscape.runtime.loading.SceneLoadHandle;
import games.pixscape.runtime.loading.SceneLoadPhase;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.particle.ParticleEmitter;
import games.pixscape.runtime.physics.PhysicsGeometryData;
import games.pixscape.runtime.physics.PhysicsShapeData;
import games.pixscape.runtime.render.batch.MetricsBatch;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.Box2dWorldService;
import games.pixscape.runtime.spatial.SpatialBlockData;
import games.pixscape.runtime.system.*;
import games.pixscape.runtime.tiled.TiledProjection;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.OutputStream;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

public class PixscapeEnginePhysicsLifecycleTest {
    // Lifecycle/identity fixtures use a fake GL; real rendering has its own GL integration tests.
    private static void disableRendering(PixscapeEngine engine) {
        engine.setRenderSubmitSystemSupplier(() -> new com.artemis.BaseSystem() {
            @Override
            protected void processSystem() {
            }
        });
    }

    private static final String[] HUD_ATTRIBUTES = {
            "a_position", "a_color", "a_texCoord0", "a_layer"
    };
    private static final String[] HUD_UNIFORMS = {"u_projTrans", "u_array"};
    private Application previousApp;
    private GL20 previousGl;
    private GL20 previousGl20;
    private GL30 previousGl30;
    private Graphics previousGraphics;
    private com.badlogic.gdx.Files previousFiles;
    private final List<String> debugMessages = new ArrayList<>();
    private int generatedTextures;
    private int deletedTextures;
    private boolean failHudViewport;

    @Before
    public void installApplication() {
        previousApp = Gdx.app;
        previousGl = Gdx.gl;
        previousGl20 = Gdx.gl20;
        previousGl30 = Gdx.gl30;
        previousGraphics = Gdx.graphics;
        previousFiles = Gdx.files;
        Gdx.app = (Application) Proxy.newProxyInstance(
                Application.class.getClassLoader(),
                new Class<?>[]{Application.class},
                (proxy, method, args) -> {
                    if ("debug".equals(method.getName())
                            && args != null && args.length >= 2) {
                        debugMessages.add(String.valueOf(args[1]));
                    }
                    return defaultValue(method.getReturnType());
                });
        int[] nextGlHandle = {1};
        GL30 gl = (GL30) Proxy.newProxyInstance(
                GL30.class.getClassLoader(),
                new Class<?>[]{GL30.class},
                (proxy, method, args) -> {
                    if ("glGenTexture".equals(method.getName())) generatedTextures++;
                    if ("glDeleteTexture".equals(method.getName()) || "glDeleteTextures".equals(method.getName()))
                        deletedTextures++;
                    if ("glViewport".equals(method.getName()) && failHudViewport) {
                        failHudViewport = false;
                        throw new IllegalStateException("Injected HUD session failure");
                    }
                    return glDefaultValue(method.getName(), args, method.getReturnType(), nextGlHandle);
                });
        Gdx.gl = gl;
        Gdx.gl20 = gl;
        Gdx.gl30 = gl;
        Gdx.graphics = (Graphics) Proxy.newProxyInstance(
                Graphics.class.getClassLoader(),
                new Class<?>[]{Graphics.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
        Gdx.files = (com.badlogic.gdx.Files) Proxy.newProxyInstance(
                com.badlogic.gdx.Files.class.getClassLoader(),
                new Class<?>[]{com.badlogic.gdx.Files.class},
                (proxy, method, args) -> {
                    if (args != null && args.length == 1
                            && args[0] instanceof String
                            && FileHandle.class.equals(method.getReturnType())) {
                        String path = (String) args[0];
                        if ("internal".equals(method.getName())
                                || "classpath".equals(method.getName())) {
                            return new FileHandle("src/main/resources")
                                    .child(path);
                        }
                        return new FileHandle(path);
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    @After
    public void restoreApplication() {
        Gdx.app = previousApp;
        Gdx.gl = previousGl;
        Gdx.gl20 = previousGl20;
        Gdx.gl30 = previousGl30;
        Gdx.graphics = previousGraphics;
        Gdx.files = previousFiles;
    }

    @Test
    public void incompatibleSceneOrDeclaredModelKeepsLiveWorldReferencesAndPreparedResources() throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            fixture.sceneA.lightingEnabled = false;
            engine.loadScene("A");
            GameObjectInstance instance = engine.spawnGameObject("declared", 20, 30);
            World active = engine.getWorld();
            active.process();
            EntityRef child = instance.requireMember("child");
            int stable = child.stableId();
            int parent = instance.root().stableId();
            int builds = fixture.worldProbe.buildCount;
            int next = fixture.sceneA.nextEntityStableId;
            var resources = get(engine, "activeSceneAvailability");
            var hierarchy = active.getSystem(GameObjectHierarchySystem.class);
            int rebuilds = hierarchy.rebuildCount();
            FileHandle scene = fixture.projectDir.child("scenes/a.json");
            String original = scene.readString("UTF-8");
            writeIncompatibleScene(scene);
            RuntimeException failure = Assert.assertThrows(RuntimeException.class, () -> engine.loadScene("A"));
            for (int attempt = 0; attempt < 2; attempt++) {
                String message;
                if (attempt == 0) {
                    message = failure.getMessage();
                    Assert.assertTrue(message, message.contains("a.json"));
                } else {
                    scene.writeString(original, false, "UTF-8");
                    FileHandle model = fixture.projectDir.child("gameobjects/declared.gameobject");
                    model.writeString("{schemaVersion:7,rootSourceEntityId:1,entities:["
                            + "{sourceEntityId:1,transform:{scaleX:1,scaleY:1},gameObject:{},spatialFootprint:{}},"
                            + "{sourceEntityId:2,parentSourceEntityId:1,transform:{scaleX:1,scaleY:1},"
                            + "surfaceLighting:{surface:GROUND}}]}", false);
                    SceneLoadHandle load = engine.beginLoadScene("A");
                    while (!load.isReady() && !load.isFailed()) {
                        load.update();
                    }
                    Assert.assertTrue(load.isFailed());
                    message = load.failure().getMessage();
                    Assert.assertTrue(message, message.contains("declared.gameobject"));
                }
                Assert.assertTrue(message, message.contains("inherited footprint"));
                Assert.assertSame(active, engine.getWorld());
                Assert.assertSame(fixture.sceneA, engine.getActiveSceneMeta());
                Assert.assertSame(resources, get(engine, "activeSceneAvailability"));
                Assert.assertEquals(builds, fixture.worldProbe.buildCount);
                Assert.assertEquals(rebuilds, hierarchy.rebuildCount());
                Assert.assertEquals(next, fixture.sceneA.nextEntityStableId);
                Assert.assertTrue(child.exists());
                Assert.assertEquals(child.entityId(), engine.findEntityByStableId(stable));
                Assert.assertEquals(parent, active.getMapper(GameObjectMemberComponent.class)
                        .get(child.entityId()).parentStableId);
                Assert.assertEquals(instance.root().entityId(), hierarchy.topology().parentEntityId[child.entityId()]);
            }
            Assert.assertTrue(engine.spawnGameObject("declared", 0, 0).exists());
        } finally {
            engine.dispose();
        }
    }

    private static void writeIncompatibleScene(FileHandle file) throws Exception {
        World source = new World(new WorldConfiguration().setSystem(new WorldSerializationManager()));
        try (OutputStream output = file.write(false)) {
            int parent = source.create();
            int child = source.create();
            for (int id : new int[]{parent, child}) {
                source.getMapper(TransformComponent.class).create(id);
                source.getMapper(EntityIndexComponent.class).create(id);
                source.getMapper(PixscapeIdentityComponent.class).create(id).stableId = id + 1;
            }
            source.getMapper(GameObjectComponent.class).create(parent);
            source.getMapper(SpatialFootprintComponent.class).create(parent);
            source.getMapper(GameObjectMemberComponent.class).create(child).parentStableId = parent + 1;
            source.getMapper(SurfaceLightingComponent.class).create(child).surface = SurfaceLightingComponent.Surface.GROUND;
            source.process();
            var manager = source.getSystem(WorldSerializationManager.class);
            manager.setSerializer(new JsonArtemisSerializer(source));
            manager.save(output, new SaveFileFormat(source.getAspectSubscriptionManager()
                    .get(com.artemis.Aspect.all()).getEntities()));
        } finally {
            source.dispose();
        }
    }

    @Test
    public void disabledSceneDisposesAfterTeardownAndEnabledSceneRecreatesLazily()
            throws Exception {
        Box2dWorldService initial = new Box2dWorldService(
                100f, new Vector2(0f, -9.8f), true);
        Box2dSyncSystem sync = new Box2dSyncSystem(initial);
        World world = new World(new WorldConfigurationBuilder()
                .with(new DirtyTrackerSystem(16), sync)
                .build());
        PixscapeEngine engine = new PixscapeEngine();
        set(engine, "world", world);
        set(engine, "box2dSyncSystem", sync);
        set(engine, "box2dWorldService", initial);

        SceneMetaRuntime disabled = new SceneMetaRuntime();
        disabled.physicsEnabled = false;
        apply(engine, disabled, true);

        Assert.assertTrue(initial.isDisposed());
        Assert.assertNull(engine.getBox2dWorldService());
        Assert.assertNull(sync.getBox2d());
        Assert.assertFalse(sync.isEnabled());
        Assert.assertFalse(sync.isStepEnabled());

        SceneMetaRuntime enabled = new SceneMetaRuntime();
        enabled.physicsEnabled = true;
        enabled.pixelsPerMeter = 64f;
        enabled.gravityX = 1f;
        enabled.gravityY = -3f;
        enabled.doSleep = false;
        apply(engine, enabled, true);

        Box2dWorldService recreated = engine.getBox2dWorldService();
        Assert.assertNotNull(recreated);
        Assert.assertNotSame(initial, recreated);
        Assert.assertEquals(64f, recreated.ppm, 0f);
        Assert.assertFalse(recreated.isDoSleep());
        Assert.assertTrue(sync.isEnabled());
        Assert.assertTrue(sync.isStepEnabled());
        engine.dispose();
    }

    @Test
    public void finiteUpdatesDriveTheSceneAndPreserveSignedDelta() throws Exception {
        float[] state = simulateFrames(false);
        Assert.assertEquals(3f, state[0], 0f);
        Assert.assertEquals(3f / 60f, state[1], 0.00001f);
        Assert.assertTrue(state[2] < 0f);
        Assert.assertTrue(state[3] < 0f);
        Assert.assertEquals(3f, state[4], 0.00001f);
        Assert.assertEquals(3f, state[5], 0.00001f);
        Assert.assertEquals(1f, state[6], 0f);
    }

    @Test
    public void invalidUpdatesLeaveTheNextTwoFramesUnchanged() throws Exception {
        Assert.assertArrayEquals(simulateFrames(false), simulateFrames(true), 0f);
    }

    private float[] simulateFrames(boolean interrupt) throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            fixture.sceneA.physicsEnabled = true;
            fixture.sceneA.gravityY = -10f;
            engine.loadScene("A");
            Box2dWorldService physics = engine.getBox2dWorldService();
            BodyDef def = new BodyDef();
            def.type = BodyDef.BodyType.DynamicBody;
            Body body = physics.world.createBody(def);
            World world = engine.getWorld();
            AnimationComponent clock = new AnimationComponent();
            Runnable animate = () -> AnimationGeometry.advance(clock, 0, 7, world.getDelta());
            Vector2 point = new Vector2();
            var actions = engine.api().actions();
            var camera = engine.api().camera().follow(point);
            int[] calls = {0};
            float step = 1f / 60f;
            actions.start(point, actions.moveTo(60f, 0f, 1f));
            actions.start(actions.sequence(actions.delay(step * 2), actions.run(() -> calls[0]++)));

            for (float dt : new float[]{-step, 0f}) {
                engine.update(dt);
                Assert.assertEquals(dt, world.getDelta(), 0f);
                Assert.assertEquals(0f, point.x, 0f);
            }
            engine.update(step);
            engine.render(animate);
            Assert.assertEquals(1, physics.lastSubsteps);
            if (interrupt) {
                float y = body.getPosition().y;
                float vy = body.getLinearVelocity().y;
                float view = camera.x();
                for (float dt : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
                    Assert.assertThrows(IllegalArgumentException.class, () -> engine.update(dt));
                    Assert.assertEquals(step, world.getDelta(), 0f);
                    Assert.assertEquals(1, fixture.worldProbe.processCount);
                    Assert.assertEquals(y, body.getPosition().y, 0f);
                    Assert.assertEquals(vy, body.getLinearVelocity().y, 0f);
                    Assert.assertEquals(step, clock.stateTime, 0d);
                    Assert.assertEquals(1f, point.x, 0.00001f);
                    Assert.assertEquals(view, camera.x(), 0f);
                    Assert.assertEquals(0, calls[0]);
                }
            }
            for (int i = 0; i < 2; i++) {
                engine.update(step);
                engine.render(animate);
                Assert.assertEquals(1, physics.lastSubsteps);
                Assert.assertEquals(1, calls[0]);
            }
            return new float[]{fixture.worldProbe.processCount, (float) clock.stateTime,
                    body.getPosition().y, body.getLinearVelocity().y, point.x, camera.x(), calls[0]};
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void progressiveLoadIsMonotonicReadyAndDoesNotProcessGameplayWorld()
            throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            Assert.assertEquals(0, fixture.worldProbe.buildCount);

            SceneLoadHandle load = engine.beginLoadScene("A");
            float previousProgress = 0f;
            int previousPhase = SceneLoadPhase.FILES.ordinal();
            while (!load.isReady() && !load.isFailed()) {
                load.update();
                Assert.assertTrue(load.progress() >= previousProgress);
                Assert.assertTrue(load.phase().ordinal() >= previousPhase);
                Assert.assertTrue(load.progress() < 1f || load.isReady());
                previousProgress = load.progress();
                previousPhase = load.phase().ordinal();
            }

            Assert.assertFalse(load.isFailed());
            Assert.assertNull(load.failure());
            Assert.assertEquals(SceneLoadPhase.READY, load.phase());
            Assert.assertEquals(1f, load.progress(), 0f);
            Assert.assertSame(fixture.sceneA, engine.getActiveSceneMeta());
            Assert.assertTrue(engine.findEntityByStableId(7) >= 0);
            Assert.assertEquals(1, fixture.worldProbe.buildCount);
            Assert.assertEquals(0, fixture.worldProbe.processCount);

            engine.render();
            Assert.assertEquals(1, fixture.worldProbe.processCount);
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void progressiveLoadRejectsParallelOperationAndExposesRootFailure()
            throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            SceneLoadHandle active = engine.beginLoadScene("A");
            Assert.assertThrows(IllegalStateException.class,
                    () -> engine.beginLoadScene("D"));
            while (!active.isReady() && !active.isFailed()) active.update();
            Assert.assertTrue(active.isReady());

            SceneLoadHandle failed = engine.beginLoadScene("B");
            while (!failed.isReady() && !failed.isFailed()) failed.update();
            Assert.assertTrue(failed.isFailed());
            Assert.assertNotNull(failed.failure());
            Assert.assertTrue(failed.failure().getMessage(),
                    failed.failure().getMessage().contains("duplicate ID"));
            Assert.assertTrue(failed.progress() < 1f);
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void synchronousAndProgressiveLoadsPublishEquivalentRuntimeState()
            throws Exception {
        EngineFixture synchronous = createEngineFixture();
        int synchronousBodies;
        int synchronousFixtures;
        try {
            synchronous.engine.loadScene("D");
            int owner = synchronous.engine.findEntityByStableId(11);
            synchronousBodies = synchronous.engine.getBox2dWorldService()
                    .world.getBodyCount();
            synchronousFixtures = synchronous.engine.getWorld()
                    .getMapper(PhysicsCompiledFixturesComponent.class)
                    .get(owner).fixtures.size;
        } finally {
            synchronous.engine.dispose();
        }

        EngineFixture progressive = createEngineFixture();
        try {
            SceneLoadHandle load = progressive.engine.beginLoadScene("D");
            while (!load.isReady() && !load.isFailed()) load.update();
            Assert.assertTrue(load.isReady());
            int owner = progressive.engine.findEntityByStableId(11);
            Assert.assertTrue(owner >= 0);
            Assert.assertEquals(synchronousBodies,
                    progressive.engine.getBox2dWorldService().world.getBodyCount());
            Assert.assertEquals(synchronousFixtures,
                    progressive.engine.getWorld()
                            .getMapper(PhysicsCompiledFixturesComponent.class)
                            .get(owner).fixtures.size);
        } finally {
            progressive.engine.dispose();
        }
    }

    @Test
    public void readyIncludesDeclaredGameObjectAndSpawnNeverRequestsUndeclaredGameObject()
            throws Exception {
        EngineFixture fixture = createEngineFixture();
        try {
            SceneLoadHandle load = fixture.engine.beginLoadScene("A");
            while (!load.isReady() && !load.isFailed()) load.update();

            Assert.assertTrue(load.isReady());
            World world = fixture.engine.getWorld();
            int layer = world.create();
            world.getMapper(LayerComponent.class).create(layer).layerIndex = 4;
            world.process();
            GameObjectInstance first = fixture.engine.api().gameObjects()
                    .spawn("declared", 11f, 22f);
            GameObjectInstance second = fixture.engine.api().gameObjects()
                    .spawn("declared", 33f, 44f);
            Assert.assertEquals(first.root().entityId(), fixture.engine.findEntityByStableId(first.root().stableId()));
            Assert.assertEquals(second.root().entityId(), fixture.engine.findEntityByStableId(second.root().stableId()));
            world.process();
            first.root().renderOrder().set(4, 2);
            second.root().renderOrder().set(4, 7);
            Assert.assertEquals(11f, first.root().transform().x(), 0f);
            Assert.assertEquals(22f, first.root().transform().y(), 0f);
            Assert.assertEquals(33f, second.root().transform().x(), 0f);
            Assert.assertEquals(44f, second.root().transform().y(), 0f);
            Assert.assertEquals(2, first.root().renderOrder().zIndex());
            Assert.assertEquals(7, second.root().renderOrder().zIndex());
            Assert.assertEquals(1, first.members().length);
            Assert.assertEquals(1, second.members().length);
            Assert.assertNotEquals(first.requireMember("child").stableId(),
                    second.requireMember("child").stableId());
            Assert.assertEquals(5f, first.requireMember("child").transform().x(), 0f);
            Assert.assertEquals(5f, second.requireMember("child").transform().x(), 0f);
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> first.requireMember("missing"));
            EntityRef[] memberSnapshot = first.members();
            memberSnapshot[0] = null;
            Assert.assertNotNull(first.members()[0]);
            first.root().transform().setPosition(55f, 66f);
            Assert.assertEquals(33f, second.root().transform().x(), 0f);
            GameObjectAsset definition = new GameObjectAssetLoader().load(
                    fixture.projectDir.child("gameobjects/declared.gameobject"));
            Assert.assertEquals(0f, definition.entities.get(0).transform.x, 0f);
            Assert.assertEquals(5f, definition.entities.get(1).transform.x, 0f);
            // READY owns a detached model. Gameplay no longer depends on the file contents.
            fixture.projectDir.child("gameobjects/declared.gameobject").writeString("invalid JSON", false);
            GameObjectInstance spawned = fixture.engine.spawnGameObject("declared", 0f, 0f);
            world.process();
            Assert.assertTrue(spawned.exists());
            Assert.assertTrue(spawned.root().stableId() >= 0);
            GameObjectHierarchySystem hierarchy = world.getSystem(GameObjectHierarchySystem.class);
            int rebuildsBeforeRemoval = hierarchy.rebuildCount();
            EntityRef removedMember = spawned.requireMember("child");
            spawned.despawn();
            fixture.engine.getWorld().process();
            Assert.assertFalse(spawned.exists());
            Assert.assertFalse(spawned.root().exists());
            Assert.assertFalse(removedMember.exists());
            Assert.assertTrue(first.exists());
            Assert.assertEquals(rebuildsBeforeRemoval, hierarchy.rebuildCount());
            spawned.despawn();
            RenderParticleSyncSystem particles = fixture.engine.getWorld()
                    .getSystem(RenderParticleSyncSystem.class);
            particles.requirePrepared("a", "declared.p");
            int rebuildsBeforeParticle = hierarchy.rebuildCount();
            var particle = fixture.engine.api().particles().spawn("declared.p", 0f, 0f);
            Assert.assertTrue(particle.entity().exists());
            world.process();
            Assert.assertEquals(rebuildsBeforeParticle, hierarchy.rebuildCount());
            particle.remove();
            world.process();
            Assert.assertFalse(particle.entity().exists());
            Assert.assertEquals(rebuildsBeforeParticle, hierarchy.rebuildCount());
            var replacementParticle = fixture.engine.api().particles().spawn("declared.p", 1f, 2f);
            world.process();
            Assert.assertFalse(particle.entity().exists());
            particle.remove(); // A stale handle must never remove the recycled ECS entity.
            world.process();
            Assert.assertTrue(replacementParticle.entity().exists());
            Assert.assertEquals(rebuildsBeforeParticle, hierarchy.rebuildCount());

            int requestsAtReady = fixture.assetManager.loadCalls;
            RuntimeException missing = Assert.assertThrows(
                    RuntimeException.class,
                    () -> fixture.engine.spawnGameObject("undeclared", 0f, 0f));
            Assert.assertTrue(missing.getMessage().contains("Runtime Availability"));
            Assert.assertEquals(requestsAtReady, fixture.assetManager.loadCalls);
            Assert.assertThrows(RuntimeException.class, () -> fixture.engine.loadScene("A"));
            Assert.assertThrows(IllegalStateException.class,
                    () -> fixture.engine.spawnGameObject("declared", 0, 0));
        } finally {
            fixture.engine.dispose();
        }
    }

    @Test
    public void preparedModelsFollowSceneAndProjectLifetime() throws Exception {
        EngineFixture fixture = createEngineFixture();
        try {
            writeScene(fixture.projectDir.child("scenes/b.json"), false, false);
            fixture.engine.loadScene("A");
            GameObjectInstance old = fixture.engine.spawnGameObject("declared", 0, 0);
            fixture.engine.loadScene("B");
            Assert.assertFalse(old.exists());
            // The file still exists, but B never declared this type.
            Assert.assertThrows(IllegalStateException.class,
                    () -> fixture.engine.spawnGameObject("declared", 0, 0));
            FileHandle file = fixture.projectDir.child("gameobjects/declared.gameobject");
            GameObjectAsset definition = new GameObjectAssetLoader().load(file);
            definition.entities.get(1).transform.x = 42f;
            new GameObjectAssetLoader().save(file, definition);
            fixture.engine.loadScene("A");
            GameObjectInstance reloaded = fixture.engine.spawnGameObject("declared", 0, 0);
            Assert.assertEquals(42f, reloaded.requireMember("child").transform().x(), 0f);
            Assert.assertThrows(IllegalStateException.class,
                    () -> fixture.engine.loadProject(fixture.projectDir.child("other-project")));
            Assert.assertTrue(reloaded.exists());
            fixture.engine.dispose();
            fixture.engine.loadProject(fixture.projectDir.parent());
            Assert.assertFalse(reloaded.exists());
            Assert.assertThrows(IllegalStateException.class,
                    () -> fixture.engine.spawnGameObject("declared", 0, 0));
        } finally {
            fixture.engine.dispose();
        }
    }

    @Test
    public void failedReplacementDiscardsCandidateAndAllowsRetry()
            throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.loadScene("A");

            World worldA = engine.getWorld();
            Assert.assertNotNull(worldA);
            Assert.assertSame(fixture.sceneA, engine.getActiveSceneMeta());
            Assert.assertTrue(engine.findEntityByStableId(7) >= 0);
            Assert.assertTrue(engine.firstEntityByTag("hero") >= 0);

            int buildsBeforeFailure = fixture.worldProbe.buildCount;
            RuntimeException failure = Assert.assertThrows(
                    RuntimeException.class,
                    () -> engine.loadScene("B"));

            Assert.assertTrue(failure.getMessage(),
                    failure.getMessage().contains("duplicate ID"));
            Assert.assertEquals(buildsBeforeFailure + 1,
                    fixture.worldProbe.buildCount);
            Assert.assertNotNull(fixture.worldProbe.latestWorld);
            Assert.assertNotSame(worldA, fixture.worldProbe.latestWorld);
            Assert.assertTrue(engine.isLoaded());
            Assert.assertFalse((Boolean) get(engine, "sceneLoaded"));
            Assert.assertNull(engine.getActiveSceneMeta());
            Assert.assertNull(engine.getWorld());
            Assert.assertNull(engine.getBox2dWorldService());
            Assert.assertNull(engine.getBox2dSyncSystem());
            Assert.assertEquals(-1, engine.findEntityByStableId(7));
            Assert.assertEquals(-1, engine.firstEntityByTag("hero"));
            IntBag tagged = new IntBag();
            engine.findEntitiesByTag("hero", tagged);
            Assert.assertEquals(0, tagged.size());
            Assert.assertEquals(0, engine.getDrawList().size);
            Assert.assertEquals(0, engine.getFrameQueue().size);
            Assert.assertTrue(Float.isNaN(engine.getLayerState().physicsParallaxX));
            Assert.assertTrue(Float.isNaN(engine.getLayerState().physicsParallaxY));
            Assert.assertEquals(1f, (Float) get(engine, "ambientMulR"), 0f);
            Assert.assertEquals(1f, (Float) get(engine, "ambientMulG"), 0f);
            Assert.assertEquals(1f, (Float) get(engine, "ambientMulB"), 0f);
            Assert.assertSame(fixture.config, engine.config());
            Assert.assertSame(fixture.projectDir, engine.runtimeProjectDir());
            Assert.assertSame(fixture.atlasService,
                    get(engine, "atlasRuntimeService"));
            Assert.assertSame(fixture.metricsBatch, get(engine, "metricsBatch"));

            engine.render();
            Assert.assertThrows(IllegalStateException.class,
                    () -> engine.mapper(PixscapeIdentityComponent.class));
            Assert.assertThrows(IllegalStateException.class,
                    () -> engine.system(DirtyTrackerSystem.class));
            Assert.assertThrows(IllegalStateException.class,
                    () -> engine.spawnGameObjectFragment(
                            new GameObjectRuntimeFragment(), 0f, 0f));
            Assert.assertThrows(IllegalStateException.class,
                    () -> engine.spawnGameObject("unused", 0f, 0f));

            engine.loadScene("A");

            Assert.assertNotNull(engine.getWorld());
            Assert.assertNotSame(worldA, engine.getWorld());
            Assert.assertSame(fixture.sceneA, engine.getActiveSceneMeta());
            Assert.assertTrue(engine.findEntityByStableId(7) >= 0);
            Assert.assertTrue(engine.firstEntityByTag("hero") >= 0);
            engine.render();
            engine.dispose();
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void inheritedLayerContentConflictFailsBeforeSceneBecomesActive()
            throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        FileHandle scene = fixture.projectDir.child("scenes/a.json");
        String source = new FileHandle(
                "examples/minimal-export/scenes/scene1.json").readString("UTF-8");
        String invalid = source.replace("\"RenderMaterialComponent\"]",
                        "\"RenderMaterialComponent\", \"LayerComponent\"]")
                .replace("\"EntityIndexComponent\": { \"layerIndex\": 0, \"zIndex\": 0 },", "");
        Assert.assertNotEquals(source, invalid);
        scene.writeString(invalid, false, "UTF-8");
        try {
            RuntimeException failure = Assert.assertThrows(RuntimeException.class,
                    () -> engine.loadScene("A"));
            Assert.assertTrue(failure.getMessage(), failure.getMessage().contains(scene.path()));
            Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("entityId="));
            Assert.assertNull(engine.getActiveSceneMeta());
            Assert.assertNull(engine.getWorld());
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void linkedValidationFailureDiscardsCandidateAndAllowsRetry()
            throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.loadScene("A");
            World worldA = engine.getWorld();

            RuntimeException failure = Assert.assertThrows(
                    RuntimeException.class,
                    () -> engine.loadScene("C"));

            Assert.assertTrue(failure.getMessage(),
                    failure.getMessage().contains(
                            "SpatialBlocksComponent"));
            Assert.assertNull(engine.getWorld());

            engine.loadScene("A");
            Assert.assertNotSame(worldA, engine.getWorld());
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void runtimeLoadRebuildsTiledDataBeforeCompilingLinkedFixture()
            throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.loadScene("D");

            World world = engine.getWorld();
            int owner = engine.findEntityByStableId(11);
            Assert.assertTrue(owner >= 0);
            TiledLayerComponent tiledMap = world.getMapper(
                    TiledLayerComponent.class).get(owner);
            Assert.assertNotNull(tiledMap.data);
            Assert.assertEquals(TiledProjection.ISO, tiledMap.data.projection);
            Assert.assertEquals(64, tiledMap.data.tileWidth);
            Assert.assertEquals(32, tiledMap.data.tileHeight);
            Assert.assertEquals(8, tiledMap.data.chunkSize);
            Assert.assertEquals(5f, tiledMap.data.originX, 0f);
            Assert.assertEquals(7f, tiledMap.data.originY, 0f);
            PhysicsCompiledFixturesComponent compiled = world.getMapper(
                    PhysicsCompiledFixturesComponent.class).get(owner);
            Assert.assertNotNull(compiled);
            Assert.assertTrue(compiled.valid);
            Assert.assertEquals(1, compiled.fixtures.size);
            Assert.assertEquals(31,
                    compiled.fixtures.first().physicsShapeId);
            Assert.assertEquals(PhysicsGeometryData.SHAPE_POLYGON,
                    compiled.fixtures.first().shapeType);
            Assert.assertEquals(4,
                    compiled.fixtures.first().polygonVertexCount);
            Assert.assertNull(world.getMapper(PhysicsShapesComponent.class)
                    .get(owner).shapes.first().geometry);
            Assert.assertNotNull(engine.getBox2dWorldService());
            Assert.assertEquals(1,
                    engine.getBox2dWorldService().world.getBodyCount());
            Assert.assertTrue(engine.getBox2dSyncSystem().isEnabled());
            Assert.assertTrue(engine.getBox2dSyncSystem().isStepEnabled());

            RenderTiledSyncSystem tiled =
                    world.getSystem(RenderTiledSyncSystem.class);
            int compiledChunks = tiled.persistentChunkCompilationCount();
            int nativeBodies = engine.getBox2dWorldService().world.getBodyCount();
            engine.render();
            Assert.assertEquals(compiledChunks,
                    tiled.persistentChunkCompilationCount());
            Assert.assertEquals(nativeBodies,
                    engine.getBox2dWorldService().world.getBodyCount());
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void unknownSceneLeavesActiveSceneIntact() throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.loadScene("A");
            World worldA = engine.getWorld();
            SceneMetaRuntime metaA = engine.getActiveSceneMeta();
            int entityA = engine.findEntityByStableId(7);

            IllegalArgumentException failure = Assert.assertThrows(
                    IllegalArgumentException.class,
                    () -> engine.loadScene("UnknownScene"));

            Assert.assertTrue(failure.getMessage().contains("Unknown scene"));
            Assert.assertSame(worldA, engine.getWorld());
            Assert.assertSame(metaA, engine.getActiveSceneMeta());
            Assert.assertEquals(entityA, engine.findEntityByStableId(7));
            Assert.assertTrue(engine.firstEntityByTag("hero") >= 0);
            engine.render();
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void hasSceneUsesExactDeclarationsWithoutLoadingOrChangingTheActiveScene() throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.loadScene("A");
            World worldA = engine.getWorld();
            SceneMetaRuntime metaA = engine.getActiveSceneMeta();
            int entityA = engine.findEntityByStableId(7);
            Assert.assertTrue(fixture.projectDir.child("scenes/b.json").delete());

            Assert.assertTrue(engine.hasScene("A"));
            Assert.assertTrue("Declared inactive scene needs no file", engine.hasScene("B"));
            Assert.assertFalse(engine.hasScene("missing"));
            Assert.assertFalse(engine.hasScene(""));
            Assert.assertFalse(engine.hasScene("b"));
            Assert.assertFalse(engine.hasScene(" B "));
            IllegalArgumentException failure = Assert.assertThrows(
                    IllegalArgumentException.class, () -> engine.hasScene(null));
            Assert.assertEquals("sceneName must not be null.", failure.getMessage());

            Assert.assertSame(worldA, engine.getWorld());
            Assert.assertSame(metaA, engine.getActiveSceneMeta());
            Assert.assertEquals("A", engine.config().currentSceneName);
            Assert.assertEquals(entityA, engine.findEntityByStableId(7));
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void sceneDefaultsFollowPublishedSceneAndFailuresCannotMasquerade() throws Exception {
        EngineFixture fixture = createEngineFixture();
        PixscapeEngine engine = fixture.engine;
        FileHandle project = fixture.projectDir;
        HudResourcesTest.writeHudFiles(project);
        project.child("hud").mkdirs();
        writeHudScreen(project, "a", "hud/a.json");
        writeHudScreen(project, "b", "hud/b.json");
        project.child("hud/a.json").writeString(hudDocument(), false, "UTF-8");
        project.child("hud/b.json").writeString(hudDocument(), false, "UTF-8");
        copySceneHud(project, "a");
        copySceneHud(project, "d");
        try {
            engine.config().getSceneMeta("A").defaultHudScreenId = "hud/a";
            engine.config().getSceneMeta("D").defaultHudScreenId = "hud/b";
            engine.loadScene("A");
            ActiveHudScreen a = engine.hudScreenRuntime().activeScreen();
            Assert.assertNotNull(String.valueOf(engine.getLastHudFailure()), a);
            Assert.assertSame(a.materializedHud(), engine.getActiveHud());
            Assert.assertNull(engine.getLastHudFailure());
            Assert.assertEquals("hud/a", a.screenId());
            Assert.assertEquals(ActiveHudScreen.ResourceOwnership.BORROWED, a.resourceOwnership());
            Assert.assertNotNull(a.materializedHud().actor("root"));

            engine.loadScene("D");
            ActiveHudScreen b = engine.hudScreenRuntime().activeScreen();
            Assert.assertSame(b.materializedHud(), engine.getActiveHud());
            Assert.assertNotSame(a.materializedHud(), engine.getActiveHud());
            Assert.assertEquals("hud/b", b.screenId());
            Assert.assertTrue(a.isDisposed());

            engine.config().getSceneMeta("A").defaultHudScreenId = null;
            engine.loadScene("A");
            Assert.assertNull(engine.hudScreenRuntime().activeScreen());
            Assert.assertNull(engine.getActiveHud());
            Assert.assertNull(engine.getLastHudFailure());
            Assert.assertTrue(b.isDisposed());

            engine.config().getSceneMeta("A").defaultHudScreenId = "hud/a";
            engine.loadScene("A");
            ActiveHudScreen replacement = engine.hudScreenRuntime().activeScreen();
            engine.config().getSceneMeta("D").defaultHudScreenId = "hud/missing";
            Assert.assertThrows(RuntimeException.class, () -> engine.loadScene("D"));
            Assert.assertEquals("A", engine.getActiveSceneMeta().name);
            Assert.assertSame(replacement, engine.hudScreenRuntime().activeScreen());
            Assert.assertSame(replacement.materializedHud(), engine.getActiveHud());
            Assert.assertFalse(replacement.isDisposed());

            engine.config().getSceneMeta("A").defaultHudScreenId = "hud/a";
            engine.loadScene("A");
            ActiveHudScreen beforeFailedScene = engine.hudScreenRuntime().activeScreen();
            Assert.assertThrows(RuntimeException.class, () -> engine.loadScene("B"));
            Assert.assertNull(engine.getActiveSceneMeta());
            Assert.assertNull(engine.hudScreenRuntime().activeScreen());
            Assert.assertNull(engine.getActiveHud());
            Assert.assertTrue(beforeFailedScene.isDisposed());

            engine.update(1f / 60f);
            engine.render();
            engine.resize(640, 360);
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void sceneV1PreparesBeforeSwitchBorrowsWithoutAllocationAndRetiresInOrder() throws Exception {
        EngineFixture fixture = sceneHudFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.loadScene("A");
            ActiveHudScreen a = engine.hudScreenRuntime().activeScreen();
            Assert.assertNotNull(String.valueOf(engine.getLastHudFailure()), a);
            MaterializedHud publicHud = engine.getActiveHud();
            Assert.assertSame(a.materializedHud(), publicHud);
            Assert.assertSame(publicHud, engine.getActiveHud());
            Label label = (Label) publicHud.actor("label");
            label.setText("Score: 42");
            Assert.assertEquals("Score: 42", ((Label) engine.getActiveHud().actor("label")).getText().toString());
            Assert.assertNull(publicHud.actor("absent"));
            Assert.assertEquals(ActiveHudScreen.ResourceOwnership.BORROWED, a.resourceOwnership());
            HudSession sessionA = hudSession(a);
            SceneAvailabilityPlan planA = (SceneAvailabilityPlan) get(engine, "activeSceneAvailability");
            HudResources environmentA = planA.hudResources();
            World worldA = engine.getWorld();
            int[] disposals = {0};
            selectedSkin(environmentA).add("order-probe", (com.badlogic.gdx.utils.Disposable) () -> {
                Assert.assertTrue(sessionA.isDisposed());
                Assert.assertTrue(a.isDisposed());
                Assert.assertSame("HUD environment retires before World", worldA, engine.getWorld());
                disposals[0]++;
            }, com.badlogic.gdx.utils.Disposable.class);
            SceneLoadHandle b = engine.beginLoadScene("D");
            while (b.phase() == SceneLoadPhase.FILES && !b.isFailed()) b.update();
            Assert.assertFalse(String.valueOf(b.failure()), b.isFailed());
            SceneAvailabilityPlan planB = (SceneAvailabilityPlan) get(engine, "pendingSceneAvailability");
            HudResources environmentB = planB.hudResources();
            Assert.assertNotNull(environmentB);
            Assert.assertFalse(environmentA.isDisposed());
            Assert.assertSame(a, engine.hudScreenRuntime().activeScreen());
            b.update(); // Destructive construction boundary.
            Assert.assertEquals(1, disposals[0]);
            Assert.assertTrue(environmentA.isDisposed());
            while (b.phase() == SceneLoadPhase.RUNTIME && ((Integer) get(b, "runtimeStep")) < 4) b.update();
            int allocations = generatedTextures;
            while (!b.isReady() && !b.isFailed()) b.update();
            Assert.assertTrue(String.valueOf(b.failure()), b.isReady());
            assertAttached(engine, "hud/b");
            Assert.assertSame(planB, get(engine, "activeSceneAvailability"));
            ActiveHudScreen activeB = engine.hudScreenRuntime().activeScreen();
            Assert.assertNotSame(publicHud, engine.getActiveHud());
            Assert.assertSame(activeB.materializedHud(), engine.getActiveHud());
            Assert.assertEquals(ActiveHudScreen.ResourceOwnership.BORROWED, activeB.resourceOwnership());
            Assert.assertEquals("no second HUD environment allocated for default", allocations, generatedTextures);
            engine.hudScreenRuntime().hide();
            Assert.assertFalse(environmentB.isDisposed());
            // Explicit public show, including the Scene root itself, still creates a private owner.
            ActiveHudScreen owned = engine.hudScreenRuntime().show("b");
            Assert.assertEquals(ActiveHudScreen.ResourceOwnership.OWNED, owned.resourceOwnership());
            Assert.assertTrue(generatedTextures > allocations);
            engine.hudScreenRuntime().hide();
            Assert.assertFalse(environmentB.isDisposed());
            engine.dispose();
            engine.dispose();
            Assert.assertNull(engine.getActiveHud());
            Assert.assertNull(engine.getLastHudFailure());
            Assert.assertTrue(environmentB.isDisposed());
            Assert.assertEquals(1, disposals[0]);
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void sceneV1DefaultIgnoresAuthoredLegacyProfileWithoutMutatingAsset() throws Exception {
        EngineFixture fixture = sceneHudFixture();
        FileHandle asset = fixture.projectDir.child("hud/a.hudscreen");
        String authored = asset.readString().replace(HudTextureProfile.DEFAULT_ID, "legacy-other-profile");
        asset.writeString(authored, false);
        try {
            fixture.engine.loadScene("A");
            ActiveHudScreen active = fixture.engine.hudScreenRuntime().activeScreen();
            Assert.assertNotNull(String.valueOf(fixture.engine.getLastHudFailure()), active);
            Assert.assertEquals(ActiveHudScreen.ResourceOwnership.BORROWED, active.resourceOwnership());
            SceneAvailabilityPlan plan = (SceneAvailabilityPlan) get(fixture.engine, "activeSceneAvailability");
            Assert.assertSame(plan.hudResources(), get(active, "resources"));
            Assert.assertEquals(HudTextureProfile.DEFAULT_ID, plan.hudResources().textureProfile().id());
            Assert.assertEquals(authored, asset.readString());
        } finally {
            fixture.engine.dispose();
        }
    }

    @Test
    public void sceneV1MissingAndCorruptResourcesPreserveAAndNeverUseValidLegacyAtlas() throws Exception {
        EngineFixture fixture = sceneHudFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.loadScene("A");
            World worldA = engine.getWorld();
            ActiveHudScreen a = engine.hudScreenRuntime().activeScreen();
            HudResources environmentA = ((SceneAvailabilityPlan) get(engine, "activeSceneAvailability")).hudResources();
            FileHandle descriptor = fixture.projectDir.child("atlases/hud/d/hud.atlas");
            String original = descriptor.readString();
            String originalSkin = fixture.projectDir.child("ui/game.json").readString();
            descriptor.delete();
            assertHudPreparationFailurePreservesA(engine, worldA, a, environmentA);
            descriptor.writeString(original, false);
            fixture.projectDir.child("atlases/hud/d/page-b.png").delete();
            assertHudPreparationFailurePreservesA(engine, worldA, a, environmentA);
            fixture.projectDir.child("ui/page-b.png").copyTo(descriptor.parent().child("page-b.png"));
            // Files are available but the fixed physical profile is invalid: still before construction.
            descriptor.writeString(original.replace("2048, 2048", "1024, 2048"), false);
            assertHudPreparationFailurePreservesA(engine, worldA, a, environmentA);
            descriptor.writeString(original, false);
            fixture.projectDir.child("ui/game.json").writeString("{", false);
            assertHudPreparationFailurePreservesA(engine, worldA, a, environmentA);
            fixture.projectDir.child("ui/game.json").writeString(originalSkin, false);
            fixture.projectDir.child("ui/default-font.fnt").writeString("invalid-font-descriptor", false);
            int deletedBefore = deletedTextures;
            assertHudPreparationFailurePreservesA(engine, worldA, a, environmentA);
            Assert.assertEquals("partially prepared candidate atlas pages are reclaimed", 2, deletedTextures - deletedBefore);
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void rejectedPreparedCandidateAndConstructionFailureDisposeEnvironmentExactlyOnce() throws Exception {
        EngineFixture fixture = sceneHudFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.loadScene("A");
            ActiveHudScreen a = engine.hudScreenRuntime().activeScreen();
            SceneLoadHandle pending = engine.beginLoadScene("D");
            while (pending.phase() == SceneLoadPhase.FILES && !pending.isFailed()) pending.update();
            Assert.assertFalse(String.valueOf(pending.failure()), pending.isFailed());
            SceneAvailabilityPlan candidate = (SceneAvailabilityPlan) get(engine, "pendingSceneAvailability");
            HudResources resources = candidate.hudResources();
            candidate.prepareHudResources();
            Assert.assertSame(resources, candidate.hudResources());
            int[] count = {0};
            selectedSkin(resources).add("probe", (com.badlogic.gdx.utils.Disposable) () -> count[0]++,
                    com.badlogic.gdx.utils.Disposable.class);
            Method release = PixscapeEngine.class.getDeclaredMethod("releasePendingSceneAvailability");
            release.setAccessible(true);
            release.invoke(engine);
            candidate.release();
            candidate.release();
            Assert.assertEquals(1, count[0]);
            Assert.assertTrue(resources.isDisposed());
            Assert.assertSame(a, engine.hudScreenRuntime().activeScreen());
            // End the abandoned handle through its normal failure path; A is still untouched.
            pending.update();
            Assert.assertTrue(pending.isFailed());
            // B has invalid Scene stable IDs: its prepared HUD candidate must also be reclaimed.
            engine.config().getSceneMeta("B").defaultHudScreenId = "hud/b";
            copySceneHud(fixture.projectDir, "b");
            SceneLoadHandle invalid = engine.beginLoadScene("B");
            while (invalid.phase() == SceneLoadPhase.FILES && !invalid.isFailed()) invalid.update();
            SceneAvailabilityPlan invalidPlan = (SceneAvailabilityPlan) get(engine, "pendingSceneAvailability");
            HudResources invalidEnvironment = invalidPlan.hudResources();
            invalid.update();
            Assert.assertTrue(invalid.isFailed());
            Assert.assertTrue(invalidEnvironment.isDisposed());
            Assert.assertNull(get(engine, "pendingSceneAvailability"));
            Assert.assertNull(engine.getActiveSceneMeta());
            Assert.assertTrue(a.isDisposed());
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void v1DefaultSessionFailureRejectsPreparedScene() throws Exception {
        EngineFixture fixture = sceneHudFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.loadScene("D");
            ActiveHudScreen previous = engine.hudScreenRuntime().activeScreen();
            SceneLoadHandle load = beforeDefaultActivation(engine);
            Assert.assertTrue(previous.isDisposed());
            failHudViewport = true;
            Throwable cause = assertActivationRejected(engine, load);
            Assert.assertFalse(failHudViewport);
            Assert.assertEquals("Injected HUD session failure", cause.getMessage());

            engine.loadScene("D");
            assertAttached(engine, "hud/b");
            Assert.assertNull(engine.getLastHudFailure());
            failHudViewport = true;
            RuntimeException sync = Assert.assertThrows(RuntimeException.class, () -> engine.loadScene("A"));
            Assert.assertSame(sync, engine.getLastHudFailure());
            Assert.assertNull(engine.getActiveHud());
            engine.config().getSceneMeta("D").defaultHudScreenId = null;
            engine.loadScene("D");
            Assert.assertNull(engine.getActiveHud());
            Assert.assertNull(engine.getLastHudFailure());
            engine.loadScene("A");
            assertAttached(engine, "hud/a");
        } finally {
            engine.dispose();
        }
        Assert.assertNull(engine.getLastHudFailure());
    }

    private static void assertAttached(PixscapeEngine engine, String id) throws Exception {
        ActiveHudScreen screen = engine.hudScreenRuntime().activeScreen();
        Assert.assertEquals(id, screen.screenId());
        Assert.assertSame(screen.materializedHud(), engine.getActiveHud());
        Assert.assertNotNull(engine.getActiveHud().label("label"));
        Assert.assertSame(get(hudSession(screen), "stage"), engine.getActiveHud().root().getStage());
    }

    @Test
    public void defaultFailureKeepsTheOriginalCauseWhenReleasingTheEnvironmentFails() throws Exception {
        PixscapeEngine engine = sceneHudFixture().engine;
        int[] releases = {0};
        try {
            SceneLoadHandle load = beforeDefaultActivation(engine);
            SceneAvailabilityPlan plan = (SceneAvailabilityPlan) get(engine, "pendingSceneAvailability");
            RuntimeException secondary = new IllegalStateException("Injected skin cleanup failure");
            selectedSkin(plan.hudResources()).add("probe", (com.badlogic.gdx.utils.Disposable) () -> {
                releases[0]++;
                throw secondary;
            }, com.badlogic.gdx.utils.Disposable.class);
            failHudViewport = true;
            Throwable cause = assertActivationRejected(engine, load);
            Assert.assertEquals("Injected HUD session failure", cause.getMessage());
            Assert.assertArrayEquals(new Throwable[]{secondary}, cause.getSuppressed());
            engine.loadScene("A");
            assertAttached(engine, "hud/a");
        } finally {
            engine.dispose();
        }
        Assert.assertEquals(1, releases[0]);
    }

    @Test
    public void failedInstallClosesTheNewBorrowerBeforeReleasingItsEnvironment() throws Exception {
        PixscapeEngine engine = sceneHudFixture().engine;
        int[] released = {0};
        try {
            SceneLoadHandle load = beforeDefaultActivation(engine);
            SceneAvailabilityPlan plan = (SceneAvailabilityPlan) get(engine, "pendingSceneAvailability");
            ActiveHudScreen old = engine.hudScreenRuntime().show("a");
            ActiveHudScreen[] installed = {null};
            RuntimeException failure = new IllegalStateException("Retirement interrupted install");
            RuntimeException secondary = new IllegalStateException("Retired environment");
            @SuppressWarnings("unchecked")
            var owned = (java.util.List<com.badlogic.gdx.utils.Disposable>)
                    get(old.materializedHud(), "ownedResources");
            owned.add(() -> {
                throw failure;
            });
            selectedSkin((HudResources) get(old, "resources")).add("probe", (com.badlogic.gdx.utils.Disposable) () -> {
                installed[0] = engine.hudScreenRuntime().activeScreen();
                Assert.assertNotNull(installed[0]);
                Assert.assertNotSame(old, installed[0]);
                Assert.assertNull(engine.getActiveSceneMeta());
                Assert.assertFalse(load.isReady());
                Assert.assertThrows(IllegalStateException.class, () -> engine.api().render());
                throw secondary;
            }, com.badlogic.gdx.utils.Disposable.class);
            selectedSkin(plan.hudResources()).add("probe", (com.badlogic.gdx.utils.Disposable) () -> {
                Assert.assertTrue(installed[0].isDisposed());
                Assert.assertNull(engine.getActiveHud());
                released[0]++;
            }, com.badlogic.gdx.utils.Disposable.class);
            Assert.assertSame(failure, assertActivationRejected(engine, load));
            Assert.assertArrayEquals(new Throwable[]{secondary}, failure.getSuppressed());
            Assert.assertTrue(old.isDisposed());
            Assert.assertNull(engine.getActiveSceneMeta());
            Assert.assertNull(engine.getActiveHud());
            engine.loadScene("D");
            assertAttached(engine, "hud/b");
        } finally {
            engine.dispose();
        }
        Assert.assertEquals(1, released[0]);
    }

    @Test
    public void missingHudServiceOrEnvironmentCannotPublishTheCandidate() throws Exception {
        PixscapeEngine engine = sceneHudFixture().engine;
        HudScreenRuntime service = engine.hudScreenRuntime();
        try {
            for (boolean missingService : new boolean[]{true, false}) {
                SceneLoadHandle load = beforeDefaultActivation(engine);
                SceneAvailabilityPlan plan = (SceneAvailabilityPlan) get(engine, "pendingSceneAvailability");
                HudResources resources = plan.hudResources();
                if (missingService) {
                    set(engine, "hudScreenRuntime", null);
                } else {
                    plan.releaseHudResources();
                }
                while (!load.isFailed() && !load.isReady()) {
                    load.update();
                }
                Assert.assertTrue(load.isFailed());
                Assert.assertEquals(SceneLoadPhase.RUNTIME, load.phase());
                Assert.assertSame(load.failure(), engine.getLastHudFailure());
                Assert.assertTrue(load.failure().getMessage().contains(missingService ? "service" : "environment"));
                Assert.assertNull(engine.getActiveSceneMeta());
                Assert.assertNull(engine.getWorld());
                Assert.assertNull(engine.getActiveHud());
                Assert.assertTrue(resources.isDisposed());
                set(engine, "hudScreenRuntime", service);
                engine.loadScene("D");
                assertAttached(engine, "hud/b");
            }
        } finally {
            set(engine, "hudScreenRuntime", service);
            engine.dispose();
        }
    }

    @Test
    public void sceneWithoutDefaultCannotIgnoreFailureToHideOldScreen() throws Exception {
        PixscapeEngine engine = sceneHudFixture().engine;
        try {
            engine.loadScene("A");
            SceneAvailabilityPlan oldPlan = (SceneAvailabilityPlan) get(engine, "activeSceneAvailability");
            HudResources oldResources = oldPlan.hudResources();
            ActiveHudScreen old = engine.hudScreenRuntime().show("a");
            RuntimeException failure = new IllegalStateException("Cannot retire old HUD");
            selectedSkin((HudResources) get(old, "resources")).add("probe", (com.badlogic.gdx.utils.Disposable) () -> {
                throw failure;
            }, com.badlogic.gdx.utils.Disposable.class);
            engine.config().getSceneMeta("D").defaultHudScreenId = null;
            Assert.assertSame(failure, Assert.assertThrows(RuntimeException.class, () -> engine.loadScene("D")));
            Assert.assertTrue(old.isDisposed());
            Assert.assertTrue(oldResources.isDisposed());
            Assert.assertNull(engine.getLastHudFailure());
            Assert.assertNull(engine.getActiveHud());
            Assert.assertNull(engine.getWorld());
            Assert.assertNull(engine.getActiveSceneMeta());
            engine.loadScene("D");
            Assert.assertNotNull(engine.getActiveSceneMeta());
            Assert.assertNull(engine.getActiveHud());
        } finally {
            engine.dispose();
        }
    }

    private static SceneLoadHandle beforeDefaultActivation(PixscapeEngine engine) throws Exception {
        SceneLoadHandle load = engine.beginLoadScene("A");
        while (load.phase() != SceneLoadPhase.RUNTIME && !load.isFailed() && !load.isReady()) {
            load.update();
        }
        while (load.phase() == SceneLoadPhase.RUNTIME && (Integer) get(load, "runtimeStep") < 4 && !load.isFailed()) {
            load.update();
        }
        Assert.assertFalse(String.valueOf(load.failure()), load.isFailed());
        Assert.assertEquals(SceneLoadPhase.RUNTIME, load.phase());
        Assert.assertNull(engine.getActiveSceneMeta());
        Assert.assertNull(engine.getActiveHud());
        return load;
    }

    private static Throwable assertActivationRejected(PixscapeEngine engine, SceneLoadHandle load) throws Exception {
        SceneAvailabilityPlan plan = (SceneAvailabilityPlan) get(engine, "pendingSceneAvailability");
        HudResources prepared = plan.hudResources();
        Assert.assertNotNull(prepared);
        Assert.assertFalse(prepared.isDisposed());
        float progress = load.progress();
        while (!load.isFailed() && !load.isReady()) {
            load.update();
            Assert.assertTrue(load.progress() >= progress);
            progress = load.progress();
        }
        Throwable cause = engine.getLastHudFailure();
        Assert.assertNotNull(cause);
        Assert.assertTrue("prepared HUD activation failed: " + cause + ", ready=" + load.isReady()
                + ", phase=" + load.phase() + ", progress=" + progress, load.isFailed());
        Assert.assertFalse(load.isReady());
        Assert.assertSame(cause, load.failure());
        Assert.assertTrue(progress < 1f);
        Assert.assertEquals(SceneLoadPhase.RUNTIME, load.phase());
        load.update();
        load.update();
        Assert.assertEquals(progress, load.progress(), 0f);
        Assert.assertSame(cause, load.failure());
        Assert.assertNull(engine.getWorld());
        Assert.assertNull(engine.getActiveSceneMeta());
        Assert.assertNull(engine.getActiveHud());
        Assert.assertNull(engine.hudScreenRuntime().activeScreen());
        Assert.assertFalse(engine.getHudInputProcessor().keyDown(1));
        Assert.assertNull(get(engine, "drawing"));
        Assert.assertNull(get(engine, "activeSceneAvailability"));
        Assert.assertNull(get(engine, "pendingSceneAvailability"));
        Assert.assertEquals(false, get(engine, "sceneLoaded"));
        Assert.assertTrue(prepared.isDisposed());
        return cause;
    }

    @Test
    public void rootlessV1HasNoEnvironmentAndLayoutOnlyV1IgnoresUnusedSkin() throws Exception {
        EngineFixture fixture = sceneHudFixture();
        PixscapeEngine engine = fixture.engine;
        try {
            engine.config().getSceneMeta("A").defaultHudScreenId = null;
            engine.loadScene("A");
            Assert.assertNull(((SceneAvailabilityPlan) get(engine, "activeSceneAvailability")).hudResources());
            Assert.assertNull(engine.hudScreenRuntime().activeScreen());
            fixture.projectDir.child("hud/b.json").writeString(hudDocument(), false);
            fixture.projectDir.child("hud/b.hudscreen").writeString("{\"schemaVersion\":1,"
                    + "\"documentId\":\"hud/b.json\",\"skinId\":\"ui/absent.json\",\"atlasId\":\"ui/absent.atlas\"}", false);
            engine.loadScene("D");
            ActiveHudScreen b = engine.hudScreenRuntime().activeScreen();
            Assert.assertNotNull(String.valueOf(engine.getLastHudFailure()), b);
            Assert.assertEquals(ActiveHudScreen.ResourceOwnership.BORROWED, b.resourceOwnership());
            Assert.assertTrue(((SceneAvailabilityPlan) get(engine, "activeSceneAvailability")).hudResources().skinIds().isEmpty());
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void v1DefaultActorFailureRejectsPreparedScene() throws Exception {
        EngineFixture fixture = sceneHudFixture();
        PixscapeEngine engine = fixture.engine;
        fixture.projectDir.child("ui/game.json").writeString(
                "{\"LabelStyle\":{\"broken\":{}}}", false);
        fixture.projectDir.child("hud/a.json").writeString(
                "{\"schemaVersion\":2,\"root\":{\"id\":\"label\",\"kind\":\"LABEL\","
                        + "\"label\":{\"text\":\"HUD\",\"styleName\":\"broken\"},\"children\":[]}}", false);
        try {
            Throwable cause = assertActivationRejected(engine, beforeDefaultActivation(engine));
            Assert.assertTrue(cause instanceof HudDocumentValidationException);
            Assert.assertEquals(HudDocumentValidationException.Phase.RESOURCE_AWARE,
                    ((HudDocumentValidationException) cause).phase());
            Assert.assertTrue(cause.getMessage().contains("broken"));
        } finally {
            engine.dispose();
        }
        Assert.assertNull(engine.getLastHudFailure());
    }

    private static void assertHudPreparationFailurePreservesA(PixscapeEngine engine, World worldA,
                                                              ActiveHudScreen a, HudResources environmentA) {
        SceneLoadHandle failed = engine.beginLoadScene("D");
        while (!failed.isFailed() && !failed.isReady()) failed.update();
        Assert.assertTrue(failed.isFailed());
        Assert.assertEquals(SceneLoadPhase.FILES, failed.phase());
        Assert.assertSame(worldA, engine.getWorld());
        Assert.assertEquals("A", engine.getActiveSceneMeta().name);
        Assert.assertSame(a, engine.hudScreenRuntime().activeScreen());
        Assert.assertFalse(a.isDisposed());
        Assert.assertSame(a.materializedHud(), engine.getActiveHud());
        Assert.assertSame(engine.hudScreenRuntime().inputProcessor(), engine.getHudInputProcessor());
        Assert.assertNotNull(engine.getActiveHud().root().getStage());
        Assert.assertNull(engine.getLastHudFailure());
        Assert.assertFalse(environmentA.isDisposed());
    }

    private static EngineFixture sceneHudFixture() throws Exception {
        EngineFixture fixture = createEngineFixture();
        HudResourcesTest.writeHudFiles(fixture.projectDir);
        fixture.projectDir.child("hud").mkdirs();
        for (String id : new String[]{"a", "b"}) {
            writeHudScreen(fixture.projectDir, id, "hud/" + id + ".json");
            fixture.projectDir.child("hud/" + id + ".json").writeString(
                    "{\"schemaVersion\":2,\"root\":{\"id\":\"label\",\"kind\":\"LABEL\","
                            + "\"label\":{\"text\":\"HUD\",\"styleName\":\"hud-title\"},\"children\":[]}}", false);
        }
        copySceneHud(fixture.projectDir, "a");
        copySceneHud(fixture.projectDir, "d");
        fixture.config.getSceneMeta("A").defaultHudScreenId = "hud/a";
        fixture.config.getSceneMeta("D").defaultHudScreenId = "hud/b";
        return fixture;
    }

    private static void copySceneHud(FileHandle project, String tag) {
        FileHandle scene = project.child("atlases/hud/" + tag);
        scene.mkdirs();
        project.child("ui/game.atlas").copyTo(scene.child("hud.atlas"));
        project.child("ui/page-a.png").copyTo(scene.child("page-a.png"));
        project.child("ui/page-b.png").copyTo(scene.child("page-b.png"));
    }

    private static HudSession hudSession(ActiveHudScreen active) throws Exception {
        Method method = ActiveHudScreen.class.getDeclaredMethod("session");
        method.setAccessible(true);
        return (HudSession) method.invoke(active);
    }

    private static com.badlogic.gdx.scenes.scene2d.ui.Skin selectedSkin(HudResources environment) throws Exception {
        Object selected = environment.select("ui/game.json");
        Method method = selected.getClass().getDeclaredMethod("skin");
        method.setAccessible(true);
        return (com.badlogic.gdx.scenes.scene2d.ui.Skin) method.invoke(selected);
    }

    private static void writeHudScreen(FileHandle project, String name, String documentId) {
        project.child("hud/" + name + ".hudscreen").writeString(
                "{\"schemaVersion\":1,\"documentId\":\"" + documentId + "\","
                        + "\"skinId\":\"ui/game.json\",\"atlasId\":\"ui/game.atlas\","
                        + "\"textureProfileId\":\"" + HudTextureProfile.DEFAULT_ID + "\"}",
                false, "UTF-8");
    }

    private static String hudDocument() {
        return "{\"schemaVersion\":2,\"root\":{\"id\":\"root\","
                + "\"kind\":\"GROUP\",\"children\":[]}}";
    }

    static EngineFixture createEngineFixture() throws Exception {
        GdxNativesLoader.load();

        File directory = Files.createTempDirectory(
                "pixscape-engine-fail-closed-").toFile();
        directory.deleteOnExit();
        FileHandle userRoot = new FileHandle(directory);
        FileHandle projectDir =
                userRoot.child(PixscapeEngine.RUNTIME_DIR_NAME);
        projectDir.mkdirs();
        FileHandle scenesDir = projectDir.child("scenes");
        scenesDir.mkdirs();
        FileHandle gameObjectsDir = projectDir.child("gameobjects");
        gameObjectsDir.mkdirs();
        FileHandle effectsDir = projectDir.child("effects");
        effectsDir.mkdirs();

        projectDir.child("project.json").writeString(
                projectJson(), false, "UTF-8");
        for (String tag : new String[]{"a", "b", "c", "d"}) {
            projectDir.child("atlases").child(tag + ".atlas").writeString("", false);
        }
        writeScene(scenesDir.child("a.json"), false, false);
        writeScene(scenesDir.child("b.json"), true, false);
        writeScene(scenesDir.child("c.json"), false, true);
        writeLinkedScene(scenesDir.child("d.json"));
        writeEmptyGameObject(gameObjectsDir.child("declared.gameobject"));
        writeEmptyEffect(effectsDir.child("declared.p"));

        final CountingAssetManager[] createdManager = new CountingAssetManager[1];
        PixscapeEngine engine = new PixscapeEngine(new PixscapeEngine.AssetManagerFactory() {
            @Override
            public AssetManager create(FileHandleResolver resolver) {
                CountingAssetManager manager = new CountingAssetManager(resolver);
                createdManager[0] = manager;
                return manager;
            }
        });
        disableRendering(engine);
        CandidateWorldProbe worldProbe = new CandidateWorldProbe();
        engine.setConfigurationCustomizer(builder ->
                builder.with(new CandidateWorldProbeSystem(worldProbe)));
        engine.loadProject(userRoot);

        projectDir = engine.runtimeProjectDir();
        RuntimeConfig config = engine.config();
        SceneMetaRuntime sceneA = config.getSceneMeta("A");
        NoOpAtlasRuntimeService atlasService =
                new NoOpAtlasRuntimeService();
        NoOpMetricsBatch metricsBatch = new NoOpMetricsBatch();
        engine.getMetricsBatch().close();
        engine.getAtlasRuntimeService().unloadAll();
        set(engine, "metricsBatch", metricsBatch);
        set(engine, "atlasRuntimeService", atlasService);

        return new EngineFixture(
                engine, config, sceneA, projectDir, atlasService,
                metricsBatch, worldProbe, createdManager[0]);
    }

    private static String projectJson() {
        return "{"
                + "\"projectFileName\":\"test-project.json\","
                + "\"version\":\"1\","
                + "\"currentSceneName\":\"A\","
                + "\"scenes\":{"
                + "\"A\":{"
                + "\"sceneSchemaVersion\":8,"
                + "\"name\":\"A\","
                + "\"file\":\"a.json\","
                + "\"nextEntityStableId\":8,"
                + "\"nextPhysicsShapeId\":1,"
                + "\"runtimeAvailability\":{"
                + "\"gameObjects\":[\"declared\"],"
                + "\"particles\":[\"declared.p\"]}"
                + "},"
                + "\"B\":{"
                + "\"sceneSchemaVersion\":8,"
                + "\"name\":\"B\","
                + "\"file\":\"b.json\","
                + "\"nextEntityStableId\":10,"
                + "\"nextPhysicsShapeId\":1,"
                + "\"physicsEnabled\":true,"
                + "\"pixelsPerMeter\":64,"
                + "\"gravityX\":1,"
                + "\"gravityY\":-3,"
                + "\"doSleep\":false"
                + "},"
                + "\"C\":{"
                + "\"sceneSchemaVersion\":8,"
                + "\"name\":\"C\","
                + "\"file\":\"c.json\","
                + "\"nextEntityStableId\":10,"
                + "\"nextPhysicsShapeId\":2,"
                + "\"physicsEnabled\":true"
                + "},"
                + "\"D\":{"
                + "\"sceneSchemaVersion\":8,"
                + "\"name\":\"D\","
                + "\"file\":\"d.json\","
                + "\"nextEntityStableId\":12,"
                + "\"nextPhysicsShapeId\":32,"
                + "\"physicsEnabled\":true,"
                + "\"pixelsPerMeter\":64,"
                + "\"tileWidth\":16,"
                + "\"tileHeight\":16,"
                + "\"chunkSize\":4,"
                + "\"tiledProjection\":\"ORTHO\""
                + "}"
                + "}}";
    }

    private static void writeScene(
            FileHandle file,
            boolean duplicateIds,
            boolean invalidLinkedShape)
            throws Exception {
        World source = new World(new WorldConfiguration()
                .setSystem(new WorldSerializationManager()));
        try {
            int first = source.create();
            PixscapeIdentityComponent identity =
                    source.getMapper(PixscapeIdentityComponent.class)
                            .create(first);
            identity.stableId = duplicateIds || invalidLinkedShape ? 9 : 7;
            identity.name = invalidLinkedShape
                    ? "invalid-linked"
                    : duplicateIds ? "invalid-a" : "hero";
            if (!duplicateIds && !invalidLinkedShape) {
                PixscapeTagComponent tags =
                        source.getMapper(PixscapeTagComponent.class)
                                .create(first);
                tags.tags.add("hero");
            }

            if (duplicateIds) {
                int second = source.create();
                PixscapeIdentityComponent duplicate =
                        source.getMapper(PixscapeIdentityComponent.class)
                                .create(second);
                duplicate.stableId = 9;
                duplicate.name = "invalid-b";
            }

            if (invalidLinkedShape) {
                PhysicsShapesComponent shapes =
                        source.getMapper(PhysicsShapesComponent.class)
                                .create(first);
                PhysicsShapeData linked = new PhysicsShapeData();
                linked.physicsShapeId = 1;
                linked.spatialBlockId = 7;
                shapes.shapes.add(linked);
            }

            int sceneLayer = source.create();
            source.getMapper(LayerComponent.class).create(sceneLayer).layerIndex = 0;
            PixscapeIdentityComponent layerIdentity = source.getMapper(PixscapeIdentityComponent.class).create(sceneLayer);
            layerIdentity.stableId = 1;
            layerIdentity.name = "Default layer";

            source.process();
            WorldSerializationManager serialization =
                    source.getSystem(WorldSerializationManager.class);
            serialization.setSerializer(new JsonArtemisSerializer(source));
            SaveFileFormat format = new SaveFileFormat(
                    source.getAspectSubscriptionManager()
                            .get(com.artemis.Aspect.all()).getEntities());
            try (OutputStream output = file.write(false)) {
                serialization.save(output, format);
            }
        } finally {
            source.dispose();
        }
    }

    private static void writeLinkedScene(FileHandle file) throws Exception {
        World source = new World(new WorldConfiguration()
                .setSystem(new WorldSerializationManager()));
        try {
            int host = source.create();
            LayerComponent hostLayer = source.getMapper(LayerComponent.class).create(host);
            hostLayer.layerIndex = 0;
            int owner = source.create();
            EntityIndexComponent ownerIndex = source.getMapper(
                    EntityIndexComponent.class).create(owner);
            ownerIndex.layerIndex = 0;
            ownerIndex.zIndex = 0;
            PixscapeIdentityComponent identity = source.getMapper(
                    PixscapeIdentityComponent.class).create(owner);
            identity.stableId = 11;
            identity.name = "linked-spatial-body";
            TransformComponent transform = source.getMapper(
                    TransformComponent.class).create(owner);
            transform.x = 24f;
            transform.y = -12f;
            // Tiled grids support translation only; their managed collision owner follows that pose.
            transform.rotationRad = 0f;

            TiledLayerComponent tiled = source.getMapper(
                    TiledLayerComponent.class).create(owner);
            tiled.projection = TiledProjection.ISO;
            tiled.tileWidth = 64;
            tiled.tileHeight = 32;
            tiled.mapWidthCells = 20;
            tiled.mapHeightCells = 20;
            tiled.chunkSize = 8;
            tiled.originX = 5f;
            tiled.originY = 7f;

            SpatialBlocksComponent blocks = source.getMapper(
                    SpatialBlocksComponent.class).create(owner);
            blocks.nextSpatialBlockId = 8;
            SpatialBlockData block = new SpatialBlockData();
            block.id = 7;
            block.structureId = 1;
            block.x = 2f;
            block.y = 3f;
            block.width = 2f;
            block.depth = 3f;
            block.altitude = 4f;
            blocks.blocks.add(block);

            source.getMapper(PhysicsBodyComponent.class).create(owner);
            PhysicsShapesComponent shapes = source.getMapper(
                    PhysicsShapesComponent.class).create(owner);
            PhysicsShapeData linked = new PhysicsShapeData();
            linked.physicsShapeId = 31;
            linked.spatialBlockId = 7;
            shapes.shapes.add(linked);

            source.process();
            WorldSerializationManager serialization =
                    source.getSystem(WorldSerializationManager.class);
            serialization.setSerializer(new JsonArtemisSerializer(source));
            SaveFileFormat format = new SaveFileFormat(
                    source.getAspectSubscriptionManager()
                            .get(com.artemis.Aspect.all()).getEntities());
            try (OutputStream output = file.write(false)) {
                serialization.save(output, format);
            }
        } finally {
            source.dispose();
        }
    }

    private static void writeEmptyGameObject(FileHandle file) throws Exception {
        GameObjectAsset asset = new GameObjectAsset();
        asset.rootSourceEntityId = 1;
        GameObjectAsset.GameObjectEntityData root =
                new GameObjectAsset.GameObjectEntityData();
        root.sourceEntityId = 1;
        root.transform = new GameObjectAsset.TransformData();
        root.transform.scaleX = 1f;
        root.transform.scaleY = 1f;
        root.gameObject = new GameObjectAsset.GameObjectData();
        asset.entities.add(root);
        GameObjectAsset.GameObjectEntityData child =
                new GameObjectAsset.GameObjectEntityData();
        child.sourceEntityId = 2;
        child.parentSourceEntityId = 1;
        child.transform = new GameObjectAsset.TransformData();
        child.transform.x = 5f;
        child.transform.y = 6f;
        child.transform.scaleX = 1f;
        child.transform.scaleY = 1f;
        child.identity = new GameObjectAsset.IdentityData();
        child.identity.name = "child";
        asset.entities.add(child);
        new GameObjectAssetLoader().save(file, asset);
    }

    private static void writeEmptyEffect(FileHandle file) throws Exception {
        ParticleEffect effect = new ParticleEffect();
        effect.getEmitters().add(new ParticleEmitter());
        StringWriter writer = new StringWriter();
        effect.save(writer);
        file.writeString(writer.toString(), false, "UTF-8");
    }

    private static void apply(
            PixscapeEngine engine, SceneMetaRuntime meta, boolean activate)
            throws Exception {
        Method method = PixscapeEngine.class.getDeclaredMethod(
                "applyPhysicsFromScene", SceneMetaRuntime.class, boolean.class);
        method.setAccessible(true);
        method.invoke(engine, meta, activate);
    }

    private static void set(Object target, String name, Object value)
            throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Object defaultValue(Class<?> type) {
        if (type == Boolean.TYPE) return false;
        if (type == Byte.TYPE) return (byte) 0;
        if (type == Short.TYPE) return (short) 0;
        if (type == Character.TYPE) return (char) 0;
        if (type == Integer.TYPE) return 0;
        if (type == Long.TYPE) return 0L;
        if (type == Float.TYPE) return 0f;
        if (type == Double.TYPE) return 0d;
        return null;
    }

    private static Object glDefaultValue(
            String methodName, Object[] args, Class<?> returnType,
            int[] nextHandle) {
        if ("glCreateShader".equals(methodName)
                || "glCreateProgram".equals(methodName)
                || "glGenTexture".equals(methodName)
                || "glGenBuffer".equals(methodName)
                || "glGenVertexArray".equals(methodName)) {
            return nextHandle[0]++;
        }
        if ("glGetShaderiv".equals(methodName)
                && args != null && args.length >= 3) {
            ((java.nio.IntBuffer) args[2]).put(0, 1);
            return null;
        }
        if ("glGetIntegerv".equals(methodName)
                && args != null && args.length >= 2) {
            int parameter = (Integer) args[0];
            int value = parameter == GL30.GL_MAX_ARRAY_TEXTURE_LAYERS ? 16
                    : parameter == GL20.GL_MAX_TEXTURE_IMAGE_UNITS
                    || parameter == GL20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS ? 16 : 4096;
            ((java.nio.IntBuffer) args[1]).put(0, value);
            return null;
        }
        if ("glGetProgramiv".equals(methodName)
                && args != null && args.length >= 3) {
            int parameter = (Integer) args[1];
            int value = parameter == GL20.GL_LINK_STATUS
                    || parameter == GL20.GL_VALIDATE_STATUS ? 1
                    : parameter == GL20.GL_ACTIVE_ATTRIBUTES ? HUD_ATTRIBUTES.length
                    : parameter == GL20.GL_ACTIVE_UNIFORMS ? HUD_UNIFORMS.length : 0;
            ((java.nio.IntBuffer) args[2]).put(0, value);
            return null;
        }
        if ("glGetActiveAttrib".equals(methodName)) {
            return HUD_ATTRIBUTES[(Integer) args[1]];
        }
        if ("glGetActiveUniform".equals(methodName)) {
            return HUD_UNIFORMS[(Integer) args[1]];
        }
        if ("glGetAttribLocation".equals(methodName)
                || "glGetUniformLocation".equals(methodName)) return 1;
        if (methodName.startsWith("glGen")
                && args != null && args.length >= 2
                && args[1] instanceof java.nio.IntBuffer) {
            java.nio.IntBuffer handles = (java.nio.IntBuffer) args[1];
            int count = (Integer) args[0];
            for (int i = 0; i < count; i++) {
                handles.put(i, nextHandle[0]++);
            }
            return null;
        }
        if ("glCheckFramebufferStatus".equals(methodName)) {
            return GL20.GL_FRAMEBUFFER_COMPLETE;
        }
        return defaultValue(returnType);
    }

    static final class EngineFixture {
        final PixscapeEngine engine;
        private final RuntimeConfig config;
        final SceneMetaRuntime sceneA;
        final FileHandle projectDir;
        private final AtlasRuntimeService atlasService;
        private final MetricsBatch metricsBatch;
        private final CandidateWorldProbe worldProbe;
        private final CountingAssetManager assetManager;

        private EngineFixture(
                PixscapeEngine engine,
                RuntimeConfig config,
                SceneMetaRuntime sceneA,
                FileHandle projectDir,
                AtlasRuntimeService atlasService,
                MetricsBatch metricsBatch,
                CandidateWorldProbe worldProbe,
                CountingAssetManager assetManager) {
            this.engine = engine;
            this.config = config;
            this.sceneA = sceneA;
            this.projectDir = projectDir;
            this.atlasService = atlasService;
            this.metricsBatch = metricsBatch;
            this.worldProbe = worldProbe;
            this.assetManager = assetManager;
        }
    }

    private static final class CountingAssetManager extends AssetManager {
        private int loadCalls;

        private CountingAssetManager(FileHandleResolver resolver) {
            super(resolver);
        }

        @Override
        public synchronized <T> void load(
                String fileName, Class<T> type, AssetLoaderParameters<T> parameters) {
            loadCalls++;
            super.load(fileName, type, parameters);
        }
    }

    private static final class CandidateWorldProbe {
        private int buildCount;
        private int processCount;
        private World latestWorld;
    }

    private static final class CandidateWorldProbeSystem extends BaseSystem {
        private final CandidateWorldProbe probe;

        private CandidateWorldProbeSystem(CandidateWorldProbe probe) {
            this.probe = probe;
        }

        @Override
        protected void initialize() {
            probe.buildCount++;
            probe.latestWorld = world;
        }

        @Override
        protected void processSystem() {
            probe.processCount++;
        }
    }

    private static final class NoOpAtlasRuntimeService
            extends AtlasRuntimeService {
        @Override
        public float advanceNative(String tag, TextureAtlas.TextureAtlasData colors, TextureAtlas.TextureAtlasData normals,
                                   games.pixscape.runtime.tiled.profile.RuntimeTilesetProfiles profiles) {
            return 1f;
        }

        @Override
        public boolean hasCatalogue(String tag) {
            return true;
        }

        @Override
        public TextureArrayBundle getOrBuildBundle(String tag) {
            return null;
        }
    }

    private static final class NoOpMetricsBatch implements MetricsBatch {
        @Override
        public void abort() {
            // This fixture never queues GPU work.
        }

        @Override
        public void begin(Matrix4 combined, RenderStats stats) {
        }

        @Override
        public void setShader(ShaderProgram shader, RenderStats stats) {
        }

        @Override
        public void setBlendMode(
                boolean enabled, int sfactor, int dfactor,
                RenderStats stats) {
        }

        @Override
        public void setColor(float r, float g, float b, float a) {
        }

        @Override
        public void draw(
                int textureHandle,
                float x1, float y1, float x2, float y2,
                float x3, float y3, float x4, float y4,
                float u, float v, float u2, float v2,
                RenderStats stats) {
        }

        @Override
        public void flush(RenderStats stats) {
        }

        @Override
        public void end(RenderStats stats) {
        }

        @Override
        public void close() {
        }
    }
}
