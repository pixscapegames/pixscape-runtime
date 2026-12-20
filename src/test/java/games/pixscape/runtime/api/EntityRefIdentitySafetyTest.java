package games.pixscape.runtime.api;

import com.artemis.World;
import com.badlogic.gdx.Application;
import com.badlogic.gdx.Files;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.GdxNativesLoader;
import static games.pixscape.runtime.system.ParticlePoolFixture.prepareParticlePool;
import games.pixscape.runtime.component.AnimationComponent;
import games.pixscape.runtime.component.ParticleEmitterComponent;
import games.pixscape.runtime.component.PixscapeIdentityComponent;
import games.pixscape.runtime.component.TiledLayerComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.engine.PixscapeEngine;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.system.RenderParticleSyncSystem;
import games.pixscape.runtime.tiled.TiledLayerData;
import org.junit.*;

import java.lang.reflect.Proxy;

public class EntityRefIdentitySafetyTest {
    // Lifecycle/identity fixtures use a fake GL; real rendering has its own GL integration tests.
    private static void disableRendering(PixscapeEngine engine) {
        engine.setRenderSubmitSystemSupplier(() -> new com.artemis.BaseSystem() {
            @Override
            protected void processSystem() {
            }
        });
    }

    private Application previousApp;
    private GL20 previousGl;
    private GL20 previousGl20;
    private GL30 previousGl30;
    private Graphics previousGraphics;
    private Files previousFiles;

    @BeforeClass
    public static void loadNatives() {
        GdxNativesLoader.load();
    }

    @Test
    public void numericDeletionIncludesDependentJoints() {
        for (boolean stable : new boolean[]{false, true}) {
            PixscapeEngine engine = new PixscapeEngine();
            disableRendering(engine);
            try {
                engine.initEmptyRuntime();
                World world = engine.getWorld();
                engine.getIdentityRegistry().bind(world, new SceneMetaRuntime());
                int a = world.create();
                int b = world.create();
                world.getMapper(games.pixscape.runtime.component.physics.PhysicsBodyComponent.class).create(a);
                world.getMapper(games.pixscape.runtime.component.physics.PhysicsBodyComponent.class).create(b);
                int joint = world.create();
                games.pixscape.runtime.component.physics.PhysicsJointComponent base = world.getMapper(
                        games.pixscape.runtime.component.physics.PhysicsJointComponent.class).create(joint);
                base.aEid = a;
                base.bEid = b;
                int stableId = engine.getIdentityRegistry().ensureStableId(a);
                world.process();
                if (stable) engine.api().entities().destroyStableId(stableId);
                else engine.api().entities().destroyEntityId(a);
                world.process();
                Assert.assertFalse(world.getEntityManager().isActive(a));
                Assert.assertFalse(world.getEntityManager().isActive(joint));
                Assert.assertTrue(world.getEntityManager().isActive(b));
            } finally {
                engine.dispose();
            }
        }
    }

