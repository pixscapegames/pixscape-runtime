package games.pixscape.runtime.service;

import games.pixscape.runtime.api.Quad;

/** CPU bridge between validated local quads and one immutable TA2 frame. No page lookup. */
final class QuadRegionMath {
    private QuadRegionMath() {
    }

    /** Explicit geometry already describes content. Only the exported UVs change. */
    static void toAtlas(AtlasRegionMetadata frame, Quad quad, float[] out, int offset) {
        quad.copyVertices(out, offset);
        mapCorners(frame, out, offset);
    }

    static void mapCorners(AtlasRegionMetadata frame, float[] out, int offset) {
        checkFrame(frame);
        for (int i = offset + 3; i < offset + Quad.FLOATS; i += Quad.VERTEX_SIZE) {
            float u = out[i];
            float v = out[i + 1];
            // ParticleQuad.bind: 3012 after packing, i.e. (v, 1-u) in page axes.
            out[i] = interpolate(frame.u1(), frame.u2(), frame.rotate ? v : u);
            out[i + 1] = frame.rotate
                    ? interpolate(frame.v2(), frame.v1(), u)
                    : interpolate(frame.v1(), frame.v2(), v);
        }
    }

    /** Import final XY and packed colors, undoing packing only. The source remains untouched. */
    static void fromAtlas(AtlasRegionMetadata frame, float[] source, int offset, Quad out, float[] scratch) {
        checkFrame(frame);
        if (source == null || offset < 0 || offset > source.length - Quad.FLOATS
                || scratch == null || scratch == source || scratch.length < Quad.FLOATS) {
            throw new IllegalArgumentException("Expected a complete frame and separate twenty-float scratch");
        }
        System.arraycopy(source, offset, scratch, 0, Quad.FLOATS);
        for (int i = 3; i < Quad.FLOATS; i += Quad.VERTEX_SIZE) {
            float a = inverse(frame.u1(), frame.u2(), scratch[i]);
            float b = frame.rotate
                    ? inverse(frame.v2(), frame.v1(), scratch[i + 1])
                    : inverse(frame.v1(), frame.v2(), scratch[i + 1]);
            scratch[i] = frame.rotate ? b : a;
            scratch[i + 1] = frame.rotate ? a : b;
        }
        out.setVertices(scratch, 0);
    }

    private static float interpolate(float start, float end, float t) {
        if (t == 0f || t == 1f) {
            return t == 0f ? start : end;
        }
        return (float) (start + ((double) end - start) * t);
    }

    private static float inverse(float start, float end, float value) {
        if (value == start || value == end) {
            return value == start ? 0f : 1f;
        }
        double t = ((double) value - start) / ((double) end - start);
        if (!(t > 0 && t < 1)) {
            throw new IllegalArgumentException("Physical UV outside atlas frame");
        }
        return (float) t;
    }

    private static void checkFrame(AtlasRegionMetadata frame) {
        if (frame == null || (frame.degrees != 0 && !(frame.rotate && frame.degrees == 90))
                || !Float.isFinite(frame.u1()) || !Float.isFinite(frame.v1())
                || !Float.isFinite(frame.u2()) || !Float.isFinite(frame.v2())
                || frame.u1() == frame.u2() || frame.v1() == frame.v2()) {
            throw new IllegalArgumentException("Expected a non-degenerate atlas frame with supported packing");
        }
    }

    /** Simple rectangle overload: keep the original logical box and its pivot, inset content once. */
    static void setTrimmedBounds(AtlasRegionMetadata frame, Quad out, float x, float y, float width, float height) {
        checkFrame(frame);
        if (frame.originalWidth <= 0 || frame.originalHeight <= 0
                || frame.pixelWidth() <= 0 || frame.pixelHeight() <= 0) {
            throw new IllegalArgumentException("Expected positive atlas dimensions");
        }
        double sx = (double) width / frame.originalWidth;
        double sy = (double) height / frame.originalHeight;
        // The catalogue has already reflected offsets for flipped frames.
        float left = (float) (frame.offsetX * sx);
        float bottom = (float) (frame.offsetY * sy);
        float right = (float) (((double) frame.offsetX + (frame.rotate ? frame.pixelHeight() : frame.pixelWidth())) * sx);
        float top = (float) (((double) frame.offsetY + (frame.rotate ? frame.pixelWidth() : frame.pixelHeight())) * sy);
        if (!Float.isFinite(left) || !Float.isFinite(bottom) || !Float.isFinite(right) || !Float.isFinite(top)) {
            throw new IllegalArgumentException("Invalid trimmed coordinates");
        }
        out.setBounds(x, y, width, height).setVertices(left, bottom, left, top, right, top, right, bottom);
    }
}
