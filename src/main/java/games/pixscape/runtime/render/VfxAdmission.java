package games.pixscape.runtime.render;

import games.pixscape.runtime.service.TextureRegistry;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.render.batch.performance.RenderStats;

/** Internal admission for an individual VFX domain. The producer owns its slots until extraction. */
public final class VfxAdmission {
    private final Vector2 offset = new Vector2();
    private WorldRenderView view;
    private LayerDisplayOffsetResolver offsets;
    private LayerStateSOA layers;
    private int limit = Integer.MAX_VALUE;
    private int particles, rejectedCamera, rejectedLayer, rejectedHandle, overflow;
    // One entry per occupied slot. Negative constants are never logical positions.
    private static final int EXPLICIT = -1;
    private int[] positions;
    private int logical;
    private boolean particleAccepted;

    /** PARTICLE is reserved for an immediate insertion after a successful acceptParticle. */
    public enum Priority {
        AUTOMATIC, EXPLICIT, PARTICLE
    }

    private void advance() {
        if (logical == Integer.MAX_VALUE) {
            throw new IllegalStateException("Logical stream exhausted");
        }
        logical++;
    }

    /** INTERNAL preflight for an atomic array call. The tie limit is evaluated only in append. */
    public void checkDrawingCount(int count) {
        if (count < 0 || count > Integer.MAX_VALUE - logical || particleAccepted) {
            throw new IllegalStateException("Invalid logical drawing range or pending particle");
        }
    }

    /** INTERNAL. Finalized drawings use automatic priority, never particle reservations. */
    public boolean visibleDrawing(int layer, int shader, float[] corners) {
        if (!enabled(layer)) {
            rejectDrawing(true);
            return false;
        }
        if (!overlaps(layer, shader, RenderRepeatFlags.NONE, corners[0], corners[1], corners[5], corners[6],
                corners[10], corners[11], corners[15], corners[16])) {
            rejectDrawing(false);
            return false;
        }
        return true;
    }

    public void rejectDrawing(boolean disabled) {
        advance();
        if (disabled) {
            rejectedLayer++;
        } else {
            rejectedCamera++;
        }
    }

    VfxAdmission() {
    }

    public void configure(WorldRenderView view, LayerDisplayOffsetResolver offsets, LayerStateSOA layers, int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("Negative VFX budget");
        }
        this.view = view;
        this.offsets = offsets;
        this.layers = layers;
        this.limit = limit;
    }

    void clear() {
        logical = 0;
        particleAccepted = false;
        particles = rejectedCamera = rejectedLayer = rejectedHandle = overflow = 0;
    }

    void resize(int capacity, int count) {
        int[] next = new int[capacity];
        if (count > 0) {
            System.arraycopy(positions, 0, next, 0, count);
        }
        positions = next;
    }

    void checkInsertion(Priority mode) {
        if (mode == null || (mode == Priority.PARTICLE) != particleAccepted) {
            throw new IllegalArgumentException("Declare priority and pair particle checks with insertion");
        }
        if (logical == Integer.MAX_VALUE) {
            throw new IllegalStateException("Logical stream exhausted");
        }
    }

    void added(int slot, Priority mode) {
        particleAccepted = false;
        int position = Math.min(logical, SortKey64.MAX_TIE + 1);
        advance();
        if (mode == Priority.PARTICLE) {
            positions[slot] = -2 - position;
            particles++;
        } else if (mode == Priority.AUTOMATIC) {
            positions[slot] = position;
        } else {
            positions[slot] = EXPLICIT;
        }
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
        if (particleAccepted) {
            throw new IllegalStateException("Previous particle was not inserted");
        }
        // Expert extraction without a configured view may collect an unbound sprite.
        // append still validates handles before exposing entries to the sorter.
        if (view == null) {
            particleAccepted = true;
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
            particleAccepted = true;
            return true;
        }
        advance();
        return false;
    }

    /** Only the native particles have immutable geometry at insertion. Walk other slots in
     * submission order, including those above the tie range. Never compact a borrowed index.
     */
    public int append(VfxRenderState state, RenderCompositionList composition, RenderStats stats) {
        return append(state, composition, stats, null, null);
    }

    /** INTERNAL. Stage the free prefix until native composition has captured its stable ties. */
    public int append(VfxRenderState state, RenderCompositionList composition, RenderStats stats,
                      games.pixscape.runtime.service.EntityDrawings drawings, DrawList staging) {
        stats.vfxProposed = logical;
        stats.vfxRejectedCamera = rejectedCamera;
        stats.vfxRejectedLayer = rejectedLayer;
        stats.vfxRejectedHandle = rejectedHandle;
        stats.vfxOverflow = overflow;
        stats.vfxDirect = state.activeCount - particles;
        int rank = 0;
        for (int i = 0; i < state.activeCount; i++) {
            int layer = state.layerIndex[i];
            int position = positions[i];
            if (position >= EXPLICIT) {
                TextureRegistry.checkHandleRange(state.textureHandle[i]);
                long local = state.sortKey[i];

                if (SortKey64.passOfLocal(local) == 3 || local != SortKey64.packLocalForBlend(
                        state.shader[i], state.blend[i], layer, state.z[i], SortKey64.rankOfLocal(local))) {
                    throw new IllegalArgumentException("Invalid VFX local order");
                }
            }
            if (state.textureHandle[i] == 0) {
                stats.vfxRejectedHandle++;
            } else if (!enabled(layer)) {
                stats.vfxRejectedLayer++;
            } else if (position >= EXPLICIT && !overlaps(layer, state.shader[i], state.repeatFlags[i],
                    state.x1[i], state.y1[i], state.x2[i], state.y2[i],
                    state.x3[i], state.y3[i], state.x4[i], state.y4[i])) {
                stats.vfxRejectedCamera++;
            } else if (rank == limit) {
                stats.vfxOverflow++;
            } else {
                if (position != EXPLICIT) {
                    int automatic = position < EXPLICIT ? -2 - position : position;
                    if (automatic > SortKey64.MAX_TIE) {
                        throw new IllegalArgumentException("Logical rank exceeds encoding: " + automatic);
                    }
                    state.sortKey[i] = SortKey64.withTie(state.sortKey[i], automatic);
                }
                if (drawings == null) {
                    composition.captureLocal(RenderSourceDomain.SOURCE_VFX, i, layer, state.sortKey[i]);
                } else if (!drawings.admit(i, composition)) {
                    staging.addVfxSlot(i);
                }
                rank++;
            }
        }
        stats.vfxAdmitted = rank;
        return rank;
    }
}
