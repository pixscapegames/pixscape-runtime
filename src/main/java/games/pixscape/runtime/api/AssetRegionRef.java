package games.pixscape.runtime.api;

/**
 * Read-only view of a scene atlas region. Draw through {@link CommonBatch}.
 * For client-owned pixels use {@link AssetsAPI#createPixmap(AssetRegionRef)}.
 */
public interface AssetRegionRef {
    /**
     * Returns the Pixscape asset id encoded in the atlas region.
     */
    int assetId();

    /**
     * Returns the normalized asset name used by runtime lookup.
     */
    String name();

    /** Zero-based ordinal in the ordered group. */
    int frameIndex();

    /** Packer index, possibly sparse, or -1 for an unindexed image. */
    int declaredIndex();

    int frameCount();

    float u1();

    float v1();

    float u2();

    float v2();

    /** Snapshot values remain readable after retirement. Reacquire before use. */
    boolean isCurrent();

    /**
     * Returns the exported pixel width of the region.
     */
    float width();

    /**
     * Returns the exported pixel height of the region.
     */
    float height();
}
