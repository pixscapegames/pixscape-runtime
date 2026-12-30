package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.api.ActionTarget;
import games.pixscape.runtime.api.ActionsAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.ParticleSource;
import games.pixscape.runtime.component.LayerComponent;
import games.pixscape.runtime.component.ParticleEmitterComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.Harness;
import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.particle.ParticleEffectPool;
import games.pixscape.runtime.system.ParticlePoolFixture;
import games.pixscape.runtime.system.RenderParticleSyncSystem;
import org.junit.Test;

import static games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.asset;
import static org.junit.Assert.*;

public class ParticleActionTest {
    private static class Loans extends ParticleEffectPool {
        int returns;

        Loans() {
            super(new ParticleEffect(), 0, 8);
        }

        @Override public void free(PooledEffect effect) {
            returns++;
            super.free(effect);
        }
    }

    private ParticleSource prepare(Harness h, Loans loans) throws Exception {
        h.ready();
        var world = h.engine.getWorld();
        ParticlePoolFixture.put(world.getSystem(RenderParticleSyncSystem.class), "a", "test.p", loans);
        world.getMapper(LayerComponent.class).create(world.create()).layerIndex = 42;
        h.barrier();
        return h.engine.api().particles().createSource("test.p").layer(42).loop(true);
    }

    @Test
    public void rejectedDegreeConversionLeavesOtherActionsRunning() throws Exception {
        try (Harness h = new Harness(asset())) {
            ParticleSource source = prepare(h, new Loans());
            long emission = source.play(1, 2);
            var a = h.engine.api().actions();
            var point = new Vector2();
            long token = a.start(source, emission, a.rotateToRad(Float.MAX_VALUE, 0));
            a.start(point, a.moveTo(20, 0, 1));
            h.engine.update(.5f);
            assertFalse(a.isRunning(token));
            assertTrue(source.isActive(emission));
            assertEquals(10, point.x, 0);
        }
    }

    @Test
    public void emissionMustKeepBothCapabilitiesThroughPublication() throws Exception {
        try (Harness h = new Harness(asset())) {
            ParticleSource source = prepare(h, new Loans());
            var a = h.engine.api().actions();
            var world = h.engine.getWorld();
            long emission = source.play(1, 2);
            int id = source.entityId(emission);
            var position = world.getMapper(TransformComponent.class).get(id);
            MotionActionTest.Pose pose = new MotionActionTest.Pose() {
                @Override
                public int layer() {
                    world.getMapper(ParticleEmitterComponent.class).remove(id);
                    return 42;
                }
            };
            long token = a.start(source, emission, a.follow(pose).inherit(true, true));
            assertFalse(a.sync(token));
            assertFalse(a.isRunning(token));
            assertEquals(1, position.x, 0);
            assertEquals(2, position.y, 0);

            long other = source.play(3, 4);
            long next = a.start(source, other, a.follow(new Vector2(8, 9)));
            world.getMapper(TransformComponent.class).remove(source.entityId(other));
            assertFalse(a.sync(next));
            assertFalse(a.isRunning(next));
        }
    }

    @Test
    public void inheritedDirectionMustFitDegreesBeforeMovingAnEmission() throws Exception {
        try (Harness h = new Harness(asset())) {
            ParticleSource source = prepare(h, new Loans());
            long emission = source.play(1, 2);
            EntityRef mobile = h.engine.api().entities().requireEntityId(source.entityId(emission));
            var a = h.engine.api().actions();
            MotionActionTest.Pose pose = new MotionActionTest.Pose() {
                @Override
                public float rotationRad() {
                    return Float.MAX_VALUE;
                }

                @Override
                public int layer() {
                    return 42;
                }
            };
            long token = a.start(source, emission, a.follow(pose).inherit(true, false));
            assertFalse(a.sync(token));
            assertFalse(a.isRunning(token));
            assertTrue(source.isActive(emission));
            assertEquals(1, mobile.transform().x(), 0);
            assertEquals(2, mobile.transform().y(), 0);
        }
    }

    @Test
    public void shortcutSamplesBeforePublicationAndOwnsOnlyItsFollow() throws Exception {
        try (Harness h = new Harness(asset())) {
            ParticleSource source = prepare(h, new Loans());
            ActionsAPI a = h.engine.api().actions();
            Vector2 point = new Vector2(11, 12);
            long first = source.playFollowing(a.follow(point).offset(1, 0));
            long second = source.playFollowing(a.follow(point).offset(5, 0));
            EntityRef left = h.engine.api().entities().requireEntityId(source.entityId(first));
            EntityRef right = h.engine.api().entities().requireEntityId(source.entityId(second));
            assertEquals(12, left.transform().x(), 0);
            assertEquals(16, right.transform().x(), 0);
            h.frame(0);
            long timer = a.start(source, first, a.delay(2));
            source.cancelFollow(first);
            point.x = 20;
            assertFalse(source.sync(first));
            assertTrue(source.sync(second));
            assertTrue(a.isRunning(timer));
            assertEquals(12, left.transform().x(), 0);
            assertEquals(25, right.transform().x(), 0);
            long replacement = a.start(source, second, a.moveTo(50, 0, 1));
            source.cancelFollow(second);
            assertFalse(source.sync(second));
            assertTrue(a.isRunning(replacement));
            source.complete(first);
            assertFalse(a.isRunning(timer));
            assertTrue(source.isActive(first));
            h.engine.update(1);
            assertEquals(50, right.transform().x(), 0);
        }
    }

