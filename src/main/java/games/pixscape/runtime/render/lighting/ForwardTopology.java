package games.pixscape.runtime.render.lighting;

import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;

/**
 * Cold overlay of the physical triangles and the two native color triangles.
 * Each output vertex borrows physical attributes through barycentric weights;
 * color coordinates retain their independent native interpolation.
 */
public final class ForwardTopology {
    private static final float[] UNIT_QUAD = {0, 0, 0, 1, 1, 1, 1, 0};
    public static final ForwardTopology NATIVE = nativeTopology();
    /**
     * Three source corners per native triangle.
     */
    public static final int[] CORNERS = {0, 1, 2, 0, 2, 3};
    /**
     * Source triangle's first float offset, or -1 for ambient-only completion.
     */
    public final int[] source;
    /**
     * Native triangle id, physical weights A/B, and native weights A/B.
     */
    public final float[] weights;
    public final int vertexCount;

    private ForwardTopology(int[] source, float[] weights) {
        this.source = source;
        this.weights = weights;
        vertexCount = source.length;
    }

    private static ForwardTopology nativeTopology() {
        int[] sources = new int[6];
        float[] weights = new float[30];
        for (int i = 0; i < 6; i++) {
            sources[i] = i < 3 ? 0 : 24;
            int o = i * 5;
            weights[o] = i / 3;
            weights[o + 1] = weights[o + 3] = i % 3 == 0 ? 1 : 0;
            weights[o + 2] = weights[o + 4] = i % 3 == 1 ? 1 : 0;
        }
        return new ForwardTopology(sources, weights);
    }

    public static ForwardTopology compile(LightingSurface surface) {
        return compile(surface, UNIT_QUAD);
    }

    /**
     * Cold composition for immutable supports only. Atlas/material/screen values remain dynamic.
     */
    public static void prepareImmutableAttributes(LightingSurface surface) {
        surface.forwardAttributes = surface.forwardTopology.immutableAttributes(surface);
    }

    public float[] immutableAttributes(LightingSurface surface) {
        float[] p = surface.receiverVertices == null ? surface.vertices : surface.receiverVertices, n = surface.curveNormals;
        float[] out = new float[vertexCount * 11];
        for (int k = 0; k < vertexCount; k++) {
            int offset = source[k];
            if (offset < 0) continue;
            int w = k * 5, o = k * 11;
            float a = weights[w + 1], b = weights[w + 2], c = 1 - a - b;
            for (int j = 0; j < 3; j++) {
                out[o + j] = a * p[offset + j] + b * p[offset + 8 + j] + c * p[offset + 16 + j];
                out[o + 3 + j] = a * p[offset + 5 + j] + b * p[offset + 13 + j] + c * p[offset + 21 + j];
                int ns = offset / 8 * 3;
                out[o + 8 + j] = n == null ? 0 : a * n[ns + j] + b * n[ns + 3 + j] + c * n[ns + 6 + j];
            }
            out[o + 6] = a * p[offset + 3] + b * p[offset + 11] + c * p[offset + 19];
            out[o + 7] = a * p[offset + 4] + b * p[offset + 12] + c * p[offset + 20];
        }
        return out;
    }

    /**
     * Runs at support construction/invalidation, never from a submit or camera/light update.
     */
    public static ForwardTopology compile(LightingSurface surface, float[] quad) {
        return compile(surface, quad, null);
    }

    /**
     * Optional normalized image polygon limits both receiver triangles and native color completion.
     */
    public static ForwardTopology compile(LightingSurface surface, float[] quad, double[] region) {
        if (surface.imageQuad && region == null) {
            return NATIVE;
        }
        Workspace workspace = surface.topologyWorkspace().acquire();
        try {
            return compile(surface, quad, region, workspace);
        } finally {
            workspace.release();
        }
    }

