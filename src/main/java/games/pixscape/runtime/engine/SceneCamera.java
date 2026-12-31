package games.pixscape.runtime.engine;

import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.api.ActionTarget;
import games.pixscape.runtime.api.CameraAPI;
import games.pixscape.runtime.api.ECSAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.api.Motion.Anchor;
import games.pixscape.runtime.api.TiledLayerFacade;
import games.pixscape.runtime.engine.ActionExecutions.Channel;
import games.pixscape.runtime.engine.ActionExecutions.Execution;
import games.pixscape.runtime.tiled.TiledProjection;

/** One logical center per visit. Only publish() adds the temporary visual displacement. */
final class SceneCamera implements CameraAPI {
    private OrthographicCamera view;
    private ECSAPI owner;
    private ActionExecutions actions;
    private final float initialX, initialY, initialZoom;
    private float x, y, shakeX, shakeY;
    private boolean bounded, inset, touring, synced, resuming;
    private float midX, midY, halfWidth, halfHeight;
    private Object target;
    private Anchor anchor;
    private float dx, dy, zoneX, zoneY, smoothing;
    private Interpolation curve;
    // The same tracking sample and integration as follow(), outside the action queue.
    private final Execution tracking = new Execution();

    SceneCamera(OrthographicCamera view, ECSAPI owner) {
        this.view = view;
        this.owner = owner;
        initialX = x = view.position.x;
        initialY = y = view.position.y;
        initialZoom = view.zoom;
    }

    @Override
    public boolean alive() {
        return view != null;
    }

    @Override
    public float x() {
        check();
        return x;
    }

    @Override
    public float y() {
        check();
        return y;
    }

    @Override
    public float zoom() {
        check();
        return view.zoom;
    }

    boolean belongsTo(ECSAPI ecs) {
        return owner == ecs;
    }

    private void check() {
        if (!alive()) {
            throw new IllegalStateException("The camera's scene was retired.");
        }
    }

