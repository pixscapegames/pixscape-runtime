package games.pixscape.runtime.loading;

import com.badlogic.gdx.files.FileHandle;
import games.pixscape.runtime.configuration.AtlasFilter;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class AtlasFilterProjectTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void filtersDefaultIndependentlyAndRejectNonCanonicalValues() {
        FileHandle project = new FileHandle(folder.getRoot());
        FileHandle file = project.child("project.json");
        String prefix = "{\"projectFileName\":\"test\",\"scenes\":{},";
        for (String key : new String[]{"sceneAtlasMinFilter", "sceneAtlasMagFilter", "hudAtlasMinFilter", "hudAtlasMagFilter"}) {
            file.writeString(prefix + "\"" + key + "\":\"Nearest\"}", false);
            var cfg = RuntimeProjectIO.loadProject(project);
            assertEquals(key.equals("sceneAtlasMinFilter") ? AtlasFilter.Nearest : AtlasFilter.Linear,
                    cfg.sceneAtlasMinFilter);
            assertEquals(key.equals("sceneAtlasMagFilter") ? AtlasFilter.Nearest : AtlasFilter.Linear,
                    cfg.sceneAtlasMagFilter);
            assertEquals(key.equals("hudAtlasMinFilter") ? AtlasFilter.Nearest : AtlasFilter.Linear,
                    cfg.hudAtlasMinFilter);
            assertEquals(key.equals("hudAtlasMagFilter") ? AtlasFilter.Nearest : AtlasFilter.Linear,
                    cfg.hudAtlasMagFilter);
            for (String raw : new String[]{"null", "true", "42", "[]", "{}", "\"nearest\"",
                    "\"Linear \"", "\"\"", "\"MipMap\""}) {
                file.writeString(prefix + "\"" + key + "\":" + raw + "}", false);
                var failure = assertThrows(RuntimeException.class, () -> RuntimeProjectIO.loadProject(project));
                assertTrue(failure.getMessage(), failure.getMessage().contains(key));
            }
        }
    }
}
