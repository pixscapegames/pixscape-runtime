package games.pixscape.runtime.gameobject;

import com.artemis.World;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.math.Affine2;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.utils.IntIntMap;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.ObjectIntMap;
import games.pixscape.runtime.api.GameObjectFactory.Footprints;
import games.pixscape.runtime.api.MemberPlacement;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.light.ConeLightComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.component.physics.*;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.physics.CompiledFixtureData;
import games.pixscape.runtime.physics.PhysicsShapeData;
import games.pixscape.runtime.physics.PhysicsShapeIdAllocator;
import games.pixscape.runtime.physics.PreparedPhysicsBodyCandidate;
import games.pixscape.runtime.property.PropertySet;
import games.pixscape.runtime.render.DirtyBits;
import games.pixscape.runtime.render.JointDirtyBits;
import games.pixscape.runtime.service.*;
import games.pixscape.runtime.system.AnimationSystem;
import games.pixscape.runtime.system.Box2dSyncSystem;
import games.pixscape.runtime.system.DirtyTrackerSystem;
import games.pixscape.runtime.system.GameObjectHierarchySystem;

import java.util.Map;

/**
 * Builds a real ECS Game Object hierarchy from authored asset-local data.
 */
public final class GameObjectRuntimeFragmentSpawner {
    private final IdentityRegistry identityRegistry;
    private final SceneMetaRuntime sceneMeta;
    private final AtlasRuntimeService atlasRuntimeService;
    // Owned by the scene spawner, never by a shared immutable definition or a static pool.
    private final Affine2 scaledFrame = new Affine2();
    private final IntIntMap sourceToStable = new IntIntMap();
    private final IntIntMap sourceToEntity = new IntIntMap();
    private final IntIntMap localJointToEntity = new IntIntMap();
    private final IntArray created = new IntArray(false, 16);
    private final PhysicsShapeIdAllocator shapeIds;
    private boolean spawning;

    public GameObjectRuntimeFragmentSpawner(
            IdentityRegistry identityRegistry,
            SceneMetaRuntime sceneMeta,
            AtlasRuntimeService atlasRuntimeService) {
        if (identityRegistry == null) throw new IllegalArgumentException("identityRegistry must not be null");
        if (atlasRuntimeService == null) throw new IllegalArgumentException("atlasRuntimeService must not be null");
        this.identityRegistry = identityRegistry;
        this.sceneMeta = sceneMeta;
        this.atlasRuntimeService = atlasRuntimeService;
        this.shapeIds = sceneMeta == null ? null : new PhysicsShapeIdAllocator(sceneMeta);
    }

    public SpawnResult spawn(
            World world, GameObjectRuntimeFragment fragment,
            float rootWorldX, float rootWorldY) {
        GameObjectRuntimeFragment.requireCurrentSchema(fragment);
        return spawnAsset(world, fragment.toAsset(), fragment.sourceAssetId,
                rootWorldX, rootWorldY);
    }

    public SpawnResult spawnAsset(
            World world, GameObjectAsset asset, String sourceAssetId,
            float rootWorldX, float rootWorldY) {
        try {
            new GameObjectAssetLoader().validate(asset, null);
        } catch (IllegalArgumentException ex) {
            if (sourceAssetId == null || sourceAssetId.isEmpty()) {
                throw ex;
            }
            throw new IllegalArgumentException("Cannot spawn Game Object '" + sourceAssetId + "': " + ex.getMessage(), ex);
        }
        return spawnPrepared(world, prepareValidated(asset, sourceAssetId), rootWorldX, rootWorldY);
    }

    /**
     * Loading boundary: the loader validates once, and the prepared model exclusively owns its data.
     */
    public PreparedGameObject prepare(FileHandle file, String sourceAssetId) {
        return prepareValidated(new GameObjectAssetLoader().load(file), sourceAssetId);
    }

    public PreparedGameObject bindDefinition(GameObjectAssetLoader.Source source, String sourceAssetId) {
        return prepareValidated(source.validated(), sourceAssetId);
    }

    private PreparedGameObject prepareValidated(GameObjectAsset asset, String sourceAssetId) {
        PreparedGameObject result = new PreparedGameObject(asset, sourceAssetId, topologicalOrder(asset),
                prepareAssetBindings(asset.entities), preparePhysics(asset.entities), containsAuthoredPhysics(asset));
        reserve(result);
        return result;
    }

    /** Reserves only temporary remapping storage, without allocating instance identities. */
    public void reserve(PreparedGameObject prepared) {
        if (spawning || prepared == null) {
            throw new IllegalStateException("Spawn preparation requires an idle spawner and a definition.");
        }
        sourceToStable.ensureCapacity(prepared.ordered.size);
        sourceToEntity.ensureCapacity(prepared.ordered.size);
        localJointToEntity.ensureCapacity(prepared.asset.joints.size);
        created.ensureCapacity(prepared.ordered.size + prepared.asset.joints.size);
    }

    /**
     * With a scene-bound registry, O(model size), independent of the populated World size.
     */
    public SpawnResult spawnPrepared(World world, PreparedGameObject prepared,
                                     float rootWorldX, float rootWorldY) {
        return spawnPrepared(world, prepared, rootWorldX, rootWorldY, 0, false, 1f, Footprints.KEEP_AUTHORED);
    }

