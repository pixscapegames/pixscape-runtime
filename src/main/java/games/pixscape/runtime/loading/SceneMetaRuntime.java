package games.pixscape.runtime.loading;

import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.JsonValue;
import games.pixscape.runtime.hud.HudScreenAssetId;
import games.pixscape.runtime.physics.PhysicsShapeIdState;

/**
 * {@code SUPPORTED_EXPERT} mutable exported-scene metadata schema.
 *
 * <p>Instances exposed by the engine are borrowed. Configure them before scene construction;
 * changing fields does not retroactively reconfigure an active World. The next-id fields are
 * persistence high-water marks and must not be reduced while allocating authored identities.</p>
 */
public class SceneMetaRuntime implements PhysicsShapeIdState {

    public static final int CURRENT_SCENE_SCHEMA_VERSION = 8;

    public int sceneSchemaVersion = CURRENT_SCENE_SCHEMA_VERSION;
    public String name;
    public String file;
    /**
     * Optional logical ID of the Scene's default HUD screen.
     */
    public String defaultHudScreenId;
    public int nextEntityStableId = 1;

    // Last scene document inspected for world construction. Never persisted or used as an ID.
    transient int loadedEntityCount;

    /**
     * Explicit particle files exported in this scene's runtimeAvailability.
     */
    public final Array<String> runtimeParticleEffectPaths = new Array<>();
    /**
     * Explicit Game Object IDs exported in this scene's runtimeAvailability.
     */
    public final Array<String> runtimeGameObjectIds = new Array<>();

    // Physics
    public boolean physicsEnabled = false;
    public float pixelsPerMeter = 100f;
    public float gravityX = 0f;
    public float gravityY = -9.81f;
    public boolean doSleep = true;
    public float physicsParallaxX = Float.NaN;
    public float physicsParallaxY = Float.NaN;
    public int nextPhysicsShapeId = 1;

    // Ambient light
    /**
     * Missing fields in old scene descriptors retain lighting. New authored scenes opt out.
     */
    public boolean lightingEnabled = true;
    public float ambientMulR = 1f;
    public float ambientMulG = 1f;
    public float ambientMulB = 1f;
    /**
     * Scene-wide material choice, applied when preparing a rendering session.
     */
    public boolean useNormalMaps = true;
    /**
     * Whole-scene renderer selection. Legacy is the default.
     */
    public boolean forwardLighting = false;

    public String getName() {
        return name;
    }

    public String getFile() {
        return file;
    }

    public SceneMetaRuntime(SceneMetaRuntime other) {
        copyFrom(other);
    }

    public SceneMetaRuntime() {
    }

    public SceneMetaRuntime(String name, String file) {
        this.name = name;
        this.file = file;
        this.lightingEnabled = false;
    }

    public static SceneMetaRuntime fromJson(JsonValue json, String fallbackName) {
        if (json == null || !json.isObject()) {
            throw new IllegalArgumentException(
                    "Scene '" + fallbackName + "' metadata must be an object.");
        }

        SceneMetaRuntime meta = new SceneMetaRuntime();
        meta.sceneSchemaVersion = requireCurrentSceneSchemaVersion(json, fallbackName);
        meta.name = json.getString("name", fallbackName);
        meta.file = json.getString("file", null);
        meta.defaultHudScreenId = HudScreenAssetId.normalizeOptional(
                json.getString("defaultHudScreenId", null));
        meta.physicsEnabled = json.getBoolean("physicsEnabled", meta.physicsEnabled);
        meta.pixelsPerMeter = json.getFloat("pixelsPerMeter", meta.pixelsPerMeter);
        meta.gravityX = json.getFloat("gravityX", meta.gravityX);
        meta.gravityY = json.getFloat("gravityY", meta.gravityY);
        meta.doSleep = json.getBoolean("doSleep", meta.doSleep);
        meta.physicsParallaxX = json.getFloat("physicsParallaxX", meta.physicsParallaxX);
        meta.physicsParallaxY = json.getFloat("physicsParallaxY", meta.physicsParallaxY);
        meta.nextEntityStableId = requiredPositiveInt(json, "nextEntityStableId", fallbackName);
        meta.nextPhysicsShapeId = requiredPositiveInt(
                json, "nextPhysicsShapeId", fallbackName);
        meta.ambientMulR = json.getFloat("ambientMulR", meta.ambientMulR);
        meta.ambientMulG = json.getFloat("ambientMulG", meta.ambientMulG);
        meta.ambientMulB = json.getFloat("ambientMulB", meta.ambientMulB);
        meta.useNormalMaps = json.getBoolean("useNormalMaps", true);
        meta.lightingEnabled = json.getBoolean("lightingEnabled", true);
        meta.forwardLighting = json.getBoolean("forwardLighting", false);
        JsonValue availability = json.get("runtimeAvailability");
        JsonValue particles = availability != null && availability.isObject()
                ? availability.get("particles") : null;
        if (particles != null && particles.isArray()) {
            for (JsonValue particle = particles.child; particle != null; particle = particle.next) {
                if (particle.isString()) meta.runtimeParticleEffectPaths.add(particle.asString());
            }
        }
        JsonValue gameObjects = availability != null && availability.isObject()
                ? availability.get("gameObjects") : null;
        if (gameObjects != null && gameObjects.isArray()) {
            for (JsonValue gameObject = gameObjects.child; gameObject != null; gameObject = gameObject.next) {
                if (gameObject.isString()) meta.runtimeGameObjectIds.add(gameObject.asString());
            }
        }
        return meta;
    }

