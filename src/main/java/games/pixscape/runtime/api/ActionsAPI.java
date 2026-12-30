package games.pixscape.runtime.api;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.Path;
import com.badlogic.gdx.math.Vector2;

/**
 * Scene-owned actions on the engine thread. Reacquire after scene replacement.
 * Factories create reusable definitions, never executions. Only start schedules work.
 * Values are captured on the next positive update, before the HUD and world processing.
 * Rendering never advances this clock. Supplied durations are finite, non-negative seconds.
 *
 * <p>Omitting a curve selects linear interpolation. Curves receive normalized time,
 * may overshoot, and are not called at completion, which writes the exact endpoint.
 * Alpha alone is clamped. A non-finite result, an exception from the curve, a lost
 * capability or a forbidden write cancels that action without applying the sample.
 * A custom curve must be safe to share across executions. A follow samples inherited
 * channels before changing the mobile. Side effects of custom Java target methods
 * cannot be rolled back.</p>
 *
 * <p>Destinations can be EntityRef, Actor, Vector2 or ActionTarget.Point. Visual
 * anchors read the last published pose. An unparented origin reads current authored
 * x/y, so it can observe an earlier action in this update. Bare points inherit the
 * mobile's frame. Actor anchors use localToStageCoordinates, with the pivot as origin.
 * Entity and actor destinations convert through layer and stage coordinates into
 * the mobile's parent space. HUD transfers wait for a usable viewport.</p>
 *
 * <p>Zero duration writes on the next positive update. Position, rotation, scale and
 * alpha have independent channels. Direct writes do not cancel actions. Explicitly
 * cancel the token to keep a manual change from being overwritten on the next step.</p>
 */
public interface ActionsAPI {
    /**
     * Prepares execution slots. Count one per occurrence including each group and
     * only one copy of a repeated body. Capacity grows on demand.
     */
    void reserve(int count);

    /**
     * Starts a definition from this Runtime on a live entity of this engine. The returned
     * opaque token expires on cancellation, completion, target loss or scene retirement.
     * A valid start replaces an existing action on the same entity and property, even
     * through a different reference. A composition holds all its channels until it
     * stops. A conflict replaces the entire composition. A rejected start leaves the
     * previous action intact.
     * @throws IllegalArgumentException for invalid arguments or incompatible targets
     * @throws IllegalStateException for a retired scene or a Physics-owned pose
     */
    long start(EntityRef target, ActionDefinition action);

    /**
     * Also accepts Vector2, Scene2D Actor and ActionTarget capabilities by identity.
     * Scene2D writes are parent-local (degrees converted at the boundary). Attached
     * actors must remain attached. Detached actors may be used for layout-free work.
     */
    default long start(Object mobile, ActionDefinition action) {
        if (mobile instanceof EntityRef) {
            return start((EntityRef) mobile, action);
        }
        throw new UnsupportedOperationException("Non-entity targets are unavailable.");
    }

    /** Runs a composition of callbacks, timers or primitive setters without a mobile. */
    default long start(ActionDefinition action) {
        throw new UnsupportedOperationException("Standalone actions are unavailable.");
    }

    /**
     * Animate one active emission. The returned action token is independent of the source token.
     * Completing or removing the emission cancels its actions. Canceling an action leaves it alive.
     */
    default long start(ParticleSource source, long emission, ActionDefinition action) {
        throw new UnsupportedOperationException("Particle actions are unavailable.");
    }

    /**
     * Sample a standalone direct follow now, including while paused. Skips its next clock sample.
     * Does not advance simulation or run scheduled tasks. Sampling may call target methods.
     * False for expired actions, a rejected sample or an unavailable projection.
     */
    default boolean sync(long action) {
        throw new UnsupportedOperationException("Immediate follow is unavailable.");
    }

    /**
     * Checks target liveness, which may call user code and retire the execution.
     * False for unknown, canceled, completed or retired executions.
     */
    boolean isRunning(long token);

