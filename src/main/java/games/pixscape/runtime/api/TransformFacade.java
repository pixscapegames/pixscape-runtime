package games.pixscape.runtime.api;

import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;

/**
 * High-level authored transform access for one entity.
 * For standalone entities and top-level Game Objects this is the normal authored world pose.
 * For a Game Object member it is the authored local transform relative to its parent; this
 * facade's point/vector conversions use the latest published resolved world transform.
 * Setters establish a standalone authored transform when it is absent.
 * Non-finite position, rotation, scale, origin, and delta values are rejected before mutation.
 * Scale is visual: it changes rendered geometry and propagates through the existing hierarchy,
 * including image-space occlusion zones, but never resizes physics fixtures, footprints, or joints. Changing its sign
 * flips the image without reflecting its collision; a non-centered origin can also shift the image.
 * Ordinary entities support negative, uniform, and non-uniform finite scale, including entities
 * with their own Body and joints. Game Objects require positive uniform scale, and ancestors of
 * Bodies require unit scale. Resizing a Game Object containing authored Physics, including its
 * own Body, is rejected. An ordinary leaf's own Body does not prevent individual visual scaling.
 * Position, rotation, and origin mutations remain forbidden while Runtime Physics owns this
 * entity's realized Body, including while simulation stepping is paused. Bodyless parents may
 * move without carrying realized physical descendants; writeback compensates their locals.
 * Configured but unrealized Bodies retain authored poses. A physical Game Object may retain
 * an unchanged valid scale pair, but cannot resize. Use GameObjectsAPI.place for rigid assembly
 * movement and reparent for world-pose-preserving membership changes after their publication
 * boundaries and outside the Box2D lock. Rejected mutations leave state unchanged.
 */
public interface TransformFacade {
    float x();

    float y();

    /**
     * Allocates a new independent vector containing {@link #x()} and {@link #y()}.
     * Coordinates are local to the parent for Game Object members and authored world
     * coordinates otherwise; no world-transform conversion is performed.
     * Modifying the result never changes the entity or another call's result.
     * A stale reference or an absent transform returns a new zero vector.
     * For frequent calls, prefer {@link #xy(Vector2)} to reuse a vector.
     */
    Vector2 xy();

    /**
     * Copies {@link #x()} and {@link #y()} into {@code out} and returns that same vector,
     * without allocating temporary objects. Suitable for frequent calls with a reused vector.
     * Coordinates are local to the parent for Game Object members and authored world
     * coordinates otherwise; no world-transform conversion is performed.
     * The copied result is independent of the entity: modifying it never changes the entity.
     * The vector is not retained, and this read does not invalidate the transform.
     * A stale reference or an absent transform sets both coordinates to zero.
     *
     * <pre>{@code
     * private final Vector2 position = new Vector2();
     *
     * // On each update:
     * entity.transform().xy(position);
     * }</pre>
     *
     * @param out the caller-owned vector to fill
     * @return exactly {@code out}
     * @throws IllegalArgumentException if {@code out} is null
     */
    Vector2 xy(Vector2 out);

    /** Converts a point through the latest published hierarchy frame into world coordinates.
     * Uses the resolved Body pose when present. Does not process the world or allocate per call.
     * Ordinary leaf origins are geometry-only; parent frames include their hierarchy pivot.
     * Throws for stale handles, absent transforms or unresolved dependent poses.
     */
    Vector2 localToWorld(float x, float y, Vector2 out);

    /** Inverse of localToWorld; additionally rejects singular frames. Failures leave out intact. */
    Vector2 worldToLocal(float x, float y, Vector2 out);

    /**
     * Converts a local displacement vector to world units through the same published frame as
     * {@link #localToWorld}. Applies rotation and scale only, including permitted signed/nonuniform
     * scale; translation and origin offsets have no effect. Does not normalize. Units are Pixscape
     * pixels, not Box2D meters. Uses the published physical pose even when simulation is paused;
     * no extra native pose read or recursive resolution. Returns the caller's out without temporary
     * allocation. Null out/nonfinite inputs or an unavailable frame reject without changing out.
     */
    Vector2 localVectorToWorld(float x, float y, Vector2 out);

    /**
     * Inverse linear conversion of {@link #localVectorToWorld}, using the same singularity policy
     * as {@link #worldToLocal}. Rejection preserves out; translation/origin are excluded.
     */
    Vector2 worldVectorToLocal(float x, float y, Vector2 out);

    /** Authored local origin in pixels; zero for an absent transform or stale reference. */
    float originX();

    /** Authored local origin in pixels; zero for an absent transform or stale reference. */
    float originY();

    float rotationRad();

    float scaleX();

    float scaleY();

    /**
     * Set position and rotation together in the same authored space as setPosition.
     * Validates the entire pose first. An unchanged pose does not dirty geometry.
     */
    default TransformFacade setPose(float x, float y, float radians) {
        throw new UnsupportedOperationException("Combined poses are not supported");
    }

    /**
     * Visual pivot in layer pixels before parallax, using the published world pose
     * (standalone authored pose when unpublished). Unlike xy(), resolves parents.
     * Visual queries below use the same pose and current logical image dimensions
     * and pivot, excluding frame trim, deformation, altitude and Spatial offsets.
     * They reject missing data and stale or unresolved dependent poses.
     */
    default Vector2 origin(Vector2 out) {
        throw new UnsupportedOperationException("Visual origin is not supported");
    }

    /** Logical image pixels from bottom left, Y up, to layer pixels as in origin(). */
    default Vector2 imageToWorld(float x, float y, Vector2 out) {
        throw new UnsupportedOperationException("Image points are not supported");
    }

    /** Transformed center of the logical image rectangle in layer pixels. */
    default Vector2 center(Vector2 out) {
        throw new UnsupportedOperationException("Visual center is not supported");
    }

    /** Midpoint of the transformed image's local bottom edge, independent of Spatial feet. */
    default Vector2 bottomCenter(Vector2 out) {
        throw new UnsupportedOperationException("Visual bottom center is not supported");
    }

    /** Layer-axis bounds of all four transformed logical image corners, in layer pixels. */
    default Rectangle bounds(Rectangle out) {
        throw new UnsupportedOperationException("Visual bounds are not supported");
    }

    /** Maximum distance in layer pixels from the pivot to a scaled logical image corner. */
    default float scaledRectangleRadiusFromOrigin() {
        throw new UnsupportedOperationException("Visual radius is not supported");
    }

    TransformFacade setPosition(float x, float y);

    TransformFacade setX(float x);

    TransformFacade setY(float y);

    TransformFacade moveBy(float dx, float dy);

    TransformFacade setRotationRad(float radians);

    TransformFacade rotateByRad(float radians);

    /**
     * Sets both visual scale axes; subject to the type's hierarchy and physics restrictions.
     */
    TransformFacade setScale(float uniform);

    /**
     * Sets visual scale without resizing fixtures, spatial volumes, or joints.
     */
    TransformFacade setScale(float sx, float sy);

    /**
     * Sets visual X scale, preserving Y; the resulting pair must satisfy Game Object constraints.
     */
    TransformFacade setScaleX(float sx);

    /**
     * Sets visual Y scale, preserving X; the resulting pair must satisfy Game Object constraints.
     */
    TransformFacade setScaleY(float sy);

    TransformFacade setOrigin(float ox, float oy);
}
