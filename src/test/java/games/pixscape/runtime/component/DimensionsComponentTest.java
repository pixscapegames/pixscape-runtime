package games.pixscape.runtime.component;

import com.artemis.World;
import com.artemis.WorldConfiguration;
import com.artemis.WorldConfigurationBuilder;
import games.pixscape.runtime.render.GeometryDirty;
import games.pixscape.runtime.system.DirtyTrackerSystem;
import games.pixscape.runtime.system.UpdateWorldGeometrySystem;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class DimensionsComponentTest {
    @Test
    public void widthOnlyDoesNotRecoverThePreviousHeight() {
        checkReuse(true);
    }

    @Test
    public void heightOnlyDoesNotRecoverThePreviousWidth() {
        checkReuse(false);
    }

    private static void checkReuse(boolean widthOnly) {
        World world = new World(new WorldConfiguration());
        try {
            var dimensions = world.getMapper(DimensionsComponent.class);
            int first = world.create();
            DimensionsComponent old = dimensions.create(first);
            old.width = 37;
            old.height = 53;
            world.process();
            dimensions.remove(first);
            world.process();

            DimensionsComponent reused = dimensions.create(world.create());
            assertSame(old, reused);
            DimensionsComponent fresh = new DimensionsComponent();
            if (widthOnly) {
                reused.width = 8;
                assertEquals(fresh.height, reused.height, 0f);
            } else {
                reused.height = 9;
                assertEquals(fresh.width, reused.width, 0f);
            }
        } finally {
            world.dispose();
        }
    }

    @Test
    public void repeatedAccessPreservesCompleteDimensionsForBounds() {
        DirtyTrackerSystem dirty = new DirtyTrackerSystem(16);
        World world = new World(new WorldConfigurationBuilder()
                .with(dirty, new UpdateWorldGeometrySystem()).build());
        try {
            var dimensions = world.getMapper(DimensionsComponent.class);
            int first = world.create();
            DimensionsComponent old = dimensions.create(first);
            old.width = 37;
            old.height = 53;
            world.process();
            world.delete(first);
            world.process();

            int id = world.create();
            DimensionsComponent size = dimensions.create(id);
            assertSame(old, size);
            size.width = 40;
            size.height = 24;
            TransformComponent pose = world.getMapper(TransformComponent.class).create(id);
            pose.x = 5;
            pose.y = 7;
            pose.refreshCaches();
            world.getMapper(OrientedBoundsComponent.class).create(id);
            AABBComponent box = world.getMapper(AABBComponent.class).create(id);
            world.process();
            assertSame(size, dimensions.create(id));
            assertEquals(40, size.width, 0f);
            assertEquals(24, size.height, 0f);
            dirty.geometry(id, GeometryDirty.ALL);
            world.process();
            assertEquals(5, box.minX, 0f);
            assertEquals(7, box.minY, 0f);
            assertEquals(45, box.maxX, 0f);
            assertEquals(31, box.maxY, 0f);
        } finally {
            world.dispose();
        }
    }
}
