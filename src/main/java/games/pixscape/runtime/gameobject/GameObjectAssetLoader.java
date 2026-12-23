package games.pixscape.runtime.gameobject;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.*;
import games.pixscape.runtime.component.SurfaceLightingComponent;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.physics.PhysicsJointComponent;
import games.pixscape.runtime.hierarchy.GameObjectCompositionState;
import games.pixscape.runtime.physics.PhysicsShapeData;
import games.pixscape.runtime.property.PropertySet;
import games.pixscape.runtime.render.SortKey64;
import games.pixscape.runtime.spatial.ActorSpatialRectangles;

/**
 * Strict reader/writer for the independent Game Object asset schema.
 */
public final class GameObjectAssetLoader {
    private final Json json = createJson();

    public GameObjectAsset load(FileHandle file) {
        return read(parse(file), file);
    }

    private static JsonValue parse(FileHandle file) {
        requireExtension(file);
        if (!file.exists()) {
            throw failure(file, "asset does not exist");
        }
        return new JsonReader().parse(file.readString("UTF-8"));
    }

    /** Snapshot of a declared resource, before the next scene's atlas is bound. */
    public static final class Source {
        private final FileHandle file;
        private JsonValue document;
        private GameObjectAsset asset;

        public Source(FileHandle file) {
            this.file = file;
            document = parse(file);
            // Keep the usual binding phase for definitions without Lighting data.
            JsonValue entities = document.get("entities");
            for (JsonValue node = entities == null ? null : entities.child; node != null; node = node.next) {
                JsonValue lighting = node.get("surfaceLighting");
                if (lighting != null && !lighting.isNull()) {
                    validated();
                    break;
                }
            }
        }

        GameObjectAsset validated() {
            if (asset == null) {
                asset = new GameObjectAssetLoader().read(document, file);
                document = null;
            }
            return asset;
        }
    }

    private GameObjectAsset read(JsonValue root, FileHandle file) {
        requireSchemaVersion(root, file);
        validateSerializedEntities(root, file);
        GameObjectAsset asset = json.readValue(GameObjectAsset.class, root);
        validate(asset, file);
        return asset;
    }

    public void save(FileHandle file, GameObjectAsset asset) {
        requireExtension(file);
        validate(asset, file);
        if (file.parent() != null) file.parent().mkdirs();
        file.writeString(json.prettyPrint(asset), false, "UTF-8");
    }

    public String toJson(GameObjectAsset asset) {
        validate(asset, null);
        return json.prettyPrint(asset);
    }

    public GameObjectAsset fromJson(String serialized) {
        if (serialized == null) throw failure(null, "JSON is required");
        return read(new JsonReader().parse(serialized), null);
    }

    public void validate(GameObjectAsset asset, FileHandle file) {
        if (asset == null) throw failure(file, "asset is null");
        if (asset.schemaVersion != GameObjectAsset.SCHEMA_VERSION) {
            throw failure(file, "schemaVersion must be " + GameObjectAsset.SCHEMA_VERSION
                    + ", found " + asset.schemaVersion);
        }
        if (asset.entities == null || asset.entities.isEmpty()) {
            throw failure(file, "entities must contain exactly one top-level root");
        }
        IntMap<GameObjectAsset.GameObjectEntityData> byId = new IntMap<>();
        int topLevelRoots = 0;
        for (GameObjectAsset.GameObjectEntityData entity : asset.entities) {
            if (entity == null) throw failure(file, "entities contains null");
            if (entity.sourceEntityId < 0) {
                throw failure(file, "sourceEntityId must be non-negative, found "
                        + entity.sourceEntityId);
            }
            if (byId.containsKey(entity.sourceEntityId)) {
                throw failure(file, "duplicate sourceEntityId " + entity.sourceEntityId);
            }
            byId.put(entity.sourceEntityId, entity);
            if (entity.parentSourceEntityId == -1) topLevelRoots++;
            validateAuthoredEntity(entity, file);
        }
        if (topLevelRoots != 1) {
            throw failure(file, "exactly one top-level root is required, found " + topLevelRoots);
        }
        GameObjectAsset.GameObjectEntityData root = byId.get(asset.rootSourceEntityId);
        if (root == null) {
            throw failure(file, "rootSourceEntityId " + asset.rootSourceEntityId + " is missing");
        }
        if (root.parentSourceEntityId != -1) {
            throw failure(file, "rootSourceEntityId must identify the top-level entity");
        }
        if (root.gameObject == null) {
            throw failure(file, "top-level root requires Game Object root semantics");
        }
        if (root.transform.x != 0f || root.transform.y != 0f) {
            throw failure(file, "top-level root position must be (0, 0); "
                    + "scene placement belongs to each instance");
        }
        if (root.entityIndex != null && root.entityIndex.zIndex != 0) {
            throw failure(file, "top-level root zIndex must be 0; "
                    + "scene render order belongs to each instance");
        }
        for (GameObjectAsset.GameObjectEntityData entity : asset.entities) {
            if (entity == root) continue;
            GameObjectAsset.GameObjectEntityData parent = byId.get(entity.parentSourceEntityId);
            if (parent == null) {
                throw failure(file, "sourceEntityId " + entity.sourceEntityId
                        + " references missing parentSourceEntityId "
                        + entity.parentSourceEntityId);
            }
            if (parent.gameObject == null) {
                throw failure(file, "parent sourceEntityId " + parent.sourceEntityId
                        + " must have Game Object root semantics");
            }
        }
        validateHierarchy(asset, byId, file);
        for (GameObjectAsset.GameObjectEntityData entity : asset.entities) {
            validateObjectReferences(entity.customProperties, byId, file, entity.sourceEntityId);
        }
        validateJoints(asset, byId, file);
    }

