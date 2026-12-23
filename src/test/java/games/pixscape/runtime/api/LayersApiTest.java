package games.pixscape.runtime.api;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.component.EntityIndexComponent;
import games.pixscape.runtime.component.LayerComponent;
import games.pixscape.runtime.component.LayerNameComponent;
import games.pixscape.runtime.component.LayerParallaxComponent;
import games.pixscape.runtime.component.VisibilityComponent;
import games.pixscape.runtime.render.LayerStateSOA;
import games.pixscape.runtime.system.DirtyTrackerSystem;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class LayersApiTest {
    private final DirtyTrackerSystem dirty = new DirtyTrackerSystem(16);
    private final World world = new World(new WorldConfigurationBuilder().with(dirty).build());
    private final SceneLayerResolver resolver = new SceneLayerResolver();
    private final OrthographicCamera camera = new OrthographicCamera();
    private final LayersApiImpl layers = new LayersApiImpl(resolver, world, camera, new LayerStateSOA(32));
    private int source;
    private int target;

    @Before
    public void publish() {
        source = layer(2, "Actors");
        target = layer(7, "Air");
        world.getMapper(LayerComponent.class).get(source).spatialEnabled = true;
        world.process();
        resolver.bind(world);
        camera.position.set(200, -80, 0);
    }

    private int layer(int index, String name) {
        int id = world.create();
        world.getMapper(LayerComponent.class).create(id).layerIndex = index;
        world.getMapper(LayerNameComponent.class).create(id).name = name;
        return id;
    }

    @After
    public void dispose() {
        resolver.bind(null);
        world.dispose();
    }

    @Test
    public void visibleAreaUsesCurrentLayerAndCameraBeforeRendering() {
        LayerParallaxComponent p = world.getMapper(LayerParallaxComponent.class).create(target);
        p.factorX = .5f;
        p.factorY = .25f;
        camera.viewportWidth = 160;
        camera.viewportHeight = 90;
        camera.zoom = 2;
        Rectangle r = new Rectangle();
        assertSame(r, layers.visibleBounds(7, r));
        assertEquals(new Rectangle(-60, -110, 320, 180), r);
        camera.position.set(0, 24, 0);
        camera.up.set(1, 0, 0);
        assertEquals(new Rectangle(-90, -154, 180, 320), layers.visibleBounds(7, r));
        layers.retire();
        assertThrows(IllegalStateException.class, () -> layers.visibleBounds(7, r));
    }

    @Test
    public void hiddenGeometryAndCurrentPropertiesBeforeAnyFrame() {
        Vector2 v = new Vector2();
        assertTrue(layers.isSpatial(2));
        assertFalse(layers.isSpatial(7));
        assertTrue(layers.isVisible(2));
        assertSame(v, layers.cameraCenter(7, v));
        assertEquals(new Vector2(200, -80), v);
        LayerParallaxComponent a = world.getMapper(LayerParallaxComponent.class).create(source);
        LayerParallaxComponent b = world.getMapper(LayerParallaxComponent.class).create(target);
        a.factorX = Float.NaN;
        a.factorY = .5f;
        b.factorX = .75f;
        b.factorY = 1.25f;
        world.getMapper(VisibilityComponent.class).create(source).visible = false;
        assertFalse(layers.isVisible(2));
        assertSame(v, layers.offsetBetween(2, 7, v));
        assertEquals(new Vector2(-50, -60), v);
        world.getMapper(VisibilityComponent.class).create(target).visible = false;
        assertFalse(layers.isVisible(7));
        assertSame(v, layers.convertPoint(2, 7, v.set(100, 40)));
        assertEquals(new Vector2(50, -20), v);
        assertEquals(new Vector2(100, 40), layers.convertPoint(7, 2, v));
        assertEquals(new Vector2(100, 40), layers.convertPoint(2, 2, v));
        assertEquals(new Vector2(150, -100), layers.cameraCenter(7, v));
        camera.position.set(-20, 10, 0);
        b.factorX = 0;
        b.factorY = Float.NaN;
        assertEquals(new Vector2(20, 5), layers.offsetBetween(2, 7, v));
        a.factorX = 0;
        a.factorY = 1;
        assertEquals(new Vector2(), layers.offsetBetween(2, 7, v));
    }

    @Test
    public void exactEmptyNamesAndMissesDoNotVisitContentOrRescan() {
        int content = layer(2, "Actors");
        world.getMapper(EntityIndexComponent.class).create(content).layerIndex = 2;
        for (int i = 0; i < 1000; i++) {
            world.getMapper(EntityIndexComponent.class).create(world.create()).layerIndex = 2;
        }
        world.process();
        int visits = resolver.layerIndexVisitCount();
        for (int i = 0; i < 100; i++) {
            dirty.layer(content);
            assertEquals(2, layers.requireIndex("Actors"));
            assertEquals(7, layers.requireIndex("Air"));
            assertThrows(IllegalArgumentException.class, () -> layers.requireIndex("air"));
        }
        assertEquals(visits, resolver.layerIndexVisitCount());
        assertEquals(0, resolver.memberIndexVisitCount());
        world.getMapper(LayerNameComponent.class).get(target).name = "Sky";
        world.getMapper(LayerComponent.class).get(target).layerIndex = 4;
        dirty.layer(target);
        assertThrows(IllegalArgumentException.class, () -> layers.requireIndex("Air"));
        assertEquals(4, layers.requireIndex("Sky"));
        assertThrows(IllegalArgumentException.class, () -> layers.isVisible(7));
        assertEquals(visits + 2, resolver.layerIndexVisitCount());
    }

    @Test
    public void ambiguityAndStructuralPublication() {
        int duplicate = layer(3, "Air");
        world.process();
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> layers.requireIndex("Air")).getMessage().contains("ambiguous"));
        world.getMapper(LayerNameComponent.class).remove(duplicate);
        world.process();
        assertEquals(7, layers.requireIndex("Air"));
        world.getMapper(LayerNameComponent.class).create(duplicate).name = "Air";
        world.process();
        assertThrows(IllegalArgumentException.class, () -> layers.requireIndex("Air"));
        world.delete(duplicate);
        world.process();
        assertEquals(7, layers.requireIndex("Air"));
        layer(7, "Other");
        world.process();
        assertThrows(IllegalArgumentException.class, () -> layers.requireIndex("Air"));
        assertThrows(IllegalArgumentException.class, () -> layers.isSpatial(7));
    }

    @Test
    public void invalidInputsLeavePointIntact() {
        Vector2 point = new Vector2(12, 34);
        assertThrows(IllegalArgumentException.class, () -> layers.requireIndex(null));
        assertThrows(IllegalArgumentException.class, () -> layers.requireIndex(""));
        assertThrows(IllegalArgumentException.class, () -> layers.isVisible(-1));
        assertThrows(IllegalArgumentException.class, () -> layers.cameraCenter(32, point));
        assertThrows(IllegalArgumentException.class, () -> layers.convertPoint(2, 5, point));
        assertEquals(new Vector2(12, 34), point);
        assertThrows(IllegalArgumentException.class, () -> layers.convertPoint(2, 7, null));
        assertThrows(IllegalArgumentException.class, () -> layers.offsetBetween(2, 7, null));
        assertThrows(IllegalArgumentException.class, () -> layers.cameraCenter(2, null));
        assertThrows(IllegalArgumentException.class, () -> layers.convertPoint(2, 7, point.set(0, Float.NaN)));
    }
}
