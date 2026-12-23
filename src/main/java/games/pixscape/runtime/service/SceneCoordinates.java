package games.pixscape.runtime.service;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.utils.viewport.Viewport;
import games.pixscape.runtime.api.CoordinatesAPI;
import games.pixscape.runtime.hud.MaterializedHud;

/** One scratch point per scene. No viewport, stage or projection survives a call. */
final class SceneCoordinates implements CoordinatesAPI {
    private final SceneDrawing scene;
    private final Vector2 point = new Vector2();

    SceneCoordinates(SceneDrawing scene) {
        this.scene = scene;
    }

    private void check(float x, float y, Vector2 out) {
        scene.check();
        if (out == null || !Float.isFinite(x) || !Float.isFinite(y)) {
            throw new IllegalArgumentException("Expected a finite point and output vector");
        }
    }

    private Viewport hud() {
        MaterializedHud hud = scene.engine().getActiveHud();
        Stage stage = hud == null ? null : hud.root().getStage();
        if (stage == null) {
            return null;
        }
        Viewport v = stage.getViewport();
        Camera camera = v.getCamera();
        if (camera == null || v.getScreenWidth() <= 0 || v.getScreenHeight() <= 0
                || !(v.getWorldWidth() > 0f && v.getWorldHeight() > 0f)
                || !(camera.viewportWidth > 0f && camera.viewportHeight > 0f)
                || Gdx.graphics.getWidth() <= 0 || Gdx.graphics.getHeight() <= 0) {
            return null;
        }
        return v;
    }

    @Override
    public boolean hudAvailable() {
        scene.check();
        return hud() != null;
    }

    private boolean write(Vector2 out) {
        if (!Float.isFinite(point.x) || !Float.isFinite(point.y)) {
            return false;
        }
        out.set(point);
        return true;
    }

    @Override
    public boolean worldToScreen(int layer, float x, float y, Vector2 out) {
        check(x, y, out);
        return project(layer, x, y, false) && write(out);
    }

    @Override
    public boolean screenToWorld(int layer, float x, float y, Vector2 out) {
        check(x, y, out);
        return project(layer, x, y, true) && write(out);
    }

    @Override
    public boolean worldToHud(int layer, float x, float y, Vector2 out) {
        check(x, y, out);
        Viewport v = hud();
        if (v == null || !project(layer, x, y, false)) {
            return false;
        }
        return screenToHud(v, point.x, point.y, out);
    }

    @Override
    public boolean screenToHud(float x, float y, Vector2 out) {
        check(x, y, out);
        Viewport v = hud();
        return v != null && screenToHud(v, x, y, out);
    }

    private boolean screenToHud(Viewport v, float x, float y, Vector2 out) {
        // LibGDX unproject alone expects top-left input coordinates.
        v.unproject(point.set(x, Gdx.graphics.getHeight() - y));
        return write(out);
    }

    @Override
    public boolean hudToWorld(int layer, float x, float y, Vector2 out) {
        check(x, y, out);
        Viewport v = hud();
        if (v == null) {
            return false;
        }
        v.project(point.set(x, y));
        return project(layer, point.x, point.y, true) && write(out);
    }

    @Override
    public boolean hudToScreen(float x, float y, Vector2 out) {
        check(x, y, out);
        Viewport v = hud();
        if (v == null) {
            return false;
        }
        v.project(point.set(x, y));
        return write(out);
    }

    private boolean project(int layer, float x, float y, boolean inverse) {
        int[] v = scene.worldViewport(layer, point);
        int width = Gdx.graphics.getWidth(), height = Gdx.graphics.getHeight();
        int bufferWidth = Gdx.graphics.getBackBufferWidth(), bufferHeight = Gdx.graphics.getBackBufferHeight();
        if (width <= 0 || height <= 0 || bufferWidth <= 0 || bufferHeight <= 0 || v[2] <= 0 || v[3] <= 0) {
            return false;
        }
        float[] m = scene.camera().combined.val;
        float a = m[Matrix4.M00], b = m[Matrix4.M01], c = m[Matrix4.M10], d = m[Matrix4.M11];
        if (!inverse) {
            x += point.x;
            y += point.y;
            float cx = a * x + b * y + m[Matrix4.M03];
            float cy = c * x + d * y + m[Matrix4.M13];
            point.set((v[0] + (cx + 1f) * .5f * v[2]) * width / bufferWidth,
                    (v[1] + (cy + 1f) * .5f * v[3]) * height / bufferHeight);
        } else {
            // Invert the same orthographic XY map, independent of the camera's near plane.
            float det = a * d - b * c;
            if (det == 0f || !Float.isFinite(det)) {
                return false;
            }
            float cx = (x * bufferWidth / width - v[0]) * 2f / v[2] - 1f - m[Matrix4.M03];
            float cy = (y * bufferHeight / height - v[1]) * 2f / v[3] - 1f - m[Matrix4.M13];
            point.set((d * cx - b * cy) / det - point.x, (a * cy - c * cx) / det - point.y);
        }
        return true;
    }
}
