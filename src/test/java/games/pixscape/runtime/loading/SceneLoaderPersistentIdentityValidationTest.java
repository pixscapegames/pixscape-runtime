package games.pixscape.runtime.loading;

import com.artemis.World;
import com.artemis.WorldConfiguration;
import com.artemis.io.JsonArtemisSerializer;
import com.artemis.io.SaveFileFormat;
import com.artemis.managers.WorldSerializationManager;
import com.badlogic.gdx.files.FileHandle;
import games.pixscape.runtime.component.EntityIndexComponent;
import games.pixscape.runtime.component.GameObjectComponent;
import games.pixscape.runtime.component.GameObjectMemberComponent;
import games.pixscape.runtime.component.SurfaceLightingComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.component.VisibilityComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.component.PixscapeIdentityComponent;
import games.pixscape.runtime.component.physics.PhysicsShapesComponent;
import games.pixscape.runtime.component.spatial.SpatialBlocksComponent;
import games.pixscape.runtime.physics.PhysicsGeometryData;
import games.pixscape.runtime.physics.PhysicsShapeData;
import games.pixscape.runtime.spatial.SpatialBlockData;
import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.OutputStream;

public class SceneLoaderPersistentIdentityValidationTest {

    @Test
    public void invalidArtemisHierarchyAndExplicitBadTokensCannotClearTheWorld() throws Exception {
        World authored = world();
        int root = identityEntity(authored, 1);
        int middle = identityEntity(authored, 2);
        int leaf = identityEntity(authored, 3);
        for (int id : new int[]{root, middle, leaf}) {
            authored.getMapper(TransformComponent.class).create(id);
            authored.getMapper(EntityIndexComponent.class).create(id);
        }
        authored.getMapper(GameObjectComponent.class).create(root);
        authored.getMapper(GameObjectComponent.class).create(middle);
        authored.getMapper(GameObjectMemberComponent.class).create(middle).parentStableId = 1;
        authored.getMapper(GameObjectMemberComponent.class).create(leaf).parentStableId = 2;
        authored.getMapper(PixscapeIdentityComponent.class).get(root).name = "Player";
        authored.getMapper(PixscapeIdentityComponent.class).get(leaf).name = "Circle";
        authored.getMapper(VisibilityComponent.class).create(leaf).visible = false;
        authored.getMapper(SpatialFootprintComponent.class).create(root);
        authored.getMapper(SurfaceLightingComponent.class).create(middle);
        authored.getMapper(SurfaceLightingComponent.class).create(leaf).surface = SurfaceLightingComponent.Surface.GROUND;
        FileHandle file = save(authored, root, middle, leaf);
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.lightingEnabled = false;
        meta.nextEntityStableId = 10;
        World active = world();
        int old = identityEntity(active, 8);
        active.process();
        try {
            var original = active.getMapper(PixscapeIdentityComponent.class).get(old);
            String data = file.readString("UTF-8");
            for (String token : new String[]{"GROUND", "null", "WALL"}) {
                file.writeString(data.replaceFirst("\"?GROUND\"?", token), false);
                var failure = Assert.assertThrows(RuntimeException.class,
                        () -> SceneLoader.loadScene(active, file, true, meta));
                String reason = failure.getMessage();
                Assert.assertTrue(reason, reason.contains(file.path()));
                if (token.equals("GROUND")) {
                    Assert.assertTrue(reason, reason.contains("Circle") && reason.contains("Player")
                            && reason.contains("inherited footprint") && reason.contains("stableId=3"));
                } else {
                    Assert.assertTrue(reason, reason.contains("invalid surface"));
                }
                Assert.assertTrue(active.getEntityManager().isActive(old));
                Assert.assertSame(original, active.getMapper(PixscapeIdentityComponent.class).get(old));
                Assert.assertEquals(8, original.stableId);
                Assert.assertEquals(10, meta.nextEntityStableId);
            }
        } finally {
            active.dispose();
            file.delete();
        }
    }

