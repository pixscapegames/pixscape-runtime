package games.pixscape.runtime.api;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.utils.NumberUtils;

/**
 * Four independent corners in Y-up drawing units. No image, engine, GL context or World is
 * required. Instances own their data, may outlive any scene and must be confined to one
 * thread at a time (even reads may update the position cache). After construction successful
 * operations use only existing storage. Mutators return this quad for chaining.
 *
 * <p>Corner identities stay fixed under deformation and reflection. Triangles 012 and 230
 * share diagonal 02. Concave, crossed, collapsed and overlapping geometry keeps those same
 * triangles. No polygon sorting, clipping or general triangulation is implied.</p>
 *
 * <p>The reference box defines position, size and center independently of the actual vertices.
 * Each final point is position + origin + rotation(scale * (local point - origin)).
 * Coordinates describe the visible image content directly. UV pairs use the upright content
 * from top left (0,0) to bottom right (1,1), before any atlas mapping. Colors are copied and
 * stored as LibGDX packed ABGR floats with even alpha bytes. No premultiplication or tint is
 * applied. Gradients attach to logical corners and interpolate per triangle when drawn.</p>
 *
 * <p>Invalid arguments throw IllegalArgumentException. Use finite numbers, positive reference
 * sizes, channels and UVs in [0,1], corners 0 through 3, valid packed bits and non-null
 * arguments. Derived positions outside float range throw IllegalStateException when read.
 * All angles are counterclockwise degrees. Array offsets count floats.</p>
 */
public final class Quad {
    /** First logical corner. */
    public static final int BOTTOM_LEFT = 0;
    /** Second logical corner. */
    public static final int TOP_LEFT = 1;
    /** Third logical corner. */
    public static final int TOP_RIGHT = 2;
    /** Fourth logical corner. */
    public static final int BOTTOM_RIGHT = 3;
    /** X, Y, packed ABGR, local U and local V. */
    public static final int VERTEX_SIZE = 5;
    /** Float count for the four exported vertices. */
    public static final int FLOATS = 4 * VERTEX_SIZE;

    // First twenty words are ready to copy once XY is current. The tail owns the local XY.
    private final float[] data = new float[FLOATS + 8];
    private float x, y, width, height, originX, originY, scaleX, scaleY, rotation;
    private boolean dirty;

    /** Create an upright white unit quad with identity transform and full local UVs. */
    public Quad() {
        reset();
    }

    /** Create an independent copy including the reference box and transform. */
    public Quad(Quad other) {
        set(other);
    }

    /** Restore the unit square at zero, origin zero, scale one, angle zero, full UVs and white. */
    public Quad reset() {
        originX = originY = rotation = 0f;
        scaleX = scaleY = 1f;
        setBounds(0f, 0f, 1f, 1f);
        resetUVs();
        resetColor();
        updatePositions();
        return this;
    }

    /** Copy the complete state by value, including any pending geometry changes. */
    public Quad set(Quad other) {
        if (other == null) {
            throw new IllegalArgumentException("Source quad is required");
        }
        if (other != this) {
            System.arraycopy(other.data, 0, data, 0, data.length);
            x = other.x;
            y = other.y;
            width = other.width;
            height = other.height;
            originX = other.originX;
            originY = other.originY;
            scaleX = other.scaleX;
            scaleY = other.scaleY;
            rotation = other.rotation;
            dirty = other.dirty;
        }
        return this;
    }

    /** Rebuild a rectangle, discarding deformation. Preserve the local origin in absolute
     * units, rotation, scale, UVs and colors. Both sizes must be positive. */
    public Quad setBounds(float x, float y, float width, float height) {
        size(width, height);
        setPosition(x, y);
        this.width = width;
        this.height = height;
        data[FLOATS] = data[FLOATS + 1] = data[FLOATS + 2] = data[FLOATS + 7] = 0f;
        data[FLOATS + 3] = data[FLOATS + 5] = height;
        data[FLOATS + 4] = data[FLOATS + 6] = width;
        return this;
    }

    /** Move the reference box's lower left before scaling and rotation. Preserve all local points. */
    public Quad setPosition(float x, float y) {
        point(x, y);
        this.x = x;
        this.y = y;
        dirty = true;
        return this;
    }

    /** Move the box horizontally to x. */
    public Quad setX(float x) {
        return setPosition(x, y);
    }

    /** Move the box vertically to y. */
    public Quad setY(float y) {
        return setPosition(x, y);
    }

    /** Add a translation in destination units, independent of rotation and scale. */
    public Quad translate(float dx, float dy) {
        return setPosition(x + dx, y + dy);
    }