    /** Immediately stops the action. Unknown and expired tokens have no effect. */
    void cancel(long token);

    /** Uses TransformFacade coordinates in pixels, local to a member's parent. */
    ActionDefinition moveTo(float x, float y, float duration, Interpolation interpolation);

    default ActionDefinition moveTo(float x, float y, float duration) {
        return moveTo(x, y, duration, Interpolation.linear);
    }

    /** Signed displacement in the same space as moveTo. */
    ActionDefinition moveBy(float dx, float dy, float duration, Interpolation interpolation);

    default ActionDefinition moveBy(float dx, float dy, float duration) {
        return moveBy(dx, dy, duration, Interpolation.linear);
    }

    /** Absolute rotation in radians, without shortest-path reduction. */
    ActionDefinition rotateToRad(float angle, float duration, Interpolation interpolation);

    default ActionDefinition rotateToRad(float angle, float duration) {
        return rotateToRad(angle, duration, Interpolation.linear);
    }

    /** Signed change in radians, preserving complete turns. */
    ActionDefinition rotateByRad(float delta, float duration, Interpolation interpolation);

    default ActionDefinition rotateByRad(float delta, float duration) {
        return rotateByRad(delta, duration, Interpolation.linear);
    }

    /** Applies the same axis and hierarchy rules as TransformFacade.setScale. */
    ActionDefinition scaleTo(float sx, float sy, float duration, Interpolation interpolation);

    default ActionDefinition scaleTo(float sx, float sy, float duration) {
        return scaleTo(sx, sy, duration, Interpolation.linear);
    }

    default ActionDefinition scaleTo(float scale, float duration, Interpolation interpolation) {
        return scaleTo(scale, scale, duration, interpolation);
    }

    default ActionDefinition scaleTo(float scale, float duration) {
        return scaleTo(scale, scale, duration);
    }

    /** Uses the current sprite alpha. Clamps to [0, 1] without changing RGB or visibility. */
    ActionDefinition alphaTo(float alpha, float duration, Interpolation interpolation);

    default ActionDefinition alphaTo(float alpha, float duration) {
        return alphaTo(alpha, duration, Interpolation.linear);
    }

    default ActionDefinition fadeIn(float duration, Interpolation interpolation) {
        return alphaTo(1f, duration, interpolation);
    }

    default ActionDefinition fadeIn(float duration) {
        return fadeIn(duration, Interpolation.linear);
    }

    default ActionDefinition fadeOut(float duration, Interpolation interpolation) {
        return alphaTo(0f, duration, interpolation);
    }

    default ActionDefinition fadeOut(float duration) {
        return fadeOut(duration, Interpolation.linear);
    }

    @FunctionalInterface
    interface FloatSetter {
        void set(float value);
    }

    /** Animate positive orthographic zoom. Does not suspend follow. */
    default ActionDefinition zoomTo(float zoom, float seconds, Interpolation curve) {
        throw new UnsupportedOperationException("Camera zoom is unavailable.");
    }

    default ActionDefinition zoomTo(float zoom, float seconds) {
        return zoomTo(zoom, seconds, Interpolation.linear);
    }

    /** Deterministic decaying camera displacement, in world units. Independent of logical position. */
    default ActionDefinition shake(float amplitude, float seconds) {
        throw new UnsupportedOperationException("Camera shake is unavailable.");
    }

    /** Freeze the destination on entry. Choose duration or speed. */
    default Motion moveTo(Object destination) {
        throw new UnsupportedOperationException("moveTo is unavailable.");
    }

    /** Track the destination until arrival. A timed step reaches the current endpoint. */
    default Motion homeTo(Object destination) {
        throw new UnsupportedOperationException("homeTo is unavailable.");
    }

    /** Follow a Java point such as a current gameplay pose. */
    default Motion follow(ActionTarget.Point destination) {
        return follow((Object) destination);
    }

    /** Follow indefinitely. Direct by default. See Motion.smoothing for the time response. */
    default Motion follow(Object destination) {
        throw new UnsupportedOperationException("follow is unavailable.");
    }

