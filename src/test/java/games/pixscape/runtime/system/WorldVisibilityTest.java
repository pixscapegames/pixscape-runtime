package games.pixscape.runtime.system;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.utils.GdxNativesLoader;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.ObjectMap;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.particle.ParticleEffectPool;
import games.pixscape.runtime.particle.ParticleEmitter;
import games.pixscape.runtime.particle.ParticleEmitter.Particle;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.service.AtlasBindingTestFactory;
import games.pixscape.runtime.service.AtlasRegionMetadata;
import games.pixscape.runtime.service.AtlasRuntimeService;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorldVisibilityTest {
    private final OrthographicCamera camera = new OrthographicCamera();
    private final DynamicEntityRenderState ecs = new DynamicEntityRenderState(8);
    private final VfxRenderState vfx = new VfxRenderState(4);
    private final LayerStateSOA layers = new LayerStateSOA(2);
    private final RenderStats stats = new RenderStats();
    private final FrameRenderQueue queue = new FrameRenderQueue(4);
    private final RenderParticleSyncSystem particles = new RenderParticleSyncSystem(
            vfx, camera, 0, new AtlasRuntimeService(), null);
    private World world;

    @Before
    public void createWorld() {
        GdxNativesLoader.load();
        camera.setToOrtho(false, 128, 96);
        layers.touchLayerIndex(1);
        layers.enabled[0] = true;
        layers.parallaxX[0] = layers.parallaxY[0] = 1;
        DrawList list = new DrawList(4);
        TiledRenderState tiled = new TiledRenderState(4);
        world = new World(new WorldConfigurationBuilder().with(
                new CullingSystem(camera, ecs), particles,
                new RenderBuildDrawListSystem(ecs, tiled, vfx, layers, list, stats, 8, 0, 16384),
                new RenderSortSystem(ecs, tiled, vfx, list, 0, 16384),
                new RenderExtractFrameQueueSystem(ecs, tiled, vfx, layers, camera, list, queue, stats, 8, 0, 16384)
        ).build());
    }

    @After
    public void dispose() {
        world.dispose();
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object source, String name) throws Exception {
        Field field = source.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (T) field.get(source);
    }

    // Seed a live pool instance, then run the ordinary simulation and extraction systems at dt=0.
    private void seed(int total, int tail, float x, float size) throws Exception {
        ObjectMap<String, ParticleEffectPool> pools = field(particles.particleAvailability(), "pools");
        pools.put("main|empty.p", new ParticleEffectPool(new ParticleEffect(), 0, 4));
        int id = world.create();
        world.getMapper(TransformComponent.class).create(id);
        world.getMapper(EntityIndexComponent.class).create(id);
        world.getMapper(ParticleOverridesComponent.class).create(id).sizeMul = size;
        ParticleEmitterComponent component = world.getMapper(ParticleEmitterComponent.class).create(id);
        component.effectPath = "empty.p";
        component.atlasTag = "main";
        world.setDelta(0);
        world.process();
        IntMap<ParticleEffectPool.PooledEffect> effects = field(particles, "effects");
        ParticleEmitter emitter = new ParticleEmitter();
        emitter.setMaxParticleCount(total);
        emitter.setAdditive(false);
        effects.get(id).getEmitters().add(emitter);
        Constructor<Particle> constructor = Particle.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        Method bind = Particle.class.getSuperclass().getDeclaredMethod("bind", AtlasRegionMetadata.class);
        bind.setAccessible(true);
        AtlasRegionMetadata frame = AtlasBindingTestFactory.frames(1, "test", 1, 1, 8, 16).frameAt(0);
        for (int i = 0; i < total; i++) {
            Particle particle = constructor.newInstance();
            bind.invoke(particle, frame);
            particle.setBounds(i < total - tail ? 500 : x, 40, 8, 8);
            emitter.getParticles()[i] = particle;
            emitter.getActiveArray()[i] = true;
        }
        world.process();
    }

    @Test
    public void parallaxAppliedExactlyOnce() throws Exception {
        layers.parallaxX[0] = .5f;
        seed(1, 1, -20, 1);
        assertEquals(1, queue.size);
        assertEquals(12, queue.x1[0], 0);
    }

    @Test
    public void sizeOverrideReachesIntoView() throws Exception {
        seed(1, 1, 130, 3);
        assertEquals(1, queue.size);
        assertEquals(122, queue.x1[0], 0);
    }

    @Test
    public void visibleTailSurvives() throws Exception {
        seed(17000, 170, 12, 1);
        assertEquals(170, queue.size);
        assertEquals(170, vfx.activeCount);
        camera.position.x += 4000;
        world.process();
        assertEquals(0, vfx.activeCount);
        camera.position.x -= 4000;
        world.process();
        assertEquals(170, queue.size);
    }

    @Test
    public void cameraRollIncludesLongEdge() {
        int id = world.create();
        AABBComponent bounds = world.getMapper(AABBComponent.class).create(id);
        bounds.minX = 60;
        bounds.maxX = 76;
        bounds.minY = 100;
        bounds.maxY = 112;
        VisibilityComponent visibility = world.getMapper(VisibilityComponent.class).create(id);
        int slot = ecs.acquireSlotForEntity(id);
        ecs.enabled[slot] = true;
        ecs.kind[slot] = RenderKind.SPRITE;
        world.process();
        assertFalse(visibility.inView);
        camera.rotate(90);
        world.process();
        assertTrue(visibility.inView);
    }

    private int direct(int layer, float x, float[] corners) {
        return direct(layer, x, corners, games.pixscape.runtime.render.VfxAdmission.Priority.AUTOMATIC);
    }

    private int direct(int layer, float x, float[] corners, games.pixscape.runtime.render.VfxAdmission.Priority mode) {
        long key = SortKey64.packLocalForBlend(0, BlendMode.ALPHA.id, 1, layer, 3, 0);
        return vfx.addParticleQuad(1, 0, BlendMode.ALPHA.id, layer, 3, 5, 6, key,
                x, 20, x, 24, x + 4, 24, x + 4, 20, 0, 0, 1, 1, 1,
                (byte) 0, -1, corners, null, -1, 1, mode);
    }

    private void extract() {
        world.getSystem(RenderBuildDrawListSystem.class).process();
        world.getSystem(RenderSortSystem.class).process();
        world.getSystem(RenderExtractFrameQueueSystem.class).process();
    }

    @Test
    public void directSlotsSurviveGrowthFinalEditsAndSparseGradientSnapshot() {
        world.process();
        for (int i = 0; i < 19000; i++) {
            direct(0, -200, null);
        }
        direct(1, 2, null);
        vfx.textureHandle[direct(0, 3, null)] = 0;
        float[] data = new float[20];
        data[7] = -0.0f;
        data[8] = .37f;
        data[19] = .91f;
        int first = direct(0, 200, data);
        vfx.x1[first] = vfx.x2[first] = 4;
        vfx.x3[first] = vfx.x4[first] = 8;
        vfx.ignoreAmbientLighting[first] = true;
        for (int i = 1; i < 1000; i++) {
            direct(0, 10, null);
        }
        extract();
        assertEquals(19000, stats.vfxRejectedCamera);
        assertEquals(1, stats.vfxRejectedHandle);
        assertEquals(1, stats.vfxRejectedLayer);
        assertEquals(1000, queue.size);
        assertEquals(first, queue.sourceSlot[0]);
        assertTrue(queue.ignoreAmbientLighting[0]);
        vfx.clearFrame();
        direct(0, 1, null);
        vfx.uvs.set(first, new float[20]);
        assertEquals(.37f, queue.drawU(0, 1), 0);
        assertEquals(.91f, queue.drawV(0, 3), 0);
        assertEquals(0, Float.floatToRawIntBits(queue.drawColor(0, 0)));
        assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(queue.drawColor(0, 1)));
        extract();
        assertEquals(1, queue.size);
        assertFalse(queue.ignoreAmbientLighting[0]);
    }

    private void transparentSprite(int z) {
        int slot = ecs.acquireSlotForEntity(1);
        ecs.enabled[slot] = ecs.visible[slot] = true;
        ecs.kind[slot] = RenderKind.SPRITE;
        ecs.layerIndex[slot] = 0;
        ecs.textureHandle[slot] = 1;
        ecs.blend[slot] = BlendMode.ALPHA.id;
        ecs.sortKey[slot] = SortKey64.packLocalForBlend(0, BlendMode.ALPHA.id, 1, 0, z, 1);
    }

    @Test
    public void rejectedDirectSlotsDoNotMoveSurvivorAheadOfTransparentSprite() {
        world.process();
        transparentSprite(3);
        direct(0, 700, null);
        direct(0, 700, null);
        direct(0, 700, null);
        direct(0, 7, null);
        extract();
        assertEquals(2, queue.size);
        assertEquals(RenderSourceDomain.SOURCE_ECS, queue.sourceDomain[0]);
        assertEquals(RenderSourceDomain.SOURCE_VFX, queue.sourceDomain[1]);
    }

    @Test
    public void rejectedParticlesDoNotMoveSurvivorAheadOfTransparentSprite() throws Exception {
        seed(4, 1, 5, 1);
        transparentSprite(0);
        extract();
        assertEquals(2, queue.size);
        assertEquals(RenderSourceDomain.SOURCE_ECS, queue.sourceDomain[0]);
        assertEquals(RenderSourceDomain.SOURCE_VFX, queue.sourceDomain[1]);
    }

    @Test
    public void directOrderAfterEarlyRejectionPreservesGapsAndExplicitTies() throws Exception {
        seed(4, 1, 5, 1);
        int automatic = direct(0, 7, null);
        int explicit = direct(0, 8, null, games.pixscape.runtime.render.VfxAdmission.Priority.EXPLICIT);
        vfx.sortKey[explicit] = SortKey64.packLocalForBlend(0, BlendMode.ALPHA.id, 1, 0, 3, 0);
        extract();
        assertEquals(3, queue.size);
        assertEquals(explicit, queue.sourceSlot[1]);
        assertEquals(automatic, queue.sourceSlot[2]);
        assertEquals(4, SortKey64.unpackTieOrdered(queue.sortKey[2]));
    }

    @Test
    public void explicitBudgetRetainsLogicalHoles() {
        world.process();
        for (int n : new int[]{16383, 16384, 16385, 17000, 20000}) {
            vfx.clearFrame();
            for (int i = 0; i < 16; i++) {
                direct(0, 700, null);
            }
            for (int i = 0; i < n; i++) {
                direct(0, 20, null);
            }
            extract();
            assertEquals(Math.min(n, 16384), queue.size);
            assertEquals(queue.size, stats.vfxAdmitted);
            assertEquals(n - queue.size, stats.vfxOverflow);
            for (int i = 0; i < queue.size; i++) {
                assertEquals(i + 16, queue.sourceSlot[i]);
                assertEquals(i + 16, SortKey64.unpackTieOrdered(queue.sortKey[i]));
            }
        }
    }

    @Test
    public void particleOverflowAndDirectSlotsShareTheLimit() throws Exception {
        seed(20000, 20000, 5, 1);
        assertEquals(16384, vfx.activeCount);
        assertEquals(3616, stats.vfxOverflow);
        direct(0, 6, null);
        direct(0, 900, null);
        extract();
        assertEquals(3617, stats.vfxOverflow);
        assertEquals(1, stats.vfxRejectedCamera);
        assertEquals(16384, queue.size);
    }

    @Test
    public void projectionCornersAndRepeatedAxesSurviveRollAndResize() {
        for (int angle : new int[]{0, 15, 30, 45, 90, 135, 180, 270, -45}) {
            for (float zoom : new float[]{.5f, 1, 3}) {
                for (int width : new int[]{48, 192}) {
                    camera.setToOrtho(false, width, 96);
                    camera.zoom = zoom;
                    camera.rotate(angle);
                    camera.position.set(12345, -5432, 0);
                    world.process();
                    WorldRenderView view = world.getSystem(CullingSystem.class).frameView();
                    assertTrue(view.bounded);
                    for (int x : new int[]{-1, 1}) {
                        for (int y : new int[]{-1, 1}) {
                            com.badlogic.gdx.math.Vector3 p = new com.badlogic.gdx.math.Vector3(x, y, 0)
                                    .prj(new com.badlogic.gdx.math.Matrix4(camera.combined).inv());
                            assertTrue(view.overlaps(p.x, p.y, p.x, p.y, (byte) 0, 0));
                        }
                    }
                    assertTrue(view.overlaps(0, -5432, 2, -5430, RenderRepeatFlags.REPEAT_X, 0));
                    assertTrue(view.overlaps(12345, 0, 12347, 2, RenderRepeatFlags.REPEAT_Y, 0));
                    assertFalse(view.overlaps(0, 0, 2, 2, (byte) 0, 0));
                    assertTrue(view.overlaps(0, 0, 2, 2,
                            (byte) (RenderRepeatFlags.REPEAT_X | RenderRepeatFlags.REPEAT_Y), 0));
                }
            }
        }
    }

}
