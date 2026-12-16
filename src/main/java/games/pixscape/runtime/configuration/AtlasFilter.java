package games.pixscape.runtime.configuration;

import com.badlogic.gdx.graphics.GLTexture;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.JsonValue;

/** Project sampling for one atlas domain. The enum names are the JSON wire values. */
public enum AtlasFilter {
    Linear(Texture.TextureFilter.Linear),
    Nearest(Texture.TextureFilter.Nearest);

    private final Texture.TextureFilter filter;

    AtlasFilter(Texture.TextureFilter filter) {
        this.filter = filter;
    }

    /** Immutable MIN/MAG selection shared by all layers of one texture. */
    public enum Pair {
        LINEAR_LINEAR(Linear, Linear),
        LINEAR_NEAREST(Linear, Nearest),
        NEAREST_LINEAR(Nearest, Linear),
        NEAREST_NEAREST(Nearest, Nearest);

        public final AtlasFilter min;
        public final AtlasFilter mag;

        Pair(AtlasFilter min, AtlasFilter mag) {
            this.min = min;
            this.mag = mag;
        }

        public static Pair of(AtlasFilter min, AtlasFilter mag) {
            if (min == null || mag == null) {
                throw new IllegalArgumentException("Both MIN and MAG are required.");
            }
            if (min == Nearest) {
                return mag == Nearest ? NEAREST_NEAREST : NEAREST_LINEAR;
            }
            return mag == Nearest ? LINEAR_NEAREST : LINEAR_LINEAR;
        }

        /** Apply on the GL thread between batches, only to existing resources. */
        public void apply(GLTexture texture) {
            if (texture != null && (texture.getMinFilter() != min.filter || texture.getMagFilter() != mag.filter)) {
                texture.setFilter(min.filter, mag.filter);
            }
        }
    }

    public static AtlasFilter read(JsonValue root, String field) {
        JsonValue value = root.get(field);
        if (value == null) {
            return Linear;
        }
        if (value.isString()) {
            if ("Linear".equals(value.asString())) {
                return Linear;
            }
            if ("Nearest".equals(value.asString())) {
                return Nearest;
            }
        }
        throw invalid(field);
    }

    public static void validate(AtlasFilter value, String field) {
        if (value == null) {
            throw invalid(field);
        }
    }

    private static IllegalArgumentException invalid(String field) {
        return new IllegalArgumentException(field + " must be the string Linear or Nearest.");
    }
}
