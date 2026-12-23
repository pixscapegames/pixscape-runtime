package games.pixscape.runtime.loading;

import com.artemis.*;
import com.artemis.io.JsonArtemisSerializer;
import com.artemis.io.SaveFileFormat;
import com.artemis.managers.WorldSerializationManager;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.IntSet;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.light.ConeLightComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.component.spatial.SpatialBlocksComponent;
import games.pixscape.runtime.hierarchy.GameObjectHierarchyValidator;
import games.pixscape.runtime.physics.PhysicsShapeIdentityValidator;
import games.pixscape.runtime.render.DirtyBits;
import games.pixscape.runtime.render.GeometryDirty;
import games.pixscape.runtime.service.IdentityRegistry;
import games.pixscape.runtime.service.PhysicsService;
import games.pixscape.runtime.spatial.SpatialBlockData;
import games.pixscape.runtime.system.DirtyTrackerSystem;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

public final class SceneLoader {

    private final FileHandle inFile;
    private final SceneMetaRuntime sceneMeta;
    private final SceneMetaRuntime candidateMeta;
    private final String document;
    private final boolean checked;

    /**
     * Loads a scene from the given file.
     *
     * @param world             ECS world
     * @param inFile            scene file (ex: scenes/scene1.json)
     * @param clearContentFirst if true, clears the world before loading
     */
    public static SaveFileFormat loadScene(World world,
                                           FileHandle inFile,
                                           boolean clearContentFirst,
                                           SceneMetaRuntime sceneMeta) {
        return new SceneLoader(inFile, sceneMeta).loadInto(world, clearContentFirst);
    }

    /** Snapshot input before scene replacement. Check lighting-bearing archetypes in the temporary World. */
    public SceneLoader(FileHandle inFile, SceneMetaRuntime sceneMeta) {
        this.inFile = inFile;
        this.sceneMeta = sceneMeta;
        if (!inFile.exists()) {
            throw new RuntimeException("Scene file not found: " + inFile.path());
        }

        String serialized = inFile.readString("UTF-8");
        SceneMetaRuntime.validateSceneSchemaVersion(
                sceneMeta != null ? sceneMeta.sceneSchemaVersion : -1,
                sceneMeta != null ? sceneMeta.name : inFile.path());
        JsonValue root = new JsonReader().parse(serialized);
        checked = checkLightingFields(root, inFile.path());
        JsonValue entities = root.get("entities");
        int entityCount = entities == null ? 0 : entities.size;
        candidateMeta = new SceneMetaRuntime(sceneMeta);
        document = checked ? validateSerializedScene(serialized, candidateMeta, inFile) : serialized;
        if (sceneMeta != null) {
            sceneMeta.loadedEntityCount = entityCount;
        }
    }

    public SaveFileFormat loadInto(World world, boolean clearContentFirst) {
        // Preserve the existing validation phase for scenes that cannot carry surface data.
        String serialized = checked ? document : validateSerializedScene(document, candidateMeta, inFile);

        if (clearContentFirst) {
            clearWorldContent(world);
        }

        WorldSerializationManager wsm =
                world.getSystem(WorldSerializationManager.class);
        if (wsm.getSerializer() == null
                || !(wsm.getSerializer() instanceof JsonArtemisSerializer)) {
            wsm.setSerializer(new JsonArtemisSerializer(world));
        }

        try (InputStream in = new ByteArrayInputStream(serialized.getBytes("UTF-8"))) {
            SaveFileFormat format = wsm.load(in, SaveFileFormat.class);
            validateActorSpatialRectangles(format, world);
            compactCustomProperties(format, world);
            refreshTransformCaches(format, world);
            sceneMeta.sceneSchemaVersion = candidateMeta.sceneSchemaVersion;
            sceneMeta.nextEntityStableId = candidateMeta.nextEntityStableId;
            return format;

        } catch (Exception e) {
            if (clearContentFirst) clearWorldContent(world);
            String detail = e.getMessage();
            throw new RuntimeException(
                    "Error while loading scene: " + inFile.path()
                            + (detail != null && !detail.isEmpty() ? ": " + detail : ""),
                    e);
        }
    }

