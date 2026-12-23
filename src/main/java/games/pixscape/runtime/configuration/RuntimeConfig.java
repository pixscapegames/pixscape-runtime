package games.pixscape.runtime.configuration;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.ObjectMap;
import games.pixscape.runtime.helper.RuntimeFs;
import games.pixscape.runtime.hud.HudScreenAssetId;
import games.pixscape.runtime.loading.SceneMetaRuntime;

/**
 * {@code SUPPORTED_EXPERT} mutable schema for an exported {@code project.json}.
 *
 * <p>The Runtime owns the instance returned by the engine. Treat it as configuration input:
 * populate or modify it before loading/rebuilding a scene, not while a World is processing.
 * It contains no Studio-only fields.</p>
 */
public final class RuntimeConfig {

    private static boolean isBlank(String s) {
        if (s == null || s.length() == 0) return true;

        for (int i = 0; i < s.length(); i++) {
            if (!Character.isWhitespace(s.charAt(i))) {
                return false;
            }
        }

        return true;
    }

    public static final String DEFAULT_VERSION = "1";

    /**
     * Technical identity of exported project.
     */
    public String projectFileName = "";

    public String version = DEFAULT_VERSION;

    /**
     * Optional: can be inferred from FileHandle on engine side.
     */
    public String runtimeRootDir;

    public String scenesDir = RuntimeFs.DIR_SCENES;
    public String atlasesDir = RuntimeFs.DIR_ATLASES;
    public String effectsDir = RuntimeFs.DIR_EFFECTS;
    public String animationsDir = RuntimeFs.DIR_ANIMATIONS;
    public String shadersDir = RuntimeFs.DIR_SHADERS;
    public String audioDir = RuntimeFs.DIR_AUDIO;
    public String gameObjectsDir = RuntimeFs.DIR_GAME_OBJECTS;

    // --- Runtime scenes ---
    public final ObjectMap<String, SceneMetaRuntime> scenes = new ObjectMap<>();
    public String currentSceneName;

    // --- Project options (runtime) ---
    public int glSamples = 0;
    public AtlasFilter sceneAtlasMinFilter = AtlasFilter.Linear;
    public AtlasFilter sceneAtlasMagFilter = AtlasFilter.Linear;
    public AtlasFilter hudAtlasMinFilter = AtlasFilter.Linear;
    public AtlasFilter hudAtlasMagFilter = AtlasFilter.Linear;

    public AtlasFilter.Pair sceneFilters() {
        return AtlasFilter.Pair.of(sceneAtlasMinFilter, sceneAtlasMagFilter);
    }

    public AtlasFilter.Pair hudFilters() {
        return AtlasFilter.Pair.of(hudAtlasMinFilter, hudAtlasMagFilter);
    }

    // ---------------------------------------------------------------------
    // Scenes
    // ---------------------------------------------------------------------

    public SceneMetaRuntime getCurrentSceneMeta() {
        if (currentSceneName == null) return null;
        return scenes.get(currentSceneName);
    }

    public SceneMetaRuntime getSceneMeta(String name) {
        return scenes.get(name);
    }

    public Array<String> getSceneNamesSorted() {
        Array<String> names = new Array<>();
        for (ObjectMap.Entries<String, SceneMetaRuntime> it = scenes.entries(); it.hasNext(); ) {
            ObjectMap.Entry<String, SceneMetaRuntime> e = it.next();
            names.add(e.key);
        }
        names.sort(String::compareTo);
        return names;
    }

    /**
     * scene1.json -> scene1
     */
    public static String sceneDirName(SceneMetaRuntime meta) {
        return RuntimeFs.sceneDirName(meta);
    }

    public String getSceneDirName(String sceneName) {
        return sceneDirName(getSceneMeta(sceneName));
    }

    public String findSceneNameByFile(String file) {
        if (file == null || isBlank(file)) return null;

        String expected = RuntimeFs.filenameOnly(file);
        for (ObjectMap.Entries<String, SceneMetaRuntime> it = scenes.entries(); it.hasNext(); ) {
            ObjectMap.Entry<String, SceneMetaRuntime> e = it.next();
            SceneMetaRuntime meta = e.value;
            if (meta == null) continue;
            if (expected.equals(RuntimeFs.filenameOnly(meta.file))) {
                return e.key;
            }
        }
        return null;
    }

    public String firstSceneNameSorted() {
        Array<String> names = getSceneNamesSorted();
        return names.size > 0 ? names.first() : null;
    }

    // ---------------------------------------------------------------------
    // Defaults + validation
    // ---------------------------------------------------------------------

