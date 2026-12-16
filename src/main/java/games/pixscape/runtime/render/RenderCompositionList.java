package games.pixscape.runtime.render;

/**
 * Frame-local primitive staging list for global render composition.
 * Tiled entries address one visible-map group rather than one tiled render ref.
 */
public final class RenderCompositionList {
    private static final int MIN_CAPACITY = 16;

    public byte[] sourceDomain;
    public int[] sourceIndex;
    public long[] compositionKey;
    public int size;

    public RenderCompositionList() {
    }

    public void setCapacity(int capacity) {
        if (capacity <= 0 || capacity > (1 << 27)) {
            throw new IllegalArgumentException("RenderCompositionList capacity outside supported range");
        }
        sourceDomain = new byte[capacity];
        sourceIndex = new int[capacity];
        compositionKey = new long[capacity];
        size = 0;
    }

    public void clear() {
        size = 0;
    }

    /** Capture a validated source order, prefixing the effective layer exactly once. */
    public void captureLocal(byte domain, int index, int layer, long local) {
        long key = SortKey64.compose(layer, local);
        ensureCapacity(size + 1);
        sourceDomain[size] = domain;
        sourceIndex[size] = index;
        compositionKey[size] = key;
        size++;
    }

    /** INTERNAL. Composition-only reference to a group with an ordered prefix. */
    public void captureActor(int slot, int layer, int z) {
        captureLocal(RenderSourceDomain.SOURCE_VFX, slot, layer, SortKey64.orderedAnchor(z));
    }

    public void ensureCapacity(int required) {
        if (required < 0 || required > (1 << 27)) {
            throw new IllegalArgumentException("Unsafe column growth " + required);
        }
        if (sourceIndex == null || sourceDomain == null || compositionKey == null) {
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
        long[] oldKeys = compositionKey;
        sourceDomain = new byte[next];
        sourceIndex = new int[next];
        compositionKey = new long[next];
        if (size > 0) {
            System.arraycopy(oldDomains, 0, sourceDomain, 0, size);
            System.arraycopy(oldIndices, 0, sourceIndex, 0, size);
            System.arraycopy(oldKeys, 0, compositionKey, 0, size);
        }
    }
}
