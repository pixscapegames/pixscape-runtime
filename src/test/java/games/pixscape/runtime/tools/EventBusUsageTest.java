package games.pixscape.runtime.tools;

import games.pixscape.runtime.tools.events.EventBus;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class EventBusUsageTest {
    private static final class Loot {
        int id;
        float x;
        float y;

        void spawn(int entityId, float x, float y) {
            id = entityId;
            this.x = x;
            this.y = y;
        }
    }

    private static final class Hud {
        final List<Float> positions = new ArrayList<>();

        void show(float x, float y) {
            positions.add(x);
            positions.add(y);
        }
    }

    @Test
    public void consumerCanShareChannelsAndUseMethodReferences() {
        var loot = new Loot();
        var hud = new Hud();
        var bus = new EventBus(256);
        var deaths = bus.entityPoints(64);
        var drops = bus.points(128);
        var spawn = deaths.subscribe(loot::spawn);
        var display = drops.subscribe(hud::show);
        deaths.publish(23, 3.25f, -4.5f);
        bus.flush();
        assertEquals(23, loot.id);
        drops.publish(loot.x, loot.y);
        bus.flush();
        spawn.unsubscribe();
        display.close();
        bus.clear();
        assertEquals(List.of(3.25f, -4.5f), hud.positions);
        assertEquals(1, drops.peakPending());
        assertEquals(1, deaths.peakPending());
    }

    private static final class Scene {
        final EventBus bus = new EventBus(2);
        final EventBus.EntityPointChannel deaths = bus.entityPoints(1);
        final EventBus.PointChannel drops = bus.points(1);
        final EventBus.Subscription display;

        Scene(List<String> log) {
            EventBus.EntityPointListener spawn = (id, x, y) -> {
                log.add("loot " + id + " " + x + " " + y);
                drops.publish(x, y);
            };
            EventBus.PointListener hud = (x, y) -> log.add("HUD " + x + " " + y);
            deaths.subscribe(spawn);
            display = drops.subscribe(hud);
        }
    }

    @Test
    public void removedMonsterSpawnsLootThenHudOnExactlyTheSecondFlush() {
        List<String> log = new ArrayList<>();
        Scene previous = null;
        for (int scene = 0; scene < 2; scene++) {
            Scene current = new Scene(log);
            if (previous != null) {
                previous.bus.flush();
                previous.display.unsubscribe();
            }
            int id = 23;
            float x = 23.25f;
            float y = -23.5f;
            current.deaths.publish(id, x, y);
            id = -1;
            x = y = 0;
            assertTrue(log.isEmpty());
            current.bus.flush();
            assertEquals(List.of("loot 23 23.25 -23.5"), log);
            assertEquals(1, current.bus.pendingCount());
            current.bus.flush();
            assertEquals(List.of("loot 23 23.25 -23.5", "HUD 23.25 -23.5"), log);
            current.bus.flush();
            assertEquals(2, log.size());
            current.deaths.publish(id, x, y);
            current.bus.clear();
            assertFalse(current.display.active());
            log.clear();
            previous = current;
        }
    }
}
