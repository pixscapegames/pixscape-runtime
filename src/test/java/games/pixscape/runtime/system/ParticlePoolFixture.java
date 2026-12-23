package games.pixscape.runtime.system;

import com.badlogic.gdx.utils.ObjectMap;
import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.particle.ParticleEffectPool;
import games.pixscape.runtime.particle.ParticleRuntimeAvailability;

import java.lang.reflect.Field;

/** Install test doubles in the scene pool without loading a project. */
public final class ParticlePoolFixture {
    private ParticlePoolFixture() {
    }

    public static void prepareParticlePool(RenderParticleSyncSystem system, String tag, String path) throws Exception {
        put(system, tag, path, new ParticleEffectPool(new ParticleEffect(), 0, 4));
    }

    @SuppressWarnings("unchecked")
    public static void put(RenderParticleSyncSystem system, String tag, String path, ParticleEffectPool pool) throws Exception {
        Field field = ParticleRuntimeAvailability.class.getDeclaredField("pools");
        field.setAccessible(true);
        var pools = (ObjectMap<String, ObjectMap<String, ParticleEffectPool>>) field.get(system.particleAvailability());
        ObjectMap<String, ParticleEffectPool> atlas = pools.get(tag);
        if (atlas == null) {
            atlas = new ObjectMap<>();
            pools.put(tag, atlas);
        }
        atlas.put(path, pool);
    }
}
