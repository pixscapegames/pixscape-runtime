package games.pixscape.runtime.service;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.NumberUtils;
import games.pixscape.runtime.api.AssetRegionRef;
import games.pixscape.runtime.api.CommonBatch;
import games.pixscape.runtime.api.Quad;
import games.pixscape.runtime.api.RenderAPI;
import games.pixscape.runtime.api.ScreenBatch;
import games.pixscape.runtime.api.WorldBatch;
import games.pixscape.runtime.particle.ParticleEmitter.Particle;
import games.pixscape.runtime.render.BlendMode;
import games.pixscape.runtime.render.RenderRepeatFlags;
import games.pixscape.runtime.render.SortKey64;
import games.pixscape.runtime.render.VfxAdmission;
import games.pixscape.runtime.render.VfxRenderState;
import games.pixscape.runtime.render.batch.TextureArrayMeshBatch;

/** One reusable scope per registration. The two views are deliberately unrelated at runtime. */
abstract class DrawingBatch implements CommonBatch, Disposable {
    final int phase;
    int layer, z;
    private final Quad rectangle = new Quad();
    private final float[] corners = new float[Quad.FLOATS];
    SceneDrawing scene;
    int registration;
    boolean disposed;
    boolean exempt;
    private float r, g, b, a;
    private BlendMode blend;

    DrawingBatch(SceneDrawing scene, int phase, int layer, int z) {
        this.scene = scene;
        this.phase = phase;
        this.layer = layer;
        this.z = z;
    }

    abstract void invoke();

    abstract void forget();

    final void release() {
        disposed = true;
        forget();
        scene = null;
    }

    @Override
    public final void dispose() {
        if (!disposed) {
            scene.check();
            disposed = true;
            scene.remove(this);
        }
    }

    final void check() {
        if (scene == null) {
            throw new IllegalStateException("Closed drawing batch");
        }
        scene.requireActive(this);
    }

    static class World extends DrawingBatch implements WorldBatch {
        private RenderAPI.WorldProducer producer;
        EntityDrawings.Group group;
        RenderAPI.Placement placement;
        int pass, end;

        World(SceneDrawing scene, int layer, int z, RenderAPI.WorldProducer producer) {
            super(scene, SceneDrawing.WORLD, layer, z);
            this.producer = producer;
        }

        @Override
        void invoke() {
            producer.draw(this);
        }

        @Override
        void forget() {
            group = null;
            producer = null;
        }

        @Override
        public void setIgnoreAmbientLighting(boolean ignore) {
            check();
            exempt = ignore;
        }
    }

    static final class Screen extends DrawingBatch implements ScreenBatch {
        private RenderAPI.ScreenProducer producer;

        Screen(SceneDrawing scene, int phase, RenderAPI.ScreenProducer producer) {
            super(scene, phase, 0, 0);
            this.producer = producer;
        }

        @Override
        void invoke() {
            producer.draw(this);
        }

        @Override
        void forget() {
            producer = null;
        }

        @Override
        public int width() {
            check();
            return scene.width();
        }

        @Override
        public int height() {
            check();
            return scene.height();
        }
    }

    @Override
    public final void reset() {
        check();
        r = g = b = a = 1f;
        blend = BlendMode.ALPHA;
        exempt = false;
    }

    @Override
    public final void resetColor() {
        check();
        r = g = b = a = 1f;
    }

    @Override
    public final void setColor(Color color) {
        check();
        if (color == null) {
            throw new IllegalArgumentException("Expected a color");
        }
        setColor(color.r, color.g, color.b, color.a);
    }

    @Override
    public final void setColor(float red, float green, float blue, float alpha) {
        check();
        if (!unit(red) || !unit(green) || !unit(blue) || !unit(alpha)) {
            throw new IllegalArgumentException("Expected normalized RGBA");
        }
        r = red;
        g = green;
        b = blue;
        a = alpha;
    }

    @Override
    public final void setAlpha(float alpha) {
        check();
        if (!unit(alpha)) {
            throw new IllegalArgumentException("Expected normalized alpha");
        }
        a = alpha;
    }

    private static boolean unit(float value) {
        return value >= 0f && value <= 1f;
    }

    @Override
    public final void setBlendMode(BlendMode mode) {
        check();
        if (mode == null) {
            throw new IllegalArgumentException("Expected a blend mode");
        }
        blend = mode;
    }

    private AtlasRegionMetadata resolve(AssetRegionRef image) {
        check();
        return AtlasAssetBinding.resolveFrame(scene.engine().getAtlasRuntimeService(), scene.atlasTag(), image);
    }

    private void requireMapped(int handle) {
        if (!(scene.engine().getMetricsBatch() instanceof TextureArrayMeshBatch)
                || handle == 0 || !((TextureArrayMeshBatch) scene.engine().getMetricsBatch()).hasTextureHandle(handle)) {
            throw new IllegalArgumentException("Image not mapped in the active array");
        }
    }

    @Override
    public final void draw(AssetRegionRef image, float x, float y) {
        AtlasRegionMetadata frame = resolve(image);
        drawBox(frame, x, y, 0, 0, frame.originalWidth, frame.originalHeight, 1, 1, 0);
    }

