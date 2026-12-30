package games.pixscape.runtime.engine;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.BSpline;
import com.badlogic.gdx.math.Bezier;
import com.badlogic.gdx.math.CatmullRomSpline;
import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.api.ActionTarget;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.component.EntityIndexComponent;
import games.pixscape.runtime.component.GameObjectComponent;
import games.pixscape.runtime.component.GameObjectMemberComponent;
import games.pixscape.runtime.component.TiledMapComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.api.ActionsAPI.FloatSetter;
import games.pixscape.runtime.api.Arc;
import games.pixscape.runtime.api.Motion.Space;
import games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.Harness;
import org.junit.Test;

import static games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.asset;
import static games.pixscape.runtime.engine.PublicActionsTest.target;
import static org.junit.Assert.*;

public class MotionActionTest {
    static class Pose implements ActionTarget.Pose {
        float x = 14f;
        float sy = 3f;

        @Override
        public float x() {
            return x;
        }

        @Override
        public float y() {
            return 9f;
        }

        @Override
        public int layer() {
            return 0;
        }

        @Override
        public float originX() {
            return 0f;
        }

        @Override
        public float originY() {
            return 0f;
        }

        @Override
        public float rotationRad() {
            return 0.75f;
        }

        @Override
        public float scaleX() {
            return 2f;
        }

        @Override
        public float scaleY() {
            return sy;
        }
    }

    private static EntityRef root(PixscapeEngine engine) {
        EntityRef root = target(engine, 1);
        engine.getWorld().getMapper(GameObjectComponent.class).create(root.entityId());
        engine.getWorld().getMapper(EntityIndexComponent.class).create(root.entityId());
        return root;
    }

