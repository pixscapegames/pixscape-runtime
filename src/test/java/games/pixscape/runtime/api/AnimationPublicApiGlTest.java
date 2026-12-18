package games.pixscape.runtime.api;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Files;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.animation.AnimationReference;
import games.pixscape.runtime.component.AABBComponent;
import games.pixscape.runtime.component.AnimationComponent;
import games.pixscape.runtime.component.OrientedBoundsComponent;
import games.pixscape.runtime.component.RenderMaterialComponent;
import games.pixscape.runtime.component.TextureRegionComponent;
import games.pixscape.runtime.engine.PixscapeEngine;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Run separately from headless tests with PIXSCAPE_ANIMATION_GL_TEST=1.
 * LWJGL initializes process-wide GL state. Drive a READY scene only through game facades.
 */
public class AnimationPublicApiGlTest {
    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private PixscapeEngine engine;
    private PixscapeAPI api;
    private EntityRef actor;

    @Test
    public void spawnUsesFlippedDefaultStartAndOriginalDimensions() {
        scene(() -> {
            AnimationDefinition def = api.animations().definition("Reach");
            assertEquals(2, def.assetId());
            assertEquals("Reach", api.animations().definition(2).name());
            assertEquals(3, def.clipCount());
            assertEquals(3, def.frameCount());
            assertEquals(8, def.fps(), 0);
            assertEquals("left", def.currentClip());
            assertTrue(def.hasClip("right"));
            assertFalse(def.hasClip(null));
            assertThrows(IllegalArgumentException.class, () -> api.animations().definition(99));
            assertThrows(IllegalArgumentException.class, () -> api.animations().definition(" Reach "));
            assertThrows(IllegalArgumentException.class, () -> api.animations().spawn("reach", 0, 0));
            assertThrows(IllegalArgumentException.class, () -> api.animations().spawn(99, 0, 0));
            assertEquals(19, api.assets().region(2, 1).width(), 0);
            AnimationRef first = api.animations().spawn("Reach", 0, 0);
            AnimationRef second = api.animations().spawn(2, 0, 0);
            tick(0);
            for (AnimationRef ref : new AnimationRef[]{first, second}) {
                assertEquals(ref.entityId(), ref.entity().entityId());
                assertTrue(ref.animation().exists());
                assertEquals(0, ref.transform().originX(), 0);
                assertEquals(0, ref.transform().originY(), 0);
                assertEquals(30, ref.entity().geometry().width(), 0);
                assertEquals(24, ref.entity().geometry().height(), 0);
                assertEquals(1, ref.animation().frame());
                assertEquals("left", ref.animation().clip());
                // Source offset (4,3), useful width 19. Mirrored offset is 30 - 4 - 19.
                bounds(ref.entity(), 7, 3, 19, 17);
                support(ref.entity(), 30, 24, 18, 2);
            }
            first.play("right").fps(4).loop(false).scale(.5f).rotationRad(.25f).play();
            tick(.01f);
            assertEquals(4, first.animation().fps(), 0);
            assertEquals(.5f, first.transform().scaleY(), 0);
            assertEquals(.25f, first.transform().rotationRad(), 0);
            assertFalse(first.animation().isLooping());
            assertEquals("right", first.animation().clip());
            assertEquals(8, second.animation().fps(), 0);
            assertEquals("left", second.animation().clip());
            bounds(second.entity(), 7, 3, 19, 17);
            assertTrue(api.assets().contains(1));
            assertFalse(first.animation().hasAnimation(1, "idle"));
            assertFalse(first.animation().hasAnimation("Body", null));
            assertThrows(IllegalArgumentException.class, () -> first.animation().play(1, "idle"));
            assertThrows(IllegalArgumentException.class, () -> first.animation().setAnimation("Body"));
            assertEquals(2, first.sprite().assetId());
            assertEquals("right", first.animation().clip());
            support(first.entity(), 30, 24, 18, 2);
        });
    }

