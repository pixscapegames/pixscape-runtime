package games.pixscape.runtime.service;

import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.animation.AnimationClipDef;
import games.pixscape.runtime.animation.AnimationClipDefData;
import games.pixscape.runtime.animation.AnimationDef;
import games.pixscape.runtime.animation.AnimationDefData;
import games.pixscape.runtime.api.AnimationClipInfo;
import games.pixscape.runtime.api.AnimationDefinition;
import org.junit.Assert;
import org.junit.Test;

public class AnimationRegistryTest {

    @Test
    public void putAndGetByNameAndAssetId() {
        AnimationDefData data = new AnimationDefData();
        data.assetId = 123;
        data.name = "hero";
        data.fps = 12f;
        data.currentClip = "idle";
        data.frameCount = 8;
        data.clips.add(clip("idle", 0, 3));
        data.clips.add(clip("attack", 4, 7));

        AnimationRegistry registry = new AnimationRegistry();
        registry.put(data);

        Assert.assertTrue(registry.containsName("hero"));
        Assert.assertTrue(registry.containsAssetId(123));
        Assert.assertSame(registry.getByName("hero"), registry.getByAssetId(123));

        AnimationDef def = registry.getByName("hero");
        Assert.assertEquals(123, def.assetId());
        Assert.assertEquals("hero", def.name());
        Assert.assertEquals("idle", def.currentClip());
        Assert.assertEquals(2, def.clipCount());
        Assert.assertEquals("idle", def.clip("idle").name());
        Assert.assertEquals("attack", def.clip("attack").name());
        Assert.assertNull(def.clip("missing"));
        Assert.assertNull(def.clip(null));
    }

    @Test
    public void publicClipsPreserveExactKeysOrderFlipAndProjectOwnership() {
        AnimationDefData data = definition(1, "hero");
        data.fps = 12.5f;
        data.frameCount = 10;
        data.clips.add(clip("still", 6, 6));
        AnimationClipDefData reverse = clip(" Reverse ", 9, 7);
        reverse.flipX = true;
        data.clips.add(reverse);
        AnimationRegistry registry = new AnimationRegistry();
        registry.put(data);
        AnimationDefinition asset = registry.getByName("hero");
        AnimationClipInfo idle = asset.defaultClipInfo();
        Assert.assertEquals(10, asset.frameCount());
        Assert.assertSame(asset.clipInfo("default"), idle);
        Assert.assertSame(registry.getByAssetId(1).clip("default"), idle);
        Assert.assertEquals(4, idle.frameCount());
        Assert.assertEquals(4 / 12.5f, idle.duration(), 0f);
        Assert.assertFalse(idle.flipX());
        AnimationClipInfo still = asset.clipInfo("still");
        Assert.assertEquals(1, still.frameCount());
        Assert.assertEquals(1 / 12.5f, still.duration(), 0f);
        for (String invalid : new String[]{null, "", " ", "\t\n", "missing", "Default", "Reverse", " reverse "}) {
            Assert.assertNull(asset.clipInfo(invalid));
        }

        reverse.start = 1;
        reverse.flipX = false;
        data.fps = 2f;
        AnimationClipInfo backwards = asset.clipInfo(" Reverse ");
        Assert.assertEquals(" Reverse ", backwards.name());
        Assert.assertEquals(9, backwards.start());
        Assert.assertEquals(7, backwards.end());
        Assert.assertEquals(3, backwards.frameCount());
        Assert.assertEquals(3 / 12.5f, backwards.duration(), 0f);
        Assert.assertTrue(backwards.flipX());
        registry.clear();
        registry.put(data);
        AnimationDefinition next = registry.getByName("hero");
        Assert.assertNotSame(idle, next.defaultClipInfo());
        Assert.assertEquals(2f, next.defaultClipInfo().duration(), 0f);
        Assert.assertFalse(next.clipInfo(" Reverse ").flipX());
    }

    @Test
    public void repeatedClipReadsReusePublishedObjectsWithoutAllocations() {
        AnimationDefData data = definition(1, "hero");
        data.clips.add(clip("back", 3, 1));
        AnimationDefinition def = new AnimationDef(data);
        AnimationClipInfo backwards = def.clipInfo("back");
        AnimationClipInfo idle = def.defaultClipInfo();
        AllocationCounter counter = new AllocationCounter();
        // Warm the same loop and both resolution paths before measuring a complete window.
        for (int i = 0; i < 10; i++) {
            Assert.assertEquals(350000, readClips(def, idle, backwards));
        }
        long start = counter.bytes();
        int sum = readClips(def, idle, backwards);
        long bytes = counter.bytes() - start;
        Assert.assertEquals(350000, sum);
        Assert.assertEquals(0L, bytes);
    }