    private static void validateSerializedEntities(JsonValue root, FileHandle file) {
        JsonValue entities = root.get("entities");
        if (entities == null || !entities.isArray()) return;
        for (JsonValue entity = entities.child; entity != null; entity = entity.next) {
            if (entity.has("LayerComponent") || entity.has("layerComponent")) {
                JsonValue id = entity.get("sourceEntityId");
                throw failure(file, "sourceEntityId " + (id != null ? id.asInt() : -1)
                        + " contains LayerComponent; Game Object entities are content.");
            }
            JsonValue lighting = entity.get("surfaceLighting");
            JsonValue mode = lighting == null ? null : lighting.get("surface");
            if (mode != null && (!mode.isString() || !SurfaceLightingComponent.Surface.accepts(mode.asString()))) {
                throw failure(file, "sourceEntityId " + entity.getInt("sourceEntityId", -1)
                        + " invalid surface " + mode + " (expected SPRITE or GROUND)");
            }
            JsonValue index = entity.get("entityIndex");
            if (index != null && index.has("layerIndex")) {
                JsonValue id = entity.get("sourceEntityId");
                throw failure(file, "sourceEntityId " + (id != null ? id.asInt() : -1)
                        + " contains scene layerIndex; scene placement belongs to each instance");
            }
        }
    }