    @Before
    public void installLibGdxProxies() {
        previousApp = Gdx.app;
        previousGl = Gdx.gl;
        previousGl20 = Gdx.gl20;
        previousGl30 = Gdx.gl30;
        previousGraphics = Gdx.graphics;
        previousFiles = Gdx.files;

        Gdx.app = (Application) Proxy.newProxyInstance(
                Application.class.getClassLoader(),
                new Class<?>[]{Application.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
        int[] nextHandle = {1};
        GL30 gl = (GL30) Proxy.newProxyInstance(
                GL30.class.getClassLoader(),
                new Class<?>[]{GL30.class},
                (proxy, method, args) -> glDefaultValue(
                        method.getName(), args, method.getReturnType(), nextHandle));
        Gdx.gl = gl;
        Gdx.gl20 = gl;
        Gdx.gl30 = gl;
        Gdx.graphics = (Graphics) Proxy.newProxyInstance(
                Graphics.class.getClassLoader(),
                new Class<?>[]{Graphics.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
        Gdx.files = (Files) Proxy.newProxyInstance(
                Files.class.getClassLoader(),
                new Class<?>[]{Files.class},
                (proxy, method, args) -> {
                    if (args != null && args.length == 1
                            && args[0] instanceof String
                            && FileHandle.class.equals(method.getReturnType())) {
                        String path = (String) args[0];
                        if ("internal".equals(method.getName())
                                || "classpath".equals(method.getName())) {
                            return new FileHandle("src/main/resources").child(path);
                        }
                        return new FileHandle(path);
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    @After
    public void restoreLibGdx() {
        Gdx.app = previousApp;
        Gdx.gl = previousGl;
        Gdx.gl20 = previousGl20;
        Gdx.gl30 = previousGl30;
        Gdx.graphics = previousGraphics;
        Gdx.files = previousFiles;
    }

    @Test
    public void liveReferencesReadOptionalIdentityWithoutAssigningUntilExplicitlyRequested() {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            engine.initEmptyRuntime();
            World world = engine.getWorld();
            SceneMetaRuntime meta = new SceneMetaRuntime();
            meta.nextEntityStableId = 100;
            engine.getIdentityRegistry().bind(world, meta);
            int entity = world.create();
            tiled(world, entity, 2);
            EntityRef ref = engine.api().entities().requireEntityId(entity);
            TiledLayerRef map = engine.api().tiled().requireEntityId(entity);

            for (int i = 0; i < 20; i++) {
                Assert.assertTrue(ref.exists());
                Assert.assertTrue(map.exists());
                Assert.assertEquals(-1, ref.stableId());
                Assert.assertEquals(-1, map.stableId());
                Assert.assertEquals(-1, engine.api().entities().stableIdOf(entity));
                Assert.assertEquals(-1, engine.getIdentityRegistry().getStableId(entity));
                Assert.assertFalse(world.getMapper(PixscapeIdentityComponent.class).has(entity));
                Assert.assertEquals(100, meta.nextEntityStableId);
            }

            int assigned = engine.api().entities().ensureStableId(entity);
            Assert.assertEquals(100, assigned);
            PixscapeIdentityComponent identity = world.getMapper(PixscapeIdentityComponent.class).get(entity);
            // No World processing or subscription barrier before these lookups.
            Assert.assertEquals(entity, engine.api().entities().requireStableId(assigned).entityId());
            Assert.assertEquals(entity, engine.api().tiled().requireStableId(assigned).entityId());
            Assert.assertEquals(entity, engine.getIdentityRegistry().findByStableId(assigned));
            for (int i = 0; i < 20; i++) {
                Assert.assertEquals(assigned, ref.stableId());
                Assert.assertEquals(assigned, map.stableId());
                Assert.assertEquals(assigned, engine.api().entities().ensureStableId(entity));
                Assert.assertSame(identity, world.getMapper(PixscapeIdentityComponent.class).get(entity));
                Assert.assertEquals(101, meta.nextEntityStableId);
            }
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void drawingTargetsRequireAnImageAndTheCurrentWorld() {
        PixscapeEngine engine = new PixscapeEngine();
        PixscapeEngine other = new PixscapeEngine();
        disableRendering(engine);
        disableRendering(other);
        try {
            engine.initEmptyRuntime();
            other.initEmptyRuntime();
            World world = engine.getWorld();
            PixscapeApiImpl api = (PixscapeApiImpl) engine.api();
            int id = world.create();
            world.getMapper(TransformComponent.class).create(id);
            EntityRef target = api.entities().requireEntityId(id);
            Assert.assertThrows(IllegalArgumentException.class, () -> api.requireDrawingTarget(target));
            world.getMapper(games.pixscape.runtime.component.TextureRegionComponent.class).create(id);
            world.getMapper(games.pixscape.runtime.component.RenderMaterialComponent.class).create(id);
            api.requireDrawingTarget(target);
            PixscapeApiImpl foreign = (PixscapeApiImpl) other.api();
            Assert.assertThrows(IllegalArgumentException.class, () -> foreign.requireDrawingTarget(target));
            engine.initEmptyRuntime();
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> ((PixscapeApiImpl) engine.api()).requireDrawingTarget(target));
        } finally {
            other.dispose();
            engine.dispose();
        }
    }

    @Test
    public void recycledEntityIdDoesNotRetargetRefsOrChildFacades() {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            engine.initEmptyRuntime();
            World world = engine.getWorld();
            int first = world.create();
            world.getMapper(TransformComponent.class).create(first).x = 10f;
            TiledLayerData firstMap = tiled(world, first, 2);
            world.process();

            EntityRef oldEntity = engine.api().entities().requireEntityId(first);
            TransformFacade oldTransform = oldEntity.transform();
            SpriteFacade oldSprite = oldEntity.sprite();
            AnimationFacade oldAnimation = oldEntity.animation();
            ParticleFacade oldParticles = oldEntity.particles();
            ShaderFacade oldShader = oldEntity.shader();
            RenderOrderFacade oldRenderOrder = oldEntity.renderOrder();
            TiledLayerRef oldTiled = engine.api().tiled().requireEntityId(first);

            world.delete(first);
            world.process();

            int replacement = world.create();
            Assert.assertEquals("The regression must exercise Artemis ID reuse",
                    first, replacement);
            TransformComponent replacementTransform =
                    world.getMapper(TransformComponent.class).create(replacement);
            replacementTransform.x = 100f;
            AnimationComponent replacementAnimation =
                    world.getMapper(AnimationComponent.class).create(replacement);
            replacementAnimation.fps = 17f;
            TiledLayerData replacementMap = tiled(world, replacement, 4);

            Assert.assertFalse(oldEntity.exists());
            Assert.assertEquals(-1, oldEntity.stableId());
            Assert.assertFalse(oldTiled.exists());
            Assert.assertEquals(-1, oldTiled.stableId());
            Assert.assertEquals(0f, oldTransform.x(), 0f);
            assertStalePosition(oldTransform);
            Assert.assertEquals(0, oldTiled.layer().width());
            Assert.assertFalse(oldSprite.exists());
            Assert.assertFalse(oldShader.exists());
            Assert.assertFalse(oldRenderOrder.exists());
            Assert.assertFalse(oldTiled.layer().isInside(0, 0));

            oldTransform.setX(200f);
            oldTransform.setPosition(Float.NaN, Float.POSITIVE_INFINITY);
            oldAnimation.setFps(30f);
            oldAnimation.setClip(null);
            oldSprite.setAsset(-1, "");
            oldParticles.play();
            oldParticles.setEffect("", "");
            oldShader.use("").setFloat("", 1f);
            oldTiled.layer().setVisible(false);
            oldEntity.remove();

            Assert.assertEquals(100f, replacementTransform.x, 0f);
            Assert.assertEquals(17f, replacementAnimation.fps, 0f);
            Assert.assertFalse(world.getMapper(ParticleEmitterComponent.class).has(replacement));
            Assert.assertTrue(replacementMap.visible);
            Assert.assertTrue(world.getEntityManager().isActive(replacement));

            EntityRef freshEntity = engine.api().entities().ofEntityId(replacement);
            TiledLayerRef freshTiled = engine.api().tiled().ofEntityId(replacement);
            Assert.assertTrue(freshEntity.exists());
            Assert.assertTrue(freshTiled.exists());
            Assert.assertEquals(4, freshTiled.layer().width());
            Assert.assertTrue(firstMap.visible);
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void supportedWorldRebuildPermanentlyInvalidatesOldRefs() {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            engine.initEmptyRuntime();
            World firstWorld = engine.getWorld();
            int first = firstWorld.create();
            firstWorld.getMapper(TransformComponent.class).create(first).x = 10f;
            EntityRef oldRef = engine.api().entities().ofEntityId(first);
            TransformFacade oldTransform = oldRef.transform();

            engine.rebuildWorldOnly(engine.config(), new FileHandle("."));
            World replacementWorld = engine.getWorld();
            int replacement = replacementWorld.create();
            Assert.assertEquals(first, replacement);
            TransformComponent replacementTransform =
                    replacementWorld.getMapper(TransformComponent.class).create(replacement);
            replacementTransform.x = 100f;

            Assert.assertFalse(oldRef.exists());
            Assert.assertEquals(0f, oldTransform.x(), 0f);
            assertStalePosition(oldTransform);
            oldTransform.setX(200f);
            oldRef.remove();

            Assert.assertEquals(100f, replacementTransform.x, 0f);
            Assert.assertTrue(replacementWorld.getEntityManager().isActive(replacement));
            Assert.assertTrue(engine.api().entities().ofEntityId(replacement).exists());
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void stableIdLookupBindsOneIncarnationAndDoesNotRecyclePersistentIdentity() {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            engine.initEmptyRuntime();
            World world = engine.getWorld();
            SceneMetaRuntime sceneMeta = new SceneMetaRuntime();
            sceneMeta.nextEntityStableId = 10;
            engine.getIdentityRegistry().bind(world, sceneMeta);

            int first = world.create();
            world.process();
            int firstStableId = engine.api().entities().ensureStableId(first);
            EntityRef oldRef = engine.api().entities().requireStableId(firstStableId);
            world.process();

            world.delete(first);
            world.process();
            int replacement = world.create();
            Assert.assertEquals(first, replacement);
            int replacementStableId = engine.api().entities().ensureStableId(replacement);

            Assert.assertNotEquals(firstStableId, replacementStableId);
            Assert.assertEquals(-1, oldRef.stableId());
            Assert.assertEquals(replacementStableId,
                    engine.api().entities().requireEntityId(replacement).stableId());
            Assert.assertFalse(oldRef.exists());
            Assert.assertFalse(engine.api().entities().ofStableId(firstStableId).exists());
            EntityRef freshRef = engine.api().entities().ofStableId(replacementStableId);
            Assert.assertTrue(freshRef.exists());
            Assert.assertEquals(replacement, freshRef.entityId());
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void factoryRefCapturesCurrentIncarnationBeforeWorldProcessing() throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            engine.initEmptyRuntime();
            prepareParticlePool(
                    engine.getWorld().getSystem(RenderParticleSyncSystem.class),
                    "main", "effects/smoke.p");

            ParticleRef particle = engine.api().particles().spawn("effects/smoke", 3f, 4f);

            Assert.assertTrue(particle.entity().exists());
            Assert.assertTrue(particle.particles().exists());
            Assert.assertEquals(3f, particle.transform().x(), 0f);
            Assert.assertEquals(4f, particle.transform().y(), 0f);
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void preparedDescendantsCreatedAndRemovedInOneFrameDoNotEscapeOrRetargetHandles() {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            engine.initEmptyRuntime();
            World world = engine.getWorld();
            SceneMetaRuntime meta = new SceneMetaRuntime();
            engine.getIdentityRegistry().bind(world, meta);
            var hierarchy = world.getSystem(games.pixscape.runtime.system.GameObjectHierarchySystem.class);
            hierarchy.prepareRuntimeAvailability();
            int rebuilds = hierarchy.rebuildCount();
            var asset = new games.pixscape.runtime.gameobject.GameObjectAsset();
            asset.rootSourceEntityId = 1;
            for (int i = 1; i <= 3; i++) {
                var member = new games.pixscape.runtime.gameobject.GameObjectAsset.GameObjectEntityData();
                member.sourceEntityId = i;
                member.parentSourceEntityId = i == 1 ? -1 : i - 1;
                member.transform = new games.pixscape.runtime.gameobject.GameObjectAsset.TransformData();
                member.transform.scaleX = member.transform.scaleY = 1;
                if (i < 3) member.gameObject = new games.pixscape.runtime.gameobject.GameObjectAsset.GameObjectData();
                asset.entities.add(member);
            }
            var spawner = new games.pixscape.runtime.gameobject.GameObjectRuntimeFragmentSpawner(
                    engine.getIdentityRegistry(), meta, new games.pixscape.runtime.service.AtlasRuntimeService());
            var first = spawner.spawnAsset(world, asset, "gameobjects/test.gameobject", 0, 0);
            var survivor = spawner.spawnAsset(world, asset, "gameobjects/test.gameobject", 0, 0);
            EntityRef root = engine.api().entities().requireEntityId(first.rootEntityId());
            EntityRef nested = engine.api().entities().requireEntityId(first.createdEntityIds().get(1));
            EntityRef leaf = engine.api().entities().requireEntityId(first.createdEntityIds().get(2));
            nested.remove();
            root.remove();
            root.remove();
            Assert.assertTrue("Deletion stays deferred until ECS synchronization", root.exists());
            world.process();
            Assert.assertFalse(root.exists());
            Assert.assertFalse(nested.exists());
            Assert.assertFalse(leaf.exists());
            for (int i = 0; i < survivor.createdEntityIds().size(); i++) {
                Assert.assertTrue(world.getEntityManager().isActive(survivor.createdEntityIds().get(i)));
            }
            Assert.assertEquals(rebuilds, hierarchy.rebuildCount());
            var replacement = spawner.spawnAsset(world, asset, "gameobjects/test.gameobject", 0, 0);
            Assert.assertTrue("Regression exercises recycled entity IDs",
                    replacement.createdEntityIds().contains(first.rootEntityId()));
            root.remove();
            nested.remove();
            leaf.remove();
            world.process();
            for (int i = 0; i < replacement.createdEntityIds().size(); i++) {
                Assert.assertTrue(world.getEntityManager().isActive(replacement.createdEntityIds().get(i)));
            }
            Assert.assertEquals(rebuilds, hierarchy.rebuildCount());
        } finally {
            engine.dispose();
        }
    }

    private static void assertStalePosition(TransformFacade transform) {
        Vector2 result = transform.xy();
        Assert.assertEquals(new Vector2(), result);
        Assert.assertNotSame(result, transform.xy());
        Vector2 out = new Vector2(5f, 6f);
        Assert.assertSame(out, transform.xy(out));
        Assert.assertEquals(transform.x(), out.x, 0f);
        Assert.assertEquals(transform.y(), out.y, 0f);
        Assert.assertEquals(result, out);
        Assert.assertThrows(IllegalArgumentException.class, () -> transform.xy(null));
    }

    private static TiledLayerData tiled(World world, int entityId, int width) {
        TiledLayerData data = new TiledLayerData(width, 1, 16, 16, 1);
        world.getMapper(TiledLayerComponent.class).create(entityId).data = data;
        return data;
    }

    private static Object glDefaultValue(
            String name, Object[] args, Class<?> returnType, int[] nextHandle) {
        if ("glCreateShader".equals(name)
                || "glCreateProgram".equals(name)
                || "glGenTexture".equals(name)
                || "glGenBuffer".equals(name)
                || "glGenVertexArray".equals(name)) {
            return nextHandle[0]++;
        }
        if ("glGetShaderiv".equals(name) && args != null && args.length >= 3) {
            ((java.nio.IntBuffer) args[2]).put(0, 1);
            return null;
        }
        if ("glGetProgramiv".equals(name) && args != null && args.length >= 3) {
            int parameter = (Integer) args[1];
            int value = parameter == GL20.GL_LINK_STATUS
                    || parameter == GL20.GL_VALIDATE_STATUS ? 1 : 0;
            ((java.nio.IntBuffer) args[2]).put(0, value);
            return null;
        }
        if (name.startsWith("glGen") && args != null && args.length >= 2
                && args[1] instanceof java.nio.IntBuffer) {
            java.nio.IntBuffer handles = (java.nio.IntBuffer) args[1];
            int count = (Integer) args[0];
            for (int i = 0; i < count; i++) handles.put(i, nextHandle[0]++);
            return null;
        }
        if ("glCheckFramebufferStatus".equals(name)) {
            return GL20.GL_FRAMEBUFFER_COMPLETE;
        }
        return defaultValue(returnType);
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

    private ParticleSource smokeSource(PixscapeEngine engine) throws Exception {
        engine.initEmptyRuntime();
        World world = engine.getWorld();
        prepareParticlePool(world.getSystem(RenderParticleSyncSystem.class), "main", "smoke.p");
        world.getMapper(games.pixscape.runtime.component.LayerComponent.class).create(world.create()).layerIndex = 42;
        world.process();
        return engine.api().particles().createSource("smoke").layer(42).order(3)
                .size(1.4f).ignoreAmbientLighting(true).loop(true);
    }

    @Test
    public void emissionTokensCannotCrossSourcesEnginesOrWorlds() throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        PixscapeEngine other = new PixscapeEngine();
        disableRendering(engine);
        disableRendering(other);
        try {
            ParticleSource source = smokeSource(engine);
            ParticleSource sibling = engine.api().particles().createSource("smoke").layer(42).loop(true);
            ParticleSource remote = smokeSource(other);
            long a = source.play(1, 2);
            long b = sibling.play(3, 4);
            long c = remote.play(5, 6);
            Assert.assertNotEquals(a, b);
            Assert.assertNotEquals(a, c);
            for (ParticleSource wrong : new ParticleSource[]{sibling, remote}) {
                Assert.assertFalse(wrong.isActive(a));
                Assert.assertEquals(-1, wrong.entityId(a));
                wrong.setPosition(a, 99, 99);
                wrong.complete(a);
                wrong.remove(a);
            }
            EntityRef first = engine.api().entities().requireEntityId(source.entityId(a));
            Assert.assertEquals(1, first.transform().x(), 0);
            Assert.assertEquals(42, first.renderOrder().layerIndex());
            Assert.assertEquals(3, first.renderOrder().zIndex());
            Assert.assertTrue(first.particles().isIgnoringAmbientLighting());
            Assert.assertTrue(first.particles().isLooping());
            Assert.assertEquals(1.4f, engine.getWorld().getMapper(
                    games.pixscape.runtime.component.ParticleOverridesComponent.class).get(first.entityId()).sizeMul, 0);
            ParticleSource next = smokeSource(engine);
            long current = next.play(8, 9);
            source.remove(current);
            Assert.assertEquals(-1, source.entityId(a));
            Assert.assertEquals(-1, next.entityId(a));
            Assert.assertTrue(next.entityId(current) >= 0);
            Assert.assertThrows(IllegalStateException.class, () -> source.play(0, 0));
            Assert.assertTrue(remote.entityId(c) >= 0);
            engine.dispose();
            Assert.assertFalse(next.isActive(current));
            Assert.assertEquals(-1, next.entityId(current));
        } finally {
            engine.dispose();
            other.dispose();
        }
    }

    @Test
    public void classicFacadesAndControlsCannotMutateRecycledEntities() throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            ParticleSource source = smokeSource(engine);
            World world = engine.getWorld();
            ParticleRef classic = engine.api().particles().spawn("smoke", 0, 0);
            TransformFacade position = classic.transform();
            ParticleFacade particles = classic.particles();
            RenderOrderFacade order = classic.entity().renderOrder();
            world.process();
            classic.remove();
            world.process();
            long token = source.play(8, 9);
            int id = source.entityId(token);
            Assert.assertEquals(classic.entityId(), id);
            position.setX(500);
            particles.pause().complete();
            order.zIndex(99);
            classic.remove();
            world.process();
            EntityRef ref = engine.api().entities().requireEntityId(id);
            Assert.assertEquals(8, ref.transform().x(), 0);
            Assert.assertEquals(3, ref.renderOrder().zIndex());
            Assert.assertTrue(ref.particles().isLooping());
            source.setPosition(token, 7, 8);
            Assert.assertEquals(7, ref.transform().x(), 0);
            world.delete(id);
            world.process();
            ParticleRef replacement = engine.api().particles().spawn("smoke", 2, 1);
            Assert.assertEquals(id, replacement.entityId());
            source.setPosition(token, 1, 9);
            source.complete(token);
            source.remove(token);
            world.process();
            Assert.assertTrue(replacement.entity().exists());
            Assert.assertEquals(2, replacement.transform().x(), 0);
            Assert.assertTrue(replacement.particles().isLooping());
            Assert.assertEquals(-1, source.entityId(token));
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void emissionFailureAndEarlyDeletionReturnEachBorrowExactlyOnce() throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            ParticleSource source = smokeSource(engine);
            World world = engine.getWorld();
            var system = world.getSystem(RenderParticleSyncSystem.class);
            class CountingPool extends games.pixscape.runtime.particle.ParticleEffectPool {
                int returns;

                CountingPool() {
                    super(new games.pixscape.runtime.particle.ParticleEffect(), 0, 4);
                }

                @Override
                public void free(PooledEffect effect) {
                    returns++;
                    super.free(effect);
                }
            }
            CountingPool pool = new CountingPool();
            games.pixscape.runtime.system.ParticlePoolFixture.put(system, "main", "smoke.p", pool);
            ParticleSource.Initializer check = Assert::assertNotNull;
            long a = source.play(0, 0, check);
            long b = source.play(2, 2, check);
            Assert.assertNotEquals(source.entityId(a), source.entityId(b));
            Assert.assertThrows(IllegalArgumentException.class, () -> source.oneshot(0, 0, effect -> {
                throw new IllegalArgumentException("Invalid test configuration");
            }));
            source.remove(b);
            source.remove(b);
            world.process();
            Assert.assertEquals(2, pool.getFree());
            Assert.assertEquals(-1, source.entityId(b));
            Assert.assertTrue(source.entityId(a) >= 0);
            source.complete(a);
            Assert.assertTrue(source.isActive(a));
            world.process();
            world.process();
            Assert.assertEquals(-1, source.entityId(a));
            Assert.assertEquals(3, pool.getFree());
            long last = source.oneshot(0, 0, check);
            Assert.assertEquals(2, pool.getFree());
            engine.dispose();
            engine.dispose();
            Assert.assertEquals(-1, source.entityId(last));
            Assert.assertEquals(4, pool.returns);
            Assert.assertEquals(0, pool.getFree());
        } finally {
            engine.dispose();
        }
    }

    private static Object privateField(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void preparedSourcesShareOneReserveAndReuseGrowth() throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            Assert.assertSame(engine, engine.prepareParticlePool(" /smoke ", 2)
                    .prepareParticlePool("smoke.p", 2));
            Assert.assertThrows(IllegalArgumentException.class, () -> engine.prepareParticlePool("smoke", -1));
            Assert.assertThrows(IllegalArgumentException.class, () -> engine.prepareParticlePool(" ", 2));
            engine.initEmptyRuntime();
            World world = engine.getWorld();
            int layer = world.create();
            world.getMapper(games.pixscape.runtime.component.LayerComponent.class).create(layer).layerIndex = 42;
            world.getMapper(games.pixscape.runtime.component.LayerNameComponent.class).create(layer).name = "ground";
            world.process();
            var system = world.getSystem(RenderParticleSyncSystem.class);
            var effects = new games.pixscape.runtime.particle.ParticleEffectPool(
                    new games.pixscape.runtime.particle.ParticleEffect(), 0, 4);
            games.pixscape.runtime.system.ParticlePoolFixture.put(system, "main", "smoke.p", effects);
            var paths = com.badlogic.gdx.utils.Array.with("smoke.p", "/smoke");
            var reserves = (com.badlogic.gdx.utils.ObjectIntMap<String>) privateField(engine, "particleReserves");
            var api = (PixscapeApiImpl) engine.api();
            for (int i = 0; i < 2; i++) {
                system.prepareRuntimeAvailability("main", paths, reserves);
                api.prepareParticleControls("main", paths, reserves);
            }
            Object scope = privateField(privateField(api, "entityReferences"), "emissions");
            Assert.assertEquals(2, privateField(scope, "reserved"));
            int before = world.getAspectSubscriptionManager().get(com.artemis.Aspect.all()).getEntities().size();
            ParticleSource small = api.particles().createSource("/smoke").size(0.5f).layer("ground").loop(true);
            ParticleSource large = api.particles().createSource("smoke.p").size(2).layer(42).loop(true);
            var controls = (com.badlogic.gdx.utils.Pool<?>) privateField(small, "controls");
            Assert.assertSame(controls, privateField(large, "controls"));
            Assert.assertEquals(2, controls.getFree());
            Assert.assertEquals(2, effects.getFree());
            world.process();
            Assert.assertEquals(before, world.getAspectSubscriptionManager().get(com.artemis.Aspect.all())
                    .getEntities().size());
            var sizes = world.getMapper(games.pixscape.runtime.component.ParticleOverridesComponent.class);
            ParticleSource.Initializer init = Assert::assertNotNull;
            for (ParticleSource source : new ParticleSource[]{small, large}) {
                float expected = source == small ? 0.5f : 2f;
                ParticleSource other = source == small ? large : small;
                long a = source.play(1, 2, init);
                long b = source.play(3, 4, init);
                Assert.assertEquals(0, controls.getFree());
                Assert.assertEquals(0, effects.getFree());
                Assert.assertFalse(other.isActive(a));
                other.remove(a);
                Assert.assertEquals(expected, sizes.get(source.entityId(a)).sizeMul, 0);
                Assert.assertEquals(expected, sizes.get(source.entityId(b)).sizeMul, 0);
                source.remove(a);
                source.remove(b);
                world.process();
                Assert.assertEquals(2, controls.getFree());
                Assert.assertEquals(2, effects.getFree());
            }
            for (int i = 0; i < 2; i++) {
                long first = small.play(0, 0, init);
                long second = large.play(1, 1, init);
                long extra = large.play(2, 2, init);
                Assert.assertEquals(0, controls.getFree());
                Assert.assertEquals(0, effects.getFree());
                Assert.assertEquals(0.5f, sizes.get(small.entityId(first)).sizeMul, 0);
                Assert.assertEquals(2f, sizes.get(large.entityId(extra)).sizeMul, 0);
                small.remove(first);
                large.remove(second);
                large.remove(extra);
                world.process();
                Assert.assertEquals(3, controls.getFree());
                Assert.assertEquals(3, effects.getFree());
            }
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void defaultSourceAndConfigurationOnlyAffectFuturePlayback() throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        disableRendering(engine);
        try {
            ParticleSource sibling = smokeSource(engine);
            World world = engine.getWorld();
            int layer = world.create();
            world.getMapper(games.pixscape.runtime.component.LayerComponent.class).create(layer).layerIndex = 0;
            world.process();
            ParticlesAPI api = engine.api().particles();
            Assert.assertThrows(IllegalArgumentException.class, () -> api.createSource(null));
            Assert.assertThrows(IllegalStateException.class, () -> api.createSource("unknown"));
            ParticleSource source = api.createSource("smoke");
            Assert.assertSame(privateField(sibling, "controls"), privateField(source, "controls"));
            Assert.assertEquals(1, ((com.badlogic.gdx.utils.Pool<?>) privateField(source, "controls")).getFree());
            long token = source.play(3, 4);
            var ref = engine.api().entities().requireEntityId(source.entityId(token));
            Assert.assertSame(source, source.layer(42).size(2).order(5).ignoreAmbientLighting(true).loop(true));
            Assert.assertEquals(0, ref.renderOrder().layerIndex());
            Assert.assertEquals(0, ref.renderOrder().zIndex());
            Assert.assertFalse(ref.particles().isLooping());
            Assert.assertFalse(ref.particles().isIgnoringAmbientLighting());
            Assert.assertFalse(world.getMapper(games.pixscape.runtime.component.ParticleOverridesComponent.class)
                    .has(ref.entityId()));
            Assert.assertThrows(IllegalArgumentException.class, () -> source.layer("missing"));
            Assert.assertThrows(IllegalArgumentException.class, () -> source.layer(-1));
            Assert.assertThrows(IllegalArgumentException.class, () -> source.order(Integer.MAX_VALUE));
            Assert.assertThrows(IllegalArgumentException.class, () -> source.size(-1));
            Assert.assertThrows(IllegalArgumentException.class, () -> source.size(Float.NaN));
            Assert.assertThrows(IllegalArgumentException.class, () -> source.size(Float.POSITIVE_INFINITY));
            Assert.assertThrows(IllegalArgumentException.class, () -> source.play(Float.NaN, 0));
            Assert.assertThrows(IllegalArgumentException.class, () -> source.oneshot(1, Float.NEGATIVE_INFINITY));
            long once = source.oneshot(1, 2);
            long loop = source.play(2, 3);
            var emitters = world.getMapper(ParticleEmitterComponent.class);
            Assert.assertFalse(emitters.get(source.entityId(once)).looping);
            Assert.assertTrue(emitters.get(source.entityId(loop)).looping);
            Assert.assertTrue(emitters.get(source.entityId(loop)).ignoreAmbientLighting);
            Assert.assertEquals(5, engine.api().entities().requireEntityId(source.entityId(loop)).renderOrder().zIndex());
            Assert.assertEquals(3, engine.api().entities().requireEntityId(sibling.entityId(sibling.play(1, 0)))
                    .renderOrder().zIndex());
            source.layer(0);
            world.delete(layer);
            world.process();
            Assert.assertThrows(IllegalArgumentException.class, () -> source.play(0, 0));
        } finally {
            engine.dispose();
        }
    }
}