    @Test
    public void directSampleCanLoseItsFollowOrEmissionDuringARead() throws Exception {
        try (Harness h = new Harness(asset())) {
            ParticleSource source = prepare(h, new Loans());
            ActionsAPI actions = h.engine.api().actions();
            class Point implements ActionTarget.Point {
                long token;
                int reads;
                boolean cancel, remove;

                public float x() {
                    reads++;
                    if (cancel) {
                        source.cancelFollow(token);
                    }
                    if (remove) {
                        source.remove(token);
                    }
                    return reads;
                }

                public float y() {
                    return 2;
                }
            }
            Point point = new Point();
            point.token = source.playFollowing(actions.follow(point));
            h.frame(0);
            assertTrue(source.sync(point.token));
            int samples = point.reads;
            h.frame(.1f);
            assertEquals(samples, point.reads);
            point.cancel = true;
            assertFalse(source.sync(point.token));
            assertTrue(source.isActive(point.token));
            source.remove(point.token);
            point.cancel = false;
            point.token = source.playFollowing(actions.follow(point));
            point.remove = true;
            assertFalse(source.sync(point.token));
            h.frame(0);
            assertFalse(source.isActive(point.token));
            long next = source.playFollowing(actions.follow(new Vector2(1, 2)));
            assertFalse(source.sync(point.token));
            assertTrue(source.sync(next));
        }
    }

    @Test
    public void failedFirstSampleDiscardsOnlyThePartialEmission() throws Exception {
        try (Harness h = new Harness(asset())) {
            ParticleSource source = prepare(h, new Loans());
            ActionsAPI a = h.engine.api().actions();
            Vector2 point = new Vector2(4, 9);
            long current = source.playFollowing(a.follow(point));
            h.frame(0);
            var ids = h.engine.getWorld().getAspectSubscriptionManager()
                    .get(com.artemis.Aspect.all(games.pixscape.runtime.component.ParticleEmitterComponent.class));
            int count = ids.getEntities().size();
            assertThrows(IllegalArgumentException.class, () -> source.playFollowing(a.moveTo(point)));
            assertThrows(IllegalArgumentException.class, () -> source.playFollowing(
                    a.follow(point).smoothing(com.badlogic.gdx.math.Interpolation.linear, 1)));
            assertThrows(IllegalStateException.class, () -> source.playFollowing(a.follow(new Vector2(Float.NaN, 1))));
            assertThrows(IllegalArgumentException.class, () -> source.playFollowing(null));
            h.frame(.1f);
            assertEquals(count, ids.getEntities().size());
            assertTrue(source.sync(current));
        }
    }

    @Test
    public void recyclingAnEntityIndexDoesNotReviveTheOldFollow() throws Exception {
        try (Harness h = new Harness(asset())) {
            ParticleSource source = prepare(h, new Loans());
            ActionsAPI a = h.engine.api().actions();
            Vector2 point = new Vector2(1, 2);
            long current = source.playFollowing(a.follow(point));
            h.frame(0);
            int id = source.entityId(current);
            source.remove(current);
            h.frame(.01f);
            long next = source.playFollowing(a.follow(point));
            assertNotEquals(current, next);
            assertFalse(source.sync(current));
            source.cancelFollow(current);
            source.complete(current);
            source.remove(current);
            assertTrue(source.sync(next));
            assertEquals(id, source.entityId(next));
        }
    }

    @Test
    public void typedAndLegacyCallsShareValidationAndDispatch() throws Exception {
        class Target implements ActionTarget.Position, ActionTarget.Rotation {
            public float x() { return 7; }
            public float y() { return 5; }
            public void setPosition(float x, float y) {}
            public float rotationRad() { return 0; }
            public void setRotationRad(float angle) {}
        }
        try (Harness h = new Harness(asset())) {
            ParticleSource source = prepare(h, new Loans());
            ActionsAPI a = h.engine.api().actions();
            var camera = h.engine.api().camera();
            Target point = new Target();
            assertThrows(IllegalArgumentException.class, () -> camera.follow(null));
            assertThrows(IllegalArgumentException.class, () -> a.follow(null));
            assertThrows(IllegalArgumentException.class, () -> a.follow((Object) null));
            camera.follow(point);
            assertEquals(7, camera.x(), 0);
            camera.follow((Object) point);
            assertEquals(5, camera.y(), 0);
            long first = source.playFollowing(a.follow(point));
            long second = source.playFollowing(a.follow((Object) point));
            assertTrue(source.sync(first));
            assertTrue(source.sync(second));
            a.start(source, first, a.run(() -> source.cancelFollow(first)));
            h.engine.update(.1f);
            assertFalse(source.sync(first));
            assertTrue(source.sync(second));
        }
    }

