package games.pixscape.runtime.hierarchy;

import com.artemis.Aspect;
import com.artemis.World;
import com.artemis.WorldConfiguration;
import com.artemis.utils.IntBag;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.spatial.SpatialShapesComponent;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.render.SortKey64;
import games.pixscape.runtime.service.IdentityRegistry;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

public class GameObjectHierarchyValidatorTest {
    private World world;
    private IdentityRegistry identities;
    private SceneMetaRuntime meta;

    @Before
    public void setUp() {
        world = new World(new WorldConfiguration());
        meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 1000;
        identities = new IdentityRegistry();
        identities.bind(world, meta);
    }

    @After
    public void tearDown() {
        identities.bind(null, null);
        world.dispose();
    }

    @Test
    public void invisibleDescendantUsesNearestFootprintInBothValidationModesWithoutRendering() {
        int root = gameObject(1);
        int group = member(2, 1, true);
        int leaf = member(3, 2, false);
        world.getMapper(PixscapeIdentityComponent.class).get(root).name = "Outer";
        world.getMapper(PixscapeIdentityComponent.class).get(group).name = "Inner";
        world.getMapper(PixscapeIdentityComponent.class).get(leaf).name = "Ring";
        world.getMapper(VisibilityComponent.class).create(leaf).visible = false;
        world.getMapper(PhysicsBodyComponent.class).create(leaf);
        world.getMapper(SpatialRepresentationComponent.class).create(leaf);
        var light = world.getMapper(SurfaceLightingComponent.class).create(leaf);
        light.surface = SurfaceLightingComponent.Surface.GROUND;
        light.receiveLight = false;
        validateAll();
        var footprints = world.getMapper(SpatialFootprintComponent.class);
        footprints.create(root);
        Assert.assertTrue(validateAllFailure().getMessage().contains("inherited footprint, 'Outer' entityId=" + root));
        footprints.create(group);
        Assert.assertTrue(validateMemberFailure(leaf).getMessage().contains("inherited footprint, 'Inner' entityId=" + group));
        footprints.create(leaf);
        Assert.assertTrue(validateAllFailure().getMessage().contains("own footprint, 'Ring' entityId=" + leaf));
        Assert.assertSame(light, world.getMapper(SurfaceLightingComponent.class).get(leaf));
        Assert.assertEquals(SurfaceLightingComponent.Surface.GROUND, light.surface);
        Assert.assertEquals(leaf, identities.findByStableId(3));
    }

