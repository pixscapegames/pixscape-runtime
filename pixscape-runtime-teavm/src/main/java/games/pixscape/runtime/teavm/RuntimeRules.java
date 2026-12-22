package games.pixscape.runtime.teavm;

import org.teavm.extension.spi.reflection.SimpleReflectionPolicy;

/** Exact constructor, serialized model and injection grants for the standard World. */
public final class RuntimeRules extends SimpleReflectionPolicy {
    @Override
    protected void setup() {
        // JSON needs reflective field access on these exact model classes.
        model("com.artemis.components.SerializationTag");
        model("com.artemis.io.SaveFileFormat");
        model("com.artemis.io.SaveFileFormat$Metadata");
        model("com.badlogic.gdx.graphics.Color");
        model("com.badlogic.gdx.scenes.scene2d.ui.Label$LabelStyle");
        model("games.pixscape.runtime.component.AssetRefComponent");
        model("games.pixscape.runtime.component.DimensionsComponent");
        model("games.pixscape.runtime.component.EntityIndexComponent");
        model("games.pixscape.runtime.component.LayerComponent");
        model("games.pixscape.runtime.component.PixscapeIdentityComponent");
        model("games.pixscape.runtime.component.RenderMaterialComponent");
        model("games.pixscape.runtime.component.SurfaceLightingComponent");
        model("games.pixscape.runtime.component.TextureRegionComponent");
        model("games.pixscape.runtime.component.TransformComponent");
        model("games.pixscape.runtime.component.VisibilityComponent");
        model("games.pixscape.runtime.component.light.PointLightComponent");
        model("games.pixscape.runtime.hud.HudScreenAsset");
        model("games.pixscape.runtime.hud.document.HudActorProperties");
        model("games.pixscape.runtime.hud.document.HudCellConstraints");
        model("games.pixscape.runtime.hud.document.HudChild");
        model("games.pixscape.runtime.hud.document.HudDocumentV1");
        model("games.pixscape.runtime.hud.document.HudFreePlacement");
        model("games.pixscape.runtime.hud.document.HudLabelData");
        model("games.pixscape.runtime.hud.document.HudNode");
        model("games.pixscape.runtime.hud.document.HudTableCell");
        model("games.pixscape.runtime.hud.document.HudTableLayout");
        model("games.pixscape.runtime.hud.document.HudTableRow");
        model("games.pixscape.runtime.hud.document.HudTextraLabelData");

        // Standard scene, tileset, HUD and prefab data read by libGDX Json.
        model("com.badlogic.gdx.utils.ByteArray");
        model("com.badlogic.gdx.utils.IntArray");
        model("com.badlogic.gdx.utils.IntMap");
        model("com.badlogic.gdx.utils.ObjectMap");
        model("games.pixscape.runtime.animation.AnimationReference");
        model("games.pixscape.runtime.component.AnimationComponent");
        model("games.pixscape.runtime.component.GameObjectComponent");
        model("games.pixscape.runtime.component.GameObjectMemberComponent");
        model("games.pixscape.runtime.component.LayerNameComponent");
        model("games.pixscape.runtime.component.ParticleEmitterComponent");
        model("games.pixscape.runtime.component.ShaderFloatParam");
        model("games.pixscape.runtime.component.ShaderParamsComponent");
        model("games.pixscape.runtime.component.TiledLayerComponent");
        model("games.pixscape.runtime.component.TiledMapComponent");
        model("games.pixscape.runtime.component.TiledMapLayerComponent");
        model("games.pixscape.runtime.component.spatial.SpatialFootprintComponent");
        model("games.pixscape.runtime.component.spatial.SpatialRepresentationComponent");
        model("games.pixscape.runtime.gameobject.GameObjectAsset");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$AnimationData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$AssetRefData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$BoundsFlagsData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$DimensionsData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$EntityIndexData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$GameObjectData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$GameObjectEntityData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$IdentityData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$MetaData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$RenderMaterialData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$SpatialRepresentationData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$TintData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$TransformData");
        model("games.pixscape.runtime.gameobject.GameObjectAsset$VisibilityData");
        model("games.pixscape.runtime.hud.document.HudImageData");
        model("games.pixscape.runtime.hud.document.HudProgressBarData");
        model("games.pixscape.runtime.property.PropertySet");
        model("games.pixscape.runtime.spatial.ActorSpatialRectangleData");
        model("games.pixscape.runtime.spatial.ActorSpatialRectangles");
        model("games.pixscape.runtime.tiled.profile.TileDefinitionData");

        // Types used by generic mappers or instantiated by a custom serializer.
        constructible("com.badlogic.gdx.graphics.g2d.BitmapFont");
        constructible("games.pixscape.runtime.component.AABBComponent");
        constructible("games.pixscape.runtime.component.CustomPropertiesComponent");
        constructible("games.pixscape.runtime.component.LayerParallaxComponent");
        constructible("games.pixscape.runtime.component.OrientedBoundsComponent");
        constructible("games.pixscape.runtime.component.ParticleOverridesComponent");
        constructible("games.pixscape.runtime.component.PixscapeTagComponent");
        constructible("games.pixscape.runtime.component.PolygonComponent");
        constructible("games.pixscape.runtime.component.PolylineComponent");
        constructible("games.pixscape.runtime.component.QuadDeformComponent");
        constructible("games.pixscape.runtime.component.RenderRepeatComponent");
        constructible("games.pixscape.runtime.component.TiledAnimationComponent");
        constructible("games.pixscape.runtime.component.TintComponent");
        constructible("games.pixscape.runtime.component.VisualFlipComponent");
        constructible("games.pixscape.runtime.component.light.ConeLightComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsBodyComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsCompiledFixturesComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsDistanceJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsFrictionJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsGearJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsMotorJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsPrismaticJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsPulleyJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsRevoluteJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsRuntimeBodyComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsRuntimeJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsShapesComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsWeldJointComponent");
        constructible("games.pixscape.runtime.component.physics.PhysicsWheelJointComponent");
        constructible("games.pixscape.runtime.component.spatial.SpatialBlocksComponent");
        constructible("games.pixscape.runtime.component.spatial.SpatialShapesComponent");
        constructible("java.util.ArrayList");

        // SkipWire fields are set explicitly and must stay out of mapper discovery.
        inject("com.artemis.io.EntitySerializer", "saveTagMapper");
        inject("games.pixscape.runtime.system.AnimationSystem", "mAnim", "mTR", "mMat", "mSrc", "dirty");
        inject("games.pixscape.runtime.system.Box2dSyncSystem", "mT", "mIdentity", "mTiled", "mBodyDef",
                "mCompiled", "mRuntime", "mJointBase", "mJointRt", "mJointDist", "mJointRev", "mJointPrism",
                "mJointWheel", "mFriction", "mMotor", "mWeld", "mPulley", "mGear", "dirty");
        inject("games.pixscape.runtime.system.CullingSystem", "mAABB", "mVis");
        inject("games.pixscape.runtime.system.DirtyFlushSystem", "dirty");
        inject("games.pixscape.runtime.system.DirtyTrackerSystem", "sceneLayers", "contentIndices");
        inject("games.pixscape.runtime.system.GameObjectCompositionSystem", "hierarchy", "entityIndices",
                "identities", "visibility", "bounds", "tiledLayers", "footprints", "bodies");
        inject("games.pixscape.runtime.system.GameObjectHierarchySystem", "transforms", "tileLayers",
                "tiledMembers", "gameObjects", "members", "identities", "physicsBodies", "runtimeBodies", "dirty");
        inject("games.pixscape.runtime.system.GameObjectPhysicsWritebackSystem", "hierarchy", "poseAuthority",
                "box2dSync", "dirty", "transforms", "gameObjects", "runtimeBodies");
        inject("games.pixscape.runtime.system.LayerStateBuildSystem", "mLayer", "mParallax", "mVis");
        inject("games.pixscape.runtime.system.LightingGeometrySystem", "visibility", "surfaces", "points", "cones",
                "dimensions", "assetRefs", "materialParameters", "animations", "actorAnimations", "heights",
                "footprints", "transforms");
        inject("games.pixscape.runtime.system.RenderBuildDrawListSystem", "mTransform", "mBounds", "mMaterial",
                "mTextureRegion", "mVisibility", "mBody", "mShapes", "mSpatialRepresentation", "mGameObject",
                "mGameObjectMember", "mIdentity", "mEntityIndex");
        inject("games.pixscape.runtime.system.RenderParticleSyncSystem", "mEmitter", "mTransform", "mVis",
                "mEntityIndex", "mLayerIndex", "mOverrides");
        inject("games.pixscape.runtime.system.RenderSpriteSyncSystem", "dirty", "mBounds", "mTR", "mMat",
                "mEntityIndex", "mTint", "mRepeat", "mQuad", "mDimensions", "mPointLight", "mConeLight",
                "mTransform", "mShaderParams", "mAnimation", "mVisualFlip");
        inject("games.pixscape.runtime.system.RenderTiledSyncSystem", "mEntityIndex", "mTiled", "mSpatialBlocks",
                "mIdentity");
        inject("games.pixscape.runtime.system.SpatialRenderOrderSystem", "mTransform", "mEntityIndex", "mIdentity",
                "mSpatialRepresentation", "mTiled", "mSpatialBlocks", "mSpatialFootprint");
        inject("games.pixscape.runtime.system.TiledAnimationSystem", "mTiled");
        inject("games.pixscape.runtime.system.TiledEntityAnimationSystem", "mAnimation", "mAssetRef",
                "mTextureRegion", "mMaterial", "dirty");
        inject("games.pixscape.runtime.system.UpdateWorldGeometrySystem", "dirty", "surfaces", "mT", "animations",
                "mD", "mB", "mA", "mQuad", "mPolygon", "mPolyline");
    }

    private void inject(String owner, String... names) {
        selectClass(owner).reflectableFields(field -> {
            for (String name : names) {
                if (named(name).test(field)) {
                    return true;
                }
            }
            return false;
        });
    }

    private void constructible(String type) {
        selectClass(type).foundByName()
                .reflectableMethods(method -> method.isConstructor() && withParameterCount(0).test(method));
    }

    private void model(String type) {
        constructible(type);
        selectClass(type).reflectableFields(field -> INSTANCE.test(field) && !TRANSIENT.test(field)
                && (field.modifiers() & 0x1000) == 0);
    }
}
