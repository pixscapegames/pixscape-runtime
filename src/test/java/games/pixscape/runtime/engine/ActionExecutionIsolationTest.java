package games.pixscape.runtime.engine;

import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.engine.ActionExecutions.Definition;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.Harness;
import org.junit.Test;

import static games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.asset;
import static org.junit.Assert.*;

public class ActionExecutionIsolationTest {
    @Test
    public void sameDefinitionHasIndependentClocksAndOnlyStartSchedulesIt() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            PixscapeEngine engine = h.engine;
            EntityRef first = target(engine, 10);
            EntityRef second = target(engine, 20);
            Probe probe = new Probe(first);
            ActionExecutions.Definition action = probe.timer(1f);
            engine.update(.5f);
            assertEquals(0, probe.samples);
            assertEquals(10, first.transform().x(), 0);
            assertEquals(20, second.transform().x(), 0);

            ActionExecutions actions = engine.actions();
            long a = actions.start(first, action);
            assertTrue(actions.isRunning(a));
            assertEquals(0, probe.samples);
            assertEquals(10, first.transform().x(), 0);
            engine.update(.25f);
            long b = actions.start(second, action);
            assertNotEquals(a, b);
            assertEquals(20, second.transform().x(), 0);
            assertEquals(1, probe.samples);
            engine.update(.25f);
            assertEquals(.5f, probe.firstProgress, 0);
            assertEquals(.25f, probe.otherProgress, 0);

