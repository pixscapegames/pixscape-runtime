package games.pixscape.runtime.api;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;

/** Reusable world point sampled by gameplay before actions. Owns no simulation clock. */
public final class ActionAnchor implements ActionTarget.LayerPoint {
    private final ActionTarget.Pose pose;
    private final Vector2 point = new Vector2();

    public ActionAnchor(ActionTarget.Pose pose) {
        this.pose = pose;
    }

    /** Supply coordinates in the pose's world layer. */
    public ActionAnchor at(float x, float y) {
        point.set(x, y);
        return this;
    }

    /** Map a bottom-left artwork point to the current visual pose, reflecting before scaling. */
    public ActionAnchor imagePoint(float x, float y, float artWidth, float artHeight,
                                   AuthoredGeometryFacade image, boolean mirrorX) {
        if (!(artWidth > 0 && artHeight > 0 && image.width() > 0 && image.height() > 0)) {
            throw new IllegalArgumentException("Expected positive artwork and image dimensions.");
        }
        imageToWorld(pose, (mirrorX ? artWidth - x : x) * image.width() / artWidth,
                y * image.height() / artHeight, point);
        return this;
    }

    /** Current simulation pose, with the same logical coordinates as TransformFacade.imageToWorld. */
    public static Vector2 imageToWorld(ActionTarget.Pose pose, float x, float y, Vector2 out) {
        float dx = (x - pose.originX()) * pose.scaleX();
        float dy = (y - pose.originY()) * pose.scaleY();
        float angle = pose.rotationRad();
        float cos = MathUtils.cos(angle), sin = MathUtils.sin(angle);
        return out.set(pose.x() + dx * cos - dy * sin, pose.y() + dx * sin + dy * cos);
    }

    public Vector2 inLayer(LayersAPI layers, int destination, Vector2 out) {
        return layers.convertPoint(layer(), destination, out.set(point));
    }

    @Override
    public boolean alive() {
        return pose.alive();
    }

    @Override
    public int layer() {
        return pose.layer();
    }

    @Override
    public float x() {
        return point.x;
    }

    @Override
    public float y() {
        return point.y;
    }
}
