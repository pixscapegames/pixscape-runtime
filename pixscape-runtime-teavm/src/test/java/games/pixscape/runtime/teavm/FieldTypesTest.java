package games.pixscape.runtime.teavm;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Properties;
import org.junit.Test;
import org.teavm.interop.Platforms;
import org.teavm.model.AnnotationHolder;
import org.teavm.model.ClassHolder;
import org.teavm.model.FieldHolder;
import org.teavm.model.GenericValueType;
import org.teavm.model.ValueType;

import static org.junit.Assert.*;

public class FieldTypesTest {
    @Test
    public void requiresWasmGCAndTestedCompiler() {
        Properties options = new Properties();
        String[] wasm = {Platforms.WEBASSEMBLY_GC};
        assertFalse(FieldTypes.enabled(wasm, options));
        options.setProperty("artemis.fieldTypes", "0.17.1");
        assertFalse(FieldTypes.enabled(new String[] {Platforms.JAVASCRIPT}, options));
        assertTrue(FieldTypes.enabled(wasm, options));
        options.setProperty("artemis.fieldTypes", "0.18.0");
        assertFalse(FieldTypes.enabled(wasm, options));
        options.setProperty("artemis.fieldTypes", "off");
        assertFalse(FieldTypes.enabled(wasm, options));
    }

    @Test
    public void fillsOnlyMissingTypesOnIndexedAnnotatedFields() {
        ClassHolder model = new ClassHolder("Model");
        FieldHolder count = field(model, "count", "I", true);
        FieldHolder array = field(model, "values", "[I", true);
        FieldHolder service = field(model, "service", "Lgame/Service;", true);
        FieldHolder signed = field(model, "signed", "Ljava/util/List;", true);
        GenericValueType generic = GenericValueType.parse("Ljava/util/List<Ljava/lang/String;>;",
                new GenericValueType.ParsePosition());
        signed.setGenericType(generic);
        FieldHolder plain = field(model, "plain", "I", false);
        FieldHolder excluded = field(model, "excluded", "I", true);
        AnnotationHolder marker = count.getAnnotations().get("Marker");

        FieldTypes.supplyTypes(model, new HashSet<>(Arrays.asList("Model.count", "Model.values",
                "Model.service", "Model.signed", "Model.plain", "Other.excluded")));

        assertSame(GenericValueType.INT, count.getGenericType());
        assertSame(ValueType.INTEGER, count.getType());
        assertSame(marker, count.getAnnotations().get("Marker"));
        assertEquals("[I", array.getGenericType().toString());
        assertEquals("Lgame/Service;", service.getGenericType().toString());
        assertNotNull(generic);
        assertSame(generic, signed.getGenericType());
        assertNull(plain.getGenericType());
        assertNull(excluded.getGenericType());
    }

    private static FieldHolder field(ClassHolder owner, String name, String descriptor, boolean annotated) {
        FieldHolder field = new FieldHolder(name);
        field.setType(ValueType.parse(descriptor));
        if (annotated) {
            field.getAnnotations().add(new AnnotationHolder("Marker"));
        }
        owner.addField(field);
        return field;
    }
}
