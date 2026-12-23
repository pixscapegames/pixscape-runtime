package games.pixscape.runtime.teavm;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.signature.SignatureReader;
import org.objectweb.asm.signature.SignatureVisitor;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/** Gradle entry point. Reads metadata only. Never resolves a game class through the JVM. */
public final class Discover {
    private static final String COMPONENT = "com/artemis/Component";
    private static final String SYSTEM = "com/artemis/BaseSystem";
    private static final String MAPPER = "Lcom/artemis/ComponentMapper;";
    private final Map<String, ClassNode> classes = new HashMap<>();
    private final Map<String, Set<String>> reasons = new TreeMap<>();
    private final Set<String> models = new TreeSet<>();
    private final Set<String> owners = new TreeSet<>();
    private final Set<String> injection = new TreeSet<>();
    private final Set<String> annotated = new TreeSet<>();
    private final ArrayDeque<String> pending = new ArrayDeque<>();

    public static void main(String[] args) throws IOException {
        Discover scan = new Discover();
        for (String line : Files.readAllLines(Paths.get(args[0]))) {
            Path path = Paths.get(line);
            if (Files.isDirectory(path)) {
                try (Stream<Path> files = Files.walk(path)) {
                    for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))::iterator) {
                        try (InputStream input = Files.newInputStream(file)) {
                            scan.read(input);
                        }
                    }
                }
            } else if (line.endsWith(".jar")) {
                scan.jar(path);
            }
        }
        if (args.length > 2 && !args[2].isEmpty()) {
            for (String name : args[2].split(",")) {
                String type = name.trim().replace('.', '/');
                if (!scan.classes.containsKey(type)) {
                    throw new IllegalArgumentException("Unknown JSON model: " + name);
                }
                scan.model(type, "explicit JSON model");
            }
        }
        scan.collect();
        scan.write(Paths.get(args[1]));
    }

    private void jar(Path path) throws IOException {
        try (JarFile jar = new JarFile(path.toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry file = entries.nextElement();
                if (file.getName().endsWith(".class") && !file.getName().startsWith("META-INF/")) {
                    try (InputStream input = jar.getInputStream(file)) {
                        read(input);
                    }
                }
            }
        }
    }

    private void read(InputStream input) throws IOException {
        ClassReader reader = new ClassReader(input);
        if ("module-info".equals(reader.getClassName())) {
            return;
        }
        ClassNode node = new ClassNode();
        reader.accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (classes.put(node.name, node) != null) {
            throw new IllegalStateException("Duplicate class " + node.name);
        }
    }

    private boolean derives(String name, String base) {
        while (name != null) {
            if (base.equals(name) || COMPONENT.equals(base) && "com/artemis/PooledComponent".equals(name)) {
                return true;
            }
            ClassNode type = classes.get(name);
            name = type == null ? null : type.superName;
        }
        return false;
    }

    private void keep(String name, String reason) {
        reasons.computeIfAbsent(name.replace('/', '.'), key -> new TreeSet<>()).add(reason);
    }

    private void model(String name, String reason) {
        if (classes.containsKey(name)) {
            keep(name, reason);
            if (models.add(name.replace('/', '.'))) {
                pending.add(name);
            }
        }
    }

    private void collect() {
        for (ClassNode type : classes.values()) {
            if (derives(type.name, COMPONENT)) {
                model(type.name, "component");
            }
            if (type.visibleAnnotations != null && type.visibleAnnotations.stream()
                    .anyMatch(a -> a.desc.equals("Lcom/artemis/annotations/SkipWire;"))) {
                continue;
            }
            for (FieldNode field : type.fields) {
                if ((field.access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC)) != 0) {
                    continue;
                }
                boolean mapper = MAPPER.equals(field.desc);
                boolean wire = annotation(field, "Wire");
                if (!annotation(field, "SkipWire") && (mapper || wire || "Lcom/artemis/World;".equals(field.desc)
                        || derives(Type.getType(field.desc).getInternalName(), SYSTEM))) {
                    owners.add(type.name.replace('/', '.'));
                    injection.add(member(type, field));
                    recordAnnotation(type, field);
                    keep(type.name, "injection " + field.name);
                    if (mapper && field.signature != null) {
                        references(field.signature, "mapper " + type.name + "." + field.name);
                    }
                }
            }
        }
        while (!pending.isEmpty()) {
            ClassNode type = classes.get(pending.remove());
            model(type.superName, "parent of " + type.name);
            for (FieldNode field : type.fields) {
                if ((field.access & (Opcodes.ACC_STATIC | Opcodes.ACC_TRANSIENT | Opcodes.ACC_SYNTHETIC)) == 0) {
                    recordAnnotation(type, field);
                    references(field.signature == null ? field.desc : field.signature,
                            "json " + type.name + "." + field.name);
                }
            }
        }
    }

    private static String member(ClassNode type, FieldNode field) {
        return type.name.replace('/', '.') + "." + field.name;
    }

    private void recordAnnotation(ClassNode type, FieldNode field) {
        if (field.signature == null && field.visibleAnnotations != null && !field.visibleAnnotations.isEmpty()) {
            annotated.add(member(type, field));
        }
    }

    private static boolean annotation(FieldNode field, String name) {
        return field.visibleAnnotations != null && field.visibleAnnotations.stream()
                .anyMatch(a -> a.desc.equals("Lcom/artemis/annotations/" + name + ";"));
    }

    private void references(String signature, String reason) {
        new SignatureReader(signature).acceptType(new SignatureVisitor(Opcodes.ASM9) {
            @Override
            public void visitClassType(String name) {
                model(name, reason);
            }
        });
    }

    private void write(Path dir) throws IOException {
        Files.createDirectories(dir);
        List<String> rows = new ArrayList<>();
        reasons.forEach((name, why) -> rows.add(name + "\t" + String.join(", ", why)));
        Files.write(dir.resolve("reasons.tsv"), rows);
        Files.write(dir.resolve("models.txt"), models);
        Files.write(dir.resolve("owners.txt"), owners);
        Files.write(dir.resolve("injection.txt"), injection);
        Files.write(dir.resolve("annotated.txt"), annotated);
    }
}
