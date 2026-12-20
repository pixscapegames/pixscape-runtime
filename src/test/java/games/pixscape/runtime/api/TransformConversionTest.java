package games.pixscape.runtime.api;

import com.artemis.World;
import com.badlogic.gdx.math.Affine2;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.component.GameObjectComponent;
import games.pixscape.runtime.component.GameObjectMemberComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.component.physics.PhysicsRuntimeBodyComponent;
import games.pixscape.runtime.engine.PixscapeEngine;
import games.pixscape.runtime.hierarchy.GameObjectTransformMath;
import games.pixscape.runtime.hierarchy.WorldTransformState;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.system.GameObjectHierarchySystem;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.*;

public class TransformConversionTest {
    private final EntityRefIdentitySafetyTest fixtures = new EntityRefIdentitySafetyTest();
    private PixscapeEngine engine;

    @BeforeClass
    public static void loadNatives() {
        EntityRefIdentitySafetyTest.loadNatives();
    }

    private static PixscapeEngine createEngine() {
        PixscapeEngine result = new PixscapeEngine();
        result.setRenderSubmitSystemSupplier(() -> new com.artemis.BaseSystem() {
            @Override
            protected void processSystem() {
            }
        });
        result.initEmptyRuntime();
        result.getIdentityRegistry().bind(result.getWorld(), new SceneMetaRuntime());
        return result;
    }

    @Before
    public void start() {
        fixtures.installLibGdxProxies();
        engine = createEngine();
    }

    @After
    public void stop() {
        try {
            engine.dispose();
        } finally {
            fixtures.restoreLibGdx();
        }
    }

    private static EntityRef create(PixscapeEngine engine) {
        World world = engine.getWorld();
        int id = world.create();
        world.getMapper(TransformComponent.class).create(id);
        return engine.api().entities().ofEntityId(id);
    }

    private static void bits(float x, float y, Vector2 out) {
        assertEquals(Float.floatToRawIntBits(x), Float.floatToRawIntBits(out.x));
        assertEquals(Float.floatToRawIntBits(y), Float.floatToRawIntBits(out.y));
    }

    private static void check(TransformFacade f, Affine2 m, float x, float y) {
        Vector2 out = new Vector2();
        assertSame(out, f.localToWorld(x, y, out));
        bits(m.m00 * x + m.m01 * y + m.m02, m.m10 * x + m.m11 * y + m.m12, out);
        assertSame(out, f.localVectorToWorld(x, y, out));
        bits(m.m00 * x + m.m01 * y, m.m10 * x + m.m11 * y, out);
        float det = m.m00 * m.m11 - m.m01 * m.m10;
        if (!Float.isFinite(det) || Math.abs(det) <= 0.000001f) {
            out.set(8, 9);
            assertThrows(IllegalStateException.class, () -> f.worldToLocal(x, y, out));
            bits(8, 9, out);
            assertThrows(IllegalStateException.class, () -> f.worldVectorToLocal(x, y, out));
            bits(8, 9, out);
            return;
        }
        float dx = x - m.m02;
        float dy = y - m.m12;
        assertSame(out, f.worldToLocal(x, y, out));
        bits((m.m11 * dx - m.m01 * dy) / det, (m.m00 * dy - m.m10 * dx) / det, out);
        assertSame(out, f.worldVectorToLocal(x, y, out));
        bits((m.m11 * x - m.m01 * y) / det, (m.m00 * y - m.m10 * x) / det, out);
    }

    @Test
    public void unpublishedFramesMatchMemberMathExactly() {
        for (boolean pivot : new boolean[]{false, true}) {
            EntityRef ref = create(engine);
            World world = engine.getWorld();
            if (pivot) {
                world.getMapper(GameObjectComponent.class).create(ref.entityId());
            }
            TransformComponent t = world.getMapper(TransformComponent.class).get(ref.entityId());
            t.x = 13.25f;
            t.y = -7.5f;
            t.originX = -2.5f;
            t.originY = 2.75f;
            for (float angle : new float[]{0f, -0f, .73f, -4.25f}) {
                t.rotationRad = angle;
                for (float scale : new float[]{-3.4f, 0, 1e-6f, Math.nextUp(1e-6f), 1.5f}) {
                    t.scaleX = scale;
                    t.scaleY = -1;
                    Affine2 m = GameObjectTransformMath.toMemberFrame(t, pivot, new Affine2());
                    check(ref.transform(), m, 2.3f, -7.4f);
                    check(ref.transform(), m, -0f, 0f);
                }
            }
        }
    }

