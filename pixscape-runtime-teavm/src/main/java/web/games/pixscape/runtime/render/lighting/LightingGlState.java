package web.games.pixscape.runtime.render.lighting;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.github.xpenatan.gdx.teavm.backends.web.WebGL20;
import com.github.xpenatan.gdx.teavm.backends.web.gl.WebGLRenderingContextExt;
import org.teavm.jso.JSBody;

import java.nio.IntBuffer;

/** Query the current backend context, including state changed outside LibGDX. */
public final class LightingGlState {
    static void readScissor(IntBuffer scratch, int[] bounds) {
        scratch.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_SCISSOR_BOX, scratch);
        for (int i = 0; i < 4; i++) {
            bounds[i] = scratch.get(i);
        }
    }

    public static int readDepthWriteMask(IntBuffer scratch) {
        scratch.clear();
        return depthMask(((WebGL20) Gdx.gl).gl) ? 1 : 0;
    }

    @JSBody(params = "gl", script = "return gl.getParameter(gl.DEPTH_WRITEMASK);")
    private static native boolean depthMask(WebGLRenderingContextExt gl);
}
