package games.pixscape.runtime.render;

import java.util.Arrays;

/**
 * {@code SUPPORTED_EXPERT} engine-owned frame-local queue containing draw-ready render data.
 * <p>
 * This queue is intentionally a structure-of-arrays. It stores copied render
 * data for the current frame so submit code can render without reading
 * domain-specific source state. {@link games.pixscape.runtime.system.RenderExtractFrameQueueSystem}
 * populates it after draw-list build, sorting, and Spatial composition; the configured
 * submit system consumes it next.
 *
 * <p>The contents are derived data, not persistent authored scene state. Entries and backing
 * arrays may be reset, grown, or replaced across frames and scene/World rebuilds. Expert
 * mutation is phase-sensitive and must preserve the queue's SOA invariants. Callers borrowing
 * the queue from the engine must not dispose it or retain entry assumptions across rebuilds.</p>
 */
public final class FrameRenderQueue {
    /**
     * Published receiver/caster/light data; does not change image ordering.
     */
    public games.pixscape.runtime.render.lighting.LightingFrame lighting;
    public boolean lightingEnabled;
    public static final byte SOURCE_NONE = RenderSourceDomain.SOURCE_NONE;
    public static final byte SOURCE_ECS = RenderSourceDomain.SOURCE_ECS;
    public static final byte SOURCE_TILED = RenderSourceDomain.SOURCE_TILED;
    public static final byte SOURCE_VFX = RenderSourceDomain.SOURCE_VFX;

    private static final int MIN_CAPACITY = 16;

    private int capacity;
    private int growthCount;
    public int size;

    public int[] textureHandle;
    public int[] shader;
    public int[] blend;
    public int[] layerIndex;
    public int[] paramsId;
    public int[] customParamsId;
    public long[] sortKey;

    public float[] x1, y1, x2, y2, x3, y3, x4, y4;
    public float[] u1, u2;
    private float[] v1, v2;
    private float[] sourceBottomY, sourceTopY;
    public float[] colorPacked;
    public byte[] repeatFlags;
    /**
     * Derived light identity; independent of shader and blend selection.
     */
    public byte[] light;
    public byte[] rotated;
    /**
     * Derived VFX instance participation; ordinary images always publish false.
     */
    public boolean[] ignoreAmbientLighting;
    /**
     * Frame-local material admission, written by the original submission path.
     */
    public byte[] ambientMaterial;
    /**
     * Prepared read-only parameter references; submission never looks up source entities.
     */
    public games.pixscape.runtime.component.ShaderParamsComponent[] shaderParameters;

    /**
     * Native tile provenance for the lighting passes. Positions in x1..y4 always describe the drawn region.
     */
    public TileCornerSplit.Piece[] tilePiece;

    /**
     * Draw vertices are ordered bottom-left, top-left, top-right, bottom-right (indices 0..3).
     */
    public float drawX(int i, int corner) {
        switch (corner) {
            case 0:
                return x1[i];
            case 1:
                return x2[i];
            case 2:
                return x3[i];
            case 3:
                return x4[i];
            default:
                throw new IndexOutOfBoundsException();
        }
    }

    public float drawY(int i, int corner) {
        switch (corner) {
            case 0:
                return y1[i];
            case 1:
                return y2[i];
            case 2:
                return y3[i];
            case 3:
                return y4[i];
            default:
                throw new IndexOutOfBoundsException();
        }
    }

    private final VfxColors vfxColors = new VfxColors();
    private final VfxUvs vfxUvs = new VfxUvs();

    // A re-preparation can happen while a previous frame is still borrowed.
    void reserveVfxStorage(int capacity) {
        if (vfxUvs.data == null || vfxUvs.data.length < capacity * VfxUvs.STRIDE) {
            vfxUvs.resize(capacity, vfxUvs.count);
        }
        vfxColors.reserve(capacity, vfxUvs.count);
    }

    /** Snapshot by source slot. Ordinary images and split tile pieces need no VFX storage. */
    public void snapshotVfxUvs(VfxRenderState source) {
        vfxUvs.snapshot(source);
        vfxColors.snapshot(source.colors, source.activeCount, source.getCapacity());
    }

    public boolean hasVfxUvs(int i) {
        return sourceDomain[i] == SOURCE_VFX && sourceSlot[i] >= 0 && sourceSlot[i] < vfxUvs.count;
    }