    @Test
    public void selectionAndFailureAreAtomicOnPausedTrimmedFrame() {
        scene(() -> {
            AnimationFacade a = api.animations().get(actor);
            a.play("Reach", "right").setFps(4).setLoop(false).setStateTime(.3f).pause();
            tick(.02f);
            assertTrue(a.hasClip("left"));
            assertFalse(a.hasClip(null));
            assertTrue(a.hasAnimation("Body", null));
            assertTrue(a.hasAnimation(2, null));
            assertFalse(a.hasAnimation(3, null));
            assertFalse(api.assets().contains(3));
            assertEquals("Absent", api.animations().definition(3).name());
            assertThrows(IllegalArgumentException.class, () -> api.animations().spawn("Absent", 0, 0));
            assertThrows(IllegalArgumentException.class, () -> api.animations().spawn(3, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> api.animations().get(null));
            unchanged(a);
            for (String bad : new String[]{null, "", " ", "Right", " right ", "missing"}) {
                assertFalse(a.hasAnimation(bad, null));
                assertFalse(a.hasClip(bad));
                reject(a, () -> a.setAnimation(bad));
                reject(a, () -> a.play(bad, null));
                reject(a, () -> a.play(bad));
                reject(a, () -> a.setClip(bad));
                if (bad != null) {
                    assertFalse(a.hasAnimation(2, bad));
                    reject(a, () -> a.play(2, bad));
                    reject(a, () -> a.play("Reach", bad));
                }
            }
            for (int id : new int[]{3, 99, -1}) {
                assertFalse(a.hasAnimation(id, "start"));
                reject(a, () -> a.play(id, null));
                reject(a, () -> a.setAnimation(id));
            }
            for (float value : new float[]{-1, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY}) {
                reject(a, () -> a.setFps(value));
                if (!Float.isFinite(value)) {
                    reject(a, () -> a.setStateTime(value));
                }
            }
            a.play(2, null);
            tick(0);
            assertEquals("left", a.clip());
            assertEquals(8, a.fps(), 0);
            assertFalse(a.isLooping());
            bounds(actor, 5 + 7 - 18, 2 + 3 - 2, 19, 17);
            a.pause().setAnimation("Body");
            tick(.02f);
            assertFalse(a.isPlaying());
            assertEquals(12, a.fps(), 0);
            assertEquals("idle", a.clip());
            bounds(actor, 0, 0, 10, 20);
            a.setAnimation(2);
            tick(.02f);
            assertFalse(a.isPlaying());
            assertEquals("left", a.clip());
            assertEquals(1, a.frame());
            assertEquals(8, a.fps(), 0);
            assertFalse(a.isLooping());
        });
    }

    @Test
    public void changingOnlyRateFreezesResolvedPoseAndResumes() {
        scene(() -> {
            AnimationFacade a = actor.animation();
            a.play(2, "reverse").setLoop(false);
            tick(.01f);
            assertEquals(2, a.frame());
            tick(.13f);
            assertEquals(1, a.frame());
            float time = a.stateTime();
            a.setFps(0);
            tick(.2f);
            assertTrue(a.isPlaying());
            assertEquals(0, a.fps(), 0);
            assertEquals(time, a.stateTime(), 0);
            assertEquals(1, a.frame());
            bounds(actor, 5 + 4 - 12, 2 + 3 - 2, 19, 17);
            a.setFps(8);
            tick(.13f);
            assertTrue(a.isFinished());
            assertEquals(1, a.frame());
            a.stop();
            tick(.1f);
            assertFalse(a.isPlaying());
            assertEquals(0, a.stateTime(), 0);
            assertEquals(2, a.frame());
            a.setStateTime(-1);
            assertEquals(0, a.stateTime(), 0);
            a.setLoop(true).restart();
            tick(.01f);
            assertTrue(a.isPlaying());
            assertFalse(a.isFinished());
            a.setStateTime(.26f).pause();
            tick(.05f);
            assertEquals(2, a.frame());
            a.play("Body", null).setFps(6).pause().setClip("shift");
            tick(.01f);
            assertEquals(0, a.frame());
            assertFalse(a.isPlaying());
            assertEquals(6, a.fps(), 0);
            bounds(actor, -3, 0, 10, 20);
            a.play("center");
            tick(0);
            bounds(actor, 0, -8, 10, 20);
            a.setClip("zero");
            tick(0);
            bounds(actor, 5, 2, 10, 20);
        });
    }

    @Test
    public void gameObjectReinstantiationAndWorldReplacementRetireHandles() {
        scene(() -> {
            GameObjectFactory factory = api.gameObjects().prepare("actor", resource("actor.gameobject"));
            GameObjectInstance first = factory.spawn(10, 20);
            tick(0);
            EntityRef child = first.requireMember("Unit");
            first.root().transform().setScale(2).setRotationRad(.4f);
            tick(0);
            Vector2 foot = child.transform().localToWorld(5, 2, new Vector2());
            AnimationFacade stale = child.animation();
            stale.play(2, "right");
            tick(0);
            assertTrue(foot.epsilonEquals(child.transform().localToWorld(5, 2, new Vector2()), .001f));
            support(child, 10, 20, 5, 2);
            assertEquals(2, child.sprite().assetId());
            first.despawn();
            tick(0);
            GameObjectInstance next = api.gameObjects().spawn("actor", 0, 0, 0);
            tick(0);
            stale.play("left").setFps(7);
            assertFalse(stale.exists());
            assertEquals("idle", next.requireMember("Unit").animation().clip());
            assertEquals(12, next.requireMember("Unit").animation().fps(), 0);
            AnimationRef removed = api.animations().spawn(1, 0, 0);
            SpatialEntityFacade recycled = removed.entity().spatial().setShadowPivot(22, -9);
            removed.play("shift");
            tick(0);
            assertEquals(22, recycled.shadowPivotX(), 0);
            removed.remove();
            tick(0);
            AnimationRef fresh = api.animations().spawn(1, 0, 0);
            tick(0);
            assertEquals(removed.entityId(), fresh.entityId());
            recycled.setShadowPivot(99, 99);
            assertThrows(IllegalStateException.class, () -> fresh.entity().spatial().shadowPivotX());
            fresh.entity().spatial().setShadowPivot(-4, 8);
            fresh.play("shift");
            assertEquals(-4, fresh.entity().spatial().shadowPivotX(), 0);
            fresh.play("idle");
            removed.fps(99).play("shift").remove();
            assertTrue(fresh.entity().exists());
            assertEquals(12, fresh.animation().fps(), 0);
            assertEquals("idle", fresh.animation().clip());
            AnimationFacade retired = actor.animation();
            SpatialEntityFacade priorWorld = actor.spatial().setShadowPivot(9, -5);
            ready();
            priorWorld.setShadowPivot(11, -7);
            assertThrows(IllegalStateException.class, () -> actor.spatial().shadowPivotX());
            retired.play(2, "left");
            assertFalse(retired.hasAnimation(2, null));
            assertEquals("idle", actor.animation().clip());
        });
    }

    @Test
    public void addAnimationKeepsThePublishedPoseAndBelongsOnlyToTheCurrentInstance() {
        scene(() -> {
            AnimationRef first = api.animations().spawn("Body", 0, 0);
            AnimationRef second = api.animations().spawn(1, 25, 0);
            AnimationFacade a = first.animation().setFps(4).setLoop(false).setStateTime(.3f).pause();
            AnimationFacade b = second.entity().animation().pause();
            tick(0);
            assertEquals(1, a.frame());
            Object[] prior = pose(first.entity());
            Object[] other = pose(second.entity());
            for (AnimationFacade candidate : new AnimationFacade[]{a, b}) {
                assertFalse(candidate.hasAnimation("Reach", null));
                assertThrows(IllegalArgumentException.class, () -> candidate.play(2, null));
            }
            assertArrayEquals(prior, pose(first.entity()));
            assertArrayEquals(other, pose(second.entity()));
            assertSame(a, a.addAnimation("Reach"));
            assertTrue(a.hasAnimation("Reach", "right"));
            assertTrue(a.hasAnimation(2, null));
            assertFalse(a.hasClip("left"));
            assertArrayEquals(prior, pose(first.entity()));
            a.addAnimation(2).addAnimation("Reach").addAnimation("Body");
            tick(.02f);
            assertArrayEquals(prior, pose(first.entity()));
            assertArrayEquals(other, pose(second.entity()));
            ids(first.entity(), 1, 2);
            ids(second.entity(), 1);
            a.play("Reach", "right");
            tick(.01f);
            assertEquals(1, a.frame());
            assertEquals(8, a.fps(), 0);
            assertFalse(a.isLooping());
            bounds(first.entity(), -3, 3, 19, 17);
            a.setAnimation(1);
            tick(.01f);
            assertEquals(12, a.fps(), 0);
            assertTrue(a.isPlaying());
            bounds(first.entity(), 0, 0, 10, 20);
            assertFalse(b.hasAnimation(2, null));
            assertArrayEquals(other, pose(second.entity()));
            AnimationRef later = api.animations().spawn(1, 50, 0);
            ids(later.entity(), 1);
            assertSame(b, b.addAnimation(2).play(2, null).setLoop(false));
            tick(.01f);
            assertEquals("left", b.clip());
            assertEquals(1, b.frame());
            bounds(second.entity(), 19, 3, 19, 17);
            assertFalse(later.animation().hasAnimation(2, null));
        });
    }

    @Test
    public void spatialOverridesAreLocalAndOnlyRealChangesCreateThem() {
        scene(() -> {
            GameObjectFactory factory = api.gameObjects().prepare("idle", resource("idle.gameobject"));
            EntityRef unit = factory.spawn(10, 20).requireMember("Unit");
            SpatialEntityFacade spatial = unit.spatial();
            spatial.setRectangle(1, 2, 6, 12).setShadowPivot(4, -7);
            AnimationFacade a = unit.animation();
            a.addAnimation(2);
            engine.getWorld().getMapper(AnimationComponent.class).get(unit.entityId()).animationAssetIds.reverse();
            a.play(2, "left").setLoop(false);
            tick(0);
            assertEquals(1, a.frame());
            var tables = engine.getWorld().getMapper(
                    games.pixscape.runtime.component.spatial.SpatialRepresentationComponent.class);
            var zones = tables.get(unit.entityId()).rectangles;
            assertEquals(6, spatial.rectangleWidth(), .001f);
            assertEquals(-7, spatial.shadowPivotY(), 0);
            assertThrows(IllegalArgumentException.class, () -> spatial.setShadowPivot(Float.NaN, 0));
            assertThrows(IllegalArgumentException.class, () -> spatial.setRectangle(0, 0, 0, 1));
            spatial.setShadowPivot(4, -7).setRectangle(1, 2, 6, 12);
            assertNull(zones.get(2, "left"));
            spatial.setShadowPivot(-3, 5);
            assertEquals(6, spatial.rectangleWidth(), .001f);
            a.setClip("right");
            assertEquals(4, spatial.shadowPivotX(), 0);
            spatial.setRectangle(3, 1, 2, 9);
            assertEquals(-7, spatial.shadowPivotY(), 0);
            a.setAnimation(1);
            assertEquals(4, spatial.shadowPivotX(), 0);
            assertEquals(6, spatial.rectangleWidth(), .001f);
            a.setAnimation(2);
            assertEquals(-3, spatial.shadowPivotX(), 0);
            assertFalse(spatial.hasOwnFootprint());
            assertNull(spatial.resolvedOwner());
        });
    }

    @Test
    public void addAnimationOnPreparedMemberLeavesModelAndSiblingsAlone() {
        scene(() -> {
            FileHandle file = resource("idle.gameobject");
            byte[] initial = file.readBytes();
            GameObjectFactory factory = api.gameObjects().prepare("idle", file);
            GameObjectInstance first = factory.spawn(10, 20);
            EntityRef unit = first.requireMember("Unit");
            EntityRef sibling = factory.spawn(40, 20).requireMember("Unit");
            first.root().transform().setScale(2).setRotationRad(.4f);
            tick(0);
            AnimationFacade a = api.animations().get(unit);
            assertFalse(a.hasAnimation(2, null));
            Object[] prior = pose(unit);
            Object[] second = pose(sibling);
            Vector2 point = unit.transform().localToWorld(5, 2, new Vector2());
            assertThrows(IllegalArgumentException.class, () -> a.addAnimation(2).play(2, "missing"));
            ids(unit, 1, 2);
            assertTrue(a.hasAnimation(2, "left"));
            assertArrayEquals(prior, pose(unit));
            a.play(2, "left").pause();
            tick(0);
            assertEquals(1, a.frame());
            assertEquals(2, unit.sprite().assetId());
            support(unit, 10, 20, 5, 2);
            assertTrue(point.epsilonEquals(unit.transform().localToWorld(5, 2, new Vector2()), .001f));
            assertArrayEquals(second, pose(sibling));
            ids(sibling, 1);
            ids(factory.spawn(60, 20).requireMember("Unit"), 1);
            assertArrayEquals(initial, file.readBytes());
            assertTrue(actor.animation().hasAnimation(2, null));
            actor.animation().play(2, null);
            tick(0);
            assertEquals("left", actor.animation().clip());
        });
    }

    @Test
    public void addAnimationIgnoresRetiredHandlesAndRejectsUnavailableBindingsAtomically() {
        scene(() -> {
            AnimationRef first = api.animations().spawn(1, 0, 0);
            AnimationFacade old = first.animation().pause();
            tick(0);
            Object[] before = pose(first.entity());
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> old.addAnimation("Absent"));
            assertTrue(error.getMessage().contains("#3"));
            assertThrows(IllegalArgumentException.class, () -> old.addAnimation(3));
            assertArrayEquals(before, pose(first.entity()));
            ids(first.entity(), 1);
            old.addAnimation(2);
            ids(first.entity(), 1, 2);
            first.remove();
            tick(0);
            assertSame(old, old.addAnimation((String) null));
            AnimationRef fresh = api.animations().spawn(1, 0, 0);
            tick(0);
            assertEquals(first.entityId(), fresh.entityId());
            Object[] reused = pose(fresh.entity());
            assertSame(old, old.addAnimation(2).addAnimation("Reach").addAnimation(-1));
            ids(fresh.entity(), 1);
            assertArrayEquals(reused, pose(fresh.entity()));
            AnimationFacade retired = fresh.animation();
            ready();
            AnimationRef replacement = api.animations().spawn(1, 0, 0);
            tick(0);
            Object[] current = pose(replacement.entity());
            assertSame(retired, retired.addAnimation(2).addAnimation("Reach").addAnimation(""));
            ids(replacement.entity(), 1);
            assertArrayEquals(current, pose(replacement.entity()));
        });
    }

