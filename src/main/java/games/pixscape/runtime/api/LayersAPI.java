package games.pixscape.runtime.api;

import com.badlogic.gdx.math.Vector2;

/**
 * Read-only scene layers, indexed like {@link RenderOrderFacade#layerIndex()}.
 * Use on the scene thread from READY, including updates before the first render.
 * Reacquire after scene replacement. Retired views throw IllegalStateException.
 *
 * <p>Queries read current layer properties and the camera bound to this World.
 * Apply changes before render preparation for that frame. Structural changes
 * follow Artemis publication. Expert name/index edits require a layer dirty mark.
 * Stable queries are O(1) on average. The first lookup after layer metadata or
 * structure changes may reindex the scene layers.</p>
 *
 * <p>Coordinates are world units before layer parallax. Geometry includes hidden
 * layers and excludes entity transforms, local factors and Physics. All vector
 * methods return the supplied vector. Missing, ambiguous or invalid layers,
 * null vectors and non-finite input points throw IllegalArgumentException.</p>
 */
public interface LayersAPI {
    /** Resolves an exact, case-sensitive scene layer name, including empty layers. */
    int requireIndex(String name);

    /** Logical render enablement only, independent of culling and content. */
    boolean isVisible(int layer);

    /** Whether the scene layer admits Spatial actors, independent of Tiled Spatial Depth. */
    boolean isSpatial(int layer);

    /** Writes the displacement to add to a source point to keep its displayed position. */
    Vector2 offsetBetween(int fromLayer, int toLayer, Vector2 out);

    /** Converts a point in place, preserving its displayed position. */
    Vector2 convertPoint(int fromLayer, int toLayer, Vector2 point);

    /** Writes the current camera center in this layer's coordinates. */
    Vector2 cameraCenter(int layer, Vector2 out);
}
