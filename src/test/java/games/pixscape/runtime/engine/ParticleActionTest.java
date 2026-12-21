package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.api.ActionsAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.ParticleSource;
import games.pixscape.runtime.component.LayerComponent;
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
            // The fixture's original B deliberately contains duplicate stable IDs.
            h.fixture.projectDir.child("scenes/a.json").copyTo(h.fixture.projectDir.child("scenes/b.json"));
            h.engine.loadScene("B");
            assertFalse(a.isRunning(follow));
            assertFalse(shots.isActive(shot));
            assertThrows(IllegalArgumentException.class, () -> h.engine.api().actions().start(shots, shot, a.delay(1)));
        }
    }
}