    public boolean hasVertexColors(int i) {
        return vfxColors.contains(sourceSlot[i]) && hasVfxUvs(i);
    }

    /** C1 follows the command. The remaining corners follow the immutable VFX source slot. */
    public float drawColor(int i, int corner) {
        if (corner < 0 || corner > 3) {
            throw new IndexOutOfBoundsException();
        }
        return corner == 0 || !hasVertexColors(i) ? colorPacked[i] : vfxColors.get(sourceSlot[i], corner);
    }

    public float drawU(int i, int corner) {
        if (corner < 0 || corner > 3) throw new IndexOutOfBoundsException();
        if (hasVfxUvs(i)) {
            return vfxUvs.data[sourceSlot[i] * VfxUvs.STRIDE + corner * 2];
        }
        if (rotated[i] != 0) {
            return corner == 0 || corner == 3 ? u2[i] : u1[i];
        }
        return corner < 2 ? u1[i] : u2[i];
    }

    public float drawV(int i, int corner) {
        if (corner < 0 || corner > 3) throw new IndexOutOfBoundsException();
        if (hasVfxUvs(i)) {
            return vfxUvs.data[sourceSlot[i] * VfxUvs.STRIDE + corner * 2 + 1];
        }
        if (tilePiece[i] != null) {
            return tilePiece[i].v[corner];
        }
        if (rotated[i] != 0) {
            return corner < 2 ? v2[i] : v1[i];
        }
        return corner == 0 || corner == 3 ? v2[i] : v1[i];
    }

    /**
     * Full source atlas bounds for material sampling and clamping. Use drawU and drawV for vertex UVs.
     */
    public float atlasTopV(int i) {
        return v1[i];
    }

    public float atlasBottomV(int i) {
        return v2[i];
    }

    /**
     * Original image basis for interpolating prepared lighting attributes.
     */
    public float sourceY(int i, int corner) {
        if (tilePiece[i] == null) return drawY(i, corner);
        return corner == 0 || corner == 3 ? sourceBottomY[i] : sourceTopY[i];
    }

    public void setTilePiece(int i, TileCornerSplit.Piece piece) {
        sourceBottomY[i] = y1[i];
        sourceTopY[i] = y2[i];
        tilePiece[i] = piece;
        y1[i] = sourceBottomY[i] + piece.y[0];
        y2[i] = sourceBottomY[i] + piece.y[1];
        y3[i] = sourceBottomY[i] + piece.y[2];
        y4[i] = sourceBottomY[i] + piece.y[3];
    }

    public byte[] sourceDomain;
    public int[] sourceSlot;
    public int[] sourceEntity;

    public FrameRenderQueue() {
        this(true);
    }

    public FrameRenderQueue(boolean lightingEnabled) {
        setLightingEnabled(lightingEnabled);
    }

    /**
     * Publication boundary. Off keeps any existing cache but never creates it.
     */
    public void setLightingEnabled(boolean enabled) {
        if (enabled && lighting == null) lighting = new games.pixscape.runtime.render.lighting.LightingFrame();
        lightingEnabled = enabled;
    }

    public FrameRenderQueue(int initialCapacity) {
        this(true);
        setCapacity(initialCapacity);
    }

    private Object publication;

    /** A replay must use the exact publication of its first submission. */
    public void requirePublication(Object token) {
        if (publication != null && publication != token) {
            throw new IllegalStateException("Frame queue belongs to a retired world atlas");
        }
        publication = token;
    }

    public void clear() {
        publication = null;
        vfxUvs.count = 0;
        vfxColors.clear();
        size = 0;
    }

    public void reset() {
        // Scene replacement must release borrowed material parameters, including inactive tail slots.
        if (tilePiece != null) java.util.Arrays.fill(tilePiece, null);
        if (shaderParameters != null) java.util.Arrays.fill(shaderParameters, null);
        clear();
    }

    public int getCapacity() {
        return capacity;
    }

    public int getGrowthCount() {
        return growthCount;
    }

    public void setCapacity(int newCapacity) {
        if (newCapacity <= 0 || newCapacity > (1 << 27)) {
            throw new IllegalArgumentException("Invalid frame capacity " + newCapacity);
        }
        if (lighting != null) {
            lighting.entities.clear();
            lighting.tiles.clear();
            lighting.lights.clear();
            lighting.casters.clear();
            lighting.staticCasterCount = 0;
            lighting.diagnostic = 0;
            lighting.timer = null;
            lighting.casterIndex.rebuild(lighting, 0);
        }
        allocate(newCapacity, false);
        clear();
        growthCount = 0;
    }

