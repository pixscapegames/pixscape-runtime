package games.pixscape.runtime.api;

import com.badlogic.gdx.graphics.Pixmap;

/**
 * Lookup API for assets exported into the current scene atlas.
 *
 * <p>The runtime only knows about assets included in the scene's Runtime Availability
 * set during export. Methods that resolve an asset throw when the requested asset is not
 * present in the current scene atlas; use {@code contains(...)} to probe first.</p>
 */
public interface AssetsAPI {
    /**
     * Resolves an exported atlas region by its logical name.
     *
     * <p>Names are matched against the normalized atlas region name, without directory and
     * extension suffixes, ignoring case and trimming caller input. If several assets have
     * the same logical name, the first group in atlas order wins; use the asset ID to
     * disambiguate. Present and absent names use the index built at atlas publication.</p>
     *
     * @param name asset name to resolve
     * @return shared immutable view of the first frame
     * @throws IllegalArgumentException when the asset is not available in the current scene atlas
     */
    AssetRegionRef region(String name);

    /**
     * Resolves an exported atlas region by asset id.
     *
     * @param assetId asset id to resolve
     * @return shared immutable view of the first frame
     * @throws IllegalArgumentException when the asset is not available in the current scene atlas
     */
    AssetRegionRef region(int assetId);

    /**
     * Resolves a zero-based ordinal after ordering by declared packer index.
     * Throws IllegalArgumentException for an absent asset or an invalid ordinal.
     */
    AssetRegionRef region(int assetId, int frameIndex);

    /**
     * Copies the exported frame into a new mutable RGBA8888 image at its original size,
     * top left first. Packing rotation is undone and trimmed margins are transparent black.
     * Each result belongs to the caller. Dispose it even if the scene or engine has closed.
     * Browser canvas conversion may round colors or lose RGB at zero alpha.
     *
     * <p>Call occasionally on the Runtime thread after READY, outside loading, World
     * processing and rendering. This synchronous operation can read and decode an entire
     * page. Keep page sources readable and unchanged until retirement. A publication
     * identifies metadata, not the contents of mutable files.</p>
     *
     * @param region current scene view returned by a region lookup
     * @return independent CPU image, never null
     * @throws IllegalArgumentException for a null, forged, foreign or retired view
     * @throws UnsupportedOperationException for a page without a CPU source
     * @throws IllegalStateException for invalid timing, metadata or unreadable page data
     */
    Pixmap createPixmap(AssetRegionRef region);

    /**
     * Returns whether an asset name can be resolved in the current scene atlas.
     *
     * @param name asset name to test
     * @return {@code true} when the asset is available for this scene
     */
    boolean contains(String name);

    /**
     * Returns whether an asset id can be resolved in the current scene atlas.
     *
     * @param assetId asset id to test
     * @return {@code true} when the asset is available for this scene
     */
    boolean contains(int assetId);
}