    /**
     * Publishes a complete Runtime instance, including native physics, without processing the World.
     */
    public SpawnResult spawnPreparedRuntime(World world, PreparedGameObject prepared,
                                            float rootWorldX, float rootWorldY) {
        return spawnPreparedRuntime(world, prepared, rootWorldX, rootWorldY, 0);
    }

    /** Destination is prevalidated by the Runtime API before instance allocation. */
    public SpawnResult spawnPreparedRuntime(World world, PreparedGameObject prepared,
                                            float rootWorldX, float rootWorldY, int layerIndex) {
        return spawnPreparedRuntime(world, prepared, rootWorldX, rootWorldY, layerIndex, 1f, Footprints.KEEP_AUTHORED);
    }

    public SpawnResult spawnPreparedRuntime(World world, PreparedGameObject prepared,
            float rootWorldX, float rootWorldY, int layerIndex, float size, Footprints footprints) {
        return spawnPrepared(world, prepared, rootWorldX, rootWorldY, layerIndex, true, size, footprints);
    }

    private SpawnResult spawnPrepared(World world, PreparedGameObject prepared,
                                      float rootWorldX, float rootWorldY, int layerIndex, boolean completeRuntime,
                                      float size, Footprints footprints) {
        if (spawning) {
            throw new IllegalStateException("Game Object spawning is not reentrant.");
        }
        if (world == null) throw new IllegalArgumentException("world must not be null");
        if (prepared == null) throw new IllegalArgumentException("prepared model must not be null");
        if (completeRuntime && (Float.isNaN(rootWorldX) || Float.isInfinite(rootWorldX)
                || Float.isNaN(rootWorldY) || Float.isInfinite(rootWorldY))) {
            throw new IllegalArgumentException("Game Object spawn position must be finite.");
        }
        if (footprints == null) {
            throw new IllegalArgumentException("Expected a footprint policy.");
        }
        float footprintScale = footprints == Footprints.SCALE_AUTHORED ? size : 1f;
        if (size != 1f) {
            prepared.requireSize(size);
            prepared.placements.validateScale(size, footprintScale, rootWorldX, rootWorldY, scaledFrame);
        }
        if (sceneMeta != null && !sceneMeta.physicsEnabled && prepared.hasPhysics) {
            throw new IllegalStateException(
                    "Cannot spawn a Game Object with authored Physics while scene Physics is disabled.");
        }
        Box2dSyncSystem physics = world.getSystem(Box2dSyncSystem.class);
        if (completeRuntime && prepared.requiresNativePhysics) {
            if (physics == null) throw new IllegalStateException("Physics synchronization is unavailable.");
            physics.requireSynchronousSpawnAvailable();
        }
        if (!identityRegistry.isBoundTo(world, sceneMeta)) {
            identityRegistry.bind(world, sceneMeta);
            identityRegistry.rebuild();
        }
        GameObjectAsset asset = prepared.asset;
        spawning = true;
        sourceToStable.clear();
        sourceToEntity.clear();
        localJointToEntity.clear();
        created.clear();
        int rootEntityId = -1;
        try {
            allocateStableIds(asset.entities);
            Array<GameObjectAsset.GameObjectEntityData> ordered = prepared.ordered;
            for (int i = 0; i < ordered.size; i++) {
                GameObjectAsset.GameObjectEntityData data = ordered.get(i);
                int entityId = world.create();
                created.add(entityId);
                sourceToEntity.put(data.sourceEntityId, entityId);
                apply(world, entityId, data, asset.rootSourceEntityId,
                        prepared.sourceAssetId, sourceToStable, prepared.bindings.get(data.sourceEntityId),
                        prepared.physics.get(data.sourceEntityId), shapeIds, rootWorldX, rootWorldY,
                        layerIndex, size, footprintScale);
                identityRegistry.indexEntityImmediately(entityId);
                if (data.sourceEntityId == asset.rootSourceEntityId) rootEntityId = entityId;
            }
            createJoints(world, asset.joints, sourceToEntity, rootEntityId, created);
            markCreatedDirty(world, created);
            IntBag createdIds = toBag(created);
            GameObjectHierarchySystem hierarchy = world.getSystem(GameObjectHierarchySystem.class);
            if (hierarchy != null) hierarchy.registerPreparedSpawn(createdIds);
            games.pixscape.runtime.system.GameObjectCompositionSystem composition =
                    world.getSystem(games.pixscape.runtime.system.GameObjectCompositionSystem.class);
            if (composition != null) {
                composition.registerPreparedSpawn(createdIds);
            }
            if (completeRuntime) {
                if (hierarchy == null) throw new IllegalStateException("Game Object hierarchy is unavailable.");
                hierarchy.resolvePreparedSpawn(createdIds);
                if (prepared.requiresNativePhysics) physics.materializePreparedSpawn(createdIds);
            }
            return new SpawnResult(createdIds, rootEntityId);
        } catch (RuntimeException failure) {
            rollback(world, created);
            throw failure;
        } catch (Error failure) {
            rollback(world, created);
            throw failure;
        } finally {
            created.clear();
            sourceToStable.clear();
            sourceToEntity.clear();
            localJointToEntity.clear();
            spawning = false;
        }
    }