    /** Add a horizontal displacement. */
    public Quad translateX(float dx) {
        return setX(x + dx);
    }

    /** Add a vertical displacement. */
    public Quad translateY(float dy) {
        return setY(y + dy);
    }

    /** Position the untransformed reference box by its center. */
    public Quad setCenter(float x, float y) {
        return setPosition(x - width * .5f, y - height * .5f);
    }

    /** Set the horizontal center of the untransformed reference box. */
    public Quad setCenterX(float x) {
        return setX(x - width * .5f);
    }

    /** Set the vertical center of the untransformed reference box. */
    public Quad setCenterY(float y) {
        return setY(y - height * .5f);
    }

    /** Place the pivot at the supplied destination coordinates without changing its local offset. */
    public Quad setOriginBasedPosition(float x, float y) {
        return setPosition(x - originX, y - originY);
    }

    /** Resize the reference box about its lower left. Scale local points and pivot by the
     * new-to-old axis ratios, preserving proportional deformation. Both sizes must be positive. */
    public Quad setSize(float width, float height) {
        size(width, height);
        double sx = (double) width / this.width;
        double sy = (double) height / this.height;
        float ox = resized(originX, sx);
        float oy = resized(originY, sy);
        setVertices(resized(data[FLOATS], sx), resized(data[FLOATS + 1], sy),
                resized(data[FLOATS + 2], sx), resized(data[FLOATS + 3], sy),
                resized(data[FLOATS + 4], sx), resized(data[FLOATS + 5], sy),
                resized(data[FLOATS + 6], sx), resized(data[FLOATS + 7], sy));
        originX = ox;
        originY = oy;
        this.width = width;
        this.height = height;
        return this;
    }

    private static float resized(float value, double ratio) {
        float result = (float) (value * ratio);
        if (!Float.isFinite(result)) {
            throw new IllegalArgumentException("Resized quad coordinate exceeds float range");
        }
        return result;
    }

    /** Resize horizontally, including local X coordinates and pivot X. */
    public Quad setWidth(float width) {
        return setSize(width, height);
    }

    /** Resize vertically, including local Y coordinates and pivot Y. */
    public Quad setHeight(float height) {
        return setSize(width, height);
    }

    /** Set the pivot in local unscaled units, optionally outside the box. */
    public Quad setOrigin(float x, float y) {
        point(x, y);
        originX = x;
        originY = y;
        dirty = true;
        return this;
    }

    /** Use the reference box center, independent of corner deformation. */
    public Quad setOriginCenter() {
        return setOrigin(width * .5f, height * .5f);
    }

    /** Set both signed scale factors about the pivot. Zero collapses the geometry. */
    public Quad setScale(float scale) {
        return setScale(scale, scale);
    }

    /** Set independent signed scale factors. Negative values reflect geometry with its UVs attached. */
    public Quad setScale(float scaleX, float scaleY) {
        if (!Float.isFinite(scaleX) || !Float.isFinite(scaleY)) {
            throw new IllegalArgumentException("Quad scale must be finite");
        }
        this.scaleX = scaleX;
        this.scaleY = scaleY;
        dirty = true;
        return this;
    }

    /** Set the signed horizontal scale factor. */
    public Quad setScaleX(float scale) {
        return setScale(scale, scaleY);
    }

    /** Set the signed vertical scale factor. */
    public Quad setScaleY(float scale) {
        return setScale(scaleX, scale);
    }

    /** Replace the pivot rotation in counterclockwise degrees. */
    public Quad setRotation(float degrees) {
        if (!Float.isFinite(degrees)) {
            throw new IllegalArgumentException("Quad rotation must be finite");
        }
        rotation = degrees;
        dirty = true;
        return this;
    }

    /** Add counterclockwise degrees to the stored rotation. */
    public Quad rotate(float degrees) {
        return setRotation(rotation + degrees);
    }

    /** Return the reference box left X. */
    public float getX() {
        return x;
    }

    /** Return the reference box bottom Y. */
    public float getY() {
        return y;
    }

    /** Return the reference box center X. */
    public float getCenterX() {
        return x + width * .5f;
    }

    /** Return the reference box center Y. */
    public float getCenterY() {
        return y + height * .5f;
    }

    /** Return the unscaled reference width. */
    public float getWidth() {
        return width;
    }

    /** Return the unscaled reference height. */
    public float getHeight() {
        return height;
    }

    /** Return the local pivot X. */
    public float getOriginX() {
        return originX;
    }

    /** Return the local pivot Y. */
    public float getOriginY() {
        return originY;
    }

    /** Return the signed horizontal scale. */
    public float getScaleX() {
        return scaleX;
    }

