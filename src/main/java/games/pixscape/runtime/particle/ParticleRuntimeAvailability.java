package games.pixscape.runtime.particle;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.ObjectMap;
import com.badlogic.gdx.utils.ObjectSet;
import games.pixscape.runtime.service.AtlasRuntimeService;

/**
 * Owns scene particle templates and pools shared by loading and frame synchronization.
 */
public final class ParticleRuntimeAvailability {
    private final AtlasRuntimeService atlasRuntimeService;
    private final FileHandle effectsRoot;
    private final ObjectMap<String, ObjectMap<String, ParticleEffectPool>> pools = new ObjectMap<>();
    private int fileParseCount;
    private int templateConstructionCount;
    private int poolConstructionCount;
    private int obtainCount;
    private int effectConstructionCount;

    public ParticleRuntimeAvailability(
            AtlasRuntimeService atlasRuntimeService, FileHandle effectsRoot) {
        this.atlasRuntimeService = atlasRuntimeService;
        this.effectsRoot = effectsRoot;
    }

    /**
     * Strictly prepares one known scene dependency.
     */
    public void prepare(String atlasTag, String effectPath) {
        prepare(atlasTag, effectPath, 1);
    }

    /**
     * Reserves actual effects and their particle storage, not just the pool's backing array.
     */
    public void prepare(String atlasTag, String effectPath, int initialInstances) {
        if (initialInstances < 0) throw new IllegalArgumentException("Particle reserve must be non-negative.");
        ParticleEffectPool pool = pool(atlasTag, effectPath, initialInstances);
        if (initialInstances > pool.max)
            throw new IllegalStateException("Particle pool was prepared with a smaller retention limit.");
        pool.reserve(initialInstances);
    }

    /**
     * Obtains an instance from a pool prepared before READY or by an explicit authoring rebuild.
     */
    public ParticleEffectPool.PooledEffect obtain(String atlasTag, String effectPath) {
        String normalizedAtlasTag = requireText(atlasTag, "atlasTag");
        String normalizedEffectPath = ParticleEffectPath.normalize(effectPath);
        ParticleEffectPool prepared = preparedPool(normalizedAtlasTag, normalizedEffectPath);
        if (prepared == null) {
            throw new IllegalStateException("Particle effect is not prepared: '"
                    + normalizedEffectPath + "' with atlas '" + normalizedAtlasTag
                    + "'. Add it to Runtime Availability before scene loading.");
        }
        ParticleEffectPool.PooledEffect effect = prepared.obtain();
        if (effect.pendingStart) {
            effect.start();
            effect.pendingStart = false;
        }
        obtainCount++;
        effect.setEmittersCleanUpBlendFunction(false);
        return effect;
    }

    ParticleEffect preparedTemplate(String tag, String name) {
        ParticleEffectPool pool = preparedPool(requireText(tag, "atlasTag"), ParticleEffectPath.normalize(name));
        if (pool == null) {
            throw new IllegalStateException("Particle effect is not prepared: " + name);
        }
        return pool.template();
    }

    public boolean isPrepared(String atlasTag, String effectPath) {
        return preparedPool(requireText(atlasTag, "atlasTag"), ParticleEffectPath.normalize(effectPath)) != null;
    }

    private ParticleEffectPool preparedPool(String tag, String path) {
        ObjectMap<String, ParticleEffectPool> atlas = pools.get(tag);
        return atlas == null ? null : atlas.get(path);
    }

    int fileParseCount() {
        return fileParseCount;
    }

    int templateConstructionCount() {
        return templateConstructionCount;
    }

    int poolConstructionCount() {
        return poolConstructionCount;
    }

    int obtainCount() {
        return obtainCount;
    }

    int effectConstructionCount() {
        return effectConstructionCount;
    }

    public void clear() {
        for (ObjectMap<String, ParticleEffectPool> atlas : pools.values()) {
            for (ParticleEffectPool pool : atlas.values()) {
                pool.clear();
            }
        }
        pools.clear();
    }

    /** Visits only prepared pools at an explicit atlas publication boundary, never per frame. */
    public void rebindAtlas(String atlasTag, ObjectSet<String> requiredPaths) {
        rebindAtlas(atlasTag, requiredPaths, new Array<ParticleEffect>());
    }

    public static void collectImageNames(ParticleEffect effect, ObjectSet<String> required) {
        Array<ParticleEmitter> emitters = effect.getEmitters();
        for (int i = 0; i < emitters.size; i++) {
            Array<String> paths = emitters.get(i).getImagePaths();
            for (int k = 0; k < paths.size; k++) {
                required.add(ParticleImages.imageName(paths.get(k)));
            }
        }
    }