    private void ids(EntityRef ref, int... expected) {
        AnimationComponent state = engine.getWorld().getMapper(AnimationComponent.class).get(ref.entityId());
        assertArrayEquals(expected, state.animationAssetIds.toArray());
    }

    private Object[] pose(EntityRef ref) {
        var world = engine.getWorld();
        int id = ref.entityId();
        var a = world.getMapper(AnimationComponent.class).get(id);
        var box = world.getMapper(AABBComponent.class).get(id);
        var material = world.getMapper(RenderMaterialComponent.class).get(id);
        var region = world.getMapper(TextureRegionComponent.class).get(id);
        var t = ref.transform();
        return new Object[]{ref.sprite().assetId(), a.currentClip, a.frame, a.stateTime, a.fps, a.playing, a.loop,
                a.reference.width, a.reference.height, a.reference.x, a.reference.y,
                t.x(), t.y(), t.originX(), t.originY(), t.rotationRad(), t.scaleX(), t.scaleY(),
                ref.geometry().width(), ref.geometry().height(), box.minX, box.minY, box.maxX, box.maxY,
                a.visual.left, a.visual.bottom, a.visual.width, a.visual.height, a.visual.referenceQuad.clone(),
                material.textureHandle, material.shaderIdx, material.blendModeId, material.debugAtlasTag,
                region.u1, region.v1, region.u2, region.v2, region.valid, region.animationRevision};
    }

