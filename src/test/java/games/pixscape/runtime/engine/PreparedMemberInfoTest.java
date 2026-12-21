package games.pixscape.runtime.engine;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.api.GameObjectFactory;
import games.pixscape.runtime.api.GameObjectFactory.Footprints;
import games.pixscape.runtime.api.GameObjectMemberInfo;
import games.pixscape.runtime.api.MemberPlacement;
import games.pixscape.runtime.component.LayerComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.Harness;
import games.pixscape.runtime.gameobject.GameObjectAsset;
import games.pixscape.runtime.gameobject.GameObjectAssetLoader;
import org.junit.Test;

import static games.pixscape.runtime.engine.PixscapeEngineGameObjectSpawnTest.entity;
import static org.junit.Assert.*;

public class PreparedMemberInfoTest {
    private static GameObjectAsset model() {
        GameObjectAsset asset = new GameObjectAsset();
        asset.rootSourceEntityId = 1;
        var root = entity(1, -1, "root", 0, 0);
        root.gameObject = new GameObjectAsset.GameObjectData();
        root.transform.originX = 12;
        root.transform.originY = -8;
        root.transform.scaleX = root.transform.scaleY = 1.25f;
        root.transform.rotationRad = .37f;
        var parent = entity(7, 1, "branch", 20, -8);
        parent.gameObject = new GameObjectAsset.GameObjectData();
        parent.transform.originX = -13;
        parent.transform.originY = 9;
        parent.transform.rotationRad = -.63f;
        parent.transform.scaleX = parent.transform.scaleY = 1.75f;
        parent.spatialFootprint = new SpatialFootprintComponent();
        parent.spatialFootprint.localOffsetXPx = 4;
        parent.spatialFootprint.localOffsetYPx = -2;
        parent.spatialFootprint.radiusPx = 11;
        var leaf = entity(4, 7, "leaf", -4, 23);
        leaf.transform.scaleX = -.5f;
        leaf.transform.scaleY = 1.5f;
        leaf.transform.originX = 6;
        leaf.transform.originY = 2;
        leaf.transform.rotationRad = .91f;
        leaf.dimensions = new GameObjectAsset.DimensionsData();
        leaf.dimensions.width = 32;
        leaf.dimensions.height = 18;
        leaf.animation = new GameObjectAsset.AnimationData();
        leaf.animation.animationAssetIds.add(42, 71);
        var flat = entity(9, 1, "flat", 0, 0);
        flat.transform.scaleY = 0f;
        asset.entities.add(leaf, parent, root, flat);
        asset.entities.add(entity(12, 1, "plain", 8, 9));
        asset.entities.add(entity(14, 1, "duplicate", 7, 0));
        asset.entities.add(entity(16, 1, "duplicate", 8, 0));
        return asset;
    }