    public void ensureCapacity(int required) {
        if (required < 0 || required > (1 << 27)) {
            throw new IllegalArgumentException("Unsafe column growth " + required);
        }
        if (required <= capacity) {
            return;
        }

        int next = Math.max(MIN_CAPACITY, capacity);
        while (next < required) {
            next <<= 1;
        }
        allocate(next, true);
        growthCount++;
    }

    public void addQuad(
            int textureHandle,
            int shader,
            int blend,
            int layerIndex,
            int paramsId,
            int customParamsId,
            long sortKey,
            float x1,
            float y1,
            float x2,
            float y2,
            float x3,
            float y3,
            float x4,
            float y4,
            float u1,
            float v1,
            float u2,
            float v2,
            float colorPacked,
            byte repeatFlags,
            byte sourceDomain,
            int sourceSlot,
            int sourceEntity) {
        ensureCapacity(size + 1);

        int index = size++;
        this.textureHandle[index] = textureHandle;
        this.shader[index] = shader;
        this.blend[index] = blend;
        this.layerIndex[index] = layerIndex;
        this.paramsId[index] = paramsId;
        this.customParamsId[index] = customParamsId;
        this.sortKey[index] = sortKey;

        this.x1[index] = x1;
        this.y1[index] = y1;
        this.x2[index] = x2;
        this.y2[index] = y2;
        this.x3[index] = x3;
        this.y3[index] = y3;
        this.x4[index] = x4;
        this.y4[index] = y4;

        this.u1[index] = u1;
        this.v1[index] = v1;
        this.u2[index] = u2;
        this.v2[index] = v2;

        this.colorPacked[index] = colorPacked;
        this.repeatFlags[index] = RenderRepeatFlags.sanitize(repeatFlags);
        this.sourceDomain[index] = sourceDomain;
        this.sourceSlot[index] = sourceSlot;
        this.sourceEntity[index] = sourceEntity;
        this.light[index] = 0;
        rotated[index] = 0;
        this.ignoreAmbientLighting[index] = false;
        this.ambientMaterial[index] = 0;
        this.shaderParameters[index] = null;
        tilePiece[index] = null;
    }

    /**
     * Internal extraction of a validated run of consecutive VFX slots with one display offset.
     * The frame owns its copies. UVs and vertex colors still use the frame's slot snapshots.
     */
    public void addVfxRange(VfxRenderState source, int first, int count, float dx, float dy) {
        if (first < 0 || count < 0 || first > source.activeCount - count) {
            throw new IndexOutOfBoundsException();
        }
        int base = size;
        if (count > (1 << 27) - base) {
            throw new IllegalArgumentException("Unsafe frame range " + count);
        }
        int end = base + count;
        ensureCapacity(end);

        // Stream one column at a time to avoid competing accesses to many aligned arrays.
        System.arraycopy(source.textureHandle, first, textureHandle, base, count);
        System.arraycopy(source.shader, first, shader, base, count);
        System.arraycopy(source.blend, first, blend, base, count);
        System.arraycopy(source.layerIndex, first, layerIndex, base, count);
        System.arraycopy(source.paramsId, first, paramsId, base, count);
        System.arraycopy(source.customParamsId, first, customParamsId, base, count);
        System.arraycopy(source.sortKey, first, sortKey, base, count);
        System.arraycopy(source.u1, first, u1, base, count);
        System.arraycopy(source.v1, first, v1, base, count);
        System.arraycopy(source.u2, first, u2, base, count);
        System.arraycopy(source.v2, first, v2, base, count);
        System.arraycopy(source.colorPacked, first, colorPacked, base, count);
        System.arraycopy(source.ignoreAmbientLighting, first, ignoreAmbientLighting, base, count);

        translate(source.x1, first, x1, base, count, dx);
        translate(source.y1, first, y1, base, count, dy);
        translate(source.x2, first, x2, base, count, dx);
        translate(source.y2, first, y2, base, count, dy);
        translate(source.x3, first, x3, base, count, dx);
        translate(source.y3, first, y3, base, count, dy);
        translate(source.x4, first, x4, base, count, dx);
        translate(source.y4, first, y4, base, count, dy);

        // A reused entry may previously have held ECS lighting or a split tile.
        Arrays.fill(light, base, end, (byte) 0);
        Arrays.fill(ambientMaterial, base, end, (byte) 0);
        Arrays.fill(shaderParameters, base, end, null);
        Arrays.fill(tilePiece, base, end, null);
        Arrays.fill(sourceDomain, base, end, SOURCE_VFX);
        Arrays.fill(sourceEntity, base, end, -1);
        for (int i = 0; i < count; i++) {
            sourceSlot[base + i] = first + i;
            repeatFlags[base + i] = RenderRepeatFlags.sanitize(source.repeatFlags[first + i]);
        }
        size = end;
    }

