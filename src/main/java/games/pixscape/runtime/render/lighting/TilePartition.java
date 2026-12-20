package games.pixscape.runtime.render.lighting;

import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.FloatArray;

/** Scratch storage for one receiver. Never published as part of a LightingSurface. */
final class TilePartition {
    private boolean busy;
    // Visible masks outlive both subtraction generations. Edge cuts use their own pair.
    final Fragments visible = new Fragments();
    private final Fragments initial = new Fragments();
    private final Fragments alternate = new Fragments();
    Fragments current = initial;
    private final FloatArray first = new FloatArray(0);
    private final FloatArray second = new FloatArray(0);

    /** Slots own their arrays permanently. Only the logical prefix is live. */
    static final class Fragments {
        private final Array<FloatArray> slots = new Array<>();
        int size;

        FloatArray get(int index) {
            return slots.get(index);
        }

        FloatArray pending() {
            if (size == slots.size) {
                slots.add(new FloatArray(0));
            }
            return slots.get(size);
        }

        void add(float[] data, int length) {
            FloatArray slot = pending();
            reserve(slot, length);
            System.arraycopy(data, 0, slot.items, 0, length);
            slot.size = length;
            size++;
        }

        void append(Fragments source) {
            for (int i = 0; i < source.size; i++) {
                FloatArray polygon = source.get(i);
                add(polygon.items, polygon.size);
            }
        }

        void writeFans(float[] destination, int at) {
            for (int i = 0; i < size; i++) {
                FloatArray polygon = get(i);
                at = writeFan(polygon.items, polygon.size, destination, at);
            }
        }

        int fanSize(int length) {
            for (int i = 0; i < size; i++) {
                length = addFanSize(length, get(i).size);
            }
            return length;
        }
    }

    private static void reserve(FloatArray slot, int length) {
        if (slot.items.length < length) {
            slot.items = new float[length];
        }
    }

    synchronized TilePartition acquire() {
        TilePartition selected = busy ? new TilePartition() : this;
        selected.busy = true;
        return selected;
    }

    synchronized void release() {
        visible.size = 0;
        initial.size = 0;
        alternate.size = 0;
        busy = false;
    }

    private static int checked(long length) {
        if (length > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Tile partition exceeds array capacity");
        }
        return (int) length;
    }

    /**
     * Completes a local image with unlit coverage; overlapping UV triangles are ambiguous.
     */
    float[] completeLocal(float[] vertices) {
        visible.size = 0;
        float area = 0;
        for (int i = 0; i < vertices.length; i += 24) {
            FloatArray triangle = visible.pending();
            reserve(triangle, 24);
            System.arraycopy(vertices, i, triangle.items, 0, 24);
            triangle.size = 24;
            float a = uvArea(triangle.items, triangle.size);
            if (a < .000001f) {
                throw new IllegalArgumentException("Local surface has a degenerate UV triangle");
            }
            area += a;
            visible.size++;
        }
        Fragments missing = missing();
        for (int i = 0; i < missing.size; i++) {
            FloatArray polygon = missing.get(i);
            area += uvArea(polygon.items, polygon.size);
        }
        if (Math.abs(area - 1) > .0001f) {
            throw new IllegalArgumentException("Local surface UV triangles overlap");
        }
        float[] complete = new float[missing.fanSize(vertices.length)];
        System.arraycopy(vertices, 0, complete, 0, vertices.length);
        missing.writeFans(complete, vertices.length);
        return complete;
    }

    Fragments missing() {
        current = initial;
        current.size = 0;
        FloatArray full = current.pending();
        reserve(full, 32);
        java.util.Arrays.fill(full.items, 0, 32, 0f);
        full.items[12] = full.items[19] = full.items[20] = full.items[27] = 1;
        full.size = 32;
        current.size = 1;
        for (int i = 0; i < visible.size; i++) {
            FloatArray mask = visible.get(i);
            subtract(mask.items, mask.size);
        }
        return current;
    }

