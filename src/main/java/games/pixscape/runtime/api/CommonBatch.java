package games.pixscape.runtime.api;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import games.pixscape.runtime.particle.ParticleEmitter.Particle;
import games.pixscape.runtime.render.BlendMode;

/**
 * Borrowed only for the current callback on the render thread. Never retain it.
 * A view can be reused by its registration. An alias cannot be distinguished
 * during a later valid invocation of the same registration.
 * <p>Values are copied before return. Positions use Y up. Local UVs start at the
 * top left. Explicit corners describe content in BL, TL, TR, BR order with
 * triangles 012 and 230. Rectangle overloads include the original transparent margins.
 * References must belong to this scene's current publication, even off camera.
 * Invalid values are rejected before recording the call.</p>
 */
public interface CommonBatch {
    /**
     * Immediately copy one active native application particle in this batch's coordinates.
     * Set blend from the emitter (premultiplied first, then additive alpha, otherwise alpha).
     * No simulation, coordinate projection or additional trim is applied.
     */
    void draw(Particle particle);

    /** Draw at original size with the lower left of the original box at x,y. */
    void draw(AssetRegionRef image, float x, float y);

    /** Fit the original box into positive dimensions, applying packing offsets once. */
    void draw(AssetRegionRef image, float x, float y, float width, float height);

    /** Apply signed scale and counterclockwise degrees about a pivot relative to the box. */
    void draw(AssetRegionRef image, float x, float y, float originX, float originY,
              float width, float height, float scaleX, float scaleY, float rotation);

    /** Copy transformed corners, independent colors and local UVs without further trim. */
    void draw(AssetRegionRef image, Quad quad);

    /**
     * Borrow an already mapped classic page of this engine's current array.
     * UVs span the whole texture. The owner keeps it alive and unchanged through
     * submission and all replays. Unmapped and disposed textures are rejected.
     */
    void draw(Texture texture, Quad quad);

    /**
     * Copy complete twenty-float quads in the format of {@link Quad#copyVertices}.
     * Offset and count are in floats. Offset need not be aligned. Zero count is valid.
     * All values are checked before any part of the call is recorded.
     */
    void drawQuads(AssetRegionRef image, float[] vertices, int offset, int count);

    /** Copy the modulation. All channels must be finite in [0,1]. */
    void setColor(Color color);

    /**
     * Replace the modulation. RGB bytes are multiplied by their factors, also
     * by modulation alpha for PREMULT_ALPHA (supply premultiplied corners).
     * Alpha multiplies the stored even byte. Products round to nearest with
     * ties up, then bit 24 is cleared. White preserves the original bits.
     */
    void setColor(float red, float green, float blue, float alpha);

    /** Replace the modulation alpha in [0,1] without changing its RGB. */
    void setAlpha(float alpha);

    /** Restore opaque white without changing the blend mode. */
    void resetColor();

    /** Select a non-null material for subsequent draws. Initially ALPHA. */
    void setBlendMode(BlendMode mode);

    /** Restore white, ALPHA blending and normal ambient participation. */
    void reset();
}
