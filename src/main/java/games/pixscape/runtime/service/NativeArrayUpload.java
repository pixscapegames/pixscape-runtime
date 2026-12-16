package games.pixscape.runtime.service;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.TextureArrayData;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.IntIntMap;
import games.pixscape.runtime.configuration.AtlasFilter;
import games.pixscape.runtime.render.batch.GLCaps;
import games.pixscape.runtime.service.AtlasRegionMetadata.Page;
import games.pixscape.runtime.service.AtlasRuntimeService.TextureArrayBundle;

import java.nio.IntBuffer;

/** Private construction on the GL thread. Only the reusable conversion surface may survive an update. */
final class NativeArrayUpload {
    final String tag;
    final AtlasAssetIndex index;
    private final Storage storage;
    private final IntIntMap layers;
    private final IntBuffer scratch = BufferUtils.newIntBuffer(1);
    private ContextTextureArray array;
    private Pixmap conversion;
    private int layer;

    NativeArrayUpload(String tag, AtlasAssetIndex index) {
        this.tag = tag;
        this.index = index;
        beginStep();
        int n = index.pageCount();
        int width = n == 0 ? 1 : index.page(0).width;
        int height = n == 0 ? 1 : index.page(0).height;
        GLCaps.detect().validateTextureArray(width, height, n + 1);
        storage = new Storage(width, height, n + 1);
        layers = new IntIntMap(n + 1);
        layers.put(TextureRegistry.WHITE_HANDLE, 0);
        for (int i = 0; i < n; i++) {
            Page p = index.page(i);
            if (p.file == null || p.width != width || p.height != height) {
                throw new IllegalStateException("Incompatible world or normal page " + p.source + " in " + tag
                        + ". Expected " + width + "x" + height + ". Repack and re-export the scene in Studio.");
            }
            layers.put(p.handle, p.layer());
        }
    }

    private int read(int state) {
        scratch.clear();
        Gdx.gl30.glGetIntegerv(state, scratch);
        scratch.clear(); // GWT may flip after an absolute put.
        return scratch.get(0);
    }

    float progress() {
        return (float) layer / storage.depth;
    }

    boolean advance(AtlasFilter.Pair filter) {
        if (array != null && array.lost()) {
            // The CPU catalogue and its handles are still owned by this candidate.
            dispose();
            layer = 0;
        }
        beginStep();
        int binding = read(GL30.GL_TEXTURE_BINDING_2D_ARRAY);
        int alignment = read(GL20.GL_UNPACK_ALIGNMENT);
        Page page = layer == 0 ? null : index.page(layer - 1);
        try {
            Gdx.gl30.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
            if (array == null) {
                array = new ContextTextureArray(storage);
                checkGl();
            }
            array.bind();
            upload(page);
            checkGl();
            if (++layer == storage.depth) {
                // Use the current preference even when it changed between upload steps.
                filter.apply(array);
                checkGl();
                return true;
            }
            return false;
        } catch (RuntimeException failure) {
            // TextureArray binds its new name before allocating storage in the constructor.
            if (array == null) {
                int incomplete = read(GL30.GL_TEXTURE_BINDING_2D_ARRAY);
                if (incomplete != 0 && incomplete != binding) {
                    Gdx.gl30.glDeleteTexture(incomplete);
                }
            }
            throw new IllegalStateException("World atlas '" + tag + "', layer " + layer + ", page "
                    + (page == null ? "white" : page.file.path()) + ": " + failure.getMessage(), failure);
        } finally {
            Gdx.gl30.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, alignment);
            Gdx.gl30.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, binding);
        }
    }

    // GL errors persist across callers. A failed editor shader compile, for example,
    // can leave INVALID_VALUE pending before a scene load. Attribute it to the caller.
    private void beginStep() {
        int error;
        while ((error = Gdx.gl30.glGetError()) != GL20.GL_NO_ERROR) {
            String message = "GL error " + error + " before world atlas '" + tag + "', layer " + layer;
            if (error != GL20.GL_INVALID_ENUM && error != GL20.GL_INVALID_VALUE
                    && error != GL20.GL_INVALID_OPERATION && error != GL20.GL_INVALID_FRAMEBUFFER_OPERATION) {
                throw new IllegalStateException(message);
            }
            Gdx.app.error("AtlasService", message);
        }
    }

    private static void checkGl() {
        int error = Gdx.gl30.glGetError();
        if (error != GL20.GL_NO_ERROR) {
            throw new IllegalStateException("Texture array upload failed with GL error " + error);
        }
    }

    private void upload(Page page) {
        Pixmap source = page == null ? new Pixmap(storage.width, storage.height, Pixmap.Format.RGBA8888)
                : PixelTransfer.open(page.file);
        try {
            if (source.getWidth() != storage.width || source.getHeight() != storage.height) {
                throw new IllegalStateException("Expected " + storage.width + "x" + storage.height
                        + ", got " + source.getWidth() + "x" + source.getHeight() + ". Repack and re-export the scene.");
            }
            if (page == null) {
                source.setColor(1f, 1f, 1f, 1f);
                source.fill();
            }
            Pixmap pixels = source;
            if (source.getFormat() != Pixmap.Format.RGBA8888) {
                if (conversion == null) {
                    conversion = new Pixmap(storage.width, storage.height, Pixmap.Format.RGBA8888);
                    conversion.setBlending(Pixmap.Blending.None);
                }
                conversion.drawPixmap(source, 0, 0);
                pixels = conversion;
            }
            Gdx.gl30.glTexSubImage3D(GL30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, layer, storage.width, storage.height,
                    1, GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE, pixels.getPixels());
        } finally {
            PixelTransfer.releaseUpload(source);
        }
    }

    TextureArrayBundle finish() {
        if (layer != storage.depth || array == null) {
            throw new IllegalStateException("Incomplete atlas " + tag);
        }
        TextureArrayBundle result = new TextureArrayBundle(array, layers);
        result.attachNative(index);
        array = null;
        return result;
    }

    void dispose() {
        if (conversion != null) {
            conversion.dispose();
            conversion = null;
        }
        if (array != null) {
            array.dispose();
            array = null;
        }
    }

    /** LibGDX allocates the volume in TextureArray.load. Each layer is supplied by advance(). */
    private static final class Storage implements TextureArrayData {
        private final int width, height, depth;

        Storage(int width, int height, int depth) {
            this.width = width;
            this.height = height;
            this.depth = depth;
        }

        @Override
        public boolean isPrepared() {
            return true;
        }

        @Override
        public void prepare() {
        }

        @Override
        public void consumeTextureArrayData() {
            // No eager layer data or managed reload.
        }

        @Override
        public int getWidth() {
            return width;
        }

        @Override
        public int getHeight() {
            return height;
        }

        @Override
        public int getDepth() {
            return depth;
        }

        @Override
        public boolean isManaged() {
            return false;
        }

        @Override
        public int getInternalFormat() {
            return GL20.GL_RGBA;
        }

        @Override
        public int getGLType() {
            return GL20.GL_UNSIGNED_BYTE;
        }
    }
}