    @Test
    public void forbiddenInheritedScaleRejectsTheEntireSampleOnUpdateAndSync() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = root(h.engine);
            var independent = new Vector2();
            var follow = a.follow(new Pose()).inherit(true, true);
            for (boolean immediate : new boolean[]{false, true}) {
                independent.setZero();
                a.start(independent, a.moveTo(20, 0, 1));
                long token = a.start(mobile, follow);
                if (immediate) {
                    assertFalse(a.sync(token));
                }
                h.engine.update(.5f);
                assertFalse(a.isRunning(token));
                assertEquals(10, independent.x, 0);
                assertEquals(1, mobile.transform().x(), 0);
                assertEquals(0, mobile.transform().y(), 0);
                assertEquals(0, mobile.transform().rotationRad(), 0);
                assertEquals(1, mobile.transform().scaleX(), 0);
                assertEquals(1, mobile.transform().scaleY(), 0);
            }
        }
    }

    @Test
    public void followsOnlySelectedChannelsAndKeepsTheLastValidPose() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = root(h.engine);
            var pose = new Pose();
            assertTrue(a.sync(a.start(mobile, a.follow(pose).inherit(true, false))));
            assertEquals(14, mobile.transform().x(), 0);
            assertEquals(.75f, mobile.transform().rotationRad(), 0);
            assertEquals(1, mobile.transform().scaleY(), 0);
            pose.x = 23;
            pose.sy = 2;
            long token = a.start(mobile, a.follow(pose).inherit(true, true));
            h.engine.update(.5f);
            assertTrue(a.isRunning(token));
            assertEquals(23, mobile.transform().x(), 0);
            assertEquals(9, mobile.transform().y(), 0);
            assertEquals(2, mobile.transform().scaleX(), 0);
            assertEquals(2, mobile.transform().scaleY(), 0);
            pose.x = 45;
            pose.sy = 3;
            assertFalse(a.sync(token));
            assertEquals(23, mobile.transform().x(), 0);
            assertEquals(2, mobile.transform().scaleY(), 0);
        }
    }

    @Test
    public void sourceCanCancelDuringSamplingAndCannotBeReadAfterPublication() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = root(h.engine);
            long[] token = {0};
            Pose pose = new Pose() {
                @Override
                public float scaleY() {
                    a.cancel(token[0]);
                    return 2;
                }
            };
            token[0] = a.start(mobile, a.follow(pose).inherit(true, true));
            assertFalse(a.sync(token[0]));
            assertEquals(1, mobile.transform().x(), 0);
            assertEquals(0, mobile.transform().rotationRad(), 0);
        }
    }

    @Test
    public void forbiddenHeadingDoesNotMoveATranslationOnlyMap() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = target(h.engine, 1);
            h.engine.getWorld().getMapper(TiledMapComponent.class).create(mobile.entityId());
            long token = a.start(mobile, a.follow(new Vector2(1, 10)).faceDirection(0));
            assertFalse(a.sync(token));
            assertFalse(a.isRunning(token));
            assertEquals(0, mobile.transform().y(), 0);
        }
    }

    @Test
    public void canceledLayerReadDoesNotUseTheReplacementClock() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = root(h.engine);
            long[] token = new long[2];
            Pose pose = new Pose() {
                @Override
                public int layer() {
                    a.cancel(token[0]);
                    token[1] = a.start(mobile, a.delay(1));
                    return 42;
                }
            };
            token[0] = a.start(mobile, a.follow(pose));
            assertFalse(a.sync(token[0]));
            assertTrue(a.isRunning(token[1]));
            assertEquals(1, mobile.transform().x(), 0);
        }
    }

    @Test
    public void scaleOnlySampleCannotRecreateALostTransform() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = root(h.engine);
            var transforms = h.engine.getWorld().getMapper(TransformComponent.class);
            Pose pose = new Pose() {
                @Override
                public float scaleY() {
                    transforms.remove(mobile.entityId());
                    return 2;
                }
            };
            mobile.transform().setPosition(pose.x(), pose.y());
            long token = a.start(mobile, a.follow(pose).inherit(false, true));
            assertFalse(a.sync(token));
            assertFalse(a.isRunning(token));
            assertFalse(transforms.has(mobile.entityId()));
        }
    }

    private static Harness visualHierarchy() throws Exception {
        var definition = asset();
        definition.entities.removeRange(1, 3);
        definition.joints.clear();
        return new Harness(definition);
    }

    @Test
    public void overflowingEntityImageOffsetRejectsOnlyThisFollow() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = target(h.engine, 1);
            var source = target(h.engine, 10);
            source.transform().setOrigin(-Float.MAX_VALUE, 0);
            var follow = a.follow(source).imagePoint(Float.MAX_VALUE, 0).inherit(true, true);
            long token = a.start(mobile, follow);
            Vector2 other = new Vector2();
            a.start(other, a.moveTo(20, 0, 1));
            h.engine.update(.5f);
            assertFalse(a.isRunning(token));
            assertEquals(1, mobile.transform().x(), 0);
            assertEquals(10, other.x, 0);
            assertFalse(a.sync(a.start(mobile, follow)));
            assertEquals(1, mobile.transform().x(), 0);
            h.engine.update(.5f);
            assertEquals(20, other.x, 0);
        }
    }

    @Test
    public void rejectedActorHeadingCannotPublishAPartialMove() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            Actor actor = new Actor();
            long token = a.start(actor, a.moveTo(new Vector2(10, 0)).faceDirection(Float.MAX_VALUE));
            h.engine.update(.5f);
            assertFalse(a.isRunning(token));
            assertEquals(0, actor.getX(), 0);
            assertEquals(0, actor.getRotation(), 0);
        }
    }

    @Test
    public void cancelDuringTurnCaptureCannotRotateAfterSlotReuse() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            long[] token = new long[2];
            Actor actor = new Actor() {
                @Override
                public float getRotation() {
                    a.cancel(token[0]);
                    token[1] = a.start(this, a.delay(1));
                    return 0;
                }

                @Override
                public void setRotation(float degrees) {
                    fail("Turn was canceled");
                }
            };
            token[0] = a.start(actor, a.rotateTowards(new Vector2(0, 10), 1));
            h.engine.update(.5f);
            assertFalse(a.isRunning(token[0]));
            assertTrue(a.isRunning(token[1]));
        }
    }

    @Test
    public void smoothingCannotMixTwoEntitySamples() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = target(h.engine, 1);
            var source = target(h.engine, 10);
            source.transform().setScale(2).setRotationRad(.25f);
            Interpolation curve = new Interpolation() {
                @Override
                public float apply(float progress) {
                    source.transform().setPosition(30, 0).setScale(3).setRotationRad(.5f);
                    return 1f;
                }
            };
            long token = a.start(mobile, a.follow(source).inherit(true, true).smoothing(curve, 1));
            h.engine.update(.5f);
            assertTrue(a.isRunning(token));
            assertEquals(30, source.transform().x(), 0);
            assertEquals(10, mobile.transform().x(), 0);
            assertEquals(2, mobile.transform().scaleX(), .0001f);
            assertEquals(2, mobile.transform().scaleY(), .0001f);
            assertEquals(.25f, mobile.transform().rotationRad(), .001f);
        }
    }

    @Test
    public void parentedReflectionKeepsPublishedAxisAngleAndLengths() throws Exception {
        try (Harness h = visualHierarchy()) {
            h.ready();
            var instance = h.spawn();
            var source = instance.requireMember("visualOnly");
            instance.root().transform().setRotationRad(.3f).setScale(2);
            source.transform().setPosition(5, 6).setScale(-2, 3);
            h.frame(0);
            var mobile = target(h.engine, 1);
            h.engine.getWorld().getMapper(EntityIndexComponent.class).create(mobile.entityId()).layerIndex =
                    source.renderOrder().layerIndex();
            var position = source.transform().origin(new Vector2());
            var axis = source.transform().localVectorToWorld(1, 0, new Vector2());
            var a = h.engine.api().actions();
            assertTrue(a.sync(a.start(mobile, a.follow(source).inherit(true, true))));
            assertEquals(position.x, mobile.transform().x(), .0001f);
            assertEquals(position.y, mobile.transform().y(), .0001f);
            assertEquals(axis.angleRad(), mobile.transform().rotationRad(), .0001f);
            assertEquals(4, mobile.transform().scaleX(), .0001f);
            assertEquals(6, mobile.transform().scaleY(), .0001f);
        }
    }

    @Test
    public void scaleCheckDoesNotHideAnInvalidHierarchy() throws Exception {
        try (Harness h = visualHierarchy()) {
            h.ready();
            var instance = h.spawn();
            var mobile = instance.root();
            h.barrier();
            var member = h.engine.getWorld().getMapper(GameObjectMemberComponent.class)
                    .get(instance.requireMember("visualOnly").entityId());
            var a = h.engine.api().actions();
            Pose pose = new Pose();
            pose.sy = 2;
            long token = a.start(mobile, a.follow(pose).inherit(false, true));
            int parent = member.parentStableId;
            try {
                member.parentStableId = Integer.MAX_VALUE;
                var error = assertThrows(IllegalArgumentException.class, () -> a.sync(token));
                assertTrue(error.toString(), error.getMessage().contains(String.valueOf(Integer.MAX_VALUE)));
                assertFalse(a.isRunning(token));
                assertEquals(100, mobile.transform().x(), 0);
            } finally {
                member.parentStableId = parent;
            }
        }
    }

    @Test
    public void invalidPointIsRejectedBeforeLayerConversion() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = root(h.engine);
            var independent = new Vector2();
            Pose pose = new Pose() {
                @Override
                public int layer() {
                    return 42;
                }
            };
            pose.x = Float.NaN;
            long token = a.start(mobile, a.follow(pose).inherit(true, false));
            a.start(independent, a.moveTo(20, 0, 1));
            h.engine.update(.5f);
            assertFalse(a.isRunning(token));
            assertEquals(1, mobile.transform().x(), 0);
            assertEquals(10, independent.x, 0);
        }
    }

    @Test
    public void followDoesNotSwallowUnexpectedPoseFailures() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = root(h.engine);
            var failure = new IllegalStateException("pose invariant");
            Pose broken = new Pose() {
                @Override
                public float rotationRad() {
                    throw failure;
                }
            };
            long token = a.start(mobile, a.follow(broken).inherit(true, false));
            assertSame(failure, assertThrows(IllegalStateException.class, () -> a.sync(token)));
            assertFalse(a.isRunning(token));
            assertEquals(1, mobile.transform().x(), 0);
        }
    }

    @Test
    public void imageAnchorAndInheritanceReadTheSameAxesOnce() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = root(h.engine);
            Pose pose = new Pose() {
                int reads;

                @Override
                public float scaleY() {
                    return ++reads == 1 ? 2f : 3f;
                }
            };
            assertTrue(a.sync(a.start(mobile, a.follow(pose).imagePoint(1, 2).inherit(true, true))));
            assertEquals(2, mobile.transform().scaleY(), 0);
            assertEquals(.75f, mobile.transform().rotationRad(), 0);
        }
    }

    @Test
    public void inheritedFollowReusesThePreparedExecution() throws Exception {
        try (Harness h = visualHierarchy()) {
            h.ready();
            var a = h.engine.api().actions();
            var mobile = h.spawn().root();
            h.barrier();
            Pose pose = new Pose();
            pose.sy = 2;
            long token = a.start(mobile, a.follow(pose).inherit(true, true));
            AllocationCounter counter = new AllocationCounter();
            for (int i = 0; i < 50; i++) {
                followSteps(h.engine, pose, counter);
            }
            long allocated = followSteps(h.engine, pose, counter);
            System.out.println("Inherited follow bytes for 10000 updates=" + allocated);
            assertTrue(a.isRunning(token));
            assertEquals(9999, mobile.transform().x(), 0);
            assertEquals(0, allocated);
        }
    }

    private static long followSteps(PixscapeEngine engine, Pose pose, AllocationCounter counter) {
        long start = counter.bytes();
        for (int i = 0; i < 10000; i++) {
            pose.x = i;
            engine.update(1f / 60f);
        }
        return counter.bytes() - start;
    }

    private static class Point implements ActionTarget.Point {
        float x, y;
        boolean alive = true;

        @Override public float x() { return x; }
        @Override public float y() { return y; }
        @Override public boolean alive() { return alive; }
    }

    private static final class Mobile extends Point implements ActionTarget.Position {
        @Override public void setPosition(float x, float y) {
            this.x = x;
            this.y = y;
        }
    }

    @Test
    public void snapshotWaitsForPositiveTimeAndLivePursuitSamplesUntilArrival() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            Point destination = new Point();
            Mobile snapshot = new Mobile();
            Vector2 homing = new Vector2();
            var sequence = a.sequence(a.delay(1), a.moveTo(destination).duration(2));
            long first = a.start(snapshot, sequence);
            long second = a.start(homing, a.homeTo(destination).duration(3));
            destination.x = 6;
            h.engine.update(1);
            assertEquals(2, homing.x, .0001f);
            destination.x = 10;
            h.engine.update(0);
            h.engine.update(1);
            assertEquals(5, snapshot.x, 0);
            destination.x = 20;
            h.engine.update(1);
            assertEquals(10, snapshot.x, 0);
            assertEquals(20, homing.x, 0);
            assertFalse(a.isRunning(first));
            assertFalse(a.isRunning(second));
            a.start(snapshot, a.moveTo(destination).speed(5));
            h.engine.update(1);
            destination.alive = false;
            h.engine.update(1);
            assertEquals(20, snapshot.x, 0);
        }
    }

    @Test
    public void evenAnInstantSnapshotWaitsForItsOwnPositiveStep() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            Vector2 point = new Vector2(), goal = new Vector2(3, 5);
            a.start(point, a.sequence(a.delay(1), a.moveTo(goal).duration(0)));
            h.engine.update(1);
            assertTrue(point.isZero());
            goal.set(8, 2);
            h.engine.update(.01f);
            assertEquals(goal, point);
        }
    }

    @Test
    public void radiusConsumesOnlyTravelTimeAndLostIncarnationsNeverCredit() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var end = target(h.engine, 12);
            h.frame(0);
            Vector2 v = new Vector2();
            int[] hits = {0};
            var shot = a.sequence(a.homeTo(end).speed(5).arrivalRadius(2), a.run(() -> hits[0]++), a.moveBy(0, 4, 1));
            a.start(v, shot);
            h.engine.update(2.5f);
            assertEquals(new Vector2(10, 2), v);
            assertEquals(1, hits[0]);
            h.engine.update(1);
            v.set(11, 0);
            a.start(v, shot);
            h.engine.update(.5f);
            assertEquals(new Vector2(11, 2), v);
            assertEquals(2, hits[0]);
            v.setZero();
            long lost = a.start(v, shot);
            h.engine.update(.1f);
            end.remove();
            h.engine.render();
            var other = target(h.engine, 1);
            assertEquals(end.entityId(), other.entityId());
            h.engine.update(100);
            assertFalse(a.isRunning(lost));
            assertEquals(2, hits[0]);
            assertEquals(.5f, v.x, .00001f);
            long running = a.start(v, a.forever(a.homeTo(other).speed(1)));
            h.engine.update(20);
            assertTrue(a.isRunning(running));
            h.ready();
            assertFalse(a.isRunning(running));
        }
    }

    @Test
    public void identitiesChannelsAndCallbacksStayIndependent() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            Vector2 left = new Vector2(), right = new Vector2(), goal = new Vector2(12, 0);
            var shared = a.homeTo(goal).speed(2);
            long first = a.start(left, shared);
            h.engine.update(.5f);
            right.set(left);
            long second = a.start(right, shared);
            assertThrows(IllegalArgumentException.class, () -> a.start(left, shared.faceDirection()));
            assertThrows(IllegalArgumentException.class, () -> a.parallel(shared.faceDirection(), a.rotateToRad(1, 1)));
            assertTrue(a.isRunning(first));
            float[] light = {0};
            FloatSetter setter = value -> light[0] = value;
            var ramp = a.interpolate(.2f, 1, 2, Interpolation.sine, setter);
            assertThrows(IllegalArgumentException.class, () -> a.parallel(ramp, a.sequence(a.delay(1), ramp)));
            long prior = a.start(ramp);
            long[] nested = {0};
            long token = a.start(a.sequence(ramp, a.run(() -> {
                a.cancel(second);
                nested[0] = a.start(left, a.moveBy(1, 0, 0));
            })));
            assertFalse(a.isRunning(prior));
            h.engine.update(1);
            assertEquals(.6f, light[0], .0001f);
            h.engine.update(3);
            assertFalse(a.isRunning(token));
            assertFalse(a.isRunning(second));
            assertTrue(a.isRunning(nested[0]));
            assertEquals(9, left.x, 0);
            h.engine.update(0);
            assertEquals(9, left.x, 0);
            h.engine.update(1);
            assertEquals(10, left.x, 0);
        }
    }

    @Test
    public void scene2dUsesDegreesAndShortestTurnsAndRestoresBothScales() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            Actor actor = new Actor();
            Group group = new Group();
            group.addActor(actor);
            actor.setRotation(170);
            Vector2 point = new Vector2(1, 0).setAngleDeg(-170);
            a.start(actor, a.rotateTowards(point, 10 * MathUtils.degreesToRadians));
            h.engine.update(1);
            assertEquals(180, actor.getRotation(), .001f);
            h.engine.update(2);
            assertEquals(-170, actor.getRotation(), .001f);
            a.start(actor, a.face(new Vector2()));
            h.engine.update(.5f);
            assertEquals(-170, actor.getRotation(), .001f);
            a.start(actor, a.homeTo(new Vector2(0, 10)).speed(4).faceDirection(-MathUtils.PI / 2));
            h.engine.update(.5f);
            assertEquals(0, actor.getRotation(), .001f);
            assertEquals(2, actor.getY(), 0);
            actor.setScale(2, 3);
            Color tint = new Color(.2f, .3f, .4f, .5f);
            var plan = a.parallel(a.tintTo(tint, 1), a.pulse(2, 1));
            assertThrows(IllegalArgumentException.class, () -> a.parallel(plan, a.fadeIn(1)));
            a.start(actor, plan);
            h.engine.update(.5f);
            assertEquals(4, actor.getScaleX(), 0);
            assertEquals(6, actor.getScaleY(), 0);
            assertEquals(.75f, actor.getColor().a, 0);
            assertEquals(.5f, tint.a, 0);
            h.engine.update(.5f);
            assertEquals(2, actor.getScaleX(), 0);
            assertEquals(3, actor.getScaleY(), 0);
            assertEquals(tint, actor.getColor());
            long track = a.start(actor, a.follow(point));
            actor.remove();
            h.engine.update(1);
            assertFalse(a.isRunning(track));
            group.addActor(actor);
            a.start(actor, a.remove());
            h.engine.update(1);
            assertNull(actor.getParent());
        }
    }

    @Test
    public void movingCentersAndAbsoluteTimeStayStableAcrossCadences() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            Vector2 center = new Vector2(10, 5);
            Vector2[] orbs = {new Vector2(), new Vector2(), new Vector2()};
            var orbit = a.orbitAround(center).radius(120, 50).period(2);
            for (int i = 0; i < orbs.length; i++) {
                a.start(orbs[i], orbit.startAngleRad(MathUtils.PI2 * i / 3).forever());
            }
            center.set(30, 20);
            h.engine.update(6.5f);
            assertEquals(70, orbs[0].y, .0001f);
            assertEquals(90, orbs[0].x + orbs[1].x + orbs[2].x, .0001f);
            float reference = 0;
            for (int hz : new int[]{30, 60, 120, 144}) {
                Vector2 v = new Vector2(), leader = new Vector2(5, 0);
                long id = a.start(v, a.follow(leader).offset(1, 0).smoothing(Interpolation.sineOut, .25f));
                h.engine.update(.125f);
                assertEquals(6 * Interpolation.sineOut.apply(.5f), v.x, .0001f);
                for (int i = 1; i <= hz; i++) {
                    leader.x = 5f + 100f * i / hz;
                    h.engine.update(1f / hz);
                }
                if (hz == 30) {
                    reference = v.x;
                }
                assertEquals(reference, v.x, .00002f);
                a.cancel(id);
            }
        }
    }

    @Test
    public void arcUsesLiveOrFrozenEndpointsAndSharedShape() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            Vector2 end = new Vector2(400, 0), v = new Vector2(), frozen = new Vector2();
            var shape = Arc.proportional(.2f, 90);
            var arc = a.arcTo(end, Space.WORLD, shape).duration(2, Interpolation.pow2In);
            a.start(v, arc);
            a.start(frozen, arc.fixedDestination());
            h.engine.update(.5f);
            end.x = 600;
            h.engine.update(.5f);
            assertEquals(new Vector2(150, 67.5f), v);
            assertEquals(new Vector2(100, 60), frozen);
            h.engine.update(2);
            assertEquals(end, v);
            assertEquals(400, frozen.x, 0);
        }
    }

    @Test
    public void constantSpeedMatchesIndependentIntegrationOfACurvedCubic() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var curve = new Bezier<>(new Vector2(), new Vector2(), new Vector2(0, 400), new Vector2(1000, 0));
            Vector2 point = new Vector2();
            a.start(point, a.followPath(curve).speed(1000));
            double max = 0;
            for (int step = 1; step <= 100; step++) {
                h.engine.update(.01f);
                // x(t) = 1000 t^3. Recover t and integrate |P'(t)| by the midpoint rule.
                double dt = Math.cbrt(point.x / 1000.0) / 8192;
                double length = 0;
                for (int i = 0; i < 8192; i++) {
                    double t = (i + .5) * dt;
                    length += dt * Math.hypot(3000 * t * t, 2400 * t - 3600 * t * t);
                }
                max = Math.max(max, Math.abs(length - step * 10));
            }
            System.out.println("Curved cubic max distance error = " + max);
            assertTrue(max < .002);
        }
    }

    @Test
    public void pathsSeparateDistanceFromTimeAndIncludeDegenerateEndpoints() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var a = h.engine.api().actions();
            var path = new Bezier<>(new Vector2(), new Vector2(), new Vector2(), new Vector2(1000, 0));
            Vector2 timed = new Vector2(), linear = new Vector2();
            var plan = a.followPath(path, 1);
            a.start(timed, plan);
            a.start(linear, plan.speed(1000));
            float max = 0;
            for (int i = 1; i <= 100; i++) {
                h.engine.update(.01f);
                max = Math.max(max, Math.abs(linear.x - 10 * i));
                if (i == 50) {
                    assertEquals(125, timed.x, .0001f);
                }
            }
            assertEquals(1000, linear.x, 0);
            System.out.println("Nonuniform cubic max distance error = " + max);
            assertTrue(max < .001f);
            Vector2 p = new Vector2(3, 5);
            a.start(timed, a.followPath(new Bezier<>(p, p), 1).speed(1));
            h.engine.update(.1f);
            assertEquals(p, timed);
            Vector2[] points = {p, new Vector2(20, 1), new Vector2(40, 4), new Vector2(80, 5)};
            var spline = new BSpline<>(points, 3, false);
            var catmull = new CatmullRomSpline<>(points, false);
            a.start(timed, a.followPath(spline, 1));
            a.start(linear, a.followPath(catmull, 1).speed(100));
            h.engine.update(10);
            assertEquals(spline.valueAt(new Vector2(), 1), timed);
            assertEquals(catmull.valueAt(new Vector2(), 1), linear);
        }
    }
}