    public void applyDefaultsAndValidate(String pathForErrors) {
        AtlasFilter.validate(sceneAtlasMinFilter, "sceneAtlasMinFilter");
        AtlasFilter.validate(sceneAtlasMagFilter, "sceneAtlasMagFilter");
        AtlasFilter.validate(hudAtlasMinFilter, "hudAtlasMinFilter");
        AtlasFilter.validate(hudAtlasMagFilter, "hudAtlasMagFilter");
        if (version == null || isBlank(version)) {
            version = DEFAULT_VERSION;
        }

        if (projectFileName == null || isBlank(projectFileName)) {
            throw new RuntimeException("Missing projectFileName in: " + pathForErrors);
        }

        scenesDir = nonBlankOrDefault(scenesDir, RuntimeFs.DIR_SCENES);
        atlasesDir = nonBlankOrDefault(atlasesDir, RuntimeFs.DIR_ATLASES);
        effectsDir = nonBlankOrDefault(effectsDir, RuntimeFs.DIR_EFFECTS);
        animationsDir = nonBlankOrDefault(animationsDir, RuntimeFs.DIR_ANIMATIONS);
        shadersDir = nonBlankOrDefault(shadersDir, RuntimeFs.DIR_SHADERS);
        audioDir = nonBlankOrDefault(audioDir, RuntimeFs.DIR_AUDIO);
        gameObjectsDir = nonBlankOrDefault(gameObjectsDir, RuntimeFs.DIR_GAME_OBJECTS);

        if (!DEFAULT_VERSION.equals(version)) {
            throw new RuntimeException("Unsupported project version '" + version + "' in: " + pathForErrors);
        }

        if (glSamples != 0 && glSamples != 2 && glSamples != 4 && glSamples != 8) {
            glSamples = 0;
        }

        // Clean scenes, normalize files, and apply defaults.
        for (ObjectMap.Entries<String, SceneMetaRuntime> it = scenes.entries(); it.hasNext(); ) {
            ObjectMap.Entry<String, SceneMetaRuntime> e = it.next();
            String key = e.key;
            SceneMetaRuntime meta = e.value;

            if (meta == null) {
                throw new RuntimeException("Scene '" + key + "' is null in: " + pathForErrors);
            }
            SceneMetaRuntime.validateSceneSchemaVersion(meta.sceneSchemaVersion, key);

            if (meta.name == null || isBlank(meta.name)) {
                meta.name = key;
            }

            if (meta.file == null || isBlank(meta.file)) {
                throw new RuntimeException("Scene '" + key + "' has no file in: " + pathForErrors);
            }

            meta.file = RuntimeFs.filenameOnly(meta.file);
            meta.defaultHudScreenId =
                    HudScreenAssetId.normalizeOptional(meta.defaultHudScreenId);

            if (meta.file == null || isBlank(meta.file)) {
                throw new RuntimeException("Scene '" + key + "' has invalid file in: " + pathForErrors);
            }

            if (meta.pixelsPerMeter <= 0f) {
                meta.pixelsPerMeter = 100f;
            }
        }

        if (scenes.size == 0) {
            currentSceneName = null;
        } else {
            // Default current scene choice:
            // 1) valid currentSceneName
            // 2) scene whose file == scene1.json
            // 3) first sorted
            if (currentSceneName == null || !scenes.containsKey(currentSceneName)) {
                String byFile = findSceneNameByFile(RuntimeFs.FILE_DEFAULT_SCENE);
                currentSceneName = (byFile != null) ? byFile : firstSceneNameSorted();
            }

            if (currentSceneName == null || !scenes.containsKey(currentSceneName)) {
                throw new RuntimeException("Cannot resolve currentSceneName in: " + pathForErrors);
            }
        }
    }

    private static String nonBlankOrDefault(String value, String defaultValue) {
        return (value == null || isBlank(value)) ? defaultValue : value;
    }

    // ---------------------------------------------------------------------
    // Path helpers
    // ---------------------------------------------------------------------

    public FileHandle scenesRoot(FileHandle runtimeProjectDir) {
        return childOrNull(runtimeProjectDir, scenesDir);
    }

    public FileHandle atlasesRoot(FileHandle runtimeProjectDir) {
        return childOrNull(runtimeProjectDir, atlasesDir);
    }

    public FileHandle effectsRoot(FileHandle runtimeProjectDir) {
        return childOrNull(runtimeProjectDir, effectsDir);
    }

    public FileHandle shadersRoot(FileHandle runtimeProjectDir) {
        return childOrNull(runtimeProjectDir, shadersDir);
    }

    public FileHandle animationsRoot(FileHandle runtimeProjectDir) {
        return childOrNull(runtimeProjectDir, animationsDir);
    }

    public FileHandle audioRoot(FileHandle runtimeProjectDir) {
        return childOrNull(runtimeProjectDir, audioDir);
    }

    public FileHandle gameObjectsRoot(FileHandle runtimeProjectDir) {
        return childOrNull(runtimeProjectDir, gameObjectsDir);
    }

    private static FileHandle childOrNull(FileHandle root, String child) {
        return root != null ? root.child(child) : null;
    }
}
