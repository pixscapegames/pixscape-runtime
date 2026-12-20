package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.api.ActionDefinition;
import games.pixscape.runtime.api.ActionsAPI;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.TransformFacade;
import games.pixscape.runtime.component.AssetRefComponent;
import games.pixscape.runtime.component.DimensionsComponent;
import games.pixscape.runtime.component.EntityIndexComponent;
import games.pixscape.runtime.component.GameObjectComponent;
import games.pixscape.runtime.component.TintComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.component.VisibilityComponent;
import games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.Harness;
import org.junit.Test;

import static games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.asset;
import static org.junit.Assert.*;

public class PublicActionsTest {
    static EntityRef target(PixscapeEngine engine, float x) {
        var world = engine.getWorld();
        int id = world.create();
        world.getMapper(TransformComponent.class).create(id).x = x;
        return engine.api().entities().requireEntityId(id);
    }

    static void visual(PixscapeEngine engine, EntityRef ref) {
        var world = engine.getWorld();
        int id = ref.entityId();
        world.getMapper(TintComponent.class).create(id).rgba = 0x2468ac66;
        world.getMapper(VisibilityComponent.class).create(id).visible = false;
        world.getMapper(AssetRefComponent.class).create(id);
        world.getMapper(DimensionsComponent.class).create(id);
        world.getMapper(EntityIndexComponent.class).create(id);
    }

    @Test
    public void publicExample() throws Exception {
        try (Harness h = new Harness(asset())) {
            PixscapeEngine engine = h.engine;
            assertThrows(IllegalStateException.class, () -> engine.api().actions());
            h.ready();
            EntityRef mage = target(engine, 10), elf = target(engine, 20);
            ActionsAPI actions = engine.api().actions();
            actions.reserve(64);
            ActionDefinition move = actions.moveTo(800f, 400f, 0.6f, Interpolation.sine);
            long first = actions.start(mage, move);
            long second = actions.start(elf, move);
            actions.cancel(first);
            boolean running = actions.isRunning(second);

            assertTrue(running);
            assertSame(actions, engine.api().actions());
            assertEquals(.6f, move.duration(), 0);
            engine.update(.3f);
            assertEquals(10, mage.transform().x(), 0);
            assertEquals(20 + 780 * Interpolation.sine.apply(.5f), elf.transform().x(), .0001f);
            engine.update(20);
            assertEquals(800f, elf.transform().x(), 0);
            assertEquals(400f, elf.transform().y(), 0);
            assertFalse(actions.isRunning(second));
        }
    }

