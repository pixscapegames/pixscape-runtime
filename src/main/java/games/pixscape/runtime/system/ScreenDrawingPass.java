package games.pixscape.runtime.system;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.OrthographicCamera;
import games.pixscape.runtime.render.DirectWorldPass;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.LayerStateSOA;
import games.pixscape.runtime.render.LightCompositionPass;
import games.pixscape.runtime.render.VfxRenderState;
import games.pixscape.runtime.render.batch.MetricsBatch;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.service.DrawingPlatform;

/** INTERNAL phase-local recording. No world admission, sorting, lighting or Artemis registration. */
public final class ScreenDrawingPass {
    public final VfxRenderState commands = new VfxRenderState();
    private final OrthographicCamera camera = new OrthographicCamera();
    private final FrameRenderQueue queue = new FrameRenderQueue(false);
    private final DirectWorldPass state = new DirectWorldPass();
    private final RenderStats stats = new RenderStats();
    private final MetricsBatch batch;
    private final RenderSubmitSystem submitter;

    public ScreenDrawingPass(MetricsBatch batch) {
        this.batch = batch;
        submitter = new RenderSubmitSystem(new LayerStateSOA(), queue, camera, 1, 1, 1, batch, stats, null);
    }

    public void submit(int width, int height, DrawingPlatform platform) {
        queue.clear();
        queue.addVfxRange(commands, 0, commands.activeCount, 0, 0);
        queue.snapshotVfxUvs(commands);
        camera.setToOrtho(false, width, height);
        stats.reset();
        boolean scissor = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        platform.save();
        try {
            state.begin();
            try {
                Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
                Gdx.gl.glViewport(0, 0, Gdx.graphics.getBackBufferWidth(), Gdx.graphics.getBackBufferHeight());
                submitter.renderPass(LightCompositionPass.DIRECT, 0);
            } catch (RuntimeException | Error failure) {
                batch.abort(failure);
                throw failure;
            } finally {
                state.end();
                if (scissor) {
                    Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
                }
            }
        } finally {
            platform.restore();
        }
    }
}
