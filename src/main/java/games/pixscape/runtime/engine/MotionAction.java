package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Path;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.api.ActionTarget;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.Arc;
import games.pixscape.runtime.api.ECSAPI;
import games.pixscape.runtime.api.Motion;
import games.pixscape.runtime.engine.ActionExecutions.Channel;
import games.pixscape.runtime.engine.ActionExecutions.Definition;
import games.pixscape.runtime.engine.ActionExecutions.Execution;

/** Options create independent plans. Only the borrowed source and prepared path table are shared. */
final class MotionAction extends Definition implements Motion {
    enum Kind { MOVE, HOME, FOLLOW, FACE, TURN, PATH, ARC, ORBIT }

    final Object destination;
    private final Kind kind;
    private Anchor anchor = Anchor.ORIGIN;
    private Space space;
    private Arc arc;
    private Interpolation curve = Interpolation.linear;
    private PathLengths lengths;
    private float offsetX, offsetY, imageX, imageY;
    private float speed, arrival, smoothing, angle, bias;
    private float radiusX = 1, radiusY = 1;
    private boolean clockwise, fixed, inheritRotation, inheritScale;

    MotionAction(Kind kind, Object destination) {
        super(kind == Kind.FOLLOW || kind == Kind.TURN ? Double.POSITIVE_INFINITY : kind == Kind.FACE ? 0 : 1,
                (kind == Kind.FACE || kind == Kind.TURN ? Channel.ROTATION : Channel.POSITION).mask(), null);
        if (destination == null) {
            throw new IllegalArgumentException("Expected a motion destination or path.");
        }
        this.kind = kind;
        this.destination = destination;
        fixed = kind == Kind.MOVE;
    }

    private MotionAction(MotionAction source, double seconds, int channels) {
        super(seconds, channels, null);
        kind = source.kind;
        destination = source.destination;
        anchor = source.anchor;
        arc = source.arc;
        space = source.space;
        curve = source.curve;
        lengths = source.lengths;
        offsetX = source.offsetX;
        offsetY = source.offsetY;
        imageX = source.imageX;
        imageY = source.imageY;
        speed = source.speed;
        arrival = source.arrival;
        smoothing = source.smoothing;
        angle = source.angle;
        bias = source.bias;
        radiusX = source.radiusX;
        radiusY = source.radiusY;
        inheritRotation = source.inheritRotation;
        inheritScale = source.inheritScale;
        clockwise = source.clockwise;
        fixed = source.fixed;
    }

    private MotionAction copy() {
        return new MotionAction(this, seconds, channels);
    }