    private static void finite(float x, float y) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            throw new IllegalArgumentException("Expected finite camera coordinates.");
        }
    }

    @Override
    public CameraAPI follow(Object point, Anchor anchor) {
        check();
        if (anchor == null || point == this || !(point instanceof EntityRef
                || point instanceof ActionTarget.Point || point instanceof Vector2)) {
            throw new IllegalArgumentException("Expected a world point or entity anchor.");
        }
        long token = tracking.token;
        MotionDestination.validate(point, this, owner, anchor, null);
        if (tracking.token != token) {
            check();
            return this;
        }
        stopFollowing();
        target = point;
        this.anchor = anchor;
        synced = false;
        refresh();
        return this;
    }

    @Override
    public CameraAPI offset(float dx, float dy) {
        check();
        finite(dx, dy);
        this.dx = dx;
        this.dy = dy;
        refresh();
        return this;
    }

    @Override
    public CameraAPI deadZone(float width, float height) {
        check();
        finite(width, height);
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("Negative dead zone.");
        }
        zoneX = width * .5f;
        zoneY = height * .5f;
        refresh();
        return this;
    }

    @Override
    public CameraAPI smoothing(Interpolation curve, float seconds) {
        check();
        if (curve == null || !Float.isFinite(seconds) || seconds < 0) {
            throw new IllegalArgumentException("Expected an interpolation and non-negative seconds.");
        }
        this.curve = curve;
        smoothing = seconds;
        tracking.rewind();
        tracking.endX = x;
        tracking.endY = y;
        refresh();
        return this;
    }

    @Override
    public void stopFollowing() {
        check();
        // An explicit stop or installation supersedes even a follow still validating its target.
        tracking.token++;
        clearFollowing();
    }

    private boolean ownsSample(long token) {
        return target != null && tracking.token == token;
    }

    private void clearFollowing() {
        resuming = false;
        target = null;
        anchor = null;
        curve = null;
        smoothing = dx = dy = zoneX = zoneY = 0;
        tracking.rewind();
    }

    @Override
    public boolean isFollowing() {
        long token = tracking.token;
        if (target != null && !ActionTargets.alive(target, false) && ownsSample(token)) {
            // Expiration only retires the current sample, not a pending follow request.
            clearFollowing();
        }
        return target != null;
    }

    @Override
    public void sync() {
        check();
        long token = tracking.token;
        refresh();
        if (tracking.token == token) {
            synced = true;
        }
    }

    void refresh() {
        long token = tracking.token;
        if (isFollowing() && tracking.token == token && !touring && smoothing == 0) {
            track(0, token);
        }
        if (alive()) {
            publish();
        }
    }

    void advance(float dt) {
        // An early direct sync already supplied this frame's view to gameplay.
        boolean due = !synced || smoothing > 0;
        synced = false;
        long token = tracking.token;
        if (isFollowing() && tracking.token == token && !touring && due && dt > 0) {
            track(dt, token);
            if (ownsSample(token)) {
                publish();
            }
        }
    }

    private void track(float dt, long token) {
        Vector2 point = tracking.point;
        if (target instanceof EntityRef) {
            try {
                MotionDestination.readEntity((EntityRef) target, anchor, 0, 0, point);
            } catch (PixscapeApiImpl.UnavailableTransform | ActionExecutions.RejectedSample missingAnchor) {
                if (ownsSample(token)) {
                    clearFollowing();
                }
                return;
            }
            if (!ownsSample(token)) {
                return;
            }
        } else {
            float px = ActionTargets.x(target);
            if (!ownsSample(token)) {
                return;
            }
            float py = ActionTargets.y(target);
            if (!ownsSample(token)) {
                return;
            }
            point.set(px, py);
        }
        point.add(dx, dy);
        finite(point.x, point.y);
        // Keep the zone around the desired center, independent of the smoothed view.
        float previousX = tracking.elapsed == 0 ? x : tracking.endX;
        float previousY = tracking.elapsed == 0 ? y : tracking.endY;
        point.x = MathUtils.clamp(previousX, point.x - zoneX, point.x + zoneX);
        point.y = MathUtils.clamp(previousY, point.y - zoneY, point.y + zoneY);
        if (smoothing > 0) {
            if (tracking.elapsed == 0) {
                tracking.startX = x;
                tracking.startY = y;
                if (resuming) {
                    // A tour can end far from a moving subject. Ease the new gap from rest.
                    tracking.endX = point.x;
                    tracking.endY = point.y;
                    resuming = false;
                }
            }
            MotionAction.smooth(tracking, dt, smoothing, curve);
            if (!ownsSample(token)) {
                return;
            }
        }
        x = point.x;
        y = point.y;
    }

    @Override
    public CameraAPI center(float x, float y) {
        setPosition(x, y);
        return this;
    }

    @Override
    public void setPosition(float x, float y) {
        check();
        finite(x, y);
        this.x = x;
        this.y = y;
        publish();
    }

    @Override
    public CameraAPI zoom(float zoom) {
        check();
        if (!(zoom > 0) || !Float.isFinite(zoom)) {
            throw new IllegalArgumentException("Expected finite positive zoom.");
        }
        view.zoom = zoom;
        refresh();
        return this;
    }

    @Override
    public CameraAPI boundsFromLayer(TiledLayerFacade layer) {
        if (layer == null || layer.projection() != TiledProjection.ORTHO) {
            throw new IllegalArgumentException("Expected a live orthogonal tile layer.");
        }
        float left = layer.tileToWorldX(0, 0), bottom = layer.tileToWorldY(0, 0);
        return bounds(left, bottom, left + layer.width() * (float) layer.tileWidth(),
                bottom + layer.height() * (float) layer.tileHeight());
    }

    @Override
    public CameraAPI bounds(float left, float bottom, float right, float top) {
        return limits(left, bottom, right, top, true);
    }

    @Override
    public CameraAPI centerBounds(float left, float bottom, float right, float top) {
        return limits(left, bottom, right, top, false);
    }

    private CameraAPI limits(float left, float bottom, float right, float top, boolean inset) {
        check();
        finite(left, bottom);
        finite(right, top);
        if (right < left || top < bottom) {
            throw new IllegalArgumentException("Inverted camera bounds.");
        }
        this.inset = inset;
        bounded = true;
        midX = (left + right) * .5f;
        midY = (bottom + top) * .5f;
        halfWidth = (right - left) * .5f;
        halfHeight = (top - bottom) * .5f;
        refresh();
        return this;
    }

    @Override
    public CameraAPI clearBounds() {
        check();
        bounded = false;
        refresh();
        return this;
    }

    private void publish() {
        float renderedX = x + shakeX, renderedY = y + shakeY;
        if (bounded) {
            float w = halfWidth, h = halfHeight;
            if (inset) {
                float c = Math.abs(view.up.y), s = Math.abs(view.up.x);
                float vw = view.viewportWidth * view.zoom, vh = view.viewportHeight * view.zoom;
                w = Math.max(0, w - (c * vw + s * vh) * .5f);
                h = Math.max(0, h - (s * vw + c * vh) * .5f);
            }
            x = MathUtils.clamp(x, midX - w, midX + w);
            y = MathUtils.clamp(y, midY - h, midY + h);
            renderedX = MathUtils.clamp(x + shakeX, midX - w, midX + w);
            renderedY = MathUtils.clamp(y + shakeY, midY - h, midY + h);
        }
        view.position.set(renderedX, renderedY, view.position.z);
        if (view.viewportWidth > 0 && view.viewportHeight > 0) {
            view.update();
        }
    }

    void shake(float x, float y) {
        shakeX = x;
        shakeY = y;
        publish();
    }

    void started(ActionExecutions clock, int channels) {
        actions = clock;
        if ((channels & Channel.POSITION.mask()) != 0) {
            touring = true;
        }
    }

    void ended(int channels) {
        if ((channels & Channel.POSITION.mask()) != 0) {
            touring = false;
            synced = false;
            resuming = smoothing > 0;
            tracking.rewind();
        }
        if ((channels & Channel.SHAKE.mask()) != 0) {
            shake(0, 0);
        }
    }

    @Override
    public void reset() {
        stopFollowing();
        if (actions != null) {
            actions.cancelTarget(this);
        }
        bounded = false;
        view.zoom = initialZoom;
        setPosition(initialX, initialY);
    }

    void retire() {
        stopFollowing();
        actions = null;
        owner = null;
        view = null;
    }
}
