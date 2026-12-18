package games.pixscape.runtime.gameobject;

import games.pixscape.runtime.animation.AnimationReference;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntArray;
import games.pixscape.runtime.physics.PhysicsGeometryData;
import games.pixscape.runtime.property.PropertySet;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Authored, hierarchical data stored in one {@value #EXTENSION} asset.
 * The top-level root is at (0, 0); its scene position and global Layer/z order
 * belong to each placed instance. Member transforms and z-indices are local.
 * Ordered JSON arrays use libGDX Array: GWT reflection does not reliably report
 * java.util.List as assignable to Collection in Json.readValue.
 */
public final class GameObjectAsset {
    public static final String EXTENSION = ".gameobject";
    public static final int SCHEMA_VERSION = 7;

    public int schemaVersion = SCHEMA_VERSION;
    public int rootSourceEntityId = -1;
    public Array<GameObjectEntityData> entities = new Array<>();
    /**
     * Standalone internal Physics joints expressed only through asset-local identities.
     */
    public Array<GameObjectJointData> joints = new Array<>();

    /**
     * One authored entity. IDs and parent references are local to this asset.
     */
    public static final class GameObjectEntityData {
        public int sourceEntityId;
        public int parentSourceEntityId = -1;
        public TransformData transform;
        public EntityIndexData entityIndex;
        public MetaData meta;
        public IdentityData identity;
        public TagsData tags;
        public PropertySet customProperties;
        public VisibilityData visibility;
        public BoundsFlagsData boundsFlags;
        public DimensionsData dimensions;
        /** Ordered local XY pairs; null means the corresponding authored component is absent. */
        public float[] polygonVertices;
        public float[] polylineVertices;
        public QuadDeformData quadDeform;
        public RenderMaterialData renderMaterial;
        public AssetRefData assetRef;
        public TintData tint;
        public AnimationData animation;
        public ShaderParamsData shaderParams;
        public RepeatData repeat;
        public PointLightData pointLight;
        public games.pixscape.runtime.component.SurfaceLightingComponent surfaceLighting;
        public ConeLightData coneLight;
        /**
         * Optional normalized image-zone and shadow-pivot settings, independent of footprint ownership.
         */
        public SpatialRepresentationData spatialRepresentation;
        public games.pixscape.runtime.component.spatial.SpatialFootprintComponent spatialFootprint;
        /**
         * Authored Body definition; runtime Box2D state is intentionally absent.
         */
        public PhysicsBodyData physicsBody;
        /**
         * Ordered asset-local shapes; their IDs are never Scene physicsShapeIds.
         */
        public Array<PhysicsShapeData> physicsShapes = new Array<>();
        /**
         * Present for the top-level root and nested Game Object roots.
         */
        public GameObjectData gameObject;
    }

    public static final class TransformData {
        public float x, y, rotationRad, scaleX, scaleY, originX, originY;
    }

    /**
     * zIndex is local to the immediate parent; the top-level root must have zero. Effective/global Layer is derived scene state.
     */
    public static final class EntityIndexData {
        public int zIndex;
    }

    public static final class MetaData {
        public String kind;
    }

    public static final class IdentityData {
        public String name;
    }

    public static final class TagsData {
        public Array<String> values = new Array<>();
    }

    public static final class VisibilityData {
        public boolean visible;
    }

    public static final class BoundsFlagsData {
        public boolean hasAabb, hasObb;
    }

    public static final class DimensionsData {
        public float width, height;
    }

    public static final class QuadDeformData {
        public float blX, blY, brX, brY, trX, trY, tlX, tlY;
    }

    public static final class RenderMaterialData {
        public int shaderIdx, blendModeId;
    }

    public static final class AssetRefData {
        public int assetId;
        public String atlasTag;
    }

    public static final class TintData {
        public int rgba;
    }

    public static final class AnimationData {
        public AnimationReference reference;
        public IntArray animationAssetIds = new IntArray();
        public float fps;
        public boolean playing, loop;
        public double stateTime;
        public int frame;
        public String currentClip;
    }

    public static final class ShaderParamsData {
        public Map<String, Float> floats = new LinkedHashMap<>();
    }

    public static final class RepeatData {
        public boolean repeatX, repeatY;
    }

    public static final class PointLightData {
        public float height = 128f;
        public int shadowQuality = 1, shadowResolution = 512;
        public float r, g, b, intensity, radius, falloff;
        public boolean enabled;
    }

    public static final class ConeLightData {
        public float height = 128f;
        public float inclinationDeg;
        public int shadowQuality = 1, shadowResolution = 512;
        public float r, g, b, intensity, radius, coneAngleDeg, rotationDeg, softness, falloff;
        public boolean enabled;
    }

    public static final class SpatialRepresentationData {
        public games.pixscape.runtime.spatial.ActorSpatialRectangles rectangles;
    }

    public static final class PhysicsBodyData {
        public int type;
        public boolean fixedRotation, bullet, allowSleep = true, awake = true;
        public float gravityScale = 1f, linearDamping, angularDamping;
    }

    public static final class PhysicsShapeData {
        public int localShapeId;
        public PhysicsGeometryData geometry;
        public float density = 1f, friction = .2f, restitution;
        public boolean sensor;
        public short categoryBits = 0x0001, maskBits = (short) 0xFFFF, groupIndex;
        public boolean enabled = true;
        /**
         * Self-contained circular Spatial footprint marker; no Scene Spatial block is referenced.
         */
    }

    /**
     * One standalone Scene joint definition owned by this asset, not by its transform hierarchy.
     */
    public static final class GameObjectJointData {
        public int jointLocalId;
        public int type;
        public int bodyALocalEntityId;
        public int bodyBLocalEntityId;
        public boolean collideConnected;
        public float anchorAx, anchorAy, anchorBx, anchorBy;
        public DistanceJointData distance;
        public RevoluteJointData revolute;
        public PrismaticJointData prismatic;
        public PulleyJointData pulley;
        public GearJointData gear;
        public WheelJointData wheel;
        public WeldJointData weld;
        public FrictionJointData friction;
        public MotorJointData motor;
    }

    public static final class DistanceJointData {
        public float lengthM, frequencyHz, dampingRatio;
    }

    public static final class RevoluteJointData {
        public boolean enableLimit, enableMotor;
        public float lowerAngleRad, upperAngleRad, motorSpeedRad, maxMotorTorque;
    }

    public static final class PrismaticJointData {
        public float axisX, axisY, lowerTranslationM, upperTranslationM, motorSpeedMps, maxMotorForce;
        public boolean enableLimit, enableMotor;
    }

    /**
     * Ground anchors are root-asset-local meters, never retained Scene world coordinates.
     */
    public static final class PulleyJointData {
        public float groundAnchorALocalX, groundAnchorALocalY;
        public float groundAnchorBLocalX, groundAnchorBLocalY;
        public float lengthAM, lengthBM, ratio;
    }

    public static final class GearJointData {
        public int jointALocalId, jointBLocalId;
        public float ratio;
    }

    public static final class WheelJointData {
        public float frequencyHz, dampingRatio, motorSpeedRad, maxMotorTorque, axisX, axisY;
        public boolean enableMotor;
    }

    public static final class WeldJointData {
        public float referenceAngleRad, frequencyHz, dampingRatio;
    }

    public static final class FrictionJointData {
        public float maxForce, maxTorque;
    }

    public static final class MotorJointData {
        public float linearOffsetX, linearOffsetY, angularOffsetRad, maxForce, maxTorque, correctionFactor;
    }

    /**
     * Marker only: scene-specific sourceAssetId is intentionally absent.
     */
    public static final class GameObjectData {
    }
}
