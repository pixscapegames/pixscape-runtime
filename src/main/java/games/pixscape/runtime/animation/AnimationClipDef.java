package games.pixscape.runtime.animation;

import games.pixscape.runtime.api.AnimationClipInfo;

/**
 * Immutable clip semantics owned by an {@link AnimationDef}.
 */
public final class AnimationClipDef implements AnimationClipInfo {

    private final String name;
    private final int start;
    private final int end;
    private final int frameCount;
    private final float duration;
    private final boolean flipX;

    private final Float anchorX;
    private final Float anchorY;

    AnimationClipDef(String name, int start, int end, boolean flipX, Float anchorX, Float anchorY, float fps) {
        if ((anchorX == null) != (anchorY == null)
                || (anchorX != null && (!Float.isFinite(anchorX) || !Float.isFinite(anchorY)))) {
            throw new IllegalArgumentException("Expected a finite anchor pair for clip " + name);
        }
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.name = name;
        this.start = start;
        this.end = end;
        this.frameCount = Math.abs(end - start) + 1;
        this.duration = frameCount / fps;
        this.flipX = flipX;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public int start() {
        return start;
    }

    @Override
    public int end() {
        return end;
    }

    @Override
    public int frameCount() {
        return frameCount;
    }

    @Override
    public float duration() {
        return duration;
    }

    public Float anchorX() {
        return anchorX;
    }

    public Float anchorY() {
        return anchorY;
    }

    @Override
    public boolean flipX() {
        return flipX;
    }
}