    public void bindImages(String tag, ParticleEffect effect) {
        new ParticleImages(effect, atlasRuntimeService, tag).apply(effect);
    }

    /** Resolve every active and retained dependency before changing any emitter. */
    public void rebindAtlas(String atlasTag, ObjectSet<String> requiredPaths, Array<ParticleEffect> live) {
        if (!atlasRuntimeService.hasCatalogue(atlasTag)) {
            return;
        }
        ObjectMap<String, ParticleEffectPool> atlas = pools.get(requireText(atlasTag, "atlasTag"));
        ObjectMap<ParticleEffectPool, ParticleImages> plans = new ObjectMap<>();
        if (atlas != null) {
            for (ObjectMap.Entry<String, ParticleEffectPool> entry : atlas) {
                if (requiredPaths.contains(entry.key)) {
                    plans.put(entry.value, new ParticleImages(entry.value.template(), atlasRuntimeService, atlasTag));
                }
            }
        }
        Array<ParticleImages> active = new Array<>(live.size);
        for (int i = 0; i < live.size; i++) {
            active.add(new ParticleImages(live.get(i), atlasRuntimeService, atlasTag));
        }
        if (atlas != null) {
            ObjectMap.Entries<String, ParticleEffectPool> entries = atlas.entries();
            while (entries.hasNext()) {
                ObjectMap.Entry<String, ParticleEffectPool> entry = entries.next();
                if (requiredPaths.contains(entry.key)) {
                    entry.value.publish(plans.get(entry.value));
                } else {
                    entry.value.clear();
                    entries.remove();
                }
            }
        }
        for (int i = 0; i < live.size; i++) {
            active.get(i).apply(live.get(i));
        }
    }

    private ParticleEffectPool pool(String atlasTag, String effectPath, int initialInstances) {
        String normalizedAtlasTag = requireText(atlasTag, "atlasTag");
        String normalizedEffectPath = ParticleEffectPath.normalize(effectPath);
        ParticleEffectPool existing = preparedPool(normalizedAtlasTag, normalizedEffectPath);
        if (existing != null) return existing;

        if (effectsRoot == null) {
            throw new IllegalStateException("Particle effects root is not configured.");
        }
        if (atlasRuntimeService == null) {
            throw new IllegalStateException("Atlas runtime service is not configured.");
        }
        FileHandle effectFile = ParticleEffectPath.resolve(effectsRoot, normalizedEffectPath);
        if (!effectFile.exists()) {
            throw new IllegalStateException("Particle effect file is unavailable: "
                    + effectFile.path());
        }
        if (!atlasRuntimeService.hasCatalogue(normalizedAtlasTag)) {
            throw new IllegalStateException("Particle atlas is unavailable: "
                    + normalizedAtlasTag + " (effect " + normalizedEffectPath + ")");
        }

        ParticleEffect template = new ParticleEffect();
        templateConstructionCount++;
        try {
            fileParseCount++;
            template.loadEmitters(effectFile);
            bindImages(normalizedAtlasTag, template);
            template.setEmittersCleanUpBlendFunction(false);
            // Pool.max bounds retained free effects, not concurrent effects. Exhaustion grows on demand.
            ParticleEffectPool created = new ParticleEffectPool(template, initialInstances, Math.max(16, initialInstances)) {
                @Override
                protected PooledEffect newObject() {
                    PooledEffect effect = super.newObject();
                    for (ParticleEmitter emitter : effect.getEmitters()) {
                        if (emitter.imageCount() > 0) {
                            emitter.preAllocateParticles();
                        }
                    }
                    effectConstructionCount++;
                    return effect;
                }
            };
            poolConstructionCount++;
            ObjectMap<String, ParticleEffectPool> atlas = pools.get(normalizedAtlasTag);
            if (atlas == null) {
                atlas = new ObjectMap<>();
                pools.put(normalizedAtlasTag, atlas);
            }
            atlas.put(normalizedEffectPath, created);
            return created;
        } catch (RuntimeException failure) {
            template.dispose();
            throw new IllegalStateException("Cannot prepare particle effect '"
                    + normalizedEffectPath + "' with atlas '" + normalizedAtlasTag + "'.",
                    failure);
        }
    }

    private static String requireText(String value, String label) {
        if (value == null || value.trim().length() == 0) {
            throw new IllegalArgumentException(label + " must not be null or blank.");
        }
        return value.trim();
    }
}
