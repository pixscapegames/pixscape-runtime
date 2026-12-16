package games.pixscape.runtime.service;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;

final class PixelTransfer {
    private PixelTransfer() {
    }

    static void releaseUpload(Pixmap source) {
        source.dispose();
    }

    static Pixmap open(FileHandle file) {
        return new Pixmap(file);
    }

    static void copy(AtlasRegionMetadata f, Pixmap source, Pixmap out, int left, int top) {
        out.setBlending(Pixmap.Blending.None);
        int w = f.packedWidth;
        int h = f.packedHeight;
        for (int y = 0; y < h; y++) {
            int v = f.flipY() ? h - 1 - y : y;
            for (int x = 0; x < w; x++) {
                int u = f.flipX() ? w - 1 - x : x;
                int color = source.getPixel(f.x + x, f.y + y);
                out.drawPixel(left + (f.rotate ? h - 1 - v : u), top + (f.rotate ? u : v), color);
            }
        }
        out.setBlending(Pixmap.Blending.SourceOver);
    }
}
