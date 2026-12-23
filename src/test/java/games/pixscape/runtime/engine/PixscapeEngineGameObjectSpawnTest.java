package games.pixscape.runtime.engine;

import com.artemis.Aspect;
import com.artemis.BaseSystem;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.physics.box2d.*;
import games.pixscape.runtime.component.SurfaceLightingComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.GameObjectInstance;
import games.pixscape.runtime.api.GameObjectsAPI;
import games.pixscape.runtime.component.GameObjectMemberComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.component.LayerComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.component.physics.PhysicsJointComponent;
import games.pixscape.runtime.component.physics.PhysicsRuntimeBodyComponent;
import games.pixscape.runtime.gameobject.GameObjectAsset;
import games.pixscape.runtime.gameobject.GameObjectAssetLoader;
import games.pixscape.runtime.loading.SceneLoadingInvocationStrategy;
import games.pixscape.runtime.physics.PhysicsGeometryData;
import games.pixscape.runtime.system.GameObjectHierarchySystem;
import games.pixscape.runtime.system.SpawnPhysicsProbe;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class PixscapeEngineGameObjectSpawnTest {
    @Test
    public void groundOnSpatialLayerRejectsAllFootprintCreationPathsAndSubsequentAttachment() throws Exception {
        var definition = asset();
        var group = entity(6, 1, "group", 0, 0);
        group.gameObject = new GameObjectAsset.GameObjectData();
        definition.entities.add(group);
        definition.entities.add(entity(7, 6, "left", 0, 0));
        definition.entities.add(entity(8, 6, "right", 0, 0));
        definition.entities.get(1).animation = new GameObjectAsset.AnimationData();
        for (int i : new int[]{1, 6, 7}) {
            var node = definition.entities.get(i);
            node.surfaceLighting = new SurfaceLightingComponent();
            node.surfaceLighting.surface = SurfaceLightingComponent.Surface.GROUND;
            node.visibility = new GameObjectAsset.VisibilityData();
        }
        try (Harness h = new Harness(definition)) {
            h.fixture.sceneA.lightingEnabled = false;
            h.ready();
            var world = h.engine.getWorld();
            int layer = h.engine.api().entities().requireStableId(1).entityId();
            world.getMapper(LayerComponent.class).get(layer).spatialEnabled = true;
            var api = h.engine.api().gameObjects();
            var factory = api.prepare("declared");
            var instance = factory.spawn(3, 5);
            var root = instance.root();
            var visual = instance.requireMember("playerAnimation");
            var destination = instance.requireMember("visualOnly");
            var nested = instance.requireMember("group");
            var representations = world.getMapper(SpatialRepresentationComponent.class);
            var surfaces = world.getMapper(SurfaceLightingComponent.class);
            var body = h.body(visual);
            int next = h.fixture.sceneA.nextEntityStableId;
            int rebuilds = h.hierarchy().rebuildCount();
            int queued = h.engine.getFrameQueue().size;
            float[] pose = authoredPose(h, root);
            for (Runnable add : new Runnable[]{root.spatial()::addFootprint,
                    () -> root.spatial().setAltitude(6), () -> root.spatial().setFootprint(1, 2, 4)}) {
                String error = assertThrows(IllegalArgumentException.class, add::run).getMessage();
                assertTrue(error, error.contains("playerAnimation") && error.contains("left") && error.contains("right"));
                assertFalse(root.spatial().hasOwnFootprint());
                assertNull(visual.spatial().resolvedOwner());
                assertSame(body, h.body(visual));
                assertArrayEquals(pose, authoredPose(h, root), 0);
                assertEquals(next, h.fixture.sceneA.nextEntityStableId);
                assertEquals(rebuilds, h.hierarchy().rebuildCount());
                assertEquals(queued, h.engine.getFrameQueue().size);
                for (var member : instance.members()) {
                    assertFalse(representations.has(member.entityId()));
                    assertEquals(member.entityId(), h.engine.findEntityByStableId(member.stableId()));
                    if (surfaces.has(member.entityId())) {
                        assertEquals(SurfaceLightingComponent.Surface.GROUND, surfaces.get(member.entityId()).surface);
                    }
                }
            }
            h.barrier();
            destination.spatial().addFootprint();
            int parent = root.entityId();
            float[] local = authoredPose(h, nested);
            String message = assertThrows(IllegalArgumentException.class, () -> api.reparent(nested, destination)).getMessage();
            assertTrue(message, message.contains("left") && message.contains("right") && !message.contains("playerAnimation"));
            assertEquals(parent, h.hierarchy().topology().parentEntityId[nested.entityId()]);
            assertArrayEquals(local, authoredPose(h, nested), 0);
            assertNull(nested.spatial().resolvedOwner());
            assertTrue(destination.spatial().hasOwnFootprint());
            destination.spatial().removeFootprint();
            assertFalse(destination.spatial().hasOwnFootprint());
            assertEquals(rebuilds, h.hierarchy().rebuildCount());
        }
    }

    @Test
    public void removalChecksRevealedAncestorAndCanRepairAnUnpublishedDirectEdit() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var instance = h.spawn();
            var root = instance.root();
            var leaf = instance.requireMember("visualOnly");
            root.spatial().addFootprint();
            leaf.spatial().setAltitude(12);
            var world = h.engine.getWorld();
            var footprints = world.getMapper(SpatialFootprintComponent.class);
            var original = footprints.get(leaf.entityId());
            var raw = world.getMapper(SurfaceLightingComponent.class).create(leaf.entityId());
            raw.surface = SurfaceLightingComponent.Surface.GROUND;
            var error = assertThrows(IllegalArgumentException.class, () -> leaf.spatial().removeFootprint());
            assertTrue(error.getMessage(), error.getMessage().contains("inherited footprint"));
            assertSame(original, footprints.get(leaf.entityId()));
            assertEquals(12, leaf.spatial().altitude(), 0);
            assertEquals(leaf.entityId(), leaf.spatial().resolvedOwner().entityId());
            assertTrue(root.spatial().hasOwnFootprint());
            root.spatial().removeFootprint();
            leaf.spatial().removeFootprint();
            assertNull(leaf.spatial().resolvedOwner());
            assertEquals(SurfaceLightingComponent.Surface.GROUND, raw.surface);
        }
    }

    @Test
    public void detachedLeafCanScaleImmediatelyWithoutLosingPhysicalSubtreeChecks() throws Exception {
        GameObjectAsset definition = asset();
        definition.entities.get(0).spatialFootprint = new SpatialFootprintComponent();
        try (Harness h = new Harness(definition)) {
            h.ready();
            int layer = h.engine.api().entities().requireStableId(1).entityId();
            h.engine.getWorld().getMapper(LayerComponent.class).get(layer).spatialEnabled = true;
            GameObjectInstance old = h.spawn();
            GameObjectInstance destination = h.spawn();
            EntityRef leaf = old.requireMember("visualOnly");
            GameObjectsAPI api = h.engine.api().gameObjects();
            h.frame(0);
            api.reparent(leaf, destination.root());
            old.despawn();
            h.frame(0);
            assertFalse(old.exists());
            assertTrue(leaf.exists());

            api.reparent(leaf, null);
            int rebuilds = h.hierarchy().rebuildCount();
            leaf.transform().setScale(0);
            assertEquals(0, leaf.transform().scaleX(), 0);
            assertEquals(-1, h.hierarchy().topology().parentEntityId[leaf.entityId()]);
            assertFalse(h.hierarchy().containsPhysicsInSubtree(leaf.entityId()));
            assertTrue(h.hierarchy().containsPhysicsInDescendants(destination.root().entityId()));
            assertThrows(IllegalArgumentException.class, () -> destination.root().transform().setScale(2));
            assertEquals(1, destination.root().transform().scaleX(), 0);
            assertEquals(rebuilds, h.hierarchy().rebuildCount());

            Body body = h.player(destination);
            h.frame(0);
            assertSame(body, h.player(destination));
            assertEquals(0, leaf.transform().scaleX(), 0);
            assertEquals(0, leaf.transform().scaleY(), 0);
            assertEquals(-1, h.hierarchy().topology().parentEntityId[leaf.entityId()]);
            assertFalse(h.engine.getWorld().getMapper(GameObjectMemberComponent.class).has(leaf.entityId()));
            assertTrue(h.hierarchy().containsPhysicsInDescendants(destination.root().entityId()));
            assertThrows(IllegalArgumentException.class, () -> destination.root().transform().setScale(2));
            Vector2 output = new Vector2(17, 19);
            assertThrows(IllegalStateException.class, () -> leaf.transform().worldToLocal(0, 0, output));
            assertEquals(17, output.x, 0);
            assertEquals(19, output.y, 0);
        }
    }

    @Test
    public void reparentRejectsUnpublishedSpawnWithoutChangingInstancesAndSucceedsAfterFrame() throws Exception {
        assertReparentPublicationBoundary(false);
    }

    @Test
    public void reparentPublishedNodesAlsoRejectsAnUnpublishedUnrelatedSpawn() throws Exception {
        assertReparentPublicationBoundary(true);
    }

    private static void assertReparentPublicationBoundary(boolean publishedEndpoints) throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            GameObjectInstance first = h.spawn();
            GameObjectInstance second = h.spawn();
            if (publishedEndpoints) {
                h.frame(0);
                h.spawn(); // A rebuild must not drop this unrelated prepared hierarchy either.
            }
            EntityRef child = first.requireMember("visualOnly");
            List<EntityRef> nodes = new ArrayList<>();
            nodes.add(first.root());
            nodes.add(second.root());
            java.util.Collections.addAll(nodes, first.members());
            java.util.Collections.addAll(nodes, second.members());
            int[] stableIds = new int[nodes.size()];
            int[] parents = new int[nodes.size()];
            float[][] poses = new float[nodes.size()][];
            Body[] bodies = new Body[nodes.size()];
            float[][] nativePoses = new float[nodes.size()][];
            var members = h.engine.getWorld().getMapper(GameObjectMemberComponent.class);
            for (int i = 0; i < nodes.size(); i++) {
                EntityRef node = nodes.get(i);
                stableIds[i] = node.stableId();
                parents[i] = members.has(node.entityId()) ? members.get(node.entityId()).parentStableId : -1;
                poses[i] = authoredPose(h, node);
                bodies[i] = h.body(node);
                if (bodies[i] != null) {
                    Body body = bodies[i];
                    nativePoses[i] = new float[]{body.getPosition().x, body.getPosition().y, body.getAngle()};
                }
            }
            int nextId = h.fixture.sceneA.nextEntityStableId;
            int bodiesBefore = h.nativeWorld().getBodyCount();
            int jointsBefore = h.nativeWorld().getJointCount();
            int rebuilds = h.hierarchy().rebuildCount();
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> h.engine.api().gameObjects().reparent(child, second.root()));
            assertTrue(failure.getMessage(), failure.getMessage().contains("Artemis publication"));
            assertEquals(rebuilds, h.hierarchy().rebuildCount());
            assertEquals(nextId, h.fixture.sceneA.nextEntityStableId);
            assertEquals(bodiesBefore, h.nativeWorld().getBodyCount());
            assertEquals(jointsBefore, h.nativeWorld().getJointCount());
            for (int i = 0; i < nodes.size(); i++) {
                EntityRef node = nodes.get(i);
                assertTrue(node.exists());
                assertEquals(stableIds[i], node.stableId());
                assertEquals(parents[i], members.has(node.entityId()) ? members.get(node.entityId()).parentStableId : -1);
                assertArrayEquals(poses[i], authoredPose(h, node), 0);
                assertSame(bodies[i], h.body(node));
                if (bodies[i] != null) {
                    Body body = bodies[i];
                    assertArrayEquals(nativePoses[i], new float[]{body.getPosition().x, body.getPosition().y, body.getAngle()}, 0);
                }
            }

            // The rejected attempt must leave ordinary removal/publication usable.
            first.despawn();
            h.frame(0);
            assertFalse(first.exists());
            assertFalse(child.exists());
            assertTrue(second.exists());
            GameObjectInstance replacement = h.spawn();
            EntityRef replacementChild = replacement.requireMember("playerAnimation");
            Body body = h.body(replacementChild);
            assertThrows(IllegalStateException.class,
                    () -> h.engine.api().gameObjects().reparent(replacementChild, second.root()));
            h.frame(0);
            h.engine.api().gameObjects().reparent(replacementChild, second.root());
            assertEquals(second.root().stableId(), members.get(replacementChild.entityId()).parentStableId);
            assertSame(body, h.body(replacementChild));
            h.frame(0);
            assertSame(body, h.body(replacementChild));
        }
    }

    private static float[] authoredPose(Harness h, EntityRef node) {
        TransformComponent t = h.engine.getWorld().getMapper(TransformComponent.class).get(node.entityId());
        return new float[]{t.x, t.y, t.rotationRad, t.scaleX, t.scaleY, t.originX, t.originY};
    }

    @Test
    public void reentrantFactorySpawnAndPrepareAreRejectedWithoutCorruptingOuterSpawn() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var api = h.engine.api().gameObjects();
            var factory = api.prepare("declared");
            var probe = new SpawnPhysicsProbe(h.engine.getBox2dSyncSystem());
            int[] attempts = {0};
            probe.duringBodyCreation = () -> {
                attempts[0]++;
                assertThrows(IllegalStateException.class, () -> factory.spawn(300, 200));
                assertThrows(IllegalStateException.class, () -> api.prepare("declared",
                        h.fixture.projectDir.child("gameobjects/declared.gameobject")));
            };
            var first = factory.spawn(100, 200);
            assertTrue(attempts[0] > 0);
            h.assertComplete(first, 2, 2);
            probe.duringBodyCreation = null;
            var second = factory.spawn(400, 200);
            assertNotEquals(first.root().stableId(), second.root().stableId());
            assertEquals(4, h.nativeWorld().getBodyCount());
            assertEquals(4, h.nativeWorld().getJointCount());
        }
    }

    @Test
    public void projectReloadRequiresDisposeAndReleasesPreparationAndOldFactory() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var factory = h.engine.api().gameObjects().prepare("declared");
            var instance = factory.spawn(0, 0);
            var scene = (games.pixscape.runtime.loading.SceneAvailabilityPlan) readField(h.engine, "activeSceneAvailability");
            assertThrows(IllegalStateException.class,
                    () -> h.engine.loadProject(h.fixture.projectDir.child("different-project")));
            assertTrue(factory.spawn(100, 0).exists());
            h.engine.dispose();
            h.engine.loadProject(h.fixture.projectDir.parent());
            assertThrows(IllegalStateException.class, () -> factory.spawn(0, 0));
            assertThrows(IllegalStateException.class, () -> scene.requireGameObject("gameobjects/declared.gameobject"));
            assertNull(readField(scene, "gameObjectSpawner"));
            assertEquals(0, ((com.badlogic.gdx.utils.ObjectMap<?, ?>) readField(scene, "gameObjects")).size);
            assertFalse(instance.exists());
            h.engine.config().getSceneMeta("A").physicsEnabled = true;
            h.ready();
            assertTrue(h.engine.api().gameObjects().prepare("declared").spawn(0, 0).exists());
        }
    }

    @Test
    public void firstReservedPlacementOnFreshWorldDoesNotAllocateAfterVmWarmup() throws Exception {
        // Warm code/classes on a different World; never place the measured instance before reservation.
        reservedPlacementHasNoTemporaryJavaAllocationAfterWarmup();
        var definition = asset();
        definition.entities.get(3).physicsBody = null;
        try (Harness h = new Harness(definition)) {
            h.ready();
            var api = h.engine.api().gameObjects();
            var factory = api.prepare("declared");
            var instance = factory.spawn(100, 200);
            EntityRef[] roots = {instance.root()};
            float beforeX = h.player(instance).getPosition().x;
            api.reservePlacement(factory.nodeCount(), factory.jointCount());
            assertEquals(beforeX, h.player(instance).getPosition().x, 0f);
            var allocations = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long thread = Thread.currentThread().threadId();
            for (int call = 0; call < 3; call++) {
                long before = allocations.getThreadAllocatedBytes(thread);
                api.place(roots, 0, 0, .01f, 0, 0, false);
                long bytes = allocations.getThreadAllocatedBytes(thread) - before;
                assertEquals("Reserved placement call " + call, 0, bytes);
            }
        }
    }

    @Test
    public void retiredFactoryAndInstanceDoNotKeepRetiredWorldThroughApiBindings() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var api = h.engine.api();
            var factory = api.gameObjects().prepare("declared");
            var instance = factory.spawn(0, 0);
            var retired = h.engine.getWorld();
            var tracker = readField(api, "entityReferences");
            assertSame(retired, readField(tracker, "world"));
            h.ready();
            // Check before touching the old handle: lazy rebinding must not hide retention.
            assertNotSame("Scene retirement must detach the old World immediately", retired, readField(tracker, "world"));
            assertThrows(IllegalStateException.class, () -> factory.spawn(0, 0));
            assertFalse(instance.exists());
            var freshFactory = api.gameObjects().prepare("declared");
            var fresh = freshFactory.spawn(0, 0);
            h.engine.dispose();
            assertNull("Dispose must detach API bindings even without a later API call", readField(tracker, "world"));
            assertThrows(IllegalStateException.class, () -> freshFactory.spawn(0, 0));
            assertFalse(fresh.exists());
        }
    }

    @Test
    public void disposalCallbacksCannotRestoreRetiredApiWorldBindings() throws Exception {
        try (Harness h = new Harness(asset())) {
            int[] disposals = {0};
            h.engine.setPostRenderSystemCustomizer(builder -> builder.with(new BaseSystem() {
                @Override
                protected void processSystem() {
                }

                @Override
                protected void dispose() {
                    // Application cleanup may still query the public API during World disposal.
                    h.engine.api().entities().ofEntityId(0);
                    disposals[0]++;
                }
            }));
            h.ready();
            var tracker = readField(h.engine.api(), "entityReferences");
            h.engine.api().entities().ofEntityId(0);
            var retired = h.engine.getWorld();
            h.ready();
            assertEquals(1, disposals[0]);
            assertNotSame("Disposal callbacks must not leave the retired World bound", retired,
                    readField(tracker, "world"));
            h.engine.dispose();
            assertEquals(2, disposals[0]);
            assertNull("Disposal callbacks must not rebind an API to a disposed World", readField(tracker, "world"));
        }
    }

    private static Object readField(Object target, String name) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @Test
    public void preparedMemberNamesPreserveMissingAndAmbiguousLookupAndInstanceIsolation() throws Exception {
        var definition = asset();
        definition.entities.get(2).identity.name = "playerAnimation";
        try (Harness h = new Harness(definition)) {
            h.ready();
            var factory = h.engine.api().gameObjects().prepare("declared");
            var first = factory.spawn(0, 0);
            var second = factory.spawn(100, 0);
            assertThrows(IllegalArgumentException.class, () -> first.requireMember("playerAnimation"));
            assertThrows(IllegalArgumentException.class, () -> first.requireMember("missing"));
            assertThrows(IllegalArgumentException.class, () -> first.requireMember(null));
            assertNotEquals(first.requireMember("visualOnly").stableId(), second.requireMember("visualOnly").stableId());
            first.despawn();
            h.barrier();
            assertTrue(second.requireMember("visualOnly").exists());
            assertThrows(IllegalArgumentException.class, () -> second.requireMember("playerAnimation"));
        }
    }

    @Test
    public void reservedPlacementHasNoTemporaryJavaAllocationAfterWarmup() throws Exception {
        var definition = asset();
        definition.entities.get(3).physicsBody = null;
        try (Harness h = new Harness(definition)) {
            h.ready();
            var api = h.engine.api().gameObjects();
            var factory = api.prepare("declared");
            var instance = factory.spawn(100, 200);
            EntityRef[] roots = {instance.root()};
            api.reservePlacement(factory.nodeCount(), factory.jointCount());
            var allocations = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long thread = Thread.currentThread().threadId();
            org.junit.Assume.assumeTrue(allocations.isThreadAllocatedMemorySupported());
            allocations.getThreadAllocatedBytes(thread);
            // Warm the measured loop too: 5,000 calls can leave JIT compilation and its
            // one-time VM string allocations inside the allocation measurement.
            for (int batch = 0; batch < 50; batch++) {
                placeRepeatedly(api, roots);
            }
            for (int batch = 0; batch < 5; batch++) {
                long before = allocations.getThreadAllocatedBytes(thread);
                placeRepeatedly(api, roots);
                long allocated = allocations.getThreadAllocatedBytes(thread) - before;
                assertEquals("Reserved public placement path must not allocate temporary Java state", 0L, allocated);
            }
        }
    }

    private static void placeRepeatedly(GameObjectsAPI api, EntityRef[] roots) {
        for (int i = 0; i < 1000; i++) {
            api.place(roots, 0, 0, .01f, 0, 0, false);
        }
    }

    @Test
    public void preparedFactoryReusesDefinitionAndReloadInvalidatesOnlyItsFutureSpawns() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var api = h.engine.api().gameObjects();
            var factory = api.prepare("declared");
            assertEquals(5, factory.nodeCount());
            assertEquals(2, factory.jointCount());
            var file = h.fixture.projectDir.child("gameobjects/declared.gameobject");
            file.writeString("invalid JSON", false);
            var first = factory.spawn(100, 200);
            var second = factory.spawn(300, 200);
            assertNotEquals(first.root().stableId(), second.root().stableId());
            assertNotSame(h.player(first), h.player(second));
            assertThrows(RuntimeException.class, () -> api.prepare("declared", file));
            var third = factory.spawn(500, 200); // A failed reload preserves the published model.
            var replacement = asset();
            replacement.entities.get(1).identity.name = "renamed";
            new GameObjectAssetLoader().save(file, replacement);
            var reloaded = api.prepare("declared", file);
            assertThrows(IllegalStateException.class, () -> factory.spawn(0, 0));
            assertTrue(first.requireMember("playerAnimation").exists());
            assertTrue(reloaded.spawn(0, 0).requireMember("renamed").exists());
            assertTrue(third.exists());
            h.ready();
            assertThrows(IllegalStateException.class, () -> reloaded.spawn(0, 0));
        }
    }

    @Test
    public void onDemandPreparedFactoryAndReservedPlacementKeepIncarnationsSafe() throws Exception {
        var definition = asset();
        definition.entities.get(3).physicsBody = null;
        try (Harness h = new Harness(definition)) {
            h.ready();
            var api = h.engine.api().gameObjects();
            var readyFile = h.fixture.projectDir.child("gameobjects/ondemand.gameobject");
            new GameObjectAssetLoader().save(readyFile, definition);
            var factory = api.prepare("ondemand", readyFile);
            api.reservePlacement(factory.nodeCount(), factory.jointCount());
            var first = factory.spawn(100, 200);
            EntityRef[] roots = {first.root()};
            Body body = h.player(first);
            float before = body.getPosition().x;
            api.place(roots, 0, 0, 100, 0, 0, false);
            assertEquals(before + 1, body.getPosition().x, .0001f);
            int retiredEntity = first.root().entityId();
            first.despawn();
            h.frame(0); // Complete the normal Artemis purge, including entity-ID recycling.
            var second = factory.spawn(300, 200);
            assertEquals(retiredEntity, second.root().entityId());
            Body secondBody = h.player(second);
            float secondX = secondBody.getPosition().x;
            assertThrows(IllegalArgumentException.class, () -> api.place(roots, 0, 0, 50, 0, 0, false));
            assertEquals(secondX, secondBody.getPosition().x, 0f);
            roots[0] = second.root();
            api.place(roots, 0, 0, 50, 0, 0, true);
            assertEquals(secondX + .5f, secondBody.getPosition().x, .0001f);
        }
    }

    @Test
    public void readyBeforeFirstRenderAndBetweenFramesWithoutSimulationOrWorldProcessing() throws Exception {
        try (Harness h = new Harness(asset())) {
            int[] systemCalls = {0};
            h.engine.setConfigurationCustomizer(b -> b.with(new BaseSystem() {
                @Override
                protected void processSystem() {
                    systemCalls[0]++;
                }
            }));
            h.ready();
            Body sentinel = h.rawBody(10, 10, true, false);
            sentinel.setLinearVelocity(3, 4);
            int subscriptions = h.engine.getWorld().getAspectSubscriptionManager().get(Aspect.all()).getEntities().size();
            int rebuilds = h.hierarchy().rebuildCount();
            GameObjectInstance first = h.spawn();
            h.assertComplete(first, 3, 2);
            assertEquals(1.05f, h.player(first).getPosition().x, .00001f);
            assertEquals(2.07f, h.player(first).getPosition().y, .00001f);
            assertEquals(0f, h.player(first).getLinearVelocity().y, 0f);
            assertEquals(10f, sentinel.getPosition().x, 0f);
            assertEquals(10f, sentinel.getPosition().y, 0f);
            assertEquals(0, systemCalls[0]);
            assertEquals(rebuilds, h.hierarchy().rebuildCount());
            assertEquals(subscriptions, h.engine.getWorld().getAspectSubscriptionManager().get(Aspect.all()).getEntities().size());
            assertTrue(h.engine.getBox2dSyncSystem().isStepEnabled());
            h.frame(0);
            GameObjectInstance second = h.spawn();
            h.assertComplete(second, 5, 4);
            assertEquals(1, systemCalls[0]);
            assertEquals(10f, sentinel.getPosition().x, 0f);
        }
    }

    @Test
    public void delayedNotificationsKeepBodiesJointsAndImmediatelyAppliedVelocity() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            SpawnPhysicsProbe probe = new SpawnPhysicsProbe(h.engine.getBox2dSyncSystem());
            GameObjectInstance instance = h.spawn();
            Body body = h.player(instance);
            int generation = h.engine.getWorld().getMapper(PhysicsRuntimeBodyComponent.class)
                    .get(instance.requireMember("playerAnimation").entityId()).gen;
            Joint joint = body.getJointList().first().joint;
            body.setLinearVelocity(7, 11);
            body.setAngularVelocity(2);
            h.frame(0);
            assertSame(body, h.player(instance));
            assertSame(joint, body.getJointList().first().joint);
            assertEquals(generation, h.engine.getWorld().getMapper(PhysicsRuntimeBodyComponent.class)
                    .get(instance.requireMember("playerAnimation").entityId()).gen);
            assertEquals(7f, body.getLinearVelocity().x, 0f);
            assertEquals(11f, body.getLinearVelocity().y, 0f);
            assertEquals(2f, body.getAngularVelocity(), 0f);
            assertEquals(2, probe.bodies);
            assertEquals(2, probe.fixtures);
            assertEquals(2, probe.joints);
            int checks = probe.eligibility + probe.cacheChecks;
            h.frame(0);
            assertEquals(checks, probe.eligibility + probe.cacheChecks);
        }
    }

    @Test
    public void composedHierarchyPosesAreReadyImmediately() throws Exception {
        GameObjectAsset asset = asset();
        asset.entities.get(0).transform.rotationRad = MathUtils.PI / 2;
        GameObjectAsset.GameObjectEntityData nested = entity(6, 1, "nested", 10, 20);
        nested.gameObject = new GameObjectAsset.GameObjectData();
        nested.transform.rotationRad = -MathUtils.PI / 2;
        asset.entities.add(nested);
        asset.entities.get(1).parentSourceEntityId = 6;
        asset.entities.get(1).transform.rotationRad = .3f;
        try (Harness h = new Harness(asset)) {
            h.ready();
            Body body = h.player(h.spawn());
            assertEquals(.85f, body.getPosition().x, .0001f);
            assertEquals(2.17f, body.getPosition().y, .0001f);
            assertEquals(.3f, body.getAngle(), .0001f);
        }
    }

    @Test
    public void gearWaitsForBothSourceJointsEvenWhenListedFirst() throws Exception {
        GameObjectAsset asset = asset();
        physical(asset.entities.get(3), true);
        asset.entities.get(3).physicsBody.type = 0;
        asset.joints.clear();
        GameObjectAsset.GameObjectJointData gear = joint(3, 2, 3);
        gear.type = PhysicsJointComponent.TYPE_GEAR;
        gear.distance = null;
        gear.gear = new GameObjectAsset.GearJointData();
        gear.gear.jointALocalId = 1;
        gear.gear.jointBLocalId = 2;
        gear.gear.ratio = 1;
        asset.joints.add(gear);
        for (int i = 1; i <= 2; i++) {
            GameObjectAsset.GameObjectJointData source = joint(i, 4, i + 1);
            source.type = PhysicsJointComponent.TYPE_REVOLUTE;
            source.distance = null;
            source.revolute = new GameObjectAsset.RevoluteJointData();
            asset.joints.add(source);
        }
        try (Harness h = new Harness(asset)) {
            h.ready();
            GameObjectInstance instance = h.spawn();
            h.assertComplete(instance, 3, 3);
            h.frame(0);
            h.assertComplete(instance, 3, 3);
            instance.despawn();
            h.barrier();
            assertEquals(0, h.nativeWorld().getBodyCount());
            assertEquals(0, h.nativeWorld().getJointCount());
        }
    }

    @Test
    public void synchronousSpawnInsideGameplaySystemIsAlreadyComplete() throws Exception {
        try (Harness h = new Harness(asset())) {
            GameObjectInstance[] result = {null};
            h.engine.setConfigurationCustomizer(b -> b.with(new BaseSystem() {
                @Override
                protected void processSystem() {
                    if (result[0] != null) return;
                    result[0] = h.spawn();
                    h.assertComplete(result[0], 2, 2);
                    h.player(result[0]).setLinearVelocity(9, 8);
                }
            }));
            h.ready();
            h.frame(0);
            Body body = h.player(result[0]);
            h.frame(0);
            assertSame(body, h.player(result[0]));
            assertEquals(9f, body.getLinearVelocity().x, 0f);
        }
    }

    @Test
    public void lockedSynchronousSpawnRefusesBeforeMutationAndDeferredSpawnCompletesLater() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            h.rawBody(-10, -10, false, true);
            h.rawBody(-10, -10, true, true);
            int[] contacts = {0};
            GameObjectInstance[] result = {null};
            List<Throwable> failures = new ArrayList<>();
            h.nativeWorld().setContactListener(new ContactListener() {
                @Override
                public void beginContact(Contact contact) {
                    if (contacts[0]++ != 0) return;
                    assertTrue(h.nativeWorld().isLocked());
                    int nextEntity = h.fixture.sceneA.nextEntityStableId;
                    int nextShape = h.fixture.sceneA.nextPhysicsShapeId;
                    IllegalStateException error = assertThrows(IllegalStateException.class, h::spawn);
                    assertTrue(error.getMessage().contains("locked"));
                    assertEquals(nextEntity, h.fixture.sceneA.nextEntityStableId);
                    assertEquals(nextShape, h.fixture.sceneA.nextPhysicsShapeId);
                    assertEquals(2, h.nativeWorld().getBodyCount());
                    h.engine.api().gameObjects().spawnDeferred("declared", 100, 200, instance -> {
                        assertFalse(h.nativeWorld().isLocked());
                        h.assertComplete(instance, 4, 2);
                        result[0] = instance;
                    }, failures::add);
                    assertNull(result[0]);
                }

                @Override
                public void endContact(Contact c) {
                }

                @Override
                public void preSolve(Contact c, Manifold m) {
                }

                @Override
                public void postSolve(Contact c, ContactImpulse i) {
                }
            });
            h.frame(1f / 60);
            assertTrue(contacts[0] > 0);
            assertNull(result[0]);
            h.frame(0);
            assertNotNull(result[0]);
            assertTrue(failures.toString(), failures.isEmpty());
        }
    }

    @Test
    public void nonPhysicalSpawnRemainsAllowedInsideContactCallback() throws Exception {
        GameObjectAsset visual = asset();
        visual.joints.clear();
        for (GameObjectAsset.GameObjectEntityData e : visual.entities) {
            e.physicsBody = null;
            e.physicsShapes.clear();
        }
        try (Harness h = new Harness(visual)) {
            h.ready();
            h.rawBody(-10, -10, false, true);
            h.rawBody(-10, -10, true, true);
            GameObjectInstance[] result = {null};
            h.nativeWorld().setContactListener(new ContactListener() {
                @Override
                public void beginContact(Contact c) {
                    assertTrue(h.nativeWorld().isLocked());
                    result[0] = h.spawn();
                    assertNull(h.player(result[0]));
                    assertEquals(2, h.nativeWorld().getBodyCount());
                }

                @Override
                public void endContact(Contact c) {
                }

                @Override
                public void preSolve(Contact c, Manifold m) {
                }

                @Override
                public void postSolve(Contact c, ContactImpulse i) {
                }
            });
            h.frame(1f / 60);
            assertNotNull(result[0]);
        }
    }

    @Test
    public void emptyPhysicsDefinitionDoesNotRequireNativeCreationUnderLock() throws Exception {
        GameObjectAsset empty = asset();
        empty.joints.clear();
        for (GameObjectAsset.GameObjectEntityData e : empty.entities) e.physicsShapes.clear();
        try (Harness h = new Harness(empty)) {
            h.ready();
            h.rawBody(-10, -10, false, true);
            h.rawBody(-10, -10, true, true);
            GameObjectInstance[] result = {null};
            h.nativeWorld().setContactListener(new ContactListener() {
                @Override
                public void beginContact(Contact c) {
                    assertTrue(h.nativeWorld().isLocked());
                    result[0] = h.spawn();
                    assertNull(h.player(result[0]));
                }

                @Override
                public void endContact(Contact c) {
                }

                @Override
                public void preSolve(Contact c, Manifold m) {
                }

                @Override
                public void postSolve(Contact c, ContactImpulse i) {
                }
            });
            h.frame(1f / 60);
            assertNotNull(result[0]);
            assertEquals(2, h.nativeWorld().getBodyCount());
        }
    }

    @Test
    public void invalidPositionAndDisabledPhysicsFailBeforeAllocation() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            int next = h.fixture.sceneA.nextEntityStableId;
            assertThrows(IllegalArgumentException.class, () -> h.engine.api().gameObjects().spawn("declared", Float.NaN, 0));
            assertEquals(next, h.fixture.sceneA.nextEntityStableId);
            assertEquals(0, h.nativeWorld().getBodyCount());
        }
        try (Harness h = new Harness(asset())) {
            h.fixture.sceneA.physicsEnabled = false;
            h.ready();
            int next = h.fixture.sceneA.nextEntityStableId;
            assertThrows(IllegalStateException.class, h::spawn);
            assertEquals(next, h.fixture.sceneA.nextEntityStableId);
            assertNull(h.engine.api().physics().box2dWorld());
        }
    }

    @Test
    public void removingBodyBeforeObservationRejectsSurvivingAuthoredJoint() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            GameObjectInstance instance = h.spawn();
            int player = instance.requireMember("playerAnimation").entityId();
            h.engine.getWorld().getMapper(games.pixscape.runtime.component.physics.PhysicsBodyComponent.class).remove(player);
            h.engine.getWorld().getMapper(games.pixscape.runtime.component.physics.PhysicsCompiledFixturesComponent.class).remove(player);
            // Removing only the body leaves the instance's authored joint dangling.
            // This must fail at publication, not silently disappear from native Physics.
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> h.frame(0));
            assertTrue(failure.getMessage(), failure.getMessage().contains("Joint publication"));
        }
    }

    @Test
    public void failureBeforeSceneRetirementLeavesRequestsAndCallbackExceptionsDoNotRedeliver() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            List<String> events = new ArrayList<>();
            h.engine.api().gameObjects().spawnDeferred("declared", 0, 0, instance -> {
                events.add("success");
                throw new IllegalStateException("User callback failed");
            }, error -> events.add("failure"));
            assertThrows(IllegalArgumentException.class, () -> h.engine.beginLoadScene("unknown"));
            h.frame(0);
            h.frame(0);
            assertEquals(List.of("success"), events);
            assertEquals(2, h.nativeWorld().getBodyCount());
        }
    }

    @Test
    public void bodyFailureRollsBackOnlyAttemptAndCanRetry() throws Exception {
        failureAndRetry(1);
    }

    @Test
    public void fixtureFailureRollsBackCandidateAndEarlierBodiesAndCanRetry() throws Exception {
        failureAndRetry(2);
    }

    @Test
    public void jointFailureRollsBackEarlierJointAndAllBodiesAndCanRetry() throws Exception {
        failureAndRetry(3);
    }

    @Test
    public void scaledFactoryRejectsPhysicalResizeAndRollsBackPartialUnitSpawn() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            var factory = h.engine.api().gameObjects().prepare("declared");
            var policy = games.pixscape.runtime.api.GameObjectFactory.Footprints.SCALE_AUTHORED;
            GameObjectInstance existing = h.spawn();
            Body body = h.player(existing);
            int traversal = h.hierarchy().topology().traversalSize;
            assertThrows(IllegalArgumentException.class, () -> factory.spawnScaled(100, 200, 0, .9f, policy));
            SpawnPhysicsProbe probe = new SpawnPhysicsProbe(h.engine.getBox2dSyncSystem());
            probe.failJoint = 2;
            assertThrows(IllegalStateException.class, () -> factory.spawnScaled(100, 200, 0, 1, policy));
            assertEquals(traversal, h.hierarchy().topology().traversalSize);
            assertEquals(2, h.nativeWorld().getBodyCount());
            assertEquals(2, h.nativeWorld().getJointCount());
            assertSame(body, h.player(existing));
            probe.failJoint = 0;
            h.assertComplete(factory.spawnScaled(100, 200, 0, 1, policy), 4, 4);
        }
    }

    private void failureAndRetry(int kind) throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            GameObjectInstance existing = h.spawn();
            Body body = h.player(existing);
            body.setLinearVelocity(8, 9);
            Joint joint = body.getJointList().first().joint;
            int traversal = h.hierarchy().topology().traversalSize;
            SpawnPhysicsProbe probe = new SpawnPhysicsProbe(h.engine.getBox2dSyncSystem());
            if (kind == 1) probe.failBody = 2;
            if (kind == 2) probe.failFixture = 2;
            if (kind == 3) probe.failJoint = 2;
            assertThrows(IllegalStateException.class, h::spawn);
            assertEquals(2, h.nativeWorld().getBodyCount());
            assertEquals(2, h.nativeWorld().getJointCount());
            assertEquals(traversal, h.hierarchy().topology().traversalSize);
            assertSame(body, h.player(existing));
            assertSame(joint, body.getJointList().first().joint);
            probe.failBody = probe.failFixture = probe.failJoint = 0;
            GameObjectInstance retry = h.spawn();
            h.assertComplete(retry, 4, 4);
            h.frame(0);
            assertSame(body, h.player(existing));
            assertEquals(8f, body.getLinearVelocity().x, 0f);
            existing.despawn();
            retry.despawn();
            h.barrier();
            assertEquals(0, h.nativeWorld().getBodyCount());
            assertEquals(0, h.nativeWorld().getJointCount());
        }
    }

    @Test
    public void unmaterializableAuthoredJointFailsEntireSpawn() throws Exception {
        GameObjectAsset asset = asset();
        asset.joints.get(1).bodyBLocalEntityId = 4;
        try (Harness h = new Harness(asset)) {
            h.ready();
            assertThrows(IllegalStateException.class, h::spawn);
            assertEquals(0, h.nativeWorld().getBodyCount());
            assertEquals(0, h.nativeWorld().getJointCount());
            h.frame(0);
            assertEquals(0, h.nativeWorld().getBodyCount());
        }
    }

    @Test
    public void deferredSuccessFailureAndCallbackSubmissionsHaveSeparateDelivery() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            List<String> events = new ArrayList<>();
            h.engine.api().gameObjects().spawnDeferred("declared", 100, 200, instance -> {
                h.assertComplete(instance, 2, 2);
                events.add("success");
                h.engine.api().gameObjects().spawnDeferred("missing", 0, 0,
                        unused -> fail("Missing asset succeeded"), error -> events.add("missing"));
            }, error -> fail(error.toString()));
            assertTrue(events.isEmpty());
            h.frame(0);
            assertEquals(List.of("success"), events);
            h.frame(0);
            assertEquals(List.of("success", "missing"), events);
            SpawnPhysicsProbe probe = new SpawnPhysicsProbe(h.engine.getBox2dSyncSystem());
            probe.failFixture = 2;
            h.engine.api().gameObjects().spawnDeferred("declared", 0, 0,
                    unused -> fail("Injected failure succeeded"), error -> events.add("fixture"));
            h.frame(0);
            assertEquals(List.of("success", "missing", "fixture"), events);
            assertEquals(2, h.nativeWorld().getBodyCount());
            assertEquals(2, h.nativeWorld().getJointCount());
        }
    }

    @Test
    public void sceneReplacementAndDisposalCancelQueuedRequestsExactlyOnce() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            List<Throwable> failures = new ArrayList<>();
            h.engine.api().gameObjects().spawnDeferred("declared", 0, 0, unused -> fail(), failures::add);
            h.engine.loadScene("A");
            assertEquals(1, failures.size());
            assertTrue(failures.get(0).getMessage().contains("cancelled"));
            h.frame(0);
            assertEquals(0, h.nativeWorld().getBodyCount());
            h.engine.api().gameObjects().spawnDeferred("declared", 0, 0, unused -> fail(), failures::add);
            h.engine.dispose();
            assertEquals(2, failures.size());
        }
    }

    @Test
    public void sceneChangeInSuccessCallbackCancelsRemainingBatch() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            List<String> events = new ArrayList<>();
            h.engine.api().gameObjects().spawnDeferred("declared", 0, 0,
                    instance -> {
                        events.add("first");
                        h.engine.loadScene("A");
                    }, error -> fail());
            h.engine.api().gameObjects().spawnDeferred("declared", 0, 0,
                    instance -> fail("Retired request succeeded"), error -> events.add("cancelled"));
            h.frame(0);
            assertEquals(List.of("first", "cancelled"), events);
            assertEquals(0, h.nativeWorld().getBodyCount());
        }
    }

    @Test
    public void nullRemainsLegitimateForNonPhysicalAndEmptyMembersAndDeletedHandles() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            GameObjectInstance instance = h.spawn();
            assertNull(h.body(null));
            assertNull(h.body(instance.root()));
            assertNull(h.body(instance.requireMember("visualOnly")));
            assertNull(h.body(instance.requireMember("emptyPhysics")));
            EntityRef player = instance.requireMember("playerAnimation");
            assertNotNull(h.body(player));
            instance.despawn();
            h.barrier();
            assertNull(h.body(player));
            assertEquals(0, h.nativeWorld().getBodyCount());
        }
    }

    @Test
    public void spawnWorkDoesNotGrowWithExistingBodies() throws Exception {
        try (Harness h = new Harness(asset())) {
            h.ready();
            for (int i = 0; i < 50; i++) h.spawn();
            h.frame(0);
            SpawnPhysicsProbe probe = new SpawnPhysicsProbe(h.engine.getBox2dSyncSystem());
            h.spawn();
            assertEquals(2, probe.bodies);
            assertEquals(2, probe.joints);
            assertTrue(probe.eligibility < 20);
            assertTrue(probe.cacheChecks < 20);
            h.frame(0);
            assertEquals(2, probe.bodies);
            assertEquals(2, probe.joints);
        }
    }

    static final class Harness implements AutoCloseable {
        final PixscapeEnginePhysicsLifecycleTest fixtureSupport = new PixscapeEnginePhysicsLifecycleTest();
        final PixscapeEnginePhysicsLifecycleTest.EngineFixture fixture;
        final PixscapeEngine engine;

        Harness(GameObjectAsset asset) throws Exception {
            fixtureSupport.installApplication();
            fixture = PixscapeEnginePhysicsLifecycleTest.createEngineFixture();
            engine = fixture.engine;
            fixture.sceneA.physicsEnabled = true;
            fixture.sceneA.pixelsPerMeter = 100;
            fixture.sceneA.gravityX = 0;
            fixture.sceneA.gravityY = -10;
            new GameObjectAssetLoader().save(fixture.projectDir.child("gameobjects/declared.gameobject"), asset);
        }

        void ready() {
            engine.loadScene("A");
        }

        void frame(float delta) {
            engine.update(delta);
            engine.render();
        }

        GameObjectInstance spawn() {
            return engine.api().gameObjects().spawn("declared", 100, 200);
        }

        Body body(EntityRef entity) {
            return engine.api().physics().body(entity);
        }

        Body player(GameObjectInstance instance) {
            return body(instance.requireMember("playerAnimation"));
        }

        World nativeWorld() {
            return engine.api().physics().box2dWorld();
        }

        GameObjectHierarchySystem hierarchy() {
            return engine.getWorld().getSystem(GameObjectHierarchySystem.class);
        }

        void barrier() {
            ((SceneLoadingInvocationStrategy) engine.getWorld().getInvocationStrategy()).synchronizeEntitySubscriptions();
        }

        void assertComplete(GameObjectInstance instance, int bodies, int joints) {
            assertNotNull(player(instance));
            assertNotNull(body(instance.requireMember("otherBody")));
            assertEquals(bodies, nativeWorld().getBodyCount());
            assertEquals(joints, nativeWorld().getJointCount());
            assertTrue(hierarchy().worldTransforms().isResolved(instance.requireMember("playerAnimation").entityId()));
        }

        Body rawBody(float x, float y, boolean dynamic, boolean fixture) {
            BodyDef def = new BodyDef();
            def.type = dynamic ? BodyDef.BodyType.DynamicBody : BodyDef.BodyType.StaticBody;
            def.position.set(x, y);
            Body body = nativeWorld().createBody(def);
            if (fixture) {
                PolygonShape shape = new PolygonShape();
                shape.setAsBox(.5f, .5f);
                body.createFixture(shape, 1);
                shape.dispose();
            }
            return body;
        }

        @Override
        public void close() {
            engine.dispose();
            fixtureSupport.restoreApplication();
        }
    }

    static GameObjectAsset asset() {
        GameObjectAsset asset = new GameObjectAsset();
        asset.rootSourceEntityId = 1;
        GameObjectAsset.GameObjectEntityData root = entity(1, -1, "root", 0, 0);
        root.gameObject = new GameObjectAsset.GameObjectData();
        asset.entities.add(root);
        GameObjectAsset.GameObjectEntityData player = entity(2, 1, "playerAnimation", 5, 7);
        physical(player, true);
        asset.entities.add(player);
        GameObjectAsset.GameObjectEntityData other = entity(3, 1, "otherBody", 105, 7);
        physical(other, true);
        asset.entities.add(other);
        GameObjectAsset.GameObjectEntityData empty = entity(4, 1, "emptyPhysics", 0, 0);
        physical(empty, false);
        asset.entities.add(empty);
        asset.entities.add(entity(5, 1, "visualOnly", 0, 0));
        asset.joints.add(joint(1, 2, 3));
        asset.joints.add(joint(2, 2, 3));
        return asset;
    }

    static GameObjectAsset.GameObjectJointData joint(int id, int a, int b) {
        GameObjectAsset.GameObjectJointData joint = new GameObjectAsset.GameObjectJointData();
        joint.jointLocalId = id;
        joint.type = PhysicsJointComponent.TYPE_DISTANCE;
        joint.bodyALocalEntityId = a;
        joint.bodyBLocalEntityId = b;
        joint.distance = new GameObjectAsset.DistanceJointData();
        joint.distance.lengthM = 1;
        return joint;
    }

    static GameObjectAsset.GameObjectEntityData entity(int id, int parent, String name, float x, float y) {
        GameObjectAsset.GameObjectEntityData e = new GameObjectAsset.GameObjectEntityData();
        e.sourceEntityId = id;
        e.parentSourceEntityId = parent;
        e.transform = new GameObjectAsset.TransformData();
        e.transform.x = x;
        e.transform.y = y;
        e.transform.scaleX = e.transform.scaleY = 1;
        e.entityIndex = new GameObjectAsset.EntityIndexData();
        e.identity = new GameObjectAsset.IdentityData();
        e.identity.name = name;
        return e;
    }

    static void physical(GameObjectAsset.GameObjectEntityData e, boolean fixture) {
        e.physicsBody = new GameObjectAsset.PhysicsBodyData();
        e.physicsBody.type = 2;
        if (fixture) {
            GameObjectAsset.PhysicsShapeData shape = new GameObjectAsset.PhysicsShapeData();
            shape.localShapeId = e.sourceEntityId;
            shape.geometry = new PhysicsGeometryData();
            shape.geometry.shapeType = PhysicsGeometryData.SHAPE_BOX;
            e.physicsShapes.add(shape);
        }
    }
}