    private static boolean containsAuthoredPhysics(GameObjectAsset asset) {
        if (!asset.joints.isEmpty()) return true;
        for (int i = 0; i < asset.entities.size; i++) {
            GameObjectAsset.GameObjectEntityData entity = asset.entities.get(i);
            if (entity.physicsBody != null || !entity.physicsShapes.isEmpty()) return true;
        }
        return false;
    }

    /**
     * Publishes standalone Scene joints only after every hierarchy Body endpoint exists.
     */
    private void createJoints(World world, Array<GameObjectAsset.GameObjectJointData> joints,
                              IntIntMap sourceToEntity, int rootEntityId, IntArray created) {
        if (joints.isEmpty()) return;
        localJointToEntity.clear();
        for (int i = 0; i < joints.size; i++) {
            GameObjectAsset.GameObjectJointData source = joints.get(i);
            int jointEntityId = world.create();
            created.add(jointEntityId);
            localJointToEntity.put(source.jointLocalId, jointEntityId);
            identityRegistry.ensureStableId(jointEntityId);
            PhysicsJointComponent base = world.getMapper(PhysicsJointComponent.class).create(jointEntityId);
            base.type = source.type;
            base.aEid = sourceToEntity.get(source.bodyALocalEntityId, -1);
            base.bEid = sourceToEntity.get(source.bodyBLocalEntityId, -1);
            base.collideConnected = source.collideConnected;
            base.anchorAx = source.anchorAx;
            base.anchorAy = source.anchorAy;
            base.anchorBx = source.anchorBx;
            base.anchorBy = source.anchorBy;
            applyTypedJoint(world, jointEntityId, source, rootEntityId);
        }
        for (int i = 0; i < joints.size; i++) {
            GameObjectAsset.GameObjectJointData source = joints.get(i);
            if (source.type != PhysicsJointComponent.TYPE_GEAR) continue;
            PhysicsGearJointComponent gear = world.getMapper(PhysicsGearJointComponent.class)
                    .get(localJointToEntity.get(source.jointLocalId, -1));
            gear.joint1Eid = localJointToEntity.get(source.gear.jointALocalId, -1);
            gear.joint2Eid = localJointToEntity.get(source.gear.jointBLocalId, -1);
        }
    }

    private void applyTypedJoint(World world, int entityId,
                                 GameObjectAsset.GameObjectJointData source, int rootEntityId) {
        switch (source.type) {
            case PhysicsJointComponent.TYPE_DISTANCE: {
                PhysicsDistanceJointComponent value = world.getMapper(PhysicsDistanceJointComponent.class).create(entityId);
                value.lengthM = source.distance.lengthM;
                value.frequencyHz = source.distance.frequencyHz;
                value.dampingRatio = source.distance.dampingRatio;
                break;
            }
            case PhysicsJointComponent.TYPE_REVOLUTE: {
                PhysicsRevoluteJointComponent value = world.getMapper(PhysicsRevoluteJointComponent.class).create(entityId);
                value.enableLimit = source.revolute.enableLimit;
                value.lowerAngleRad = source.revolute.lowerAngleRad;
                value.upperAngleRad = source.revolute.upperAngleRad;
                value.enableMotor = source.revolute.enableMotor;
                value.motorSpeedRad = source.revolute.motorSpeedRad;
                value.maxMotorTorque = source.revolute.maxMotorTorque;
                break;
            }
            case PhysicsJointComponent.TYPE_PRISMATIC: {
                PhysicsPrismaticJointComponent value = world.getMapper(PhysicsPrismaticJointComponent.class).create(entityId);
                value.axisX = source.prismatic.axisX;
                value.axisY = source.prismatic.axisY;
                value.enableLimit = source.prismatic.enableLimit;
                value.lowerTranslationM = source.prismatic.lowerTranslationM;
                value.upperTranslationM = source.prismatic.upperTranslationM;
                value.enableMotor = source.prismatic.enableMotor;
                value.motorSpeedMps = source.prismatic.motorSpeedMps;
                value.maxMotorForce = source.prismatic.maxMotorForce;
                break;
            }
            case PhysicsJointComponent.TYPE_PULLEY: {
                PhysicsPulleyJointComponent value = world.getMapper(PhysicsPulleyJointComponent.class).create(entityId);
                float[] a = rootLocalMetersToWorldMeters(world, rootEntityId,
                        source.pulley.groundAnchorALocalX, source.pulley.groundAnchorALocalY);
                float[] b = rootLocalMetersToWorldMeters(world, rootEntityId,
                        source.pulley.groundAnchorBLocalX, source.pulley.groundAnchorBLocalY);
                value.groundAx = a[0];
                value.groundAy = a[1];
                value.groundBx = b[0];
                value.groundBy = b[1];
                value.lengthAM = source.pulley.lengthAM;
                value.lengthBM = source.pulley.lengthBM;
                value.ratio = source.pulley.ratio;
                break;
            }
            case PhysicsJointComponent.TYPE_GEAR: {
                PhysicsGearJointComponent value = world.getMapper(PhysicsGearJointComponent.class).create(entityId);
                value.ratio = source.gear.ratio;
                break;
            }
            case PhysicsJointComponent.TYPE_WHEEL: {
                PhysicsWheelJointComponent value = world.getMapper(PhysicsWheelJointComponent.class).create(entityId);
                value.frequencyHz = source.wheel.frequencyHz;
                value.dampingRatio = source.wheel.dampingRatio;
                value.enableMotor = source.wheel.enableMotor;
                value.motorSpeedRad = source.wheel.motorSpeedRad;
                value.maxMotorTorque = source.wheel.maxMotorTorque;
                value.axisX = source.wheel.axisX;
                value.axisY = source.wheel.axisY;
                break;
            }
            case PhysicsJointComponent.TYPE_WELD: {
                PhysicsWeldJointComponent value = world.getMapper(PhysicsWeldJointComponent.class).create(entityId);
                value.referenceAngleRad = source.weld.referenceAngleRad;
                value.frequencyHz = source.weld.frequencyHz;
                value.dampingRatio = source.weld.dampingRatio;
                break;
            }
            case PhysicsJointComponent.TYPE_FRICTION: {
                PhysicsFrictionJointComponent value = world.getMapper(PhysicsFrictionJointComponent.class).create(entityId);
                value.maxForce = source.friction.maxForce;
                value.maxTorque = source.friction.maxTorque;
                break;
            }
            case PhysicsJointComponent.TYPE_MOTOR: {
                PhysicsMotorJointComponent value = world.getMapper(PhysicsMotorJointComponent.class).create(entityId);
                value.linearOffsetX = source.motor.linearOffsetX;
                value.linearOffsetY = source.motor.linearOffsetY;
                value.angularOffsetRad = source.motor.angularOffsetRad;
                value.maxForce = source.motor.maxForce;
                value.maxTorque = source.motor.maxTorque;
                value.correctionFactor = source.motor.correctionFactor;
                break;
            }
            default:
                throw new IllegalArgumentException("Unsupported Game Object joint type " + source.type);
        }
    }

