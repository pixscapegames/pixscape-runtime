package games.pixscape.runtime.api;

import com.artemis.World;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.component.LayerParallaxComponent;
import games.pixscape.runtime.component.VisibilityComponent;
import games.pixscape.runtime.helper.ParallaxHelper;
import games.pixscape.runtime.render.LayerStateSOA;
import games.pixscape.runtime.service.SpatialScenePolicy;

final class LayersApiImpl implements LayersAPI {
    private final SceneLayerResolver resolver;
    private World world;
    private OrthographicCamera camera;
    private LayerStateSOA state;

    LayersApiImpl(SceneLayerResolver resolver, World world, OrthographicCamera camera, LayerStateSOA state) {
        this.resolver = resolver;
        this.world = world;
        this.camera = camera;
        this.state = state;
    }

    void retire() {
        world = null;
        camera = null;
        state = null;
    }

    private void check() {
        if (world == null) {
            throw new IllegalStateException("Retired scene layers");
        }
    }

    private int validIndex(int index) {
        if (index < 0 || index >= state.capacity()) {
            throw new IllegalArgumentException("Invalid scene layer index " + index
                    + " (capacity " + state.capacity() + ").");
        }
        return index;
    }

    private int entity(int index) {
        check();
        return resolver.requireLayerEntityId(validIndex(index));
    }

    @Override
    public int requireIndex(String name) {
        check();
        return validIndex(resolver.requireIndex(name));
    }

    @Override
    public boolean isVisible(int layer) {
        int id = entity(layer);
        VisibilityComponent visibility = world.getMapper(VisibilityComponent.class).getSafe(id, null);
        return visibility == null || visibility.isVisible();
    }

    @Override
    public boolean isSpatial(int layer) {
        int id = entity(layer);
        return SpatialScenePolicy.isActorLayer(world, id);
    }

    @Override
    public Vector2 offsetBetween(int fromLayer, int toLayer, Vector2 out) {
        return translate(fromLayer, toLayer, 0f, 0f, out);
    }

    @Override
    public Vector2 convertPoint(int fromLayer, int toLayer, Vector2 point) {
        if (point == null || !Float.isFinite(point.x) || !Float.isFinite(point.y)) {
            throw new IllegalArgumentException("Expected a finite world point");
        }
        return translate(fromLayer, toLayer, point.x, point.y, point);
    }

    private Vector2 translate(int fromLayer, int toLayer, float x, float y, Vector2 out) {
        requireOutput(out);
        LayerParallaxComponent from = parallax(fromLayer);
        LayerParallaxComponent to = parallax(toLayer);
        return out.set(x + ParallaxHelper.offsetBetween(factorX(from), factorX(to), camera.position.x),
                y + ParallaxHelper.offsetBetween(factorY(from), factorY(to), camera.position.y));
    }

    @Override
    public Vector2 cameraCenter(int layer, Vector2 out) {
        requireOutput(out);
        LayerParallaxComponent p = parallax(layer);
        return out.set(camera.position.x * factorX(p), camera.position.y * factorY(p));
    }

    private LayerParallaxComponent parallax(int layer) {
        int id = entity(layer);
        return world.getMapper(LayerParallaxComponent.class).getSafe(id, null);
    }

    private static float factorX(LayerParallaxComponent p) {
        return p == null ? 1f : ParallaxHelper.factor(p.factorX);
    }

    private static float factorY(LayerParallaxComponent p) {
        return p == null ? 1f : ParallaxHelper.factor(p.factorY);
    }

    private static void requireOutput(Vector2 out) {
        if (out == null) {
            throw new IllegalArgumentException("Expected an output vector");
        }
    }
}
