package games.pixscape.runtime.render;

/**
 * Frame-local primitive staging list for global render composition.
 * Tiled entries address one visible-map group rather than one tiled render ref.
 */
public final class RenderCompositionList {
    private static final int MIN_CAPACITY = 16;

    public byte[] sourceDomain;
    public int[] sourceIndex;
    public long[] sortKey;
    public short[] effectiveLayer;
    public int size;

    public RenderCompositionList() {
    }

    public void setCapacity(int capacity) {
        if (capacity <= 0 || capacity > (1 << 27)) {
            throw new IllegalArgumentException("RenderCompositionList capacity outside supported range");
        }
        sourceDomain = new byte[capacity];
        sourceIndex = new int[capacity];
        sortKey = new long[capacity];
        effectiveLayer = new short[capacity];
        size = 0;
    }

    public void clear() {
        size = 0;
    }

    /** Raw unsigned number, zero extended to 70 bits, no inspection of material fields. */
    public void addRaw(byte domain, int index, long raw) {
        append(domain, index, (short) (raw >>> 61), raw & SortKey64.LOCAL_MAX);
    }

    /** Capture one structured order on the owner thread. The four columns precede size publication. */
    public void capture(byte domain, int index, int layer, long local) {
        if (layer < 0 || layer > 511 || local < 0 || local > SortKey64.LOCAL_MAX) {
            throw new IllegalArgumentException("Invalid order pair");
        }
        append(domain, index, (short) layer, local);
    }

    /** INTERNAL. Composition-only reference to a group with an ordered prefix. */
    public void captureActor(int slot, int layer, int z) {
        capture(RenderSourceDomain.SOURCE_VFX, slot, layer, SortKey64.orderedAnchor(z));
    }

    private void append(byte domain, int index, short upper, long low) {
        ensureCapacity(size + 1);
        sourceDomain[size] = domain;
        sourceIndex[size] = index;
        sortKey[size] = low;
        effectiveLayer[size] = upper;
        size++;
    }

    public void ensureCapacity(int required) {
        if (required < 0 || required > (1 << 27)) {
            throw new IllegalArgumentException("Unsafe column growth " + required);
        }
        if (sourceIndex == null || sourceDomain == null || sortKey == null) {
            throw new IllegalStateException(
                    "RenderCompositionList capacity not initialized. Call setCapacity(...)."
            );
        }
        if (required <= sourceIndex.length) {
            return;
        }

        int next = Math.max(MIN_CAPACITY, sourceIndex.length);
        while (next < required) {
            next <<= 1;
        }

        byte[] oldDomains = sourceDomain;
        int[] oldIndices = sourceIndex;
        short[] oldLayers = effectiveLayer;
        long[] oldKeys = sortKey;
        sourceDomain = new byte[next];
        sourceIndex = new int[next];
        sortKey = new long[next];
        effectiveLayer = new short[next];
        if (size > 0) {
            System.arraycopy(oldDomains, 0, sourceDomain, 0, size);
            System.arraycopy(oldIndices, 0, sourceIndex, 0, size);
            System.arraycopy(oldLayers, 0, effectiveLayer, 0, size);
            System.arraycopy(oldKeys, 0, sortKey, 0, size);
        }
    }
}