    private float[] rootLocalMetersToWorldMeters(World world, int rootEntityId, float localX, float localY) {
        TransformComponent root = world.getMapper(TransformComponent.class).get(rootEntityId);
        float ppm = sceneMeta != null && sceneMeta.pixelsPerMeter > 0f ? sceneMeta.pixelsPerMeter : 100f;
        float localWuX = localX * ppm;
        float localWuY = localY * ppm;
        float cos = com.badlogic.gdx.math.MathUtils.cos(root.rotationRad);
        float sin = com.badlogic.gdx.math.MathUtils.sin(root.rotationRad);
        float frameX = root.x + root.originX - cos * root.scaleX * root.originX
                + sin * root.scaleY * root.originY;
        float frameY = root.y + root.originY - sin * root.scaleX * root.originX
                - cos * root.scaleY * root.originY;
        return new float[]{(frameX + cos * root.scaleX * localWuX - sin * root.scaleY * localWuY) / ppm,
                (frameY + sin * root.scaleX * localWuX + cos * root.scaleY * localWuY) / ppm};
    }

    private void allocateStableIds(Array<GameObjectAsset.GameObjectEntityData> entities) {
        for (int i = 0; i < entities.size; i++) {
            GameObjectAsset.GameObjectEntityData data = entities.get(i);
            sourceToStable.put(data.sourceEntityId, identityRegistry.allocateStableId());
        }
    }

    private IntMap<PreparedAssetBinding> prepareAssetBindings(
            Array<GameObjectAsset.GameObjectEntityData> entities) {
        IntMap<PreparedAssetBinding> result = new IntMap<PreparedAssetBinding>();
        for (int i = 0; i < entities.size; i++) {
            GameObjectAsset.GameObjectEntityData data = entities.get(i);
            if (data.assetRef == null) continue;
            AtlasAssetBinding binding = atlasRuntimeService.resolveBinding(
                    data.assetRef.assetId, data.assetRef.atlasTag);
            if (binding == null) {
                throw new IllegalStateException("Game Object visual asset is unavailable before spawn: "
                        + "sourceEntityId=" + data.sourceEntityId + ", assetId="
                        + data.assetRef.assetId + ", atlasTag=" + data.assetRef.atlasTag + ".");
            }
            result.put(data.sourceEntityId, new PreparedAssetBinding(binding));
        }
        return result;
    }

    private IntMap<PreparedPhysics> preparePhysics(
            Array<GameObjectAsset.GameObjectEntityData> entities) {
        IntMap<PreparedPhysics> result = new IntMap<PreparedPhysics>();
        for (int i = 0; i < entities.size; i++) {
            GameObjectAsset.GameObjectEntityData data = entities.get(i);
            if (data.physicsBody == null) continue;
            Array<PhysicsShapeData> shapes = new Array<PhysicsShapeData>(
                    true, data.physicsShapes.size, PhysicsShapeData.class);
            for (int shapeIndex = 0; shapeIndex < data.physicsShapes.size; shapeIndex++) {
                GameObjectAsset.PhysicsShapeData source = data.physicsShapes.get(shapeIndex);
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
                shapes.add(shape);
            }
            result.put(data.sourceEntityId, new PreparedPhysics(
                    copyBody(data.physicsBody), PhysicsService.prepareBodyCandidate(shapes)));
        }
        return result;
    }

