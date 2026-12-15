package games.pixscape.runtime.engine;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.artemis.io.JsonArtemisSerializer;
import com.artemis.io.SaveFileFormat;
import com.artemis.managers.WorldSerializationManager;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import games.pixscape.runtime.component.LayerComponent;
import games.pixscape.runtime.component.PixscapeIdentityComponent;

import java.io.OutputStream;
import java.nio.file.Files;

public final class DrawingFixture {
    public static FileHandle create(int pages) throws Exception {
        FileHandle root = new FileHandle(Files.createTempDirectory("pixscape-render-ready-").toFile());
        FileHandle project = root.child(PixscapeEngine.RUNTIME_DIR_NAME);
        project.child("project.json").writeString("{\"projectFileName\":\"test\",\"version\":\"1\","
                + "\"currentSceneName\":\"test\",\"scenes\":{\"test\":{\"name\":\"test\","
                + "\"file\":\"test.json\",\"sceneSchemaVersion\":8,\"nextEntityStableId\":4,"
                + "\"nextPhysicsShapeId\":1}}}", false, "UTF-8");
        FileHandle atlas = project.child("atlases/test.atlas");
        atlas.parent().mkdirs();
        StringBuilder data = new StringBuilder();
        Pixmap page = new Pixmap(2048, 2048, Pixmap.Format.RGBA8888);
        for (int i = 1; i <= pages; i++) {
            page.setColor(i == 1 ? 0xffffffff : 0x90d4a9ff);
            page.fill();
            PixmapIO.writePNG(atlas.sibling(i + ".png"), page);
            data.append(i).append(".png\nsize:2048,2048\npage").append(i).append("__a").append(i)
                    .append("\nbounds:0,0,128,128\n");
            if (i == 1) {
                data.append("trim__a500\nbounds:0,0,50,30\noffsets:6,9,80,60\n");
                data.append("cycle__a501\nindex:0\nbounds:0,0,32,32\n");
            } else if (i == 2) {
                data.append("cycle__a501\nindex:1\nbounds:0,0,32,32\nrotate:true\n");
            }
            data.append('\n');
        }
        page.dispose();
        atlas.writeString(data.toString(), false, "UTF-8");
        writeScene(project.child("scenes/test.json"));
        return root;
    }

    private static void writeScene(FileHandle file) throws Exception {
        World world = new World(new WorldConfigurationBuilder().with(new WorldSerializationManager()).build());
        try {
            WorldSerializationManager serializer = world.getSystem(WorldSerializationManager.class);
            serializer.setSerializer(new JsonArtemisSerializer(world));
            int layer = world.create();
            world.getMapper(LayerComponent.class).create(layer).layerIndex = 0;
            world.getMapper(PixscapeIdentityComponent.class).create(layer).stableId = 1;
            world.process();
            file.parent().mkdirs();
            try (OutputStream out = file.write(false)) {
                serializer.save(out, new SaveFileFormat(world.getAspectSubscriptionManager()
                        .get(com.artemis.Aspect.all()).getEntities()));
            }
        } finally {
            world.dispose();
        }
    }

}
