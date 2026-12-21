package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Bezier;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Interpolation;
import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.ActionsAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.Harness;
import org.junit.Test;

import static games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.asset;
import static org.junit.Assert.*;

/** Desktop JVM only. All references, the definition, tokens and readings precede the windows. */
public class ActionAllocationTest {
    private static final int RESERVED = 64;
    private static final int BURST = 256;

    @Test
    public void sharedMotionReusesBranchesPointsAndIdentityIndex() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            AllocationCounter counter = new AllocationCounter();
            Vector2[] points = new Vector2[BURST];
            for (int i = 0; i < BURST; i++) {
                points[i] = new Vector2();
            }
            long[] ids = new long[BURST];
            long[] first = new long[4], second = new long[4];
            ActionsAPI actions = h.engine.api().actions();
            Vector2 end = new Vector2(10, 5);
            var path = new Bezier<>(new Vector2(), new Vector2(3, 5), end);
            long start = counter.bytes();
            var plan = actions.sequence(actions.followPath(path, 1).speed(20), actions.homeTo(end).speed(30));
            long build = counter.bytes() - start;
            for (int i = 0; i < 400; i++) {
                motionBurst(h.engine, actions, plan, points, ids, counter, first);
            }
            h.ready();
            actions = h.engine.api().actions();
            actions.reserve(RESERVED);
            motionBurst(h.engine, actions, plan, points, ids, counter, first);
            motionBurst(h.engine, actions, plan, points, ids, counter, second);
            System.out.println("Motion bytes plan=" + build + " first=" + java.util.Arrays.toString(first)
                    + " second=" + java.util.Arrays.toString(second));
            assertTrue(first[0] > 0);
            assertArrayEquals(new long[4], second);
        }
    }

    private static void motionBurst(PixscapeEngine engine, ActionsAPI actions, ActionDefinition plan,
                                    Vector2[] points, long[] ids, AllocationCounter counter, long[] bytes) {
        long start = counter.bytes();
        for (int i = 0; i < points.length; i++) {
            ids[i] = actions.start(points[i], plan);
        }
        bytes[0] = counter.bytes() - start;
        start = counter.bytes();
        engine.update(.1f);
        bytes[1] = counter.bytes() - start;
        start = counter.bytes();
        for (int i = 0; i < points.length; i += 2) {
            actions.cancel(ids[i]);
        }
        bytes[2] = counter.bytes() - start;
        start = counter.bytes();
        engine.update(2);
        bytes[3] = counter.bytes() - start;
        if (actions.isRunning(ids[0]) || actions.isRunning(ids[1])) {
            throw new AssertionError("Burst did not finish");
        }
    }

    private static final class Timer extends ActionExecutions.Definition {
        int samples, finishes;

        Timer() {
            super(1f);
        }

        @Override
        void apply(ActionExecutions.Execution entry, float progress, boolean firstStep, boolean done) {
            samples++;
        }

        @Override
        void finish(EntityRef target, float unused) {
            finishes++;
        }
    }

    @Test
    public void preparedAndRepeatedBurstsDoNotAllocate() throws Exception {
        try (Harness h = new Harness(asset())) {
            PixscapeEngine engine = h.engine;
            AllocationCounter counter = new AllocationCounter();
            EntityRef[] targets = new EntityRef[BURST];
            long[] ids = new long[BURST];
            long[] small = new long[4], first = new long[4], second = new long[4];
            Timer timer = new Timer();

            h.ready();
            prepare(engine, targets);
            idle(engine);
            ActionExecutions warm = engine.actions();
            warm.reserve(RESERVED);
            // Exercise both shapes on the throwaway World before measuring a fresh pool.
            for (int i = 0; i < 750; i++) {
                burst(engine, warm, timer, targets, ids, RESERVED, counter, small);
                burst(engine, warm, timer, targets, ids, BURST, counter, first);
            }
            h.ready();
            prepare(engine, targets);
            idle(engine);
            long start = counter.bytes();
            idle(engine);
            long empty = counter.bytes() - start;
            start = counter.bytes();
            ActionExecutions actions = engine.actions();
            long context = counter.bytes() - start;
            start = counter.bytes();
            actions.reserve(RESERVED);
            long reserve = counter.bytes() - start;
            burst(engine, actions, timer, targets, ids, RESERVED, counter, small);
            burst(engine, actions, timer, targets, ids, BURST, counter, first);
            burst(engine, actions, timer, targets, ids, BURST, counter, second);
            start = counter.bytes();
            idle(engine);
            long reusedEmpty = counter.bytes() - start;

            System.out.println("ACT2 bytes idle=" + empty + " context=" + context + " reserve64=" + reserve
                    + " [start, advance, cancel, finish] prepared64=" + java.util.Arrays.toString(small)
                    + " first256=" + java.util.Arrays.toString(first)
                    + " second256=" + java.util.Arrays.toString(second) + " idleAfter=" + reusedEmpty);
            assertEquals(0, empty);
            assertEquals(0, reusedEmpty);
            assertArrayEquals(new long[4], small);
            assertTrue("The first overflow must obtain new execution slots", first[0] > 0);
            assertArrayEquals(new long[4], second);
        }
    }

    @Test
    public void publicPropertiesAllocateOnlyForDefinitionsFacadesAndCapacityGrowth() throws Exception {
        try (Harness h = new Harness(asset())) {
            PixscapeEngine engine = h.engine;
            AllocationCounter counter = new AllocationCounter();
            EntityRef[] targets = new EntityRef[BURST / 4];
            long[] ids = new long[BURST];
            long[] small = new long[4], first = new long[4], second = new long[4];
            ActionDefinition[] definitions = new ActionDefinition[10];
            h.ready();
            prepareVisuals(engine, targets);
            ActionsAPI warm = engine.api().actions();
            warm.reserve(RESERVED);
            for (int i = 0; i < 500; i++) {
                definitions(warm, definitions);
                propertyBurst(engine, warm, definitions, targets, ids, BURST, counter, first);
            }

            h.ready();
            prepareVisuals(engine, targets);
            ActionsAPI actions = engine.api().actions();
            actions.reserve(RESERVED);
            long start = counter.bytes();
            definitions(actions, definitions);
            long create = counter.bytes() - start;
            start = counter.bytes();
            targets[0].transform();
            long transform = counter.bytes() - start;
            start = counter.bytes();
            targets[0].sprite();
            long sprite = counter.bytes() - start;
            for (EntityRef ref : targets) {
                ref.transform();
                ref.sprite();
            }
            propertyBurst(engine, actions, definitions, targets, ids, RESERVED, counter, small);
            propertyBurst(engine, actions, definitions, targets, ids, BURST, counter, first);
            propertyBurst(engine, actions, definitions, targets, ids, BURST, counter, second);
            System.out.println("ACT3 bytes definitions10=" + create + " transform=" + transform
                    + " sprite=" + sprite + " [start, advance, cancel, finish] prepared64="
                    + java.util.Arrays.toString(small) + " first256=" + java.util.Arrays.toString(first)
                    + " second256=" + java.util.Arrays.toString(second));
            assertTrue(create > 0);
            assertArrayEquals(new long[4], small);
            assertTrue(first[0] > 0);
            assertArrayEquals(new long[4], second);
        }
    }

    @Test
    public void preparedCompositionTreesAndSecondBurstDoNotAllocate() throws Exception {
        try (Harness h = new Harness(asset())) {
            PixscapeEngine engine = h.engine;
            AllocationCounter counter = new AllocationCounter();
            EntityRef[] targets = new EntityRef[64];
            long[] ids = new long[targets.length];
            long[] small = new long[4], first = new long[4], second = new long[4];
            int[] credits = {0};
            Runnable credit = () -> credits[0]++;
            h.ready();
            prepareVisuals(engine, targets);
            ActionsAPI warm = engine.api().actions();
            for (int i = 0; i < 500; i++) {
                compositionBurst(engine, warm, collection(warm, credit), targets, ids, 64, counter, first);
            }

            h.ready();
            prepareVisuals(engine, targets);
            ActionsAPI actions = engine.api().actions();
            long start = counter.bytes();
            ActionDefinition plan = collection(actions, credit);
            long create = counter.bytes() - start;
            start = counter.bytes();
            actions.reserve(8 * 12);
            long reserve = counter.bytes() - start;
            credits[0] = 0;
            compositionBurst(engine, actions, plan, targets, ids, 8, counter, small);
            compositionBurst(engine, actions, plan, targets, ids, 64, counter, first);
            compositionBurst(engine, actions, plan, targets, ids, 64, counter, second);
            System.out.println("ACT4 bytes definitions=" + create + " reserve96=" + reserve
                    + " [start, transitions, cancel, finish] prepared8=" + java.util.Arrays.toString(small)
                    + " first64=" + java.util.Arrays.toString(first)
                    + " second64=" + java.util.Arrays.toString(second));
            assertEquals(4 + 32 + 32, credits[0]);
            assertTrue(create > 0);
            assertTrue(reserve > 0);
            assertArrayEquals(new long[4], small);
            assertTrue(first[0] > 0);
            assertArrayEquals(new long[4], second);
        }
    }

    private static ActionDefinition collection(ActionsAPI a, Runnable credit) {
        ActionDefinition pulse = a.sequence(a.scaleTo(1.2f, .125f, Interpolation.sineOut),
                a.scaleTo(1f, .125f, Interpolation.sineIn));
        return a.sequence(a.repeat(2, pulse),
                a.parallel(a.moveTo(800, 400, .5f, Interpolation.pow2In),
                        a.rotateByRad(com.badlogic.gdx.math.MathUtils.PI2, .5f),
                        a.sequence(a.delay(.25f), a.fadeOut(.25f))), a.run(credit));
    }

    private static void compositionBurst(PixscapeEngine engine, ActionsAPI a, ActionDefinition plan,
                                         EntityRef[] targets, long[] ids, int count,
                                         AllocationCounter counter, long[] bytes) {
        for (int i = 0; i < count; i++) {
            targets[i].transform().setScale(1).setPosition(0, 0).setRotationRad(0);
            targets[i].sprite().setAlpha(1);
        }
        long start = counter.bytes();
        for (int i = 0; i < count; i++) {
            ids[i] = a.start(targets[i], plan);
        }
        long started = counter.bytes();
        engine.update(.375f);
        engine.update(.5f);
        long transitioned = counter.bytes();
        for (int i = 0; i < count / 2; i++) {
            a.cancel(ids[i]);
        }
        long canceled = counter.bytes();
        engine.update(.125f);
        long finished = counter.bytes();
        bytes[0] = started - start;
        bytes[1] = transitioned - started;
        bytes[2] = canceled - transitioned;
        bytes[3] = finished - canceled;
        for (int i = 0; i < count; i++) {
            assertFalse(a.isRunning(ids[i]));
        }
        assertEquals(450, targets[0].transform().x(), 0);
        assertEquals(800, targets[count - 1].transform().x(), 0);
    }

    private static void prepareVisuals(PixscapeEngine engine, EntityRef[] targets) {
        for (int i = 0; i < targets.length; i++) {
            targets[i] = PublicActionsTest.target(engine, i);
            PublicActionsTest.visual(engine, targets[i]);
        }
    }

    private static void definitions(ActionsAPI actions, ActionDefinition[] out) {
        out[0] = actions.moveBy(8, 2, 1, Interpolation.sine);
        out[1] = actions.rotateByRad(.25f, 1);
        out[2] = actions.scaleTo(2, 3, 1);
        out[3] = actions.alphaTo(.1f, 1);
        out[4] = actions.moveTo(5, 1, 1);
        out[5] = actions.rotateToRad(-3, 1);
        out[6] = actions.scaleTo(1f, 1f);
        out[7] = actions.fadeOut(1);
        out[8] = actions.fadeIn(1);
        out[9] = actions.delay(1);
    }

    private static void propertyBurst(PixscapeEngine engine, ActionsAPI actions, ActionDefinition[] definitions,
                                      EntityRef[] targets, long[] ids, int count, AllocationCounter counter,
                                      long[] bytes) {
        for (int i = 0; i < count / 4; i++) {
            targets[i].transform().setScale(1).setPosition(0, 0).setRotationRad(0);
            targets[i].sprite().setAlpha(1);
        }
        long before = counter.bytes();
        for (int i = 0; i < count; i++) {
            ids[i] = actions.start(targets[i / 4], definitions[i % 4]);
        }
        long started = counter.bytes();
        engine.update(.25f);
        long advanced = counter.bytes();
        for (int i = 0; i < count / 2; i++) {
            actions.cancel(ids[i]);
        }
        long canceled = counter.bytes();
        engine.update(.75f);
        long finished = counter.bytes();
        bytes[0] = started - before;
        bytes[1] = advanced - started;
        bytes[2] = canceled - advanced;
        bytes[3] = finished - canceled;
        for (int i = 0; i < count; i++) {
            assertFalse(actions.isRunning(ids[i]));
        }
        assertEquals(1.25f, targets[0].transform().scaleX(), 0);
        assertEquals(8, targets[count / 4 - 1].transform().x(), 0);
        assertEquals(3, targets[count / 4 - 1].transform().scaleY(), 0);
    }

    private static void prepare(PixscapeEngine engine, EntityRef[] targets) {
        for (int i = 0; i < targets.length; i++) {
            targets[i] = engine.api().entities().requireEntityId(engine.getWorld().create());
        }
    }

    private static void idle(PixscapeEngine engine) {
        for (int i = 0; i < 10000; i++) {
            engine.update(.01f);
        }
    }

    private static void burst(PixscapeEngine engine, ActionExecutions actions, Timer timer, EntityRef[] targets,
                              long[] ids, int count, AllocationCounter counter, long[] bytes) {
        timer.samples = timer.finishes = 0;
        long before = counter.bytes();
        for (int i = 0; i < count; i++) {
            ids[i] = actions.start(targets[i], timer);
        }
        long started = counter.bytes();
        engine.update(.25f);
        long advanced = counter.bytes();
        for (int i = 0; i < count; i += 2) {
            actions.cancel(ids[i]);
        }
        long canceled = counter.bytes();
        engine.update(.75f);
        long finished = counter.bytes();

        bytes[0] = started - before;
        bytes[1] = advanced - started;
        bytes[2] = canceled - advanced;
        bytes[3] = finished - canceled;
        assertEquals(count + count / 2, timer.samples);
        assertEquals(count / 2, timer.finishes);
        for (int i = 0; i < count; i++) {
            assertFalse(actions.isRunning(ids[i]));
        }
    }
}