    private static void validateAuthoredEntity(
            GameObjectAsset.GameObjectEntityData entity, FileHandle file) {
        if (entity.meta != null && ("TILED_MAP".equals(entity.meta.kind) || "TILED_LAYER".equals(entity.meta.kind))) {
            throw failure(file, "Tiled maps and layers cannot be stored in Game Object assets");
        }
        if (entity.transform == null) {
            throw failure(file, "sourceEntityId " + entity.sourceEntityId
                    + " requires an authored Transform");
        }
        requireFinite(entity.transform.x, "transform.x", entity.sourceEntityId, file);
        requireFinite(entity.transform.y, "transform.y", entity.sourceEntityId, file);
        requireFinite(entity.transform.rotationRad, "transform.rotationRad", entity.sourceEntityId, file);
        requireFinite(entity.transform.scaleX, "transform.scaleX", entity.sourceEntityId, file);
        requireFinite(entity.transform.scaleY, "transform.scaleY", entity.sourceEntityId, file);
        requireFinite(entity.transform.originX, "transform.originX", entity.sourceEntityId, file);
        requireFinite(entity.transform.originY, "transform.originY", entity.sourceEntityId, file);
        if (entity.gameObject != null
                && (entity.transform.scaleX <= 0f || entity.transform.scaleY <= 0f
                || Float.compare(entity.transform.scaleX, entity.transform.scaleY) != 0)) {
            throw failure(file, "Game Object parent sourceEntityId " + entity.sourceEntityId
                    + " requires positive uniform authored scale");
        }
        if (entity.entityIndex != null
                && (entity.entityIndex.zIndex < SortKey64.MIN_Z
                || entity.entityIndex.zIndex > SortKey64.MAX_Z)) {
            throw failure(file, "sourceEntityId " + entity.sourceEntityId
                    + " zIndex is outside the supported range");
        }
        if (entity.customProperties != null) {
            try {
                entity.customProperties.validate();
            } catch (RuntimeException ex) {
                throw failure(file, "sourceEntityId " + entity.sourceEntityId
                        + " has invalid Custom Properties: " + ex.getMessage());
            }
        }
        if (entity.physicsBody != null && entity.physicsShapes == null) {
            throw failure(file, "sourceEntityId " + entity.sourceEntityId
                    + " requires a Physics Shapes list when it has a Physics Body");
        }
        if (entity.physicsBody == null && entity.physicsShapes != null && !entity.physicsShapes.isEmpty()) {
            throw failure(file, "sourceEntityId " + entity.sourceEntityId
                    + " has Physics Shapes without a Physics Body");
        }
        if (entity.physicsBody != null) validateBody(entity, file);
        if (entity.physicsShapes != null) validateShapes(entity, file);
        if (entity.spatialFootprint != null) {
            entity.spatialFootprint.validate();
        }
        if (entity.spatialRepresentation != null && entity.spatialRepresentation.rectangles != null) {
            entity.spatialRepresentation.rectangles.validate();
        }
    }

    private static void validateBody(GameObjectAsset.GameObjectEntityData entity, FileHandle file) {
        GameObjectAsset.PhysicsBodyData body = entity.physicsBody;
        if (body.type != PhysicsBodyComponent.STATIC
                && body.type != PhysicsBodyComponent.KINEMATIC
                && body.type != PhysicsBodyComponent.DYNAMIC) {
            throw failure(file, "sourceEntityId " + entity.sourceEntityId
                    + " has unsupported Physics Body type " + body.type);
        }
        requireFinite(body.gravityScale, "physicsBody.gravityScale", entity.sourceEntityId, file);
        requireFinite(body.linearDamping, "physicsBody.linearDamping", entity.sourceEntityId, file);
        requireFinite(body.angularDamping, "physicsBody.angularDamping", entity.sourceEntityId, file);
    }

    private static void validateShapes(GameObjectAsset.GameObjectEntityData entity, FileHandle file) {
        IntSet localIds = new IntSet();
        for (int i = 0; i < entity.physicsShapes.size; i++) {
            GameObjectAsset.PhysicsShapeData source = entity.physicsShapes.get(i);
            if (source == null || source.localShapeId <= 0 || !localIds.add(source.localShapeId)) {
                throw failure(file, "sourceEntityId " + entity.sourceEntityId
                        + " has invalid or duplicate asset-local Physics shape ID");
            }
            PhysicsShapeData shape = new PhysicsShapeData();
            shape.physicsShapeId = source.localShapeId;
            shape.geometry = source.geometry != null ? source.geometry.copy() : null;
            shape.density = source.density;
            shape.friction = source.friction;
            shape.restitution = source.restitution;
            shape.sensor = source.sensor;
            shape.categoryBits = source.categoryBits;
            shape.maskBits = source.maskBits;
            shape.groupIndex = source.groupIndex;
            shape.enabled = source.enabled;

            try {
                shape.validateStructure();
            } catch (IllegalArgumentException ex) {
                throw failure(file, "sourceEntityId " + entity.sourceEntityId
                        + " has invalid Physics shape: " + ex.getMessage());
            }
        }
    }

