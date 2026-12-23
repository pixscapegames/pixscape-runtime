package games.pixscape.runtime.service;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.utils.BufferUtils;

import java.nio.IntBuffer;

/** INTERNAL desktop and Android context queries. WebGL has object-valued bindings. */
public final class DrawingPlatform {
    private final Thread owner = Thread.currentThread();
    final int[] viewport = new int[4];
    private IntBuffer scratch;
    private int program, active, array;
    private final int[] previous = new int[4];

    void checkThread() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("Drawing requires the scene render thread");
        }
    }

    void captureViewport() {
        if (scratch == null) {
            scratch = BufferUtils.newIntBuffer(4);
        }
        viewport(viewport);
    }

    private int read(int name) {
        scratch.clear();
        Gdx.gl.glGetIntegerv(name, scratch);
        return scratch.get(0);
    }

    private void viewport(int[] target) {
        read(GL20.GL_VIEWPORT);
        for (int i = 0; i < 4; i++) {
            target[i] = scratch.get(i);
        }
    }

    public void save() {
        viewport(previous);
        program = read(GL20.GL_CURRENT_PROGRAM);
        active = read(GL20.GL_ACTIVE_TEXTURE);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        array = read(GL30.GL_TEXTURE_BINDING_2D_ARRAY);
    }

    public void restore() {
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        Gdx.gl.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, array);
        Gdx.gl.glActiveTexture(active);
        Gdx.gl.glUseProgram(program);
        Gdx.gl.glViewport(previous[0], previous[1], previous[2], previous[3]);
    }
}
