package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.MathUtils;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.ActionsAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.component.TintComponent;
import games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.Harness;
import org.junit.Test;

import static games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.asset;
import static games.pixscape.runtime.engine.PublicActionsTest.target;
import static games.pixscape.runtime.engine.PublicActionsTest.visual;
import static org.junit.Assert.*;

public class ActionCompositionTest {
    @Test
    public void publicCollectExampleCreditsExactlyOnce() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            collect(h.engine, 1f);
            collect(h.engine, .125f, .125f, .125f, .125f, .125f, .125f, .125f, .125f);
            collect(h.engine, .1f, .2f, .15f, .4f, .15f);
            collect(h.engine, .73f, 4f);
        }
    }

    private static void collect(PixscapeEngine engine, float... steps) {
        EntityRef diamond = target(engine, 10);
        visual(engine, diamond);
        int[] credits = {0};
        Runnable creditDiamond = () -> credits[0]++;
        ActionsAPI a = engine.api().actions();

        ActionDefinition pulse = a.sequence(
            a.scaleTo(1.2f, 0.125f, Interpolation.sineOut),
            a.scaleTo(1f, 0.125f, Interpolation.sineIn)
        );

        ActionDefinition collect = a.sequence(
            a.repeat(2, pulse),
            a.parallel(
                a.moveTo(800f, 400f, 0.5f, Interpolation.pow2In),
                a.rotateByRad(MathUtils.PI2, 0.5f),
                a.sequence(a.delay(0.25f), a.fadeOut(0.25f))
            ),
            a.run(creditDiamond)
        );

        long token = a.start(diamond, collect);
        assertEquals(1f, collect.duration(), 0);
        engine.update(0);
        for (float dt : steps) {
            assertEquals(0, credits[0]);
            assertTrue(a.isRunning(token));
            engine.update(dt);
        }
        assertFalse(a.isRunning(token));
        assertEquals(1, credits[0]);
        assertEquals(800, diamond.transform().x(), 0);
        assertEquals(400, diamond.transform().y(), 0);
        assertEquals(1, diamond.transform().scaleX(), 0);
        assertEquals(MathUtils.PI2, diamond.transform().rotationRad(), 0);
        assertEquals(0x2468ac00, engine.getWorld().getMapper(TintComponent.class).get(diamond.entityId()).rgba);
        engine.update(1);
        assertEquals(1, credits[0]);
    }

    @Test
    public void parallelForwardsOnlyTheSlowestRemainderAndNeverReplaysShortBranches() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 0);
            ActionsAPI a = h.engine.api().actions();
            StringBuilder events = new StringBuilder();
            ActionDefinition[] branches = {
                a.sequence(a.delay(.25f), a.run(() -> events.append('a'))),
                a.sequence(a.delay(.5f), a.run(() -> events.append('b'))),
                a.sequence(a.delay(.25f), a.run(() -> events.append('c')))
            };
            ActionDefinition[] stages = {a.parallel(branches), a.moveBy(40, 0, 1)};
            ActionDefinition group = a.sequence(stages);
            branches[0] = stages[0] = null;
            long token = a.start(actor, group);
            h.engine.update(.25f);
            assertEquals("ac", events.toString());
            h.engine.update(.5f);
            assertEquals("acb", events.toString());
            assertEquals(10, actor.transform().x(), 0);
            h.engine.update(3);
            assertEquals("acb", events.toString());
            assertFalse(a.isRunning(token));
        }
    }

    @Test
    public void repeatedRelativeOffsetsAndSharedOccurrencesRecaptureOnEntry() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionsAPI a = h.engine.api().actions();
            EntityRef x = target(h.engine, 0), y = target(h.engine, 100);
            ActionDefinition part = a.moveBy(10, 0, .25f);
            ActionDefinition pair = a.sequence(part, part);
            ActionDefinition loops = a.repeat(2, pair);
            long one = a.start(x, loops);
            h.engine.update(.25f);
            assertEquals(10, x.transform().x(), 0);
            x.transform().setPosition(20, 0);
            long two = a.start(y, loops);
            h.engine.update(.625f);
            assertEquals(45, x.transform().x(), 0);
            assertEquals(125, y.transform().x(), 0);
            h.engine.update(.125f);
            assertFalse(a.isRunning(one));
            assertTrue(a.isRunning(two));
            assertEquals(50, x.transform().x(), 0);
            h.engine.update(1);
            assertEquals(140, y.transform().x(), 0);
        }
    }

    @Test
    public void instantaneousStepsCrossNestedBoundariesButExternalZeroIsInert() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 0);
            ActionsAPI a = h.engine.api().actions();
            int[] calls = {0};
            ActionDefinition tick = a.run(() -> calls[0]++);
            ActionDefinition zero = a.repeat(0, a.forever(a.delay(.5f)));
            assertEquals(0, zero.duration(), 0);
            long token = a.start(actor, a.sequence(tick, a.repeat(10, a.delay(.1f)),
                    a.parallel(a.sequence(a.delay(0), a.repeat(3, tick)), a.sequence(), a.parallel()),
                    zero, a.moveTo(5, 6, 0), tick));
            h.engine.update(0);
            assertEquals(0, calls[0]);
            h.engine.update(1f);
            assertFalse(a.isRunning(token));
            assertEquals(5, calls[0]);
            assertEquals(5, actor.transform().x(), 0);
            assertThrows(IllegalArgumentException.class, () -> a.repeat(-1, tick));
            assertThrows(IllegalArgumentException.class, () -> a.repeat(0, null));
            assertThrows(IllegalArgumentException.class, () -> a.forever(a.sequence(zero,
                    a.parallel(a.repeat(3, tick), a.delay(0)))));
            assertThrows(IllegalArgumentException.class, () -> a.forever(a.sequence()));
            assertThrows(IllegalArgumentException.class, () -> a.run(null));
            assertThrows(IllegalArgumentException.class, () -> a.sequence(tick, null));
            assertThrows(IllegalArgumentException.class, () -> a.parallel((ActionDefinition[]) null));
            assertThrows(IllegalArgumentException.class, () -> a.sequence(() -> 1f));
            assertThrows(IllegalArgumentException.class, () -> a.repeat(2, a.delay(Float.MAX_VALUE)));
        }
    }

    @Test(timeout = 10000)
    public void foreverCanBeStoppedAndYieldsWhenRemainderCannotDecrease() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 0);
            ActionsAPI a = h.engine.api().actions();
            int[] calls = {0};
            ActionDefinition tick = a.run(() -> calls[0]++);
            ActionDefinition pulse = a.sequence(a.moveBy(3, 0, .25f), tick);
            long token = a.start(actor, a.forever(pulse));
            assertEquals(Float.POSITIVE_INFINITY, a.forever(pulse).duration(), 0);
            h.engine.update(.625f);
            assertEquals(2, calls[0]);
            assertEquals(7.5f, actor.transform().x(), 0);
            h.engine.update(.125f);
            assertEquals(3, calls[0]);
            a.cancel(token);
            h.engine.update(1);
            assertEquals(3, calls[0]);
            long tiny = a.start(actor, a.forever(a.sequence(a.delay(Float.MIN_VALUE), tick)));
            h.engine.update(1);
            assertEquals(4, calls[0]);
            assertTrue(a.isRunning(tiny));
            a.cancel(tiny);
        }
    }

    @Test
    public void validatesBeforeReplacingAllOwnersAndReservesEvenFutureChannels() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 0);
            EntityRef alias = h.engine.api().entities().requireEntityId(actor.entityId());
            ActionsAPI a = h.engine.api().actions();
            ActionDefinition move = a.moveTo(10, 0, 1);
            ActionDefinition spin = a.rotateByRad(1, 1);
            long position = a.start(actor, move);
            long scale = a.start(actor, a.scaleTo(2, 1));
            long rotation = a.start(actor, spin);
            long delay = a.start(actor, a.delay(3));
            assertThrows(IllegalArgumentException.class, () -> a.parallel(a.sequence(a.delay(1), move),
                    a.repeat(2, a.parallel(a.moveBy(2, 1, 2), spin))));
            assertThrows(IllegalArgumentException.class, () -> a.start(alias,
                    a.sequence(move, spin, a.fadeIn(1))));
            assertTrue(a.isRunning(position));
            assertTrue(a.isRunning(rotation));
            long plan = a.start(alias, a.sequence(a.delay(1), a.parallel(move, spin),
                    a.run(() -> fail("Replaced composition finished"))));
            assertFalse(a.isRunning(position));
            assertFalse(a.isRunning(rotation));
            assertTrue(a.isRunning(scale));
            assertTrue(a.isRunning(delay));
            assertTrue(a.isRunning(plan));
            a.start(actor, spin);
            assertFalse(a.isRunning(plan));
            h.engine.update(4);
            assertEquals(0, actor.transform().x(), 0);
            assertEquals(2, actor.transform().scaleX(), 0);
            assertEquals(1, actor.transform().rotationRad(), 0);
        }
    }

    @Test
    public void callbacksCanCancelReplaceAndReuseSlotsWithoutResumingOldBranches() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 0);
            ActionsAPI a = h.engine.api().actions();
            long[] ids = new long[4];
            ActionDefinition forbidden = a.run(() -> fail("Canceled child ran"));
            ActionDefinition replacement = a.sequence(a.moveBy(10, 0, 1), a.delay(0));
            ids[0] = a.start(actor, a.sequence(a.parallel(a.run(() -> {
                a.cancel(ids[1]);
                ids[2] = a.start(actor, replacement);
            }), forbidden), a.moveBy(100, 0, 1), forbidden));
            ids[1] = a.start(actor, forbidden);
            ids[3] = a.start(actor, a.repeat(2, a.sequence(a.run(() -> a.cancel(ids[3])), forbidden)));
            h.engine.update(2);
            assertFalse(a.isRunning(ids[0]));
            assertFalse(a.isRunning(ids[1]));
            assertTrue(a.isRunning(ids[2]));
            assertFalse(a.isRunning(ids[3]));
            assertEquals(0, actor.transform().x(), 0);
            h.engine.update(0);
            a.cancel(ids[0]);
            h.engine.update(.5f);
            assertEquals(5, actor.transform().x(), 0);
            h.engine.update(.5f);
            assertFalse(a.isRunning(ids[2]));
        }
    }

    @Test
    public void failedCallbackStopsOnlyItsTreeAndDoesNotSkipOtherRoots() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 0);
            ActionsAPI a = h.engine.api().actions();
            long failed = a.start(actor, a.sequence(a.run(() -> {
                throw new UnsupportedOperationException();
            }), a.run(() -> fail("Continued after exception"))));
            long other = a.start(actor, a.sequence(a.delay(.5f), a.moveBy(10, 0, .5f)));
            h.engine.update(1);
            assertFalse(a.isRunning(failed));
            assertFalse(a.isRunning(other));
            assertEquals(10, actor.transform().x(), 0);
        }
    }

    @Test
    public void recyclingAndSceneReplacementRetireWholeTrees() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 0);
            h.frame(0);
            ActionsAPI a = h.engine.api().actions();
            ActionDefinition plan = a.forever(a.sequence(a.moveBy(1, 0, 1),
                    a.run(() -> fail("Stale callback"))));
            long token = a.start(actor, plan);
            h.engine.update(.5f);
            actor.remove();
            h.engine.render();
            EntityRef fresh = target(h.engine, 10);
            assertEquals(actor.entityId(), fresh.entityId());
            assertFalse(a.isRunning(token));
            h.engine.update(2);
            assertEquals(10, fresh.transform().x(), 0);
            long second = a.start(fresh, plan);
            h.ready();
            assertFalse(a.isRunning(second));
            h.engine.update(2);
            assertThrows(IllegalStateException.class, () -> a.start(fresh, plan));
        }
    }
}