    @Override
    public final void draw(AssetRegionRef image, float x, float y, float width, float height) {
        drawBox(resolve(image), x, y, 0, 0, width, height, 1, 1, 0);
    }

    @Override
    public final void draw(AssetRegionRef image, float x, float y, float originX, float originY,
                           float width, float height, float scaleX, float scaleY, float rotation) {
        drawBox(resolve(image), x, y, originX, originY, width, height, scaleX, scaleY, rotation);
    }

    private void drawBox(AtlasRegionMetadata frame, float x, float y, float originX, float originY,
                         float width, float height, float scaleX, float scaleY, float rotation) {
        QuadRegionMath.setTrimmedBounds(frame, rectangle.reset(), x, y, width, height);
        rectangle.setOrigin(originX, originY).setScale(scaleX, scaleY).setRotation(rotation);
        capture(frame, rectangle);
    }

    @Override
    public final void draw(AssetRegionRef image, Quad quad) {
        capture(resolve(image), quad);
    }

    private void capture(AtlasRegionMetadata frame, Quad quad) {
        if (quad == null) {
            throw new IllegalArgumentException("Expected a quad");
        }
        int handle = frame.textureHandle();
        requireMapped(handle);
        QuadRegionMath.toAtlas(frame, quad, corners, 0);
        scene.commands().admission.checkDrawingCount(1);
        record(handle, frame.u1(), frame.v1(), frame.u2(), frame.v2());
    }

    @Override
    public final void draw(Particle particle) {
        check();
        AtlasRegionMetadata frame = scene.particles().frame(particle);
        int handle = frame.textureHandle();
        requireMapped(handle);
        float[] vertices = particle.getVertices();
        rectangle.setVertices(vertices, 0);
        scene.commands().admission.checkDrawingCount(1);
        System.arraycopy(vertices, 0, corners, 0, Quad.FLOATS);
        record(handle, frame.u1(), frame.v1(), frame.u2(), frame.v2());
    }

    @Override
    public final void draw(Texture texture, Quad quad) {
        check();
        if (quad == null || texture == null || texture.getTextureObjectHandle() == 0) {
            throw new IllegalArgumentException("Expected a live mapped texture and quad");
        }
        int handle = TextureRegistry.findHandle(texture);
        requireMapped(handle);
        quad.copyVertices(corners, 0);
        scene.commands().admission.checkDrawingCount(1);
        record(handle, 0, 0, 1, 1);
    }

    @Override
    public final void drawQuads(AssetRegionRef image, float[] vertices, int offset, int count) {
        AtlasRegionMetadata frame = resolve(image);
        int handle = frame.textureHandle();
        requireMapped(handle);
        if (vertices == null || offset < 0 || count < 0 || count % Quad.FLOATS != 0
                || offset > vertices.length - count) {
            throw new IllegalArgumentException("Expected complete quads within the supplied range");
        }
        int end = offset + count;
        scene.commands().admission.checkDrawingCount(count / Quad.FLOATS);
        for (int i = offset; i < end; i += Quad.FLOATS) {
            rectangle.setVertices(vertices, i);
        }
        for (int i = offset; i < end; i += Quad.FLOATS) {
            System.arraycopy(vertices, i, corners, 0, Quad.FLOATS);
            QuadRegionMath.mapCorners(frame, corners, 0);
            record(handle, frame.u1(), frame.v1(), frame.u2(), frame.v2());
        }
    }

    private void record(int handle, float left, float top, float right, float bottom) {
        VfxRenderState state = scene.commands();
        if (this instanceof World) {
            World world = (World) this;
            if (world.group != null && blend.passId() != world.pass) {
                throw new IllegalArgumentException("Incompatible blend pass for a world group");
            }
        }
        int shader = scene.shader();
        float[] v = corners;
        if (phase == SceneDrawing.WORLD && !state.admission.visibleDrawing(layer, shader, v)) {
            return;
        }
        if (r != 1f || g != 1f || b != 1f || a != 1f) {
            float factor = blend == BlendMode.PREMULT_ALPHA ? a : 1f;
            for (int i = 2; i < Quad.FLOATS; i += Quad.VERTEX_SIZE) {
                int bits = NumberUtils.floatToRawIntBits(v[i]);
                int color = Math.round((bits & 255) * r * factor)
                        | Math.round((bits >>> 8 & 255) * g * factor) << 8
                        | Math.round((bits >>> 16 & 255) * b * factor) << 16
                        | Math.round((bits >>> 24) * a) << 24;
                v[i] = NumberUtils.intToFloatColor(color);
            }
        }
        long key = SortKey64.packLocalForBlend(shader, blend.id, handle, layer, z, 0);
        int slot = state.addParticleQuad(handle, shader, blend.id, layer, z, 0, 0, key,
                v[0], v[1], v[5], v[6], v[10], v[11], v[15], v[16], left, top, right, bottom,
                v[2], RenderRepeatFlags.NONE, -1, v, null, -1, 1f, VfxAdmission.Priority.AUTOMATIC);
        state.ignoreAmbientLighting[slot] = exempt;
    }
}