    @Test
    public void reverseOrderedBodyChainIsIterativeAndReusableAfterFailure() {
        meta.nextEntityStableId = 5000;
        int leaf = member(4096, 4095, false);
        for (int id = 4095; id > 1; id--) {
            world.getMapper(PhysicsBodyComponent.class).create(member(id, id - 1, true));
        }
        int root = gameObject(1);
        world.getMapper(SpatialFootprintComponent.class).create(root);
        var surface = world.getMapper(SurfaceLightingComponent.class).create(leaf);
        surface.surface = SurfaceLightingComponent.Surface.GROUND;
        processAndRebuild();
        var validator = new GameObjectHierarchyValidator(world, identities);
        IntBag all = world.getAspectSubscriptionManager().get(Aspect.all()).getEntities();
        var failure = Assert.assertThrows(IllegalArgumentException.class, () -> validator.validateEntities(all));
        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("inherited footprint"));
        world.getMapper(SpatialFootprintComponent.class).remove(root);
        validator.validateEntities(all);
    }

    @Test
    public void validMemberToRoot() {
        int root = gameObject(1);
        member(2, 1, false);

        validateAll();

        Assert.assertEquals(root, identities.findByStableId(1));
    }

    @Test
    public void inheritedVisualRequiresAnAuthoredRepresentationWithoutRepairingTheScene() {
        int root = gameObject(1);
        int middle = member(2, 1, true);
        int child = member(3, 2, false);
        world.getMapper(games.pixscape.runtime.component.spatial.SpatialFootprintComponent.class).create(root);
        world.getMapper(TextureRegionComponent.class).create(child);
        var representations = world.getMapper(games.pixscape.runtime.component.spatial.SpatialRepresentationComponent.class);
        Assert.assertTrue(validateAllFailure().getMessage().contains("own authored representation"));
        Assert.assertFalse(representations.has(child));
        Assert.assertFalse(representations.has(middle));
        representations.create(child).rectangles = new games.pixscape.runtime.spatial.ActorSpatialRectangles();
        representations.get(child).rectangles.put(0, null, new games.pixscape.runtime.spatial.ActorSpatialRectangleData());
        validateAll();
        Assert.assertFalse(representations.has(root));
        Assert.assertFalse(representations.has(middle));
        Assert.assertFalse(world.getMapper(games.pixscape.runtime.component.spatial.SpatialFootprintComponent.class).has(child));
    }

    @Test
    public void spatialAnimationUsesOnlyCurrentAssetAndClip() {
        int root = gameObject(1);
        int child = member(2, 1, false);
        world.getMapper(games.pixscape.runtime.component.spatial.SpatialFootprintComponent.class).create(root);
        world.getMapper(TextureRegionComponent.class).create(child);
        world.getMapper(AssetRefComponent.class).create(child).assetId = 7;
        var animation = world.getMapper(AnimationComponent.class).create(child);
        animation.currentClip = "idle";
        animation.animationAssetIds.addAll(7, 8);
        var representation = world.getMapper(games.pixscape.runtime.component.spatial.SpatialRepresentationComponent.class).create(child);
        representation.rectangles = new games.pixscape.runtime.spatial.ActorSpatialRectangles();
        representation.rectangles.put(0, null, new games.pixscape.runtime.spatial.ActorSpatialRectangleData());
        representation.rectangles.put(8, "idle", new games.pixscape.runtime.spatial.ActorSpatialRectangleData());
        representation.rectangles.put(7, "run", new games.pixscape.runtime.spatial.ActorSpatialRectangleData());
        Assert.assertTrue(validateAllFailure().getMessage().contains("own authored representation"));
        representation.rectangles.put(7, "idle", new games.pixscape.runtime.spatial.ActorSpatialRectangleData());
        validateAll();
    }

    @Test
    public void missingParentIsRejected() {
        int child = member(2, 99, false);

        IllegalArgumentException failure = validateMemberFailure(child);

        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("does not resolve"));
    }

    @Test
    public void parentWithoutGameObjectComponentIsRejected() {
        entity(1);
        int child = member(2, 1, false);

        IllegalArgumentException failure = validateMemberFailure(child);

        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("is not a Game Object"));
    }

    @Test
    public void selfParentIsRejected() {
        int root = gameObject(1);
        world.getMapper(GameObjectMemberComponent.class).create(root).parentStableId = 1;

        IllegalArgumentException failure = validateMemberFailure(root);

        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("own parent"));
    }

    @Test
    public void memberWithoutStableIdentityIsRejected() {
        gameObject(1);
        int child = world.create();
        world.getMapper(TransformComponent.class).create(child);
        world.getMapper(GameObjectMemberComponent.class).create(child).parentStableId = 1;

        IllegalArgumentException failure = validateMemberFailure(child);

        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("positive persistent stable ID"));
    }

    @Test
    public void twoLevelNestingIsValid() {
        gameObject(1);
        member(2, 1, true);
        member(3, 2, false);

        validateAll();
    }

    @Test
    public void deepNestingIsValid() {
        gameObject(1);
        for (int stableId = 2; stableId <= 64; stableId++) {
            member(stableId, stableId - 1, stableId < 64);
        }

        validateAll();
    }

    @Test
    public void directCycleIsRejected() {
        int first = member(1, 2, true);
        member(2, 1, true);

        IllegalArgumentException failure = validateMemberFailure(first);

        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("cycle"));
    }

    @Test
    public void indirectCycleIsRejected() {
        int first = member(1, 2, true);
        member(2, 3, true);
        member(3, 1, true);

        IllegalArgumentException failure = validateMemberFailure(first);

        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("cycle"));
    }

    @Test
    public void stableIdLookupDoesNotFollowReusedEcsId() {
        int oldRoot = gameObject(1);
        int child = member(2, 1, false);
        processAndRebuild();
        new GameObjectHierarchyValidator(world, identities).validateMember(child);

        world.delete(oldRoot);
        world.process();
        int replacement = gameObject(3);
        processAndRebuild();

        Assert.assertEquals(oldRoot, replacement);
        Assert.assertEquals(-1, identities.findByStableId(1));
        Assert.assertEquals(replacement, identities.findByStableId(3));
        IllegalArgumentException failure = Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new GameObjectHierarchyValidator(world, identities).validateMember(child));
        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("stableId 1"));
    }

    @Test
    public void parentedPhysicsIsValidWithUnitScaleAncestry() {
        gameObject(1);
        int child = member(2, 1, false);
        world.getMapper(PhysicsBodyComponent.class).create(child);

        validateAll();
    }

    @Test
    public void physicsOnGameObjectRootIsValidAndOwnScaleRemainsAllowed() {
        int root = gameObject(1);
        world.getMapper(PhysicsBodyComponent.class).create(root);
        TransformComponent transform = world.getMapper(TransformComponent.class).get(root);
        transform.scaleX = transform.scaleY = 2f;

        validateAll();
    }

    @Test
    public void physicsAncestorMustUseUnitScaleAtEveryDepth() {
        int root = gameObject(1);
        int middle = member(2, 1, true);
        int child = member(3, 2, false);
        world.getMapper(PhysicsBodyComponent.class).create(child);
        world.getMapper(TransformComponent.class).get(root).scaleX = 2f;
        world.getMapper(TransformComponent.class).get(root).scaleY = 2f;
        IllegalArgumentException failure = validateAllFailure();
        Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("Physics"));

        world.getMapper(TransformComponent.class).get(root).scaleX = 1f;
        world.getMapper(TransformComponent.class).get(root).scaleY = 1f;
        world.getMapper(TransformComponent.class).get(middle).scaleX = 2f;
        world.getMapper(TransformComponent.class).get(middle).scaleY = 2f;
        Assert.assertTrue(validateAllFailure().getMessage().contains("Physics"));
    }

    @Test
    public void rootsCanCarryDrawableStateAndChildren() {
        int root = gameObject(1);
        world.getMapper(TextureRegionComponent.class).create(root);
        member(2, 1, false);
        validateAll();
    }

    @Test
    public void rootsAndMembersRequireBoundedRenderOrderMetadata() {
        int root = gameObject(1);
        world.getMapper(EntityIndexComponent.class).remove(root);
        Assert.assertTrue(validateAllFailure().getMessage().contains("requires EntityIndexComponent"));

        world.getMapper(EntityIndexComponent.class).create(root);
        int child = member(2, 1, false);
        world.getMapper(EntityIndexComponent.class).get(child).zIndex = SortKey64.MAX_Z + 1;
        Assert.assertTrue(validateAllFailure().getMessage().contains("outside supported range"));
    }

    @Test
    public void tiledMapsParticlesAndSceneLocalSpatialStructuresRemainExcluded() {
        gameObject(1);
        int tiled = member(2, 1, false);
        world.getMapper(TiledLayerComponent.class).create(tiled);
        Assert.assertTrue(validateAllFailure().getMessage().contains("Tiled Maps"));
        world.getMapper(TiledLayerComponent.class).remove(tiled);

        int particle = member(3, 1, false);
        world.getMapper(ParticleEmitterComponent.class).create(particle);
        Assert.assertTrue(validateAllFailure().getMessage().contains("particles"));
        world.getMapper(ParticleEmitterComponent.class).remove(particle);

        int spatial = member(4, 1, false);
        world.getMapper(SpatialShapesComponent.class).create(spatial);
        Assert.assertTrue(validateAllFailure().getMessage().contains("Scene-local Spatial structures"));
    }

    private IllegalArgumentException validateMemberFailure(int entityId) {
        processAndRebuild();
        return Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new GameObjectHierarchyValidator(world, identities).validateMember(entityId));
    }

    private void validateAll() {
        processAndRebuild();
        IntBag all = world.getAspectSubscriptionManager().get(Aspect.all()).getEntities();
        new GameObjectHierarchyValidator(world, identities).validateEntities(all);
    }

    private IllegalArgumentException validateAllFailure() {
        processAndRebuild();
        IntBag all = world.getAspectSubscriptionManager().get(Aspect.all()).getEntities();
        return Assert.assertThrows(IllegalArgumentException.class,
                () -> new GameObjectHierarchyValidator(world, identities).validateEntities(all));
    }

    private void processAndRebuild() {
        world.process();
        identities.rebuild();
    }

    private int gameObject(int stableId) {
        return member(stableId, -1, true);
    }

    private int member(int stableId, int parentStableId, boolean gameObject) {
        int entity = entity(stableId);
        if (gameObject) world.getMapper(GameObjectComponent.class).create(entity);
        if (parentStableId > 0) {
            world.getMapper(GameObjectMemberComponent.class).create(entity).parentStableId = parentStableId;
        }
        return entity;
    }

    private int entity(int stableId) {
        int entity = world.create();
        PixscapeIdentityComponent identity = world.getMapper(PixscapeIdentityComponent.class).create(entity);
        identity.stableId = stableId;
        world.getMapper(TransformComponent.class).create(entity);
        world.getMapper(EntityIndexComponent.class).create(entity);
        return entity;
    }
}
