package games.pixscape.runtime.hud;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.utils.Layout;
import com.badlogic.gdx.scenes.scene2d.utils.ScissorStack;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.viewport.ScreenViewport;
import com.badlogic.gdx.utils.viewport.Viewport;
import games.pixscape.runtime.render.batch.HudBatch;

/**
 * {@code INTERNAL} live Scene2D instance of one chosen HUD screen.
 *
 * <p>The session owns its {@link Stage}, {@link Viewport}, and {@link HudBatch}. It borrows the
 * prepared {@link HudResources} and compiled shader for its entire lifetime; callers must keep
 * both open and must dispose them separately after every borrowing session has been disposed.</p>
 *
 * <p>The HUD uses one logical unit per viewport pixel; resizing changes the layout surface
 * without scaling the entire actor tree.</p>
 */
public final class HudSession implements Disposable {
    private HudResources resources;
    private Viewport viewport;
    private HudBatch hudBatch;
    private Stage stage;
    private MaterializedHud content;
    private final Rectangle clipBounds = new Rectangle();
    private boolean disposed;

    private HudSession(HudScreenAsset asset, HudResources resources, ShaderProgram hudShader) {
        if (asset == null) throw new IllegalArgumentException("HudScreenAsset is required.");
        if (resources == null) throw new IllegalArgumentException("HudResources is required.");
        if (resources.isDisposed()) {
            throw new IllegalStateException("HudResources has been disposed.");
        }
        if (hudShader == null) throw new IllegalArgumentException("HUD shader is required.");
        asset.validate();

        this.resources = resources;
        viewport = new ScreenViewport();
        hudBatch = new HudBatch(
                HudBatch.DEFAULT_CAPACITY, hudShader, resources.textureArrayBundle());
        try {
            stage = new Stage(viewport, hudBatch);
            if (Gdx.graphics != null
                    && Gdx.graphics.getWidth() > 0 && Gdx.graphics.getHeight() > 0) {
                viewport.update(Gdx.graphics.getWidth(), Gdx.graphics.getHeight(), true);
            }
        } catch (RuntimeException failure) {
            // A constructor failure cannot return a session to the loader for cleanup.
            try {
                dispose();
            } catch (RuntimeException cleanupFailure) {
                if (failure != cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
    }

    /**
     * Creates an empty live HUD instance using already prepared borrowed resources.
     */
    public static HudSession create(
            HudScreenAsset asset, HudResources resources, ShaderProgram hudShader) {
        return new HudSession(asset, resources, hudShader);
    }

    /**
     * Advances Scene2D state. Negative deltas are passed through with normal Stage semantics.
     */
    public void act(float delta) {
        requireUsable();
        stage.act(delta);
    }

    /**
     * Draws the Stage through the session-owned HudBatch without clearing the framebuffer.
     */
    public void draw() {
        requireUsable();
        viewport.apply(false);
        clipBounds.set(viewport.getScreenX(), viewport.getScreenY(),
                viewport.getScreenWidth(), viewport.getScreenHeight());
        if (!ScissorStack.pushScissors(clipBounds)) return;
        try {
            stage.draw();
        } finally {
            ScissorStack.popScissors();
        }
    }

    /**
     * Updates the logical HUD surface to the available screen bounds.
     */
    public void resize(int width, int height) {
        resize(0, 0, width, height);
    }

    /**
     * Places the HUD in a logical screen sub-region without global scaling.
     */
    public void resize(int screenX, int screenY, int width, int height) {
        requireUsable();
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("HUD viewport size must be positive.");
        }
        viewport.update(width, height, true);
        viewport.setScreenPosition(viewport.getScreenX() + screenX, viewport.getScreenY() + screenY);
        viewport.apply(true);
        layoutContent();
    }

    /**
     * Updates a host sub-region using the same unscaled HUD layout surface.
     */
    public void resizeUnscaled(int screenX, int screenY, int width, int height) {
        requireUsable();
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("HUD viewport size must be positive.");
        }
        resize(screenX, screenY, width, height);
    }

    /**
     * Installs a successfully materialized detached tree as this session's content.
     * Existing content is replaced only after the candidate root has been sized and laid out.
     */
    public void install(MaterializedHud materializedHud) {
        requireUsable();
        if (materializedHud == null) throw new IllegalArgumentException("MaterializedHud is required.");
        if (content == materializedHud) return;
        Actor candidate = materializedHud.root();
        if (candidate.getParent() != null) {
            throw new IllegalStateException("Materialized HUD root must be detached before installation.");
        }

        layout(candidate);
        stage.addActor(candidate);
        MaterializedHud previous = content;
        content = materializedHud;
        if (previous != null) {
            try {
                previous.root().remove();
            } finally {
                previous.dispose();
            }
        }
    }

    public boolean isDisposed() {
        return disposed;
    }

    /**
     * Package-private borrowed Stage; valid only while this session is usable; do not dispose.
     */
    Stage stage() {
        requireUsable();
        return stage;
    }

    /**
     * Package-private borrowed Viewport; valid only while this session is usable.
     */
    Viewport viewport() {
        requireUsable();
        return viewport;
    }

    /**
     * Package-private borrowed batch for Runtime inspection; do not dispose.
     */
    HudBatch hudBatch() {
        requireUsable();
        return hudBatch;
    }

    private void requireUsable() {
        if (disposed) throw new IllegalStateException("HudSession has been disposed.");
        if (resources.isDisposed()) {
            throw new IllegalStateException(
                    "Borrowed HudResources was disposed while HudSession is still active.");
        }
    }

    /**
     * Disposes session-owned resources exactly once. The borrowed HudResources and shader are
     * never disposed. LibGDX Stage does not dispose a Batch supplied to Stage(Viewport, Batch),
     * so the session disposes its HudBatch explicitly after disposing the Stage.
     */
    @Override
    public void dispose() {
        if (disposed) return;
        disposed = true;
        RuntimeException failure = null;
        try {
            if (content != null) content.dispose();
        } catch (RuntimeException disposalFailure) {
            failure = disposalFailure;
        }
        try {
            if (content != null) content.root().remove();
        } catch (RuntimeException disposalFailure) {
            if (failure == null) failure = disposalFailure;
        }
        try {
            if (stage != null) stage.dispose();
        } catch (RuntimeException disposalFailure) {
            if (failure == null) failure = disposalFailure;
        }
        try {
            if (hudBatch != null) hudBatch.dispose();
        } catch (RuntimeException disposalFailure) {
            if (failure == null) failure = disposalFailure;
        }
        stage = null;
        content = null;
        hudBatch = null;
        viewport = null;
        resources = null;
        if (failure != null) throw failure;
    }

    private void layoutContent() {
        if (content != null) layout(content.root());
    }

    private void layout(Actor root) {
        root.setBounds(0f, 0f, viewport.getWorldWidth(), viewport.getWorldHeight());
        if (root instanceof Layout) {
            Layout layout = (Layout) root;
            layout.invalidateHierarchy();
            layout.validate();
        }
    }
}
