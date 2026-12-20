package games.pixscape.runtime.api;

/**
 * Read-only authored animation metadata.
 *
 * <p>Definitions are project-scoped. Callers should resolve them again after a project reload.</p>
 */
public interface AnimationDefinition {
    int assetId();

    String name();

    float fps();

    /** Name of the authored default. For an entity selection see {@link AnimationFacade#clip()}. */
    String currentClip();

    /** Total frames in this animation asset, including frames outside the default clip. */
    int frameCount();

    int clipCount();

    boolean hasClip(String clipName);

    /**
     * Looks up a shared clip by exact name in O(1) average time without changing playback.
     * Returns {@code null} for null, blank or unknown names. Names are never trimmed.
     * For the active clip use the definition of the entity's current sprite asset
     * and pass {@link AnimationFacade#clip()}.
     */
    AnimationClipInfo clipInfo(String name);

    /** Returns the shared, validated default clip designated by {@link #currentClip()}. */
    default AnimationClipInfo defaultClipInfo() {
        return clipInfo(currentClip());
    }
}