    @Test
    public void memberAndBodyRequirePublishedPoseAndFailuresDoNotWrite() {
        World world = engine.getWorld();
        WorldTransformState poses = world.getSystem(GameObjectHierarchySystem.class).worldTransforms();
        for (boolean body : new boolean[]{false, true}) {
            EntityRef ref = create(engine);
            int id = ref.entityId();
            if (body) {
                world.getMapper(PhysicsRuntimeBodyComponent.class).create(id);
            } else {
                world.getMapper(GameObjectMemberComponent.class).create(id);
            }
            TransformFacade f = ref.transform();
            Vector2 out = new Vector2(8, 9);
            assertThrows(IllegalArgumentException.class, () -> f.localToWorld(Float.NaN, 0, out));
            assertThrows(IllegalArgumentException.class, () -> f.worldToLocal(1, 0, null));
            assertThrows(IllegalStateException.class, () -> f.localToWorld(1, 0, out));
            assertThrows(IllegalStateException.class, () -> f.worldVectorToLocal(1, 0, out));
            bits(8, 9, out);
            TransformComponent pose = new TransformComponent();
            pose.rotationRad = .81f;
            pose.x = 47;
            pose.scaleX = -3;
            pose.scaleY = 2;
            poses.setResolved(id, pose);
            Affine2 frame = GameObjectTransformMath.toFrame(pose, new Affine2());
            check(f, frame, 2, 3);
            poses.clear(id);
            assertThrows(IllegalStateException.class, () -> f.localVectorToWorld(1, 0, out));
            bits(8, 9, out);
        }
    }

    @Test
    public void nestedConversionUsesIndependentEnginePose() {
        PixscapeEngine other = createEngine();
        try {
            TransformFacade first = create(engine).transform();
            TransformFacade second = create(other).transform();
            first.setPosition(7, -3);
            second.setPosition(-5, 6);
            Vector2 inner = new Vector2();
            Vector2 outer = new Vector2() {
                @Override
                public Vector2 set(float x, float y) {
                    second.worldToLocal(3, 5, inner);
                    return super.set(x, y);
                }
            };
            first.localToWorld(3, 5, outer);
            bits(10, 2, outer);
            bits(8, -1, inner);
        } finally {
            other.dispose();
        }
    }

    private static long conversions(AllocationCounter counter, EntityRef[] refs, Vector2 out) {
        long start = counter.bytes();
        for (EntityRef ref : refs) {
            TransformFacade f = ref.transform();
            f.localToWorld(2, 3, out);
            f.worldToLocal(out.x, out.y, out);
            f.localVectorToWorld(out.x, out.y, out);
            f.worldVectorToLocal(out.x, out.y, out);
        }
        return counter.bytes() - start;
    }

    @Test
    public void onlyOneHandleFacadeAndNoDeferredFrameAllocation() {
        AllocationCounter counter = new AllocationCounter();
        int id = create(engine).entityId();
        Vector2 out = new Vector2();
        EntityRef[] refs = new EntityRef[512];
        for (int batch = 0; batch < 24; batch++) {
            if (batch == 12) {
                engine.getWorld().process();
            }
            for (int i = 0; i < refs.length; i++) {
                refs[i] = engine.api().entities().ofEntityId(id);
            }
            // Both facades only need the existing entity handle. Calibrate on this VM.
            long start = counter.bytes();
            for (EntityRef ref : refs) {
                ref.particles();
            }
            long control = counter.bytes() - start;
            start = counter.bytes();
            for (EntityRef ref : refs) {
                ref.transform();
            }
            long creation = counter.bytes() - start;
            long first = conversions(counter, refs, out);
            long repeat = conversions(counter, refs, out);
            if (batch == 11 || batch == 23) {
                assertTrue(control > 0);
                assertEquals(control, creation);
                assertEquals(0, first);
                assertEquals(0, repeat);
                bits(2, 3, out);
            }
        }
    }
}
