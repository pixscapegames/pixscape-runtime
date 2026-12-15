package games.pixscape.runtime.service;

import com.badlogic.gdx.graphics.Pixmap;
import games.pixscape.runtime.service.AtlasRegionMetadata.Page;

/** Explicit cold path shared by descriptor and loaded catalogues. */
final class RegionPixels {
    private RegionPixels() {
    }

    static Pixmap extract(String atlas, AtlasRegionMetadata frame) {
        Page page = frame.page;
        page.publication.requireCurrent();
        String context = "asset " + frame.regionName() + ", ordinal " + frame.ordinal
                + ", atlas " + atlas + ", page " + page.source;
        if (page.file == null) {
            throw new UnsupportedOperationException("No CPU image source for " + context);
        }
        try {
            validate(frame);
            Pixmap source = PixelTransfer.open(page.file);
            try {
                if (source.getWidth() != page.width || source.getHeight() != page.height) {
                    throw new IllegalStateException("Expected " + page.width + "x" + page.height
                            + ", decoded " + source.getWidth() + "x" + source.getHeight());
                }
                page.publication.requireCurrent();
                return restore(frame, source, new Pixmap(frame.originalWidth, frame.originalHeight,
                        Pixmap.Format.RGBA8888));
            } finally {
                source.dispose();
            }
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Cannot extract " + context, failure);
        }
    }

    private static void validate(AtlasRegionMetadata f) {
        int w = f.packedWidth;
        int h = f.packedHeight;
        if (!fits(f.page.width, f.page.height) || !fits(f.originalWidth, f.originalHeight)
                || w <= 0 || h <= 0 || w != f.pixelWidth() || h != f.pixelHeight()
                || f.x < 0 || f.y < 0 || f.x > f.page.width - w || f.y > f.page.height - h
                || f.degrees != (f.rotate ? 90 : 0)
                || !offset(f.offsetX, f.originalWidth - (f.rotate ? h : w))
                || !offset(f.offsetY, f.originalHeight - (f.rotate ? w : h))) {
            throw new IllegalStateException("Invalid packing bounds, orientation or original size");
        }
    }

    private static boolean fits(int width, int height) {
        return width > 0 && height > 0 && width <= (Integer.MAX_VALUE / 4) / height;
    }

    private static boolean offset(float value, int limit) {
        return value >= 0 && value == (int) value && (int) value <= limit;
    }

    // Takes ownership of the zero-initialized destination, including on failure.
    static Pixmap restore(AtlasRegionMetadata f, Pixmap source, Pixmap destination) {
        boolean complete = false;
        try {
            int top = f.originalHeight - (int) f.offsetY - (f.rotate ? f.packedWidth : f.packedHeight);
            PixelTransfer.copy(f, source, destination, (int) f.offsetX, top);
            complete = true;
            return destination;
        } finally {
            if (!complete) {
                destination.dispose();
            }
        }
    }
}