    @Test
    public void lightingDisabledLoadsGroundAndImplicitDefaultComponent() throws Exception {
        World authored = world();
        int historical = identityEntity(authored, 1);
        int implicit = identityEntity(authored, 2);
        int ground = identityEntity(authored, 3);
        authored.getMapper(SurfaceLightingComponent.class).create(implicit);
        var lighting = authored.getMapper(SurfaceLightingComponent.class).create(ground);
        lighting.surface = SurfaceLightingComponent.Surface.GROUND;
        lighting.altitude = -7;
        lighting.receiveLight = false;
        FileHandle file = save(authored, historical, implicit, ground);
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.lightingEnabled = false;
        meta.nextEntityStableId = 4;
        World active = world();
        try {
            var doc = new com.badlogic.gdx.utils.JsonReader().parse(file);
            String key = doc.get("componentIdentifiers").getString(SurfaceLightingComponent.class.getName());
            var components = doc.get("entities").get(1).get("components");
            components.remove(key);
            file.writeString(doc.toJson(com.badlogic.gdx.utils.JsonWriter.OutputType.json), false);
            var ids = SceneLoader.loadScene(active, file, false, meta).entities;
            var surfaces = active.getMapper(SurfaceLightingComponent.class);
            Assert.assertFalse(surfaces.has(ids.get(0)));
            Assert.assertEquals(SurfaceLightingComponent.Surface.SPRITE, surfaces.get(ids.get(1)).surface);
            var loaded = surfaces.get(ids.get(2));
            Assert.assertEquals(SurfaceLightingComponent.Surface.GROUND, loaded.surface);
            Assert.assertEquals(-7, loaded.altitude, 0);
            Assert.assertFalse(loaded.receiveLight);
        } finally {
            active.dispose();
            file.delete();
        }
    }

