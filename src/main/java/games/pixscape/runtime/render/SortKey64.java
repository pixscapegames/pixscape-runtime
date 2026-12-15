package games.pixscape.runtime.render;

/**
 * Encodes a 61-bit local order. A global order always includes the effective layer.
 * Keep both primitives when caching an order or detaching it from a mutable source.
 * A local word alone cannot reconstruct a layer. No encoded value is a persistent ID.
 */
public final class SortKey64 {
    public static final int MAX_ORDER_30 = (1 << 30) - 1;

    private SortKey64() {
    }

    // Bits
    public static final int PASS_BITS = 2;   // 0..3
    public static final int SHADER_BITS = 7;   // 0..127
    public static final int BLEND_BITS = 4;   // 0..15
    public static final int LAYER_BITS = 9;   // 0..511

    public static final int TEX_BITS = 12;
    public static final int Z_BITS = 16;  // biased => -32768..+32767
    public static final int TIE_BITS = 20;

    public static final int MAX_TEXTURE_HANDLE = 4095;
    public static final int MAX_TIE = (1 << TIE_BITS) - 1;
    public static final int MIN_Z = -(1 << (Z_BITS - 1));
    public static final int MAX_Z = (1 << (Z_BITS - 1)) - 1;

    static {
        int sum = PASS_BITS + SHADER_BITS + BLEND_BITS + TEX_BITS + LAYER_BITS + Z_BITS + TIE_BITS;
        if (sum != 70) {
            throw new AssertionError("SortKey64 layout must sum to 70 bits, got " + sum);
        }
    }

    // Masks
    private static final long PASS_MASK = (1L << PASS_BITS) - 1L;
    private static final long SHADER_MASK = (1L << SHADER_BITS) - 1L;
    private static final long BLEND_MASK = (1L << BLEND_BITS) - 1L;

    private static final long Z_MASK = (1L << Z_BITS) - 1L;
    private static final long TIE_MASK = (1L << TIE_BITS) - 1L;

    private static final long Z_BIAS = 1L << (Z_BITS - 1);

    // ORDERED: [z|pass|tie|shader|blend|tex]
    private static final int ORD_TEX_SHIFT = 0;
    private static final int ORD_BLEND_SHIFT = ORD_TEX_SHIFT + TEX_BITS;
    private static final int ORD_SHADER_SHIFT = ORD_BLEND_SHIFT + BLEND_BITS;
    private static final int ORD_TIE_SHIFT = ORD_SHADER_SHIFT + SHADER_BITS;
    private static final int ORD_PASS_SHIFT = ORD_TIE_SHIFT + TIE_BITS;
    private static final int ORD_Z_SHIFT = ORD_PASS_SHIFT + PASS_BITS;

    // MATERIAL_FIRST: [z|pass|shader|blend|tex|tie]
    private static final int MAT_TIE_SHIFT = 0;
    private static final int MAT_TEX_SHIFT = MAT_TIE_SHIFT + TIE_BITS;
    private static final int MAT_BLEND_SHIFT = MAT_TEX_SHIFT + TEX_BITS;
    private static final int MAT_SHADER_SHIFT = MAT_BLEND_SHIFT + BLEND_BITS;
    private static final int MAT_PASS_SHIFT = MAT_SHADER_SHIFT + SHADER_BITS;
    private static final int MAT_Z_SHIFT = MAT_PASS_SHIFT + PASS_BITS;

    /** Order-only prefix. No material or texture field is read for an actor. */
    static long orderedAnchor(int z) {
        if (z < MIN_Z || z > MAX_Z) {
            throw new IllegalArgumentException("Invalid actor Z " + z);
        }
        return (((long) z + Z_BIAS) << ORD_Z_SHIFT) | ((long) BlendMode.PASS_ORDERED << ORD_PASS_SHIFT);
    }

    /** Pass 1 only. Rank precedes the complete material. The layer is checked but stored separately. */
    public static long packLocalOrdered(int passId, int shaderIdx, int blendModeId, int textureHandle,
                                   int layer, int z, int tie) {
        checkFields(layer, z, passId, shaderIdx, blendModeId, textureHandle, tie);
        if (passId != BlendMode.PASS_ORDERED) {
            throw new IllegalArgumentException("Only pass 1 uses ordered layout");
        }
        long zb = ((long) z + Z_BIAS) & Z_MASK;
        return (zb << ORD_Z_SHIFT) |
                (((long) passId & PASS_MASK) << ORD_PASS_SHIFT) |
                (((long) tie & TIE_MASK) << ORD_TIE_SHIFT) |
                (((long) shaderIdx & SHADER_MASK) << ORD_SHADER_SHIFT) |
                (((long) blendModeId & BLEND_MASK) << ORD_BLEND_SHIFT) |
                (((long) textureHandle) << ORD_TEX_SHIFT);
    }

    /** Passes 0 and 2. Code 3 is reserved and representable only in this low-level layout. */
    public static long packLocalMaterialFirst(int passId, int shaderIdx, int blendModeId, int textureHandle,
                                         int layer, int z, int tie) {
        checkFields(layer, z, passId, shaderIdx, blendModeId, textureHandle, tie);
        if (passId == BlendMode.PASS_ORDERED) {
            throw new IllegalArgumentException("Pass 1 requires ordered layout");
        }
        long zb = ((long) z + Z_BIAS) & Z_MASK;
        return (zb << MAT_Z_SHIFT) |
                (((long) passId & PASS_MASK) << MAT_PASS_SHIFT) |
                (((long) shaderIdx & SHADER_MASK) << MAT_SHADER_SHIFT) |
                (((long) blendModeId & BLEND_MASK) << MAT_BLEND_SHIFT) |
                (((long) textureHandle) << MAT_TEX_SHIFT) |
                (((long) tie & TIE_MASK) << MAT_TIE_SHIFT);
    }

