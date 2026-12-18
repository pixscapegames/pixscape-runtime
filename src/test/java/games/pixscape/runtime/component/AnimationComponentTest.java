package games.pixscape.runtime.component;

import org.junit.Assert;
import org.junit.Test;

public class AnimationComponentTest {

    @Test
    public void artemisCanInspectBothAnimationFieldsInTheRuntimeModule() throws Exception {
        String module = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/games/pixscape/runtime/PixscapeRuntime.gwt.xml"));
        for (String name : new String[]{"reference", "visual"}) {
            var field = AnimationComponent.class.getField(name);
            Assert.assertEquals("visual".equals(name),
                    java.lang.reflect.Modifier.isTransient(field.getModifiers()));
            Assert.assertTrue(name, module.contains("name=\"artemis.reflect.include\" value=\""
                    + field.getType().getName() + "\""));
        }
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