    private static void validateJoints(GameObjectAsset asset,
                                       IntMap<GameObjectAsset.GameObjectEntityData> entities,
                                       FileHandle file) {
        if (asset.joints == null) throw failure(file, "joints must not be null");
        IntMap<GameObjectAsset.GameObjectJointData> byJointId = new IntMap<GameObjectAsset.GameObjectJointData>();
        for (int i = 0; i < asset.joints.size; i++) {
            GameObjectAsset.GameObjectJointData joint = asset.joints.get(i);
            if (joint == null || joint.jointLocalId <= 0 || byJointId.containsKey(joint.jointLocalId)) {
                throw failure(file, "joints contains an invalid or duplicate jointLocalId");
            }
            byJointId.put(joint.jointLocalId, joint);
            validateJointBase(joint, entities, file);
            validateJointPayload(joint, file);
        }
        for (int i = 0; i < asset.joints.size; i++) {
            GameObjectAsset.GameObjectJointData joint = asset.joints.get(i);
            if (joint.type != PhysicsJointComponent.TYPE_GEAR) continue;
            GameObjectAsset.GearJointData gear = joint.gear;
            if (gear.jointALocalId == joint.jointLocalId || gear.jointBLocalId == joint.jointLocalId
                    || gear.jointALocalId == gear.jointBLocalId) {
                throw failure(file, "jointLocalId " + joint.jointLocalId
                        + " has invalid Gear dependency references");
            }
            GameObjectAsset.GameObjectJointData sourceA = byJointId.get(gear.jointALocalId);
            GameObjectAsset.GameObjectJointData sourceB = byJointId.get(gear.jointBLocalId);
            if (!isGearSource(sourceA) || !isGearSource(sourceB)) {
                throw failure(file, "jointLocalId " + joint.jointLocalId
                        + " requires existing Revolute or Prismatic Gear source joints");
            }
        }
    }

    private static void validateJointBase(GameObjectAsset.GameObjectJointData joint,
                                          IntMap<GameObjectAsset.GameObjectEntityData> entities,
                                          FileHandle file) {
        if (!isSupportedJointType(joint.type)) {
            throw failure(file, "jointLocalId " + joint.jointLocalId + " has unsupported joint type " + joint.type);
        }
        if (joint.bodyALocalEntityId == joint.bodyBLocalEntityId) {
            throw failure(file, "jointLocalId " + joint.jointLocalId + " cannot use the same Body endpoint twice");
        }
        GameObjectAsset.GameObjectEntityData bodyA = entities.get(joint.bodyALocalEntityId);
        GameObjectAsset.GameObjectEntityData bodyB = entities.get(joint.bodyBLocalEntityId);
        if (bodyA == null || bodyB == null || bodyA.physicsBody == null || bodyB.physicsBody == null) {
            throw failure(file, "jointLocalId " + joint.jointLocalId
                    + " requires two asset-local entity endpoints with Physics Bodies");
        }
        requireFinite(joint.anchorAx, "joint.anchorAx", joint.jointLocalId, file);
        requireFinite(joint.anchorAy, "joint.anchorAy", joint.jointLocalId, file);
        requireFinite(joint.anchorBx, "joint.anchorBx", joint.jointLocalId, file);
        requireFinite(joint.anchorBy, "joint.anchorBy", joint.jointLocalId, file);
    }

