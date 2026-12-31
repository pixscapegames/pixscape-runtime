package games.pixscape.runtime.render;

import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.utils.LongMap;
import games.pixscape.runtime.spatial.SpatialProjectedFaceCache;
import games.pixscape.runtime.tiled.TileChunk;
import games.pixscape.runtime.tiled.TiledLayerData;

/**
 * Prepared unsigned-key order of published refs for one layer instance, before visibility filtering.
 */
public final class TiledRenderOrder {
    private final TiledLayerData layer;
    private int sourceRevision = Integer.MIN_VALUE;
    private boolean dirty = true;
    private int[] orderedRefs = new int[0];
    private int[] scratch = new int[0];
    private int[] selectedWords = new int[0];
    private final int[] buckets = new int[256];
    private int size;
    private int preparationCount;

    // Start and capacity pairs in admission order, local to this layer across grid rebuilds.
    private final IntArray chunkRanges = new IntArray();
    private int nextRange;
    private TileChunk gridOrigin;

    TiledRenderOrder(TiledLayerData layer) {
        this.layer = layer;
        gridOrigin = layer.getChunk(0, 0);
    }

    boolean belongsTo(TiledLayerData source) {
        return layer == source;
    }

    private int cornerRevision = -1;
    private LongMap<Long> cornerLines = new LongMap<>();

    /**
     * Cold diff of the previous and current projected junctions. Memberships used for sorting
     * are published by the face cache independently of the line used for drawing.
     */
    public void updateCornerGeometry(SpatialProjectedFaceCache faces) {
        int revision = faces == null ? -1 : faces.revision();
        if (cornerRevision == revision) return;
        LongMap<Long> next = new LongMap<>();
        for (int anchor = 0; faces != null && anchor < faces.anchorCount; anchor++) {
            int face = faces.frontCornerFace(anchor);
            if (face < 0) continue;
            int gx = faces.anchorGx[anchor], gy = faces.anchorGy[anchor];
            long cell = ((long) gx << 32) | (gy & 0xffffffffL);
            float top = faces.intercept[face] + faces.faceHeight[face];
            long line = ((long) Float.floatToIntBits(faces.slope[face]) << 32)
                    | (Float.floatToIntBits(top) & 0xffffffffL);
            Long old = cornerLines.remove(cell);
            next.put(cell, line);
            if (old == null || old.longValue() != line) dirtyCorner(gx, gy);
        }
        for (LongMap.Entry<Long> removed : cornerLines)
            dirtyCorner((int) (removed.key >> 32), (int) removed.key);
        cornerLines = next;
        cornerRevision = revision;
    }

    private void dirtyCorner(int gx, int gy) {
        if (!layer.isInside(gx, gy)) return;
        TileChunk chunk = layer.getChunk(gx / layer.chunkSize, gy / layer.chunkSize);
        if (chunk == null || chunk.dirtyState == TileChunk.DirtyState.FULL) return;
        int local = (gy % layer.chunkSize) * chunk.chunkWidth + gx % layer.chunkSize;
        if (!chunk.dirtyLocalIndices.contains(local)) chunk.markLocalDirty(local);
    }

    public void invalidate() {
        dirty = true;
    }

    public boolean isPrepared() {
        return !dirty && sourceRevision == layer.contentStateRevision();
    }

    public boolean beginGrid(TiledRenderState state) {
        // initializeChunks replaces the entire grid. Partial edits keep the same chunks.
        TileChunk origin = layer.getChunk(0, 0);
        if (origin != gridOrigin) {
            release(state);
            gridOrigin = origin;
            return true;
        }
        return false;
    }

    /** Called only when a new chunk first needs storage, before publishing its refs. */
    public int reserveChunk(TiledRenderState state, int count) {
        int index = nextRange;
        if (index == chunkRanges.size) {
            chunkRanges.add(state.registerRefs(count), count);
        } else if (chunkRanges.get(index + 1) < count) {
            int capacity = Math.max(count, chunkRanges.get(index + 1) * 2);
            chunkRanges.set(index, state.registerRefs(capacity));
            chunkRanges.set(index + 1, capacity);
        }
        nextRange += 2;
        return chunkRanges.get(index);
    }

    void release(TiledRenderState state) {
        clearRanks(state);
        for (int i = 0; i < nextRange; i += 2) {
            state.retireChunk(chunkRanges.get(i), chunkRanges.get(i + 1));
        }
        nextRange = 0;
        size = 0;
        dirty = true;
    }