    @Test
    public void scaledSpawnKeepsLocalMirrorsAndOnlyScalesEachOwnerOnce() throws Exception {
        GameObjectAsset asset = model();
        asset.entities.add(entity(17, 7, "sibling", 2, 4));
        try (Harness h = new Harness(asset)) {
            h.ready();
            int layer = h.engine.api().entities().requireStableId(1).entityId();
            h.engine.getWorld().getMapper(LayerComponent.class).get(layer).spatialEnabled = true;
            var factory = h.engine.api().gameObjects().prepare("declared");
            var original = factory.spawn(40, -20);
            int traversal = h.hierarchy().topology().traversalSize;
            for (float size : new float[]{0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.MAX_VALUE / 8, Float.MAX_VALUE}) {
                assertThrows(IllegalArgumentException.class,
                        () -> factory.spawnScaled(40, -20, 0, size, Footprints.SCALE_AUTHORED));
            }
            assertThrows(IllegalArgumentException.class, () -> factory.spawnScaled(0, 0, 0, 1, null));
            assertEquals(traversal, h.hierarchy().topology().traversalSize);
            MemberPlacement p = new MemberPlacement();
            Vector2 expected = new Vector2();
            Vector2 actual = new Vector2();
            for (Footprints policy : Footprints.values()) {
                for (float size : new float[]{.9f, 1f, 1.1f}) {
                    var instance = factory.spawnScaled(40, -20, 0, size, policy);
                    factory.requireMemberInfo("leaf").copyPlacement(size, p);
                    assertEquals(1.25f * size, instance.root().transform().scaleX(), 0f);
                    var owner = instance.requireMember("branch");
                    var leaf = instance.requireMember("leaf");
                    int id = leaf.entityId();
                    var poses = h.hierarchy().worldTransforms();
                    assertEquals(40 + p.x, poses.x[id], .0001f);
                    assertEquals(-20 + p.y, poses.y[id], .0001f);
                    assertEquals(p.scaleX, poses.scaleX[id], .00001f);
                    assertEquals(p.scaleY, poses.scaleY[id], .00001f);
                    assertTrue(poses.scaleX[id] < 0);
                    assertEquals(owner.entityId(), leaf.spatial().resolvedOwner().entityId());
                    assertEquals(owner.entityId(), instance.requireMember("sibling").spatial().resolvedOwner().entityId());
                    assertNull(instance.requireMember("plain").spatial().resolvedOwner());
                    float factor = policy == Footprints.SCALE_AUTHORED ? size : 1f;
                    assertEquals(4 * factor, owner.spatial().footprintOffsetX(), 0f);
                    assertEquals(-2 * factor, owner.spatial().footprintOffsetY(), 0f);
                    assertEquals(11 * factor, owner.spatial().footprintRadius(), 0f);
                    assertTrue(p.footprintCenter(factor, expected));
                    assertTrue(leaf.spatial().center(actual));
                    // Spatial rotates with the LibGDX sine table, placement with the affine basis.
                    assertEquals(40 + expected.x, actual.x, .003f);
                    assertEquals(-20 + expected.y, actual.y, .003f);
                    h.frame(0);
                    if (size == 1f) {
                        int prior = original.requireMember("leaf").entityId();
                        assertEquals(poses.x[prior], poses.x[id], 0f);
                        assertEquals(poses.y[prior], poses.y[id], 0f);
                        assertEquals(poses.scaleX[prior], poses.scaleX[id], 0f);
                        assertEquals(poses.scaleY[prior], poses.scaleY[id], 0f);
                    }
                    assertEquals(11f, original.requireMember("branch").spatial().footprintRadius(), 0f);
                    instance.despawn();
                }
            }
            original.despawn();
            h.ready();
            assertThrows(IllegalStateException.class, () -> factory.spawnScaled(0, 0, 0, 1, Footprints.KEEP_AUTHORED));
            int nextLayer = h.engine.api().entities().requireStableId(1).entityId();
            h.engine.getWorld().getMapper(LayerComponent.class).get(nextLayer).spatialEnabled = true;
            var fresh = h.engine.api().gameObjects().prepare("declared").spawnScaled(0, 0, 0, 2, Footprints.SCALE_AUTHORED);
            assertEquals(22f, fresh.requireMember("branch").spatial().footprintRadius(), 0f);
        }
    }

