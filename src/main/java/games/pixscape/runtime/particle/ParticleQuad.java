/*******************************************************************************
 * Copyright 2011 See AUTHORS file.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 ******************************************************************************/

package games.pixscape.runtime.particle;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Rectangle;
import games.pixscape.runtime.service.AtlasRegionMetadata;
import games.pixscape.runtime.service.TextureRegistry;

import static com.badlogic.gdx.graphics.g2d.Batch.*;

/**
 * Geometry adapted from LibGDX 1.14.2 Sprite. Keeps the same corner order and math.
 * A native frame and an externally borrowed classic texture are mutually exclusive.
 */
abstract class ParticleQuad {
    private final float[] vertices = new float[20];
    private final Color color = new Color(1, 1, 1, 1);
    private float x, y, width, height, originX, originY, rotation;
    private float scaleX = 1, scaleY = 1;
    private boolean dirty = true;
    private Rectangle bounds;
    private Texture borrowed;
    private AtlasRegionMetadata image;
    int slot;
    private boolean flippedX, flippedY, animatedRegion;

    final AtlasRegionMetadata nativeFrame() {
        return image;
    }

    final void useClassic(Texture texture) {
        image = null;
        borrowed = texture;
    }

    final void classic() {
        if (image != null) {
            useClassic(getTexture());
        }
    }

    /** Borrows a classic page for explicit Batch use. A detached native page cannot be drawn this way. */
    public Texture getTexture() {
        return image == null ? borrowed : borrow(image);
    }

    public void draw(Batch batch) {
        batch.draw(getTexture(), getVertices(), 0, vertices.length);
    }

    public void flip(boolean x, boolean y) {
        flippedX ^= x;
        flippedY ^= y;
        flipCorners(x, y);
    }

    public void setSize(float width, float height) {
        setBounds(x, y, width, height);
    }

    public void setPosition(float x, float y) {
        translate(x - this.x, y - this.y);
    }

    public void setCenter(float x, float y) {
        setBounds(x - width / 2, y - height / 2, width, height);
    }

    public void setColor(Color value) {
        setColor(value.r, value.g, value.b, value.a);
    }

    public void setAlpha(float alpha) {
        setColor(color.r, color.g, color.b, alpha);
    }

    public void setColor(float r, float g, float b, float a) {
        color.set(r, g, b, a);
        vertices[C1] = vertices[C2] = vertices[C3] = vertices[C4] = color.toFloatBits();
    }

    static boolean trimmed(AtlasRegionMetadata m) {
        return m.packedWidth != m.originalWidth || m.packedHeight != m.originalHeight;
    }

    static int width(AtlasRegionMetadata m) {
        return trimmed(m) ? m.originalWidth : (m.rotate ? m.pixelHeight() : m.pixelWidth());
    }

    static int height(AtlasRegionMetadata m) {
        return trimmed(m) ? m.originalHeight : (m.rotate ? m.pixelWidth() : m.pixelHeight());
    }

    final void initialize(AtlasRegionMetadata m) {
        flippedX = flippedY = animatedRegion = false;
        setRotation(0f);
        setScale(1f);
        setColor(1f, 1f, 1f, 1f);
        setSize(width(m), height(m));
        selectFrame(m);
    }

    final void animate(AtlasRegionMetadata m) {
        animatedRegion = true;
        translate((getWidth() - width(m)) * 0.5f, (getHeight() - height(m)) * 0.5f);
        setSize(width(m), height(m));
        selectFrame(m);
    }

    private void selectFrame(AtlasRegionMetadata m) {
        float ox = trimmed(m) ? m.originalWidth * 0.5f : m.pixelWidth() * 0.5f;
        float oy = trimmed(m) ? m.originalHeight * 0.5f : m.pixelHeight() * 0.5f;
        if (trimmed(m) && !animatedRegion) {
            ox -= m.offsetX;
            oy -= m.offsetY;
        }
        setOrigin(ox, oy);
        bind(m);
    }

