package games.pixscape.runtime.component;

import games.pixscape.runtime.animation.AnimationReference;
import games.pixscape.runtime.animation.AnimationGeometry;
import com.artemis.PooledComponent;
import com.badlogic.gdx.utils.IntArray;

public class AnimationComponent extends PooledComponent {

    public final transient AnimationGeometry visual = new AnimationGeometry();
    private transient AnimationReference reusableReference;

    /** Keep a private buffer per pooled component, including during deferred removal. */
    public void usePreparedReference(AnimationReference template) {
        if (reusableReference == null) {
            reusableReference = new AnimationReference();
        }
        reusableReference.width = template.width;
        reusableReference.height = template.height;
        reusableReference.x = template.x;
        reusableReference.y = template.y;
        reference = reusableReference;
    }

    public AnimationReference reference;
    public IntArray animationAssetIds = new IntArray();
    public String currentClip = "";

    /**
     * Pooled playback baseline; authored spawns replace this with {@code AnimationDef.fps()}.
     */
    public float fps = 12f;
    /**
     * Double precision keeps small frame deltas advancing after long or saved playback.
     */
    public double stateTime = 0d;

    public boolean playing = true;
    public boolean loop = true;

    /**
     * Last resolved global frame index (for change detection only).
     */
    public int frame = -1;

    /** Explicit pose awaiting publication or held by an external clock, independent of the last published frame. */
    public transient int manualFrame = -1;

    @Override
    protected void reset() {
        reference = null;
        visual.reset();
        animationAssetIds.clear();
        currentClip = "";
        fps = 12f;
        stateTime = 0f;
        playing = true;
        loop = true;
        frame = -1;
        manualFrame = -1;
    }
}
