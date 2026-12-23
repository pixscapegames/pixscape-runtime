package games.pixscape.runtime.api;

import com.artemis.World;
import games.pixscape.runtime.component.GameObjectComponent;
import games.pixscape.runtime.component.GameObjectMemberComponent;
import games.pixscape.runtime.engine.PixscapeEngine;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Set;

import static org.junit.Assert.*;

public class GameObjectRootQueryTest {
    private final PixscapeEngine engine = new PixscapeEngine();
    private World world;
    private GameObjectsAPI objects;

    @Before
    public void setUp() throws Exception {
        bind(new World());
        objects = engine.api().gameObjects();
    }

    private void bind(World next) throws Exception {
        Field field = PixscapeEngine.class.getDeclaredField("world");
        field.setAccessible(true);
        field.set(engine, next);
        world = next;
    }

    @After
    public void tearDown() {
        if (world != null) {
            world.dispose();
        }
    }

    private int root(String source) {
        int id = world.create();
        world.getMapper(GameObjectComponent.class).create(id).sourceAssetId = source;
        return id;
    }

    @Test
    public void findsOnlyMatchingRootsWithoutAPreparedDefinition() {
        int first = root("gameobjects/spider.gameobject");
        int second = root("gameobjects/spider.gameobject");
        root("gameobjects/monster.gameobject");
        root("");
        world.getMapper(GameObjectMemberComponent.class).create(world.create()).parentStableId = 1;
        world.process();

        for (String name : new String[]{"spider", "spider.gameobject", "gameobjects/spider.gameobject"}) {
            EntityRef[] roots = objects.findRoots(name);
            assertEquals(2, roots.length);
            assertEquals(Set.of(first, second), Set.of(roots[0].entityId(), roots[1].entityId()));
            roots[0] = null;
        }
        assertEquals(0, objects.findRoots("Spider").length);
        assertEquals(0, objects.findRoots("missing").length);
        assertThrows(IllegalArgumentException.class, () -> objects.findRoots(null));
        assertThrows(IllegalArgumentException.class, () -> objects.findRoots(" "));
        assertThrows(IllegalArgumentException.class, () -> objects.findRoots("../spider"));
    }

    @Test
    public void snapshotNeverRetargetsRecycledIds() {
        int id = root("gameobjects/spider.gameobject");
        world.process();
        EntityRef[] before = objects.findRoots("spider");
        before[0].remove();
        assertTrue(before[0].exists());
        assertEquals(1, objects.findRoots("spider").length);
        world.process();
        assertFalse(before[0].exists());
        assertEquals(0, objects.findRoots("spider").length);
        assertEquals(id, root("gameobjects/spider.gameobject"));
        world.process();
        assertFalse(before[0].exists());
        before[0].remove();
        world.process();
        assertTrue(objects.findRoots("spider")[0].exists());
    }

    @Test
    public void queryRequiresAWorld() throws Exception {
        World old = world;
        try {
            bind(null);
            assertThrows(IllegalStateException.class, () -> objects.findRoots("spider"));
        } finally {
            old.dispose();
        }
    }

    @Test
    public void newWorldGetsItsOwnResults() throws Exception {
        root("gameobjects/spider.gameobject");
        world.process();
        EntityRef previous = objects.findRoots("spider")[0];
        World old = world;
        try {
            bind(new World());
            root("gameobjects/monster.gameobject");
            world.process();
            assertEquals(0, objects.findRoots("spider").length);
            assertTrue(objects.findRoots("monster")[0].exists());
            assertFalse(previous.exists());
        } finally {
            old.dispose();
        }
    }
}
