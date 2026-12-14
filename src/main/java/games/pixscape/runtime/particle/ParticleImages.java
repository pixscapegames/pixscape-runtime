package games.pixscape.runtime.particle;

import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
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

    static Sprite classicSprite(AtlasRegionMetadata m) {
        TextureAtlas.AtlasRegion r = new TextureAtlas.AtlasRegion(ParticleQuad.borrow(m), m.x, m.y, m.pixelWidth(), m.pixelHeight());
        r.setRegion(m.u1(), m.v1(), m.u2(), m.v2());
        r.name = m.regionName();
        r.index = m.index;
        r.packedWidth = m.packedWidth;
        r.packedHeight = m.packedHeight;
        r.originalWidth = m.originalWidth;
        r.originalHeight = m.originalHeight;
        r.offsetX = m.offsetX;
        r.offsetY = m.offsetY;
        r.rotate = m.rotate;
        r.degrees = m.degrees;
        if (ParticleQuad.trimmed(m)) {
            return new TextureAtlas.AtlasSprite(r);
        }
        Sprite sprite = new Sprite(r);
        if (m.rotate) {
            sprite.setSize(ParticleQuad.width(m), ParticleQuad.height(m));
            sprite.rotate90(true);
        }
        return sprite;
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
