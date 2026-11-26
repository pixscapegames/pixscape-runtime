package games.pixscape.runtime.api;

/**
 * High-level API for tile definitions and individual tile layers.
 */
public interface TiledAPI {
    /**
     * Resolves an exported tile definition by tileset asset ID and original local Tiled ID.
     * Returns null for an unknown tileset/tile or a tile omitted from runtime export.
     * O(1) lookup; never creates data. IDs are not list positions or map GIDs.
     * <pre>{@code
     * TileDefinition tile = engine.api().tiled().tile(tilesetAssetId, 7);
     * int cost = tile == null ? 1 : tile.properties().getInt("cost", 1);
     * TileDefinition placed = engine.api().tiled().ofEntityId(tileLayerEntityId)
     *         .tiles().definition(3, 4);
     * boolean solid = placed != null && placed.properties().getBoolean("solid", false);
     * }</pre>
     */
    TileDefinition tile(int tilesetId, int localId);

    /**
     * Resolves global tileset properties, independently of individual tile properties.
     * Uses the same tileset asset ID as {@link #tile(int, int)}, never a map GID or list position.
     * Returns null for a tileset absent from the export, and a non-null empty set for a
     * present tileset without global properties. O(1) lookup with no allocation or data creation.
     * The returned snapshot and all nested values are read-only. A retained snapshot remains
     * readable after project replacement; resolve again to obtain the new project's values.
     * <pre>{@code
     * CustomProperties properties = engine.api().tiled().tilesetProperties(tilesetAssetId);
     * String script = properties == null ? null : properties.getString("script", "");
     * }</pre>
     */
    CustomProperties tilesetProperties(int tilesetId);

    /**
     * Returns a tolerant tile-layer view bound to the current entity incarnation and World.
     */
    TiledLayerRef ofEntityId(int entityId);

    /**
     * Returns a tolerant tile-layer view bound to the entity currently resolved by stable ID.
     */
    TiledLayerRef ofStableId(int stableId);

    /**
     * Strictly resolves a tile-layer entity at acquisition time.
     * The returned reference can later become stale and inert.
     */
    TiledLayerRef requireEntityId(int entityId);

    /**
     * Strictly resolves a tile-layer stable ID at acquisition time.
     * The returned reference can later become stale and inert.
     */
    TiledLayerRef requireStableId(int stableId);

    /**
     * Global animated tile definition registry.
     *
     * <p>This manages animated tile definitions, not per-cell playback state.</p>
     */
    TiledAnimationsAPI animations();
}
