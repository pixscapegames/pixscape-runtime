package games.pixscape.runtime.api;

/**
 * High-level sprite/material access for one entity.
 *
 * <p>Operations affect an existing complete authored sprite capability only.
 * They do not convert an arbitrary entity into a sprite.</p>
 */
public interface SpriteFacade {
    /**
     * Returns whether the minimum complete authored sprite capability exists.
     * This does not imply that the sprite is visible, currently resolvable, or submitted.
     */
    boolean exists();

    /**
     * Returns the current sprite asset id, or {@code -1} when the entity has no asset reference.
     */
    int assetId();

    /**
     * Changes the sprite asset within the current atlas tag.
     *
     * <p>The new asset must be available in the current atlas tag. An unavailable or invalid
     * asset causes {@link IllegalArgumentException} before mutation, preserving the previous
     * authored asset and live render binding.</p>
     *
     * @param assetId asset id to assign
     * @return this facade for chaining
     */
    SpriteFacade setAssetId(int assetId);

    /**
     * Changes the sprite asset and atlas tag.
     *
     * <p>The asset must exist in the requested atlas tag. A blank tag resolves to {@code main}.
     * An unavailable or invalid asset causes {@link IllegalArgumentException} before mutation,
     * preserving the previous authored asset and live render binding.</p>
     *
     * @param assetId  asset id to assign
     * @param atlasTag atlas tag to resolve against, or blank for {@code main}
     * @return this facade for chaining
     */
    SpriteFacade setAsset(int assetId, String atlasTag);

    /**
     * Sets whether the sprite participates in rendering.
     *
     * @param visible {@code true} to render the sprite, {@code false} to hide it
     * @return this facade for chaining
     */
    SpriteFacade setVisible(boolean visible);

    /**
     * Sets the sprite tint color.
     *
     * <p>Each color component is clamped to the {@code [0, 1]} range.</p>
     *
     * @param r red channel
     * @param g green channel
     * @param b blue channel
     * @param a alpha channel
     * @return this facade for chaining
     * @throws IllegalArgumentException when any channel is NaN or infinite
     */
    SpriteFacade setTint(float r, float g, float b, float a);

    /**
     * Sets the sprite tint alpha.
     *
     * <p>The value is clamped to the {@code [0, 1]} range.</p>
     *
     * @param alpha alpha channel value
     * @return this facade for chaining
     * @throws IllegalArgumentException when alpha is NaN or infinite
     */
    SpriteFacade setAlpha(float alpha);

    /**
     * Sets the sprite render size in world units.
     * Zero and negative finite dimensions retain their existing Runtime semantics.
     *
     * @param width  render width in world units
     * @param height render height in world units
     * @return this facade for chaining
     * @throws IllegalArgumentException when either dimension is NaN or infinite
     */
    SpriteFacade setSize(float width, float height);

    /**
     * Returns the classic image or animation anchor Z in world pixels, or zero for
     * implicit sprites, stale handles and unsupported visuals. Never creates a component.
     */
    float altitude();

    /**
     * Raises the image and its lighting geometry along world Y from the unchanged ground pose.
     * The value is absolute, independent of the ground beneath the sprite. Negative values
     * are allowed. A stale handle or missing sprite capability is inert.
     * <pre>{@code
     * static void fly(SpriteFacade bird, float seconds) {
     *     float t = Math.max(0f, Math.min(2f, seconds));
     *     bird.setAltitude(150f * (1f - Math.abs(t - 1f)));
     * }
     * }</pre>
     * @param altitude absolute Z of the lighting anchor in world pixels
     * @return this facade for chaining
     * @throws IllegalArgumentException for a non-finite value on a live sprite
     * @throws IllegalStateException for incompatible visuals. Edit Ground and custom surfaces
     * in Studio. For Spatial visuals use {@link SpatialEntityFacade#setAltitude(float)}
     * on the footprint owner.
     */
    SpriteFacade setAltitude(float altitude);

    /** Returns the requested horizontal flip, or false for a stale or non-visual entity. */
    boolean flipX();

    /** Returns the requested vertical flip, or false for a stale or non-visual entity. */
    boolean flipY();

    /**
     * Sets this instance's own visual orientation around the normalized image center.
     * Animations use the same facade through {@link AnimationRef#sprite()} or
     * {@code animation.entity().sprite()}.
     *
     * <p>This Runtime-only state is not saved in scenes or assets. It survives image,
     * animation and atlas binding changes, and composes with clip flips and signed scale.
     * It mirrors texture content inside the existing quad, including deformed quads;
     * transforms, geometry, children, geometric picking and physics remain unchanged.
     * Spatial occlusion rectangles and visual shadows follow the effective image UVs.</p>
     *
     * <p>Repeated identical calls do not invalidate rendering. Stale references and
     * entities without a complete visual capability are inert.</p>
     *
     * @param x requested horizontal flip
     * @param y requested vertical flip
     * @return this facade for chaining
     */
    SpriteFacade setFlip(boolean x, boolean y);

    /**
     * Returns whether horizontal repeat is configured for this sprite.
     */
    boolean repeatsX();

    /**
     * Returns whether vertical repeat is configured for this sprite.
     */
    boolean repeatsY();

    /**
     * Configures axis-aligned Repeat V1 rendering on the X and Y axes.
     *
     * <p>Repeat configuration is effective only for non-animated, axis-aligned
     * sprites. Animated sprites retain the configuration but Runtime does not
     * submit repeated draws for them. Rotated sprites fall back to one draw.
     * Repeat cannot be activated while non-zero authored quad deformation is
     * present.</p>
     *
     * @param repeatX whether to repeat horizontally
     * @param repeatY whether to repeat vertically
     * @return this facade for chaining
     * @throws IllegalStateException when activating Repeat on a deformed quad
     */
    SpriteFacade setRepeat(boolean repeatX, boolean repeatY);
}