    @Test
    public void captureIsPerStartAndRelativeMovementDoesNotAccumulate() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionsAPI actions = h.engine.api().actions();
            EntityRef a = target(h.engine, 3), b = target(h.engine, 7);
            var move = actions.moveBy(40, -20, 1);
            actions.start(a, move);
            h.engine.update(0);
            a.transform().setPosition(10, 5);
            h.engine.update(.25f);
            assertEquals(20, a.transform().x(), 0);
            actions.start(b, move);
            a.transform().setPosition(99, 99);
            b.transform().setPosition(-10, -5);
            h.engine.update(.25f);
            assertEquals(30, a.transform().x(), 0);
            assertEquals(-5, a.transform().y(), 0);
            assertEquals(0, b.transform().x(), 0);
            assertEquals(-10, b.transform().y(), 0);
            h.engine.update(.5f);
            assertEquals(50, a.transform().x(), 0);
            assertEquals(20, b.transform().x(), 0);
            h.engine.update(.25f);
            assertEquals(30, b.transform().x(), 0);
        }
    }

    @Test
    public void channelsReplaceByIncarnationAndDelaysDoNotConflict() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionsAPI actions = h.engine.api().actions();
            EntityRef ref = target(h.engine, 4);
            EntityRef alias = h.engine.api().entities().requireEntityId(ref.entityId());
            assertNotSame(alias, ref);
            long old = actions.start(ref, actions.moveBy(3, 5, 1));
            long rotate = actions.start(ref, actions.rotateByRad(MathUtils.PI2, 1));
            long delay = actions.start(ref, actions.delay(2));
            long scale = actions.start(ref, actions.scaleTo(2, 4, 1));
            long move = actions.start(alias, actions.moveTo(20, 30, 1));
            long wait = actions.start(alias, actions.delay(.5f));
            actions.cancel(old);
            assertFalse(actions.isRunning(old));
            assertTrue(actions.isRunning(move));
            h.engine.update(.5f);
            assertFalse(actions.isRunning(wait));
            assertTrue(actions.isRunning(delay));
            assertTrue(actions.isRunning(rotate));
            assertTrue(actions.isRunning(scale));
            TransformFacade pose = ref.transform();
            assertEquals(MathUtils.PI, pose.rotationRad(), 0);
            assertEquals(12, pose.x(), 0);
            assertEquals(15, pose.y(), 0);
            assertEquals(1.5f, pose.scaleX(), 0);
            assertEquals(2.5f, pose.scaleY(), 0);
            h.engine.update(.5f);
            assertEquals(MathUtils.PI2, pose.rotationRad(), 0);
            actions.start(alias, actions.rotateToRad(-MathUtils.PI2, 1));
            h.engine.update(.5f);
            assertEquals(0f, pose.rotationRad(), 0);
            actions.start(ref, actions.rotateByRad(-4f, 1));
            h.engine.update(.5f);
            assertEquals(-2f, pose.rotationRad(), 0);
            assertFalse(actions.isRunning(delay));
        }
    }

    @Test
    public void realAlphaPreservesRgbAndHiddenStateAndClampsOvershoot() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            EntityRef ref = target(h.engine, 0);
            visual(h.engine, ref);
            int id = ref.entityId();
            var tint = h.engine.getWorld().getMapper(TintComponent.class).get(id);
            ActionsAPI actions = h.engine.api().actions();
            actions.start(ref, actions.fadeIn(1));
            h.engine.update(.5f);
            assertEquals(0x2468acb3, tint.rgba);
            tint.rgba = 0x987654b3;
            h.engine.update(.5f);
            assertEquals(0x987654ff, tint.rgba);
            long fading = actions.start(ref, actions.fadeOut(1));
            actions.start(ref, actions.alphaTo(.1f, 1, constant(2f)));
            assertFalse(actions.isRunning(fading));
            h.engine.update(.5f);
            assertEquals(0x98765400, tint.rgba);
            h.engine.update(.5f);
            assertEquals(0x9876541a, tint.rgba);
            assertFalse(h.engine.getWorld().getMapper(VisibilityComponent.class).get(id).visible);
        }
    }

    private static Interpolation constant(float result) {
        return new Interpolation() {
            @Override
            public float apply(float time) {
                assertTrue(time >= 0f && time <= 1f);
                return result;
            }
        };
    }

    @Test
    public void curvesCanOvershootButEndpointsAndZeroDurationAreExact() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionsAPI actions = h.engine.api().actions();
            EntityRef ref = target(h.engine, 10);
            actions.start(ref, actions.moveTo(20, -8, 1, constant(1.5f)));
            h.engine.update(.25f);
            assertEquals(25, ref.transform().x(), 0);
            assertEquals(-12, ref.transform().y(), 0);
            h.engine.update(5);
            assertEquals(20, ref.transform().x(), 0);
            assertEquals(-8, ref.transform().y(), 0);
            long id = actions.start(ref, actions.scaleTo(-2, 0, constant(Float.NaN)));
            h.engine.update(0);
            assertTrue(actions.isRunning(id));
            assertEquals(1, ref.transform().scaleX(), 0);
            h.engine.update(.01f);
            assertEquals(-2, ref.transform().scaleX(), 0);
            assertFalse(actions.isRunning(id));
        }
    }

    @Test
    public void rejectionIsAtomicAndBadSamplesAreIsolated() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionsAPI actions = h.engine.api().actions();
            EntityRef ref = target(h.engine, 10);
            var world = h.engine.getWorld();
            world.getMapper(GameObjectComponent.class).create(ref.entityId());
            long prior = actions.start(ref, actions.scaleTo(2, 1));
            assertThrows(IllegalArgumentException.class, () -> actions.start(ref, actions.scaleTo(2, 3, 1)));
            assertThrows(IllegalArgumentException.class, () -> actions.start(ref, actions.scaleTo(0, 1)));
            assertThrows(IllegalArgumentException.class, () -> actions.start(ref, actions.fadeOut(1)));
            assertFalse(world.getMapper(TintComponent.class).has(ref.entityId()));
            EntityRef bare = h.engine.api().entities().requireEntityId(world.create());
            assertThrows(IllegalArgumentException.class, () -> actions.start(bare, actions.moveTo(1, 2, 1)));
            assertFalse(world.getMapper(TransformComponent.class).has(bare.entityId()));
            long delay = actions.start(bare, actions.delay(0));
            assertThrows(IllegalArgumentException.class, () -> actions.delay(-1));
            assertThrows(IllegalArgumentException.class, () -> actions.rotateToRad(Float.NaN, 1));
            assertThrows(IllegalArgumentException.class, () -> actions.moveBy(0, Float.POSITIVE_INFINITY, 1));
            assertThrows(IllegalArgumentException.class, () -> actions.scaleTo(2, Float.POSITIVE_INFINITY));
            assertThrows(IllegalArgumentException.class, () -> actions.fadeIn(1, null));
            assertTrue(actions.isRunning(prior));
            long bad = actions.start(ref, actions.moveTo(3, 9, 1, constant(Float.NaN)));
            h.engine.update(.5f);
            assertFalse(actions.isRunning(bad));
            assertFalse(actions.isRunning(delay));
            assertEquals(10, ref.transform().x(), 0);
            assertEquals(1.5f, ref.transform().scaleX(), 0);
            long overshoot = actions.start(ref, actions.scaleTo(.5f, 1, constant(2)));
            actions.start(ref, actions.moveBy(6, 8, 1));
            h.engine.update(.5f);
            assertFalse(actions.isRunning(overshoot));
            assertEquals(1.5f, ref.transform().scaleX(), 0);
            assertEquals(13, ref.transform().x(), 0);
        }
    }

    @Test
    public void hierarchyUsesLocalCoordinatesAndHonorsNativeBodies() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var instance = h.spawn();
            EntityRef child = instance.requireMember("visualOnly");
            EntityRef body = instance.requireMember("playerAnimation");
            ActionsAPI actions = h.engine.api().actions();
            assertThrows(IllegalStateException.class, () -> actions.start(body, actions.moveBy(1, 2, 1)));
            assertThrows(IllegalStateException.class, () -> actions.start(body, actions.rotateByRad(1, 1)));
            assertThrows(IllegalArgumentException.class, () -> actions.start(instance.root(), actions.scaleTo(2, 1)));
            actions.start(child, actions.moveTo(30, 40, 1));
            h.frame(1);
            assertEquals(30, child.transform().x(), 0);
            assertEquals(40, child.transform().y(), 0);
            assertTrue(new Vector2(130, 240).epsilonEquals(child.transform().localToWorld(0, 0, new Vector2()), .001f));
        }
    }

    @Test
    public void lostComponentsAreNotRecreatedAndCurveFailuresStayLocal() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionsAPI actions = h.engine.api().actions();
            EntityRef actor = target(h.engine, 3), other = target(h.engine, 7);
            visual(h.engine, actor);
            var world = h.engine.getWorld();
            long move = actions.start(actor, actions.moveBy(40, 0, 1));
            long fade = actions.start(actor, actions.fadeIn(1));
            h.engine.update(.25f);
            world.getMapper(TransformComponent.class).remove(actor.entityId());
            world.getMapper(TintComponent.class).remove(actor.entityId());
            long invalid = actions.start(other, actions.rotateToRad(1, 1, new Interpolation() {
                @Override
                public float apply(float time) {
                    throw new ArithmeticException("Invalid curve");
                }
            }));
            actions.start(other, actions.moveBy(8, 0, 1));
            h.engine.update(.5f);
            assertFalse(actions.isRunning(move));
            assertFalse(actions.isRunning(fade));
            assertFalse(actions.isRunning(invalid));
            assertEquals(0f, other.transform().rotationRad(), 0);
            assertEquals(11, other.transform().x(), 0);
            assertFalse(world.getMapper(TransformComponent.class).has(actor.entityId()));
            assertFalse(world.getMapper(TintComponent.class).has(actor.entityId()));
        }
    }

    @Test
    public void overflowAndNonFiniteInputsCannotReplaceOrPartiallyWrite() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionsAPI actions = h.engine.api().actions();
            EntityRef ref = target(h.engine, Float.MAX_VALUE);
            long prior = actions.start(ref, actions.moveTo(2, 4, 1));
            assertThrows(IllegalArgumentException.class,
                    () -> actions.start(ref, actions.moveBy(Float.MAX_VALUE, 0, 1)));
            assertTrue(actions.isRunning(prior));
            assertThrows(IllegalArgumentException.class, () -> actions.alphaTo(Float.NaN, 1));
            assertThrows(IllegalArgumentException.class, () -> actions.moveTo(0, 2, 1, null));
            h.engine.update(1f);
            assertEquals(2, ref.transform().x(), 0);
            long bad = actions.start(ref, actions.moveTo(25, Float.MAX_VALUE, 1, constant(2f)));
            h.engine.update(.25f);
            assertFalse(actions.isRunning(bad));
            assertEquals(2, ref.transform().x(), 0);
            assertEquals(4, ref.transform().y(), 0);
        }
    }

    @Test
    public void fractionalDurationReachesEndpointWithoutCallingTheCurveAtCompletion() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionsAPI actions = h.engine.api().actions();
            EntityRef actor = target(h.engine, 1);
            long move = actions.start(actor, actions.moveTo(42f, -2f, .6f, constant(.25f)));
            for (int i = 0; i < 5; i++) {
                h.engine.update(.1f);
                assertTrue(actions.isRunning(move));
                assertEquals(11.25f, actor.transform().x(), 0);
            }
            h.engine.update(.1f);
            assertFalse(actions.isRunning(move));
            assertEquals(42f, actor.transform().x(), 0);
        }
    }

    @Test
    public void reentrantCurveCannotOverwriteItsReplacement() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            ActionsAPI actions = h.engine.api().actions();
            EntityRef ref = target(h.engine, 3);
            ActionDefinition replacement = actions.moveBy(50, 0, 1);
            long token = actions.start(ref, actions.moveTo(100, 0, 1, new Interpolation() {
                @Override
                public float apply(float time) {
                    actions.start(ref, replacement);
                    return 1f;
                }
            }));
            h.engine.update(.5f);
            assertEquals(3, ref.transform().x(), 0);
            assertFalse(actions.isRunning(token));
            h.engine.update(.5f);
            assertEquals(28, ref.transform().x(), 0);
            h.ready();
            assertThrows(IllegalStateException.class, () -> actions.start(ref, replacement));
            assertNotSame(actions, h.engine.api().actions());
        }
    }
}
