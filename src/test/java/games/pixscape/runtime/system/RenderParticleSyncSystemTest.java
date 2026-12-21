package games.pixscape.runtime.system;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.ObjectMap;
import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.loading.SceneLoadingInvocationStrategy;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.VfxAdmission;
import games.pixscape.runtime.api.ParticleFacade;
import games.pixscape.runtime.api.ParticleRef;
import games.pixscape.runtime.api.ParticleSource.Parameter;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.engine.PixscapeEngine;
import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.particle.ParticleEffectPool;
import games.pixscape.runtime.particle.ParticleEmitter;
import games.pixscape.runtime.render.BlendMode;
import games.pixscape.runtime.render.VfxRenderState;
import games.pixscape.runtime.service.AtlasRuntimeService;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

public class RenderParticleSyncSystemTest {

    @Test
    public void noEmittersSkipLayerVisitsButStillClearFrame() {
        VfxRenderState state = new VfxRenderState(8);
        RenderParticleSyncSystem particles = new RenderParticleSyncSystem(
                state, new OrthographicCamera(), 0, new AtlasRuntimeService(), null);
        int[] visits = {0};
        particles.setLayerVisitObserver(() -> visits[0]++);
        World world = new World(new WorldConfigurationBuilder().with(particles).build());
        try {
            for (int i = 0; i < 1000; i++) {
                world.getMapper(LayerComponent.class).create(world.create()).layerIndex = i;
            }
            for (int i = 0; i < 100; i++) {
                state.activeCount = 1;
                world.process();
                Assert.assertEquals(0, state.activeCount);
            }
            Assert.assertEquals("No particle consumes layer visibility", 0, visits[0]);
        } finally {
            world.dispose();
        }
    }

