package games.pixscape.runtime.render;

import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.render.batch.performance.RenderStats;

/** Internal admission for an individual VFX domain. The producer owns its slots until extraction. */
public final class VfxAdmission {
    private final Vector2 offset = new Vector2();
    private WorldRenderView view;
    private LayerDisplayOffsetResolver offsets;
    private LayerStateSOA layers;
    private int limit;
    private int particles, rejectedCamera, rejectedLayer, rejectedHandle, overflow;
    // Number of earlier particle slots elided, saturated at the tie range.
    // Complementing this value marks a controlled particle that already passed the view test.
    private short[] skippedBefore;

    VfxAdmission() {
    }

    public void configure(WorldRenderView view, LayerDisplayOffsetResolver offsets, LayerStateSOA layers, int limit) {
        this.view = view;
        this.offsets = offsets;
        this.layers = layers;
        this.limit = Math.min(SortKey64.MAX_TIE + 1, limit);
    }

    void clear() {
        particles = rejectedCamera = rejectedLayer = rejectedHandle = overflow = 0;
    }

    void resize(int capacity, int count) {
        short[] next = new short[capacity];
        if (count > 0) {
            System.arraycopy(skippedBefore, 0, next, 0, count);
        }
        skippedBefore = next;
    }

    void added(int slot) {
        skippedBefore[slot] = (short) Math.min(SortKey64.MAX_TIE + 1, rejectedCamera + rejectedLayer + rejectedHandle + overflow);
    }

    private boolean enabled(int layer) {
        return layers == null || (layer >= 0 && layer < layers.enabled.length && layers.enabled[layer]);
    }

    private boolean overlaps(int layer, int shader, byte repeat, float x1, float y1, float x2, float y2,
                             float x3, float y3, float x4, float y4) {
        if (view == null) {
            return true;
        }
        if (offsets != null) {
            offsets.resolveLayer(layer, offset);
        } else {
            offset.setZero();
        }
        return view.overlapsQuad(x1, y1, x2, y2, x3, y3, x4, y4, offset.x, offset.y, repeat, shader);
    }

    /** Controlled particle writers only. Direct, mutable slots are tested later. */
    public boolean acceptParticle(int handle, int layer, int shader, float x1, float y1, float x2, float y2,
                                  float x3, float y3, float x4, float y4) {
        if (view == null) {
            return true;
        }
        if (handle == 0) {
            rejectedHandle++;
        } else if (!enabled(layer)) {
            rejectedLayer++;
        } else if (!overlaps(layer, shader, RenderRepeatFlags.NONE, x1, y1, x2, y2, x3, y3, x4, y4)) {
            rejectedCamera++;
        } else if (particles >= limit) {
            // Previous valid controlled particles alone already fill the budget.
            overflow++;
        } else {
            return true;
        }
        return false;
    }

    public void collectedParticle(int slot) {
        skippedBefore[slot] = (short) ~skippedBefore[slot];
        particles++;
    }

    /** Only the native particles have immutable geometry at insertion. Walk other slots in
     * submission order, including those above the tie range. Never compact a borrowed index.
     */
    public int append(VfxRenderState state, RenderCompositionList composition, RenderStats stats) {
        stats.vfxRejectedCamera = rejectedCamera;
        stats.vfxRejectedLayer = rejectedLayer;
        stats.vfxRejectedHandle = rejectedHandle;
        stats.vfxOverflow = overflow;
        stats.vfxDirect = state.activeCount - particles;
        // Dense ranks in a small stream would move transparent VFX across same-Z ECS sprites.
        // Keep representable logical positions. Only a stream beyond the 14-bit range needs rebasing.
        boolean rebase = state.activeCount > SortKey64.MAX_TIE + 1
                - rejectedCamera - rejectedLayer - rejectedHandle - overflow;
        int rank = 0;
        for (int i = 0; i < state.activeCount; i++) {
            int layer = state.layerIndex[i];
            int skipped = skippedBefore[i];
            if (state.textureHandle[i] == 0) {
                stats.vfxRejectedHandle++;
            } else if (!enabled(layer)) {
                stats.vfxRejectedLayer++;
            } else if (skipped >= 0 && !overlaps(layer, state.shader[i], state.repeatFlags[i],
                    state.x1[i], state.y1[i], state.x2[i], state.y2[i],
                    state.x3[i], state.y3[i], state.x4[i], state.y4[i])) {
                stats.vfxRejectedCamera++;
            } else if (rank == limit) {
                stats.vfxOverflow++;
            } else {
                if (view != null) {
                    if (rebase) {
                        state.sortKey[i] = SortKey64.withTie(state.sortKey[i], rank);
                    } else if (skipped < 0) {
                        state.sortKey[i] = SortKey64.withTie(state.sortKey[i], i + (~skipped));
                    } else if (skipped != 0 && SortKey64.tie(state.sortKey[i]) == i) {
                        // A direct writer using activeCount follows the elided particle slots.
                        state.sortKey[i] = SortKey64.withTie(state.sortKey[i], i + skipped);
                    }
                }
                composition.add(RenderSourceDomain.SOURCE_VFX, i, state.sortKey[i]);
                rank++;
            }
        }
        stats.vfxAdmitted = rank;
        return rank;
    }
}
