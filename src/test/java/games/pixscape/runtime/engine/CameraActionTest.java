package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.ActionTarget;
import games.pixscape.runtime.api.CameraAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.component.TiledLayerComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.Harness;
import games.pixscape.runtime.tiled.TiledProjection;
import org.junit.Test;

import java.lang.reflect.Proxy;

import static games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.asset;
import static games.pixscape.runtime.engine.PublicActionsTest.target;
import static org.junit.Assert.*;

public class CameraActionTest {
    @Test
    public void resolvedGridOriginAndCenterLimitsAreDifferentFromVisibleEdges() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var engine = h.engine;
            engine.resize(100, 40);
            var world = engine.getWorld();
            int id = world.create();
            world.getMapper(TransformComponent.class).create(id);
            var layer = world.getMapper(TiledLayerComponent.class).create(id);
            layer.projection = TiledProjection.ORTHO;
            layer.mapWidthCells = 10;
            layer.mapHeightCells = 8;
            layer.tileWidth = layer.tileHeight = 16;
            layer.chunkSize = 4;
            layer.originX = -120;
            layer.originY = 50;
            layer.data = layer.createLayerData();
            var c = engine.api().camera().zoom(1).boundsFromLayer(engine.api().tiled().requireEntityId(id).layer());
            Vector2 point = new Vector2(-500, 300);
            c.follow(point);
            assertEquals(-70, c.x(), 0);
            assertEquals(158, c.y(), 0);
            c.zoom(2);
            assertEquals(-40, c.x(), 0);
            assertEquals(138, c.y(), 0);
            engine.resize(400, 200);
            assertEquals(-40, c.x(), 0);
            assertEquals(114, c.y(), 0);
            c.centerBounds(-90, 50, 25, 100);
            assertEquals(-90, c.x(), 0);
            assertEquals(100, c.y(), 0);
            assertThrows(IllegalArgumentException.class, () -> c.zoom(0));
            assertEquals(2, c.zoom(), 0);
            assertEquals(-500, point.x, 0);
        }
    }

    @Test
    public void positionOwnsTheEntireTourButZoomDoesNot() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            h.engine.resize(200, 150);
            var a = h.engine.api().actions();
            Vector2 leader = new Vector2(30, 40);
            var c = h.engine.api().camera().follow(leader).offset(10, -5).deadZone(20, 10);
            leader.add(6, -8);
            c.sync();
            assertEquals(40, c.x(), 0);
            assertEquals(32, c.y(), 0);
            var tour = a.sequence(a.parallel(a.moveTo(100, 150, 1), a.zoomTo(.5f, 1)), a.delay(1));
            long token = a.start(c, tour);
            leader.set(200, 200);
            h.engine.update(.5f);
            assertEquals(70, c.x(), 0);
            assertEquals(.75f, c.zoom(), 0);
            h.engine.update(1);
            c.sync();
            assertTrue(a.isRunning(token));
            assertEquals(100, c.x(), 0);
            Vector2 next = new Vector2(333, 444);
            c.follow(next);
            assertEquals(100, c.x(), 0);
            h.engine.update(.5f);
            assertFalse(a.isRunning(token));
            assertEquals(333, c.x(), 0);
            a.start(c, a.zoomTo(1, 1));
            next.x = 80;
            h.engine.update(.5f);
            assertEquals(80, c.x(), 0);
            assertEquals(.75f, c.zoom(), 0);
            long old = a.start(c, tour);
            h.engine.update(.5f);
            long replacement = a.start(c, a.sequence(a.delay(1), a.moveTo(-2, -3, 1)));
            assertFalse(a.isRunning(old));
            h.engine.update(.5f);
            assertEquals(90, c.x(), 0);
            a.cancel(replacement);
            c.sync();
            assertEquals(80, c.x(), 0);
            a.start(c, tour);
            c.stopFollowing();
            h.engine.update(3);
            assertEquals(100, c.x(), 0);
            assertFalse(c.isFollowing());
        }
    }

    @Test
    public void shakeIsVisualBoundedAndReversible() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            h.engine.resize(80, 60);
            var view = h.engine.getCamera();
            var api = h.engine.api();
            var c = api.camera().centerBounds(0, 0, 100, 100).center(99, 50);
            var a = api.actions();
            long token = a.start(c, a.shake(12, 1));
            h.engine.update(.125f);
            assertEquals(99, c.x(), 0);
            assertEquals(50, c.y(), 0);
            assertEquals(100, view.position.x, 0);
            float shaken = view.position.y;
            assertNotEquals(50, shaken, 0);
            h.engine.update(0);
            c.sync();
            assertEquals(shaken, view.position.y, 0);
            a.cancel(token);
            assertEquals(99, view.position.x, 0);
            assertEquals(50, view.position.y, 0);
            a.start(c, a.shake(12, 1));
            h.engine.update(.125f);
            assertEquals(shaken, view.position.y, 0);
            h.engine.update(1);
            assertEquals(99, view.position.x, 0);
            assertEquals(50, view.position.y, 0);
            long active = a.start(c, a.parallel(a.shake(8, 1), a.zoomTo(.5f, 1)));
            h.engine.update(.25f);
            c.reset();
            assertFalse(a.isRunning(active));
            assertEquals(1, view.zoom, 0);
        }
    }

    @Test
    public void smoothedRampAdvancesOnceAcrossCadencesAndIgnoresPause() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            h.engine.resize(400, 200);
            var c = h.engine.api().camera();
            for (int hz : new int[]{30, 60, 120, 144}) {
                Vector2 goal = new Vector2();
                c.follow(goal).smoothing(Interpolation.sineOut, .25f);
                for (int i = 1; i <= hz; i++) {
                    goal.x = 100f * i / hz;
                    float before = c.x();
                    c.sync();
                    h.engine.update(0);
                    assertEquals(before, c.x(), 0);
                    h.engine.update(1f / hz);
                }
                assertEquals(100 - 25 * (1 - Math.exp(-4)), c.x(), .00002);
            }
        }
    }

    @Test
    public void smoothingEasesTheGapLeftByACanceledTour() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var target = new Vector2();
            var camera = h.engine.api().camera().follow(target).smoothing(Interpolation.sineOut, .5f);
            long token = a.start(camera, a.moveTo(100, 0, 1));
            h.engine.update(.5f);
            target.x = 150;
            a.cancel(token);
            camera.sync();
            assertEquals(50, camera.x(), 0);
            h.engine.update(.25f);
            assertEquals(50 + 100 * Interpolation.sineOut.apply(.5f), camera.x(), .0001f);
            h.engine.update(.25f);
            assertEquals(150, camera.x(), 0);
        }
    }

    private static final class FollowPoint implements ActionTarget.Point {
        Runnable onAlive;
        Runnable onX;
        Runnable onY;
        boolean live = true;
        float value = 1;

        @Override
        public boolean alive() {
            if (onAlive != null) {
                Runnable callback = onAlive;
                onAlive = null;
                boolean result = live;
                callback.run();
                return result;
            }
            return live;
        }

        @Override
        public float x() {
            if (onX != null) {
                onX.run();
            }
            return value;
        }

        @Override
        public float y() {
            if (onY != null) {
                onY.run();
            }
            return 2;
        }
    }

    @Test
    public void deadTargetCannotRemoveItsReplacement() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            FollowPoint first = new FollowPoint();
            Vector2 next = new Vector2(30, 40);
            CameraAPI camera = h.engine.api().camera().follow(first);
            first.live = false;
            first.onAlive = () -> {
                camera.follow(next);
                assertTrue(camera.isFollowing());
                assertEquals(30, camera.x(), 0);
            };
            assertTrue(camera.isFollowing());
            next.x = 45;
            camera.sync();
            assertEquals(45, camera.x(), 0);
            assertEquals(40, camera.y(), 0);
        }
    }

    @Test
    public void replacementDuringSyncOwnsItsFirstSampleAndTheNextUpdate() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            FollowPoint first = new FollowPoint();
            Vector2 next = new Vector2(30, 40);
            CameraAPI camera = h.engine.api().camera().follow(first);
            first.onAlive = () -> {
                camera.follow(next);
                next.x = 45;
            };
            camera.sync();
            assertEquals(30, camera.x(), 0);
            h.engine.update(.1f);
            assertEquals(45, camera.x(), 0);
            first.onAlive = camera::stopFollowing;
            camera.follow(first);
            assertFalse(camera.isFollowing());
        }
    }

    @Test
    public void queryingAnExpiredTargetDuringValidationAllowsTheNewFollow() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            FollowPoint first = new FollowPoint();
            CameraAPI camera = h.engine.api().camera().follow(first);
            first.live = false;
            FollowPoint next = new FollowPoint();
            next.value = 30;
            next.onAlive = () -> assertFalse(camera.isFollowing());
            camera.follow(next);
            assertTrue(camera.isFollowing());
            assertEquals(30, camera.x(), 0);
            next.value = 45;
            h.engine.update(.1f);
            assertEquals(45, camera.x(), 0);

            next.onX = () -> {
                next.live = false;
                assertFalse(camera.isFollowing());
            };
            next.value = 90;
            camera.sync();
            assertFalse(camera.isFollowing());
            assertEquals(45, camera.x(), 0);
        }
    }

    @Test
    public void aNewInstallationOfTheSamePointSurvivesItsOldLivenessResult() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            FollowPoint point = new FollowPoint();
            CameraAPI camera = h.engine.api().camera().follow(point);
            point.live = false;
            point.onAlive = () -> {
                point.live = true;
                camera.follow(point).offset(7, 0);
            };
            assertTrue(camera.isFollowing());
            point.value = 20;
            camera.sync();
            assertEquals(27, camera.x(), 0);
        }
    }

    @Test
    public void positionReadsCannotMixInstallationsOrUndoAnExplicitStop() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            FollowPoint point = new FollowPoint();
            CameraAPI camera = h.engine.api().camera().follow(point);
            Vector2 next = new Vector2(30, 40);
            point.onX = () -> camera.follow(next);
            camera.sync();
            assertEquals(30, camera.x(), 0);
            assertEquals(40, camera.y(), 0);
            point.onX = null;
            camera.follow(point);
            point.value = 9;
            point.onY = camera::stopFollowing;
            h.engine.update(.1f);
            assertFalse(camera.isFollowing());
            assertEquals(1, camera.x(), 0);
            point.onY = null;
            camera.follow(point);
            point.onAlive = camera::stopFollowing;
            camera.sync();
            assertFalse(camera.isFollowing());
        }
    }

    @Test
    public void replacementDuringInterpolationKeepsItsOwnCenter() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            Vector2 first = new Vector2(1, 2);
            Vector2 next = new Vector2(30, 40);
            CameraAPI camera = h.engine.api().camera().follow(first);
            camera.smoothing(new Interpolation() {
                @Override
                public float apply(float a) {
                    camera.follow(next);
                    return a;
                }
            }, 1);
            first.x = 10;
            h.engine.update(.1f);
            assertEquals(30, camera.x(), 0);
            assertEquals(40, camera.y(), 0);
            next.x = 45;
            h.engine.update(.1f);
            assertEquals(45, camera.x(), 0);
        }
    }

    @Test
    public void aDeadFollowTargetIsReleasedEvenBeforeAnotherFrame() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            class Point extends Vector2 implements games.pixscape.runtime.api.ActionTarget {
                boolean live = true;

                @Override
                public boolean alive() {
                    return live;
                }
            }
            Point point = new Point();
            point.set(5, 6);
            var camera = h.engine.api().camera().follow(point);
            point.live = false;
            assertFalse(camera.isFollowing());
            point.set(17, 18);
            point.live = true;
            h.engine.update(1);
            assertFalse(camera.isFollowing());
            assertEquals(5, camera.x(), 0);
            assertEquals(6, camera.y(), 0);
        }
    }

    @Test
    public void replacementDuringEntityReadKeepsItsOwnPose() throws Exception {
        assertEntityReplacement(false);
    }

    @Test
    public void losingTheOldEntityAnchorDoesNotCancelItsReplacement() throws Exception {
        assertEntityReplacement(true);
    }

    private static void assertEntityReplacement(boolean loseAnchor) throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef actor = target(h.engine, 17);
            h.frame(0);
            CameraAPI camera = h.engine.api().camera();
            Vector2 next = new Vector2(30, 40);
            boolean[] armed = {false};
            EntityRef first = (EntityRef) Proxy.newProxyInstance(EntityRef.class.getClassLoader(),
                    new Class<?>[]{EntityRef.class}, (proxy, method, args) -> {
                        if (armed[0] && method.getName().equals("transform")) {
                            armed[0] = false;
                            camera.follow(next);
                            if (loseAnchor) {
                                h.engine.getWorld().edit(actor.entityId()).remove(TransformComponent.class);
                            }
                        }
                        return method.invoke(actor, args);
                    });
            camera.follow(first);
            assertEquals(17, camera.x(), 0);
            armed[0] = true;
            h.engine.update(.5f);
            assertTrue(camera.isFollowing());
            assertEquals(30, h.engine.getCamera().position.x, 0);
            assertEquals(30, camera.x(), 0);
            next.x = 45;
            h.engine.update(.5f);
            assertEquals(45, camera.x(), 0);
            assertEquals(45, h.engine.getCamera().position.x, 0);
        }
    }

    @Test
    public void sceneRetirementDuringValidationStillRejectsFollowOnTheOldCamera() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            CameraAPI old = h.engine.api().camera();
            FollowPoint point = new FollowPoint();
            point.onAlive = h::ready;
            assertThrows(IllegalStateException.class, () -> old.follow(point));
            assertFalse(old.alive());
            assertFalse(h.engine.api().camera().isFollowing());
        }
    }

    @Test
    public void retirementAndRecyclingNeverAdoptAnotherTargetOrCamera() throws Exception {
        try (Harness h = new Harness(asset()); Harness other = new Harness(asset())) {
            assertThrows(IllegalStateException.class, () -> h.engine.api().camera());
            h.ready();
            other.ready();
            var actor = target(h.engine, 17);
            h.frame(0);
            var c = h.engine.api().camera().follow(actor);
            var a = h.engine.api().actions();
            var second = other.engine.api().camera().center(2, 5);
            assertThrows(IllegalArgumentException.class, () -> a.start(second, a.zoomTo(3, 1)));
            assertThrows(IllegalArgumentException.class, () -> second.follow(actor));
            actor.remove();
            h.engine.render();
            assertEquals(actor.entityId(), target(h.engine, 23).entityId());
            h.engine.update(.5f);
            assertFalse(c.isFollowing());
            assertEquals(17, c.x(), 0);
            c.follow(new Vector2(5, 6));
            long tour = a.start(c, a.moveTo(70, 50, 1));
            h.ready();
            assertFalse(c.alive());
            assertFalse(c.isFollowing());
            assertFalse(a.isRunning(tour));
            assertThrows(IllegalStateException.class, c::sync);
            assertNotSame(c, h.engine.api().camera());
            assertEquals(2, second.x(), 0);
        }
    }

    @Test
    public void preparedUpdatesDoNotAllocate() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            h.engine.resize(100, 80);
            var count = new AllocationCounter();
            Vector2 point = new Vector2();
            var a = h.engine.api().actions();
            a.reserve(8);
            long before = count.bytes();
            CameraAPI camera = h.engine.api().camera().follow(point);
            long follow = count.bytes() - before;
            before = count.bytes();
            var animated = a.parallel(a.moveTo(100, 100, .25f), a.zoomTo(1.2f, .25f), a.shake(3, .25f));
            long plan = count.bytes() - before;
            System.out.println("Camera preparation bytes follow=" + follow + " tour=" + plan);
            for (int mode = 0; mode < 4; mode++) {
                camera.reset();
                camera.follow(point);
                if (mode == 1) {
                    camera.smoothing(Interpolation.sineOut, .25f);
                } else if (mode == 2) {
                    camera.bounds(0, 0, 200, 200);
                }
                var action = mode == 3 ? animated : null;
                run(h.engine, camera, point, action, 30000);
                before = count.bytes();
                run(h.engine, camera, point, action, 10000);
                long allocated = count.bytes() - before;
                System.out.println("Camera bytes mode=" + mode + " 10000 steps=" + allocated);
                assertEquals(0, allocated);
            }
        }
    }

    private static void run(PixscapeEngine engine, CameraAPI c, Vector2 point, ActionDefinition plan, int count) {
        var a = engine.api().actions();
        for (int i = 0; i < count; i++) {
            point.set(i % 250, i % 200);
            if (plan != null && i % 16 == 0) {
                a.start(c, plan);
            }
            c.sync();
            engine.update(1f / 60);
        }
    }
}