    private static int readClips(AnimationDefinition def, AnimationClipInfo idle, AnimationClipInfo backwards) {
        int count = 0;
        for (int i = 0; i < 100000; i++) {
            AnimationClipInfo clip = (i & 1) == 0 ? def.defaultClipInfo() : def.clipInfo("back");
            if (clip != ((i & 1) == 0 ? idle : backwards) || def.clipInfo("missing") != null
                    || def.clipInfo(null) != null || def.clipInfo(" ") != null
                    || clip.duration() <= 0 || clip.name().isEmpty() || clip.flipX()
                    || clip.frameCount() != Math.abs(clip.end() - clip.start()) + 1) {
                throw new AssertionError("Unexpected clip metadata");
            }
            count += clip.frameCount();
        }
        return count;
    }

    @Test
    public void rejectsAssetIdAndNameCollisionsWithoutChangingIndexes() {
        AnimationRegistry registry = new AnimationRegistry();
        AnimationDef original = new AnimationDef(definition(1, "hero"));
        registry.put(original);

        assertRejected(registry, definition(1, "other"), "asset id 1");
        assertRejected(registry, definition(2, "hero"), "name 'hero'");

        Assert.assertEquals(1, registry.size());
        Assert.assertSame(original, registry.getByAssetId(1));
        Assert.assertSame(original, registry.getByName("hero"));
        Assert.assertNull(registry.getByAssetId(2));
        Assert.assertNull(registry.getByName("other"));
    }

    @Test
    public void clearAllowsACompleteReplacement() {
        AnimationRegistry registry = new AnimationRegistry();
        registry.put(definition(1, "hero"));

        registry.clear();
        registry.put(definition(1, "replacement"));

        Assert.assertNull(registry.getByName("hero"));
        Assert.assertSame(registry.getByAssetId(1), registry.getByName("replacement"));
    }

    @Test
    public void definitionsOwnImmutableClipCopies() {
        AnimationDefData data = definition(1, "hero");
        AnimationClipDefData sourceClip = data.clips.first();
        AnimationDef def = new AnimationDef(data);

        sourceClip.name = "changed";
        sourceClip.start = 3;

        AnimationClipDef clip = def.clip("default");
        Assert.assertNotNull(clip);
        Assert.assertEquals("default", clip.name());
        Assert.assertEquals(0, clip.start());
        Assert.assertNull(def.clip("changed"));
    }

    @Test
    public void rejectsStructurallyInvalidDefinitions() {
        AnimationDefData noClips = definition(1, "no-clips");
        noClips.clips.clear();
        assertDefinitionRejected(noClips, "at least one clip");

        AnimationDefData missingCurrent = definition(2, "missing-current");
        missingCurrent.currentClip = "missing";
        assertDefinitionRejected(missingCurrent, "currentClip");

        AnimationDefData invalidFps = definition(3, "invalid-fps");
        invalidFps.fps = 0f;
        assertDefinitionRejected(invalidFps, "fps");

        AnimationDefData invalidFrameCount = definition(4, "invalid-frames");
        invalidFrameCount.frameCount = 0;
        assertDefinitionRejected(invalidFrameCount, "frameCount");
    }

    private static AnimationDefData definition(int assetId, String name) {
        AnimationDefData data = new AnimationDefData();
        data.assetId = assetId;
        data.name = name;
        data.fps = 12f;
        data.currentClip = "default";
        data.frameCount = 4;
        data.clips.add(clip("default", 0, 3));
        return data;
    }

    private static void assertRejected(
            AnimationRegistry registry, AnimationDefData data, String message) {
        try {
            registry.put(data);
            Assert.fail("Expected registry collision.");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains(message));
        }
    }

    private static void assertDefinitionRejected(AnimationDefData data, String message) {
        try {
            new AnimationDef(data);
            Assert.fail("Expected invalid animation definition.");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains(message));
        }
    }

    private static AnimationClipDefData clip(String name, int start, int end) {
        AnimationClipDefData clip = new AnimationClipDefData();
        clip.name = name;
        clip.start = start;
        clip.end = end;
        return clip;
    }
}