    private static ForwardTopology compile(LightingSurface surface, float[] quad, double[] region, Workspace workspace) {
        float[] data = surface.receiverVertices == null ? surface.vertices : surface.receiverVertices;
        double ax = quad[6] - quad[0], ay = quad[7] - quad[1], bx = quad[2] - quad[0], by = quad[3] - quad[1];
        double det = ax * by - ay * bx;
        if (Math.abs(det) < 1e-12) {
            throw new IllegalArgumentException("Forward native quad has a singular image basis");
        }
        double dx = quad[4] - quad[0], dy = quad[5] - quad[1];
        double tx = (dx * by - dy * bx) / det, ty = (ax * dy - ay * dx) / det;
        double[] corners = workspace.corners;
        corners[4] = tx;
        corners[5] = ty;
        IntArray sources = workspace.sources;
        FloatArray weights = workspace.weights;
        sources.clear();
        weights.clear();
        for (int nativeId = 0; nativeId < 2; nativeId++) {
            Polygon nativeTriangle = workspace.nativeTriangle;
            for (int j = 0; j < 3; j++) {
                int at = CORNERS[nativeId * 3 + j] * 2;
                nativeTriangle.xy[j * 2] = corners[at];
                nativeTriangle.xy[j * 2 + 1] = corners[at + 1];
            }
            Fragments remaining = workspace.first;
            Fragments next = workspace.second;
            remaining.size = 0;
            remaining.save(region == null ? nativeTriangle : workspace.intersect(nativeTriangle, region));
            for (int offset = 0; offset < data.length; offset += 24) {
                Polygon physical = workspace.physical;
                double[] p = physical.xy;
                p[0] = data[offset + 3];
                p[1] = data[offset + 4];
                p[2] = data[offset + 11];
                p[3] = data[offset + 12];
                p[4] = data[offset + 19];
                p[5] = data[offset + 20];
                double physicalArea = area(p, 6);
                if (Math.abs(physicalArea) < 1e-12) {
                    continue;
                }
                Polygon clipped = workspace.intersect(physical, nativeTriangle.xy);
                if (region != null) {
                    clipped = workspace.intersect(clipped, region);
                }
                emit(clipped, p, nativeTriangle.xy, offset, nativeId, sources, weights);
                double sign = physicalArea > 0 ? 1 : -1;
                next.size = 0;
                for (int i = 0; i < remaining.size; i++) {
                    workspace.subtract(remaining, i, p, sign, next);
                }
                Fragments previous = remaining;
                remaining = next;
                next = previous;
            }
            // Color coverage includes parts with no physical receiver.
            for (int i = 0; i < remaining.size; i++) {
                emit(remaining.slots.get(i), nativeTriangle.xy, nativeTriangle.xy, -1, nativeId, sources, weights);
            }
        }
        // Only the occupied prefixes escape. Both arrays belong exclusively to this topology.
        return new ForwardTopology(sources.toArray(), weights.toArray());
    }

    private static double area(double[] p, int size) {
        double sum = 0;
        for (int i = 0, j = size - 2; i < size; j = i, i += 2) {
            sum += p[j] * p[i + 1] - p[i] * p[j + 1];
        }
        return sum;
    }

    private static double cross(double ax, double ay, double bx, double by, double x, double y) {
        return (bx - ax) * (y - ay) - (by - ay) * (x - ax);
    }

    /** Size counts coordinates, not vertices. Only the occupied prefix is readable. */
    static final class Polygon {
        double[] xy;
        int size;

        Polygon(int size) {
            xy = new double[size];
            this.size = size;
        }

        void reserve(int required) {
            if (xy.length < required) {
                // Both writers replace the full prefix, so growth needs no copy.
                int capacity = xy.length <= Integer.MAX_VALUE / 2 ? xy.length * 2 : required;
                xy = new double[Math.max(required, capacity)];
            }
        }
    }

    /** One generation owns all its slots. No slot is borrowed from the other generation or clip. */
    static final class Fragments {
        final Array<Polygon> slots = new Array<>();
        int size;

        // The last read of this fragment is complete. Exchange ownership with a spare slot.
        void take(Fragments previous, int index) {
            if (size == slots.size) {
                slots.add(new Polygon(0));
            }
            Polygon retained = previous.slots.get(index);
            previous.slots.set(index, slots.get(size));
            slots.set(size++, retained);
        }

        void save(Polygon p) {
            if (size == slots.size) {
                slots.add(new Polygon(p.size));
            }
            Polygon slot = slots.get(size++);
            slot.reserve(p.size);
            System.arraycopy(p.xy, 0, slot.xy, 0, p.size);
            slot.size = p.size;
        }
    }

    /** Shared by a layer's receivers and their pieces. A busy workspace never lends live buffers. */
    static final class Workspace {
        private boolean busy;
        private final Polygon a = new Polygon(0);
        private final Polygon b = new Polygon(0);
        private final Polygon empty = new Polygon(0);
        private final Fragments first = new Fragments();
        private final Fragments second = new Fragments();
        private final double[] corners = {0, 0, 0, 1, 0, 0, 1, 0};
        private final Polygon nativeTriangle = new Polygon(6);
        private final Polygon physical = new Polygon(6);
        private final IntArray sources = new IntArray();
        private final FloatArray weights = new FloatArray();

        synchronized Workspace acquire() {
            Workspace selected = busy ? new Workspace() : this;
            selected.busy = true;
            return selected;
        }

        synchronized void release() {
            busy = false;
        }