    private static void refreshTransformCaches(
            SaveFileFormat format, World world) {
        ComponentMapper<TransformComponent> transforms =
                world.getMapper(TransformComponent.class);
        int[] entityIds = format.entities.getData();
        for (int i = 0, n = format.entities.size(); i < n; i++) {
            TransformComponent transform =
                    transforms.getSafe(entityIds[i], null);
            if (transform != null) transform.refreshCaches();
        }
    }

    private static String validateSerializedScene(String serialized, SceneMetaRuntime sceneMeta,
                                                FileHandle sceneFile) {
        World validationWorld = new World(new WorldConfiguration()
                .setSystem(new WorldSerializationManager()));
        try {
            ContentLayerValidator.validateSerializedScene(serialized, "Scene '" + sceneFile.path() + "'");
            WorldSerializationManager validationSerialization =
                    validationWorld.getSystem(WorldSerializationManager.class);
            validationSerialization.setSerializer(
                    new JsonArtemisSerializer(validationWorld));
            try (InputStream in =
                         new ByteArrayInputStream(serialized.getBytes("UTF-8"))) {
                SaveFileFormat format =
                        validationSerialization.load(in, SaveFileFormat.class);
                com.badlogic.gdx.utils.IntMap<String> authoredNames = new com.badlogic.gdx.utils.IntMap<String>();
                for (int i = 0; i < format.entities.size(); i++) {
                    int entity = format.entities.get(i);
                    PixscapeIdentityComponent identity = validationWorld.getMapper(PixscapeIdentityComponent.class)
                            .getSafe(entity, null);
                    if (identity != null) {
                        authoredNames.put(entity, identity.name);
                    }
                }
                // This world contains only the candidate scene. Check the effective
                // components after archetypes have been materialized, before touching
                // the caller's world (which may contain other scenes or temporary entities).
                ContentLayerValidator.validateWorld(
                        validationWorld, "Scene '" + sceneFile.path() + "'");
                validateCustomProperties(format, validationWorld, sceneFile);
                validatePersistentIdentities(
                        format, validationWorld, sceneMeta, sceneFile);
                TiledMapSceneBindings.bindConfigurations(validationWorld, format, sceneMeta);
                validateGameObjectHierarchy(
                        format, validationWorld, sceneMeta, sceneFile);
                validatePhysicsSchema(
                        format, validationWorld, sceneMeta, sceneFile);
                validateTiledMapConfigurations(format, validationWorld, sceneFile);
                validateActorSpatialRectangles(format, validationWorld);
                sceneMeta.sceneSchemaVersion = SceneMetaRuntime.CURRENT_SCENE_SCHEMA_VERSION;
                // Identity indexes normalize lookup keys. Candidate validation must
                // not rewrite authored labels while preparing the converted document.
                for (com.badlogic.gdx.utils.IntMap.Entry<String> entry : authoredNames.entries()) {
                    validationWorld.getMapper(PixscapeIdentityComponent.class).get(entry.key).name = entry.value;
                }
                java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
                validationSerialization.save(output, format);
                return output.toString("UTF-8");
            }
        } catch (Exception e) {
            String detail = e.getMessage();
            throw new RuntimeException(
                    "Error while loading scene: " + sceneFile.path()
                            + (detail != null && !detail.isEmpty()
                            ? ": " + detail
                            : ""),
                    e);
        } finally {
            validationWorld.dispose();
        }
    }

    private static void validateActorSpatialRectangles(SaveFileFormat format, World world) {
        for (int i = 0; i < format.entities.size(); i++) {
            int e = format.entities.get(i);
            games.pixscape.runtime.component.spatial.SpatialRepresentationComponent h = world.getMapper(
                    games.pixscape.runtime.component.spatial.SpatialRepresentationComponent.class).getSafe(e, null);
            games.pixscape.runtime.component.spatial.SpatialFootprintComponent footprint = world.getMapper(
                    games.pixscape.runtime.component.spatial.SpatialFootprintComponent.class).getSafe(e, null);
            if (footprint != null) {
                footprint.validate();
            }
            if (h != null && h.rectangles != null) {
                h.rectangles.validate();
                games.pixscape.runtime.component.AnimationComponent animation = world.getMapper(
                        games.pixscape.runtime.component.AnimationComponent.class).getSafe(e, null);
                games.pixscape.runtime.component.AssetRefComponent asset = world.getMapper(
                        games.pixscape.runtime.component.AssetRefComponent.class).getSafe(e, null);
                if (animation != null && asset != null) {
                    h.rectangles.bindInitial(asset.assetId, animation.currentClip);
                }
            }
        }
    }

