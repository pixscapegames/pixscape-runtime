package games.pixscape.runtime.animation;

/**
 * Immutable clip semantics owned by an {@link AnimationDef}.
 */
public final class AnimationClipDef {

    private final String name;
    private final int start;
    private final int end;
    private final boolean flipX;

    private final Float anchorX;
    private final Float anchorY;

    AnimationClipDef(String name, int start, int end, boolean flipX, Float anchorX, Float anchorY) {
        if ((anchorX == null) != (anchorY == null)
                || (anchorX != null && (!Float.isFinite(anchorX) || !Float.isFinite(anchorY)))) {
            throw new IllegalArgumentException("Expected a finite anchor pair for clip " + name);
        }
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.name = name;
        this.start = start;
        this.end = end;
        this.flipX = flipX;
    }

    public String name() {
        return name;
    }

    public int start() {
        return start;
    }

    public int end() {
        return end;
    }

    public Float anchorX() {
        return anchorX;
    }

    public Float anchorY() {
        return anchorY;
    }

    public boolean flipX() {
        return flipX;
    }
}
