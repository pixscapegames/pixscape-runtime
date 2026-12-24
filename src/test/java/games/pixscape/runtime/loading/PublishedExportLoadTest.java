package games.pixscape.runtime.loading;

import com.artemis.Aspect;
import com.artemis.World;
import com.artemis.WorldConfiguration;
import com.artemis.managers.WorldSerializationManager;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import games.pixscape.runtime.component.AABBComponent;
import games.pixscape.runtime.component.AssetRefComponent;
import games.pixscape.runtime.component.OrientedBoundsComponent;
import games.pixscape.runtime.component.PixscapeIdentityComponent;
import games.pixscape.runtime.configuration.RuntimeConfig;
import games.pixscape.runtime.gameobject.GameObjectAssetLoader;
import games.pixscape.runtime.hud.HudScreenAsset;
import games.pixscape.runtime.hud.HudScreenAssetLoader;
import games.pixscape.runtime.hud.document.HudDocumentCodec;
import games.pixscape.runtime.hud.document.HudDocumentValidator;
import games.pixscape.runtime.service.AnimationRegistry;
import games.pixscape.runtime.service.TileAnimationRegistry;
import games.pixscape.runtime.tiled.TiledMapOwnership;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.util.function.Consumer;

/**
 * GL-free loading evidence for the published example and the optional local demo corpus.
 */
public class PublishedExportLoadTest {
    @Test
    public void existingSilhouettePocLoadsOrExplicitlyRejectsMissingActorSpatialRectanglesWithoutMutation() {
        FileHandle root = new FileHandle(new File("../shadow-volume-silhouette-demo/assets/pixscape-project"));
        Assume.assumeTrue("Existing POC copy only", root.child("project.json").exists());
        try {
            loadEveryScene(root);
        } catch (RuntimeException incompatible) {
            if (!unsupportedFormat(incompatible)) throw incompatible;
            // Optional user-owned corpus is intentionally not migrated by tests.
            return;
        }
    }

    @Test
    public void minimalExampleLoadsWithRuntimeAndAtlasDescriptor() {
        FileHandle root = new FileHandle(new File("examples/minimal-export"));
        Assert.assertTrue(root.child("project.json").exists());
        loadEveryScene(root, PublishedExportLoadTest::assertSquareGeometry);
        TextureAtlas.TextureAtlasData atlas = new TextureAtlas.TextureAtlasData(
                root.child("atlases/scene1.atlas"), root.child("atlases"), false);
        Assert.assertEquals(1, atlas.getPages().size);
        Assert.assertEquals("square__a1", atlas.getRegions().first().name);
    }

    @Test
    public void optionalLocalDemoLoadsScenesAndValidatesOrRejectsOldSpatialGameObjects() {
        FileHandle root = new FileHandle(new File("../tiled-iso-demo/assets/pixscape-project"));
        Assume.assumeTrue("The sibling tiled-iso-demo checkout is optional",
                root.child("project.json").exists());
        try {
            loadEveryScene(root);
        } catch (RuntimeException incompatible) {
            if (!unsupportedFormat(incompatible)) {
                throw incompatible;
            }
        }
        for (FileHandle asset : root.child("gameobjects").list(".gameobject"))
            loadCurrentGameObjectOrAssertVolumeRejection(asset);
        for (FileHandle descriptor : root.child("hud").list(".hudscreen")) {
            HudScreenAsset asset = new HudScreenAssetLoader().load(root,
                    "hud/" + descriptor.nameWithoutExtension());
            Assert.assertTrue(new HudDocumentValidator().validate(
                    new HudDocumentCodec().read(root.child(asset.documentId))).isValid());
        }
    }

    private static void assertSquareGeometry(World world) {
        IntBag sprites = world.getAspectSubscriptionManager().get(Aspect.all(AssetRefComponent.class)).getEntities();
        Assert.assertEquals(1, sprites.size());
        int sprite = sprites.get(0);
        Assert.assertEquals(1, world.getMapper(AssetRefComponent.class).get(sprite).assetId);
        Assert.assertEquals("Square", world.getMapper(PixscapeIdentityComponent.class).get(sprite).name);
        Assert.assertTrue("Square needs oriented bounds", world.getMapper(OrientedBoundsComponent.class).has(sprite));
        Assert.assertTrue("Square needs an AABB", world.getMapper(AABBComponent.class).has(sprite));
    }

    private static void loadEveryScene(FileHandle root) {
        loadEveryScene(root, world -> {});
    }

    private static void loadEveryScene(FileHandle root, Consumer<World> verifyScene) {
        RuntimeConfig project = RuntimeProjectIO.loadProject(root);
        RuntimeProjectIO.loadAnimations(root, new AnimationRegistry());
        RuntimeProjectIO.loadTileAnimations(root, new TileAnimationRegistry());
        RuntimeProjectIO.loadTilesetProfiles(root);
        World world = new World(new WorldConfiguration()
                .setSystem(new WorldSerializationManager()));
        try {
            for (SceneMetaRuntime meta : project.scenes.values()) {
                FileHandle scene = root.child(project.scenesDir).child(meta.file);
                SceneLoader.loadScene(world, scene, true, meta);
                TiledMapOwnership.validateWorld(world);
                verifyScene.accept(world);
                String tag = meta.file.substring(0, meta.file.lastIndexOf('.'));
                TextureAtlas.TextureAtlasData atlas = new TextureAtlas.TextureAtlasData(
                        root.child(project.atlasesDir).child(tag + ".atlas"),
                        root.child(project.atlasesDir), false);
                Assert.assertTrue(atlas.getPages().size > 0);
            }
        } finally {
            world.dispose();
        }
    }

    private static boolean unsupportedFormat(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message != null && (message.contains("requires sceneSchemaVersion 8, found ")
                    || message.contains("Unsupported tileset profiles version: 2 in ")
                    || (message.contains("unsupported schemaVersion ") && message.contains("; expected 7")))) {
                return true;
            }
        }
        return false;
    }

    private static void loadCurrentGameObjectOrAssertVolumeRejection(FileHandle file) {
        try {
            new GameObjectAssetLoader().load(file);
        } catch (RuntimeException incompatible) {
            if (!unsupportedFormat(incompatible)) throw incompatible;
        }
    }
}