    @Test
    public void directSamplePauseResumeAndTargetLossAreIndependent() throws Exception {
        try (Harness h = new Harness(asset())) {
            ParticleSource source = prepare(h, new Loans());
            ActionsAPI a = h.engine.api().actions();
            long first = source.play(1, 2), second = source.play(5, 6);
            EntityRef shot = h.engine.api().entities().requireEntityId(source.entityId(first));
            Vector2 point = new Vector2(10, 20);
            long one = a.start(source, first, a.follow(point));
            long two = a.start(source, second, a.follow(shot));
            assertNotEquals(first, one);
            source.remove(one);
            a.cancel(first);
            assertTrue(a.sync(one));
            point.x = 50;
            h.engine.update(.1f);
            assertEquals(10, shot.transform().x(), 0);
            h.engine.update(0);
            assertEquals(10, shot.transform().x(), 0);
            h.engine.update(.1f);
            assertEquals(50, shot.transform().x(), 0);
            a.cancel(one);
            assertTrue(source.isActive(first));
            source.remove(first);
            h.frame(.01f);
            h.engine.update(.01f);
            assertFalse(a.isRunning(two));
            assertTrue(source.isActive(second));
        }
    }

    @Test
    public void completionInsideCallbackCancelsRemainderAndReturnsEachLoanOnce() throws Exception {
        try (Harness h = new Harness(asset())) {
            Loans pool = new Loans();
            ParticleSource source = prepare(h, pool);
            ActionsAPI a = h.engine.api().actions();
            long shot = source.play(1, 2, org.junit.Assert::assertNotNull);
            EntityRef entity = h.engine.api().entities().requireEntityId(source.entityId(shot));
            long token = a.start(source, shot, a.sequence(a.run(() -> source.complete(shot)),
                    a.moveTo(99, 99, 0), a.run(() -> fail("retired callback"))));
            h.engine.update(.1f);
            assertFalse(a.isRunning(token));
            assertEquals(1, entity.transform().x(), 0);
            assertThrows(IllegalArgumentException.class, () -> a.start(source, shot, a.delay(1)));
            source.remove(shot);
            source.remove(shot);
            h.frame(.1f);
            assertEquals(1, pool.returns);
            long fresh = source.play(7, 8, org.junit.Assert::assertNotNull);
            source.directionDeg(shot, 44);
            source.setPosition(shot, 12, 12);
            source.remove(shot);
            assertEquals(7, h.engine.api().entities().requireEntityId(source.entityId(fresh)).transform().x(), 0);
            source.remove(fresh);
            h.frame(.1f);
            assertEquals(2, pool.returns);
        }
    }

    @Test
    public void staleTokensCannotCrossEnginesSourcesOrVisits() throws Exception {
        try (Harness h = new Harness(asset()); Harness remote = new Harness(asset())) {
            ParticleSource shots = prepare(h, new Loans());
            ParticleSource sibling = h.engine.api().particles().createSource("test.p").layer(42);
            prepare(remote, new Loans());
            ActionsAPI a = h.engine.api().actions();
            long shot = shots.play(0, 0);
            assertThrows(IllegalArgumentException.class, () -> a.start(sibling, shot, a.delay(1)));
            assertThrows(IllegalArgumentException.class, () -> remote.engine.api().actions().start(shots, shot, a.delay(1)));
            long follow = a.start(shots, shot, a.follow(new Vector2()));
            long tracked = shots.playFollowing(a.follow(new Vector2(4, 5)));
            assertFalse(sibling.sync(tracked));
            sibling.cancelFollow(tracked);
            assertTrue(shots.sync(tracked));
            // The fixture's original B deliberately contains duplicate stable IDs.
            h.fixture.projectDir.child("scenes/a.json").copyTo(h.fixture.projectDir.child("scenes/b.json"));
            h.engine.loadScene("B");
            assertFalse(a.isRunning(follow));
            assertFalse(shots.sync(tracked));
            shots.cancelFollow(tracked);
            assertThrows(IllegalStateException.class, () -> shots.playFollowing(a.follow(new Vector2())));
            assertFalse(shots.isActive(shot));
            assertThrows(IllegalArgumentException.class, () -> h.engine.api().actions().start(shots, shot, a.delay(1)));
        }
    }
}