    private static Array<GameObjectAsset.GameObjectEntityData> topologicalOrder(GameObjectAsset asset) {
        Array<GameObjectAsset.GameObjectEntityData> ordered = new Array<>(asset.entities.size);
        IntMap<GameObjectAsset.GameObjectEntityData> byId = new IntMap<>(asset.entities.size);
        IntMap<IntArray> children = new IntMap<>(asset.entities.size);
        for (int i = 0; i < asset.entities.size; i++) {
            GameObjectAsset.GameObjectEntityData data = asset.entities.get(i);
            byId.put(data.sourceEntityId, data);
            IntArray siblings = children.get(data.parentSourceEntityId);
            if (siblings == null) {
                siblings = new IntArray();
                children.put(data.parentSourceEntityId, siblings);
            }
            siblings.add(data.sourceEntityId);
        }
        IntArray pending = new IntArray();
        pending.add(asset.rootSourceEntityId);
        while (pending.size > 0) {
            int id = pending.pop();
            ordered.add(byId.get(id));
            IntArray siblings = children.get(id);
            if (siblings != null) {
                for (int i = siblings.size - 1; i >= 0; i--) pending.add(siblings.get(i));
            }
        }
        return ordered;
    }

    static void copyTransform(GameObjectAsset.TransformData data, TransformComponent value) {
        value.x = data.x;
        value.y = data.y;
        value.rotationRad = data.rotationRad;
        value.scaleX = data.scaleX;
        value.scaleY = data.scaleY;
        value.originX = data.originX;
        value.originY = data.originY;
    }

