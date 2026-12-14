package games.pixscape.runtime.render;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.utils.NumberUtils;

/** C1 stays in the existing command column. Only the suffix starting at the first gradient needs C2..4. */
final class VfxColors {
    private float[] extra;
    private int first = Integer.MAX_VALUE;

    void clear() {
        first = Integer.MAX_VALUE;
    }

    void grow(int capacity, int count) {
        if (extra != null && extra.length < capacity * 3) {
            float[] next = new float[capacity * 3];
            if (count > first) {
                System.arraycopy(extra, first * 3, next, first * 3, (count - first) * 3);
            }
            extra = next;
        }
    }

    void snapshot(VfxColors source, int count, int capacity) {
        clear();
        if (source.first < count) {
            grow(capacity, 0);
            if (extra == null) {
                extra = new float[capacity * 3];
            }
            first = source.first;
            System.arraycopy(source.extra, first * 3, extra, first * 3, (count - first) * 3);
        }
    }

    boolean contains(int slot) {
        return slot >= first;
    }

    float get(int slot, int corner) {
        return extra[slot * 3 + corner - 1];
    }

    void uniform(int index, float packed) {
        if (index >= first) {
            int offset = index * 3;
            extra[offset] = extra[offset + 1] = extra[offset + 2] = packed;
        }
    }

    float write(int index, int capacity, float[] v, Color uniform, int tint, float opacity, boolean premultiplied) {
        float c1 = v[Batch.C1], c2 = v[Batch.C2], c3 = v[Batch.C3], c4 = v[Batch.C4];
        // Packed zero can also be negative zero (alpha byte 128).
        if (c1 == c2 && c1 == c3 && c1 == c4 && (c1 != 0f || sameZero(c1, c2, c3, c4))) {
            float packed = uniform == null ? modify(c1, tint, opacity, premultiplied)
                    : tint(uniform.r, uniform.g, uniform.b, uniform.a, tint, opacity, premultiplied);
            uniform(index, packed);
            return packed;
        }
        if (first > index) {
            first = index;
            if (extra == null) {
                extra = new float[capacity * 3];
            }
        }
        int base = index * 3;
        extra[base] = modify(c2, tint, opacity, premultiplied);
        extra[base + 1] = modify(c3, tint, opacity, premultiplied);
        extra[base + 2] = modify(c4, tint, opacity, premultiplied);
        return modify(c1, tint, opacity, premultiplied);
    }

    private static boolean sameZero(float a, float b, float c, float d) {
        int bits = NumberUtils.floatToRawIntBits(a);
        return bits == NumberUtils.floatToRawIntBits(b) && bits == NumberUtils.floatToRawIntBits(c)
                && bits == NumberUtils.floatToRawIntBits(d);
    }

    private static float modify(float packed, int tint, float opacity, boolean premultiplied) {
        if (tint == -1 && opacity == 1f) {
            return packed;
        }
        int bits = NumberUtils.floatToIntColor(packed);
        return tint((bits & 255) / 255f, ((bits >>> 8) & 255) / 255f, ((bits >>> 16) & 255) / 255f,
                (bits >>> 24) / 255f, tint, opacity, premultiplied);
    }

    private static float tint(float r, float g, float b, float a, int tint, float opacity, boolean premultiplied) {
        if (tint != -1) {
            r *= (tint >>> 24) / 255f;
            g *= ((tint >>> 16) & 255) / 255f;
            b *= ((tint >>> 8) & 255) / 255f;
            float alpha = (tint & 255) / 255f;
            if (premultiplied) {
                r *= alpha;
                g *= alpha;
                b *= alpha;
            }
            a *= alpha;
        }
        if (premultiplied) {
            r *= opacity;
            g *= opacity;
            b *= opacity;
        }
        return Color.toFloatBits(clamp(r), clamp(g), clamp(b), clamp(a * opacity));
    }

    private static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
