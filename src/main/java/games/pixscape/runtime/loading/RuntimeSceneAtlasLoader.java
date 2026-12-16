package games.pixscape.runtime.loading;

import com.badlogic.gdx.assets.AssetDescriptor;
import com.badlogic.gdx.assets.AssetLoaderParameters;
import com.badlogic.gdx.assets.AssetManager;
import com.badlogic.gdx.assets.loaders.FileHandleResolver;
import com.badlogic.gdx.assets.loaders.SynchronousAssetLoader;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.g2d.TextureAtlas.TextureAtlasData;
import com.badlogic.gdx.utils.Array;
import games.pixscape.runtime.loading.RuntimeSceneAtlasLoader.Descriptor;

/** Metadata only. The manager never requests Texture dependencies for a world descriptor. */
final class RuntimeSceneAtlasLoader extends SynchronousAssetLoader<Descriptor, AssetLoaderParameters<Descriptor>> {
    private static final String SUFFIX = ".pixscape-world";

    static final class Descriptor {
        final TextureAtlasData data;

        Descriptor(FileHandle file) {
            data = new TextureAtlasData(file, file.parent(), false);
        }
    }

    static String key(String path) {
        return FileAvailabilityService.normalizePath(path) + SUFFIX;
    }

    RuntimeSceneAtlasLoader(FileHandleResolver resolver) {
        super(key -> resolver.resolve(key.substring(0, key.length() - SUFFIX.length())));
    }

    @Override
    public Descriptor load(AssetManager manager, String key, FileHandle file, AssetLoaderParameters<Descriptor> params) {
        if (!file.exists()) {
            throw new IllegalStateException("Missing world descriptor " + file.path());
        }
        return new Descriptor(file);
    }

    @Override
    public Array<AssetDescriptor> getDependencies(String key, FileHandle file, AssetLoaderParameters<Descriptor> params) {
        return null;
    }
}
