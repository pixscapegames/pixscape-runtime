package games.pixscape.runtime.loading;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.files.FileHandle;
import games.pixscape.runtime.component.EntityIndexComponent;
import games.pixscape.runtime.component.GameObjectComponent;
import games.pixscape.runtime.component.GameObjectMemberComponent;
import games.pixscape.runtime.component.PixscapeIdentityComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.hierarchy.GameObjectCompositionState;
import games.pixscape.runtime.hierarchy.GameObjectTopologyState;
import games.pixscape.runtime.hierarchy.WorldTransformState;
import games.pixscape.runtime.render.DirtyBits;
import games.pixscape.runtime.render.GeometryDirty;
import games.pixscape.runtime.service.IdentityRegistry;
import games.pixscape.runtime.system.DirtyTrackerSystem;
import games.pixscape.runtime.system.GameObjectCompositionSystem;
import games.pixscape.runtime.system.GameObjectHierarchySystem;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class WorldEntityCapacityTest {

    @Test
    public void documentCountIgnoresSerializedKeysAndStableIdsAndRefreshesOnReload() {
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 900_000_000;
        assertEquals(1024, WorldConfigFactory.initialEntityCapacity(null));
        for (int size : new int[]{0, 3, 819, 820, 150_001, 1}) {
            StringBuilder document = new StringBuilder("{\"entities\":{");
            for (int i = 0; i < size; i++) {
                if (i > 0) {
                    document.append(',');
                }
                document.append('"').append(700_000_000 + i).append("\":{}");
            }
            document.append("}}");
            // Only exercise the inspection stage. Materialization validates components separately.
            new SceneLoader(new FileHandle("inline.json") {
                @Override
                public boolean exists() {
                    return true;
                }

                @Override
                public String readString(String charset) {
                    return document.toString();
                }
            }, meta);
            int capacity = WorldConfigFactory.initialEntityCapacity(meta);
            assertEquals(size <= 819 ? 1024 : size == 820 ? 1088 : 187_520, capacity);
            assertEquals(900_000_000, meta.nextEntityStableId);
        }
        meta.loadedEntityCount = Integer.MAX_VALUE;
        assertEquals(Integer.MAX_VALUE, WorldConfigFactory.initialEntityCapacity(meta));
    }

    @Test
    public void sparseJumpPreservesLinksPosesSentinelsAndRejectsOverflow() {
        GameObjectTopologyState topology = new GameObjectTopologyState(17);
        GameObjectCompositionState state = new GameObjectCompositionState(17);
        WorldTransformState transforms = new WorldTransformState(17);
        topology.appendTraversal(3);
        topology.appendTraversal(16);
        topology.prependChild(3, 16);
        topology.parentEntityId[16] = 3;
        state.effectiveLayer[16] = 7;
        transforms.setResolved(16, new TransformComponent());
        int high = 170_033;
        topology.ensureEntityCapacity(high);
        state.ensureEntityCapacity(high);
        transforms.ensureEntityCapacity(high);
        assertEquals(16, topology.firstChildEntityId[3]);
        assertEquals(16, topology.nextTraversalEntityId[3]);
        assertEquals(3, topology.parentEntityId[16]);
        assertEquals(7, state.effectiveLayer[16]);
        assertTrue(transforms.isResolved(16));
        assertEquals(-1, topology.previousSiblingEntityId[high]);
        assertEquals(-1, topology.parentEntityId[17]);
        assertEquals(-1, state.effectiveLayer[high]);
        assertEquals(-1, state.spatialOwner[high]);
        assertFalse(transforms.isResolved(high));
        assertThrows(IllegalArgumentException.class, () -> topology.ensureEntityCapacity(Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> state.ensureEntityCapacity(Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> transforms.ensureEntityCapacity(Integer.MAX_VALUE));
    }

    @Test
    public void parentAndBodySurviveGrowthThenRecycledChildIsIndependent() {
        Fixture f = new Fixture();
        IdentityRegistry registry = new IdentityRegistry();
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 900_000_000;
        registry.bind(f.world, meta);
        try {
            int parent = f.create(81, 7);
            f.world.getMapper(GameObjectComponent.class).create(parent);
            f.world.process();
            for (int i = 0; i < 2048; i++) {
                f.world.create();
            }
            int child = f.create(800_000_001, 4);
            f.world.getMapper(GameObjectMemberComponent.class).create(child).parentStableId = 81;
            f.world.getMapper(PhysicsBodyComponent.class).create(child);
            f.world.process();
            assertEquals(11f, f.hierarchy.worldTransforms().x[child], 0f);
            assertEquals(parent, f.hierarchy.topology().parentEntityId[child]);
            assertEquals(child, f.composition.state().orderedFirstChildEntityId[parent]);
            assertTrue(f.composition.usesPhysicsParallax(parent));
            f.world.delete(child);
            f.world.process();
            assertFalse(f.composition.usesPhysicsParallax(parent));
            assertEquals(-1, f.composition.state().orderedFirstChildEntityId[parent]);
            assertEquals(0, f.dirty.packedBits(child));
            int recycled = f.create(800_000_002, 2);
            assertEquals(child, recycled);
            f.world.process();
            assertEquals(-1, f.hierarchy.topology().parentEntityId[recycled]);
            assertEquals(2f, f.hierarchy.worldTransforms().x[recycled], 0f);
        } finally {
            registry.bind(null, null);
            f.world.dispose();
        }
    }

    @Test
    public void repeatedBurstAboveLegacyCapacityReusesEveryIndexedArray() throws Exception {
        Fixture f = new Fixture();
        try {
            int count = 150_017;
            List<Object> previous = null;
            for (int wave = 0; wave < 2; wave++) {
                int first = -1;
                for (int i = 0; i < count; i++) {
                    int entity = f.world.create();
                    f.world.getMapper(TransformComponent.class).create(entity).x = i;
                    if (i == 0) {
                        first = entity;
                        f.dirty.physics(first, 9);
                        f.dirty.joint(first, 5);
                        f.dirty.geometry(first, GeometryDirty.POSITION);
                    }
                    f.dirty.color(entity);
                    f.dirty.color(entity);
                }
                assertEquals(count, f.dirty.colorEntities().size);
                assertEquals(9, f.dirty.physicsSub(first));
                assertEquals(5, f.dirty.jointSub(first));
                assertEquals(GeometryDirty.POSITION, f.dirty.geomSub(first));
                f.world.process();
                assertEquals(count, f.hierarchy.topology().traversalSize);
                assertTrue(f.hierarchy.worldTransforms().isResolved(count - 1));
                assertTrue(f.composition.state().hierarchyVisible[count - 1]);
                List<Object> arrays = f.arrays();
                if (previous != null) {
                    assertEquals(previous, arrays);
                }
                previous = arrays;
                for (int i = 0; i < count; i++) {
                    f.world.delete(i);
                }
                f.world.process();
                assertEquals(0, f.dirty.colorEntities().size);
                assertEquals(DirtyBits.NONE, f.dirty.packedBits(first));
                assertEquals(0, f.hierarchy.topology().traversalSize);
            }
        } finally {
            f.world.dispose();
        }
    }

    private static final class Fixture {
        final DirtyTrackerSystem dirty = new DirtyTrackerSystem(1024);
        final GameObjectHierarchySystem hierarchy = new GameObjectHierarchySystem(1024);
        final GameObjectCompositionSystem composition = new GameObjectCompositionSystem(null, 1024);
        final World world = new World(new WorldConfigurationBuilder().with(dirty, hierarchy, composition).build());

        int create(int stableId, float x) {
            int entity = world.create();
            world.getMapper(PixscapeIdentityComponent.class).create(entity).stableId = stableId;
            world.getMapper(EntityIndexComponent.class).create(entity).layerIndex = 1;
            world.getMapper(TransformComponent.class).create(entity).x = x;
            return entity;
        }

        List<Object> arrays() throws IllegalAccessException {
            List<Object> result = new ArrayList<>();
            for (Object owner : new Object[]{dirty, hierarchy, hierarchy.topology(),
                    hierarchy.worldTransforms(), composition, composition.state()}) {
                for (Field field : owner.getClass().getDeclaredFields()) {
                    if (field.getType().isArray() && !Modifier.isStatic(field.getModifiers())) {
                        field.setAccessible(true);
                        result.add(field.get(owner));
                    }
                }
            }
            return result;
        }
    }
}
