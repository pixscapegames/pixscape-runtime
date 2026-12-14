package games.pixscape.runtime.render;

import com.badlogic.gdx.graphics.g2d.Batch;

/**
 * Internal VFX column with eight consecutive floats per slot in Batch corner order.
 * Material bounds stay separate. Sorting moves slot IDs, not this payload.
 */
public final class VfxUvs {
    static final int STRIDE = 8;
    float[] data;
    int count;

    void resize(int capacity, int keep) {
        float[] next = new float[capacity * STRIDE];
        if (keep > 0) {
            System.arraycopy(data, 0, next, 0, keep * STRIDE);
        }
        data = next;
    }

    void rectangle(int slot, float left, float top, float right, float bottom) {
        int base = slot * STRIDE;
        data[base] = data[base + 2] = left;
        data[base + 4] = data[base + 6] = right;
        data[base + 1] = data[base + 7] = bottom;
        data[base + 3] = data[base + 5] = top;
    }

    /** Copies values only. The emitter may immediately reuse its borrowed vertices. */
    public void set(int slot, float[] vertices) {
        int base = slot * STRIDE;
        data[base] = vertices[Batch.U1];
        data[base + 1] = vertices[Batch.V1];
        data[base + 2] = vertices[Batch.U2];
        data[base + 3] = vertices[Batch.V2];
        data[base + 4] = vertices[Batch.U3];
        data[base + 5] = vertices[Batch.V3];
        data[base + 6] = vertices[Batch.U4];
        data[base + 7] = vertices[Batch.V4];
    }

    void snapshot(VfxRenderState source) {
        count = source.activeCount;
        if (count == 0) {
            return;
        }
        int length = count * STRIDE;
        if (data == null || data.length < length) {
            resize(source.getCapacity(), 0);
        }
        System.arraycopy(source.uvs.data, 0, data, 0, length);
    }
}