    @Test
    public void firstEmitterAfterIdleFramesReadsCurrentLayersAndRemovalStopsVisits() throws Exception {
        RenderParticleSyncSystem particles = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0, new AtlasRuntimeService(), null);
        int[] visits = {0};
        particles.setLayerVisitObserver(() -> visits[0]++);
        World world = new World(new WorldConfigurationBuilder().with(particles).build());
        ParticleEffectPool pool = new ParticleEffectPool(new ParticleEffect(), 0, 4);
        ParticlePoolFixture.put(particles, "main", "empty.p", pool);
        try {
            int layer = world.create();
            world.getMapper(LayerComponent.class).create(layer).layerIndex = 4;
            VisibilityComponent visible = world.getMapper(VisibilityComponent.class).create(layer);
            visible.visible = true;
            world.process();
            visible.visible = false; // Direct authored edits while there are no consumers.
            world.process();
            Assert.assertEquals(0, visits[0]);
            int entity = world.create();
            world.getMapper(TransformComponent.class).create(entity);
            world.getMapper(EntityIndexComponent.class).create(entity).layerIndex = 4;
            ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class).create(entity);
            emitter.effectPath = "empty.p";
            emitter.atlasTag = "main";
            world.process();
            Assert.assertEquals(1, visits[0]);
            Assert.assertFalse(particles.isLayerVisible(entity));
            visible.visible = true;
            world.process();
            Assert.assertEquals(2, visits[0]);
            Assert.assertTrue(particles.isLayerVisible(entity));
            IntMap<ParticleEffectPool.PooledEffect> effects = field(particles, "effects");
            Assert.assertNotNull(effects.get(entity));
            world.delete(entity);
            world.process();
            Assert.assertEquals(2, visits[0]);
            Assert.assertNull(effects.get(entity));
            Assert.assertEquals(1, pool.getFree());
        } finally {
            world.dispose();
        }
    }

    private Application previousApp;

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Before
    public void installApplication() {
        previousApp = Gdx.app;
        Gdx.app = (Application) Proxy.newProxyInstance(
                Application.class.getClassLoader(),
                new Class<?>[]{Application.class},
                (proxy, method, args) -> null);
    }

    @After
    public void restoreApplication() {
        Gdx.app = previousApp;
    }

    @Test
    public void particleContractsDoNotExposeLocalSpace() {
        try {
            ParticleEmitterComponent.class.getDeclaredField("localSpace");
            Assert.fail("ParticleEmitterComponent must not expose localSpace");
        } catch (NoSuchFieldException expected) {
            // Expected: particles always follow Transform.x/y.
        }

        Method[] methods = ParticleFacade.class.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Assert.assertNotEquals("setLocalSpace", methods[i].getName());
        }
    }

    @Test
    public void ambientApiIsPerInstanceAndDoesNotChangePlayback() throws Exception {
        World world = new World(new WorldConfigurationBuilder().build());
        try {
            int a = world.create(), b = world.create();
            world.process();
            PixscapeEngine engine = new PixscapeEngine();
            setField(engine, "world", world);
            ParticleFacade first = engine.api().entities().ofEntityId(a).particles();
            ParticleFacade second = engine.api().entities().ofEntityId(b).particles();
            Assert.assertFalse(first.isIgnoringAmbientLighting());
            Assert.assertFalse(first.exists());
            first.setIgnoreAmbientLighting(true);
            Assert.assertTrue(first.isIgnoringAmbientLighting());
            Assert.assertFalse(second.isIgnoringAmbientLighting());
            Assert.assertFalse(second.exists());
            ParticleEmitterComponent c = world.getMapper(ParticleEmitterComponent.class).get(a);
            Assert.assertTrue(c.autoStart);
            Assert.assertTrue(c.looping);
            Assert.assertFalse(c.restartRequested);
            first.setIgnoreAmbientLighting(false);
            Assert.assertFalse(first.isIgnoringAmbientLighting());
        } finally {
            world.dispose();
        }
    }

    @Test
    public void positionsEffectAtTransformPositionIgnoringOrigin() {
        CapturingParticleEffect effect = new CapturingParticleEffect();
        TransformComponent transform = new TransformComponent();
        transform.x = 12f;
        transform.y = -7f;
        transform.originX = 100f;
        transform.originY = 200f;

        RenderParticleSyncSystem.positionEffect(effect, transform);

        Assert.assertEquals(12f, effect.x, 0f);
        Assert.assertEquals(-7f, effect.y, 0f);
    }

    @Test
    public void completedParticleDeletesItsDependentJoint() throws Exception {
        RenderParticleSyncSystem particles = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0, new AtlasRuntimeService(), null);
        World world = new World(new WorldConfigurationBuilder()
                .with(new DirtyTrackerSystem(16), new Box2dSyncSystem(null), particles).build());
        ParticlePoolFixture.put(particles, "main", "empty.p", new ParticleEffectPool(new ParticleEffect(), 0, 4));
        try {
            int entity = world.create(), other = world.create(), joint = world.create();
            world.getMapper(TransformComponent.class).create(entity);
            world.getMapper(games.pixscape.runtime.component.physics.PhysicsBodyComponent.class).create(entity);
            world.getMapper(games.pixscape.runtime.component.physics.PhysicsBodyComponent.class).create(other);
            var base = world.getMapper(games.pixscape.runtime.component.physics.PhysicsJointComponent.class).create(joint);
            base.aEid = entity;
            base.bEid = other;
            ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class).create(entity);
            emitter.effectPath = "empty.p";
            emitter.atlasTag = "main";
            emitter.autoRemoveWhenComplete = true;
            world.process();
            Assert.assertFalse(world.getEntityManager().isActive(entity));
            Assert.assertFalse(world.getEntityManager().isActive(joint));
            Assert.assertTrue(world.getEntityManager().isActive(other));
        } finally {
            world.dispose();
        }
    }

    @Test
    public void completedParticlesUnlinkAfterHierarchyAndReturnTheirEffectOnlyOnce() throws Exception {
        GameObjectHierarchySystem hierarchy = new GameObjectHierarchySystem();
        RenderParticleSyncSystem particles = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0, new AtlasRuntimeService(), null);
        World world = new World(new WorldConfigurationBuilder()
                .with(new DirtyTrackerSystem(16), hierarchy, particles).build());
        ParticleEffectPool pool = new ParticleEffectPool(new ParticleEffect(), 0, 4);
        ParticlePoolFixture.put(particles, "main", "empty.p", pool);
        try {
            world.process();
            int rebuilds = hierarchy.rebuildCount();
            for (int i = 0; i < 3; i++) {
                int entity = world.create();
                world.getMapper(TransformComponent.class).create(entity);
                ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class).create(entity);
                emitter.effectPath = "empty.p";
                emitter.atlasTag = "main";
                emitter.autoRemoveWhenComplete = true;
                hierarchy.registerPreparedSpawn(entity);
                world.process(); // Particle completion deletes after the hierarchy system ran.
                Assert.assertFalse(world.getEntityManager().isActive(entity));
                Assert.assertFalse(hierarchy.worldTransforms().isResolved(entity));
                Assert.assertEquals(0, hierarchy.topology().traversalSize);
                Assert.assertEquals(1, pool.getFree());
                world.process();
                Assert.assertEquals(rebuilds, hierarchy.rebuildCount());
                Assert.assertEquals(1, pool.getFree());
            }
        } finally {
            world.dispose();
        }
    }

    @Test
    public void followsChangedTransformPosition() {
        CapturingParticleEffect effect = new CapturingParticleEffect();
        TransformComponent transform = new TransformComponent();
        transform.x = 1f;
        transform.y = 2f;
        RenderParticleSyncSystem.positionEffect(effect, transform);

        transform.x = 30f;
        transform.y = 40f;
        RenderParticleSyncSystem.positionEffect(effect, transform);

        Assert.assertEquals(30f, effect.x, 0f);
        Assert.assertEquals(40f, effect.y, 0f);
    }

    @Test
    public void layerVisibilityComesOnlyFromAuthoredSceneLayerEntities() {
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0, null, null);
        World world = new World(new WorldConfigurationBuilder().with(system).build());

        int sceneLayerEntity = world.create();
        LayerComponent sceneLayer = world.getMapper(LayerComponent.class).create(sceneLayerEntity);
        sceneLayer.layerIndex = 4;
        VisibilityComponent sceneVisibility = world.getMapper(VisibilityComponent.class).create(sceneLayerEntity);
        sceneVisibility.visible = false;

        int actorEntity = world.create();
        LayerComponent actorLayer = world.getMapper(LayerComponent.class).create(actorEntity);
        actorLayer.layerIndex = 4;
        world.getMapper(EntityIndexComponent.class).create(actorEntity).layerIndex = 4;
        VisibilityComponent actorVisibility = world.getMapper(VisibilityComponent.class).create(actorEntity);
        actorVisibility.visible = true;
        actorVisibility.inView = true;
        // Layer visibility is consumed while processing particle emitters.
        world.getMapper(TransformComponent.class).create(actorEntity);
        world.getMapper(ParticleEmitterComponent.class).create(actorEntity);

        world.process();

        Assert.assertFalse(system.isLayerVisible(actorEntity));
    }

    @Test
    public void particleControlsAreSampledPerEmitterAndPerPass() throws Exception {
        VfxRenderState state = new VfxRenderState(4);
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(state, new OrthographicCamera(), 0, null, null);
        ParticleOverridesComponent overrides = new ParticleOverridesComponent();
        overrides.sizeMul = 2f;
        overrides.alphaMul = .5f;
        overrides.tintRgba = 0xff0000ff;
        ParticleEffect template = new ParticleEffect();
        for (int i = 0; i < 3; i++) {
            template.getEmitters().add(new ParticleEmitter());
        }
        ParticleEffectPool pool = new ParticleEffectPool(template, 0, 1);
        ParticleEffectPool.PooledEffect effect = pool.obtain();
        for (int count = 0; count <= 2; count++) {
            ParticleEmitter emitter = effect.getEmitters().get(count);
            emitter.setMaxParticleCount(3);
            for (int i = 0; i < count; i++) {
                Sprite sprite = new Sprite();
                sprite.setBounds(i * 10, 0, 4, 8);
                emitter.getParticles()[i] = new ParticleEmitter.Particle(sprite);
                emitter.getActiveArray()[i] = true;
            }
        }
        effect.control(2, Parameter.SIZE, .5f, -1);
        effect.control(2, Parameter.ALPHA, .5f, -1);
        effect.control(2, null, 1, 0x00ff00ff);
        Method collect = collectionMethod();
        collect.invoke(system, effect, 0, 0, 17, overrides, false);
        Assert.assertEquals(3, state.activeCount);
        Assert.assertArrayEquals(new float[]{-2, 0, 10}, java.util.Arrays.copyOf(state.x1, 3), 0);
        Assert.assertEquals(-4, state.y1[0], 0);
        Assert.assertEquals(0, state.y1[2], 0);
        Assert.assertEquals(Color.toFloatBits(1f, 0f, 0f, .5f), state.colorPacked[0], 0);
        Assert.assertEquals(Color.toFloatBits(0f, 1f, 0f, .25f), state.colorPacked[1], 0);
        Assert.assertEquals(state.colorPacked[1], state.colorPacked[2], 0);

        state.clearFrame();
        effect.control(2, null, 1, -1);
        overrides.sizeMul = 1;
        overrides.tintRgba = 0x0000ffff;
        collect.invoke(system, effect, 0, 0, 17, overrides, false);
        Assert.assertEquals(11, state.x1[2], 0);
        Assert.assertEquals(Color.toFloatBits(0f, 0f, 1f, .25f), state.colorPacked[2], 0);

        effect.control(2, null, 1, 0x00ff00ff);
        effect.free();
        ParticleEffectPool.PooledEffect reused = pool.obtain();
        Assert.assertSame(effect, reused);
        ParticleEmitter last = reused.getEmitters().peek();
        Assert.assertEquals(-1, last.tint());
        Assert.assertEquals(1, last.opacity(), 0);
        Assert.assertEquals(1, last.sizeX(), 0);
        Assert.assertEquals(1, last.sizeY(), 0);
        reused.free();
    }

    @Test
    public void extractsEmitterBlendModesWithBatchEquivalentPrecedence() throws Exception {
        VfxRenderState vfxState = new VfxRenderState(4);
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                vfxState, new OrthographicCamera(), 0, null, null);

        assertExtractedBlend(system, vfxState, false, false, BlendMode.ALPHA);
        assertExtractedBlend(system, vfxState, true, false, BlendMode.ADDITIVE_ALPHA);
        assertExtractedBlend(system, vfxState, false, true, BlendMode.PREMULT_ALPHA);
        assertExtractedBlend(system, vfxState, true, true, BlendMode.PREMULT_ALPHA);
    }

    @Test
    public void synchronizesDirectAuthoredLoopingChangesToLiveEffect() throws Exception {
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                new AtlasRuntimeService(), null);
        World world = new World(new WorldConfigurationBuilder().with(system).build());
        ParticlePoolFixture.put(system, "main", "fire.p", particlePool(true));

        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        ParticleEmitterComponent authored = world.getMapper(ParticleEmitterComponent.class)
                .create(entity);
        authored.effectPath = "fire.p";
        authored.atlasTag = "main";
        authored.looping = true;
        world.process();

        IntMap<ParticleEffectPool.PooledEffect> effects = field(system, "effects");
        ParticleEffectPool.PooledEffect live = effects.get(entity);
        Assert.assertTrue(live.getEmitters().get(0).isContinuous());

        authored.looping = false;
        world.process();
        Assert.assertFalse(live.getEmitters().get(0).isContinuous());

        authored.looping = true;
        world.process();
        Assert.assertTrue(live.getEmitters().get(0).isContinuous());
        world.dispose();
    }

    @Test
    public void replacementAppliesLoopingWithoutInheritingPreviousCachedState() throws Exception {
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                new AtlasRuntimeService(), null);
        World world = new World(new WorldConfigurationBuilder().with(system).build());
        ParticlePoolFixture.put(system, "main", "a.p", particlePool(true));
        ParticlePoolFixture.put(system, "main", "b.p", particlePool(true));

        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        ParticleEmitterComponent authored = world.getMapper(ParticleEmitterComponent.class)
                .create(entity);
        authored.effectPath = "a.p";
        authored.atlasTag = "main";
        authored.looping = false;
        world.process();

        IntMap<ParticleEffectPool.PooledEffect> effects = field(system, "effects");
        ParticleEffectPool.PooledEffect previous = effects.get(entity);
        Assert.assertFalse(previous.getEmitters().get(0).isContinuous());

        authored.effectPath = "b.p";
        world.process();

        ParticleEffectPool.PooledEffect replacement = effects.get(entity);
        Assert.assertNotSame(previous, replacement);
        Assert.assertFalse(replacement.getEmitters().get(0).isContinuous());
        world.dispose();
    }

    @Test
    public void replacesLiveEffectAndReturnsPreviousEffectToItsPool() throws Exception {
        FileHandle effectsRoot = new FileHandle(temporaryFolder.newFolder("effects"));
        temporaryFolder.newFile("effects/a.p");
        temporaryFolder.newFile("effects/b.p");
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                new AtlasRuntimeService(), effectsRoot);
        World world = new World(new WorldConfigurationBuilder().with(system).build());
        PixscapeEngine engine = new PixscapeEngine();
        setField(engine, "world", world);

        ParticleEffectPool poolA = new ParticleEffectPool(new ParticleEffect(), 0, 4);
        ParticleEffectPool poolB = new ParticleEffectPool(new ParticleEffect(), 0, 4);
        ParticlePoolFixture.put(system, "atlas-a", "a.p", poolA);
        ParticlePoolFixture.put(system, "atlas-b", "b.p", poolB);

        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class).create(entity);
        emitter.effectPath = "a.p";
        emitter.atlasTag = "atlas-a";
        world.process();

        IntMap<ParticleEffectPool.PooledEffect> effects = field(system, "effects");
        ParticleEffectPool.PooledEffect liveA = effects.get(entity);
        Assert.assertNotNull(liveA);
        Assert.assertEquals(0, poolA.getFree());

        engine.api().entities().ofEntityId(entity).particles().setEffect("b.p", "atlas-b");
        emitter.playRequested = true;
        world.process();

        ParticleEffectPool.PooledEffect liveB = effects.get(entity);
        Assert.assertNotNull(liveB);
        Assert.assertNotSame(liveA, liveB);
        Assert.assertEquals(1, poolA.getFree());
        Assert.assertEquals(0, poolB.getFree());
        Assert.assertEquals("b.p", emitter.effectPath);
        Assert.assertEquals("atlas-b", emitter.atlasTag);
        Assert.assertFalse(emitter.playRequested);
    }

    @Test
    public void unavailableReplacementIsRejectedAndPreparedReplacementRecovers()
            throws Exception {
        FileHandle effectsRoot = new FileHandle(temporaryFolder.newFolder("recovery-effects"));
        temporaryFolder.newFile("recovery-effects/a.p");
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                new AtlasRuntimeService(), effectsRoot);
        World world = new World(new WorldConfigurationBuilder().with(system).build());
        PixscapeEngine engine = new PixscapeEngine();
        setField(engine, "world", world);

        ParticleEffectPool poolA = new ParticleEffectPool(new ParticleEffect(), 0, 4);
        ParticleEffectPool poolB = new ParticleEffectPool(new ParticleEffect(), 0, 4);
        ParticlePoolFixture.put(system, "atlas-a", "a.p", poolA);

        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class)
                .create(entity);
        emitter.effectPath = "a.p";
        emitter.atlasTag = "atlas-a";
        world.process();

        IntMap<ParticleEffectPool.PooledEffect> effects = field(system, "effects");
        IntMap<String> effectPaths = field(system, "effectPaths");
        IntMap<String> effectAtlasTags = field(system, "effectAtlasTags");
        ParticleEffectPool.PooledEffect liveA = effects.get(entity);

        Assert.assertThrows(IllegalStateException.class, () ->
                engine.api().entities().ofEntityId(entity).particles()
                        .setEffect("b.p", "atlas-b"));
        world.process();
        world.process();

        Assert.assertSame(liveA, effects.get(entity));
        Assert.assertEquals(0, poolA.getFree());
        Assert.assertEquals("a.p", emitter.effectPath);
        Assert.assertEquals("atlas-a", emitter.atlasTag);
        Assert.assertEquals("a.p", effectPaths.get(entity));
        Assert.assertEquals("atlas-a", effectAtlasTags.get(entity));

        ParticlePoolFixture.put(system, "atlas-b", "b.p", poolB);
        engine.api().entities().ofEntityId(entity).particles()
                .setEffect("b.p", "atlas-b");
        world.process();

        ParticleEffectPool.PooledEffect liveB = effects.get(entity);
        Assert.assertNotNull(liveB);
        Assert.assertNotSame(liveA, liveB);
        Assert.assertEquals(1, poolA.getFree());
        Assert.assertEquals(0, poolB.getFree());
        Assert.assertEquals("b.p", effectPaths.get(entity));
        Assert.assertEquals("atlas-b", effectAtlasTags.get(entity));
    }

    @Test
    public void unavailableAtlasReplacementPreservesLiveEffectAndIdentity()
            throws Exception {
        FileHandle effectsRoot = new FileHandle(temporaryFolder.newFolder("atlas-effects"));
        temporaryFolder.newFile("atlas-effects/a.p");
        temporaryFolder.newFile("atlas-effects/b.p");
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                new AtlasRuntimeService(), effectsRoot);
        World world = new World(new WorldConfigurationBuilder().with(system).build());
        PixscapeEngine engine = new PixscapeEngine();
        setField(engine, "world", world);

        ParticleEffectPool poolA = new ParticleEffectPool(new ParticleEffect(), 0, 4);
        ParticlePoolFixture.put(system, "atlas-a", "a.p", poolA);

        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class)
                .create(entity);
        emitter.effectPath = "a.p";
        emitter.atlasTag = "atlas-a";
        world.process();

        IntMap<ParticleEffectPool.PooledEffect> effects = field(system, "effects");
        IntMap<String> effectPaths = field(system, "effectPaths");
        IntMap<String> effectAtlasTags = field(system, "effectAtlasTags");
        ParticleEffectPool.PooledEffect liveA = effects.get(entity);

        Assert.assertThrows(IllegalStateException.class, () ->
                engine.api().entities().ofEntityId(entity).particles()
                        .setEffect("b.p", "missing-atlas"));
        world.process();

        Assert.assertSame(liveA, effects.get(entity));
        Assert.assertEquals(0, poolA.getFree());
        Assert.assertEquals("a.p", emitter.effectPath);
        Assert.assertEquals("atlas-a", emitter.atlasTag);
        Assert.assertEquals("a.p", effectPaths.get(entity));
        Assert.assertEquals("atlas-a", effectAtlasTags.get(entity));
        Assert.assertFalse(system.particleAvailability().isPrepared("missing-atlas", "b.p"));
    }

    @Test
    public void frameSynchronizationDoesNotPrepareUndeclaredParticle() throws Exception {
        FileHandle effectsRoot = new FileHandle(temporaryFolder.newFolder("undeclared-effects"));
        writeEffect(effectsRoot.child("a.p"));
        AtlasRuntimeService atlasService = new AtlasRuntimeService();
        atlasService.loadBorrowed("scene", new TextureAtlas());
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                atlasService, effectsRoot);
        World world = new World(new WorldConfigurationBuilder().with(system).build());

        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class)
                .create(entity);
        emitter.effectPath = "a.p";
        emitter.atlasTag = "scene";

        world.process();
        world.process();

        Assert.assertFalse(system.particleAvailability().isPrepared("scene", "a.p"));
        Assert.assertNull(field(system, "effects", IntMap.class).get(entity));
        world.dispose();
    }

    @Test
    public void internalPreparedQueryIsReadOnlyAndReturnsFalseForUnavailableState() throws Exception {
        FileHandle effectsRoot = new FileHandle(temporaryFolder.newFolder("prepared-query-effects"));
        writeEffect(effectsRoot.child("fire.p"));
        AtlasRuntimeService atlasService = new AtlasRuntimeService();
        atlasService.loadBorrowed("scene", new TextureAtlas());
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                atlasService, effectsRoot);
        World world = new World(new WorldConfigurationBuilder().with(system).build());

        Assert.assertFalse(system.isPrepared("scene", "fire.p"));
        Assert.assertFalse(system.isPrepared(null, "fire.p"));
        Assert.assertFalse(system.isPrepared("scene", " "));
        Assert.assertEquals(0, (int) field(
                system.particleAvailability(), "fileParseCount"));

        world.process();
        system.prepareRuntimeAvailability("scene", declared("fire.p"));

        Assert.assertTrue(system.isPrepared("scene", "fire.p"));
        Assert.assertEquals(1, (int) field(
                system.particleAvailability(), "fileParseCount"));
        world.dispose();
    }

    @Test
    public void explicitAuthoringPreparationAfterAtlasPublicationPreparesCurrentParticles() throws Exception {
        FileHandle effectsRoot = new FileHandle(temporaryFolder.newFolder("authoring-effects"));
        writeEffect(effectsRoot.child("fire.p"));
        AtlasRuntimeService atlasService = new AtlasRuntimeService();
        atlasService.loadBorrowed("scene", new TextureAtlas());
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                atlasService, effectsRoot);
        World world = new World(new WorldConfigurationBuilder().with(system).build());

        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class)
                .create(entity);
        emitter.effectPath = "fire.p";
        emitter.atlasTag = "scene";

        world.process();
        Assert.assertFalse(system.particleAvailability().isPrepared("scene", "fire.p"));
        system.invalidateAllEffects();
        system.prepareRuntimeAvailability("scene", new Array<String>());
        Assert.assertTrue(system.particleAvailability().isPrepared("scene", "fire.p"));

        world.process();

        Assert.assertNotNull(field(system, "effects", IntMap.class).get(entity));
        world.dispose();
    }

    @Test
    public void declaredParticleWithoutEmitterIsPreparedAtAuthoringPublication() throws Exception {
        FileHandle effectsRoot = new FileHandle(temporaryFolder.newFolder("declared-effects"));
        writeEffect(effectsRoot.child("gameplay-only.p"));
        AtlasRuntimeService atlasService = new AtlasRuntimeService();
        atlasService.loadBorrowed("scene", new TextureAtlas());
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                atlasService, effectsRoot);
        World world = new World(new WorldConfigurationBuilder().with(system).build());
        world.process();

        Array<String> declared = new Array<>();
        declared.add("gameplay-only.p");
        system.prepareRuntimeAvailability("scene", declared);

        Assert.assertTrue(system.particleAvailability()
                .isPrepared("scene", "gameplay-only.p"));
        world.dispose();
    }

    @Test
    public void invalidateAllEffectsOnlyInvalidates() throws Exception {
        FileHandle effectsRoot = new FileHandle(temporaryFolder.newFolder("invalidate-effects"));
        writeEffect(effectsRoot.child("fire.p"));
        AtlasRuntimeService atlasService = new AtlasRuntimeService();
        atlasService.loadBorrowed("scene", new TextureAtlas());
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                atlasService, effectsRoot);
        World world = new World(new WorldConfigurationBuilder().with(system).build());

        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class)
                .create(entity);
        emitter.effectPath = "fire.p";
        emitter.atlasTag = "scene";
        world.process();
        system.prepareRuntimeAvailability("scene", new Array<String>());
        Assert.assertTrue(system.particleAvailability().isPrepared("scene", "fire.p"));

        system.invalidateAllEffects();

        Assert.assertFalse(system.particleAvailability().isPrepared("scene", "fire.p"));
        world.process();
        Assert.assertNull(field(system, "effects", IntMap.class).get(entity));
        world.dispose();
    }

    @Test
    public void repeatedAuthoringPublicationReplacesStalePoolWithoutDuplicatePreparation()
            throws Exception {
        FileHandle effectsRoot = new FileHandle(temporaryFolder.newFolder("republication-effects"));
        writeEffect(effectsRoot.child("fire.p"));
        AtlasRuntimeService atlasService = new AtlasRuntimeService();
        atlasService.loadBorrowed("scene", new TextureAtlas());
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0,
                atlasService, effectsRoot);
        World world = new World(new WorldConfigurationBuilder().with(system).build());

        int entity = world.create();
        world.getMapper(TransformComponent.class).create(entity);
        ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class)
                .create(entity);
        emitter.effectPath = "fire.p";
        emitter.atlasTag = "scene";
        world.process();

        Array<String> declared = new Array<>();
        declared.add("fire.p");
        system.prepareRuntimeAvailability("scene", declared);
        world.process();
        ParticleEffectPool.PooledEffect first = (ParticleEffectPool.PooledEffect)
                field(system, "effects", IntMap.class).get(entity);
        Assert.assertNotNull(first);
        ObjectMap<?, ?> firstPools = field(
                system.particleAvailability(), "pools", ObjectMap.class);
        Assert.assertEquals(1, firstPools.size);

        atlasService.loadBorrowed("scene", new TextureAtlas());
        system.invalidateAllEffects();
        Assert.assertEquals(0, firstPools.size);
        system.prepareRuntimeAvailability("scene", declared);
        ObjectMap<?, ?> replacementPools = field(
                system.particleAvailability(), "pools", ObjectMap.class);
        Assert.assertEquals(1, replacementPools.size);
        world.process();

        Assert.assertNotSame(first, field(system, "effects", IntMap.class).get(entity));
        Assert.assertEquals(1, replacementPools.size);
        world.dispose();
    }

    @Test
    public void nativeAccessIsImmediateIndexedAndIndependentWithoutSteppingWorld() throws Exception {
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0, new AtlasRuntimeService(), null);
        int[] layerVisits = {0};
        system.setLayerVisitObserver(() -> layerVisits[0]++);
        World world = new World(new WorldConfigurationBuilder().with(system).build());
        try {
            ParticlePoolFixture.put(system, "main", "fire.p", particlePool(true));
            PixscapeEngine engine = new PixscapeEngine();
            setField(engine, "world", world);
            ParticleRef first = engine.api().particles().oneshot("fire", 12, 34);
            first.pause();
            world.getMapper(VisibilityComponent.class).get(first.entityId()).visible = false;
            ParticleEffect nativeFirst = first.particles().prepareEffect();
            Assert.assertNotNull(nativeFirst);
            Assert.assertEquals(1, nativeFirst.getEmitters().size);
            Assert.assertEquals(12, nativeFirst.getEmitters().first().getX(), 0);
            Assert.assertEquals(34, nativeFirst.getEmitters().first().getY(), 0);
            Assert.assertFalse(nativeFirst.getEmitters().first().isContinuous());
            nativeFirst.getEmitters().first().getAngle().setHigh(180);
            for (int i = 0; i < 1000; i++) {
                Assert.assertSame(nativeFirst, first.particles().prepareEffect());
            }
            Assert.assertEquals(0, layerVisits[0]);
            Assert.assertEquals(1, (int) field(system.particleAvailability(), "obtainCount"));
            Assert.assertEquals(0, (int) field(system.particleAvailability(), "fileParseCount"));
            ParticleRef second = engine.api().particles().spawn("fire", 56, 78);
            second.pause();
            ParticleEffect nativeSecond = second.particles().prepareEffect();
            Assert.assertNotSame(nativeFirst, nativeSecond);
            Assert.assertEquals(0, nativeSecond.getEmitters().first().getAngle().getHighMin(), 0);
            Assert.assertTrue(nativeSecond.getEmitters().first().isContinuous());
            world.process();
            Assert.assertSame(nativeFirst, first.particles().prepareEffect());
            Assert.assertEquals(180, nativeFirst.getEmitters().first().getAngle().getHighMin(), 0);
            World replacement = new World(new WorldConfigurationBuilder().build());
            try {
                setField(engine, "world", replacement);
                Assert.assertNull(first.particles().prepareEffect());
            } finally {
                replacement.dispose();
            }
        } finally {
            world.dispose();
        }
    }

    @Test
    public void nativeAccessCleansEarlyRemovalAndNeverRevivesRecycledHandles() throws Exception {
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0, new AtlasRuntimeService(), null);
        World world = new World(new WorldConfigurationBuilder().with(system).build());
        try {
            ParticleEffectPool pool = particlePool(true);
            ParticlePoolFixture.put(system, "main", "fire.p", pool);
            PixscapeEngine engine = new PixscapeEngine();
            setField(engine, "world", world);
            ParticleRef first = engine.api().particles().spawn("fire", 0, 0);
            first.particles().prepareEffect();
            int id = first.entityId();
            first.remove();
            world.process();
            Assert.assertEquals(1, pool.getFree());
            Assert.assertNull(first.particles().prepareEffect());
            ParticleRef second = engine.api().particles().spawn("fire", 0, 0);
            Assert.assertEquals(id, second.entityId());
            second.particles().prepareEffect();
            Assert.assertNull(first.particles().prepareEffect());
            // Remove capability before this entity ever joins the particle subscription.
            world.getMapper(ParticleEmitterComponent.class).remove(second.entityId());
            world.process();
            Assert.assertEquals(1, pool.getFree());
            Assert.assertThrows(IllegalStateException.class, () -> second.particles().prepareEffect());
            Assert.assertFalse(second.particles().exists());
            second.particles().setEffect("fire.p", "main").pause();
            Assert.assertNotNull(second.particles().prepareEffect());
            world.process();
            world.getMapper(TransformComponent.class).remove(second.entityId());
            world.process();
            Assert.assertEquals(1, pool.getFree());
        } finally {
            world.dispose();
        }
    }

    @Test
    public void nativeReplacementFailurePreservesLiveEffectAndInvalidationReacquires() throws Exception {
        RenderParticleSyncSystem system = new RenderParticleSyncSystem(
                new VfxRenderState(8), new OrthographicCamera(), 0, new AtlasRuntimeService(), null);
        World world = new World(new WorldConfigurationBuilder().with(system).build());
        try {
            ParticleEffectPool poolA = particlePool(true), poolB = particlePool(false);
            ParticlePoolFixture.put(system, "main", "a.p", poolA); ParticlePoolFixture.put(system, "main", "b.p", poolB);
            PixscapeEngine engine = new PixscapeEngine();
            setField(engine, "world", world);
            EntityRef empty = engine.api().entities().ofEntityId(world.create());
            for (int i = 0; i < 100; i++) {
                Assert.assertThrows(IllegalStateException.class, () -> empty.particles().prepareEffect());
            }
            Assert.assertFalse(empty.particles().exists());
            ParticleRef particle = engine.api().particles().spawn("a", 0, 0);
            particle.pause();
            ParticleEffect first = particle.particles().prepareEffect();
            Assert.assertThrows(IllegalStateException.class, () -> particle.particles().setEffect("absent", "main"));
            Assert.assertSame(first, particle.particles().prepareEffect());
            ParticleEmitterComponent authored = world.getMapper(ParticleEmitterComponent.class).get(particle.entityId());
            authored.effectPath = "absent.p";
            Assert.assertThrows(IllegalStateException.class, () -> particle.particles().prepareEffect());
            IntMap<ParticleEffectPool.PooledEffect> live = field(system, "effects");
            Assert.assertSame(first, live.get(particle.entityId()));
            Assert.assertEquals(0, poolA.getFree());
            particle.particles().setEffect("b", "main");
            Assert.assertNotSame(first, particle.particles().prepareEffect());
            Assert.assertEquals(1, poolA.getFree());
            system.invalidateAllEffects();
            Assert.assertEquals(0, live.size);
            Assert.assertThrows(IllegalStateException.class, () -> particle.particles().prepareEffect());
            ParticlePoolFixture.put(system, "main", "b.p", particlePool(false));
            Assert.assertNotNull(particle.particles().prepareEffect());
        } finally {
            world.dispose();
        }
    }

    @Test
    public void declaredEffectPreparesFirstUniformAndLateGradientWithoutEmitting() throws Exception {
        checkVfxPreparation(false);
    }

    @Test
    public void sceneEmitterPreparesFirstUniformAndLateGradientWithoutPlaying() throws Exception {
        checkVfxPreparation(true);
    }

    private void checkVfxPreparation(boolean authored) throws Exception {
        // Load JVM helpers on unrelated storage. No frame is processed on the new World.
        AllocationCounter counter = new AllocationCounter();
        VfxRenderState warm = new VfxRenderState(3);
        FrameRenderQueue scratch = new FrameRenderQueue(3);
        float[] vertices = new float[20];
        for (int i = 0; i < 128; i++) {
            warm.clearFrame();
            scratch.clear();
            writeVfx(warm, vertices, (i & 1) != 0);
            extractVfx(warm, scratch);
        }

        FileHandle root = new FileHandle(temporaryFolder.newFolder("vfx-effects"));
        writeEffect(root.child("sparks.p"));
        AtlasRuntimeService atlas = new AtlasRuntimeService();
        atlas.loadBorrowed("scene", new TextureAtlas());
        VfxRenderState source = new VfxRenderState(13);
        FrameRenderQueue queue = new FrameRenderQueue(2);
        RenderParticleSyncSystem particles = new RenderParticleSyncSystem(source,
                new OrthographicCamera(), 0, atlas, root);
        Array<String> paths = authored ? null : declared("sparks.p");
        World world = vfxWorld(particles, source, queue);
        try {
            if (authored) {
                int id = world.create();
                world.getMapper(TransformComponent.class).create(id);
                ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class).create(id);
                emitter.atlasTag = "scene";
                emitter.effectPath = "sparks.p";
                ((SceneLoadingInvocationStrategy) world.getInvocationStrategy()).synchronizeEntitySubscriptions();
            }
            float[] original = uvStorage(source, "uvs");
            particles.prepareRuntimeAvailability("scene", paths);
            Assert.assertEquals(0, source.activeCount);
            Assert.assertEquals(0, queue.size);
            Assert.assertTrue(field(particles, "effects", IntMap.class).isEmpty());
            Assert.assertSame(original, uvStorage(source, "uvs"));
            float[] uv = uvStorage(queue, "vfxUvs");
            float[] colors = colorStorage(source, "colors");
            float[] copy = colorStorage(queue, "vfxColors");
            Assert.assertNotNull(uv);
            Assert.assertNotNull(colors);
            Assert.assertNotNull(copy);
            Assert.assertEquals(8 * source.getCapacity(), uv.length);
            Assert.assertEquals(3 * source.getCapacity(), colors.length);
            Assert.assertEquals(colors.length, copy.length);
            Assert.assertNotSame(original, uv);
            Assert.assertNotSame(colors, copy);
            games.pixscape.runtime.loading.VfxReservationTest.checkPreparedWorldDraws(source, queue);

            for (int step = 0; step < 48; step++) {
                source.clearFrame();
                queue.clear();
                boolean gradient = step == 32 || step == 47;
                long start = counter.bytes();
                writeVfx(source, vertices, gradient);
                extractVfx(source, queue);
                long allocated = counter.bytes() - start;
                Assert.assertEquals(0L, allocated);
                Assert.assertEquals(gradient, queue.hasVertexColors(0));
                for (int corner = 0; corner < 4; corner++) {
                    Assert.assertEquals(vertices[5 * corner + 2], queue.drawColor(0, corner), 0f);
                    Assert.assertEquals(vertices[5 * corner + 3], queue.drawU(0, corner), 0f);
                    Assert.assertEquals(vertices[5 * corner + 4], queue.drawV(0, corner), 0f);
                }
            }
            particles.prepareRuntimeAvailability("scene", paths);
            Assert.assertEquals(1, source.activeCount);
            Assert.assertEquals(1, queue.size);
            Assert.assertEquals(0, source.getGrowthCount());
            Assert.assertEquals(0, queue.getGrowthCount());
            Assert.assertSame(uv, uvStorage(queue, "vfxUvs"));
            Assert.assertSame(colors, colorStorage(source, "colors"));
            Assert.assertSame(copy, colorStorage(queue, "vfxColors"));
            Assert.assertEquals(.75f, queue.drawColor(0, 3), 0f);

            // Force a real overflow, then reserve again while the old frame is still published.
            int capacity = source.getCapacity();
            for (int i = 0; i < capacity; i++) {
                writeVfx(source, vertices, false);
            }
            Assert.assertEquals(1, source.getGrowthCount());
            Assert.assertEquals(.75f, colorStorage(source, "colors")[2], 0f);
            uvStorage(source, "uvs")[0] = .9f;
            colorStorage(source, "colors")[2] = .8f;
            particles.prepareRuntimeAvailability("scene", paths);
            Assert.assertEquals(capacity + 1, source.activeCount);
            Assert.assertEquals(1, source.getGrowthCount());
            Assert.assertEquals(1, queue.size);
            Assert.assertEquals(.125f, queue.drawU(0, 0), 0f);
            Assert.assertEquals(.75f, queue.drawColor(0, 3), 0f);
            Assert.assertEquals(8 * source.getCapacity(), uvStorage(queue, "vfxUvs").length);
            Assert.assertEquals(3 * source.getCapacity(), colorStorage(queue, "vfxColors").length);
            queue.clear();
            extractVfx(source, queue);
            Assert.assertEquals(.9f, queue.drawU(0, 0), 0f);
            Assert.assertEquals(.8f, queue.drawColor(0, 3), 0f);
            Assert.assertEquals(.25f, queue.drawColor(capacity, 3), 0f);
        } finally {
            world.dispose();
        }

        VfxRenderState empty = new VfxRenderState(11);
        FrameRenderQueue replacement = new FrameRenderQueue(1);
        RenderParticleSyncSystem next = new RenderParticleSyncSystem(empty,
                new OrthographicCamera(), 0, atlas, root);
        world = vfxWorld(next, empty, replacement);
        try {
            next.prepareRuntimeAvailability("scene", new Array<String>());
            replacement.snapshotVfxUvs(empty);
            Assert.assertNull(uvStorage(replacement, "vfxUvs"));
            Assert.assertNull(colorStorage(empty, "colors"));
            Assert.assertNull(colorStorage(replacement, "vfxColors"));
            writeVfx(empty, vertices, true);
            extractVfx(empty, replacement);
            Assert.assertEquals(.75f, replacement.drawColor(0, 3), 0f);
        } finally {
            world.dispose();
        }
    }

    private static World vfxWorld(RenderParticleSyncSystem particles, VfxRenderState source,
                                  FrameRenderQueue queue) {
        return new World(new WorldConfigurationBuilder().register(new SceneLoadingInvocationStrategy())
                .with(particles, new RenderExtractFrameQueueSystem(null, null, source,
                        null, queue, null, 0, 0, 0)).build());
    }

    private static float[] uvStorage(Object owner, String name) throws Exception {
        return field(field(owner, name), "data");
    }

    private static float[] colorStorage(Object owner, String name) throws Exception {
        return field(field(owner, name), "extra");
    }

    private static void writeVfx(VfxRenderState source, float[] vertices, boolean gradient) {
        for (int i = 0; i < 4; i++) {
            vertices[5 * i + 2] = gradient && i == 3 ? .75f : .25f;
            vertices[5 * i + 3] = .125f * (i + 1);
            vertices[5 * i + 4] = .125f * (4 - i);
        }
        source.addParticleQuad(7, 0, 1, 0, 0, 0, 0, 0,
                0, 0, 0, 1, 1, 1, 1, 0, 0, 0, 1, 1, 0, (byte) 0, 5,
                vertices, null, -1, 1f, VfxAdmission.Priority.EXPLICIT);
    }

    private static void extractVfx(VfxRenderState source, FrameRenderQueue queue) {
        queue.snapshotVfxUvs(source);
        queue.addVfxRange(source, 0, source.activeCount, 0, 0);
    }

    private static void writeEffect(FileHandle file) throws Exception {
        ParticleEffect source = new ParticleEffect();
        source.getEmitters().add(new ParticleEmitter());
        StringWriter writer = new StringWriter();
        source.save(writer);
        file.writeString(writer.toString(), false, "UTF-8");
    }

    private static Array<String> declared(String effectPath) {
        Array<String> paths = new Array<>();
        paths.add(effectPath);
        return paths;
    }

    private static ParticleEffectPool particlePool(boolean continuous) {
        ParticleEffect source = new ParticleEffect();
        ParticleEmitter emitter = new ParticleEmitter();
        emitter.setContinuous(continuous);
        source.getEmitters().add(emitter);
        return new ParticleEffectPool(source, 0, 4);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (T) field.get(target);
    }

    private static <T> T field(Object target, String name, Class<T> type) throws Exception {
        return type.cast(field(target, name));
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Method collectionMethod() throws NoSuchMethodException {
        Method collectEffect = RenderParticleSyncSystem.class.getDeclaredMethod(
                "collectEffect",
                ParticleEffect.class,
                int.class,
                int.class,
                int.class,
                games.pixscape.runtime.component.ParticleOverridesComponent.class,
                boolean.class);
        collectEffect.setAccessible(true);
        return collectEffect;
    }

    private static void assertExtractedBlend(RenderParticleSyncSystem system,
                                             VfxRenderState vfxState,
                                             boolean additive,
                                             boolean premultipliedAlpha,
                                             BlendMode expected) throws Exception {
        ParticleEmitter emitter = new ParticleEmitter();
        emitter.setAdditive(additive);
        emitter.setPremultipliedAlpha(premultipliedAlpha);
        emitter.setCleansUpBlendFunction(false);
        emitter.setMaxParticleCount(1);
        emitter.getParticles()[0] = new ParticleEmitter.Particle(new Sprite());
        emitter.getActiveArray()[0] = true;

        int[] batchBlend = new int[2];
        Batch batch = (Batch) Proxy.newProxyInstance(
                Batch.class.getClassLoader(),
                new Class<?>[]{Batch.class},
                (proxy, method, args) -> {
                    if ("setBlendFunction".equals(method.getName())) {
                        batchBlend[0] = (Integer) args[0];
                        batchBlend[1] = (Integer) args[1];
                    }
                    return null;
                });
        emitter.draw(batch);
        Assert.assertEquals(expected.srcFactor, batchBlend[0]);
        Assert.assertEquals(expected.dstFactor, batchBlend[1]);

        ParticleEffect effect = new ParticleEffect();
        effect.getEmitters().add(emitter);

        Method collectEffect = collectionMethod();
        vfxState.clearFrame();
        collectEffect.invoke(system, effect, 0, 0, 17, null, true);

        Assert.assertEquals(1, vfxState.activeCount);
        Assert.assertEquals(expected.id, vfxState.blend[0]);
        Assert.assertEquals(17, vfxState.sourceEmitter[0]);
        Assert.assertTrue(vfxState.ignoreAmbientLighting[0]);
        vfxState.clearFrame();
        collectEffect.invoke(system, effect, 0, 0, 18, null, false);
        Assert.assertEquals(18, vfxState.sourceEmitter[0]);
        Assert.assertFalse(vfxState.ignoreAmbientLighting[0]);
    }

    private static final class CapturingParticleEffect extends ParticleEffect {
        float x;
        float y;

        @Override
        public void setPosition(float x, float y) {
            this.x = x;
            this.y = y;
        }
    }
}
