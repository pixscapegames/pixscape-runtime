package games.pixscape.runtime.particle;

import com.badlogic.gdx.utils.Array;
import games.pixscape.runtime.service.AtlasRegionMetadata;
import games.pixscape.runtime.service.AtlasRuntimeService;

/** Cold, fully validated image selection. Templates and their copies share immutable frames. */
final class ParticleImages {
    private final AtlasRegionMetadata[][] frames;

    ParticleImages(ParticleEffect effect, AtlasRuntimeService service, String tag) {
        Array<ParticleEmitter> emitters = effect.getEmitters();
        frames = new AtlasRegionMetadata[emitters.size][];
        for (int i = 0; i < emitters.size; i++) {
            Array<String> paths = emitters.get(i).getImagePaths();
            if (paths.size == 0) {
                continue;
            }
            AtlasRegionMetadata[] row = new AtlasRegionMetadata[paths.size];
            for (int j = 0; j < paths.size; j++) {
                String path = paths.get(j);
                String name = imageName(path);
                AtlasRegionMetadata frame = service.particleImage(tag, name);
                if (frame == null) {
                    throw new MissingParticleAtlasRegionException(name);
                }
                frame.textureHandle();
                row[j] = frame;
            }
            frames[i] = row;
        }
    }

    static void requireClassic(boolean nativeSource) {
        if (nativeSource) {
            throw new IllegalStateException("Cannot use classic images or Batch with native scene particles. "
                    + "Use CommonBatch.draw(Particle) for a live copy or load a separate classic effect.");
        }
    }

    static String imageName(String path) {
        int start = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1;
        int dot = path.lastIndexOf('.');
        return path.substring(start, dot < start ? path.length() : dot);
    }

    void apply(ParticleEffect effect) {
        for (int i = 0; i < frames.length; i++) {
            if (frames[i] != null) {
                effect.getEmitters().get(i).bindImages(frames[i]);
            }
        }
    }
}