    /** Validates all fields and returns K. Pass layer separately to RenderCompositionList.capture. */
    public static long packLocalForBlend(int shaderIdx, int blendModeId, int textureHandle,
                                    int layer, int z, int runtimeOrder) {
        int tie = runtimeOrder;

        BlendMode mode = BlendMode.fromId(blendModeId);
        int passId = (mode != null ? mode.passId() : BlendMode.PASS_ORDERED);

        if (passId == BlendMode.PASS_COMMUTATIVE || passId == BlendMode.PASS_OPAQUE) {
            return packLocalMaterialFirst(passId, shaderIdx, blendModeId, textureHandle, layer, z, tie);
        }
        return packLocalOrdered(passId, shaderIdx, blendModeId, textureHandle, layer, z, tie);
    }

    /**
     * Packs one unsigned 30-bit canonical order across ordered biased-Z and tie fields.
     */
    public static long packLocalForBlendOrder30(int shaderIdx, int blendModeId, int textureHandle,
                                           int layer, int order30) {
        if (order30 < 0 || order30 > MAX_ORDER_30) {
            throw new IllegalArgumentException("Canonical tiled order must fit in 30 bits: " + order30);
        }
        int biasedZ = order30 >>> 14;
        int z = (int) (biasedZ - Z_BIAS);
        int tie = order30 & 16383;
        BlendMode mode = BlendMode.fromId(blendModeId);
        int passId = mode != null ? mode.passId() : BlendMode.PASS_ORDERED;
        if (passId == BlendMode.PASS_COMMUTATIVE || passId == BlendMode.PASS_OPAQUE) {
            return packLocalMaterialFirst(passId, shaderIdx, blendModeId, textureHandle, layer, z, tie);
        }
        return packLocalOrdered(passId, shaderIdx, blendModeId, textureHandle, layer, z, tie);
    }

    /** Read the tie of a validated VFX admission. The two layouts share the pass bits. */
    public static int localRank(long key) {
        int shift = unpackPassOrdered(key) == BlendMode.PASS_ORDERED ? ORD_TIE_SHIFT : MAT_TIE_SHIFT;
        return (int) ((key >>> shift) & TIE_MASK);
    }

    /** The caller supplies a representable tie. Preserve all remaining fields. */
    static long withTie(long key, int rank) {
        int shift = unpackPassOrdered(key) == BlendMode.PASS_ORDERED ? ORD_TIE_SHIFT : MAT_TIE_SHIFT;
        check(rank, 0);
        return (key & ~(TIE_MASK << shift)) | ((long) rank << shift);
    }

    // Unpack debug
    public static int unpackZOrdered(long k) {
        long zb = (k >>> ORD_Z_SHIFT) & Z_MASK;
        return (int) (zb - Z_BIAS);
    }

    public static int unpackPassOrdered(long k) {
        return (int) ((k >>> ORD_PASS_SHIFT) & PASS_MASK);
    }

    public static int unpackTieOrdered(long k) {
        return (int) ((k >>> ORD_TIE_SHIFT) & TIE_MASK);
    }

    private static void check(int rank, int handle) {
        if (rank < 0 || rank > MAX_TIE) {
            throw new IllegalArgumentException("Unrepresentable priority " + rank);
        }
        if (handle < 0 || handle > MAX_TEXTURE_HANDLE) {
            throw new IllegalArgumentException("Invalid texture handle " + handle);
        }
    }

    private static void checkFields(int layer, int z, int pass, int shader, int blend, int handle, int rank) {
        check(rank, handle);
        if (layer < 0 || layer > 511 || z < MIN_Z || z > MAX_Z || pass < 0 || pass > 3
                || shader < 0 || shader > 127 || blend < 0 || blend > 15) {
            throw new IllegalArgumentException("Invalid local ordering fields");
        }
    }

    /** Source and published keys are local to the accompanying layer. */
    public static final long LOCAL_MAX = (1L << 61) - 1;

    /** Compares two captured pairs in constant time without consulting live sources. */
    public static int compareGlobal(int layerA, long localA, int layerB, long localB) {
        if (layerA != layerB) {
            return layerA < layerB ? -1 : 1;
        }
        // Local K is nonnegative. Local Tiled slices also permit opaque unsigned words.
        long left = localA ^ Long.MIN_VALUE;
        long right = localB ^ Long.MIN_VALUE;
        return left < right ? -1 : left > right ? 1 : 0;
    }

    static void validateVfx(int layer, int z, int shader, int blend, int handle, long local) {
        checkFields(layer, z, 0, shader, blend, handle, 0);
        if (local < 0 || local > LOCAL_MAX || unpackPassOrdered(local) == 3) {
            throw new IllegalArgumentException("Invalid VFX local key " + local);
        }
    }

    // MaterialId = [shader|blend|tex] (int)
    public static int packMaterialId(int shaderIdx, int blendModeId, int textureHandle) {
        checkFields(0, 0, 0, shaderIdx, blendModeId, textureHandle, 0);
        return ((shaderIdx & (int) SHADER_MASK) << (BLEND_BITS + 12))
                | ((blendModeId & (int) BLEND_MASK) << 12)
                | (textureHandle & MAX_TEXTURE_HANDLE);
    }

    public static int unpackMaterialShaderIdx(int materialId) {
        return (materialId >>> (BLEND_BITS + 12)) & (int) SHADER_MASK;
    }

    public static int unpackMaterialBlendModeId(int materialId) {
        return (materialId >>> 12) & (int) BLEND_MASK;
    }

    public static int unpackMaterialTextureHandle(int materialId) {
        return materialId & MAX_TEXTURE_HANDLE;
    }
}