    private static void apply(
            World world, int entityId, GameObjectAsset.GameObjectEntityData data,
            int rootSourceId, String sourceAssetId, IntIntMap sourceToStable,
            PreparedAssetBinding preparedBinding, PreparedPhysics preparedPhysics,
            PhysicsShapeIdAllocator shapeIds,
            float rootWorldX, float rootWorldY, int layerIndex, float size, float footprintScale) {
        if (data.transform != null) {
            TransformComponent value = world.getMapper(TransformComponent.class).create(entityId);
            copyTransform(data.transform, value);
            if (data.sourceEntityId == rootSourceId) {
                value.x = rootWorldX;
                value.y = rootWorldY;
                value.scaleX *= size;
                value.scaleY *= size;
            }
            value.refreshCaches();
        }
        EntityIndexComponent index = world.getMapper(EntityIndexComponent.class).create(entityId);
        index.layerIndex = layerIndex;
        index.zIndex = data.sourceEntityId == rootSourceId || data.entityIndex == null
                ? 0 : data.entityIndex.zIndex;
        PixscapeIdentityComponent identity = world.getMapper(PixscapeIdentityComponent.class).create(entityId);
        identity.stableId = sourceToStable.get(data.sourceEntityId, -1);
        identity.name = data.identity != null && data.identity.name != null ? data.identity.name : "";
        if (data.gameObject != null) {
            GameObjectComponent gameObject = world.getMapper(GameObjectComponent.class).create(entityId);
            gameObject.sourceAssetId = data.sourceEntityId == rootSourceId && sourceAssetId != null
                    ? sourceAssetId : "";
        }
        if (data.parentSourceEntityId != -1) {
            world.getMapper(GameObjectMemberComponent.class).create(entityId).parentStableId =
                    sourceToStable.get(data.parentSourceEntityId, -1);
        }
        if (data.tags != null) {
            PixscapeTagComponent tags = world.getMapper(PixscapeTagComponent.class).create(entityId);
            for (int i = 0; i < data.tags.values.size; i++) tags.tags.add(data.tags.values.get(i));
        }
        if (data.customProperties != null) {
            world.getMapper(CustomPropertiesComponent.class).create(entityId).properties =
                    remapProperties(data.customProperties, sourceToStable);
        }
        if (data.visibility != null)
            world.getMapper(VisibilityComponent.class).create(entityId).visible = data.visibility.visible;
        if (data.boundsFlags != null) {
            if (data.boundsFlags.hasAabb) world.getMapper(AABBComponent.class).create(entityId);
            if (data.boundsFlags.hasObb) world.getMapper(OrientedBoundsComponent.class).create(entityId);
        }
        if (data.dimensions != null) {
            DimensionsComponent dimensions = world.getMapper(DimensionsComponent.class).create(entityId);
            dimensions.width = data.dimensions.width;
            dimensions.height = data.dimensions.height;
        }
        if (data.polygonVertices != null) {
            world.getMapper(PolygonComponent.class).create(entityId).setVertices(data.polygonVertices);
        }
        if (data.polylineVertices != null) {
            world.getMapper(PolylineComponent.class).create(entityId).setVertices(data.polylineVertices);
        }
        if (data.quadDeform != null) {
            QuadDeformComponent quad = world.getMapper(QuadDeformComponent.class).create(entityId);
            quad.blX = data.quadDeform.blX;
            quad.blY = data.quadDeform.blY;
            quad.brX = data.quadDeform.brX;
            quad.brY = data.quadDeform.brY;
            quad.trX = data.quadDeform.trX;
            quad.trY = data.quadDeform.trY;
            quad.tlX = data.quadDeform.tlX;
            quad.tlY = data.quadDeform.tlY;
        }
        RenderMaterialComponent material = null;
        if (data.renderMaterial != null || data.assetRef != null) {
            material = world.getMapper(RenderMaterialComponent.class).create(entityId);
            if (data.renderMaterial != null) {
                material.shaderIdx = data.renderMaterial.shaderIdx;
                material.blendModeId = data.renderMaterial.blendModeId;
            }
        }
        if (data.assetRef != null) {
            AssetRefComponent assetRef = world.getMapper(AssetRefComponent.class).create(entityId);
            assetRef.assetId = data.assetRef.assetId;
            assetRef.atlasTag = data.assetRef.atlasTag;
            publishBinding(world, entityId, material, preparedBinding);
        }
        if (data.tint != null) world.getMapper(TintComponent.class).create(entityId).rgba = data.tint.rgba;
        if (data.animation != null) {
            AnimationComponent animation = world.getMapper(AnimationComponent.class).create(entityId);
            animation.reference = games.pixscape.runtime.animation.AnimationReference.copy(data.animation.reference);
            animation.animationAssetIds.addAll(data.animation.animationAssetIds);
            animation.fps = data.animation.fps;
            animation.playing = data.animation.playing;
            animation.loop = data.animation.loop;
            animation.stateTime = data.animation.stateTime;
            animation.frame = data.animation.frame;
            animation.currentClip = data.animation.currentClip != null ? data.animation.currentClip : "";
            AnimationSystem playback = world.getSystem(AnimationSystem.class);
            if (playback != null && preparedBinding != null && material != null) {
                playback.resolveFrame(entityId, 0f);
            }
        }
        if (data.shaderParams != null) {
            ShaderParamsComponent params = world.getMapper(ShaderParamsComponent.class).create(entityId);
            for (Map.Entry<String, Float> entry : data.shaderParams.floats.entrySet()) {
                params.floats.add(new ShaderFloatParam(entry.getKey(), entry.getValue()));
            }
        }
        if (data.repeat != null) {
            RenderRepeatComponent repeat = world.getMapper(RenderRepeatComponent.class).create(entityId);
            repeat.repeatX = data.repeat.repeatX;
            repeat.repeatY = data.repeat.repeatY;
        }
        if (data.surfaceLighting != null) {
            world.getMapper(SurfaceLightingComponent.class).create(entityId).set(data.surfaceLighting);
        }
        if (data.pointLight != null) {
            PointLightComponent light = world.getMapper(PointLightComponent.class).create(entityId);
            light.r = data.pointLight.r;
            light.g = data.pointLight.g;
            light.b = data.pointLight.b;
            light.intensity = data.pointLight.intensity;
            light.radius = data.pointLight.radius;
            light.height = data.pointLight.height;
            light.shadowQuality = data.pointLight.shadowQuality;
            light.shadowResolution = data.pointLight.shadowResolution;
            light.falloff = data.pointLight.falloff;
            light.enabled = data.pointLight.enabled;
        }
        if (data.coneLight != null) {
            ConeLightComponent light = world.getMapper(ConeLightComponent.class).create(entityId);
            light.r = data.coneLight.r;
            light.g = data.coneLight.g;
            light.b = data.coneLight.b;
            light.intensity = data.coneLight.intensity;
            light.radius = data.coneLight.radius;
            light.coneAngleDeg = data.coneLight.coneAngleDeg;
            light.rotationDeg = data.coneLight.rotationDeg;
            light.inclinationDeg = data.coneLight.inclinationDeg;
            light.softness = data.coneLight.softness;
            light.falloff = data.coneLight.falloff;
            light.enabled = data.coneLight.enabled;
            light.height = data.coneLight.height;
            light.shadowQuality = data.coneLight.shadowQuality;
            light.shadowResolution = data.coneLight.shadowResolution;
        }
        if (data.spatialFootprint != null) {
            SpatialFootprintComponent footprint = world.getMapper(SpatialFootprintComponent.class).create(entityId);
            footprint.set(data.spatialFootprint);
            footprint.localOffsetXPx *= footprintScale;
            footprint.localOffsetYPx *= footprintScale;
            footprint.radiusPx *= footprintScale;
        }
        if (data.spatialRepresentation != null) {
            SpatialRepresentationComponent height = world.getMapper(SpatialRepresentationComponent.class).create(entityId);
            height.rectangles = data.spatialRepresentation.rectangles == null ? null : data.spatialRepresentation.rectangles.copy();
            if (height.rectangles != null && data.animation != null && data.assetRef != null) {
                height.rectangles.bindInitial(data.assetRef.assetId, data.animation.currentClip);
            }
        }
        if (preparedPhysics != null) {
            PhysicsBodyComponent body = world.getMapper(PhysicsBodyComponent.class).create(entityId);
            body.type = preparedPhysics.body.type;
            body.fixedRotation = preparedPhysics.body.fixedRotation;
            body.bullet = preparedPhysics.body.bullet;
            body.allowSleep = preparedPhysics.body.allowSleep;
            body.awake = preparedPhysics.body.awake;
            body.gravityScale = preparedPhysics.body.gravityScale;
            body.linearDamping = preparedPhysics.body.linearDamping;
            body.angularDamping = preparedPhysics.body.angularDamping;
            PhysicsShapesComponent shapes = world.getMapper(PhysicsShapesComponent.class).create(entityId);
            PhysicsCompiledFixturesComponent compiled =
                    world.getMapper(PhysicsCompiledFixturesComponent.class).create(entityId);
            shapes.shapes.ensureCapacity(preparedPhysics.shapes.size);
            compiled.fixtures.ensureCapacity(preparedPhysics.fixtures.size);
            for (int i = 0; i < preparedPhysics.shapes.size; i++) {
                PhysicsShapeData source = preparedPhysics.shapes.get(i);
                PhysicsShapeData copy = source.copy();
                copy.physicsShapeId = shapeIds.allocateNewPhysicsShapeId();
                shapes.shapes.add(copy);
            }
            for (int i = 0; i < preparedPhysics.fixtures.size; i++) {
                CompiledFixtureData copy = preparedPhysics.fixtures.get(i).copy();
                copy.physicsShapeId = shapes.shapes.get(preparedPhysics.fixtureShapeIndices[i]).physicsShapeId;
                compiled.fixtures.add(copy);
            }
            compiled.generation++;
            compiled.valid = true;
        }
    }