    private static void validateJointPayload(GameObjectAsset.GameObjectJointData joint, FileHandle file) {
        int payloads = (joint.distance != null ? 1 : 0) + (joint.revolute != null ? 1 : 0)
                + (joint.prismatic != null ? 1 : 0) + (joint.pulley != null ? 1 : 0)
                + (joint.gear != null ? 1 : 0) + (joint.wheel != null ? 1 : 0)
                + (joint.weld != null ? 1 : 0) + (joint.friction != null ? 1 : 0)
                + (joint.motor != null ? 1 : 0);
        if (payloads != 1 || !hasMatchingPayload(joint)) {
            throw failure(file, "jointLocalId " + joint.jointLocalId
                    + " requires exactly one matching typed joint payload");
        }
        if (joint.distance != null) finite(file, joint.jointLocalId, joint.distance.lengthM,
                joint.distance.frequencyHz, joint.distance.dampingRatio);
        if (joint.revolute != null) finite(file, joint.jointLocalId, joint.revolute.lowerAngleRad,
                joint.revolute.upperAngleRad, joint.revolute.motorSpeedRad, joint.revolute.maxMotorTorque);
        if (joint.prismatic != null) finite(file, joint.jointLocalId, joint.prismatic.axisX, joint.prismatic.axisY,
                joint.prismatic.lowerTranslationM, joint.prismatic.upperTranslationM,
                joint.prismatic.motorSpeedMps, joint.prismatic.maxMotorForce);
        if (joint.pulley != null) {
            finite(file, joint.jointLocalId, joint.pulley.groundAnchorALocalX, joint.pulley.groundAnchorALocalY,
                    joint.pulley.groundAnchorBLocalX, joint.pulley.groundAnchorBLocalY,
                    joint.pulley.lengthAM, joint.pulley.lengthBM, joint.pulley.ratio);
            if (joint.pulley.lengthAM <= 0f || joint.pulley.lengthBM <= 0f || joint.pulley.ratio <= 0f) {
                throw failure(file, "jointLocalId " + joint.jointLocalId + " has invalid Pulley lengths or ratio");
            }
        }
        if (joint.gear != null) finite(file, joint.jointLocalId, joint.gear.ratio);
        if (joint.wheel != null) finite(file, joint.jointLocalId, joint.wheel.frequencyHz,
                joint.wheel.dampingRatio, joint.wheel.motorSpeedRad, joint.wheel.maxMotorTorque,
                joint.wheel.axisX, joint.wheel.axisY);
        if (joint.weld != null) finite(file, joint.jointLocalId, joint.weld.referenceAngleRad,
                joint.weld.frequencyHz, joint.weld.dampingRatio);
        if (joint.friction != null) finite(file, joint.jointLocalId, joint.friction.maxForce, joint.friction.maxTorque);
        if (joint.motor != null) finite(file, joint.jointLocalId, joint.motor.linearOffsetX,
                joint.motor.linearOffsetY, joint.motor.angularOffsetRad, joint.motor.maxForce,
                joint.motor.maxTorque, joint.motor.correctionFactor);
    }

    private static boolean hasMatchingPayload(GameObjectAsset.GameObjectJointData joint) {
        switch (joint.type) {
            case PhysicsJointComponent.TYPE_DISTANCE:
                return joint.distance != null;
            case PhysicsJointComponent.TYPE_REVOLUTE:
                return joint.revolute != null;
            case PhysicsJointComponent.TYPE_PRISMATIC:
                return joint.prismatic != null;
            case PhysicsJointComponent.TYPE_PULLEY:
                return joint.pulley != null;
            case PhysicsJointComponent.TYPE_GEAR:
                return joint.gear != null;
            case PhysicsJointComponent.TYPE_WHEEL:
                return joint.wheel != null;
            case PhysicsJointComponent.TYPE_WELD:
                return joint.weld != null;
            case PhysicsJointComponent.TYPE_FRICTION:
                return joint.friction != null;
            case PhysicsJointComponent.TYPE_MOTOR:
                return joint.motor != null;
            default:
                return false;
        }
    }

    private static boolean isSupportedJointType(int type) {
        return type >= PhysicsJointComponent.TYPE_DISTANCE && type <= PhysicsJointComponent.TYPE_MOTOR
                && type != PhysicsJointComponent.TYPE_MOUSE;
    }

    private static boolean isGearSource(GameObjectAsset.GameObjectJointData joint) {
        return joint != null && (joint.type == PhysicsJointComponent.TYPE_REVOLUTE
                || joint.type == PhysicsJointComponent.TYPE_PRISMATIC);
    }

    private static void finite(FileHandle file, int jointId, float... values) {
        for (int i = 0; i < values.length; i++) {
            if (Float.isNaN(values[i]) || Float.isInfinite(values[i])) {
                throw failure(file, "jointLocalId " + jointId + " has non-finite authored joint data");
            }
        }
    }

