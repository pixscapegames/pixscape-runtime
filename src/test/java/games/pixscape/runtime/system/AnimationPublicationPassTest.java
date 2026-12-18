package games.pixscape.runtime.system;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import games.pixscape.runtime.animation.AnimationClipDefData;
import games.pixscape.runtime.animation.AnimationDefData;
import games.pixscape.runtime.component.AnimationComponent;
import games.pixscape.runtime.component.AssetRefComponent;
import games.pixscape.runtime.component.RenderMaterialComponent;
import games.pixscape.runtime.component.TextureRegionComponent;
import games.pixscape.runtime.render.DirtyBits;
import games.pixscape.runtime.service.AnimationRegistry;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.TextureRegistry;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class AnimationPublicationPassTest {
    private static class CountingAtlas extends AtlasRuntimeService {
        int reads;

        @Override
        protected boolean usesStandardPublicationRevisions() {
            return true;
        }

        @Override
        public int publicationRevision(String tag) {
            reads++;
            return super.publicationRevision(tag);
        }
    }

    private static final class Page extends Texture {
        @Override
        public int getWidth() {
            return 64;
        }

        @Override
        public int getHeight() {
            return 64;
        }

        @Override
        public void setFilter(TextureFilter min, TextureFilter mag) {
            // No GL device is needed for the real index and publication sequence.
        }
    }

    private static final class Scene implements AutoCloseable {
        final CountingAtlas atlas;
        final List<Page> pages = new ArrayList<>();
        final DirtyTrackerSystem dirty = new DirtyTrackerSystem(32);
        final AnimationSystem system;
        final World world;

        Scene() {
            this(new CountingAtlas());
        }

        Scene(CountingAtlas atlas) {
            this.atlas = atlas;
            AnimationDefData def = new AnimationDefData();
            def.assetId = 7;
            def.name = "run";
            def.currentClip = "forward";
            def.frameCount = 2;
            for (boolean reverse : new boolean[]{false, true}) {
                AnimationClipDefData clip = new AnimationClipDefData();
                clip.name = reverse ? "reverse" : "forward";
                clip.start = reverse ? 1 : 0;
                clip.end = reverse ? 0 : 1;
                clip.flipX = reverse;
                def.clips.add(clip);
            }
            AnimationRegistry clips = new AnimationRegistry();
            clips.put(def);
            system = new AnimationSystem(clips, atlas);
            world = new World(new WorldConfigurationBuilder().with(dirty, system).build());
            world.setDelta(0f);
            publish("A", 8);
            publish("B", 8);
        }

        void publish(String tag, int width) {
            TextureAtlas next = new TextureAtlas();
            for (int i = 0; i < 2; i++) {
                Page page = new Page();
                pages.add(page);
                next.addRegion("run__a7", page, 0, 0, width, 16).index = 3 + i * 5;
            }
            atlas.loadBorrowed(tag, next);
        }

        int create(String tag) {
            int id = world.create();
            AnimationComponent animation = world.getMapper(AnimationComponent.class).create(id);
            animation.currentClip = "forward";
            animation.fps = 1f;
            AssetRefComponent source = world.getMapper(AssetRefComponent.class).create(id);
            source.assetId = 7;
            source.atlasTag = tag;
            world.getMapper(TextureRegionComponent.class).create(id);
            world.getMapper(RenderMaterialComponent.class).create(id);
            return id;
        }

        AnimationComponent animation(int id) {
            return world.getMapper(AnimationComponent.class).get(id);
        }

        TextureRegionComponent region(int id) {
            return world.getMapper(TextureRegionComponent.class).get(id);
        }

        int handle(int id) {
            return world.getMapper(RenderMaterialComponent.class).get(id).textureHandle;
        }

        void pass(int reads) {
            atlas.reads = 0;
            world.process();
            assertEquals(reads, atlas.reads);
        }

        @Override
        public void close() {
            world.dispose();
            atlas.unloadAll();
            for (Page page : pages) {
                TextureRegistry.release(page);
            }
        }
    }

    private static void sequence(int reads, String... tags) {
        try (Scene scene = new Scene()) {
            for (String tag : tags) {
                scene.create(tag);
            }
            scene.pass(reads);
            for (int i = 0; i < tags.length; i++) {
                boolean present = "A".equals(tags[i]) || "B".equals(tags[i]);
                assertEquals(present, scene.region(i).valid);
                if (present) {
                    assertEquals(scene.atlas.resolveBinding(7, tags[i]).frameAt(0).textureHandle(), scene.handle(i));
                }
                scene.animation(i).playing = false;
            }
            scene.pass(reads);
        }
    }

    @Test
    public void reusesOnlyConsecutiveNonNullReferencesWithinOnePass() {
        sequence(1, "A", "A", "A");
        sequence(2, "A", "B");
        sequence(6, "A", "B", "A", "B", "A", "B");
        sequence(3, "A", "A", "A", "B", "B", "B", "A", "A");
        sequence(3, new String("A"), new String("A"), new String("A"));
        sequence(4, "A", null, null, "A");
        sequence(1, "missing", "missing");
    }

    @Test
    public void publicationWithinTheSamePassInvalidatesEvenIdenticalUvAndPausedFrames() {
        try (Scene scene = new Scene()) {
            int first = scene.create("A");
            int second = scene.create("A");
            scene.pass(1);
            scene.animation(second).playing = false;
            int old = scene.handle(second);
            float uv = scene.region(second).u2;
            scene.dirty.clearFrame();
            scene.atlas.reads = 0;
            scene.system.begin();
            scene.system.process(first);
            scene.publish("A", 8);
            scene.system.process(second);
            scene.system.end();
            assertEquals(2, scene.atlas.reads);
            assertNotEquals(old, scene.handle(second));
            assertEquals(uv, scene.region(second).u2, 0f);
            assertTrue(scene.dirty.isDirty(second, DirtyBits.MATERIAL));
            assertFalse(scene.dirty.isDirty(first, DirtyBits.MATERIAL));
            scene.pass(1);
            assertEquals(scene.handle(first), scene.handle(second));
            scene.publish("A", 12);
            scene.world.setDelta(.25f);
            scene.pass(1);
            assertEquals(12, scene.region(second).pixW);
            assertEquals(16, scene.region(second).pixH);
            assertEquals(12f / 64f, scene.region(second).u2, 0f);
            assertEquals(0d, scene.animation(second).stateTime, 0d);
        }
    }

    @Test
    public void zeroRateHydratesAndRebindsButDoesNotDirtyStableFrames() {
        try (Scene scene = new Scene()) {
            int id = scene.create("A");
            AnimationComponent a = scene.animation(id);
            a.currentClip = "reverse";
            a.fps = 0;
            a.stateTime = .75;
            scene.system.resolveFrame(id, 0f);
            assertEquals(1, a.frame);
            assertTrue(scene.region(id).valid);
            assertTrue(scene.region(id).u1 > scene.region(id).u2);
            int handle = scene.handle(id);
            scene.dirty.clearFrame();
            scene.world.setDelta(.3f);
            for (int tick = 0; tick < 7; tick++) {
                scene.pass(1);
                assertEquals(1, a.frame);
                assertEquals(.75, a.stateTime, 0);
                assertEquals(0, scene.dirty.packedBits(id));
            }
            scene.publish("A", 12);
            scene.pass(1);
            assertNotEquals(handle, scene.handle(id));
            assertEquals(12, scene.region(id).pixW);
            assertTrue(scene.dirty.isDirty(id, DirtyBits.MATERIAL));
            assertTrue(scene.dirty.isDirty(id, DirtyBits.GEOMETRY));
            scene.dirty.clearFrame();
            a.playing = false;
            a.frame = 0;
            scene.pass(1);
            assertEquals(0, a.frame);
            assertEquals(.75, a.stateTime, 0);
            scene.dirty.clearFrame();
            scene.pass(1);
            assertEquals(0, scene.dirty.packedBits(id));
            for (float invalid : new float[]{-1f, Float.NaN, Float.POSITIVE_INFINITY}) {
                a.fps = invalid;
                a.frame = -1;
                a.playing = true;
                scene.system.resolveFrame(id, .25f);
                assertEquals(-1, a.frame);
                assertEquals(.75, a.stateTime, 0);
                assertEquals(0, scene.dirty.packedBits(id));
            }
        }
    }

    @Test
    public void nonLoopingEndReverseClipAndHydratedOrdinalRespectDirtyBoundaries() {
        try (Scene scene = new Scene()) {
            int id = scene.create("A");
            AnimationComponent a = scene.animation(id);
            a.frame = 0;
            a.loop = false;
            TextureRegionComponent tr = scene.region(id);
            tr.animationRevision = scene.atlas.publicationRevision("A");
            tr.u1 = .125f;
            tr.valid = true;
            scene.pass(1);
            assertEquals(scene.atlas.resolveBinding(7, "A").frameAt(0).u1(), tr.u1, 0f);
            assertTrue(scene.dirty.isDirty(id, DirtyBits.MATERIAL));
            scene.dirty.clearFrame();
            scene.pass(1);
            assertFalse(scene.dirty.isDirty(id, DirtyBits.MATERIAL));
            scene.world.setDelta(3f);
            scene.pass(1);
            assertEquals(1, a.frame);
            int old = scene.handle(id);
            scene.world.setDelta(0f);
            scene.publish("A", 8);
            scene.pass(1);
            assertNotEquals(old, scene.handle(id));
            assertEquals(1, a.frame);
            a.currentClip = "reverse";
            a.stateTime = 0;
            a.frame = -1;
            scene.pass(1);
            assertEquals(1, a.frame);
            assertTrue(tr.u1 > tr.u2);
            scene.world.setDelta(1f);
            scene.pass(1);
            assertEquals(0, a.frame);
            scene.dirty.clearFrame();
            scene.world.setDelta(0f);
            scene.pass(1);
            assertFalse(scene.dirty.isDirty(id, DirtyBits.MATERIAL));
        }
    }

    @Test
    public void failedCandidateRemovalSceneReplacementRecyclingAndTwoEngines() {
        try (Scene scene = new Scene(); Scene other = new Scene()) {
            int id = scene.create("A");
            int independent = other.create("A");
            scene.pass(1);
            other.pass(1);
            int old = scene.handle(id);
            int unaffected = other.handle(independent);
            assertNotEquals(old, unaffected);
            int stamp = scene.atlas.publicationReadStamp();
            assertThrows(IllegalArgumentException.class, () -> scene.atlas.loadBorrowed("A", null));
            assertEquals(stamp, scene.atlas.publicationReadStamp());
            scene.pass(1);
            assertEquals(old, scene.handle(id));
            scene.atlas.unload("A");
            assertNull(scene.atlas.resolveBinding(7, "A"));
            int missing = scene.create("A");
            scene.pass(1);
            assertFalse(scene.region(missing).valid);
            scene.atlas.unloadAll();
            scene.publish("A", 16);
            scene.pass(1);
            assertNotEquals(old, scene.handle(id));
            assertEquals(scene.handle(id), scene.handle(missing));
            scene.world.delete(id);
            scene.pass(1);
            int recycled = scene.create("A");
            assertEquals(0, scene.region(recycled).animationRevision);
            assertFalse(scene.region(recycled).valid);
            scene.pass(1);
            assertEquals(16, scene.region(recycled).pixW);
            other.pass(1);
            assertEquals(unaffected, other.handle(independent));
            assertEquals(8, other.region(independent).pixW);
        }
    }

    @Test
    public void customRevisionSourcesAreNotCachedWithoutAnExplicitGuarantee() {
        AtlasRuntimeService custom = new AtlasRuntimeService() {
            @Override
            public int publicationRevision(String tag) {
                return 42;
            }
        };
        custom.loadBorrowed("A", new TextureAtlas());
        assertEquals(0, custom.publicationReadStamp());
        custom.unloadAll();
        try (Scene scene = new Scene(new CountingAtlas() {
            @Override
            protected boolean usesStandardPublicationRevisions() {
                return false;
            }
        })) {
            scene.create("A");
            scene.create("A");
            scene.pass(2);
        }
    }
}
