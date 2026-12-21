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
import games.pixscape.runtime.api.ActionTarget;
import games.pixscape.runtime.api.ActionsAPI.FloatSetter;
import games.pixscape.runtime.api.Arc;
import games.pixscape.runtime.api.Motion.Space;
import games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.Harness;
import org.junit.Test;

import static games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.asset;
import static games.pixscape.runtime.engine.PublicActionsTest.target;
import static org.junit.Assert.*;

public class MotionActionTest {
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
