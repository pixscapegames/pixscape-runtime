package games.pixscape.runtime.animation;

import games.pixscape.runtime.component.AnimationComponent;
import games.pixscape.runtime.service.AtlasRegionMetadata;

/**
 * Visible part of one frame, in fractions of the entity's logical rectangle.
 * Values can extend outside [0,1]. No world transform, texture or GL access.
 */
public final class AnimationGeometry {
    public float left, bottom, width = 1f, height = 1f;
    public boolean rotated;
    public final float[] referenceQuad = new float[8];
    /** Offset after negative world scale, in the unflipped OBB axes. */
    public float displayLeft, displayBottom;

    public void reset() {
        left = bottom = 0f;
        width = height = 1f;
        rotated = false;
        displayLeft = displayBottom = 0f;
        java.util.Arrays.fill(referenceQuad, 0f);
    }

    /** Source X is reflected in the original frame, independently of signed world scale. */
    public static float anchor(Float value, int size, boolean mirror) {
        return value == null ? size * .5f : mirror ? size - value : value;
    }

    public static AnimationReference reference(AtlasRegionMetadata frame, int w, int h,
                                                Float x, Float y, boolean flip) {
        if (frame != null) {
            w = frame.originalWidth;
            h = frame.originalHeight;
        }
        return new AnimationReference(w, h,
                anchor(x, w, flip ^ (frame != null && frame.sourceFlipX())),
                anchor(y, h, frame != null && frame.sourceFlipY()));
    }

    /** A null region denotes an unpacked, full-size source. Returns only rectangle changes. */
    public boolean resolve(AnimationReference ref, AtlasRegionMetadata frame, int w, int h,
                           Float x, Float y, boolean flip) {
        ref.validate();
        int usefulW = w, usefulH = h;
        float ox = 0f, oy = 0f;
        boolean mirrorX = flip, mirrorY = false;
        if (frame != null) {
            w = frame.originalWidth;
            h = frame.originalHeight;
            usefulW = frame.sourceWidth();
            usefulH = frame.sourceHeight();
            mirrorX ^= frame.sourceFlipX();
            mirrorY = frame.sourceFlipY();
            // The catalogue has already reflected the trim for its own flips.
            ox = flip ? w - frame.offsetX - usefulW : frame.offsetX;
            oy = frame.offsetY;
        }
        if (usefulW <= 0 || usefulH <= 0 || !(ox >= 0 && oy >= 0 && ox + usefulW <= w && oy + usefulH <= h)
                || (x == null) != (y == null) || (x != null && (!Float.isFinite(x) || !Float.isFinite(y)))) {
            throw new IllegalArgumentException("Invalid animation frame bounds or anchor");
        }
        float l = (ref.x + ox - anchor(x, w, mirrorX)) / ref.width;
        float b = (ref.y + oy - anchor(y, h, mirrorY)) / ref.height;
        float sx = (float) usefulW / ref.width;
        float sy = (float) usefulH / ref.height;
        boolean changed = left != l || bottom != b || width != sx || height != sy;
        left = l;
        bottom = b;
        width = sx;
        height = sy;
        rotated = frame != null && frame.rotate;
        return changed;
    }

    /** Map a clip-local index in playback order to the global atlas group. */
    public static int globalFrame(int start, int end, int local) {
        return start + (end >= start ? local : -local);
    }

    /** Float timestamps expose the exact public boundaries i / fps, including duration(). */
    public static int sample(AnimationClipDef clip, float fps, float seconds, boolean loop) {
        int count = clip.frameCount();
        if (count == 1) {
            return clip.start();
        }
        if (seconds >= clip.duration()) {
            if (!loop) {
                return clip.end();
            }
            seconds %= clip.duration();
        }
        // A rounded boundary can be just below its mathematical quotient. Compare
        // the adjacent public boundary directly, without nudging the supplied clock.
        int local = (int) ((double) seconds * fps);
        if (local + 1 < count && seconds >= (local + 1) / fps) {
            local++;
        }
        return globalFrame(clip.start(), clip.end(), Math.min(local, count - 1));
    }

    /** The caller selects the source (catalogue or standalone) before stepping the clock. */
    public static int advance(AnimationComponent a, int start, int end, float delta) {
        if (a.manualFrame >= 0) {
            if (!a.playing || a.fps == 0f || delta == 0f) {
                return a.manualFrame;
            }
            a.manualFrame = -1;
        }
        if (!a.playing || a.fps == 0f) {
            if (a.frame >= Math.min(start, end) && a.frame <= Math.max(start, end)) {
                return a.frame;
            }
            // An invalidated selection still needs a pose, even without a clock.
            if (a.fps == 0f) {
                return start;
            }
        }
        if (a.playing) {
            a.stateTime += delta;
        }
        int count = Math.abs(end - start) + 1;
        int local = Math.max(0, (int) (a.stateTime / (1f / a.fps)));
        local = a.loop ? local % count : Math.min(local, count - 1);
        return globalFrame(start, end, local);
    }
}
