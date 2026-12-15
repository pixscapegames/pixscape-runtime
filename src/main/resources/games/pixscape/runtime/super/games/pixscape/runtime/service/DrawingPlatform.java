package games.pixscape.runtime.service;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.gwt.GwtGraphics;
import com.badlogic.gdx.graphics.GL20;
import com.google.gwt.core.client.JavaScriptObject;
import com.google.gwt.typedarrays.shared.Int32Array;

/** INTERNAL. The WebGL application runs on the browser event thread. */
public final class DrawingPlatform {
    final int[] viewport = new int[4];
    private final int[] previous = new int[4];
    private JavaScriptObject program, array;
    private int active;

    void checkThread() {
        // This backend has no worker-thread access to the application context.
    }

    void captureViewport() {
        viewport(viewport);
    }

    private void viewport(int[] target) {
        Int32Array values = ((GwtGraphics) Gdx.graphics).getContext().getParameterv(GL20.GL_VIEWPORT);
        for (int i = 0; i < 4; i++) {
            target[i] = values.get(i);
        }
    }

    public void save() {
        viewport(previous);
        saveBindings(((GwtGraphics) Gdx.graphics).getContext());
    }

    private native void saveBindings(JavaScriptObject gl) /*-{
        this.@games.pixscape.runtime.service.DrawingPlatform::program = gl.getParameter(gl.CURRENT_PROGRAM);
        this.@games.pixscape.runtime.service.DrawingPlatform::active = gl.getParameter(gl.ACTIVE_TEXTURE);
        gl.activeTexture(gl.TEXTURE0);
        this.@games.pixscape.runtime.service.DrawingPlatform::array = gl.getParameter(gl.TEXTURE_BINDING_2D_ARRAY);
    }-*/;

    public void restore() {
        restoreBindings(((GwtGraphics) Gdx.graphics).getContext());
        Gdx.gl.glViewport(previous[0], previous[1], previous[2], previous[3]);
        program = array = null;
    }

    private native void restoreBindings(JavaScriptObject gl) /*-{
        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D_ARRAY, this.@games.pixscape.runtime.service.DrawingPlatform::array);
        gl.activeTexture(this.@games.pixscape.runtime.service.DrawingPlatform::active);
        gl.useProgram(this.@games.pixscape.runtime.service.DrawingPlatform::program);
    }-*/;
}
