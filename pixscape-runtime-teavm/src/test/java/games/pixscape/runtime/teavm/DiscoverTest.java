package games.pixscape.runtime.teavm;

import com.artemis.BaseSystem;
import com.artemis.Component;
import com.artemis.ComponentMapper;
import com.artemis.World;
import com.artemis.annotations.SkipWire;
import com.artemis.annotations.Wire;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class DiscoverTest {
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    static class Parent extends BaseSystem {
        private ComponentMapper<OnlyInSignature> inherited;
        @SkipWire private World ignored;
        @Wire(name = "gift") private Object service;

        @Override
        protected void processSystem() {
        }
    }

    static class Child extends Parent {
    }

    static class OnlyInSignature extends Component {
        @SkipWire int saved;
        @SkipWire Nested[] detail;
        transient Unused scratch;
        static Unused cache;
        @Deprecated List<Nested> signed;
    }

    static class Nested {
        int value;
    }

    static class Unused {
    }

    @Test
    public void indexesDeclaringClassAndFollowsGenericMapperIntoJar() throws Exception {
        Path input = temporary.newFile().toPath();
        Path dir = temporary.newFolder().toPath();
        Path systems = jar(Child.class, Parent.class, Unused.class);
        Path data = jar(OnlyInSignature.class, Nested.class);
        Files.write(input, Arrays.asList(systems.toString(), data.toString()));
        String[] args = {input.toString(), dir.toString()};
        Discover.main(args);

        String parent = Parent.class.getName();
        String component = OnlyInSignature.class.getName();
        assertEquals(Collections.singletonList(parent), Files.readAllLines(dir.resolve("owners.txt")));
        assertEquals(Arrays.asList(parent + ".inherited", parent + ".service"),
                Files.readAllLines(dir.resolve("injection.txt")));
        assertEquals(Arrays.asList(Nested.class.getName(), component), Files.readAllLines(dir.resolve("models.txt")));
        assertEquals(Arrays.asList(component + ".detail", component + ".saved", parent + ".service"),
                Files.readAllLines(dir.resolve("annotated.txt")));
        List<String> reasons = Files.readAllLines(dir.resolve("reasons.tsv"));
        assertTrue(reasons.contains(component + "\tcomponent, mapper " + parent.replace('.', '/') + ".inherited"));
        assertTrue(reasons.get(0).contains("json " + component.replace('.', '/') + ".detail"));
        Files.write(input, Arrays.asList(data.toString(), systems.toString()));
        Discover.main(args);
        assertEquals(reasons, Files.readAllLines(dir.resolve("reasons.tsv")));

        Files.write(input, Collections.singletonList(systems.toString()));
        Discover.main(args);
        assertTrue(Files.readAllLines(dir.resolve("models.txt")).isEmpty());
        assertEquals(1, Files.readAllLines(dir.resolve("reasons.tsv")).size());
        Discover.main(new String[] {args[0], args[1], Unused.class.getName()});
        assertEquals(Collections.singletonList(Unused.class.getName()), Files.readAllLines(dir.resolve("models.txt")));
    }

    private Path jar(Class<?>... types) throws Exception {
        Path jar = temporary.newFile("types-" + types[0].getSimpleName() + ".jar").toPath();
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (Class<?> type : types) {
                String resource = type.getName().replace('.', '/') + ".class";
                out.putNextEntry(new JarEntry(resource));
                try (InputStream input = type.getResourceAsStream("/" + resource)) {
                    byte[] buffer = new byte[4096];
                    int size;
                    while ((size = input.read(buffer)) != -1) {
                        out.write(buffer, 0, size);
                    }
                }
                out.closeEntry();
            }
        }
        return jar;
    }
}