    @Test
    public void realSceneLoadRejectsDuplicateEntityStableIds() throws Exception {
        World authored = world();
        int first = identityEntity(authored, 4);
        int second = identityEntity(authored, 4);
        FileHandle file = save(authored, first, second);
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 5;

        IllegalArgumentException cause = loadFailure(file, meta);
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("duplicate ID"));
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("entityStableId"));
    }

    @Test
    public void realSceneLoadRejectsEntityHighWaterNotGreaterThanMax() throws Exception {
        World authored = world();
        int entity = identityEntity(authored, 8);
        FileHandle file = save(authored, entity);
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 8;

        IllegalArgumentException cause = loadFailure(file, meta);
        Assert.assertTrue(cause.getMessage(),
                cause.getMessage().contains("high-water must be greater than max ID"));
    }

    @Test
    public void realSceneLoadRejectsDuplicateSpatialBlockIds() throws Exception {
        World authored = world();
        int owner = identityEntity(authored, 1);
        SpatialBlocksComponent blocks =
                authored.getMapper(SpatialBlocksComponent.class).create(owner);
        blocks.nextSpatialBlockId = 2;
        blocks.blocks.add(block(1));
        blocks.blocks.add(block(1));
        FileHandle file = save(authored, owner);
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 2;

        IllegalArgumentException cause = loadFailure(file, meta);
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("spatialBlockId"));
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("duplicate ID"));
    }

    @Test
    public void realSceneLoadRejectsSpatialHighWaterNotGreaterThanMax() throws Exception {
        World authored = world();
        int owner = identityEntity(authored, 1);
        SpatialBlocksComponent blocks =
                authored.getMapper(SpatialBlocksComponent.class).create(owner);
        blocks.nextSpatialBlockId = 3;
        blocks.blocks.add(block(3));
        FileHandle file = save(authored, owner);
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 2;

        IllegalArgumentException cause = loadFailure(file, meta);
        Assert.assertTrue(cause.getMessage(),
                cause.getMessage().contains("high-water must be greater than max ID"));
    }

    @Test
    public void realSceneLoadRejectsSpatialOwnerWithoutIdentity() throws Exception {
        World authored = world();
        int owner = authored.create();
        SpatialBlocksComponent blocks = authored.getMapper(SpatialBlocksComponent.class).create(owner);
        blocks.nextSpatialBlockId = 2;
        blocks.blocks.add(block(1));

        IllegalArgumentException cause = loadFailure(save(authored, owner), new SceneMetaRuntime());
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("spatialOwnerStableId"));
    }

    @Test
    public void realSceneLoadRejectsNonPositiveEntityStableId() throws Exception {
        World authored = world();
        int entity = identityEntity(authored, 0);

        IllegalArgumentException cause = loadFailure(save(authored, entity), new SceneMetaRuntime());
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("entityStableId"));
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("ID must be positive"));
    }

    @Test
    public void realSceneLoadRejectsNonPositiveSpatialHighWater() throws Exception {
        World authored = world();
        int owner = identityEntity(authored, 1);
        authored.getMapper(SpatialBlocksComponent.class).create(owner).nextSpatialBlockId = 0;
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 2;

        IllegalArgumentException cause = loadFailure(save(authored, owner), meta);
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("spatialBlockId"));
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("high-water must be positive"));
    }

    @Test
    public void realSceneLoadRejectsDuplicatePhysicsShapeIds() throws Exception {
        World authored = world();
        int entity = identityEntity(authored, 1);
        PhysicsShapesComponent shapes = authored.getMapper(PhysicsShapesComponent.class).create(entity);
        shapes.shapes.add(shape(1));
        shapes.shapes.add(shape(1));
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 2;
        meta.nextPhysicsShapeId = 2;

        IllegalArgumentException cause = loadFailure(save(authored, entity), meta);
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("physicsShapeId"));
        Assert.assertTrue(cause.getMessage(), cause.getMessage().contains("Duplicate"));
    }

    @Test
    public void validRealSceneLoadsWithoutIntermediateProcess() throws Exception {
        World authored = world();
        int owner = identityEntity(authored, 1);
        SpatialBlocksComponent blocks = authored.getMapper(SpatialBlocksComponent.class).create(owner);
        blocks.nextSpatialBlockId = 2;
        blocks.blocks.add(block(1));
        FileHandle file = save(authored, owner);
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 2;
        World loaded = world();
        try {
            SceneLoader.loadScene(loaded, file, false, meta);
        } finally {
            loaded.dispose();
        }
    }

    @Test
    public void physicsValidationFailureDoesNotClearExistingWorld()
            throws Exception {
        World authored = world();
        int invalidOwner = identityEntity(authored, 1);
        PhysicsShapesComponent shapes =
                authored.getMapper(PhysicsShapesComponent.class)
                        .create(invalidOwner);
        shapes.shapes.add(shape(1));
        shapes.shapes.add(shape(1));
        FileHandle file = save(authored, invalidOwner);
        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.nextEntityStableId = 2;
        meta.nextPhysicsShapeId = 2;

        World active = world();
        int activeEntity = identityEntity(active, 7);
        active.process();
        try {
            Assert.assertThrows(
                    RuntimeException.class,
                    () -> SceneLoader.loadScene(active, file, true, meta));

            Assert.assertTrue(
                    active.getEntityManager().isActive(activeEntity));
            Assert.assertEquals(
                    7,
                    active.getMapper(PixscapeIdentityComponent.class)
                            .get(activeEntity).stableId);
        } finally {
            active.dispose();
        }
    }

    private static IllegalArgumentException loadFailure(
            FileHandle file, SceneMetaRuntime meta) {
        World loaded = world();
        try {
            RuntimeException failure = Assert.assertThrows(
                    RuntimeException.class,
                    () -> SceneLoader.loadScene(loaded, file, false, meta));
            Throwable cause = failure.getCause();
            Assert.assertTrue(cause instanceof IllegalArgumentException);
            return (IllegalArgumentException) cause;
        } finally {
            loaded.dispose();
        }
    }

    private static int identityEntity(World world, int stableId) {
        int entity = world.create();
        PixscapeIdentityComponent identity =
                world.getMapper(PixscapeIdentityComponent.class).create(entity);
        identity.stableId = stableId;
        return entity;
    }

    private static SpatialBlockData block(int id) {
        SpatialBlockData block = new SpatialBlockData();
        block.id = id;
        block.structureId = 1;
        block.width = 1;
        block.depth = 1;
        return block;
    }

    private static PhysicsShapeData shape(int id) {
        PhysicsShapeData shape = new PhysicsShapeData();
        shape.geometry = new PhysicsGeometryData();
        shape.physicsShapeId = id;
        return shape;
    }

    private static FileHandle save(World world, int... entities) throws Exception {
        world.process();
        WorldSerializationManager serialization =
                world.getSystem(WorldSerializationManager.class);
        serialization.setSerializer(new JsonArtemisSerializer(world));
        SaveFileFormat format = new SaveFileFormat();
        for (int entity : entities) format.entities.add(entity);
        FileHandle file = new FileHandle(
                File.createTempFile("pixscape-identity-validation", ".json"));
        try (OutputStream out = file.write(false)) {
            serialization.save(out, format);
        } finally {
            world.dispose();
        }
        return file;
    }

    private static World world() {
        return new World(new WorldConfiguration()
                .setSystem(new WorldSerializationManager()));
    }
}