    public static int requireCurrentSceneSchemaVersion(JsonValue json, String sceneName) {
        JsonValue value = json != null ? json.get("sceneSchemaVersion") : null;
        if (value == null || !value.isNumber()) {
            throw new IllegalArgumentException("Scene '" + sceneName
                    + "' requires numeric sceneSchemaVersion "
                    + CURRENT_SCENE_SCHEMA_VERSION + ".");
        }
        int version = value.asInt();
        validateSceneSchemaVersion(version, sceneName);
        return version;
    }

    public static void validateSceneSchemaVersion(int sceneSchemaVersion, String sceneName) {
        if (sceneSchemaVersion != CURRENT_SCENE_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Scene '" + sceneName
                    + "' requires sceneSchemaVersion " + CURRENT_SCENE_SCHEMA_VERSION
                    + ", found " + sceneSchemaVersion + ".");
        }
    }

    private static int requiredPositiveInt(JsonValue json, String field, String sceneName) {
        JsonValue value = json.get(field);
        if (value == null || !value.isNumber() || value.asInt() <= 0) {
            throw new IllegalArgumentException(
                    "Scene '" + sceneName + "' requires a positive " + field + ".");
        }
        return value.asInt();
    }

    /**
     * Copies only the "runtime settings" fields (not identity).
     */
    public void copyFrom(SceneMetaRuntime other) {
        if (other == null) return;
        this.sceneSchemaVersion = other.sceneSchemaVersion;
        this.name = other.name;
        this.file = other.file;
        this.defaultHudScreenId = HudScreenAssetId.normalizeOptional(other.defaultHudScreenId);
        this.nextEntityStableId = other.nextEntityStableId;
        this.runtimeParticleEffectPaths.clear();
        this.runtimeParticleEffectPaths.addAll(other.runtimeParticleEffectPaths);
        this.runtimeGameObjectIds.clear();
        this.runtimeGameObjectIds.addAll(other.runtimeGameObjectIds);
        this.physicsEnabled = other.physicsEnabled;
        this.pixelsPerMeter = other.pixelsPerMeter;
        this.gravityX = other.gravityX;
        this.gravityY = other.gravityY;
        this.doSleep = other.doSleep;
        this.physicsParallaxX = other.physicsParallaxX;
        this.physicsParallaxY = other.physicsParallaxY;
        this.nextPhysicsShapeId = other.nextPhysicsShapeId;
        this.ambientMulR = other.ambientMulR;
        this.ambientMulG = other.ambientMulG;
        this.ambientMulB = other.ambientMulB;
        this.useNormalMaps = other.useNormalMaps;
        this.lightingEnabled = other.lightingEnabled;
        this.forwardLighting = other.forwardLighting;
    }

    @Override
    public int getNextPhysicsShapeId() {
        return nextPhysicsShapeId;
    }

    @Override
    public void setNextPhysicsShapeId(int nextPhysicsShapeId) {
        this.nextPhysicsShapeId = nextPhysicsShapeId;
    }
}