    @Test
    public void preparedNamesMatchInstancesAndNestedPosesMatchPublication() throws Exception {
        try (Harness h = new Harness(model())) {
            h.ready();
            int layer = h.engine.api().entities().requireStableId(1).entityId();
            h.engine.getWorld().getMapper(LayerComponent.class).get(layer).spatialEnabled = true;
            var factory = h.engine.api().gameObjects().prepare("declared");
            var out = new MemberPlacement();
            var leaf = factory.requireMemberInfo("leaf");
            assertTrue(leaf.hasAnimation(42));
            assertTrue(leaf.hasAnimation(71));
            assertFalse(leaf.hasAnimation(72));
            assertFalse(factory.requireMemberInfo("branch").hasAnimation(42));
            for (float size : new float[]{1f, 1.7f}) {
                leaf.copyPlacement(size, out);
                assertEquals(32, out.width, 0);
                assertEquals(18, out.height, 0);
                assertEquals(6, out.originX, 0);
                assertEquals(2, out.originY, 0);
                assertEquals(MemberPlacement.Footprint.INHERITED, out.footprint);
                assertEquals(4, out.footprintOffsetX, 0);
                assertEquals(-2, out.footprintOffsetY, 0);
                assertEquals(11, out.footprintRadius, 0);
                var instance = factory.spawn(0, 0);
                for (String name : new String[]{null, "", " ", "root", "Leaf", "leaf ", "duplicate"}) {
                    var error = assertThrows(IllegalArgumentException.class, () -> instance.requireMember(name));
                    assertEquals(error.getMessage(), assertThrows(IllegalArgumentException.class,
                            () -> factory.requireMemberInfo(name)).getMessage());
                }
                var root = instance.root().transform();
                root.setScale(root.scaleX() * size, root.scaleY() * size);
                h.frame(0);
                var visual = instance.requireMember("leaf");
                int id = visual.entityId();
                int owner = instance.requireMember("branch").entityId();
                assertEquals(owner, visual.spatial().resolvedOwner().entityId());
                var poses = h.hierarchy().worldTransforms();
                assertEquals(poses.x[owner], out.ownerX, .0001f);
                assertEquals(poses.y[owner], out.ownerY, .0001f);
                assertEquals(poses.rotationRad[owner], out.ownerRotationRad, .00001f);
                assertEquals(poses.x[id], out.x, .0001f);
                assertEquals(poses.y[id], out.y, .0001f);
                assertEquals(poses.rotationRad[id], out.rotationRad, .00001f);
                assertEquals(poses.scaleX[id], out.scaleX, .00001f);
                assertEquals(poses.scaleY[id], out.scaleY, .00001f);
                assertEquals(poses.m00[id], out.frame.m00, .00001f);
                assertEquals(poses.m01[id], out.frame.m01, .00001f);
                assertEquals(poses.m02[id], out.frame.m02, .0001f);
                assertEquals(poses.m10[id], out.frame.m10, .00001f);
                assertEquals(poses.m11[id], out.frame.m11, .00001f);
                assertEquals(poses.m12[id], out.frame.m12, .0001f);
                Vector2 feet = new Vector2();
                assertTrue(out.footprintCenter(size, feet));
                // The two parent rotations sum to -.26. Owner translation already includes size.
                float dx = (float) (4 * Math.cos(-.26) + 2 * Math.sin(-.26));
                float dy = (float) (4 * Math.sin(-.26) - 2 * Math.cos(-.26));
                assertEquals(poses.x[owner] + dx * size, feet.x, .0001f);
                assertEquals(poses.y[owner] + dy * size, feet.y, .0001f);
                Vector2 live = new Vector2();
                assertTrue(visual.spatial().center(live));
                // Spatial uses the renderer's MathUtils lookup table, with unscaled lengths.
                float cos = MathUtils.cos(poses.rotationRad[owner]);
                float sin = MathUtils.sin(poses.rotationRad[owner]);
                assertEquals(poses.x[owner] + 4 * cos + 2 * sin, live.x, 0f);
                assertEquals(poses.y[owner] + 4 * sin - 2 * cos, live.y, 0f);
                Vector2 image = visual.transform().center(new Vector2());
                Vector2 expected = new Vector2(10, 7);
                out.frame.applyTo(expected);
                assertTrue(expected.epsilonEquals(image, .0001f));
                root.moveBy(40, -10);
                assertEquals(image, visual.transform().center(new Vector2()));
                Vector2 pending = new Vector2();
                assertTrue(visual.spatial().center(pending));
                assertEquals(live, pending);
                out.frame.idt();
                factory.requireMemberInfo("branch").copyPlacement(size, out);
                assertEquals(MemberPlacement.Footprint.OWN, out.footprint);
                assertEquals(poses.m02[owner], out.frame.m02, .0001f);
                assertEquals(poses.x[owner], out.x, .0001f);
                assertEquals(out.x, out.ownerX, 0);
                Vector2 own = new Vector2();
                assertTrue(out.footprintCenter(size, own));
                assertEquals(feet, own);
                h.frame(0);
                assertTrue(visual.spatial().center(pending));
                assertTrue(pending.epsilonEquals(live.x + 40, live.y - 10, .0001f));
                factory.requireMemberInfo("plain").copyPlacement(size, out);
                assertFalse(out.footprintCenter(size, own));
                assertEquals(feet, own);
                assertFalse(instance.requireMember("plain").spatial().center(own));
                assertEquals(feet, own);
                assertEquals(MemberPlacement.Footprint.NONE, out.footprint);
                assertArrayEquals(new float[10], new float[]{out.ownerX, out.ownerY, out.ownerRotationRad,
                        out.footprintOffsetX, out.footprintOffsetY, out.footprintRadius, out.width, out.height,
                        out.originX, out.originY}, 0f);
            }
        }
    }

