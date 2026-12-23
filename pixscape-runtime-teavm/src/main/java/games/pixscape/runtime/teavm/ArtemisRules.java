package games.pixscape.runtime.teavm;

import org.teavm.extension.spi.reflection.SimpleReflectionPolicy;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Limit rights to the game index. Serialization and Artemis injection have different exclusion rules. */
public final class ArtemisRules extends SimpleReflectionPolicy {
    @Override
    protected void setup() {
        Set<String> models = names("models");
        Set<String> owners = names("owners");
        Set<String> injection = names("injection");
        selectClasses(type -> type != null && models.contains(type.name()))
                .foundByName()
                .reflectableMethods(method -> method.isConstructor() && method.parameters().isEmpty())
                .reflectableFields(field -> INSTANCE.test(field) && !TRANSIENT.test(field)
                        && (field.modifiers() & 0x1000) == 0);

        selectClasses(type -> type != null && owners.contains(type.name()))
                .reflectableFields(field -> injection.contains(field.declaringClass().name() + "." + field.name()));
    }

    private Set<String> names(String key) {
        String list = environment().property("artemis." + key);
        return new HashSet<>(Arrays.asList(list == null ? new String[0] : list.split(",")));
    }
}