    private void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("Invalid motion option for " + kind);
        }
    }

    Motion arc(Space frame, Arc shape) {
        require(frame != null && shape != null);
        space = frame;
        arc = shape;
        return this;
    }

    @Override
    public Motion duration(float seconds, Interpolation interpolation) {
        require((kind == Kind.HOME || kind == Kind.MOVE || kind == Kind.ARC || kind == Kind.PATH)
                && Float.isFinite(seconds) && seconds >= 0f && interpolation != null);
        MotionAction plan = new MotionAction(this, seconds, channels);
        plan.curve = interpolation;
        plan.speed = 0;
        plan.lengths = null;
        return plan;
    }

    @SuppressWarnings("unchecked")
    private Path<Vector2> path() {
        return (Path<Vector2>) destination;
    }

    @Override
    public Motion speed(float rate) {
        require((kind == Kind.HOME || kind == Kind.MOVE || kind == Kind.PATH || kind == Kind.TURN)
                && Float.isFinite(rate) && rate > 0);
        PathLengths table = kind == Kind.PATH ? new PathLengths(path()) : null;
        MotionAction plan = new MotionAction(this, table == null ? Double.POSITIVE_INFINITY : table.total() / rate, channels);
        plan.lengths = table;
        plan.speed = rate;
        plan.curve = Interpolation.linear;
        return plan;
    }

    @Override
    public Motion arrivalRadius(float radius) {
        require((kind == Kind.MOVE || kind == Kind.HOME) && Float.isFinite(radius) && radius >= 0);
        MotionAction plan = copy();
        plan.arrival = radius;
        return plan;
    }

    @Override
    public Motion anchor(Anchor value) {
        require(value != null && kind != Kind.PATH);
        MotionAction plan = copy();
        plan.anchor = value;
        return plan;
    }

    @Override
    public Motion imagePoint(float x, float y) {
        require(kind != Kind.PATH && Float.isFinite(x) && Float.isFinite(y));
        MotionAction plan = copy();
        plan.anchor = null;
        plan.imageX = x;
        plan.imageY = y;
        return plan;
    }

    @Override
    public Motion offset(float dx, float dy) {
        require(Float.isFinite(dx) && Float.isFinite(dy));
        MotionAction plan = copy();
        plan.offsetX = dx;
        plan.offsetY = dy;
        return plan;
    }

    @Override
    public Motion faceDirection(float radians) {
        require(!inheritRotation && (channels & Channel.POSITION.mask()) != 0 && Float.isFinite(radians));
        MotionAction plan = new MotionAction(this, seconds, channels | Channel.ROTATION.mask());
        plan.bias = radians;
        return plan;
    }

    boolean directFollow() {
        return kind == Kind.FOLLOW && smoothing == 0;
    }

    @Override
    public Motion inherit(boolean rotation, boolean scale) {
        require(kind == Kind.FOLLOW && (rotation || scale)
                && (destination instanceof EntityRef || destination instanceof ActionTarget.Pose)
                && (!rotation || (channels & Channel.ROTATION.mask()) == 0));
        MotionAction plan = new MotionAction(this, seconds, channels
                | (rotation ? Channel.ROTATION.mask() : 0) | (scale ? Channel.SCALE.mask() : 0));
        plan.inheritRotation |= rotation;
        plan.inheritScale |= scale;
        return plan;
    }

    @Override
    public Motion angleOffsetRad(float radians) {
        require((kind == Kind.FACE || kind == Kind.TURN) && Float.isFinite(radians));
        MotionAction plan = copy();
        plan.bias = radians;
        return plan;
    }

    @Override
    public Motion smoothing(Interpolation interpolation, float seconds) {
        require(kind == Kind.FOLLOW && interpolation != null && Float.isFinite(seconds) && seconds > 0);
        MotionAction plan = copy();
        plan.curve = interpolation;
        plan.smoothing = seconds;
        return plan;
    }

    @Override
    public Motion fixedDestination() {
        require(kind == Kind.ARC);
        MotionAction plan = copy();
        plan.fixed = true;
        return plan;
    }

    @Override
    public Motion radius(float x, float y) {
        require(kind == Kind.ORBIT && Float.isFinite(x) && Float.isFinite(y) && x >= 0 && y >= 0);
        MotionAction plan = copy();
        plan.radiusX = x;
        plan.radiusY = y;
        return plan;
    }

    @Override
    public Motion period(float seconds) {
        require(kind == Kind.ORBIT && Float.isFinite(seconds) && seconds > 0);
        return new MotionAction(this, seconds, channels);
    }

    @Override
    public Motion startAngleRad(float radians) {
        require(kind == Kind.ORBIT && Float.isFinite(radians));
        MotionAction plan = copy();
        plan.angle = radians;
        return plan;
    }

    @Override
    public Motion clockwise() {
        require(kind == Kind.ORBIT);
        MotionAction plan = copy();
        plan.clockwise = true;
        return plan;
    }

    @Override
    public ActionDefinition forever() {
        return ActionComposition.loop(-1, this);
    }

    @Override
    void validate(Object target, ECSAPI owner) {
        if (kind != Kind.PATH) {
            MotionDestination.validate(destination, target, owner, anchor, space);
        }
        if ((channels & Channel.POSITION.mask()) != 0) {
            ActionTargets.require(target, Channel.POSITION, 0, 0);
        } else {
            ActionTargets.requirePoint(target);
        }
        if (inheritScale) {
            ActionTargets.require(target, Channel.SCALE, 1, 1);
        }
        if ((channels & Channel.ROTATION.mask()) != 0) {
            ActionTargets.require(target, Channel.ROTATION, 0, 0);
        }
    }

    @Override
    double advance(Execution entry, double dt) {
        if (dt == 0 && !entry.synced && (seconds > 0 || kind == Kind.MOVE)) {
            return RUNNING;
        }
        long token = entry.token;
        Object target = entry.target;
        ActionTargets.checkTransform(target);
        float x = ActionTargets.x(target), y = ActionTargets.y(target);
        Vector2 point = entry.point;
        float angle = 0f, sx = 1f, sy = 1f;
        if (kind != Kind.PATH) {
            if (entry.token != token) {
                return RUNNING;
            }
            boolean captured = fixed && entry.elapsed > 0;
            if (!captured) {
                boolean alive = ActionTargets.alive(destination, entry.destinationAttached);
                if (entry.token != token) {
                    return RUNNING;
                }
                if (!alive) {
                    entry.clock.cancel(token);
                    return RUNNING;
                }
            }
            if (space == Space.HUD && !entry.coordinates.hudAvailable()) {
                return RUNNING;
            }
            if (captured) {
                point.set(entry.endX, entry.endY);
            } else {
                if ((inheritRotation || inheritScale) && destination instanceof EntityRef entity) {
                    Vector2 axis = entity.transform().localVectorToWorld(1, 0, entry.scratch);
                    if (inheritRotation) {
                        angle = axis.angleRad();
                    }
                    if (inheritScale) {
                        sx = axis.len();
                        sy = entity.transform().localVectorToWorld(0, 1, axis).len();
                    }
                } else if (destination instanceof ActionTarget.Pose pose) {
                    if (inheritRotation || anchor == null) {
                        angle = pose.rotationRad();
                    }
                    if (inheritScale || anchor == null) {
                        sx = pose.scaleX();
                        sy = pose.scaleY();
                    }
                    if (entry.token != token) {
                        return RUNNING;
                    }
                }
                if (!MotionDestination.read(entry, destination, anchor, imageX, imageY, space, angle, sx, sy)) {
                    // A missing projection is not a successful initial placement. Retry on the clock.
                    if (entry.token == token) {
                        entry.synced = false;
                    }
                    return RUNNING;
                }
                if (entry.token != token) {
                    return RUNNING;
                }
                point.add(offsetX, offsetY);
                checkPoint(point);
            }
        }
        if (!entry.live(token)) {
            return RUNNING;
        }
        if (kind == Kind.FACE || kind == Kind.TURN) {
            return turn(entry, token, point.x - x, point.y - y, dt);
        }
        if (entry.elapsed == 0) {
            entry.startX = x;
            entry.startY = y;
            entry.endX = point.x;
            entry.endY = point.y;
        }
        double remaining;
        if (kind == Kind.FOLLOW) {
            if (smoothing > 0) {
                smooth(entry, dt, smoothing, curve);
            }
            remaining = RUNNING;
        } else if (kind == Kind.PATH || kind == Kind.ARC || kind == Kind.ORBIT) {
            remaining = trajectory(entry, dt);
        } else {
            remaining = travel(entry, x, y, dt);
        }
        if (!entry.live(token)) {
            return RUNNING;
        }
        checkPoint(point);
        if (inheritScale || (channels & Channel.ROTATION.mask()) != 0) {
            applyPose(entry, token, x, y, angle, sx, sy);
        } else if (point.x != x || point.y != y) {
            ActionTargets.checkTransform(target);
            ActionTargets.position(target, point.x, point.y);
        }
        return remaining;
    }

    private void applyPose(Execution entry, long token, float x, float y, float angle, float sx, float sy) {
        Object mobile = entry.target;
        float px = entry.point.x, py = entry.point.y;
        boolean move = px != x || py != y;
        boolean face = move && !inheritRotation && (channels & Channel.ROTATION.mask()) != 0;
        if (face) {
            angle = (float) Math.atan2(py - y, px - x);
        }
        angle += bias;
        boolean rotate = inheritRotation || face;
        if (rotate) {
            ActionTargets.checkRotation(mobile, angle);
        }
        if (inheritScale && (!Float.isFinite(sx) || !Float.isFinite(sy))) {
            throw new ActionExecutions.RejectedSample("Invalid inherited scale.");
        }
        if (mobile instanceof EntityRef entity) {
            ActionTargets.applyPose(entity, move, px, py, rotate, angle, inheritScale, sx, sy);
            return;
        }
        if (move) {
            ActionTargets.position(mobile, px, py);
        }
        if (inheritRotation && entry.live(token)) {
            ActionTargets.rotate(mobile, angle);
        } else if (face && entry.live(token)) {
            // A custom mobile may constrain or reject a displacement.
            float dx = ActionTargets.x(mobile) - x, dy = ActionTargets.y(mobile) - y;
            if ((dx != 0 || dy != 0) && entry.live(token)) {
                ActionTargets.rotate(mobile, (float) Math.atan2(dy, dx) + bias);
            }
        }
        if (inheritScale && entry.live(token)) {
            ActionTargets.scale(mobile, sx, sy);
        }
    }

    static void checkPoint(Vector2 point) {
        if (!Float.isFinite(point.x) || !Float.isFinite(point.y)) {
            throw new ActionExecutions.RejectedSample("Invalid motion sample.");
        }
    }

    private double turn(Execution entry, long token, float dx, float dy, double dt) {
        Object target = entry.target;
        if (dx == 0 && dy == 0) {
            return dt;
        }
        float goal = (float) Math.atan2(dy, dx) + bias;
        if (kind == Kind.FACE) {
            ActionTargets.rotate(target, goal);
            return dt;
        }
        float current = ActionTargets.rotation(target);
        if (entry.token != token) {
            return RUNNING;
        }
        double difference = goal - current;
        double delta = Math.atan2(Math.sin(difference), Math.cos(difference));
        double time = Math.abs(delta) / speed;
        if (time <= dt) {
            ActionTargets.rotate(target, goal);
            return dt - time;
        }
        ActionTargets.rotate(target, (float) (current + (delta < 0 ? -speed : speed) * dt));
        return RUNNING;
    }

    private double travel(Execution entry, float x, float y, double dt) {
        Vector2 point = entry.point;
        float distance = point.dst(x, y);
        if (distance <= arrival) {
            point.set(x, y);
            return dt;
        }
        entry.elapsed += dt;
        if (speed > 0) {
            double time = (distance - arrival) / (double) speed;
            if (dt < time) {
                point.sub(x, y).scl((float) (speed * dt / distance)).add(x, y);
                return RUNNING;
            }
            if (arrival > 0) {
                point.lerp(entry.scratch.set(x, y), arrival / distance);
            }
            return dt - time;
        }
        boolean done = (float) entry.elapsed >= duration();
        if (arrival > 0) {
            float length = point.dst(entry.startX, entry.startY);
            if (length > arrival) {
                point.lerp(entry.scratch.set(entry.startX, entry.startY), arrival / length);
            }
        }
        if (!done) {
            float u = SceneActions.weight(curve, (float) (entry.elapsed / seconds), false);
            point.set(MathUtils.lerp(entry.startX, point.x, u), MathUtils.lerp(entry.startY, point.y, u));
        }
        return done ? Math.max(0, entry.elapsed - seconds) : RUNNING;
    }

    private double trajectory(Execution entry, double dt) {
        entry.elapsed += dt;
        boolean done = (float) entry.elapsed >= duration();
        float u = SceneActions.weight(curve, done ? 1f : (float) (entry.elapsed / seconds), done);
        Vector2 point = entry.point;
        if (kind == Kind.PATH) {
            float parameter = lengths == null || done ? u : lengths.parameter(entry.elapsed * speed);
            path().valueAt(point, MathUtils.clamp(parameter, 0, 1));
            point.add(offsetX, offsetY);
        } else if (kind == Kind.ORBIT) {
            double phase = done ? angle : angle + (clockwise ? -2 : 2) * Math.PI * u;
            point.add(radiusX * (float) Math.cos(phase), radiusY * (float) Math.sin(phase));
        } else if (!done) {
            arc.sample(entry.startX, entry.startY, point.x, point.y, u, point);
        }
        return done ? Math.max(0, entry.elapsed - seconds) : RUNNING;
    }

    // Ease the initial gap on absolute time. Filter subsequent target motion by
    // integrating a linear segment exactly, instead of lerping by a per-frame factor.
    static void smooth(Execution entry, double dt, float smoothing, Interpolation curve) {
        Vector2 point = entry.point;
        float x = point.x, y = point.y;
        double step = dt / smoothing;
        double decay = Math.exp(-step);
        double slope = step < 1e-5 ? 1 - step * .5 : (1 - decay) / step;
        entry.lagX = entry.lagX * decay + (x - entry.endX) * slope;
        entry.lagY = entry.lagY * decay + (y - entry.endY) * slope;
        if (entry.elapsed == 0) {
            entry.startX -= entry.endX;
            entry.startY -= entry.endY;
        }
        entry.endX = x;
        entry.endY = y;
        entry.elapsed += dt;
        float u = SceneActions.weight(curve, (float) (entry.elapsed / smoothing), entry.elapsed >= smoothing);
        point.set((float) (x - entry.lagX + entry.startX * (1 - u)),
                (float) (y - entry.lagY + entry.startY * (1 - u)));
    }
}
