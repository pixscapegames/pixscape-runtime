package games.pixscape.runtime.service;

import org.junit.Test;

import java.lang.reflect.InvocationTargetException;

import static org.junit.Assert.*;

public class TextureRegistryBoundaryTest {

    private static class IsolatedRegistry extends ClassLoader {
        IsolatedRegistry() {
            super(TextureRegistry.class.getClassLoader());
        }

        Class<?> copy() throws Exception {
            String name = TextureRegistry.class.getName();
            try (var stream = getResourceAsStream(name.replace('.', '/') + ".class")) {
                byte[] bytes = stream.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            }
        }
    }

    @Test
    public void positiveIntegerSpaceIsExactAndNeverWraps() throws Exception {
        Class<?> registry = new IsolatedRegistry().copy();
        assertNotSame(TextureRegistry.class, registry);
        var cursor = registry.getDeclaredField("nextId");
        var acquire = registry.getDeclaredMethod("acquirePage");
        var retire = registry.getDeclaredMethod("retirePage", int.class);
        cursor.setAccessible(true);
        acquire.setAccessible(true);
        retire.setAccessible(true);
        for (int id : new int[]{4095, 4096, 65535, 65536, 16777215, 16777216, 16777217, Integer.MAX_VALUE}) {
            assertTrue(id >= cursor.getLong(null));
            cursor.setLong(null, id);
            if (id == Integer.MAX_VALUE) {
                var capacity = registry.getMethod("requireCapacity", String.class, int.class);
                var rejection = assertThrows(InvocationTargetException.class, () -> capacity.invoke(null, "test", 2));
                assertTrue(rejection.getCause() instanceof IllegalStateException);
            }
            assertEquals(id, acquire.invoke(null));
            retire.invoke(null, id);
        }
        registry.getMethod("clear").invoke(null);
        var failure = assertThrows(InvocationTargetException.class, () -> acquire.invoke(null));
        assertTrue(failure.getCause() instanceof IllegalStateException);
        assertEquals(2147483648L, cursor.getLong(null));
    }
}
