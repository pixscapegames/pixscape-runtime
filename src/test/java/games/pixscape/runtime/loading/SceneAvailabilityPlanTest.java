package games.pixscape.runtime.loading;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.assets.AssetDescriptor;
import com.badlogic.gdx.assets.AssetLoaderParameters;
import com.badlogic.gdx.assets.AssetManager;
import com.badlogic.gdx.assets.loaders.FileHandleResolver;
import com.badlogic.gdx.assets.loaders.SynchronousAssetLoader;
import com.badlogic.gdx.assets.loaders.TextureAtlasLoader;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.utils.Array;
import games.pixscape.runtime.configuration.RuntimeConfig;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class SceneAvailabilityPlanTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void browserFetchesPhysicalAtlasAndOnlySelectedScenePagesBeforeReady() throws Exception {
        File root = temp.newFolder("web");
        write(root, "scenes/A.json", "{}");
        write(root, "atlases/A.atlas", "p.png\nsize:1,1\ncolor__a7\nbounds:0,0,1,1\n");
        write(root, "atlases/p.png", "page");
        var manager = manager(root);
        var previous = Gdx.app;
        try (var availability = new FileAvailabilityService(manager, false)) {
            Gdx.app = (Application) java.lang.reflect.Proxy.newProxyInstance(Application.class.getClassLoader(),
                    new Class<?>[]{Application.class}, (proxy, method, args) ->
                            method.getName().equals("getType") ? Application.ApplicationType.WebGL : null);
            var missing = new FileHandle(path(root, "atlases/B.atlas"));
            var loader = new RuntimeSceneAtlasLoader(resolver(root));
            var dependencies = loader.getDependencies(RuntimeSceneAtlasLoader.key(missing.path()), missing, null);
            assertEquals(missing.path(), dependencies.first().fileName);
            var plan = new SceneAvailabilityPlan(availability, config(), new FileHandle(root), "A");
            while (!plan.update()) {
                assertFalse(plan.isComplete());
            }
            String page = path(root, "atlases/p.png");
            assertTrue(availability.isFileAvailable(page));
            assertFalse(manager.contains(missing.path()));
            assertEquals(1, plan.progress(), 0);
            plan.release();
            assertFalse(manager.contains(page));
        } finally {
            Gdx.app = previous;
            manager.dispose();
        }
    }

    @Test
    public void disabledNormalsAreNeverAcquiredAndReactivationLoadsThem() throws Exception {
        File root = temp.newFolder("normal-option");
        write(root, "scenes/A.json", "{}");
        write(root, "atlases/A.atlas", "p.png\nsize:1,1\ncolor__a7\nbounds:0,0,1,1\n");
        write(root, "atlases/A.normals.atlas", "");
        RuntimeConfig config = config();
        config.getSceneMeta("A").lightingEnabled = true;
        var profiles = games.pixscape.runtime.tiled.profile.RuntimeTilesetProfiles.empty();
        var profile = new games.pixscape.runtime.tiled.profile.RuntimeTilesetProfile();
        profile.tilesetId = 1;
        profile.tileAssetIds = new int[]{7};
        profile.normalMapSources.put(7, "normals/7.png");
        profiles.add(profile);
        RecordingAssetManager manager = manager(root);
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        try {
            for (boolean enabled : new boolean[]{false, true, false}) {
                config.getSceneMeta("A").useNormalMaps = enabled;
                int before = manager.loadCounts.getOrDefault(RuntimeSceneAtlasLoader.key(path(root, "atlases/A.normals.atlas")), 0);
                SceneAvailabilityPlan plan = new SceneAvailabilityPlan(availability, config, new FileHandle(root), "A", profiles);
                while (!plan.update()) {
                }
                assertNotNull(plan.atlas());
                assertEquals(enabled, plan.normalAtlas() != null);
                assertEquals(before + (enabled ? 1 : 0), (int) manager.loadCounts.getOrDefault(RuntimeSceneAtlasLoader.key(path(root, "atlases/A.normals.atlas")), 0));
                plan.release();
                assertFalse(manager.isLoaded(RuntimeSceneAtlasLoader.key(path(root, "atlases/A.normals.atlas"))));
            }
            assertEquals("Authored normal references survive disabled sessions", "normals/7.png", profile.normalMapSources.get(7));
        } finally {
            availability.dispose();
            manager.dispose();
        }
    }

    @Test
    public void normalAtlasIsAcquiredBeforeReadyAndReleasedWithScene() throws Exception {
        File root = temp.newFolder("normal-atlas");
        write(root, "scenes/A.json", "{}");
        write(root, "atlases/A.atlas", "p.png\nsize:1,1\ncolor__a7\nbounds:0,0,1,1\n");
        write(root, "atlases/A.normals.atlas", "");
        RuntimeConfig config = config();
        config.getSceneMeta("A").lightingEnabled = true;
        var profiles = games.pixscape.runtime.tiled.profile.RuntimeTilesetProfiles.empty();
        var profile = new games.pixscape.runtime.tiled.profile.RuntimeTilesetProfile();
        profile.tilesetId = 1;
        profile.tileAssetIds = new int[]{7};
        profile.normalMapSources.put(7, "normals/7.png");
        profiles.add(profile);
        RecordingAssetManager manager = manager(root);
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        SceneAvailabilityPlan plan = new SceneAvailabilityPlan(availability, config, new FileHandle(root), "A", profiles);
        while (!plan.update()) {
        }
        assertEquals(1f, plan.progress(), 0f);
        assertNotSame(plan.atlas(), plan.normalAtlas());
        assertEquals(Integer.valueOf(1), manager.loadCounts.get(RuntimeSceneAtlasLoader.key(path(root, "atlases/A.normals.atlas"))));
        plan.release();
        assertFalse(manager.isLoaded(plan.atlasPath()));
        assertFalse(manager.isLoaded(RuntimeSceneAtlasLoader.key(path(root, "atlases/A.normals.atlas"))));
        availability.dispose();
        manager.dispose();
    }

    @Test
    public void sceneAcquisitionFailureReleasesEarlierHudLeasesAndKeepsOriginalFailure() {
        RuntimeConfig config = config();
        config.getSceneMeta("A").defaultHudScreenId = "a";
        FileLeaseTestManager manager = new FileLeaseTestManager();
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        manager.failAcquisition = "project/scenes/A.json";
        manager.failCleanup = "project/atlases/hud/A/hud.atlas";
        try {
            assertSame(manager.acquisitionFailure, assertThrows(RuntimeException.class,
                    () -> new SceneAvailabilityPlan(availability, config, new FileHandle("project"), "A")));
            assertEquals(2, manager.acquired.size());
            assertEquals(manager.acquired, manager.released);
            assertFalse(manager.released.containsKey(manager.failAcquisition));
            assertEquals(0, manager.getQueuedAssets());
        } finally {
            availability.dispose();
            manager.dispose();
        }
    }

    @Test
    public void declaredInputFailureReleasesHudAndSceneLeases() {
        RuntimeConfig config = config();
        config.getSceneMeta("A").defaultHudScreenId = "a";
        config.getSceneMeta("A").runtimeGameObjectIds.add("../invalid");
        FileLeaseTestManager manager = new FileLeaseTestManager();
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> new SceneAvailabilityPlan(availability, config, new FileHandle("project"), "A"));
            assertEquals(3, manager.acquired.size());
            assertEquals(manager.acquired, manager.released);
            assertEquals(0, manager.getQueuedAssets());
        } finally {
            availability.dispose();
            manager.dispose();
        }
    }

    @Test
    public void successfulPlanConstructionTransfersLeasesToNormalRelease() {
        RuntimeConfig config = config();
        config.getSceneMeta("A").defaultHudScreenId = "a";
        FileLeaseTestManager manager = new FileLeaseTestManager();
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        try {
            SceneAvailabilityPlan plan = new SceneAvailabilityPlan(availability, config, new FileHandle("project"), "A");
            assertEquals(3, manager.acquired.size());
            assertTrue(manager.released.isEmpty());
            plan.release();
            plan.release();
            assertEquals(manager.acquired, manager.released);
            assertEquals(0, manager.getQueuedAssets());
        } finally {
            availability.dispose();
            manager.dispose();
        }
    }

    @Test
    public void sceneHudRootsAreCanonicalZeroOrOne() {
        SceneMetaRuntime meta = new SceneMetaRuntime();
        assertTrue(SceneHudRoots.collect(meta).isEmpty());
        meta.defaultHudScreenId = "  game  ";
        assertEquals(java.util.Collections.singletonList("hud/game"), SceneHudRoots.collect(meta));
        assertEquals("  game  ", meta.defaultHudScreenId);
    }

    @Test
    public void hudFilesDiscoverOnlyRequiredUnionAndEveryScenePageWithoutGl() throws Exception {
        File root = temp.newFolder("hud-union");
        write(root, "scenes/A.json", "{}");
        write(root, "atlases/A.atlas", "");
        write(root, "atlases/hud/A/hud.atlas", hudPage("page-a.png") + "\n" + hudPage("nested/page-b.png"));
        write(root, "atlases/hud/A/page-a.png", "staged-only");
        write(root, "atlases/hud/A/nested/page-b.png", "staged-only");
        writeHud(root, "a", "  ui\\\\a.json  ", "LABEL");
        writeHud(root, "b", "ui/b.json", "LABEL");
        writeHud(root, "same", "ui/a.json", "LABEL");
        writeHud(root, "layout", "ui/unused.json", "GROUP");
        writeHud(root, "region", "ui/unused.json", "IMAGE");
        write(root, "ui/a.json", "{\"BitmapFont\":{\"default\":{\"file\":\"fonts/a.fnt\"}}}");
        write(root, "ui/b.json", "{\"com.badlogic.gdx.graphics.g2d.BitmapFont\":{"
                + "\"default\":{\"file\":\"../fonts/b.fnt\"}}}");
        write(root, "ui/fonts/a.fnt", "descriptor-only");
        write(root, "fonts/b.fnt", "descriptor-only");
        RuntimeConfig config = config();
        RecordingAssetManager manager = manager(root);
        manager.setLoader(TextureAtlas.class, new StubAtlasLoader(manager.getFileHandleResolver(), new TrackingAtlas()));
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        SceneAvailabilityPlan plan = new SceneAvailabilityPlan(availability, config, new FileHandle(root), "A",
                java.util.Arrays.asList("b", "a", "same", "layout", "region", "hud/a"));
        try {
            plan.finishOnNative();
            assertTrue(plan.isComplete());
            assertEquals(1f, plan.progress(), 0f);
            assertNull(plan.hudResources()); // FILES discovery must allocate no environment/textures.
            assertEquals(Integer.valueOf(1), manager.loadCounts.get(path(root, "ui/a.json")));
            assertTrue(manager.loadCounts.containsKey(path(root, "ui/fonts/a.fnt")));
            assertTrue(manager.loadCounts.containsKey(path(root, "fonts/b.fnt")));
            assertTrue(manager.loadCounts.containsKey(path(root, "atlases/hud/A/nested/page-b.png")));
            assertFalse(manager.loadCounts.containsKey(path(root, "ui/unused.json")));
            assertFalse(manager.loadCounts.containsKey(path(root, "ui/legacy.atlas")));
            assertFalse(manager.loadCounts.containsKey(path(root, "ui/page-a.png")));
            assertFalse(manager.loadCounts.containsKey(path(root, "atlases/hud/B/hud.atlas")));
        } finally {
            plan.release();
            plan.release();
            assertEquals(0, manager.getLoadedAssets());
            availability.dispose();
            manager.dispose();
        }
    }

    @Test
    public void rootlessSceneNeverRequestsSceneHudBundle() throws Exception {
        File root = temp.newFolder("hud-no-environment");
        write(root, "scenes/A.json", "{}");
        write(root, "atlases/A.atlas", "");
        RuntimeConfig config = config();
        RecordingAssetManager manager = manager(root);
        manager.setLoader(TextureAtlas.class, new StubAtlasLoader(manager.getFileHandleResolver(), new TrackingAtlas()));
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        SceneAvailabilityPlan plan = new SceneAvailabilityPlan(availability, config, new FileHandle(root), "A");
        try {
            plan.finishOnNative();
            plan.prepareHudResources();
            assertNull(plan.hudResources());
            assertEquals(2, manager.loadCounts.size());
        } finally {
            plan.release();
            availability.dispose();
            manager.dispose();
        }
    }

    @Test
    public void missingSecondSceneHudPageIsReadinessFailureAndReleasesFiles() throws Exception {
        File root = temp.newFolder("missing-hud-page");
        write(root, "scenes/A.json", "{}");
        write(root, "atlases/A.atlas", "");
        write(root, "atlases/hud/A/hud.atlas", hudPage("present.png") + "\n" + hudPage("absent.png"));
        write(root, "atlases/hud/A/present.png", "staged-only");
        writeHud(root, "layout", "", "GROUP");
        RuntimeConfig config = config();
        config.getSceneMeta("A").defaultHudScreenId = "layout";
        RecordingAssetManager manager = manager(root);
        manager.setLoader(TextureAtlas.class, new StubAtlasLoader(manager.getFileHandleResolver(), new TrackingAtlas()));
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        SceneAvailabilityPlan plan = new SceneAvailabilityPlan(availability, config, new FileHandle(root), "A");
        try {
            assertThrows(RuntimeException.class, plan::finishOnNative);
            assertNull(plan.hudResources());
        } finally {
            plan.release();
            plan.release();
            assertEquals(0, manager.getLoadedAssets());
            availability.dispose();
            manager.dispose();
        }
    }

    private static String hudPage(String name) {
        return name + "\nsize: 2048, 2048\nformat: RGBA8888\nfilter: Linear,Linear\nrepeat: none\n";
    }

    private static void writeHud(File root, String id, String skin, String kind) throws Exception {
        write(root, "hud/" + id + ".hudscreen", "{\"schemaVersion\":1,\"documentId\":\"hud/" + id
                + ".json\",\"skinId\":\"" + skin + "\",\"atlasId\":\"ui/legacy.atlas\"}");
        String body = "LABEL".equals(kind) ? ",\"label\":{\"text\":\"title\",\"styleName\":\"default\"}"
                : "IMAGE".equals(kind) ? ",\"image\":{\"source\":\"REGION\",\"resourceName\":\"art\"}" : "";
        write(root, "hud/" + id + ".json", "{\"schemaVersion\":2,\"root\":{\"id\":\"root\",\"kind\":\""
                + kind + "\"" + body + ",\"children\":[]}}");
    }

    @Test
    public void sceneARequestsDeduplicatedAuthoredAndDeclaredParticlesOnly() throws Exception {
        File root = temp.newFolder("project");
        write(root, "scenes/A.json", "{\"first\":{\"effectPath\":\"shared.p\",\"atlasTag\":\"A\"},"
                + "\"second\":{\"effectPath\":\"onlyA\",\"atlasTag\":\"A\"},"
                + "\"duplicate\":{\"effectPath\":\"shared.p\",\"atlasTag\":\"A\"}}");
        write(root, "atlases/A.atlas", "");
        write(root, "effects/shared.p", "shared");
        write(root, "effects/onlyA.p", "only-a");
        write(root, "effects/dynamicButDeclaredA.p", "dynamic-a");
        write(root, "gameobjects/declared.gameobject", "{}");
        write(root, "scenes/B.json", "{}");
        write(root, "atlases/B.atlas", "");
        write(root, "effects/onlyB.p", "only-b");
        write(root, "audio/unrelated.ogg", "audio");
        write(root, "gameobjects/unrelated.gameobject", "{}");

        RuntimeConfig config = config();
        config.getSceneMeta("A").runtimeParticleEffectPaths.add("shared.p");
        config.getSceneMeta("A").runtimeParticleEffectPaths.add("dynamicButDeclaredA.p");
        config.getSceneMeta("A").runtimeGameObjectIds.add("declared");
        config.getSceneMeta("A").runtimeGameObjectIds.add("declared");
        RecordingAssetManager manager = manager(root);
        TrackingAtlas realizedAtlas = new TrackingAtlas();
        manager.setLoader(TextureAtlas.class,
                new StubAtlasLoader(manager.getFileHandleResolver(), realizedAtlas));
        String clientKey = path(root, "atlases/A.atlas");
        manager.load(clientKey, TextureAtlas.class, new TextureAtlasLoader.TextureAtlasParameter());
        manager.finishLoading();
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        SceneAvailabilityPlan plan = new SceneAvailabilityPlan(
                availability, config, new FileHandle(root), "A");
        try {
            while (!plan.update()) {
                // Progressive driver uses the same staged dependency logic as native.
            }

            assertNotNull(plan.atlas());
            assertSame(realizedAtlas, manager.get(clientKey, TextureAtlas.class));
            assertEquals(7, manager.loadCounts.size());
            assertEquals(Integer.valueOf(1), manager.loadCounts.get(path(root, "scenes/A.json")));
            assertEquals(Integer.valueOf(1), manager.loadCounts.get(plan.atlasPath()));
            assertEquals(Integer.valueOf(1), manager.loadCounts.get(path(root, "effects/shared.p")));
            assertEquals(Integer.valueOf(1), manager.loadCounts.get(path(root, "effects/onlyA.p")));
            assertEquals(Integer.valueOf(1), manager.loadCounts.get(path(root, "effects/dynamicButDeclaredA.p")));
            assertEquals(Integer.valueOf(1), manager.loadCounts.get(
                    path(root, "gameobjects/declared.gameobject")));
            assertTrue(availability.isFileAvailable(
                    path(root, "gameobjects/declared.gameobject")));
            assertFalse(manager.loadCounts.containsKey(path(root, "scenes/B.json")));
            assertFalse(manager.loadCounts.containsKey(path(root, "atlases/B.atlas")));
            assertFalse(manager.loadCounts.containsKey(path(root, "effects/onlyB.p")));
            assertFalse(manager.loadCounts.containsKey(path(root, "audio/unrelated.ogg")));
            assertFalse(manager.loadCounts.containsKey(path(root, "gameobjects/unrelated.gameobject")));
            assertEquals(1f, plan.progress(), 0f);
        } finally {
            plan.release();
            assertFalse(realizedAtlas.disposed);
            assertEquals(1, manager.getReferenceCount(clientKey));
            manager.unload(clientKey);
            assertTrue(realizedAtlas.disposed);
            availability.dispose();
            manager.dispose();
        }
    }

    @Test
    public void oldProjectWithoutRuntimeAvailabilityHasEmptyParticleDefaults() {
        com.badlogic.gdx.utils.JsonValue json = new com.badlogic.gdx.utils.JsonReader().parse(
                "{\"sceneSchemaVersion\":8,\"name\":\"A\",\"file\":\"A.json\","
                        + "\"nextEntityStableId\":1,\"nextPhysicsShapeId\":1}");
        SceneMetaRuntime meta = SceneMetaRuntime.fromJson(json, "A");
        assertTrue(meta.runtimeParticleEffectPaths.isEmpty());
        assertTrue(meta.runtimeGameObjectIds.isEmpty());
    }

    @Test
    public void runtimeAvailabilityGameObjectsAreParsedFromExportedSceneMetadata() {
        com.badlogic.gdx.utils.JsonValue json = new com.badlogic.gdx.utils.JsonReader().parse(
                "{\"sceneSchemaVersion\":8,\"name\":\"A\",\"file\":\"A.json\","
                        + "\"nextEntityStableId\":1,\"nextPhysicsShapeId\":1,"
                        + "\"runtimeAvailability\":{\"gameObjects\":[\"enemy\",\"pickup\"]}}"
        );

        SceneMetaRuntime meta = SceneMetaRuntime.fromJson(json, "A");

        assertEquals(2, meta.runtimeGameObjectIds.size);
        assertEquals("enemy", meta.runtimeGameObjectIds.get(0));
        assertEquals("pickup", meta.runtimeGameObjectIds.get(1));
    }

    @Test
    public void textureAtlasLoaderDiscoversPageDependenciesFromAtlasMetadata() throws Exception {
        File root = temp.newFolder("atlas-dependencies");
        FileHandle atlas = new FileHandle(write(root, "atlases/A.atlas",
                "page.png\nsize: 1, 1\nformat: RGBA8888\nfilter: Nearest,Nearest\nrepeat: none\n"));
        final FileHandleResolver resolver = resolver(root);
        TextureAtlasLoader loader = new TextureAtlasLoader(resolver);

        Array<AssetDescriptor> dependencies = loader.getDependencies(
                "atlases/A.atlas", atlas, new TextureAtlasLoader.TextureAtlasParameter());

        assertEquals(1, dependencies.size);
        assertTrue(dependencies.first().fileName.replace('\\', '/').endsWith("/atlases/page.png"));
    }

    @Test
    public void missingRequiredParticleFailureReleasesPartialSceneReferences() throws Exception {
        File root = temp.newFolder("failure-cleanup");
        write(root, "scenes/A.json", "{}");
        write(root, "atlases/A.atlas", "");
        RuntimeConfig config = config();
        config.getSceneMeta("A").runtimeParticleEffectPaths.add("missing.p");
        RecordingAssetManager manager = manager(root);
        TrackingAtlas atlas = new TrackingAtlas();
        manager.setLoader(TextureAtlas.class,
                new StubAtlasLoader(manager.getFileHandleResolver(), atlas));
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        SceneAvailabilityPlan plan = new SceneAvailabilityPlan(
                availability, config, new FileHandle(root), "A");

        assertThrows(RuntimeException.class, () -> {
            while (!plan.update()) {
                // Drive until the required missing file fails.
            }
        });
        plan.release();

        assertFalse(manager.isLoaded(path(root, "scenes/A.json")));
        assertFalse(manager.isLoaded(path(root, "atlases/A.atlas")));
        assertFalse(atlas.disposed);
        assertFalse(manager.isLoaded(plan.atlasPath()));
        availability.dispose();
        manager.dispose();
    }

    @Test
    public void missingDeclaredGameObjectFailsSceneAvailabilityAndReleasesReferences() throws Exception {
        File root = temp.newFolder("missing-gameObject-cleanup");
        write(root, "scenes/A.json", "{}");
        write(root, "atlases/A.atlas", "");
        RuntimeConfig config = config();
        config.getSceneMeta("A").runtimeGameObjectIds.add("missing");
        RecordingAssetManager manager = manager(root);
        TrackingAtlas atlas = new TrackingAtlas();
        manager.setLoader(TextureAtlas.class,
                new StubAtlasLoader(manager.getFileHandleResolver(), atlas));
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        SceneAvailabilityPlan plan = new SceneAvailabilityPlan(
                availability, config, new FileHandle(root), "A");

        assertThrows(RuntimeException.class, () -> {
            while (!plan.update()) {
                // Drive until the required missing gameObject fails.
            }
        });
        plan.release();

        assertFalse(manager.isLoaded(path(root, "scenes/A.json")));
        assertFalse(manager.isLoaded(path(root, "atlases/A.atlas")));
        assertFalse(atlas.disposed);
        assertFalse(manager.isLoaded(plan.atlasPath()));
        availability.dispose();
        manager.dispose();
    }

    @Test
    public void htmlTransportDeferredGameObjectIsRequestedAndAvailableBeforeCompletion()
            throws Exception {
        File root = temp.newFolder("html-deferred-gameObject");
        write(root, "scenes/A.json", "{}");
        write(root, "atlases/A.atlas", "");
        FileHandle gameObject = new FileHandle(
                new File(root, "gameobjects/deferred.gameobject"));
        RuntimeConfig config = config();
        config.getSceneMeta("A").runtimeGameObjectIds.add("deferred");
        DeferredGameObjectAssetManager manager = new DeferredGameObjectAssetManager(
                resolver(root), gameObject);
        TrackingAtlas atlas = new TrackingAtlas();
        manager.setLoader(TextureAtlas.class,
                new StubAtlasLoader(manager.getFileHandleResolver(), atlas));
        FileAvailabilityService availability = new FileAvailabilityService(manager, false);
        SceneAvailabilityPlan plan = new SceneAvailabilityPlan(
                availability, config, new FileHandle(root), "A");

        while (!manager.deferredQueued) {
            assertFalse(plan.update());
        }
        assertFalse(gameObject.exists());
        assertFalse(plan.isComplete());
        assertEquals(Integer.valueOf(1), manager.loadCounts.get(
                path(root, "gameobjects/deferred.gameobject")));

        manager.completeDeferred = true;
        while (!plan.update()) {
            // The deferred transport writes the registered file during AssetManager.update().
        }

        assertTrue(gameObject.exists());
        assertTrue(availability.isFileAvailable(gameObject.path()));
        assertEquals(1f, plan.progress(), 0f);
        plan.release();
        availability.dispose();
        manager.dispose();
    }

    private static RuntimeConfig config() {
        RuntimeConfig config = new RuntimeConfig();
        config.scenes.put("A", meta("A", "A.json"));
        config.scenes.put("B", meta("B", "B.json"));
        config.currentSceneName = "A";
        return config;
    }

    private static SceneMetaRuntime meta(String name, String file) {
        SceneMetaRuntime meta = new SceneMetaRuntime(name, file);
        meta.nextEntityStableId = 1;
        meta.nextPhysicsShapeId = 1;
        return meta;
    }

    private static RecordingAssetManager manager(File root) {
        return new RecordingAssetManager(resolver(root));
    }

    private static FileHandleResolver resolver(final File root) {
        return new FileHandleResolver() {
            @Override
            public FileHandle resolve(String fileName) {
                File path = new File(fileName);
                return new FileHandle(path.isAbsolute() ? path : new File(root, fileName));
            }
        };
    }

    private static File write(File root, String relative, String content) throws Exception {
        File file = new File(root, relative);
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static String path(File root, String relative) {
        return new File(root, relative).getPath().replace('\\', '/');
    }

    private static class RecordingAssetManager extends AssetManager {
        final Map<String, Integer> loadCounts = new LinkedHashMap<>();

        RecordingAssetManager(FileHandleResolver resolver) {
            super(resolver);
        }

        @Override
        public synchronized <T> void load(
                String fileName, Class<T> type, AssetLoaderParameters<T> parameter) {
            String normalized = fileName.replace('\\', '/');
            Integer count = loadCounts.get(normalized);
            loadCounts.put(normalized, count == null ? 1 : count + 1);
            super.load(fileName, type, parameter);
        }
    }

    private static final class DeferredGameObjectAssetManager extends RecordingAssetManager {
        private final FileHandle deferredFile;
        private String deferredPath;
        private Class<?> deferredType;
        private AssetLoaderParameters<?> deferredParameters;
        private boolean deferredQueued;
        private boolean completeDeferred;
        private boolean deferredCompleted;

        DeferredGameObjectAssetManager(FileHandleResolver resolver, FileHandle deferredFile) {
            super(resolver);
            this.deferredFile = deferredFile;
        }

        @Override
        public synchronized <T> void load(
                String fileName, Class<T> type, AssetLoaderParameters<T> parameter) {
            if (fileName.replace('\\', '/').endsWith(
                    "/gameobjects/deferred.gameobject")) {
                String normalized = fileName.replace('\\', '/');
                Integer count = loadCounts.get(normalized);
                loadCounts.put(normalized, count == null ? 1 : count + 1);
                deferredPath = fileName;
                deferredType = type;
                deferredParameters = parameter;
                deferredQueued = true;
                return;
            }
            super.load(fileName, type, parameter);
        }

        @Override
        public synchronized boolean update() {
            boolean standardComplete = super.update();
            if (!deferredQueued || deferredCompleted) return standardComplete;
            if (!completeDeferred) return false;
            deferredFile.parent().mkdirs();
            deferredFile.writeString("{}", false, "UTF-8");
            @SuppressWarnings("unchecked")
            AssetLoaderParameters<Object> parameters =
                    (AssetLoaderParameters<Object>) deferredParameters;
            @SuppressWarnings("unchecked")
            Class<Object> type = (Class<Object>) deferredType;
            parameters.loadedCallback.finishedLoading(this, deferredPath, type);
            deferredCompleted = true;
            return standardComplete;
        }

        @Override
        public synchronized boolean contains(String fileName) {
            return (deferredQueued && fileName.equals(deferredPath)) || super.contains(fileName);
        }

        @Override
        public synchronized boolean contains(String fileName, Class type) {
            if (deferredQueued && fileName.equals(deferredPath)) return deferredType == type;
            return super.contains(fileName, type);
        }

        @Override
        public synchronized Class getAssetType(String fileName) {
            if (deferredQueued && fileName.equals(deferredPath)) return deferredType;
            return super.getAssetType(fileName);
        }

        @Override
        public synchronized void unload(String fileName) {
            if (deferredQueued && fileName.equals(deferredPath)) {
                deferredQueued = false;
                return;
            }
            super.unload(fileName);
        }
    }

    private static final class StubAtlasLoader extends SynchronousAssetLoader<
            TextureAtlas, TextureAtlasLoader.TextureAtlasParameter> {
        private final TextureAtlas atlas;

        StubAtlasLoader(FileHandleResolver resolver, TextureAtlas atlas) {
            super(resolver);
            this.atlas = atlas;
        }

        @Override
        public TextureAtlas load(AssetManager manager, String fileName, FileHandle file,
                                 TextureAtlasLoader.TextureAtlasParameter parameter) {
            return atlas;
        }

        @Override
        public Array<AssetDescriptor> getDependencies(String fileName, FileHandle file,
                                                      TextureAtlasLoader.TextureAtlasParameter parameter) {
            return null;
        }
    }

    private static final class TrackingAtlas extends TextureAtlas {
        boolean disposed;

        @Override
        public void dispose() {
            disposed = true;
            super.dispose();
        }
    }
}
