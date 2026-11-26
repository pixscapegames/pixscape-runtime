package games.pixscape.runtime.tiled.profile;

import games.pixscape.runtime.tiled.TiledProjection;
import games.pixscape.runtime.property.PropertySet;

public final class RuntimeTilesetProfile {
    public int tilesetId;
    public String logicalPath;
    public int tileWidth;
    public int tileHeight;
    public int referenceCellWidth;
    public int referenceCellHeight;
    public TiledProjection projection = TiledProjection.ORTHO;
    public RuntimeTilesetAnchor anchor = RuntimeTilesetAnchor.TOP_CENTER;
    public int offsetX;
    public int offsetY;
    public RuntimeTilesetRenderSize renderSize = RuntimeTilesetRenderSize.NATIVE;
    public int[] tileAssetIds = new int[0];
    /** Global tileset properties, independent of the properties of individual tiles. */
    public PropertySet properties = new PropertySet();
    public final com.badlogic.gdx.utils.Array<TileDefinitionData> tiles = new com.badlogic.gdx.utils.Array<>();
    /**
     * Asset-owned, untrimmed PNG resources in original image coordinates; no lighting interpretation.
     */
    public final com.badlogic.gdx.utils.IntMap<String> normalMapSources = new com.badlogic.gdx.utils.IntMap<>();
}
