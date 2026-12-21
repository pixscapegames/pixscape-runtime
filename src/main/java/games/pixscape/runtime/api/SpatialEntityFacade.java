package games.pixscape.runtime.api;

import com.badlogic.gdx.math.Vector2;

/** Independent footprint ownership and explicit per-visual representation settings.
 * Footprint getters/setters address this entity only. Use resolvedOwner() explicitly to edit
 * an inherited footprint. Rectangle coordinates are logical image pixels before deformation,
 * measured from its bottom-left corner; storage is normalized by DimensionsComponent.
 * Ownership changes publish before return; derived render geometry updates next frame.
 * Apply edits on the engine thread before normal World processing. Rectangle/pivot edits
 * may allocate local settings but never load textures, animation definitions or atlas resources.
 * Stale handles return zero/null/false and setters do nothing before argument validation.
 */
public interface SpatialEntityFacade {
    boolean hasOwnFootprint();

    /** Cached incarnation-safe handle of the nearest footprint owner, or null. */
    EntityRef resolvedOwner();

    /**
     * Effective owner's published footprint center, in layer pixels before parallax.
     * Uses the standalone authored pose if unpublished. Visual scale and altitude do
     * not affect it. Returns false without writing for absent, stale or unresolved data.
     * Read the radius on resolvedOwner().spatial().
     */
    default boolean center(Vector2 out) {
        throw new UnsupportedOperationException("Spatial center is not supported");
    }

    /** Adds the default footprint if absent and initializes unconfigured visuals in its subtree. */
    SpatialEntityFacade addFootprint();

    /** Removes only the own footprint. Inheritance and dormant settings remain available. */
    SpatialEntityFacade removeFootprint();

    float footprintRadius();
    float footprintOffsetX();
    float footprintOffsetY();
    float altitude();
    SpatialEntityFacade setFootprint(float offsetX, float offsetY, float radius);
    SpatialEntityFacade setAltitude(float altitude);

    /**
     * Geometry getters require effective settings on live entities. Missing data
     * throws IllegalStateException, without creating settings. Rectangle getters additionally
     * require the relevant finite positive DimensionsComponent value. Pivot getters do not.
     * Static visuals share one entry; animated entries use (asset ID, clip name), not frame.
     * An absent clip entry resolves to this visual's initial authored pair, independently
     * of playback order and footprint ownership. A real edit copies the effective settings
     * into a local variant, preserving the other fields. Reads never create variants.
     * The pixel values reflect current Dimensions; projected sorting height may differ after
     * transformation and clipping. Changing clips does not create missing settings.
     */
    float rectangleX();
    float rectangleY();
    float rectangleWidth();
    float rectangleHeight();
    float shadowPivotX();
    float shadowPivotY();

    /** Creates the current static/clip settings on first edit, preserving an existing pivot.
     * An own or inherited footprint is not required to store dormant settings. Image Dimensions
     * must be finite and positive. Coordinates are finite logical image pixels from bottom-left;
     * width/height must stay finite and strictly positive after normalization by Dimensions.
     * Rejected numeric values leave settings intact. A pivot without any reference defaults to (0,0).
     * A valid zone may produce empty geometry after clipping or visual deformation.
     */
    SpatialEntityFacade setRectangle(float x, float y, float width, float height);

    /**
     * Finite projected-pixel offset from the resolved footprint owner's origin, independent
     * of the footprint center and image/owner rotation and scale. Inherited representations
     * use their footprint owner's origin. Altitude is not part of this offset.
     * Does not require Dimensions or a footprint to store settings. Without any reference a missing entry
     * is created with normalized rectangle (0,0,1,1); an existing rectangle is preserved.
     */
    SpatialEntityFacade setShadowPivot(float x, float y);
    boolean participatesInRenderOrder();
}