    static float uvArea(float[] polygon, int length) {
        float area = 0;
        int n = length / 8;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            area += polygon[i * 8 + 3] * polygon[j * 8 + 4] - polygon[j * 8 + 3] * polygon[i * 8 + 4];
        }
        return Math.abs(area) * .5f;
    }

    static int addFanSize(int at, int length) {
        return checked(at + Math.max(0, length / 8 - 2) * 24L);
    }

    // Rounded trimming still needs a standalone array.
    static float[] triangulate(float[] polygon) {
        float[] triangles = new float[addFanSize(0, polygon.length)];
        writeFan(polygon, polygon.length, triangles, 0);
        return triangles;
    }

    static int writeFan(float[] p, int length, float[] out, int at) {
        for (int i = 1; i < length / 8 - 1; i++) {
            System.arraycopy(p, 0, out, at, 8);
            System.arraycopy(p, i * 8, out, at + 8, 16);
            at += 24;
        }
        return at;
    }

    // ReceiverFace stores a compact independent array while the scratch cuts continue.
    float[] clipImage(float[] p) {
        cut(p, p.length, 1, 0, -0f, true, first);
        cut(first.items, first.size, 1, 0, -1, false, second);
        cut(second.items, second.size, 0, 1, -0f, true, first);
        cut(first.items, first.size, 0, 1, -1, false, second);
        return second.toArray();
    }

    static void cut(float[] p, int length, float a, float b, float c, boolean positive, FloatArray out) {
        int n = length / 8;
        if (n < 3) {
            out.size = 0;
            return;
        }
        reserve(out, checked(16L * n));
        float[] temp = out.items;
        int at = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + n - 1) % n;
            float d0 = a * p[j * 8 + 3] + b * p[j * 8 + 4] + c, d1 = a * p[i * 8 + 3] + b * p[i * 8 + 4] + c;
            if (!positive) {
                d0 = -d0;
                d1 = -d1;
            }
            boolean in0 = d0 >= -.000001f, in1 = d1 >= -.000001f;
            if (in0 != in1) {
                float t = d0 / (d0 - d1);
                for (int k = 0; k < 8; k++) {
                    temp[at++] = p[j * 8 + k] + t * (p[i * 8 + k] - p[j * 8 + k]);
                }
            }
            if (in1) {
                System.arraycopy(p, i * 8, temp, at, 8);
                at += 8;
            }
        }
        out.size = at;
    }

    void start(float[] subject) {
        current = initial;
        current.size = 0;
        current.add(subject, subject.length);
    }

    void subtract(float[] mask, int length) {
        Fragments next = current == initial ? alternate : initial;
        next.size = 0;
        int n = length / 8;
        float area = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            area += mask[i * 8 + 3] * mask[j * 8 + 4] - mask[j * 8 + 3] * mask[i * 8 + 4];
        }
        float sign = area >= 0 ? 1 : -1;
        boolean degenerate = length < 24 || Math.abs(area) * .5f < .000001f;
        for (int i = 0; i < current.size; i++) {
            FloatArray subject = current.get(i);
            if (subject.size < 24 || uvArea(subject.items, subject.size) < .000001f) {
                continue;
            }
            if (degenerate) {
                next.add(subject.items, subject.size);
            } else {
                subtractEdges(subject, mask, n, sign, next);
            }
        }
        current = next;
    }

    private void subtractEdges(FloatArray remaining, float[] mask, int n, float sign, Fragments next) {
        for (int i = 0; i < n && remaining.size >= 24 && uvArea(remaining.items, remaining.size) > .000001f; i++) {
            int j = (i + 1) % n;
            float dx = mask[j * 8 + 3] - mask[i * 8 + 3], dy = mask[j * 8 + 4] - mask[i * 8 + 4];
            float a = -dy * sign, b = dx * sign, c = (dy * mask[i * 8 + 3] - dx * mask[i * 8 + 4]) * sign;
            if (Math.abs(a) + Math.abs(b) < .000001f) {
                continue;
            }
            // The epsilon bands overlap. Neither half-plane is the complement of the other.
            FloatArray outside = next.pending();
            cut(remaining.items, remaining.size, a, b, c, false, outside);
            if (outside.size >= 24 && uvArea(outside.items, outside.size) > .000001f) {
                next.size++;
            }
            FloatArray inside = remaining == first ? second : first;
            cut(remaining.items, remaining.size, a, b, c, true, inside);
            remaining = inside;
        }
    }
}