    @Test
    public void frozenSelectionsRenderOnTheFirstAndSeventhFrames() {
        scene(() -> {
            AnimationFacade a = actor.animation();
            a.play(2, "right").pause();
            long prior = renderPixels();
            a.setFps(0).setClip("reverse");
            verifyFrozen(a, 2, prior);
            a.play(1, null).pause();
            prior = renderPixels();
            a.play("Reach", "right").setFps(0);
            verifyFrozen(a, 1, prior);
            a.play(1, null).pause();
            prior = renderPixels();
            a.setFps(0).setClip("shift");
            verifyFrozen(a, 0, prior);
            bounds(actor, -3, 0, 10, 20);
            actor.sprite().setVisible(false);
            long empty = renderPixels();
            AnimationRef spawned = api.animations().spawn("Reach", 0, 0).fps(0);
            verifyFrozen(spawned.animation(), 1, empty);
            bounds(spawned.entity(), 7, 3, 19, 17);
        });
    }

    private void verifyFrozen(AnimationFacade a, int expected, long prior) {
        long first = renderPixels();
        assertNotEquals(prior, first);
        assertEquals(expected, a.frame());
        assertEquals(0, a.stateTime(), 0);
        for (int i = 0; i < 5; i++) {
            tick(.016f);
        }
        assertEquals(first, renderPixels());
        assertEquals(expected, a.frame());
        assertEquals(0, a.fps(), 0);
        assertEquals(0, a.stateTime(), 0);
        a.setFps(8).pause();
        assertEquals(first, renderPixels());
        assertEquals(expected, a.frame());
    }

