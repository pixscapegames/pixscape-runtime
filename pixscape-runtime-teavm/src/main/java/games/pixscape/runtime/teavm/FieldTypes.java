package games.pixscape.runtime.teavm;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import org.teavm.interop.Platforms;
import org.teavm.model.ClassHolder;
import org.teavm.model.FieldHolder;
import org.teavm.model.GenericValueType;
import org.teavm.vm.spi.TeaVMHost;
import org.teavm.vm.spi.TeaVMPlugin;

/** Work around the missing null check in WasmGC generateFieldReflection in TeaVM 0.17.1. */
public final class FieldTypes implements TeaVMPlugin {
    @Override
    public void install(TeaVMHost host) {
        Properties options = host.getProperties();
        if (!enabled(host.getPlatformTags(), options)) {
            return;
        }
        Set<String> fields = new HashSet<>(Arrays.asList(options.getProperty("artemis.annotated", "").split(",")));
        host.add((cls, context) -> supplyTypes(cls, fields));
    }

    static boolean enabled(String[] platforms, Properties options) {
        return Arrays.asList(platforms).contains(Platforms.WEBASSEMBLY_GC)
                && "0.17.1".equals(options.getProperty("artemis.fieldTypes"));
    }

    static void supplyTypes(ClassHolder cls, Set<String> fields) {
        for (FieldHolder field : cls.getFields()) {
            if (field.getGenericType() == null && field.getAnnotations().all().iterator().hasNext()
                    && fields.contains(cls.getName() + "." + field.getName())) {
                // Use the compiler's type model. A primitive descriptor is not a JVM field Signature.
                field.setGenericType(GenericValueType.parse(field.getType().toString(),
                        new GenericValueType.ParsePosition()));
            }
        }
    }
}