    /** Return the signed vertical scale. */
    public float getScaleY() {
        return scaleY;
    }

    /** Return the stored rotation in degrees without normalization. */
    public float getRotation() {
        return rotation;
    }

    /** Replace one local point without changing the box, pivot or transform. */
    public Quad setVertex(int corner, float x, float y) {
        int i = FLOATS + 2 * checked(corner);
        point(x, y);
        data[i] = x;
        data[i + 1] = y;
        dirty = true;
        return this;
    }

    /** Replace all local points, in bottom-left, top-left, top-right, bottom-right order.
     * With the reset transform the supplied coordinates are also the final coordinates. */
    public Quad setVertices(float x1, float y1, float x2, float y2,
                            float x3, float y3, float x4, float y4) {
        point(x1, y1);
        point(x2, y2);
        point(x3, y3);
        point(x4, y4);
        data[FLOATS] = x1;
        data[FLOATS + 1] = y1;
        data[FLOATS + 2] = x2;
        data[FLOATS + 3] = y2;
        data[FLOATS + 4] = x3;
        data[FLOATS + 5] = y3;
        data[FLOATS + 6] = x4;
        data[FLOATS + 7] = y4;
        dirty = true;
        return this;
    }

    /** Return the local X before transformation. */
    public float getLocalX(int corner) {
        return data[FLOATS + 2 * checked(corner)];
    }

    /** Return the local Y before transformation. */
    public float getLocalY(int corner) {
        return data[FLOATS + 2 * checked(corner) + 1];
    }

    /** Return the final transformed X in drawing units. */
    public float getTransformedX(int corner) {
        int index = checked(corner) * VERTEX_SIZE;
        updatePositions();
        return data[index];
    }

    /** Return the final transformed Y in drawing units. */
    public float getTransformedY(int corner) {
        int index = checked(corner) * VERTEX_SIZE;
        updatePositions();
        return data[index + 1];
    }

    /** Return the minimum transformed X of all four corners. */
    public float getMinX() {
        updatePositions();
        return Math.min(Math.min(data[0], data[5]), Math.min(data[10], data[15]));
    }

    /** Return the minimum transformed Y of all four corners. */
    public float getMinY() {
        updatePositions();
        return Math.min(Math.min(data[1], data[6]), Math.min(data[11], data[16]));
    }

    /** Return the maximum transformed X of all four corners. */
    public float getMaxX() {
        updatePositions();
        return Math.max(Math.max(data[0], data[5]), Math.max(data[10], data[15]));
    }

    /** Return the maximum transformed Y of all four corners. */
    public float getMaxY() {
        updatePositions();
        return Math.max(Math.max(data[1], data[6]), Math.max(data[11], data[16]));
    }

    private void updatePositions() {
        if (!dirty) {
            return;
        }
        float degrees = rotation % 360f;
        boolean translateOnly = degrees == 0f && scaleX == 1f && scaleY == 1f;
        float cos = degrees == 0f ? 1f : MathUtils.cosDeg(degrees);
        float sin = degrees == 0f ? 0f : MathUtils.sinDeg(degrees);
        for (int i = 0, j = FLOATS; i < FLOATS; i += VERTEX_SIZE, j += 2) {
            float px = data[j];
            float py = data[j + 1];
            if (translateOnly) {
                px = x == 0f ? px : x + px;
                py = y == 0f ? py : y + py;
            } else {
                double dx = ((double) px - originX) * scaleX;
                double dy = ((double) py - originY) * scaleY;
                px = (float) ((double) x + originX + (cos * dx - sin * dy));
                py = (float) ((double) y + originY + (sin * dx + cos * dy));
            }
            if (!Float.isFinite(px) || !Float.isFinite(py)) {
                throw new IllegalStateException("Transformed quad exceeds float range");
            }
            data[i] = px;
            data[i + 1] = py;
        }
        dirty = false;
    }

    /** Set one local content UV pair. U increases rightward and V downward. */
    public Quad setUV(int corner, float u, float v) {
        int index = checked(corner) * VERTEX_SIZE + 3;
        uv(u, v);
        data[index] = u;
        data[index + 1] = v;
        return this;
    }

    /** Replace all four independent local pairs in logical corner order. */
    public Quad setUVs(float u1, float v1, float u2, float v2,
                       float u3, float v3, float u4, float v4) {
        uv(u1, v1);
        uv(u2, v2);
        uv(u3, v3);
        uv(u4, v4);
        data[3] = u1;
        data[4] = v1;
        data[8] = u2;
        data[9] = v2;
        data[13] = u3;
        data[14] = v3;
        data[18] = u4;
        data[19] = v4;
        return this;
    }