    private long renderPixels() {
        Gdx.gl.glClearColor(0, 0, 0, 1);
        Gdx.gl.glClear(com.badlogic.gdx.graphics.GL20.GL_COLOR_BUFFER_BIT);
        tick(.016f);
        Pixmap pixels = Pixmap.createFromFrameBuffer(0, 0, 160, 120);
        try {
            var crc = new java.util.zip.CRC32();
            crc.update(pixels.getPixels().duplicate());
            return crc.getValue();
        } finally {
            pixels.dispose();
        }
    }

    @Test
    public void explicitTimeAtZeroIsRetainedWithoutInventingAFrameRate() {
        scene(() -> {
            AnimationFacade a = actor.animation().play(2, "reverse").setLoop(false);
            a.setStateTime(.15f).pause();
            tick(0);
            assertEquals(1, a.frame());
            a.setFps(0);
            tick(.5f);
            assertEquals(1, a.frame());
            assertEquals(.15f, a.stateTime(), 0);
            a.setStateTime(.18f);
            tick(.5f);
            assertEquals(2, a.frame());
            assertEquals(.18f, a.stateTime(), 0);
            assertFalse(a.isFinished());
            a.play().setFps(8);
            tick(.01f);
            assertEquals(1, a.frame());
            assertEquals(.19f, a.stateTime(), .0001f);
            a.setFps(0).stop();
            tick(.5f);
            assertFalse(a.isPlaying());
            assertEquals(2, a.frame());
            assertEquals(0, a.stateTime(), 0);
            a.restart();
            tick(.5f);
            assertTrue(a.isPlaying());
            assertEquals(2, a.frame());
            assertEquals(0, a.stateTime(), 0);
            a.setAnimation("Body");
            tick(.01f);
            assertEquals(12, a.fps(), 0);
            assertFalse(a.isLooping());
            assertEquals(.01f, a.stateTime(), .0001f);
        });
    }