    private static void validateHierarchy(
            GameObjectAsset asset, IntMap<GameObjectAsset.GameObjectEntityData> byId,
            FileHandle file) {
        IntSet visiting = new IntSet();
        IntSet complete = new IntSet();
        IntIntMap owners = new IntIntMap();
        IntSet scaledChains = new IntSet();
        IntArray path = new IntArray();
        for (GameObjectAsset.GameObjectEntityData entity : asset.entities) {
            int current = entity.sourceEntityId;
            path.clear();
            while (current != -1 && !complete.contains(current)) {
                if (!visiting.add(current)) {
                    throw failure(file, "hierarchy contains a cycle at sourceEntityId " + current);
                }
                path.add(current);
                current = byId.get(current).parentSourceEntityId;
            }
            for (int i = path.size - 1; i >= 0; i--) {
                GameObjectAsset.GameObjectEntityData data = byId.get(path.get(i));
                int id = data.sourceEntityId;
                int parent = data.parentSourceEntityId;
                int owner = GameObjectCompositionState.resolveSpatialOwner(id,
                        data.spatialFootprint != null, owners.get(parent, -1));
                String error = data.surfaceLighting == null ? null : data.surfaceLighting.incompatibility(owner);
                if (error != null) {
                    String detail = assetLabel(data) + " surfaceLighting: " + error;
                    if (owner >= 0) {
                        detail += (owner == id ? " (own footprint, " : " (inherited footprint, ")
                                + assetLabel(byId.get(owner)) + ")";
                    }
                    throw failure(file, detail);
                }
                boolean scaledParent = scaledChains.contains(parent);
                if (scaledParent && data.physicsBody != null) {
                    throw failure(file, "sourceEntityId " + id
                            + " requires every Game Object Physics ancestor scale to be (1,1)");
                }
                if (scaledParent || data.transform.scaleX != 1f || data.transform.scaleY != 1f) {
                    scaledChains.add(id);
                }
                if (owner >= 0) {
                    owners.put(id, owner);
                    if (data.assetRef != null) {
                        // Match the animation component materialized by the Runtime spawner.
                        String clip = data.animation == null ? null
                                : data.animation.currentClip == null ? "" : data.animation.currentClip;
                        try {
                            ActorSpatialRectangles.requireCurrent(
                                    data.spatialRepresentation == null ? null : data.spatialRepresentation.rectangles,
                                    data.assetRef.assetId, clip);
                        } catch (IllegalArgumentException ex) {
                            throw failure(file, "sourceEntityId " + data.sourceEntityId + ": " + ex.getMessage());
                        }
                    }
                }
                visiting.remove(data.sourceEntityId);
                complete.add(data.sourceEntityId);
            }
        }
    }

    private static String assetLabel(GameObjectAsset.GameObjectEntityData entity) {
        String name = entity.identity == null ? null : entity.identity.name;
        return "sourceEntityId " + entity.sourceEntityId
                + (name == null || name.isEmpty() ? "" : " '" + name + "'");
    }

    private static void validateObjectReferences(
            PropertySet properties, IntMap<GameObjectAsset.GameObjectEntityData> byId,
            FileHandle file, int ownerSourceId) {
        if (properties == null) return;
        properties.visitObjectReferences(referencedSourceId -> {
            if (referencedSourceId != -1 && !byId.containsKey(referencedSourceId)) {
                throw failure(file, "sourceEntityId " + ownerSourceId
                        + " Custom Property contains unsupported external OBJECT reference " + referencedSourceId);
            }
        });
    }

    private static void requireExtension(FileHandle file) {
        if (file == null) throw failure(null, "file is required");
        if (!file.name().endsWith(GameObjectAsset.EXTENSION)) {
            throw failure(file, "unsupported extension; expected " + GameObjectAsset.EXTENSION);
        }
    }

    private static void requireSchemaVersion(JsonValue root, FileHandle file) {
        JsonValue value = root != null && root.isObject() ? root.get("schemaVersion") : null;
        if (value == null || !value.isLong()) {
            throw failure(file, "numeric schemaVersion " + GameObjectAsset.SCHEMA_VERSION
                    + " is required");
        }
        if (value.asInt() != GameObjectAsset.SCHEMA_VERSION) {
            throw failure(file, "unsupported schemaVersion " + value.asInt()
                    + "; expected " + GameObjectAsset.SCHEMA_VERSION);
        }
    }

    private static void requireFinite(float value, String field, int sourceId, FileHandle file) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            throw failure(file, "sourceEntityId " + sourceId + " has non-finite " + field);
        }
    }

    private static Json createJson() {
        Json json = new Json();
        json.setOutputType(JsonWriter.OutputType.json);
        json.setIgnoreUnknownFields(false);
        json.setUsePrototypes(false);
        return json;
    }

    private static IllegalArgumentException failure(FileHandle file, String detail) {
        return new IllegalArgumentException("Invalid Game Object asset "
                + (file != null ? file.path() : "<memory>") + ": " + detail + ".");
    }
}