    private static void validateGameObjectHierarchy(
            SaveFileFormat format, World world, SceneMetaRuntime sceneMeta, FileHandle sceneFile) {
        IdentityRegistry identities = new IdentityRegistry();
        identities.bind(world, sceneMeta);
        try {
            identities.rebuild();
            new GameObjectHierarchyValidator(world, identities)
                    .validateEntities(format.entities);
            games.pixscape.runtime.service.SpatialScenePolicy.validateScene(world, identities, format.entities);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Scene '" + sceneFile.path() + "' has invalid Game Object hierarchy: "
                            + ex.getMessage(), ex);
        } finally {
            identities.bind(null, null);
        }
    }

    private static void validateTiledMapConfigurations(
            SaveFileFormat format, World world, FileHandle sceneFile) {
        ComponentMapper<TiledLayerComponent> tiledMaps =
                world.getMapper(TiledLayerComponent.class);
        int[] entityIds = format.entities.getData();
        for (int i = 0, n = format.entities.size(); i < n; i++) {
            int entityId = entityIds[i];
            TiledLayerComponent tiled = tiledMaps.getSafe(entityId, null);
            if (tiled == null) continue;
            try {
                tiled.validateGridConfiguration();
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(
                        "Scene '" + sceneFile.path()
                                + "' has invalid Tiled map configuration on entityId="
                                + entityId + ": " + ex.getMessage(), ex);
            }
        }
    }

    private static void validateCustomProperties(
            SaveFileFormat format, World world, FileHandle sceneFile) {
        ComponentMapper<CustomPropertiesComponent> customProperties =
                world.getMapper(CustomPropertiesComponent.class);
        int[] entityIds = format.entities.getData();
        for (int i = 0, n = format.entities.size(); i < n; i++) {
            int entityId = entityIds[i];
            CustomPropertiesComponent component =
                    customProperties.getSafe(entityId, null);
            if (component == null) continue;
            if (component.properties == null) {
                throw customPropertiesFailure(
                        sceneFile, entityId, "PropertySet must not be null.", null);
            }
            try {
                component.properties.validate();
            } catch (IllegalArgumentException | IllegalStateException ex) {
                throw customPropertiesFailure(sceneFile, entityId, ex.getMessage(), ex);
            }
        }
    }

    private static void compactCustomProperties(SaveFileFormat format, World world) {
        ComponentMapper<CustomPropertiesComponent> customProperties =
                world.getMapper(CustomPropertiesComponent.class);
        int[] entityIds = format.entities.getData();
        for (int i = 0, n = format.entities.size(); i < n; i++) {
            CustomPropertiesComponent component =
                    customProperties.getSafe(entityIds[i], null);
            if (component != null) component.properties.compact();
        }
    }

    private static IllegalArgumentException customPropertiesFailure(
            FileHandle sceneFile, int entityId, String detail, Throwable cause) {
        String message = "Scene '" + sceneFile.path()
                + "' has invalid custom properties on entityId=" + entityId
                + ": " + detail;
        return cause != null
                ? new IllegalArgumentException(message, cause)
                : new IllegalArgumentException(message);
    }

    private static void validatePhysicsSchema(SaveFileFormat format, World world,
                                              SceneMetaRuntime sceneMeta,
                                              FileHandle sceneFile) {
        if (sceneMeta.physicsEnabled) {
            PhysicsService.requireJointBodies(world, format.entities, "Scene '" + sceneFile.path() + "'");
            return;
        }

        PhysicsService.requireNoAuthoredPhysics(
                world,
                format.entities,
                "Scene '" + sceneFile.path() + "'");
    }

    private static void validatePersistentIdentities(SaveFileFormat format, World world,
                                                     SceneMetaRuntime sceneMeta, FileHandle sceneFile) {
        if (sceneMeta == null) {
            throw new IllegalArgumentException("Scene metadata is required to validate persistent identities: "
                    + sceneFile.path());
        }
        if (format == null || format.entities == null) {
            throw new IllegalArgumentException("Serialized entity list is missing: " + sceneFile.path());
        }
        if (sceneMeta.nextEntityStableId <= 0) {
            throw identityFailure(sceneFile, "entityStableId", -1, -1, sceneMeta.nextEntityStableId,
                    "high-water must be positive");
        }

        ComponentMapper<PixscapeIdentityComponent> identities = world.getMapper(PixscapeIdentityComponent.class);
        ComponentMapper<TransformComponent> transforms = world.getMapper(TransformComponent.class);
        ComponentMapper<SpatialBlocksComponent> spatialBlocks = world.getMapper(SpatialBlocksComponent.class);
        IntSet stableIds = new IntSet();
        int maxStableId = 0;
        int[] data = format.entities.getData();
        for (int i = 0; i < format.entities.size(); i++) {
            int entityId = data[i];
            TransformComponent transform = transforms.getSafe(entityId, null);
            if (transform != null) transform.refreshCaches();
            PixscapeIdentityComponent identity = identities.getSafe(entityId, null);
            if (identity != null) {
                if (identity.stableId <= 0) {
                    throw identityFailure(sceneFile, "entityStableId", entityId,
                            identity.stableId, sceneMeta.nextEntityStableId, "ID must be positive");
                }
                if (!stableIds.add(identity.stableId)) {
                    throw identityFailure(sceneFile, "entityStableId", entityId,
                            identity.stableId, sceneMeta.nextEntityStableId, "duplicate ID");
                }
                maxStableId = Math.max(maxStableId, identity.stableId);
            }

            validateSpatialBlockIdentities(spatialBlocks.getSafe(entityId, null), identity, sceneFile, entityId);
        }
        if (sceneMeta.nextEntityStableId <= maxStableId) {
            throw identityFailure(sceneFile, "entityStableId", -1, maxStableId, sceneMeta.nextEntityStableId,
                    "high-water must be greater than max ID");
        }

        try {
            PhysicsShapeIdentityValidator.validateEntities(
                    world, format.entities, sceneMeta);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Scene '" + sceneFile.path()
                    + "', domain physicsShapeId, high-water " + sceneMeta.nextPhysicsShapeId
                    + ": " + ex.getMessage(), ex);
        }
    }

    private static void validateSpatialBlockIdentities(SpatialBlocksComponent component,
                                                       PixscapeIdentityComponent ownerIdentity, FileHandle sceneFile, int entityId) {
        if (component == null) return;
        if (ownerIdentity == null || ownerIdentity.stableId <= 0) {
            throw identityFailure(sceneFile, "spatialOwnerStableId", entityId,
                    ownerIdentity != null ? ownerIdentity.stableId : -1, component.nextSpatialBlockId,
                    "owner has no positive entityStableId");
        }
        if (component.nextSpatialBlockId <= 0) {
            throw identityFailure(sceneFile, "spatialBlockId", entityId, ownerIdentity.stableId,
                    component.nextSpatialBlockId, "high-water must be positive");
        }
        IntSet ids = new IntSet();
        int max = 0;
        if (component.blocks != null) {
            for (int i = 0; i < component.blocks.size; i++) {
                SpatialBlockData block = component.blocks.get(i);
                if (block == null) {
                    throw identityFailure(sceneFile, "spatialBlockId", entityId, -1, component.nextSpatialBlockId,
                            "null block");
                }
                if (block.id <= 0) {
                    throw identityFailure(sceneFile, "spatialBlockId", entityId, block.id, component.nextSpatialBlockId,
                            "ID must be positive");
                }
                if (!ids.add(block.id)) {
                    throw identityFailure(sceneFile, "spatialBlockId", entityId, block.id, component.nextSpatialBlockId,
                            "duplicate ID");
                }
                max = Math.max(max, block.id);
            }
        }
        games.pixscape.runtime.spatial.SpatialBlockLinks.validate(component.blocks, component.links);
        if (component.nextSpatialBlockId <= max) {
            throw identityFailure(sceneFile, "spatialBlockId", entityId, max, component.nextSpatialBlockId,
                    "high-water must be greater than max ID");
        }
    }

    private static IllegalArgumentException identityFailure(FileHandle sceneFile, String domain, int entityId,
                                                            int badId, int highWater, String reason) {
        return new IllegalArgumentException("Scene '" + sceneFile.path() + "', domain " + domain + ", entity "
                + entityId + ", bad/max ID " + badId + ", high-water " + highWater + ": " + reason + ".");
    }

    private static void clearWorldContent(World world) {
        IntBag bag = world.getAspectSubscriptionManager()
                .get(Aspect.all())
                .getEntities();

        int[] data = bag.getData();
        for (int i = 0, n = bag.size(); i < n; i++) {
            world.delete(data[i]);
        }

        world.process();
    }

    public static void forceFullRenderDirty(World world) {
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        if (dirty == null) return;

        ComponentMapper<VisibilityComponent> mVis = world.getMapper(VisibilityComponent.class);

        EntitySubscription geometrySub = world.getAspectSubscriptionManager().get(
                Aspect.all(TransformComponent.class,
                        DimensionsComponent.class,
                        OrientedBoundsComponent.class,
                        AABBComponent.class)
        );
        IntBag geometryBag = geometrySub.getEntities();
        int[] geometryData = geometryBag.getData();

        for (int i = 0, n = geometryBag.size(); i < n; i++) {
            int e = geometryData[i];
            dirty.geometry(e, GeometryDirty.ALL);
        }

        EntitySubscription renderSub = world.getAspectSubscriptionManager().get(
                Aspect.all(
                        OrientedBoundsComponent.class,
                        RenderMaterialComponent.class,
                        EntityIndexComponent.class,
                        VisibilityComponent.class
                ).one(
                        TextureRegionComponent.class,
                        PointLightComponent.class,
                        ConeLightComponent.class
                )
        );
        IntBag renderBag = renderSub.getEntities();
        int[] renderData = renderBag.getData();

        for (int i = 0, n = renderBag.size(); i < n; i++) {
            int e = renderData[i];
            if (mVis != null && mVis.has(e)) {
                VisibilityComponent vis = mVis.get(e);
                vis.culledByFrustum = false;
                vis.inView = true;
            }
            dirty.mark(e, DirtyBits.EVERYTHING);
        }
    }

    /**
     * Cold load/export check: feature-era independent planes require explicit conversion.
     */
    public static void validateMapLightingConvention(String serialized, String source) {
        checkLightingFields(new JsonReader().parse(serialized), source);
    }

    private static boolean checkLightingFields(JsonValue root, String source) {
        JsonValue identifiers = root.get("componentIdentifiers");
        JsonValue name = identifiers != null ? identifiers.get(TiledLayerComponent.class.getName()) : null;
        String mapName = name != null ? name.asString() : "TiledLayerComponent";
        JsonValue alias = identifiers == null ? null : identifiers.get(SurfaceLightingComponent.class.getName());
        String key = alias == null ? "SurfaceLightingComponent" : alias.asString();
        boolean lighting = alias != null;
        JsonValue entities = root.get("entities");
        for (JsonValue entity = entities != null ? entities.child : null; entity != null; entity = entity.next) {
            JsonValue components = entity.get("components"), map = components != null ? components.get(mapName) : null;
            if (map != null && map.has("lightingPlaneAltitude")) {
                throw new IllegalArgumentException(source + " entity=" + entity.name
                        + " contains obsolete lightingPlaneAltitude. Explicitly convert this feature-era scene to the drawn-plane altitude convention before loading/exporting.");
            }
            JsonValue surface = components == null ? null : components.get(key);
            if (surface != null) {
                lighting = true;
                JsonValue mode = surface.get("surface");
                if (mode != null && (!mode.isString() || !SurfaceLightingComponent.Surface.accepts(mode.asString()))) {
                    throw new IllegalArgumentException(source + " entity=" + entity.name
                            + " invalid surface " + mode + " (expected SPRITE or GROUND)");
                }
            }
        }
        return lighting;
    }

    public static int countTiledLayers(FileHandle sceneFile) {

        if (!sceneFile.exists()) return 0;

        JsonValue root = new JsonReader().parse(sceneFile);

        JsonValue entities = root.get("entities");
        if (entities == null || !entities.isObject()) return 0;

        int count = 0;

        for (JsonValue ent = entities.child; ent != null; ent = ent.next) {

            JsonValue comps = ent.get("components");
            if (comps == null || !comps.isObject()) continue;

            if (comps.has("TiledLayerComponent")) {
                count++;
            }
        }

        return count;
    }
}