    /** Return the corner's local horizontal texture coordinate. */
    public float getU(int corner) {
        return data[checked(corner) * VERTEX_SIZE + 3];
    }

    /** Return the corner's local vertical texture coordinate. */
    public float getV(int corner) {
        return data[checked(corner) * VERTEX_SIZE + 4];
    }

    /** Restore full upright content in the order (0,1), (0,0), (1,0), (1,1). */
    public Quad resetUVs() {
        return setUVs(0, 1, 0, 0, 1, 0, 1, 1);
    }

    /** Exchange complete UV pairs between left and right corners (3,2,1,0). */
    public Quad flipX() {
        return setUVs(data[18], data[19], data[13], data[14], data[8], data[9], data[3], data[4]);
    }

    /** Exchange complete UV pairs between bottom and top corners (1,0,3,2). */
    public Quad flipY() {
        return setUVs(data[8], data[9], data[3], data[4], data[18], data[19], data[13], data[14]);
    }

    /** Rotate image placement by a quarter turn, permuting pairs only.
     * Clockwise reads old corners 3,0,1,2. Counterclockwise reads 1,2,3,0. */
    public Quad rotateUV90(boolean clockwise) {
        if (clockwise) {
            return setUVs(data[18], data[19], data[3], data[4], data[8], data[9], data[13], data[14]);
        }
        return setUVs(data[8], data[9], data[13], data[14], data[18], data[19], data[3], data[4]);
    }

    /** Copy one RGBA color to all corners immediately. */
    public Quad setColor(Color color) {
        return uniform(pack(color));
    }

    /** Replace all corner colors with the supplied unit RGBA channels. */
    public Quad setColor(float r, float g, float b, float a) {
        return uniform(pack(r, g, b, a));
    }

    /** Copy an RGBA color into one corner. */
    public Quad setColor(int corner, Color color) {
        data[checked(corner) * VERTEX_SIZE + 2] = pack(color);
        return this;
    }

    /** Replace one corner color with unit RGBA channels. */
    public Quad setColor(int corner, float r, float g, float b, float a) {
        data[checked(corner) * VERTEX_SIZE + 2] = pack(r, g, b, a);
        return this;
    }

    /** Copy four colors in logical corner order. */
    public Quad setColors(Color bottomLeft, Color topLeft, Color topRight, Color bottomRight) {
        return colors(pack(bottomLeft), pack(topLeft), pack(topRight), pack(bottomRight));
    }

    /** Replace all colors with the exact packed ABGR bits. Bit 24 must be zero. */
    public Quad setPackedColor(float packedColor) {
        return uniform(packed(packedColor));
    }

    /** Copy the exact packed ABGR bits to one corner. Bit 24 must be zero. */
    public Quad setPackedColor(int corner, float packedColor) {
        data[checked(corner) * VERTEX_SIZE + 2] = packed(packedColor);
        return this;
    }

    /** Return the original compact ABGR float, including the sign of zero. */
    public float getPackedColor(int corner) {
        return data[checked(corner) * VERTEX_SIZE + 2];
    }

    /** Decode into the caller's writable color and return it. Pass a private output object.
     * LibGDX expands the maximum packed alpha to one. */
    public Color getColor(int corner, Color out) {
        if (out == null) {
            throw new IllegalArgumentException("Output color is required");
        }
        Color.abgr8888ToColor(out, getPackedColor(corner));
        return out;
    }

    /** Return the quantized alpha, expanded with LibGDX floatToIntColor. */
    public float getAlpha(int corner) {
        return (NumberUtils.floatToIntColor(getPackedColor(corner)) >>> 24) / 255f;
    }

    /** Replace all four alphas, preserving each individual RGB value. */
    public Quad setAlpha(float alpha) {
        int bits = alphaBits(alpha);
        return alphas(bits, bits, bits, bits);
    }

    /** Replace just one corner's alpha without changing RGB. */
    public Quad setAlpha(int corner, float alpha) {
        replaceAlpha(checked(corner) * VERTEX_SIZE + 2, alphaBits(alpha));
        return this;
    }

    /** Restore packed white at all corners. */
    public Quad resetColor() {
        return uniform(Color.toFloatBits(1f, 1f, 1f, 1f));
    }

    /** Copy RGBA endpoints onto the logical left and right edges. */
    public Quad setHorizontalGradient(Color left, Color right) {
        float a = pack(left);
        float b = pack(right);
        return colors(a, a, b, b);
    }

    /** Copy RGBA endpoints onto the logical bottom and top edges. */
    public Quad setVerticalGradient(Color bottom, Color top) {
        float a = pack(bottom);
        float b = pack(top);
        return colors(a, b, b, a);
    }

