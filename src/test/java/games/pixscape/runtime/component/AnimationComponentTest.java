package games.pixscape.runtime.component;

import org.junit.Assert;
import org.junit.Test;

public class AnimationComponentTest {

    @Test
    public void onlyVisualGeometryIsTransientAmongTheAnimationFields() throws Exception {
        var reference = AnimationComponent.class.getField("reference");
        var visual = AnimationComponent.class.getField("visual");
        Assert.assertEquals(games.pixscape.runtime.animation.AnimationReference.class, reference.getType());
        Assert.assertEquals(games.pixscape.runtime.animation.AnimationGeometry.class, visual.getType());
        Assert.assertFalse(java.lang.reflect.Modifier.isTransient(reference.getModifiers()));
        Assert.assertTrue(java.lang.reflect.Modifier.isTransient(visual.getModifiers()));
    }

    @Test
    public void resetClearsAvailableAssetsAndPlaybackState() {
        ResettableAnimationComponent animation = new ResettableAnimationComponent();
        animation.animationAssetIds.add(12);
        animation.animationAssetIds.add(34);
        animation.currentClip = "walk";
        animation.fps = 24f;
        animation.stateTime = 2f;
        animation.playing = false;
        animation.loop = false;
        animation.frame = 7;

        animation.resetNow();

        Assert.assertEquals(0, animation.animationAssetIds.size);
        Assert.assertEquals("", animation.currentClip);
        Assert.assertEquals(12f, animation.fps, 0f);
        Assert.assertEquals(0f, animation.stateTime, 0f);
        Assert.assertTrue(animation.playing);
        Assert.assertTrue(animation.loop);
        Assert.assertEquals(-1, animation.frame);
    }

    private static final class ResettableAnimationComponent extends AnimationComponent {
        void resetNow() {
            reset();
        }
    }
}