    private void clearRanks(TiledRenderState state) {
        for (int i = 0; i < size; i++) {
            int ref = orderedRefs[i];
            if (state.preparedOrderOwner[ref] == this) state.preparedOrderOwner[ref] = null;
        }
    }

    public void prepare(TiledRenderState state) {
        if (!dirty && sourceRevision == layer.contentStateRevision()) return;
        clearRanks(state);
        int required = 0;
        for (int cy = 0; cy < layer.getChunksY(); cy++) {
            for (int cx = 0; cx < layer.getChunksX(); cx++) {
                TileChunk chunk = layer.getChunk(cx, cy);
                if (chunk != null) required += chunk.getRenderableRefCount();
            }
        }
        if (required > orderedRefs.length) {
            // Bounded by the layer's published refs; keep storage until its owner is removed.
            orderedRefs = new int[required];
            scratch = new int[required];
            selectedWords = new int[(required + 31) >>> 5];
        }
        size = 0;
        // This is exactly the visibility publisher's traversal, including equal-key ties.
        // IntMap iteration order is deliberately not used.
        for (int cy = 0; cy < layer.getChunksY(); cy++) {
            for (int cx = 0; cx < layer.getChunksX(); cx++) {
                TileChunk chunk = layer.getChunk(cx, cy);
                if (chunk == null) continue;
                for (int i = 0; i < chunk.getRenderableRefCount(); i++) {
                    orderedRefs[size++] = chunk.renderRefStartIndex + chunk.renderableLocalIndices.get(i);
                }
            }
        }
        sortRefs(state, orderedRefs, 0, size, scratch, buckets);
        for (int i = 0; i < size; i++) {
            state.preparedOrderRank[orderedRefs[i]] = i;
            state.preparedOrderOwner[orderedRefs[i]] = this;
        }
        sourceRevision = layer.contentStateRevision();
        dirty = false;
        preparationCount++;
    }

    /**
     * O(visible refs + covered rank words), without scanning invisible quads or sorting again.
     */
    public void filterVisible(TiledRenderState state, int[] refs, int start, int count) {
        if (count <= 1) return;
        int firstWord = Integer.MAX_VALUE;
        int lastWord = 0;
        for (int i = start, end = start + count; i < end; i++) {
            int rank = state.preparedOrderRank[refs[i]];
            int word = rank >>> 5;
            selectedWords[word] |= 1 << (rank & 31);
            firstWord = Math.min(firstWord, word);
            lastWord = Math.max(lastWord, word);
        }
        int output = start;
        for (int word = firstWord; word <= lastWord; word++) {
            int bits = selectedWords[word];
            selectedWords[word] = 0;
            while (bits != 0) {
                refs[output++] = orderedRefs[(word << 5) + Integer.numberOfTrailingZeros(bits)];
                bits &= bits - 1;
            }
        }
        if (output != start + count) throw new IllegalStateException("Duplicate or stale visible Tiled refs");
    }

    /**
     * The existing stable, unsigned 64-bit LSD radix comparator, shared by preparation and raw groups.
     */
    public static void sortRefs(TiledRenderState state, int[] refs, int start, int count,
                                int[] scratch, int[] buckets) {
        if (count <= 1) return;
        for (int pass = 0; pass < 8; pass++) {
            int shift = pass * 8;
            for (int i = 0; i < 256; i++) buckets[i] = 0;
            for (int i = 0; i < count; i++) buckets[(int) ((state.sortKey[refs[start + i]] >>> shift) & 255L)]++;
            int sum = 0;
            for (int i = 0; i < 256; i++) {
                int n = buckets[i];
                buckets[i] = sum;
                sum += n;
            }
            for (int i = 0; i < count; i++) {
                int ref = refs[start + i];
                scratch[buckets[(int) ((state.sortKey[ref] >>> shift) & 255L)]++] = ref;
            }
            System.arraycopy(scratch, 0, refs, start, count);
        }
    }

    public int preparationCount() {
        return preparationCount;
    }

    public int refCount() {
        return size;
    }

    /**
     * Primitive array payload only; excludes object/array headers and the shared ref-rank table.
     */
    public long storageBytes() {
        return 4L * (orderedRefs.length + scratch.length + selectedWords.length + buckets.length);
    }
}
