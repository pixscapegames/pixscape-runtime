package games.pixscape.runtime.service;

import com.badlogic.gdx.backends.gwt.GwtFileHandle;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.google.gwt.canvas.dom.client.Context2d;
import com.google.gwt.dom.client.ImageElement;

/** Borrow the preloaded image. Do not materialize a second page canvas. */
final class PixelTransfer {
    private PixelTransfer() {
    }

    static void releaseUpload(Pixmap source) {
        if (!source.canUseImageElement()) {
            source.getCanvasElement().setWidth(0);
        }
        source.dispose();
    }

    static Pixmap open(FileHandle file) {
        ImageElement image = ((GwtFileHandle) file).preloader.images.get(file.path());
        if (image == null || !loaded(image) || image.getWidth() <= 0 || image.getHeight() <= 0) {
            throw new IllegalStateException("Page image is not preloaded: " + file.path());
        }
        return new Pixmap(image);
    }

    static void copy(AtlasRegionMetadata f, Pixmap source, Pixmap out, int left, int top) {
        Context2d ctx = out.getContext();
        int w = f.packedWidth;
        int h = f.packedHeight;
        ctx.save();
        try {
            disableSmoothing(ctx);
            ctx.translate(left, top);
            if (f.rotate) {
                ctx.transform(0, 1, -1, 0, h, 0);
            }
            ctx.translate(f.flipX() ? w : 0, f.flipY() ? h : 0);
            ctx.scale(f.flipX() ? -1 : 1, f.flipY() ? -1 : 1);
            ctx.drawImage(source.getImageElement(), f.x, f.y, w, h, 0, 0, w, h);
            // Validate readability through Pixmap's own pixel cache. A separate probe
            // can switch the canvas readback path and change low-alpha rounding.
            out.getPixel(0, 0);
        } finally {
            ctx.restore();
        }
    }

    private static native boolean loaded(ImageElement image) /*-{
        return image.complete && image.naturalWidth > 0;
    }-*/;

    private static native void disableSmoothing(Context2d context) /*-{
        context.imageSmoothingEnabled = false;
    }-*/;
}