    @Test
    public void signedSizesKeepOrderedVisualAndLogicalCornersAcrossTrimAndRotation() {
        scene(() -> {
            actor.transform().setPosition(3, 4).setOrigin(2, 8);
            actor.animation().play(1, "idle").pause();
            tick(0);
            var state = engine.getDynamicEntityRenderState();
            int slot = state.renderSlotForEntity(actor.entityId());
            float u = state.u1[slot], v = state.v1[slot];
            for (int[] size : new int[][]{{10, 20}, {-10, 20}, {10, -20}, {-10, -20},
                    {0, 20}, {10, 0}, {0, 0}, {10, 20}}) {
                int w = size[0], h = size[1];
                actor.sprite().setSize(w, h);
                tick(0);
                assertEquals(w, actor.geometry().width(), 0);
                assertEquals(h, actor.geometry().height(), 0);
                assertEquals(u, state.u1[slot], 0);
                assertEquals(v, state.v1[slot], 0);
                verifyQuads(w, h, false);
            }
            actor.sprite().setSize(-15, -30);
            actor.transform().setScale(-2, .5f).setRotationRad(.4f);
            for (boolean attack : new boolean[]{false, true, false}) {
                actor.animation().play(attack ? 2 : 1, attack ? "left" : "idle").pause();
                tick(0);
                verifyQuads(-15, -30, attack);
                assertEquals(!attack, state.u1[slot] > state.u2[slot]);
            }
        });
    }

