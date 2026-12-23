package games.pixscape.runtime.component;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.artemis.io.JsonArtemisSerializer;
import com.artemis.io.SaveFileFormat;
import com.artemis.managers.WorldSerializationManager;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.SerializationException;
import games.pixscape.runtime.loading.SceneLoader;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.render.lighting.LocalSurfaceDescription;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;

import static games.pixscape.runtime.component.SurfaceLightingComponent.Surface.*;
import static org.junit.Assert.*;

public class SurfaceLightingComponentTest {
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void copyAndSetPreserveInactiveSettingsAndOwnLocalArrays() {
        SurfaceLightingComponent source = new SurfaceLightingComponent();
        assertEquals(SPRITE, source.surface);
        source.description = new LocalSurfaceDescription();
        source.description.xyz = new float[]{1, 2, 3};
        source.shadowCaster = true;
        SurfaceLightingComponent target = source.copy();
        assertNotSame(source.description, target.description);
        assertNotSame(source.description.xyz, target.description.xyz);
        assertArrayEquals(source.description.xyz, target.description.xyz, 0);
        assertTrue(target.shadowCaster);
        source.description = null;
        source.shadowCaster = false;
        source.surface = GROUND;
        source.receiveLight = false;
        source.altitude = 35.25f;
        source.anchorU = .2f;
        source.anchorV = .8f;
        source.directionX = -2;
        source.directionY = 3;
        source.alphaThreshold = .75f;
        target.set(source.copy());
        assertEquals(GROUND, target.surface);
        assertFalse(target.receiveLight);
        assertFalse(target.shadowCaster);
        assertEquals(35.25f, target.altitude, 0);
        assertEquals(.2f, target.anchorU, 0);
        assertEquals(.8f, target.anchorV, 0);
        assertEquals(-2, target.directionX, 0);
        assertEquals(3, target.directionY, 0);
        assertEquals(.75f, target.alphaThreshold, 0);
        assertNull(target.description);
        target.reset();
        assertEquals(SPRITE, target.surface);
        assertEquals(0, target.altitude, 0);
    }

    @Test
    public void libGdxDistinguishesOmittedAndInvalidSurface() {
        Json json = new Json();
        assertEquals(SPRITE, json.fromJson(SurfaceLightingComponent.class, "{altitude:3}").surface);
        SerializationException error = assertThrows(SerializationException.class,
                () -> json.fromJson(SurfaceLightingComponent.class, "{surface:WALL}"));
        assertTrue(error.getMessage(), error.getMessage().contains("WALL"));
        SurfaceLightingComponent invalid = json.fromJson(SurfaceLightingComponent.class, "{surface:null}");
        assertNotNull(invalid.incompatibility(-1));
    }

    @Test
    public void artemisRoundTripPreservesGroundAndDefaultSpriteWithoutField() throws Exception {
        for (SurfaceLightingComponent.Surface mode : SurfaceLightingComponent.Surface.values()) {
            World source = new World(new WorldConfigurationBuilder().with(new WorldSerializationManager()).build());
            World target = new World(new WorldConfigurationBuilder().with(new WorldSerializationManager()).build());
            try {
                int entity = source.create();
                SurfaceLightingComponent before = source.getMapper(SurfaceLightingComponent.class).create(entity);
                before.surface = mode;
                before.altitude = -12.375f;
                source.process();
                WorldSerializationManager serializer = source.getSystem(WorldSerializationManager.class);
                JsonArtemisSerializer codec = new JsonArtemisSerializer(source);
                codec.setUsePrototypes(true);
                serializer.setSerializer(codec);
                SaveFileFormat request = new SaveFileFormat();
                request.entities.add(entity);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                serializer.save(out, request);
                String data = out.toString("UTF-8");
                assertEquals(data, mode == GROUND, data.contains("surface"));
                FileHandle file = new FileHandle(temporary.newFile(mode.name() + ".json"));
                file.writeBytes(out.toByteArray(), false);
                SaveFileFormat loaded = SceneLoader.loadScene(target, file, true, new SceneMetaRuntime("test", file.path()));
                SurfaceLightingComponent after = target.getMapper(SurfaceLightingComponent.class).get(loaded.entities.get(0));
                assertEquals(mode, after.surface);
                assertEquals(before.altitude, after.altitude, 0);
            } finally {
                source.dispose();
                target.dispose();
            }
        }
    }
}
