package games.pixscape.runtime.gameobject;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import games.pixscape.runtime.component.SurfaceLightingComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.render.lighting.LocalSurfaceDescription;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.physics.PhysicsJointComponent;
import games.pixscape.runtime.physics.PhysicsGeometryData;
import games.pixscape.runtime.property.PropertySet;
import org.junit.Assert;
import org.junit.Test;

import java.io.File;

public class GameObjectAssetLoaderTest {
    private final GameObjectAssetLoader loader = new GameObjectAssetLoader();

    @Test
    public void groundIsCheckedOnTheActualAssetGraphEvenBeforeAtlasBinding() {
        GameObjectAsset asset = validNestedAsset();
        var root = asset.entities.first();
        var group = asset.entities.get(1);
        var leaf = asset.entities.peek();
        leaf.visibility = new GameObjectAsset.VisibilityData();
        leaf.identity = new GameObjectAsset.IdentityData();
        leaf.identity.name = "Ring";
        leaf.physicsBody = body();
        leaf.spatialRepresentation = new GameObjectAsset.SpatialRepresentationData();
        var surface = leaf.surfaceLighting = new SurfaceLightingComponent();
        surface.surface = SurfaceLightingComponent.Surface.GROUND;
        surface.receiveLight = false;
        surface.altitude = -4;
        String valid = loader.toJson(asset);
        Assert.assertEquals(-4, loader.fromJson(valid).entities.peek().surfaceLighting.altitude, 0);
        asset.entities.reverse();
        root.spatialFootprint = new SpatialFootprintComponent();
        rejected(asset, "inherited footprint, sourceEntityId 1");
        group.spatialFootprint = new SpatialFootprintComponent();
        rejected(asset, "inherited footprint, sourceEntityId 2");
        leaf.spatialFootprint = new SpatialFootprintComponent();
        rejected(asset, "own footprint, sourceEntityId 3 'Ring'");
        Assert.assertEquals(SurfaceLightingComponent.Surface.GROUND, surface.surface);
        surface.surface = SurfaceLightingComponent.Surface.SPRITE;
        surface.description = new LocalSurfaceDescription();
        surface.shadowCaster = true;
        loader.validate(asset, null);
    }

    @Test
    public void missingFieldsDefaultToSpriteButInvalidTokensAndGroundSettingsAreRejected() {
        String historical = "{schemaVersion:7,rootSourceEntityId:0,entities:[{sourceEntityId:0,"
                + "gameObject:{},transform:{scaleX:1,scaleY:1},surfaceLighting:{altitude:2}}]}";
        GameObjectAsset asset = loader.fromJson(historical);
        var lighting = asset.entities.first().surfaceLighting;
        Assert.assertEquals(SurfaceLightingComponent.Surface.SPRITE, lighting.surface);
        for (String token : new String[]{"null", "WALL", "0"}) {
            IllegalArgumentException error = Assert.assertThrows(IllegalArgumentException.class,
                    () -> loader.fromJson(historical.replace("altitude:2", "surface:" + token)));
            Assert.assertTrue(error.getMessage(), error.getMessage().contains("sourceEntityId 0 invalid surface"));
        }
        lighting.surface = null;
        rejected(asset, "invalid surface");
        lighting.surface = SurfaceLightingComponent.Surface.GROUND;
        lighting.shadowCaster = true;
        rejected(asset, "shadowCaster");
        lighting.shadowCaster = false;
        lighting.description = new LocalSurfaceDescription();
        rejected(asset, "LocalSurfaceDescription");
        lighting.description = null;
        for (float altitude : new float[]{Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY}) {
            lighting.altitude = altitude;
            rejected(asset, "finite altitude");
        }
    }

    @Test
    public void reverseOrderedDeepHierarchyAndWideSiblingsResolveOwnerZero() {
        GameObjectAsset asset = new GameObjectAsset();
        asset.rootSourceEntityId = 0;
        for (int i = 0; i < 8192; i++) {
            var node = entity(i, i < 4096 ? i - 1 : 4095, i < 4096, 0, 0);
            node.physicsBody = body();
            asset.entities.add(node);
        }
        var root = asset.entities.first();
        asset.entities.reverse();
        var leaf = asset.entities.first();
        leaf.surfaceLighting = new SurfaceLightingComponent();
        leaf.surfaceLighting.surface = SurfaceLightingComponent.Surface.GROUND;
        loader.validate(asset, null);
        root.spatialFootprint = new SpatialFootprintComponent();
        rejected(asset, "inherited footprint, sourceEntityId 0");
    }