        /** Borrowed until the next clip. A uniform classification never writes to the input. */
        Polygon clip(Polygon input, double ax, double ay, double bx, double by, double sign) {
            int length = input.size;
            if (length == 0) {
                return input;
            }
            double[] p = input.xy;
            boolean firstInside = sign * cross(ax, ay, bx, by, p[0], p[1]) >= 0;
            int cursor = 2;
            while (cursor < length) {
                boolean inside = sign * cross(ax, ay, bx, by, p[cursor], p[cursor + 1]) >= 0;
                if (inside != firstInside) {
                    break;
                }
                cursor += 2;
            }
            if (cursor == length) {
                return firstInside ? input : empty;
            }

            Polygon result = input == a ? b : a;
            // Each edge emits at most one intersection and one endpoint.
            if (length > Integer.MAX_VALUE / 2) {
                throw new IllegalArgumentException("Forward clipping coordinate count overflow");
            }
            result.reserve(length * 2);
            double[] out = result.xy;
            int size = 0;
            for (int i = 0, j = length - 2; i < length; j = i, i += 2) {
                double from = sign * cross(ax, ay, bx, by, p[j], p[j + 1]);
                double to = sign * cross(ax, ay, bx, by, p[i], p[i + 1]);
                boolean inA = from >= 0, inB = to >= 0;
                if (inA != inB) {
                    double t = from / (from - to);
                    out[size++] = p[j] + t * (p[i] - p[j]);
                    out[size++] = p[j + 1] + t * (p[i + 1] - p[j + 1]);
                }
                if (inB) {
                    out[size++] = p[i];
                    out[size++] = p[i + 1];
                }
            }
            result.size = size;
            return result;
        }

        Polygon intersect(Polygon p, double[] boundary) {
            double sign = area(boundary, boundary.length) > 0 ? 1 : -1;
            for (int i = 0, j = boundary.length - 2; i < boundary.length && p.size >= 6; j = i, i += 2) {
                p = clip(p, boundary[j], boundary[j + 1], boundary[i], boundary[i + 1], sign);
            }
            return p;
        }

        // For strict classifications the two complementary clips are known together.
        // On contact, mixed sides or NaN, run both original predicates independently.
        private static int strictSide(Polygon polygon, double ax, double ay, double bx, double by, double sign) {
            double[] p = polygon.xy;
            double first = sign * cross(ax, ay, bx, by, p[0], p[1]);
            if (first > 0) {
                for (int i = 2; i < polygon.size; i += 2) {
                    if (!(sign * cross(ax, ay, bx, by, p[i], p[i + 1]) > 0)) {
                        return 0;
                    }
                }
                return 1;
            }
            if (first < 0) {
                for (int i = 2; i < polygon.size; i += 2) {
                    if (!(sign * cross(ax, ay, bx, by, p[i], p[i + 1]) < 0)) {
                        return 0;
                    }
                }
                return -1;
            }
            return 0;
        }

        void subtract(Fragments input, int index, double[] boundary, double sign, Fragments out) {
            Polygon original = input.slots.get(index);
            Polygon p = original;
            for (int i = 0, j = boundary.length - 2; i < boundary.length && p.size >= 6; j = i, i += 2) {
                int side = strictSide(p, boundary[j], boundary[j + 1], boundary[i], boundary[i + 1], sign);
                if (side > 0) {
                    continue;
                }
                if (side < 0) {
                    if (Math.abs(area(p.xy, p.size)) > 1e-12) {
                        if (p == original) {
                            out.take(input, index);
                        } else {
                            out.save(p);
                        }
                    }
                    break;
                }
                Polygon outside = clip(p, boundary[j], boundary[j + 1], boundary[i], boundary[i + 1], -sign);
                if (outside.size >= 6 && Math.abs(area(outside.xy, outside.size)) > 1e-12) {
                    // The next clip may overwrite this result even if the previous one returned p.
                    out.save(outside);
                }
                p = clip(p, boundary[j], boundary[j + 1], boundary[i], boundary[i + 1], sign);
            }
        }
    }

    private static void emit(Polygon polygon, double[] physical, double[] nativeTriangle, int offset,
                             int nativeId, IntArray sources, FloatArray weights) {
        double[] p = polygon.xy;
        for (int i = 2; i + 3 < polygon.size; i += 2) {
            // Preserve the closing edge first and the exact sum order of area().
            double sum = 0;
            sum += p[i + 2] * p[1] - p[0] * p[i + 3];
            sum += p[0] * p[i + 1] - p[i] * p[1];
            sum += p[i] * p[i + 3] - p[i + 2] * p[i + 1];
            if (Math.abs(sum) < 1e-12) {
                continue;
            }
            for (int j = 0; j < 3; j++) {
                int at = j == 0 ? 0 : i + (j - 1) * 2;
                sources.add(offset);
                weights.add(nativeId);
                barycentric(p[at], p[at + 1], physical, weights);
                barycentric(p[at], p[at + 1], nativeTriangle, weights);
            }
        }
    }

    private static void barycentric(double x, double y, double[] p, FloatArray out) {
        double d = (p[3] - p[5]) * (p[0] - p[4]) + (p[4] - p[2]) * (p[1] - p[5]);
        out.add((float) (((p[3] - p[5]) * (x - p[4]) + (p[4] - p[2]) * (y - p[5])) / d));
        out.add((float) (((p[5] - p[1]) * (x - p[4]) + (p[0] - p[4]) * (y - p[5])) / d));
    }
}
