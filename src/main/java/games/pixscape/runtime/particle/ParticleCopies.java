package games.pixscape.runtime.particle;

import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.ObjectSet;
import games.pixscape.runtime.particle.ParticleEmitter.Particle;
import games.pixscape.runtime.service.AtlasRegionMetadata;
import games.pixscape.runtime.service.AtlasRuntimeService;

/** INTERNAL. Scene-owned registration. A retained client object never points back to the scene. */
public final class ParticleCopies implements AtlasRuntimeService.ParticleImageGuard {
    private final ParticleRuntimeAvailability availability;
    private final AtlasRuntimeService atlas;
    private final String tag;
    private final Object owner;
    private final Array<Copy> live = new Array<>(false, 4);

    public ParticleCopies(ParticleRuntimeAvailability availability, AtlasRuntimeService atlas, String tag, Object owner) {
        this.availability = availability;
        this.atlas = atlas;
        this.tag = tag;
        this.owner = owner;
    }

    public ParticleEffect acquire(String name) {
        ParticleEffect template = availability.preparedTemplate(tag, name);
        if (template.getEmitters().size == 0) {
            throw new IllegalStateException("Empty particle template");
        }
        for (int i = 0; i < template.getEmitters().size; i++) {
            ParticleEmitter emitter = template.getEmitters().get(i);
            if (!emitter.nativeImages() || emitter.getImagePaths().size == 0) {
                throw new IllegalStateException("Expected a native emitter with prepared images");
            }
        }
        Copy copy = new Copy(template, owner);
        availability.bindImages(tag, copy);
        if (live.size == 0) {
            atlas.addParticleImageGuard(this);
        }
        copy.index = live.size;
        live.add(copy);
        return copy;
    }

    public static boolean released(Object owner, ParticleEffect effect) {
        if (!(effect instanceof Copy) || ((Copy) effect).owner != owner) {
            throw new IllegalArgumentException("Expected an application copy from this engine");
        }
        return ((Copy) effect).index < 0;
    }

    public void release(ParticleEffect effect) {
        if (released(owner, effect)) {
            return;
        }
        Copy copy = (Copy) effect;
        requireLive(copy);
        int index = copy.index;
        live.removeIndex(index);
        if (index < live.size) {
            live.get(index).index = index;
        }
        copy.index = -1;
        for (Emitter emitter : copy.sources) {
            emitter.detachImages();
        }
        if (live.size == 0) {
            atlas.removeParticleImageGuard(this);
        }
    }

    public void retire() {
        while (live.size > 0) {
            release(live.peek());
        }
    }

    private void requireLive(Copy copy) {
        if (copy.index < 0 || copy.index >= live.size || live.get(copy.index) != copy) {
            throw new IllegalArgumentException("Foreign or retired particle copy");
        }
    }

    public AtlasRegionMetadata frame(Particle particle) {
        if (!(particle instanceof Slot)) {
            throw new IllegalArgumentException("Expected a native application particle");
        }
        Slot slot = (Slot) particle;
        Emitter emitter = slot.emitter;
        Copy copy = emitter.copy;
        requireLive(copy);
        if (copy.getEmitters().size != copy.sources.length || copy.getEmitters().get(emitter.index) != emitter
                || slot.index >= emitter.getCapacity() || emitter.getParticles()[slot.index] != slot
                || !emitter.getActiveArray()[slot.index] || !emitter.nativeImages()
                || emitter.getImagePaths().size != emitter.paths.length
                || !emitter.paths[slot.slot].equals(emitter.getImagePaths().get(slot.slot))
                || slot.nativeFrame() == null || !atlas.isCurrent(tag, slot.nativeFrame())) {
            throw new IllegalArgumentException("Inactive slot or changed particle source");
        }
        return slot.nativeFrame();
    }

    public int age(Particle particle) {
        frame(particle);
        return particle.life - particle.currentLife;
    }

    @Override
    public void collectImageNames(String atlasTag, ObjectSet<String> required) {
        if (!tag.equals(atlasTag)) {
            return;
        }
        for (int i = 0; i < live.size; i++) {
            Copy copy = live.get(i);
            for (Emitter emitter : copy.sources) {
                if (copy.getEmitters().size != copy.sources.length || copy.getEmitters().get(emitter.index) != emitter
                        || !emitter.nativeImages() || emitter.getImagePaths().size != emitter.paths.length) {
                    throw new IllegalStateException("Changed particle copy structure");
                }
                for (int k = 0; k < emitter.paths.length; k++) {
                    if (!emitter.paths[k].equals(emitter.getImagePaths().get(k))) {
                        throw new IllegalStateException("Changed particle copy image path");
                    }
                }
            }
            ParticleRuntimeAvailability.collectImageNames(copy, required);
        }
    }

    @Override
    public void published(String atlasTag) {
        if (tag.equals(atlasTag)) {
            for (int i = 0; i < live.size; i++) {
                availability.bindImages(tag, live.get(i));
            }
        }
    }

    private static final class Copy extends ParticleEffect {
        final Object owner;
        final Emitter[] sources;
        int index = -1;

        Copy(ParticleEffect template, Object owner) {
            super(template);
            this.owner = owner;
            xSizeScale = template.xSizeScale;
            ySizeScale = template.ySizeScale;
            motionScale = template.motionScale;
            sources = new Emitter[getEmitters().size];
            for (int i = 0; i < sources.length; i++) {
                Emitter emitter = (Emitter) getEmitters().get(i);
                sources[i] = emitter;
                emitter.copy = this;
                emitter.index = i;
            }
        }

        @Override
        protected ParticleEmitter newEmitter(ParticleEmitter source) {
            return new Emitter(source);
        }
    }

    private static final class Emitter extends ParticleEmitter {
        final String[] paths;
        Copy copy;
        int index;

        Emitter(ParticleEmitter source) {
            super(source);
            copyFlips(source);
            paths = new String[getImagePaths().size];
            for (int i = 0; i < paths.length; i++) {
                paths[i] = getImagePaths().get(i);
            }
        }

        @Override
        Particle nativeParticle(int index) {
            return new Slot(this, index);
        }
    }

    private static final class Slot extends Particle {
        final Emitter emitter;
        final int index;

        Slot(Emitter emitter, int index) {
            this.emitter = emitter;
            this.index = index;
        }
    }
}