    /** Instantly face a point, preserving rotation when coincident. */
    default Motion face(Object destination) {
        throw new UnsupportedOperationException("face is unavailable.");
    }

    /** Turn at most this many radians per second along the shortest arc. */
    default Motion rotateTowards(Object destination, float radiansPerSecond) {
        throw new UnsupportedOperationException("rotateTowards is unavailable.");
    }

    /** Prepare a path before choosing its speed or duration. */
    default Motion followPath(Path<Vector2> path) {
        return followPath(path, 1f);
    }

    /** Borrow a LibGDX path. Keep it unchanged during use. Rebuild the speed definition after edits. */
    default Motion followPath(Path<Vector2> path, float seconds) {
        throw new UnsupportedOperationException("followPath is unavailable.");
    }

    /** Live arc in the specified mobile space. Use fixedDestination() for a snapshot. */
    default Motion arcTo(Object destination, Motion.Space space, Arc arc) {
        throw new UnsupportedOperationException("arcTo is unavailable.");
    }

    /** One counterclockwise revolution from +X around a live center. */
    default Motion orbitAround(Object center) {
        throw new UnsupportedOperationException("orbitAround is unavailable.");
    }

    /** Remove the mobile through its native lifecycle. Use last in a sequence. */
    default ActionDefinition remove() {
        throw new UnsupportedOperationException("remove is unavailable.");
    }

    /** Snapshot RGBA. Claims alpha too. */
    default ActionDefinition tintTo(Color color, float seconds, Interpolation curve) {
        throw new UnsupportedOperationException("tintTo is unavailable.");
    }

    /** Scale to a relative factor then restore both original axes. */
    default ActionDefinition pulse(float factor, float seconds, Interpolation curve) {
        throw new UnsupportedOperationException("pulse is unavailable.");
    }

    /** Primitive property tween. Reuse the same setter instance to identify its property. */
    default ActionDefinition interpolate(float from, float to, float seconds, Interpolation curve, FloatSetter setter) {
        throw new UnsupportedOperationException("interpolate is unavailable.");
    }

    default ActionDefinition tintTo(Color color, float seconds) {
        return tintTo(color, seconds, Interpolation.linear);
    }

    default ActionDefinition pulse(float factor, float seconds) {
        return pulse(factor, seconds, Interpolation.sine);
    }

    /** Waits without writing any property or replacing another action. */
    ActionDefinition delay(float duration);

    /**
     * Copies the ordered steps. Each receives the previous remainder, including zero
     * for instantaneous steps on an exact boundary. A destination snapshot always
     * waits for positive time. An empty sequence is instantaneous.
     */
    default ActionDefinition sequence(ActionDefinition... actions) {
        throw new UnsupportedOperationException("Action sequences are unavailable.");
    }

    /**
     * Copies the branches. Steps unfinished branches in argument order with the same
     * delta and consumes the longest duration. An empty group is instantaneous.
     * @throws IllegalArgumentException if two branches claim the same property
     */
    default ActionDefinition parallel(ActionDefinition... actions) {
        throw new UnsupportedOperationException("Parallel actions are unavailable.");
    }

    /** Re-enters the action count times. Zero is a no-op. Negative counts are invalid. */
    default ActionDefinition repeat(int count, ActionDefinition action) {
        throw new UnsupportedOperationException("Repeated actions are unavailable.");
    }

    /**
     * Repeats until stopped. The body must have positive duration. If a cycle cannot
     * reduce a very large remaining delta at machine precision it yields to the next update.
     */
    default ActionDefinition forever(ActionDefinition action) {
        throw new UnsupportedOperationException("Continuous actions are unavailable.");
    }

    /**
     * Invokes a shared task once per visit on the engine thread. Starts from the task
     * wait for the next positive update. A RuntimeException cancels this execution
     * without interrupting the others.
     */
    default ActionDefinition run(Runnable task) {
        throw new UnsupportedOperationException("Action callbacks are unavailable.");
    }
}