    private void verifyQuads(float w, float h, boolean attack) {
        int id = actor.entityId();
        var state = engine.getDynamicEntityRenderState();
        int slot = state.renderSlotForEntity(id);
        var box = engine.getWorld().getMapper(OrientedBoundsComponent.class).get(id);
        var bounds = engine.getWorld().getMapper(AABBComponent.class).get(id);
        assertTrue(box.hx >= 0 && box.hy >= 0);
        support(actor, 10, 20, 5, 2);
        // Original 30x24, anchor (12,2) mirrored to (18,2), mirrored trim (7,3).
        float[] visual = attack ? corners(-6 * w / 10, 3 * h / 20, 19 * w / 10, 17 * h / 20)
                : corners(0, 0, w, h);
        assertArrayEquals(visual, new float[]{state.x1[slot], state.y1[slot], state.x2[slot], state.y2[slot],
                state.x3[slot], state.y3[slot], state.x4[slot], state.y4[slot]}, .001f);
        float[] logical = corners(0, 0, w, h);
        assertArrayEquals(new float[]{logical[0], logical[1], logical[6], logical[7],
                logical[4], logical[5], logical[2], logical[3]}, state.referenceQuad[slot], .001f);
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -minX, maxY = -minY;
        for (int i = 0; i < 8; i += 2) {
            minX = Math.min(minX, visual[i]);
            minY = Math.min(minY, visual[i + 1]);
            maxX = Math.max(maxX, visual[i]);
            maxY = Math.max(maxY, visual[i + 1]);
        }
        assertArrayEquals(new float[]{minX, minY, maxX, maxY},
                new float[]{bounds.minX, bounds.minY, bounds.maxX, bounds.maxY}, .001f);
    }

    private float[] corners(float x, float y, float width, float height) {
        var t = actor.transform();
        assertEquals(2, t.originX(), 0);
        assertEquals(8, t.originY(), 0);
        float cos = com.badlogic.gdx.math.MathUtils.cos(t.rotationRad());
        float sin = com.badlogic.gdx.math.MathUtils.sin(t.rotationRad());
        float[] result = new float[8];
        for (int i = 0; i < 4; i++) {
            boolean right = (i >= 2) ^ (t.scaleX() < 0);
            boolean top = (i == 1 || i == 2) ^ (t.scaleY() < 0);
            float dx = (x + (right ? width : 0) - 2) * t.scaleX();
            float dy = (y + (top ? height : 0) - 8) * t.scaleY();
            result[2 * i] = 3 + cos * dx - sin * dy;
            result[2 * i + 1] = 4 + sin * dx + cos * dy;
        }
        return result;
    }

    private void reject(AnimationFacade a, Runnable request) {
        assertThrows(IllegalArgumentException.class, request::run);
        unchanged(a);
    }

    private void unchanged(AnimationFacade a) {
        assertEquals(2, actor.sprite().assetId());
        assertEquals("right", a.clip());
        assertEquals(2, a.frame());
        assertEquals(.3f, a.stateTime(), 0);
        assertEquals(4, a.fps(), 0);
        assertFalse(a.isPlaying());
        assertFalse(a.isLooping());
        support(actor, 10, 20, 5, 2);
        bounds(actor, 5 + 4 - 12, 2 + 3 - 2, 19, 17);
    }