    private static void publishBinding(World world, int entityId,
                                       RenderMaterialComponent material,
                                       PreparedAssetBinding prepared) {
        TextureRegionComponent region = world.getMapper(TextureRegionComponent.class).create(entityId);
        if (prepared == null || prepared.binding == null) {
            region.valid = false;
            material.textureHandle = 0;
            return;
        }
        AtlasRegionMetadata metadata = prepared.binding.metadata();
        region.u1 = metadata.u1();
        region.v1 = metadata.v1();
        region.u2 = metadata.u2();
        region.v2 = metadata.v2();
        region.pixW = metadata.pixelWidth();
        region.pixH = metadata.pixelHeight();
        region.valid = true;
        material.textureHandle = metadata.textureHandle();
    }

    private static PropertySet remapProperties(PropertySet source, IntIntMap sourceToStable) {
        return source.remapObjectReferences(sourceId -> {
            if (sourceId == -1) {
                return -1;
            }
            if (!sourceToStable.containsKey(sourceId)) {
                throw new IllegalArgumentException("Unresolved Game Object property reference " + sourceId);
            }
            return sourceToStable.get(sourceId, -1);
        });
    }

    private static void rollback(World world, IntArray created) {
        Box2dSyncSystem physics = world.getSystem(Box2dSyncSystem.class);
        if (physics != null) physics.discardPreparedSpawn(toBag(created));
        GameObjectHierarchySystem hierarchy = world.getSystem(GameObjectHierarchySystem.class);
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        for (int i = created.size - 1; i >= 0; i--) {
            int entityId = created.get(i);
            if (hierarchy != null) hierarchy.discardPreparedSpawn(entityId);
            if (dirty != null) dirty.clearEntity(entityId);
            IdentityRegistry.unindexEntityImmediately(world, entityId);
            if (world.getEntityManager().isActive(entityId)) world.delete(entityId);
        }
    }

    private static void markCreatedDirty(World world, IntArray created) {
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        if (dirty == null) return;
        for (int i = 0; i < created.size; i++) {
            dirty.mark(created.get(i), DirtyBits.GEOMETRY | DirtyBits.MATERIAL
                    | DirtyBits.COLOR | DirtyBits.ORDER | DirtyBits.LAYER);
            if (world.getMapper(PhysicsBodyComponent.class).has(created.get(i))) {
                dirty.physics(created.get(i), games.pixscape.runtime.render.PhysicsDirtyBits.ALL);
            }
            if (world.getMapper(PhysicsJointComponent.class).has(created.get(i))) {
                dirty.joint(created.get(i), JointDirtyBits.ALL);
            }
        }
    }

    private static IntBag toBag(IntArray values) {
        IntBag bag = new IntBag(values.size);
        for (int i = 0; i < values.size; i++) bag.add(values.get(i));
        return bag;
    }

    private static final class PreparedAssetBinding {
        final AtlasAssetBinding binding;

        PreparedAssetBinding(AtlasAssetBinding binding) {
            this.binding = binding;
        }
    }

    private static PhysicsBodyComponent copyBody(GameObjectAsset.PhysicsBodyData source) {
        PhysicsBodyComponent result = new PhysicsBodyComponent();
        result.type = source.type;
        result.fixedRotation = source.fixedRotation;
        result.bullet = source.bullet;
        result.allowSleep = source.allowSleep;
        result.awake = source.awake;
        result.gravityScale = source.gravityScale;
        result.linearDamping = source.linearDamping;
        result.angularDamping = source.angularDamping;
        return result;
    }