    private static void translate(float[] source, int first, float[] target, int base, int count, float offset) {
        for (int i = 0; i < count; i++) {
            target[base + i] = source[first + i] + offset;
        }
    }

    public void swap(int a, int b) {
        if (a == b) {
            return;
        }
        if (a < 0 || b < 0 || a >= size || b >= size) {
            throw new IndexOutOfBoundsException(
                    "FrameRenderQueue swap indices out of bounds: a=" + a
                            + ", b=" + b
                            + ", size=" + size
            );
        }

        swap(textureHandle, a, b);
        swap(shader, a, b);
        swap(blend, a, b);
        swap(layerIndex, a, b);
        swap(paramsId, a, b);
        swap(customParamsId, a, b);
        swap(sortKey, a, b);

        swap(x1, a, b);
        swap(y1, a, b);
        swap(x2, a, b);
        swap(y2, a, b);
        swap(x3, a, b);
        swap(y3, a, b);
        swap(x4, a, b);
        swap(y4, a, b);
        swap(u1, a, b);
        swap(v1, a, b);
        swap(sourceBottomY, a, b);
        swap(sourceTopY, a, b);
        swap(u2, a, b);
        swap(v2, a, b);
        swap(colorPacked, a, b);
        swap(repeatFlags, a, b);
        swap(light, a, b);
        swap(rotated, a, b);
        boolean ignore = ignoreAmbientLighting[a];
        ignoreAmbientLighting[a] = ignoreAmbientLighting[b];
        ignoreAmbientLighting[b] = ignore;
        swap(ambientMaterial, a, b);
        games.pixscape.runtime.component.ShaderParamsComponent parameters = shaderParameters[a];
        shaderParameters[a] = shaderParameters[b];
        shaderParameters[b] = parameters;

        TileCornerSplit.Piece piece = tilePiece[a];
        tilePiece[a] = tilePiece[b];
        tilePiece[b] = piece;
        swap(sourceDomain, a, b);
        swap(sourceSlot, a, b);
        swap(sourceEntity, a, b);
    }