    // Only the oracle reads ECS data. No test creates components or changes ownership at runtime.
    private void support(EntityRef ref, int width, int height, int x, int y) {
        AnimationReference point = engine.getWorld().getMapper(AnimationComponent.class).get(ref.entityId()).reference;
        assertEquals(width, point.width);
        assertEquals(height, point.height);
        assertEquals(x, point.x, 0);
        assertEquals(y, point.y, 0);
    }

    private void bounds(EntityRef ref, int x, int y, int w, int h) {
        var box = engine.getWorld().getMapper(AABBComponent.class).get(ref.entityId());
        assertEquals(x, box.minX, .001f);
        assertEquals(y, box.minY, .001f);
        assertEquals(x + w, box.maxX, .001f);
        assertEquals(y + h, box.maxY, .001f);
    }

    private void tick(float dt) {
        engine.update(dt);
        engine.render();
    }

    private void ready() {
        var load = engine.beginLoadScene("Demo");
        while (!load.isReady() && !load.isFailed()) {
            load.update();
        }
        if (load.isFailed()) {
            throw new IllegalStateException(load.failure());
        }
        api = engine.api();
        actor = api.entities().requireName("Actor");
    }

    private void scene(Runnable scenario) {
        assumeTrue("1".equals(System.getenv("PIXSCAPE_ANIMATION_GL_TEST")));
        Throwable[] failure = {null};
        FileHandle root = new FileHandle(temp.getRoot());
        var cfg = new Lwjgl3ApplicationConfiguration();
        cfg.setInitialVisible(false);
        cfg.disableAudio(true);
        cfg.setWindowedMode(160, 120);
        cfg.setPreferencesConfig(root.path(), Files.FileType.Absolute);
        cfg.setOpenGLEmulation(Lwjgl3ApplicationConfiguration.GLEmulation.GL30, 3, 3);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    fixture(root.child("pixscape-project"));
                    engine = new PixscapeEngine();
                    engine.loadProject(root);
                    engine.resize(160, 120);
                    ready();
                    scenario.run();
                } catch (Throwable ex) {
                    failure[0] = ex;
                } finally {
                    Gdx.app.exit();
                }
            }

            @Override
            public void dispose() {
                if (engine != null) {
                    engine.dispose();
                }
            }
        }, cfg);
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }
    }

    private static FileHandle resource(String path) {
        return Gdx.files.classpath("animation-api/" + path);
    }

    private static void fixture(FileHandle project) {
        resource("project.json").copyTo(project.child("project.json"));
        resource("animations.json").copyTo(project.child("animations.json"));
        resource("scene1.json").copyTo(project.child("scenes/scene1.json"));
        FileHandle atlas = project.child("atlases");
        atlas.mkdirs();
        Pixmap pixels = new Pixmap(128, 128, Pixmap.Format.RGBA8888);
        try {
            pixels.setColor(1, 1, 1, 1);
            pixels.fill();
            pixels.setColor(1, 0, 0, 1);
            pixels.fillRectangle(56, 0, 19, 17);
            pixels.setColor(0, 0, 1, 1);
            pixels.fillRectangle(36, 0, 4, 17);
            PixmapIO.writePNG(atlas.child("page.png"), pixels);
        } finally {
            pixels.dispose();
        }
        atlas.child("scene1.atlas").writeString("page.png\nsize:128,128\n"
                + "body__a1\nindex:0\nbounds:0,0,10,20\n"
                + "body__a1\nindex:1\nbounds:12,0,10,20\n"
                + "reach__a2\nindex:0\nbounds:24,0,10,20\n"
                + "reach__a2\nindex:1\nbounds:36,0,19,17\noffsets:4,3,30,24\n"
                + "reach__a2\nindex:2\nbounds:56,0,19,17\noffsets:4,3,30,24\n", false);
    }
}
