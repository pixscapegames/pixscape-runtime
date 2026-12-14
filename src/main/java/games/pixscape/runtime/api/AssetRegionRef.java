package games.pixscape.runtime.api;

import com.badlogic.gdx.graphics.g2d.TextureRegion;

/**
 * Read-only handle to an asset region resolved from the current scene atlas.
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
     * Creates a fresh defensive snapshot for classic consumers until TA6.
     * @throws IllegalStateException for a retired or descriptor-only reference
     *
     * <p>Mutating the returned object does not modify the indexed atlas binding. The
     * underlying texture is borrowed: reacquire the reference after atlas replacement
     * or scene retirement, and never dispose that texture through this reference.</p>
     */
    TextureRegion region();

    /**
     * Returns the exported pixel width of the region.
     */
    float width();

    /**
     * Returns the exported pixel height of the region.
     */
    float height();
}