            actions.cancel(a);
            actions.cancel(a);
            assertFalse(actions.isRunning(a));
            assertTrue(actions.isRunning(b));
            engine.update(1f);
            engine.update(1f);
            assertFalse(actions.isRunning(b));
            assertEquals(.5f, probe.firstProgress, 0);
            assertEquals(1f, probe.otherProgress, 0);
            assertEquals(4, probe.samples);
            assertEquals(1, probe.finishes);
            assertSame(second, probe.finished);
            assertEquals(.25f, probe.remaining, 0);
        }
    }

    @Test
    public void livenessCallbackCannotReleaseTheReplacementExecution() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var actions = h.engine.api().actions();
            EntityRef next = target(h.engine, 0);
            Probe probe = new Probe(next);
            class Target implements games.pixscape.runtime.api.ActionTarget {
                long first, replacement;

                @Override
                public boolean alive() {
                    if (first == 0) {
                        return true;
                    }
                    actions.cancel(first);
                    replacement = h.engine.actions().start(next, probe.timer(1));
                    return false;
                }
            }
            Target target = new Target();
            target.first = actions.start(target, actions.delay(1));
            Object slot = field(h.engine.actions(), "first");
            assertFalse(actions.isRunning(target.first));
            assertSame(slot, field(h.engine.actions(), "first"));
            actions.cancel(target.first);
            assertTrue(actions.isRunning(target.replacement));
            h.engine.update(1);
            h.engine.update(1);
            assertFalse(actions.isRunning(target.replacement));
            assertEquals(1, probe.finishes);
            assertSame(next, probe.finished);
        }
    }

    @Test
    public void cancelDuringPositionCaptureCannotWriteWithTheReplacementToken() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var actions = h.engine.api().actions();
            class Target implements games.pixscape.runtime.api.ActionTarget.Position {
                long first, replacement;

                @Override
                public float x() {
                    actions.cancel(first);
                    replacement = actions.start(this, actions.delay(1));
                    return 0;
                }

                @Override
                public float y() {
                    return 0;
                }

                @Override
                public void setPosition(float x, float y) {
                    fail("A canceled action cannot write through a reused slot.");
                }
            }
            Target target = new Target();
            target.first = actions.start(target, actions.moveTo(5, 6, 1));
            Object slot = field(h.engine.actions(), "first");
            h.engine.update(.5f);
            assertSame(slot, field(h.engine.actions(), "first"));
            assertFalse(actions.isRunning(target.first));
            assertTrue(actions.isRunning(target.replacement));
            h.engine.update(1);
            assertFalse(actions.isRunning(target.replacement));
        }
    }

    @Test
    public void cancellationAndNestedStartsCanReuseCurrentAndPendingSlots() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef a = target(h.engine, 1), b = target(h.engine, 2);
            ActionExecutions actions = h.engine.actions();
            Probe canceled = new Probe(a);
            Probe later = new Probe(a);
            Definition nested = later.timer(1f);
            long[] ids = new long[4];
            ids[0] = actions.start(a, new Definition(.25f) {
                @Override
                void apply(ActionExecutions.Execution entry, float progress, boolean firstStep, boolean done) {
                    assertEquals(.25f, h.engine.getWorld().getDelta(), 0);
                    actions.cancel(ids[1]);
                    actions.cancel(ids[0]);
                    assertFalse(actions.isRunning(ids[0]));
                    assertFalse(actions.isRunning(ids[1]));
                    ids[2] = actions.start(b, nested);
                    ids[3] = actions.start(a, nested);
                }

                @Override
                void finish(EntityRef target, float remaining) {
                    fail("Self cancellation must suppress completion");
                }
            });
            ids[1] = actions.start(b, canceled.timer(.25f));
            Probe survivor = new Probe(a);
            long existing = actions.start(a, survivor.timer(.25f));
            h.engine.update(.25f);
            assertEquals(0, canceled.samples);
            assertEquals(0, later.samples);
            assertEquals(1, survivor.finishes);
            assertFalse(actions.isRunning(existing));
            actions.cancel(ids[0]);
            actions.cancel(ids[1]);
            assertTrue(actions.isRunning(ids[2]));
            assertTrue(actions.isRunning(ids[3]));
            h.engine.update(0f);
            assertEquals(0, later.samples);
            h.engine.update(.5f);
            assertEquals(.5f, later.firstProgress, 0);
            assertEquals(.5f, later.otherProgress, 0);
            h.engine.update(.5f);
            assertEquals(2, later.finishes);
        }
    }

    @Test
    public void completionCanStartAgainWithoutConsumingTheOvershoot() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionExecutions actions = h.engine.actions();
            EntityRef actor = target(h.engine, 1);
            Probe next = new Probe(actor);
            long[] tokens = new long[2];
            Definition later = next.timer(1);
            tokens[0] = actions.start(actor, new Definition(1f) {
                @Override
                void apply(ActionExecutions.Execution entry, float progress, boolean firstStep, boolean done) {
                    assertEquals(1f, progress, 0);
                }

                @Override
                void finish(EntityRef target, float unused) {
                    assertFalse(actions.isRunning(tokens[0]));
                    assertEquals(4f, unused, 0);
                    tokens[1] = actions.start(actor, later);
                }
            });
            h.engine.update(5f);
            assertEquals(0, next.samples);
            actions.cancel(tokens[0]);
            assertTrue(actions.isRunning(tokens[1]));
            h.engine.update(1f);
            assertEquals(1, next.finishes);
        }
    }

    @Test
    public void artemisRecyclingDoesNotTransferActions() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionExecutions actions = h.engine.actions();
            EntityRef old = target(h.engine, 3);
            EntityRef other = target(h.engine, 5);
            h.frame(0);
            Probe probe = new Probe(old);
            Definition timer = probe.timer(1f);
            long a = actions.start(old, timer);
            long b = actions.start(other, timer);
            long c = actions.start(h.engine.api().entities().requireEntityId(old.entityId()), timer);
            long d = actions.start(old, timer);
            actions.cancel(c);
            old.remove();
            h.engine.render();
            assertFalse(old.exists());
            EntityRef replacement = target(h.engine, 7);
            assertEquals(old.entityId(), replacement.entityId());
            assertFalse(actions.isRunning(a));
            assertFalse(actions.isRunning(d));
            assertTrue(actions.isRunning(b));
            assertThrows(IllegalArgumentException.class, () -> actions.start(old, timer));
            long fresh = actions.start(replacement, timer);
            actions.cancel(a);
            actions.cancel(d);
            assertTrue(actions.isRunning(fresh));
            h.engine.update(1);
            assertEquals(2, probe.samples);
            assertEquals(2, probe.finishes);
            assertSame(replacement, probe.finished);
        }
    }

    @Test
    public void foreignTargetsAndTokensNeverCrossEngines() throws Exception {
        try (Harness h = new Harness(asset()); Harness other = new Harness(asset())) {
            assertThrows(IllegalStateException.class, h.engine::actions);
            h.ready();
            other.ready();
            EntityRef a = target(h.engine, 1), b = target(other.engine, 2);
            ActionExecutions left = h.engine.actions(), right = other.engine.actions();
            Probe probe = new Probe(a);
            Definition timer = probe.timer(1);
            assertThrows(IllegalArgumentException.class, () -> left.start(b, timer));
            assertThrows(IllegalArgumentException.class, () -> right.start(a, timer));
            assertThrows(IllegalArgumentException.class, () -> right.start(null, timer));
            assertThrows(IllegalArgumentException.class, () -> right.start(b, null));
            for (float invalid : new float[]{-1f, Float.NaN, Float.POSITIVE_INFINITY}) {
                assertThrows(IllegalArgumentException.class, () -> probe.timer(invalid));
            }
            long x = left.start(a, timer), y = right.start(b, timer);
            assertNotEquals(x, y);
            assertFalse(left.isRunning(y));
            right.cancel(x);
            left.cancel(y);
            h.engine.update(.25f);
            other.engine.update(.75f);
            assertEquals(.25f, probe.firstProgress, 0);
            assertEquals(.75f, probe.otherProgress, 0);
        }
    }

    @Test
    public void replacementAndDisposalRetireTheContextWithoutFinishing() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef a = target(h.engine, 1);
            ActionExecutions previous = h.engine.actions();
            Probe probe = new Probe(a);
            Definition timer = probe.timer(1f);
            long first = previous.start(a, timer);
            assertThrows(IllegalArgumentException.class, () -> h.engine.loadScene("missing"));
            assertTrue(previous.isRunning(first));
            h.ready();
            assertFalse(previous.isRunning(first));
            EntityRef b = target(h.engine, 2);
            assertThrows(IllegalStateException.class, () -> previous.start(b, timer));
            ActionExecutions current = h.engine.actions();
            assertThrows(IllegalArgumentException.class, () -> current.start(a, timer));
            long next = current.start(b, timer);
            current.cancel(first);
            assertTrue(current.isRunning(next));
            h.engine.update(.5f);
            h.engine.dispose();
            assertFalse(current.isRunning(next));
            assertThrows(IllegalStateException.class, h.engine::actions);
            assertThrows(IllegalStateException.class, () -> current.start(b, timer));
            assertEquals(1, probe.samples);
            assertEquals(0, probe.finishes);
        }
    }

    @Test
    public void releaseClearsBothReferencesBeforeAnyOtherLookupOrReuse() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 3);
            h.frame(0);
            assertNull(field(h.engine, "actions"));
            ActionExecutions actions = h.engine.actions();
            Probe probe = new Probe(actor);
            Definition timer = probe.timer(1f);
            long token = actions.start(actor, timer);
            Object slot = field(actions, "first");
            assertSame(actor, field(slot, "target"));
            assertSame(timer, field(slot, "definition"));
            actions.cancel(token);
            assertReleased(slot);
            actions.start(actor, timer);
            assertSame(slot, field(actions, "first"));
            h.engine.update(1f);
            assertReleased(slot);
            actions.start(actor, timer);
            actor.remove();
            h.engine.render();
            assertReleased(slot);
            assertNull(field(actions, "first"));
            assertEquals(1, probe.finishes);
        }
    }

    @Test
    public void disposalDuringFinalSampleSuppressesCompletionAndRetiresPendingWork() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 4);
            ActionExecutions actions = h.engine.actions();
            long token = actions.start(actor, new Definition(1f) {
                @Override
                void apply(ActionExecutions.Execution entry, float progress, boolean firstStep, boolean done) {
                    h.engine.dispose();
                }

                @Override
                void finish(EntityRef target, float unused) {
                    fail("Disposed action finished");
                }
            });
            Probe probe = new Probe(actor);
            long pending = actions.start(actor, probe.timer(1f));
            Object first = field(actions, "first"), last = field(actions, "last");
            h.engine.update(1f);
            assertReleased(first);
            assertReleased(last);
            assertNull(field(actions, "owner"));
            assertNull(field(actions, "subscription"));
            assertFalse(actions.isRunning(token));
            assertFalse(actions.isRunning(pending));
            assertEquals(0, probe.samples);
        }
    }

    @Test
    public void canceledCompositionClearsEveryBorrowedSlot() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 0);
            var a = h.engine.api().actions();
            long token = a.start(actor, a.parallel(a.repeat(2, a.delay(1)), a.run(() -> {})));
            h.engine.update(.1f);
            Object group = field(h.engine.actions(), "first");
            Object loop = field(group, "child");
            Object timer = field(loop, "child");
            Object callback = field(loop, "sibling");
            a.cancel(token);
            assertReleased(group);
            assertReleased(loop);
            assertReleased(timer);
            assertReleased(callback);
            assertEquals(0, field(h.engine.actions(), "borrowed"));
        }
    }

    private static void assertReleased(Object slot) throws Exception {
        for (String name : new String[]{"target", "definition", "previous", "next", "previousOnTarget", "nextOnTarget",
                "child", "current", "sibling"}) {
            assertNull(name, field(slot, name));
        }
    }

    private static Object field(Object owner, String name) throws Exception {
        java.lang.reflect.Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    /** Invoked by the real Desktop GL scene fixture, never by the headless harness. */
    public static void verifyRenderClock(PixscapeEngine engine, EntityRef actor) {
        ActionExecutions actions = engine.actions();
        Probe probe = new Probe(actor);
        Definition timer = probe.timer(1f);
        engine.update(.5f);
        engine.render(() -> actions.start(actor, timer));
        engine.render();
        engine.update(0);
        engine.render();
        assertEquals(0, probe.samples);
        engine.update(.25f);
        engine.update(.5f);
        assertEquals(2, probe.samples);
        assertEquals(.75f, probe.firstProgress, 0);
        engine.render();
        engine.render();
        assertEquals(2, probe.samples);
        engine.update(.5f);
        engine.render();
        engine.render();
        assertEquals(1, probe.finishes);
        assertEquals(.25f, probe.remaining, 0);
    }

    private static EntityRef target(PixscapeEngine engine, float x) {
        int id = engine.getWorld().create();
        engine.getWorld().getMapper(TransformComponent.class).create(id).x = x;
        return engine.api().entities().requireEntityId(id);
    }

    private static final class Probe {
        final EntityRef first;
        EntityRef finished;
        float firstProgress, otherProgress, remaining;
        int samples, finishes;

        Probe(EntityRef first) {
            this.first = first;
        }

        ActionExecutions.Definition timer(float seconds) {
            return new ActionExecutions.Definition(seconds) {
                @Override
                void apply(ActionExecutions.Execution entry, float progress, boolean firstStep, boolean done) {
                    samples++;
                    if (entry.target == first) {
                        firstProgress = progress;
                    } else {
                        otherProgress = progress;
                    }
                }

                @Override
                void finish(EntityRef target, float unusedSeconds) {
                    finishes++;
                    finished = target;
                    remaining = unusedSeconds;
                }
            };
        }
    }
}
