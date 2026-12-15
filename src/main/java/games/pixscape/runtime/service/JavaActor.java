package games.pixscape.runtime.service;

import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.api.RenderAPI;
import games.pixscape.runtime.render.BlendMode;

final class JavaActor extends DrawingBatch.World implements RenderAPI.Actor {
    ActorData data;
    private RenderAPI.ActorProducer callback;

    JavaActor(SceneDrawing scene, int z, ActorData data, RenderAPI.ActorProducer producer) {
        super(scene, data.layer, z, null);
        this.data = data;
        callback = producer;
        pass = BlendMode.PASS_ORDERED;
    }

    @Override
    public void move(float x, float y, float radians) {
        if (disposed || scene.rendering()) {
            throw new IllegalStateException("Move a live actor between renders");
        }
        scene.check();
        data.move(x, y, radians);
    }

    @Override
    public Vector2 localToWorld(float u, float v, Vector2 out) {
        if (scene == null || (disposed && !scene.invoking(this))) {
            throw new IllegalStateException("Retired actor");
        }
        scene.check();
        return data.transform(u, v, out);
    }

    @Override
    void invoke() {
        callback.draw(this, this);
    }

    @Override
    void forget() {
        callback = null;
        data = null;
        super.forget();
    }
}