    @Test
    public void spatialVisualRequiresOwnRectangleThroughNonvisualAncestors() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(0).spatialFootprint = new games.pixscape.runtime.component.spatial.SpatialFootprintComponent();
        var visual = asset.entities.get(2);
        visual.assetRef = new GameObjectAsset.AssetRefData();
        visual.assetRef.assetId = 7;
        asset.entities.reverse();
        rejected(asset, "own authored representation");
        Assert.assertNull(visual.spatialRepresentation);
        visual.spatialRepresentation = new GameObjectAsset.SpatialRepresentationData();
        visual.spatialRepresentation.rectangles = new games.pixscape.runtime.spatial.ActorSpatialRectangles();
        visual.spatialRepresentation.rectangles.staticRectangle = new games.pixscape.runtime.spatial.ActorSpatialRectangleData();
        loader.fromJson(loader.toJson(asset));
    }

    @Test
    public void spatialAnimationRequiresOnlyCurrentAssetAndClipRectangle() {
        GameObjectAsset asset = validNestedAsset();
        var visual = asset.entities.get(2);
        visual.spatialFootprint = new games.pixscape.runtime.component.spatial.SpatialFootprintComponent();
        visual.assetRef = new GameObjectAsset.AssetRefData();
        visual.assetRef.assetId = 7;
        visual.animation = new GameObjectAsset.AnimationData();
        visual.animation.currentClip = "idle";
        visual.animation.animationAssetIds.addAll(7, 8);
        visual.spatialRepresentation = new GameObjectAsset.SpatialRepresentationData();
        var rectangles = new games.pixscape.runtime.spatial.ActorSpatialRectangles();
        visual.spatialRepresentation.rectangles = rectangles;
        rectangles.staticRectangle = new games.pixscape.runtime.spatial.ActorSpatialRectangleData();
        rectangles.put(8, "idle", new games.pixscape.runtime.spatial.ActorSpatialRectangleData());
        rectangles.put(7, "run", new games.pixscape.runtime.spatial.ActorSpatialRectangleData());
        rejected(asset, "own authored representation");
        rectangles.put(7, "idle", new games.pixscape.runtime.spatial.ActorSpatialRectangleData());
        loader.fromJson(loader.toJson(asset));
    }

    @Test
    public void spatialNonvisualDescendantsNeedNeitherRectanglesNorSceneLayers() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(0).spatialFootprint = new games.pixscape.runtime.component.spatial.SpatialFootprintComponent();
        GameObjectAsset restored = loader.fromJson(loader.toJson(asset));
        for (var entity : restored.entities) {
            Assert.assertNull(entity.spatialRepresentation);
        }
    }

    @Test
    public void tiledStructuralMetadataCannotBeLoadedAsAGameObjectAsset() {
        for (String kind : new String[]{"TILED_MAP", "TILED_LAYER"}) {
            String json = "{schemaVersion:7,rootSourceEntityId:1,entities:["
                    + "{sourceEntityId:1,transform:{scaleX:1,scaleY:1},gameObject:{},meta:{kind:"
                    + kind + "}}]}";
            IllegalArgumentException failure = Assert.assertThrows(IllegalArgumentException.class,
                    () -> loader.fromJson(json));
            Assert.assertTrue(failure.getMessage().contains("Tiled maps and layers"));
        }
    }

    @Test
    public void serializedZoneRejectsZeroConfiguredDimensionsButAllowsPositiveOutsideImage() {
        String prefix = "{schemaVersion:7,rootSourceEntityId:1,entities:["
                + "{sourceEntityId:1,transform:{scaleX:1,scaleY:1},gameObject:{},"
                + "spatialRepresentation:{rectangles:{staticRectangle:";
        String suffix = "}}}]}";
        for (String zone : new String[]{"{width:0,height:1}", "{width:1,height:0}"}) {
            Assert.assertThrows(IllegalArgumentException.class, () -> loader.fromJson(prefix + zone + suffix));
        }
        GameObjectAsset restored = loader.fromJson(prefix + "{x:2,y:2,width:1,height:1}" + suffix);
        Assert.assertEquals(1, restored.entities.first().spatialRepresentation.rectangles.staticRectangle.width, 0);
        Assert.assertEquals(2, restored.entities.first().spatialRepresentation.rectangles.staticRectangle.x, 0);
    }

    @Test
    public void literalJsonCollectionsPreserveOrderAndIdentities() {
        String json = "{schemaVersion:7,rootSourceEntityId:9,entities:["
                + "{sourceEntityId:9,transform:{scaleX:1,scaleY:1},gameObject:{},physicsBody:{}},"
                + "{sourceEntityId:2,parentSourceEntityId:9,transform:{scaleX:1,scaleY:1},"
                + "tags:{values:[enemy,boss]},physicsBody:{},physicsShapes:["
                + "{localShapeId:17,geometry:{shapeType:0,halfWidth:2,halfHeight:3}},"
                + "{localShapeId:11,geometry:{shapeType:0,halfWidth:4,halfHeight:5}}]}],"
                + "joints:[{jointLocalId:6,type:0,bodyALocalEntityId:9,bodyBLocalEntityId:2,"
                + "distance:{lengthM:2}}]}";
        GameObjectAsset asset = loader.fromJson(json);
        Assert.assertEquals(2, asset.entities.size);
        Assert.assertEquals(9, asset.entities.get(0).sourceEntityId);
        GameObjectAsset.GameObjectEntityData actor = asset.entities.get(1);
        Assert.assertEquals(2, actor.sourceEntityId);
        Assert.assertEquals(9, actor.parentSourceEntityId);
        Assert.assertEquals("enemy", actor.tags.values.get(0));
        Assert.assertEquals("boss", actor.tags.values.get(1));
        Assert.assertEquals(17, actor.physicsShapes.get(0).localShapeId);
        Assert.assertEquals(11, actor.physicsShapes.get(1).localShapeId);
        Assert.assertEquals(6, asset.joints.get(0).jointLocalId);
        Assert.assertEquals(9, asset.joints.get(0).bodyALocalEntityId);
        Assert.assertEquals(2, asset.joints.get(0).bodyBLocalEntityId);
        Assert.assertTrue(asset.entities.get(0).physicsShapes.isEmpty());

        JsonValue saved = new JsonReader().parse(loader.toJson(asset));
        Assert.assertTrue(saved.get("entities").isArray());
        Assert.assertTrue(saved.get("joints").isArray());
        Assert.assertTrue(saved.get("entities").get(1).get("tags").get("values").isArray());
        Assert.assertTrue(saved.get("entities").get(1).get("physicsShapes").isArray());
    }

    @Test
    public void contentLayerComponentInAssetIsRejectedWithSourceEntityId() throws Exception {
        String json = loader.toJson(validNestedAsset());
        String invalid = json.replaceFirst("\"sourceEntityId\"\\s*:\\s*1,",
                "\"sourceEntityId\": 1, \"LayerComponent\": {},");
        IllegalArgumentException failure = Assert.assertThrows(IllegalArgumentException.class,
                () -> loader.fromJson(invalid));
        Assert.assertTrue(failure.getMessage().contains("sourceEntityId 1 contains LayerComponent"));
        FileHandle file = new FileHandle(File.createTempFile("invalid-content-layer-", ".gameobject"));
        file.writeString(invalid, false, "UTF-8");
        IllegalArgumentException fileFailure = Assert.assertThrows(IllegalArgumentException.class,
                () -> loader.load(file));
        Assert.assertTrue(fileFailure.getMessage().contains(file.path()));
        Assert.assertTrue(fileFailure.getMessage().contains("sourceEntityId 1"));
    }

    @Test
    public void sceneLayerIndexCannotBeStoredInDefinition() {
        String json = loader.toJson(validNestedAsset());
        String invalid = json.replaceFirst("\"entityIndex\"\\s*:\\s*\\{",
                "\"entityIndex\": {\"layerIndex\": 3,");
        IllegalArgumentException failure = Assert.assertThrows(IllegalArgumentException.class,
                () -> loader.fromJson(invalid));
        Assert.assertTrue(failure.getMessage().contains("scene layerIndex"));
    }

    @Test
    public void logicalAssetIdIsCanonicalAndProjectRelative() {
        Assert.assertEquals("gameobjects/enemy.gameobject",
                GameObjectAssetId.normalize("enemy"));
        Assert.assertEquals("gameobjects/enemy.gameobject",
                GameObjectAssetId.normalize("gameobjects\\enemy.gameobject"));
        Assert.assertEquals("gameobjects/enemy.pixfragment.json",
                GameObjectAssetId.runtimeFragmentRelativePath("enemy"));
    }

    @Test
    public void schemaHierarchyAndAuthoredStateRoundTrip() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(2).tags = new GameObjectAsset.TagsData();
        asset.entities.get(2).tags.values.add("enemy");
        asset.entities.get(2).customProperties = new PropertySet()
                .putString("role", "guard")
                .putObjectStableId("target", 2);
        asset.entities.get(2).animation = new GameObjectAsset.AnimationData();
        asset.entities.get(2).animation.currentClip = "idle";
        asset.entities.get(2).pointLight = new GameObjectAsset.PointLightData();

        String json = loader.toJson(asset);
        GameObjectAsset restored = loader.fromJson(json);

        Assert.assertEquals(GameObjectAsset.SCHEMA_VERSION, restored.schemaVersion);
        Assert.assertEquals(1, restored.rootSourceEntityId);
        Assert.assertEquals(1, restored.entities.get(1).parentSourceEntityId);
        Assert.assertEquals(2, restored.entities.get(2).parentSourceEntityId);
        Assert.assertEquals(4f, restored.entities.get(1).transform.x, 0f);
        Assert.assertEquals(7, restored.entities.get(1).entityIndex.zIndex);
        Assert.assertEquals("enemy", restored.entities.get(2).tags.values.get(0));
        Assert.assertEquals("guard", restored.entities.get(2).customProperties
                .getString("role", ""));
        Assert.assertEquals(2, restored.entities.get(2).customProperties
                .getObjectStableId("target", -1));
        Assert.assertEquals("idle", restored.entities.get(2).animation.currentClip);
        Assert.assertNotNull(restored.entities.get(2).pointLight);
        Assert.assertNotNull(restored.entities.get(1).gameObject);
    }

    @Test
    public void derivedAndSceneIdentityStateIsAbsentFromJson() {
        String json = loader.toJson(validNestedAsset());
        Assert.assertFalse(json.contains("parentStableId"));
        Assert.assertFalse(json.contains("stableId"));
        Assert.assertFalse(json.contains("entityId"));
        Assert.assertFalse(json.contains("WorldTransformState"));
        Assert.assertFalse(json.contains("sourceAssetId"));
        Assert.assertFalse(json.contains("layerIndex"));
    }

    @Test
    public void missingRootIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.rootSourceEntityId = 99;
        rejected(asset, "rootSourceEntityId 99 is missing");
    }

    @Test
    public void scenePositionCannotBeStoredOnAssetRoot() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(0).transform.x = 12f;
        rejected(asset, "scene placement belongs to each instance");
    }

    @Test
    public void sceneRenderOrderCannotBeStoredOnAssetRoot() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(0).entityIndex.zIndex = 4;
        rejected(asset, "scene render order belongs to each instance");
    }

    @Test
    public void duplicateSourceIdIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(1).sourceEntityId = 1;
        rejected(asset, "duplicate sourceEntityId 1");
    }

    @Test
    public void missingParentIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(1).parentSourceEntityId = 99;
        rejected(asset, "missing parentSourceEntityId 99");
    }

    @Test
    public void directCycleIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(1).parentSourceEntityId = 2;
        rejected(asset, "cycle");
    }

    @Test
    public void indirectCycleIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(1).parentSourceEntityId = 3;
        asset.entities.get(2).parentSourceEntityId = 2;
        asset.entities.get(2).gameObject = new GameObjectAsset.GameObjectData();
        rejected(asset, "cycle");
    }

    @Test
    public void unsupportedSchemaIsRejected() {
        try {
            loader.fromJson("{\"schemaVersion\":1,\"rootSourceEntityId\":1,\"entities\":[]}");
            Assert.fail("Expected rejection");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("unsupported schemaVersion 1"));
        }
    }

    @Test
    public void externalObjectReferenceIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(1).customProperties = new PropertySet()
                .putList("nested", com.badlogic.gdx.utils.Array.with(
                        games.pixscape.runtime.property.PropertyValue.ofClass("Link", new PropertySet().putObjectStableId("external", 500))));
        rejected(asset, "unsupported external OBJECT reference 500");
    }

    @Test
    public void nonFiniteTransformIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(1).transform.x = Float.NaN;
        rejected(asset, "non-finite transform.x");
    }

    @Test
    public void nonUniformGameObjectParentScaleIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(1).transform.scaleY = 2f;
        rejected(asset, "positive uniform authored scale");
    }

    @Test
    public void v2PhysicsBodyAndManualShapesRoundTripWithoutSceneIds() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(0).physicsBody = new GameObjectAsset.PhysicsBodyData();
        asset.entities.get(0).physicsBody.type = PhysicsBodyComponent.STATIC;
        asset.entities.get(1).physicsBody = new GameObjectAsset.PhysicsBodyData();
        asset.entities.get(1).physicsBody.type = PhysicsBodyComponent.DYNAMIC;
        GameObjectAsset.GameObjectEntityData physical = asset.entities.get(2);
        physical.physicsBody = body();
        physical.physicsShapes.add(shape(11, box()));
        physical.physicsShapes.add(shape(17, circle()));
        physical.physicsShapes.add(shape(23, polygon()));

        GameObjectAsset restored = loader.fromJson(loader.toJson(asset));
        GameObjectAsset.GameObjectEntityData restoredPhysical = restored.entities.get(2);
        Assert.assertEquals(PhysicsBodyComponent.STATIC, restored.entities.get(0).physicsBody.type);
        Assert.assertEquals(PhysicsBodyComponent.DYNAMIC, restored.entities.get(1).physicsBody.type);
        Assert.assertEquals(PhysicsBodyComponent.KINEMATIC, restoredPhysical.physicsBody.type);
        Assert.assertTrue(restoredPhysical.physicsBody.fixedRotation);
        Assert.assertEquals(3, restoredPhysical.physicsShapes.size);
        GameObjectAsset.PhysicsShapeData restoredShape = restoredPhysical.physicsShapes.get(2);
        Assert.assertEquals(23, restoredShape.localShapeId);
        Assert.assertEquals(PhysicsGeometryData.SHAPE_POLYGON, restoredShape.geometry.shapeType);
        Assert.assertArrayEquals(new float[]{0f, 0f, 2f, 0f, 0f, 3f},
                restoredShape.geometry.polygonVertices, 0f);
        Assert.assertEquals((short) 0x0002, restoredShape.categoryBits);
        Assert.assertEquals((short) 0x00F0, restoredShape.maskBits);
        Assert.assertEquals((short) -3, restoredShape.groupIndex);
        Assert.assertFalse(restoredShape.enabled);
        Assert.assertFalse(loader.toJson(restored).contains("physicsShapeId"));
        Assert.assertFalse(loader.toJson(restored).contains("spatialBlockId"));
    }

    @Test
    public void independentSpatialSettingsAndCollisionRoundTrip() {
        GameObjectAsset asset = validNestedAsset();
        GameObjectAsset.GameObjectEntityData physical = asset.entities.get(2);
        physical.physicsBody = body();
        GameObjectAsset.PhysicsShapeData footprint = shape(1, circle());
        footprint.enabled = true;
        physical.physicsShapes.add(footprint);
        physical.spatialRepresentation = new GameObjectAsset.SpatialRepresentationData();
        physical.spatialRepresentation.rectangles = new games.pixscape.runtime.spatial.ActorSpatialRectangles();
        physical.spatialRepresentation.rectangles.staticRectangle = new games.pixscape.runtime.spatial.ActorSpatialRectangleData();
        physical.spatialFootprint = new games.pixscape.runtime.component.spatial.SpatialFootprintComponent();
        physical.spatialFootprint.altitude = 2.5f;
        physical.spatialFootprint.localOffsetXPx = 47f;
        physical.spatialRepresentation.rectangles = games.pixscape.runtime.spatial.SpatialRectangleTestData.rectangles(7.5f);

        physical.spatialRepresentation.rectangles.staticRectangle.x = -61f;
        GameObjectAsset restored = loader.fromJson(loader.toJson(asset));

        Assert.assertEquals(47f, restored.entities.get(2).spatialFootprint.localOffsetXPx, 0f);
        Assert.assertEquals(-61f, restored.entities.get(2).spatialRepresentation.rectangles.staticRectangle.x, 0f);
        Assert.assertEquals(GameObjectAsset.SCHEMA_VERSION, restored.schemaVersion);
        Assert.assertNotNull(restored.entities.get(2).physicsShapes.get(0).geometry);
        Assert.assertEquals(2.5f, restored.entities.get(2).spatialFootprint.altitude, 0f);
        Assert.assertEquals(7.5f, restored.entities.get(2).spatialRepresentation.rectangles.staticRectangle.height, 0f);
    }

    @Test
    public void removedCollisionSourceFieldIsRejectedEvenWhenFalse() {
        GameObjectAsset asset = validNestedAsset();
        GameObjectAsset.GameObjectEntityData entity = asset.entities.get(2);
        entity.physicsBody = new GameObjectAsset.PhysicsBodyData();
        entity.physicsShapes.add(shape(1, circle()));
        com.badlogic.gdx.utils.JsonValue json = new com.badlogic.gdx.utils.JsonReader().parse(loader.toJson(asset));
        json.get("entities").get(2).get("physicsShapes").get(0)
                .addChild("useSpatialFootprint", new com.badlogic.gdx.utils.JsonValue(false));
        Assert.assertThrows(RuntimeException.class, () -> loader.fromJson(json.toJson(com.badlogic.gdx.utils.JsonWriter.OutputType.json)));
    }

    @Test
    public void negativeSpatialRectangleHeightIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(2).spatialRepresentation = new GameObjectAsset.SpatialRepresentationData();
        asset.entities.get(2).spatialRepresentation.rectangles = new games.pixscape.runtime.spatial.ActorSpatialRectangles();
        asset.entities.get(2).spatialRepresentation.rectangles.staticRectangle = new games.pixscape.runtime.spatial.ActorSpatialRectangleData();
        asset.entities.get(2).spatialRepresentation.rectangles.staticRectangle.height = -1f;
        rejected(asset, "positive finite dimensions");
    }

    @Test
    public void physicsShapesRequireBody() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(2).physicsShapes.add(shape(1, box()));
        rejected(asset, "Physics Shapes without a Physics Body");
    }

    @Test
    public void malformedPhysicsIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(2).physicsBody = body();
        GameObjectAsset.PhysicsShapeData invalid = shape(1, polygon());
        invalid.geometry.polygonVertices[4] = Float.NaN;
        asset.entities.get(2).physicsShapes.add(invalid);
        rejected(asset, "must be finite");
    }

    @Test
    public void malformedPhysicsBodyIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(2).physicsBody = body();
        asset.entities.get(2).physicsBody.gravityScale = Float.NaN;
        rejected(asset, "non-finite physicsBody.gravityScale");
    }

    @Test
    public void physicalDescendantCannotHaveScaledGameObjectAncestor() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(1).transform.scaleX = 2f;
        asset.entities.get(1).transform.scaleY = 2f;
        asset.entities.get(2).physicsBody = body();
        rejected(asset, "Physics ancestor scale to be (1,1)");
    }

    @Test
    public void v3InternalJointsRoundTripWithAssetLocalEndpoints() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(0).physicsBody = body();
        asset.entities.get(1).physicsBody = body();
        GameObjectAsset.GameObjectJointData joint = distanceJoint(7, 1, 2);
        asset.joints.add(joint);

        GameObjectAsset restored = loader.fromJson(loader.toJson(asset));

        Assert.assertEquals(GameObjectAsset.SCHEMA_VERSION, restored.schemaVersion);
        Assert.assertEquals(1, restored.joints.size);
        GameObjectAsset.GameObjectJointData restoredJoint = restored.joints.get(0);
        Assert.assertEquals(7, restoredJoint.jointLocalId);
        Assert.assertEquals(PhysicsJointComponent.TYPE_DISTANCE, restoredJoint.type);
        Assert.assertEquals(1, restoredJoint.bodyALocalEntityId);
        Assert.assertEquals(2, restoredJoint.bodyBLocalEntityId);
        Assert.assertEquals(3.5f, restoredJoint.distance.lengthM, 0f);
    }

    @Test
    public void v3JointEndpointOutsideAssetIsRejected() {
        GameObjectAsset asset = validNestedAsset();
        asset.entities.get(0).physicsBody = body();
        asset.entities.get(1).physicsBody = body();
        asset.joints.add(distanceJoint(1, 1, 99));
        rejected(asset, "requires two asset-local entity endpoints");
    }

    @Test
    public void v2AssetsAreRejectedRatherThanSilentlyMigrated() {
        GameObjectAsset asset = validNestedAsset();
        asset.schemaVersion = 2;
        rejected(asset, "schemaVersion must be 7");
    }

    private void rejected(GameObjectAsset asset, String diagnostic) {
        try {
            loader.toJson(asset);
            Assert.fail("Expected rejection containing: " + diagnostic);
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage(), expected.getMessage().contains(diagnostic));
        }
    }

    private static GameObjectAsset validNestedAsset() {
        GameObjectAsset asset = new GameObjectAsset();
        asset.rootSourceEntityId = 1;
        asset.entities.add(entity(1, -1, true, 0, 0f));
        asset.entities.add(entity(2, 1, true, 7, 4f));
        asset.entities.add(entity(3, 2, false, 3, 2f));
        return asset;
    }

    private static GameObjectAsset.GameObjectEntityData entity(
            int id, int parent, boolean root, int localZ, float x) {
        GameObjectAsset.GameObjectEntityData entity =
                new GameObjectAsset.GameObjectEntityData();
        entity.sourceEntityId = id;
        entity.parentSourceEntityId = parent;
        entity.transform = new GameObjectAsset.TransformData();
        entity.transform.x = x;
        entity.transform.scaleX = 1f;
        entity.transform.scaleY = 1f;
        entity.entityIndex = new GameObjectAsset.EntityIndexData();
        entity.entityIndex.zIndex = localZ;
        if (root) entity.gameObject = new GameObjectAsset.GameObjectData();
        return entity;
    }

    private static GameObjectAsset.PhysicsBodyData body() {
        GameObjectAsset.PhysicsBodyData body = new GameObjectAsset.PhysicsBodyData();
        body.type = PhysicsBodyComponent.KINEMATIC;
        body.fixedRotation = true;
        body.bullet = true;
        body.allowSleep = false;
        body.awake = false;
        body.gravityScale = .75f;
        body.linearDamping = .5f;
        body.angularDamping = .25f;
        return body;
    }

    private static GameObjectAsset.GameObjectJointData distanceJoint(
            int localId, int bodyA, int bodyB) {
        GameObjectAsset.GameObjectJointData joint = new GameObjectAsset.GameObjectJointData();
        joint.jointLocalId = localId;
        joint.type = PhysicsJointComponent.TYPE_DISTANCE;
        joint.bodyALocalEntityId = bodyA;
        joint.bodyBLocalEntityId = bodyB;
        joint.anchorAx = .25f;
        joint.anchorAy = .5f;
        joint.anchorBx = .75f;
        joint.anchorBy = 1f;
        joint.distance = new GameObjectAsset.DistanceJointData();
        joint.distance.lengthM = 3.5f;
        joint.distance.frequencyHz = 2f;
        joint.distance.dampingRatio = .4f;
        return joint;
    }

    private static GameObjectAsset.PhysicsShapeData shape(
            int localShapeId, PhysicsGeometryData geometry) {
        GameObjectAsset.PhysicsShapeData shape = new GameObjectAsset.PhysicsShapeData();
        shape.localShapeId = localShapeId;
        shape.geometry = geometry;
        shape.density = 2f;
        shape.friction = .6f;
        shape.restitution = .4f;
        shape.sensor = true;
        shape.categoryBits = 0x0002;
        shape.maskBits = 0x00F0;
        shape.groupIndex = -3;
        shape.enabled = false;
        return shape;
    }

    private static PhysicsGeometryData box() {
        PhysicsGeometryData geometry = new PhysicsGeometryData();
        geometry.shapeType = PhysicsGeometryData.SHAPE_BOX;
        geometry.halfWidth = 2f;
        geometry.halfHeight = 3f;
        return geometry;
    }

    private static PhysicsGeometryData circle() {
        PhysicsGeometryData geometry = new PhysicsGeometryData();
        geometry.shapeType = PhysicsGeometryData.SHAPE_CIRCLE;
        geometry.radius = 4f;
        return geometry;
    }

    private static PhysicsGeometryData polygon() {
        PhysicsGeometryData geometry = new PhysicsGeometryData();
        geometry.shapeType = PhysicsGeometryData.SHAPE_POLYGON;
        geometry.polygonVertexCount = 3;
        geometry.polygonVertices = new float[]{0f, 0f, 2f, 0f, 0f, 3f};
        return geometry;
    }
}