    private void allocate(int newCapacity, boolean copyExisting) {
        if (newCapacity < 0 || newCapacity > (1 << 27)) {
            throw new IllegalArgumentException("Unsafe column size " + newCapacity);
        }
        int[] oldTextureHandle = textureHandle;
        int[] oldShader = shader;
        int[] oldBlend = blend;
        int[] oldLayerIndex = layerIndex;
        int[] oldParamsId = paramsId;
        int[] oldCustomParamsId = customParamsId;
        long[] oldSortKey = sortKey;

        float[] oldX1 = x1;
        float[] oldY1 = y1;
        float[] oldX2 = x2;
        float[] oldY2 = y2;
        float[] oldX3 = x3;
        float[] oldY3 = y3;
        float[] oldX4 = x4;
        float[] oldY4 = y4;
        float[] oldU1 = u1;
        float[] oldV1 = v1;
        float[] oldU2 = u2;
        float[] oldV2 = v2;
        float[] oldColorPacked = colorPacked;
        byte[] oldRepeatFlags = repeatFlags;
        byte[] oldLight = light;
        byte[] oldRotated = rotated;
        boolean[] oldIgnoreAmbientLighting = ignoreAmbientLighting;
        byte[] oldAmbientMaterial = ambientMaterial;
        games.pixscape.runtime.component.ShaderParamsComponent[] oldShaderParameters = shaderParameters;

        byte[] oldSourceDomain = sourceDomain;
        int[] oldSourceSlot = sourceSlot;
        int[] oldSourceEntity = sourceEntity;

        textureHandle = new int[newCapacity];
        shader = new int[newCapacity];
        blend = new int[newCapacity];
        layerIndex = new int[newCapacity];
        paramsId = new int[newCapacity];
        customParamsId = new int[newCapacity];
        sortKey = new long[newCapacity];

        x1 = new float[newCapacity];
        y1 = new float[newCapacity];
        x2 = new float[newCapacity];
        y2 = new float[newCapacity];
        x3 = new float[newCapacity];
        y3 = new float[newCapacity];
        x4 = new float[newCapacity];
        y4 = new float[newCapacity];
        u1 = new float[newCapacity];
        v1 = new float[newCapacity];
        u2 = new float[newCapacity];
        v2 = new float[newCapacity];
        colorPacked = new float[newCapacity];
        repeatFlags = new byte[newCapacity];
        light = new byte[newCapacity];
        rotated = new byte[newCapacity];
        ignoreAmbientLighting = new boolean[newCapacity];
        ambientMaterial = new byte[newCapacity];
        shaderParameters = new games.pixscape.runtime.component.ShaderParamsComponent[newCapacity];

        sourceBottomY = copyExisting && sourceBottomY != null ? java.util.Arrays.copyOf(sourceBottomY, newCapacity) : new float[newCapacity];
        sourceTopY = copyExisting && sourceTopY != null ? java.util.Arrays.copyOf(sourceTopY, newCapacity) : new float[newCapacity];
        tilePiece = copyExisting && tilePiece != null ? java.util.Arrays.copyOf(tilePiece, newCapacity) : new TileCornerSplit.Piece[newCapacity];
        sourceDomain = new byte[newCapacity];
        sourceSlot = new int[newCapacity];
        sourceEntity = new int[newCapacity];

        if (copyExisting && capacity > 0) {
            int count = Math.min(size, capacity);
            copy(oldTextureHandle, textureHandle, count);
            copy(oldShader, shader, count);
            copy(oldBlend, blend, count);
            copy(oldLayerIndex, layerIndex, count);
            copy(oldParamsId, paramsId, count);
            copy(oldCustomParamsId, customParamsId, count);
            copy(oldSortKey, sortKey, count);

            copy(oldX1, x1, count);
            copy(oldY1, y1, count);
            copy(oldX2, x2, count);
            copy(oldY2, y2, count);
            copy(oldX3, x3, count);
            copy(oldY3, y3, count);
            copy(oldX4, x4, count);
            copy(oldY4, y4, count);
            copy(oldU1, u1, count);
            copy(oldV1, v1, count);
            copy(oldU2, u2, count);
            copy(oldV2, v2, count);
            copy(oldColorPacked, colorPacked, count);
            copy(oldRepeatFlags, repeatFlags, count);
            copy(oldLight, light, count);
            copy(oldRotated, rotated, count);
            if (oldIgnoreAmbientLighting != null)
                System.arraycopy(oldIgnoreAmbientLighting, 0, ignoreAmbientLighting, 0, count);
            if (oldAmbientMaterial != null) System.arraycopy(oldAmbientMaterial, 0, ambientMaterial, 0, count);
            if (oldShaderParameters != null) System.arraycopy(oldShaderParameters, 0, shaderParameters, 0, count);

            copy(oldSourceDomain, sourceDomain, count);
            copy(oldSourceSlot, sourceSlot, count);
            copy(oldSourceEntity, sourceEntity, count);
        }

        capacity = newCapacity;
    }

    private static void copy(int[] source, int[] target, int count) {
        if (source != null && count > 0) {
            System.arraycopy(source, 0, target, 0, count);
        }
    }

    private static void copy(long[] source, long[] target, int count) {
        if (source != null && count > 0) {
            System.arraycopy(source, 0, target, 0, count);
        }
    }

    private static void copy(float[] source, float[] target, int count) {
        if (source != null && count > 0) {
            System.arraycopy(source, 0, target, 0, count);
        }
    }

    private static void copy(byte[] source, byte[] target, int count) {
        if (source != null && count > 0) {
            System.arraycopy(source, 0, target, 0, count);
        }
    }

    private static void swap(int[] values, int a, int b) {
        int tmp = values[a];
        values[a] = values[b];
        values[b] = tmp;
    }

    private static void swap(long[] values, int a, int b) {
        long tmp = values[a];
        values[a] = values[b];
        values[b] = tmp;
    }

    private static void swap(float[] values, int a, int b) {
        float tmp = values[a];
        values[a] = values[b];
        values[b] = tmp;
    }

    private static void swap(byte[] values, int a, int b) {
        byte tmp = values[a];
        values[a] = values[b];
        values[b] = tmp;
    }
}
