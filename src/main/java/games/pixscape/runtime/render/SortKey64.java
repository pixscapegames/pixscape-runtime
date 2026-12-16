package games.pixscape.runtime.render;

/**
 * Transient ordering only. Sources store 49 local bits. Composition prefixes the
 * effective layer once (9 bits). Pass 1 orders rank before shader and blend,
 * passes 0 and 2 order shader and blend before rank. Equal keys retain arrival
 * order across domains, independently of texture handles and atlas packing.
 */
public final class SortKey64 {
    public static final int MAX_ORDER_30 = (1 << 30) - 1;
    public static final int PASS_BITS = 2;
    public static final int SHADER_BITS = 7;
    public static final int BLEND_BITS = 4;
    public static final int LAYER_BITS = 9;
    public static final int Z_BITS = 16;
    public static final int TIE_BITS = 20;
    public static final int MAX_TIE = (1 << TIE_BITS) - 1;
    public static final int MIN_Z = -32768;
    public static final int MAX_Z = 32767;
    private static final int LOCAL_BITS = 49;

    private SortKey64() {
    }

    static long compose(int layer, long local) {
        if (layer < 0 || layer > 511 || local >>> LOCAL_BITS != 0) {
            throw new IllegalArgumentException("Invalid layer or local order");
        }
        return ((long) layer << LOCAL_BITS) | local;
    }

    static long orderedAnchor(int z) {
        return packLocalOrdered(BlendMode.PASS_ORDERED, 0, 0, 0, z, 0);
    }

    private static long prefix(int pass, int shader, int blend, int layer, int z, int rank) {
        if (layer < 0 || layer > 511 || z < MIN_Z || z > MAX_Z || pass < 0 || pass > 3
                || shader < 0 || shader > 127 || blend < 0 || blend > 15 || rank < 0 || rank > MAX_TIE) {
            throw new IllegalArgumentException("Invalid local ordering fields");
        }
        return (((long) z - MIN_Z) << 33) | ((long) pass << 31);
    }

    public static long packLocalOrdered(int pass, int shader, int blend, int layer, int z, int rank) {
        if (pass != BlendMode.PASS_ORDERED) throw new IllegalArgumentException("Only pass 1 uses ordered layout");
        return prefix(pass, shader, blend, layer, z, rank)
                | ((long) rank << 11) | ((long) shader << 4) | blend;
    }

    /** Passes 0 and 2. Code 3 is reserved and representable only in this low-level layout. */
    public static long packLocalMaterialFirst(int pass, int shader, int blend, int layer, int z, int rank) {
        if (pass == BlendMode.PASS_ORDERED) throw new IllegalArgumentException("Pass 1 requires ordered layout");
        return prefix(pass, shader, blend, layer, z, rank)
                | ((long) shader << 24) | ((long) blend << 20) | rank;
    }

    public static long packLocalForBlend(int shader, int blend, int layer, int z, int rank) {
        BlendMode mode = BlendMode.fromId(blend);
        int pass = mode != null ? mode.passId() : BlendMode.PASS_ORDERED;
        return pass == BlendMode.PASS_OPAQUE || pass == BlendMode.PASS_COMMUTATIVE
                ? packLocalMaterialFirst(pass, shader, blend, layer, z, rank)
                : packLocalOrdered(BlendMode.PASS_ORDERED, shader, blend, layer, z, rank);
    }

    /** Split the canonical unsigned Tiled rank across biased Z and the low 14 rank bits. */
    public static long packLocalForBlendOrder30(int shader, int blend, int layer, int order) {
        if (order < 0 || order > MAX_ORDER_30) throw new IllegalArgumentException("Invalid Tiled rank " + order);
        return packLocalForBlend(shader, blend, layer, (order >>> 14) + MIN_Z, order & 16383);
    }

    public static int layerOfComposition(long key) {
        return (int) (key >>> LOCAL_BITS);
    }

    public static int zOfLocal(long local) {
        return (int) (local >>> 33) + MIN_Z;
    }

    static int passOfLocal(long local) {
        return (int) (local >>> 31) & 3;
    }

    private static int rankShift(long key) {
        return passOfLocal(key) == BlendMode.PASS_ORDERED ? 11 : 0;
    }

    public static int rankOfLocal(long local) {
        if (local >>> LOCAL_BITS != 0) throw new IllegalArgumentException("Invalid local order");
        return (int) (local >>> rankShift(local)) & MAX_TIE;
    }

    public static int rankOfComposition(long key) {
        return (int) (key >>> rankShift(key)) & MAX_TIE;
    }

    static long withTie(long local, int rank) {
        if (rank < 0 || rank > MAX_TIE) throw new IllegalArgumentException("Invalid rank " + rank);
        int shift = rankShift(local);
        return (local & ~((long) MAX_TIE << shift)) | ((long) rank << shift);
    }
}
