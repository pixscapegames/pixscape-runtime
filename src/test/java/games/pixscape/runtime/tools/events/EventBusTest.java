package games.pixscape.runtime.tools.events;

import games.pixscape.runtime.tools.events.EventBus.EntityPointListener;
import games.pixscape.runtime.tools.events.EventBus.Subscription;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class EventBusTest {
    @Test
    public void emptyAndUnobservedBatchesDoNotReplay() {
        var bus = new EventBus(1);
        var channel = bus.points(1);
        bus.flush();
        channel.publish(1, 0);
        bus.flush();
        List<Float> calls = new ArrayList<>();
        channel.subscribe((x, y) -> calls.add(x));
        bus.flush();
        channel.publish(2, 0);
        assertTrue(calls.isEmpty());
        bus.flush();
        bus.flush();
        assertEquals(List.of(2f), calls);
        assertEquals(2, bus.accepted());
    }

    @Test
    public void interleavedChannelsRespectGlobalOrderAndCopiedValues() {
        var bus = new EventBus(4);
        var deaths = bus.entityPoints(2);
        var loot = bus.points(1);
        var other = bus.entityPoints(1);
        List<String> calls = new ArrayList<>();
        deaths.subscribe((i, x, y) -> calls.add("X" + i + "/" + x + "/" + y));
        deaths.subscribe((i, x, y) -> calls.add("Y" + i));
        loot.subscribe((x, y) -> calls.add("P" + x + "/" + y));
        other.subscribe((i, x, y) -> calls.add("Z" + i));
        deaths.publish(1, 1.25f, -1.5f);
        loot.publish(7.5f, -8);
        deaths.publish(2, 2.25f, -2.5f);
        other.publish(3, 0, 0);
        assertTrue(calls.isEmpty());
        bus.flush();
        assertEquals(List.of("X1/1.25/-1.5", "Y1", "P7.5/-8.0",
                "X2/2.25/-2.5", "Y2", "Z3"), calls);
    }

    @Test
    public void twoFullBatchesOfOne() {
        verifyFullBatches(1);
    }

    @Test
    public void twoFullBatchesOfSeven() {
        verifyFullBatches(7);
    }

    private static void verifyFullBatches(int n) {
        var bus = new EventBus(n);
        var channel = bus.entityPoints(n);
        List<Integer> ids = new ArrayList<>();
        channel.subscribe((id, x, y) -> {
            if (id == 1) {
                for (int i = n + 1; i <= 2 * n; i++) {
                    channel.publish(i, i + .25f, -i - .5f);
                }
                assertFalse(channel.tryPublish(999, 1, 2));
            }
        });
        channel.subscribe((id, x, y) -> {
            assertEquals(id + .25f, x, 0f);
            assertEquals(-id - .5f, y, 0f);
            ids.add(id);
        });
        for (int i = 1; i <= n; i++) {
            channel.publish(i, i + .25f, -i - .5f);
        }
        bus.flush();
        assertEquals(n, ids.size());
        assertEquals(n, bus.pendingCount());
        bus.flush();
        assertEquals(2 * n, ids.size());
        for (int i = 0; i < ids.size(); i++) {
            assertEquals(i + 1, ids.get(i).intValue());
        }
        assertEquals(2 * n, bus.accepted());
        assertEquals(1, bus.refusals());
        assertEquals(n, bus.peakPending());
        assertEquals(n, channel.peakPending());
    }

    @Test
    public void localOverflowPreservesGlobalRoomAndReusesChannel() {
        var bus = new EventBus(3);
        var a = bus.points(1);
        var b = bus.points(2);
        List<String> log = new ArrayList<>();
        a.subscribe((x, y) -> log.add("a" + x + "/" + y));
        b.subscribe((x, y) -> log.add("b" + x + "/" + y));
        for (int step = 1; step <= 2; step++) {
            assertTrue(a.tryPublish(step, -2));
            if (step == 1) {
                assertFalse(a.tryPublish(99, 99));
            } else {
                assertThrows(IllegalStateException.class, () -> a.publish(99, 99));
            }
            assertEquals(step, bus.refusals());
            assertEquals(1, bus.pendingCount());
            assertEquals(2 * step - 1, bus.accepted());
            assertTrue(b.tryPublish(3, 4));
            bus.flush();
            assertEquals(List.of("a" + step + ".0/-2.0", "b3.0/4.0"), log);
            log.clear();
            assertEquals(1, a.peakPending());
            assertEquals(2, bus.peakPending());
        }
        a.publish(5, 6);
        bus.flush();
        assertEquals(List.of("a5.0/6.0"), log);
    }

    @Test
    public void globalOverflowPreservesOtherChannelAndOrder() {
        var bus = new EventBus(2);
        var a = bus.entityPoints(2);
        var b = bus.entityPoints(2);
        List<String> log = new ArrayList<>();
        a.subscribe((id, x, y) -> log.add("a" + id + "/" + x + "/" + y));
        b.subscribe((id, x, y) -> log.add("b" + id + "/" + x + "/" + y));
        for (int step = 1; step <= 2; step++) {
            assertTrue(a.tryPublish(3, 4, 5));
            assertTrue(b.tryPublish(step, 7, 8));
            if (step == 1) {
                assertFalse(b.tryPublish(99, 99, 99));
            } else {
                assertThrows(IllegalStateException.class, () -> b.publish(99, 99, 99));
            }
            assertEquals(step, bus.refusals());
            assertEquals(2, bus.pendingCount());
            assertEquals(2 * step, bus.accepted());
            bus.flush();
            assertEquals(List.of("a3/4.0/5.0", "b" + step + "/7.0/8.0"), log);
            log.clear();
            assertEquals(1, b.peakPending());
            assertEquals(2, bus.peakPending());
        }
        b.publish(6, 0, 1);
        bus.flush();
        assertEquals(List.of("b6/0.0/1.0"), log);
    }

    @Test
    public void duplicateSubscriptionsHaveIndependentLifetimes() {
        var bus = new EventBus(1);
        var channel = bus.entityPoints(1);
        List<Integer> ids = new ArrayList<>();
        EntityPointListener same = (i, x, y) -> ids.add(i);
        var first = channel.subscribe(same);
        var second = channel.subscribe(same);
        assertNotSame(first, second);
        channel.publish(1, 0, 0);
        bus.flush();
        first.close();
        first.close();
        assertTrue(first.detached());
        assertTrue(second.active());
        channel.publish(2, 0, 0);
        bus.flush();
        assertEquals(List.of(1, 1, 2), ids);
    }

    @Test
    public void removalsAreImmediateButAdditionsWaitAcrossChannels() {
        var bus = new EventBus(3);
        var t = bus.entityPoints(2);
        var p = bus.points(1);
        List<String> calls = new ArrayList<>();
        Subscription[] links = new Subscription[2];
        links[0] = t.subscribe((i, x, y) -> {
            calls.add("S" + i);
            links[0].unsubscribe();
            t.subscribe((j, u, v) -> calls.add("N" + j));
            p.subscribe((u, v) -> calls.add("P"));
        });
        t.subscribe((i, x, y) -> {
            calls.add("T" + i);
            links[1].close();
        });
        links[1] = t.subscribe((i, x, y) -> fail("Removed listener called"));
        t.subscribe((i, x, y) -> calls.add("U" + i));
        t.publish(1, 0, 0);
        p.publish(0, 0);
        t.publish(2, 0, 0);
        bus.flush();
        t.publish(3, 0, 0);
        p.publish(0, 0);
        bus.flush();
        assertEquals(List.of("S1", "T1", "U1", "T2", "U2", "T3", "U3", "N3", "P"), calls);
        assertTrue(links[0].detached());
        assertTrue(links[1].detached());
    }

    @Test
    public void rejectsRecursiveFlushAndClearEvenWithEmptyPendingBatch() {
        var bus = new EventBus(1);
        var t = bus.points(1);
        List<Float> ids = new ArrayList<>();
        t.subscribe((x, y) -> {
            assertThrows(IllegalStateException.class, bus::flush);
            if (x == 1) {
                t.publish(2, 0);
            }
            assertThrows(IllegalStateException.class, bus::clear);
            assertThrows(IllegalStateException.class, bus::flush);
            ids.add(x);
        });
        t.publish(1, 0);
        bus.flush();
        bus.flush();
        assertEquals(List.of(1f, 2f), ids);
    }

    @Test
    public void failureDiscardsCurrentTailAndPreservesNextBatch() {
        var bus = new EventBus(2);
        var t = bus.entityPoints(2);
        List<Integer> ids = new ArrayList<>();
        RuntimeException marker = new RuntimeException();
        t.subscribe((i, x, y) -> {
            ids.add(i);
            if (i == 1) {
                t.publish(3, 0, 0);
                throw marker;
            }
        });
        t.subscribe((i, x, y) -> ids.add(-i));
        t.publish(1, 0, 0);
        t.publish(2, 0, 0);
        assertSame(marker, assertThrows(RuntimeException.class, bus::flush));
        assertEquals(List.of(1), ids);
        assertEquals(1, bus.pendingCount());
        t.publish(4, 0, 0);
        bus.flush();
        t.publish(5, 0, 0);
        t.publish(6, 0, 0);
        bus.flush();
        assertEquals(List.of(1, 3, -3, 4, -4, 5, -5, 6, -6), ids);
    }

    @Test
    public void clearDetachesListenersButKeepsChannelsCountersAndOtherBuses() {
        var one = new EventBus(1);
        var two = new EventBus(1);
        var t = one.entityPoints(1);
        var u = two.entityPoints(1);
        List<Integer> ids = new ArrayList<>();
        var old = t.subscribe((i, x, y) -> ids.add(-i));
        var tail = t.subscribe((i, x, y) -> fail("Stale listener"));
        u.subscribe((i, x, y) -> ids.add(i));
        t.publish(1, 0, 0);
        assertFalse(t.tryPublish(99, 0, 0));
        u.publish(2, 0, 0);
        one.clear();
        assertTrue(old.detached());
        assertTrue(tail.detached());
        assertFalse(old.active());
        assertEquals(0, one.pendingCount());
        assertEquals(1, one.accepted());
        assertEquals(1, one.refusals());
        assertEquals(1, one.peakPending());
        assertEquals(1, t.peakPending());
        t.subscribe((i, x, y) -> ids.add(i));
        old.close();
        one.flush();
        t.publish(3, 0, 0);
        one.flush();
        assertEquals(List.of(3), ids);
        two.flush();
        assertEquals(List.of(3, 2), ids);
    }

    @Test
    public void invalidCapacityAndNullListenersFailBeforeMutation() {
        for (int invalid : new int[]{-1, 0, Integer.MAX_VALUE / 2 + 1, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> new EventBus(invalid));
        }
        var bus = new EventBus(1);
        for (int invalid : new int[]{-1, 0, 2, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> bus.points(invalid));
            assertThrows(IllegalArgumentException.class, () -> bus.entityPoints(invalid));
        }
        assertThrows(NullPointerException.class, () -> bus.points(1).subscribe(null));
        assertThrows(NullPointerException.class, () -> bus.entityPoints(1).subscribe(null));
        assertEquals(0, bus.refusals());
        bus.clear();
    }
}
