package games.pixscape.runtime.render;

/** SUPPORTED_EXPERT masks for the corresponding DirtyTrackerSystem producer notification.
 * Masks describe invalidation intent, not a guarantee of in-place native updates.
 */
public final class PhysicsDirtyBits {
    private PhysicsDirtyBits() {
    }

    public static final int NONE = 0;
    public static final int BODY = 1 << 0;
    public static final int FIXTURE = 1 << 1;
    public static final int FILTER = 1 << 2;

    public static final int ALL = BODY | FIXTURE | FILTER;
}
