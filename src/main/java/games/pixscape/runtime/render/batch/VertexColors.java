package games.pixscape.runtime.render.batch;

import com.badlogic.gdx.utils.NumberUtils;

/** Reusable staging for meshes with four separate normalized color attributes. */
public final class VertexColors {
    private final float[] values = new float[16];

    public VertexColors() {
        set(1f, 1f, 1f, 1f);
    }

    public void set(float r, float g, float b, float a) {
        for (int i = 0; i < 16; i += 4) {
            values[i] = r;
            values[i + 1] = g;
            values[i + 2] = b;
            values[i + 3] = a;
        }
    }

    public void packed(int corner, float color) {
        int bits = NumberUtils.floatToRawIntBits(color);
        int i = corner * 4;
        values[i] = (bits & 255) / 255f;
        values[i + 1] = ((bits >>> 8) & 255) / 255f;
        values[i + 2] = ((bits >>> 16) & 255) / 255f;
        values[i + 3] = (bits >>> 24) / 255f;
    }

    public int write(float[] vertices, int offset, int corner) {
        int i = corner * 4;
        vertices[offset++] = values[i];
        vertices[offset++] = values[i + 1];
        vertices[offset++] = values[i + 2];
        vertices[offset++] = values[i + 3];
        return offset;
    }
}
