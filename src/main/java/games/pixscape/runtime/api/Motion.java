package games.pixscape.runtime.api;

import com.badlogic.gdx.math.Interpolation;

/**
 * Reusable motion. Options return new definitions. Delayed steps capture at their first
 * positive sample. Destination references are borrowed, never owned or removed.
 * Durations are seconds, speeds are units/second and angles are counterclockwise radians.
 * Pursuit at a given speed has unknown duration (positive infinity). Path speed uses
 * a table of 1024 chord lengths prepared by speed(). The caller owns the path and
 * its control points. After edits, rebuild speed() before starting again.
 * A zero-length path goes directly to its endpoint on entry.
 */
public interface Motion extends ActionDefinition {
    enum Anchor { ORIGIN, CENTER, BOTTOM_CENTER, FOOTPRINT }
    enum Space { WORLD, HUD }

    /** Timed movement, path or arc. The default duration is one second. */
    Motion duration(float seconds, Interpolation curve);

    default Motion duration(float seconds) {
        return duration(seconds, Interpolation.linear);
    }

    /** Linear travel for moveTo/homeTo or distance along a prepared path. */
    Motion speed(float unitsPerSecond);

    /** Stop at the near boundary. Already inside completes without a write. */
    Motion arrivalRadius(float radius);

    Motion anchor(Anchor anchor);

    /** Logical image coordinates from the bottom left, before trim. */
    Motion imagePoint(float x, float y);

    /** Applied after anchor conversion, in the mobile's position frame. */
    Motion offset(float dx, float dy);

    /** Align local +X with displacement. A position-only mobile cannot rotate. */
    default Motion faceDirection() {
        return faceDirection(0f);
    }

    Motion faceDirection(float offsetRad);

    /** Follow a pose or entity with its orientation and/or visual scale, independently of position. */
    default Motion inherit(boolean rotation, boolean scale) {
        throw new UnsupportedOperationException("Pose inheritance is unavailable.");
    }

    /** Angular bias for face and rotateTowards. */
    Motion angleOffsetRad(float radians);

    /** Ease the initial gap over seconds. Later movement uses exponential tracking with
     * the same time constant, integrated between successive destination samples. */
    Motion smoothing(Interpolation curve, float seconds);

    /** For arcTo, freeze the end on entry instead of tracking it. */
    Motion fixedDestination();

    /** Ellipse semi-axes in the mobile's frame. */
    Motion radius(float x, float y);

    default Motion radius(float radius) {
        return radius(radius, radius);
    }

    Motion period(float seconds);
    Motion startAngleRad(float radians);
    Motion clockwise();
    ActionDefinition forever();
}