    @Test
    public void invalidPlacementAndRetiredViewsFailExplicitly() throws Exception {
        try (Harness h = new Harness(model())) {
            h.ready();
            var api = h.engine.api().gameObjects();
            var factory = api.prepare("declared");
            var view = factory.requireMemberInfo("leaf");
            var out = new MemberPlacement();
            view.copyPlacement(1f, out);
            float priorX = out.frame.m02, priorScale = out.scaleY;
            for (float size : new float[]{0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.MAX_VALUE}) {
                assertThrows(IllegalArgumentException.class, () -> view.copyPlacement(size, out));
            }
            assertThrows(IllegalArgumentException.class, () -> view.copyPlacement(1, null));
            assertThrows(IllegalArgumentException.class, () -> factory.requireMemberInfo("flat").copyPlacement(1, out));
            assertEquals(priorX, out.frame.m02, 0);
            assertEquals(priorScale, out.scaleY, 0);
            assertEquals(MemberPlacement.Footprint.INHERITED, out.footprint);
            var file = h.fixture.projectDir.child("gameobjects/declared.gameobject");
            file.writeString("invalid", false);
            assertThrows(RuntimeException.class, () -> api.prepare("declared", file));
            view.copyPlacement(1, out);
            assertTrue(view.hasAnimation(42));
            new GameObjectAssetLoader().save(file, model());
            var fresh = api.prepare("declared", file).requireMemberInfo("leaf");
            assertThrows(IllegalStateException.class, () -> view.hasAnimation(42));
            assertThrows(IllegalStateException.class, () -> view.copyPlacement(1, out));
            assertThrows(IllegalStateException.class, () -> factory.requireMemberInfo("leaf"));
            fresh.copyPlacement(1, out);
            h.ready();
            assertThrows(IllegalStateException.class, () -> fresh.copyPlacement(1, out));
            assertThrows(IllegalStateException.class, () -> fresh.hasAnimation(42));
            api.prepare("declared").requireMemberInfo("leaf").copyPlacement(1, out);
        }
    }

    @Test
    public void physicalHierarchyCanBeReadButNotResized() throws Exception {
        try (Harness h = new Harness(PixscapeEngineGameObjectSpawnTest.asset())) {
            h.ready();
            var view = h.engine.api().gameObjects().prepare("declared").requireMemberInfo("playerAnimation");
            var out = new MemberPlacement();
            view.copyPlacement(1f, out);
            assertEquals(5, out.x, 0);
            assertThrows(IllegalArgumentException.class, () -> view.copyPlacement(2, out));
        }
    }

    @Test
    public void repeatedReadsReuseViewsAndCallerStorage() throws Exception {
        try (Harness h = new Harness(model())) {
            h.ready();
            var factory = h.engine.api().gameObjects().prepare("declared");
            var view = factory.requireMemberInfo("leaf");
            var out = new MemberPlacement();
            var counter = new AllocationCounter();
            for (int i = 0; i < 10; i++) {
                assertEquals(1100000, read(factory, view, out));
            }
            long start = counter.bytes();
            int result = read(factory, view, out);
            long bytes = counter.bytes() - start;
            assertEquals(1100000, result);
            assertEquals(0, bytes);
        }
    }

    private static int read(GameObjectFactory factory, GameObjectMemberInfo view, MemberPlacement out) {
        int sum = 0;
        for (int i = 0; i < 100000; i++) {
            var member = factory.requireMemberInfo("leaf");
            member.copyPlacement((i & 1) == 0 ? 1f : .8f, out);
            if (member != view || !member.hasAnimation(71) || member.hasAnimation(99) || out.scaleX >= 0f) {
                throw new AssertionError("Invalid prepared view");
            }
            sum += (int) out.footprintRadius;
        }
        return sum;
    }
}