    // Publication only remaps the image. Even a repack with different offsets
    // must not replace the live particle's customized pivot or dimensions.
    final void bind(AtlasRegionMetadata m) {
        image = m;
        borrowed = null;
        float[] v = getVertices();
        v[Batch.U1] = v[Batch.U2] = m.u1();
        v[Batch.U3] = v[Batch.U4] = m.u2();
        v[Batch.V1] = v[Batch.V4] = m.v2();
        v[Batch.V2] = v[Batch.V3] = m.v1();
        if (m.rotate) {
            rotatePacked();
        }
        flipCorners(flippedX, flippedY);
    }

    public final int renderHandle() {
        return image == null ? TextureRegistry.handleOf(borrowed) : image.textureHandle();
    }

    static Texture borrow(AtlasRegionMetadata m) {
        Texture page = TextureRegistry.getByHandle(m.textureHandle());
        if (page == null) {
            throw new IllegalStateException("Classic particle image is unavailable: " + m.regionName());
        }
        return page;
    }

    private void rotatePacked() {
        float temp = vertices[V1];
        vertices[V1] = vertices[V4];
        vertices[V4] = vertices[V3];
        vertices[V3] = vertices[V2];
        vertices[V2] = temp;

        temp = vertices[U1];
        vertices[U1] = vertices[U4];
        vertices[U4] = vertices[U3];
        vertices[U3] = vertices[U2];
        vertices[U2] = temp;
    }

    final void resetClassicOrientation() {
        flippedX = flippedY = animatedRegion = false;
    }

    final void classicFrame(float[] source) {
        for (int i = U1; i <= U4; i += 5) {
            vertices[i] = source[i];
            vertices[i + 1] = source[i + 1];
        }
        flipCorners(flippedX, flippedY);
    }

    private void flipCorners(boolean x, boolean y) {
        // Flip in local geometry space, including when packing exchanged the UV axes.
        if (x) {
            swapUv(U1, U4);
            swapUv(U2, U3);
        }
        if (y) {
            swapUv(U1, U2);
            swapUv(U4, U3);
        }
    }

    private void swapUv(int a, int b) {
        float u = vertices[a];
        float v = vertices[a + 1];
        vertices[a] = vertices[b];
        vertices[a + 1] = vertices[b + 1];
        vertices[b] = u;
        vertices[b + 1] = v;
    }

    public void setBounds(float x, float y, float width, float height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;

        if (dirty) {
            return;
        }
        if (rotation != 0 || scaleX != 1 || scaleY != 1) {
            dirty = true;
            return;
        }

        float x2 = x + width;
        float y2 = y + height;
        vertices[X1] = x;
        vertices[Y1] = y;

        vertices[X2] = x;
        vertices[Y2] = y2;

        vertices[X3] = x2;
        vertices[Y3] = y2;

        vertices[X4] = x2;
        vertices[Y4] = y;
    }

    public void translate(float xAmount, float yAmount) {
        x += xAmount;
        y += yAmount;

        if (dirty) {
            return;
        }
        if (rotation != 0 || scaleX != 1 || scaleY != 1) {
            dirty = true;
            return;
        }

        vertices[X1] += xAmount;
        vertices[Y1] += yAmount;

        vertices[X2] += xAmount;
        vertices[Y2] += yAmount;

        vertices[X3] += xAmount;
        vertices[Y3] += yAmount;

        vertices[X4] += xAmount;
        vertices[Y4] += yAmount;
    }

    public void setOrigin(float originX, float originY) {
        this.originX = originX;
        this.originY = originY;
        dirty = true;
    }

    public void setRotation(float degrees) {
        this.rotation = degrees;
        dirty = true;
    }

    public float getRotation() {
        return rotation;
    }

    public void setScale(float scaleXY) {
        this.scaleX = scaleXY;
        this.scaleY = scaleXY;
        dirty = true;
    }

    public void setScale(float scaleX, float scaleY) {
        this.scaleX = scaleX;
        this.scaleY = scaleY;
        dirty = true;
    }

