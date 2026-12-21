package games.pixscape.runtime.api;

/**
 * Immutable authored clip shared by every entity using its animation definition.
 * Resolve the definition and its clips again after a project reload.
 */
public interface AnimationClipInfo {
    /** Exact, case-sensitive clip name within the animation. */
    String name();

    /** First global frame index, inclusive. */
    int start();

    /** Last global frame index, inclusive. Can be smaller than {@link #start()}. */
    int end();

    /** Number of frames in one pass, including both endpoints. */
    int frameCount();

    /**
     * Seconds for one pass at the definition's FPS, independent of entity playback settings.
     * Uses the same count divided by FPS as {@link AnimationFacade#isFinished()}.
     * Automatic playback divides time by the rounded frame interval, so a looping animation
     * can wrap at a slightly different time.
     */
    float duration();

    /** Horizontal flip authored for the clip, independent of the entity's sprite flip. */
    boolean flipX();
}
