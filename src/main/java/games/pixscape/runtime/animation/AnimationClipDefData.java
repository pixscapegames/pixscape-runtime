package games.pixscape.runtime.animation;

public class AnimationClipDefData {
    public String name;
    public int start;
    public int end;
    public boolean flipX;
    /** Paired source pixels from the untrimmed bottom left. Null selects the frame center. */
    public Float anchorX;
    public Float anchorY;
}