    /** Borrowed Batch-layout corners. Read again after transformations, frame changes or publication. */
    public float[] getVertices() {
        if (dirty) {
            dirty = false;

            float localX = -originX;
            float localY = -originY;
            float localX2 = localX + width;
            float localY2 = localY + height;
            float worldOriginX = this.x - localX;
            float worldOriginY = this.y - localY;
            if (scaleX != 1 || scaleY != 1) {
                localX *= scaleX;
                localY *= scaleY;
                localX2 *= scaleX;
                localY2 *= scaleY;
            }
            if (rotation != 0) {
                final float cos = MathUtils.cosDeg(rotation);
                final float sin = MathUtils.sinDeg(rotation);
                final float localXCos = localX * cos;
                final float localXSin = localX * sin;
                final float localYCos = localY * cos;
                final float localYSin = localY * sin;
                final float localX2Cos = localX2 * cos;
                final float localX2Sin = localX2 * sin;
                final float localY2Cos = localY2 * cos;
                final float localY2Sin = localY2 * sin;

                final float x1 = localXCos - localYSin + worldOriginX;
                final float y1 = localYCos + localXSin + worldOriginY;
                vertices[X1] = x1;
                vertices[Y1] = y1;

                final float x2 = localXCos - localY2Sin + worldOriginX;
                final float y2 = localY2Cos + localXSin + worldOriginY;
                vertices[X2] = x2;
                vertices[Y2] = y2;

                final float x3 = localX2Cos - localY2Sin + worldOriginX;
                final float y3 = localY2Cos + localX2Sin + worldOriginY;
                vertices[X3] = x3;
                vertices[Y3] = y3;

                vertices[X4] = x1 + (x3 - x2);
                vertices[Y4] = y3 - (y2 - y1);
            } else {
                final float x1 = localX + worldOriginX;
                final float y1 = localY + worldOriginY;
                final float x2 = localX2 + worldOriginX;
                final float y2 = localY2 + worldOriginY;

                vertices[X1] = x1;
                vertices[Y1] = y1;

                vertices[X2] = x1;
                vertices[Y2] = y2;

                vertices[X3] = x2;
                vertices[Y3] = y2;

                vertices[X4] = x2;
                vertices[Y4] = y1;
            }
        }
        return vertices;
    }

    public Rectangle getBoundingRectangle() {
        final float[] vertices = getVertices();

        float minx = vertices[X1];
        float miny = vertices[Y1];
        float maxx = vertices[X1];
        float maxy = vertices[Y1];

        minx = minx > vertices[X2] ? vertices[X2] : minx;
        minx = minx > vertices[X3] ? vertices[X3] : minx;
        minx = minx > vertices[X4] ? vertices[X4] : minx;

        maxx = maxx < vertices[X2] ? vertices[X2] : maxx;
        maxx = maxx < vertices[X3] ? vertices[X3] : maxx;
        maxx = maxx < vertices[X4] ? vertices[X4] : maxx;

        miny = miny > vertices[Y2] ? vertices[Y2] : miny;
        miny = miny > vertices[Y3] ? vertices[Y3] : miny;
        miny = miny > vertices[Y4] ? vertices[Y4] : miny;

        maxy = maxy < vertices[Y2] ? vertices[Y2] : maxy;
        maxy = maxy < vertices[Y3] ? vertices[Y3] : maxy;
        maxy = maxy < vertices[Y4] ? vertices[Y4] : maxy;

        if (bounds == null) {
            bounds = new Rectangle();
        }
        bounds.x = minx;
        bounds.y = miny;
        bounds.width = maxx - minx;
        bounds.height = maxy - miny;
        return bounds;
    }

    public float getX() {
        return x;
    }

    public float getY() {
        return y;
    }

    public float getWidth() {
        return width;
    }

    public float getHeight() {
        return height;
    }

    public float getOriginX() {
        return originX;
    }

    public float getOriginY() {
        return originY;
    }

    public float getScaleX() {
        return scaleX;
    }

    public float getScaleY() {
        return scaleY;
    }

    public Color getColor() {
        return color;
    }
}
