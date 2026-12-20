package games.pixscape.runtime.engine;

import games.pixscape.runtime.AllocationCounter;
import games.pixscape.runtime.configuration.RuntimeConfig;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SceneAtlasTagTest {
    private volatile String sink;

    private static PixscapeEngine engineWith(RuntimeConfig config) throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        java.lang.reflect.Field field = PixscapeEngine.class.getDeclaredField("cfg");
        field.setAccessible(true);
        field.set(engine, config);
        return engine;
    }

    private static RuntimeConfig project(String file) {
        RuntimeConfig config = new RuntimeConfig();
        config.currentSceneName = "Demo";
        config.scenes.put("Demo", new SceneMetaRuntime("Demo", file));
        return config;
    }

    @Test
    public void repeatedReadsOfStableMetadataAllocateNothing() throws Exception {
        PixscapeEngine engine = engineWith(project("dir/sub/atlas.2.json"));
        AllocationCounter counter = new AllocationCounter();
        read(engine);
        long before = counter.bytes();
        read(engine);
        long allocated = counter.bytes() - before;
        assertEquals("atlas.2", sink);
        assertEquals(0L, allocated);
    }

    private void read(PixscapeEngine engine) {
        for (int i = 0; i < 20000; i++) {
            sink = engine.getCurrentSceneAtlasTag();
        }
    }

    @Test
    public void mutableFilesAndSceneSelectionAreLocalToEachEngine() throws Exception {
        RuntimeConfig config = project("a\\scene.one.json///");
        PixscapeEngine first = engineWith(config);
        PixscapeEngine second = engineWith(project("b/second.json"));
        assertEquals("main", new PixscapeEngine().getCurrentSceneAtlasTag());
        assertEquals("scene.one", first.getCurrentSceneAtlasTag());
        assertEquals("second", second.getCurrentSceneAtlasTag());
        SceneMetaRuntime meta = config.getCurrentSceneMeta();
        meta.file = "a/b\\.hidden";
        assertEquals(".hidden", first.getCurrentSceneAtlasTag());
        meta.file = "  Space .atlas";
        assertEquals("  Space ", first.getCurrentSceneAtlasTag());
        config.scenes.put("Demo", new SceneMetaRuntime("Demo", "New.File.json"));
        assertEquals("New.File", first.getCurrentSceneAtlasTag());
        config.currentSceneName = "missing";
        assertEquals("main", first.getCurrentSceneAtlasTag());
        config.currentSceneName = "Demo";
        config.scenes.put("Demo", meta);
        for (String file : new String[]{null, "", "///", " \t", "path\\", "  .json"}) {
            meta.file = file;
            assertEquals("main", first.getCurrentSceneAtlasTag());
        }
        meta.file = "a\\scene.one.json///";
        assertEquals("second", second.getCurrentSceneAtlasTag());
        assertEquals("scene.one", first.getCurrentSceneAtlasTag());
    }
}