    /** Replace left and right edge alphas only, preserving every RGB channel. */
    public Quad setHorizontalAlphaGradient(float left, float right) {
        int a = alphaBits(left);
        int b = alphaBits(right);
        return alphas(a, a, b, b);
    }

    /** Replace bottom and top edge alphas only, preserving every RGB channel. */
    public Quad setVerticalAlphaGradient(float bottom, float top) {
        int a = alphaBits(bottom);
        int b = alphaBits(top);
        return alphas(a, b, b, a);
    }

    /** Copy twenty floats into caller storage at any valid float offset. Each record contains
     * final X,Y, packed ABGR, local U,V, at the same offsets as LibGDX Batch. Local UVs
     * still require atlas conversion before drawing a subregion with a classic batch. */
    public void copyVertices(float[] destination, int offset) {
        range(destination, offset);
        updatePositions();
        System.arraycopy(data, 0, destination, offset, FLOATS);
    }

    /** Import twenty floats in the format of {@link #copyVertices(float[], int)}.
     * Final XY become local XY under the identity transform with a unit reference box.
     * All values are checked before mutation. The source remains owned by the caller. */
    public Quad setVertices(float[] source, int offset) {
        range(source, offset);
        for (int i = offset; i < offset + FLOATS; i += VERTEX_SIZE) {
            point(source[i], source[i + 1]);
            packed(source[i + 2]);
            uv(source[i + 3], source[i + 4]);
        }
        x = y = originX = originY = rotation = 0f;
        width = height = scaleX = scaleY = 1f;
        System.arraycopy(source, offset, data, 0, FLOATS);
        for (int i = 0, j = FLOATS; i < FLOATS; i += VERTEX_SIZE, j += 2) {
            data[j] = data[i];
            data[j + 1] = data[i + 1];
        }
        dirty = false;
        return this;
    }

    private Quad uniform(float packed) {
        return colors(packed, packed, packed, packed);
    }

    private Quad colors(float bl, float tl, float tr, float br) {
        data[2] = bl;
        data[7] = tl;
        data[12] = tr;
        data[17] = br;
        return this;
    }

    private Quad alphas(int bl, int tl, int tr, int br) {
        replaceAlpha(2, bl);
        replaceAlpha(7, tl);
        replaceAlpha(12, tr);
        replaceAlpha(17, br);
        return this;
    }

    private void replaceAlpha(int index, int bits) {
        int rgb = NumberUtils.floatToRawIntBits(data[index]) & 0x00ffffff;
        data[index] = NumberUtils.intToFloatColor(rgb | bits);
    }

    private static int alphaBits(float alpha) {
        if (!unit(alpha)) {
            throw new IllegalArgumentException("Quad alpha must be in [0,1]");
        }
        return (int) (alpha * 255f) << 24;
    }

    private static float pack(Color value) {
        if (value == null) {
            throw new IllegalArgumentException("Quad color is required");
        }
        return pack(value.r, value.g, value.b, value.a);
    }

    private static float pack(float r, float g, float b, float a) {
        if (!unit(r) || !unit(g) || !unit(b) || !unit(a)) {
            throw new IllegalArgumentException("Quad RGBA channels must be in [0,1]");
        }
        return Color.toFloatBits(r, g, b, a);
    }

    private static float packed(float value) {
        if ((NumberUtils.floatToRawIntBits(value) & 0x01000000) != 0) {
            throw new IllegalArgumentException("Packed ABGR must have bit 24 clear");
        }
        return value;
    }

    private static int checked(int corner) {
        if (corner < BOTTOM_LEFT || corner > BOTTOM_RIGHT) {
            throw new IllegalArgumentException("Quad corner must be in [0,3]: " + corner);
        }
        return corner;
    }

    private static void point(float x, float y) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            throw new IllegalArgumentException("Quad coordinates must be finite");
        }
    }

    private static void size(float width, float height) {
        if (!(width > 0f && height > 0f && Float.isFinite(width) && Float.isFinite(height))) {
            throw new IllegalArgumentException("Quad dimensions must be positive and finite");
        }
    }

    private static boolean unit(float value) {
        return value >= 0f && value <= 1f;
    }

    private static void uv(float u, float v) {
        if (!unit(u) || !unit(v)) {
            throw new IllegalArgumentException("Quad local UVs must be in [0,1]");
        }
    }

    private static void range(float[] values, int offset) {
        if (values == null || offset < 0 || offset > values.length - FLOATS) {
            throw new IllegalArgumentException("Quad requires twenty floats at offset " + offset);
        }
    }
}