    private static final class PreparedPhysics {
        final PhysicsBodyComponent body;
        final Array<PhysicsShapeData> shapes;
        final Array<CompiledFixtureData> fixtures;
        final int[] fixtureShapeIndices;

        PreparedPhysics(PhysicsBodyComponent body,
                        PreparedPhysicsBodyCandidate candidate) {
            this.body = body;
            this.shapes = candidate.takeShapes();
            this.fixtures = candidate.takeCompiledFixtures().takeFixtures();
            fixtureShapeIndices = new int[fixtures.size];
            IntIntMap shapeIndices = new IntIntMap(shapes.size);
            for (int i = 0; i < shapes.size; i++) {
                shapeIndices.put(shapes.get(i).physicsShapeId, i);
            }
            for (int i = 0; i < fixtures.size; i++) {
                int index = shapeIndices.get(fixtures.get(i).physicsShapeId, -1);
                if (index < 0) {
                    throw new IllegalArgumentException("Prepared fixture has no source shape.");
                }
                fixtureShapeIndices[i] = index;
            }
        }
    }

    /** Immutable captured-name lookup, shared by instances without retaining asset/atlas resources. */
    public static final class PreparedMemberNames {
        private final ObjectIntMap<String> indices;
        private final int memberCount;

        private PreparedMemberNames(Array<GameObjectAsset.GameObjectEntityData> ordered, int rootId) {
            memberCount = ordered.size - 1;
            indices = new ObjectIntMap<String>(memberCount);
            int index = 0;
            for (int i = 0; i < ordered.size; i++) {
                GameObjectAsset.GameObjectEntityData entity = ordered.get(i);
                if (entity.sourceEntityId == rootId) {
                    continue;
                }
                String name = entity.identity == null ? null : entity.identity.name;
                if (name != null && !name.isEmpty()) {
                    indices.put(name, indices.containsKey(name) ? -1 : index);
                }
                index++;
            }
        }

        /** Returns a captured member index, -1 for ambiguity, or -2 for absence. */
        public int find(String name) {
            return name == null ? -2 : indices.get(name, -2);
        }

        public int memberCount() {
            return memberCount;
        }
    }

    /**
     * INTERNAL opaque scene-owned model. Never holds World entities or native physics instances.
     * Borrows prepared atlas bindings; callers must not retain it beyond its scene resource lifetime.
     */
    public static final class PreparedGameObject {
        private final Object preparationIdentity = new Object();
        private final PreparedMemberNames memberNames;
        private final PreparedMemberPlacements placements;
        private final GameObjectAsset asset;
        private final String sourceAssetId;
        private final Array<GameObjectAsset.GameObjectEntityData> ordered;
        private final IntMap<PreparedAssetBinding> bindings;
        private final IntMap<PreparedPhysics> physics;
        private final boolean hasPhysics;
        private final boolean requiresNativePhysics;
        private final boolean hasFootprints;

        /** Prepared once across all nodes, including owners of inherited visual footprints. */
        public boolean hasFootprints() {
            return hasFootprints;
        }

        /** Lightweight invalidation identity; does not retain atlas bindings or parsed asset data. */
        public Object preparationIdentity() {
            return preparationIdentity;
        }

        public PreparedMemberNames memberNames() {
            return memberNames;
        }

        public boolean hasAnimation(int memberIndex, int animationId) {
            return placements.hasAnimation(memberIndex, animationId);
        }

        public void copyPlacement(int memberIndex, float size, MemberPlacement out) {
            requireSize(size);
            placements.copy(memberIndex, size, out);
        }

        private void requireSize(float size) {
            if (!Float.isFinite(size) || size <= 0f) {
                throw new IllegalArgumentException("Expected a positive finite root multiplier.");
            }
            if (hasPhysics && size != 1f) {
                throw new IllegalArgumentException("Cannot resize a Game Object with authored Physics.");
            }
        }

        public int nodeCount() {
            return ordered.size;
        }

        public int jointCount() {
            return asset.joints.size;
        }

        private PreparedGameObject(GameObjectAsset asset, String sourceAssetId,
                                   Array<GameObjectAsset.GameObjectEntityData> ordered,
                                   IntMap<PreparedAssetBinding> bindings,
                                   IntMap<PreparedPhysics> physics, boolean hasPhysics) {
            this.asset = asset;
            this.memberNames = new PreparedMemberNames(ordered, asset.rootSourceEntityId);
            this.placements = new PreparedMemberPlacements(ordered);
            this.sourceAssetId = sourceAssetId;
            this.ordered = ordered;
            this.bindings = bindings;
            this.physics = physics;
            this.hasPhysics = hasPhysics;
            boolean footprints = false;
            for (int i = 0; i < ordered.size; i++) {
                if (ordered.get(i).spatialFootprint != null) {
                    footprints = true;
                    break;
                }
            }
            this.hasFootprints = footprints;
            boolean nativePhysics = !asset.joints.isEmpty();
            for (int i = 0; i < ordered.size && !nativePhysics; i++) {
                PreparedPhysics body = physics.get(ordered.get(i).sourceEntityId);
                nativePhysics = body != null && body.fixtures.size > 0;
            }
            this.requiresNativePhysics = nativePhysics;
        }
    }
}
