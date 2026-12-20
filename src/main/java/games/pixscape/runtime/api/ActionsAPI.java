package games.pixscape.runtime.api;

import com.badlogic.gdx.math.Interpolation;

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
 * A custom curve must be safe to share across executions.</p>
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

    /** False for unknown, canceled, completed or retired executions. */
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

    /** Waits without writing any property or replacing another action. */
    ActionDefinition delay(float duration);

    /**
     * Copies the ordered steps. Each receives the previous remainder, including zero
     * for instantaneous steps on an exact boundary. An empty sequence is instantaneous.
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
