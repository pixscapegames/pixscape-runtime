package games.pixscape.runtime.service;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.api.RenderAPI;
import games.pixscape.runtime.engine.PixscapeEngine;
import games.pixscape.runtime.render.LayerParallaxDisplayOffsetResolver;
import games.pixscape.runtime.render.SortKey64;
import games.pixscape.runtime.render.VfxRenderState;
import games.pixscape.runtime.system.RenderBuildDrawListSystem;
import games.pixscape.runtime.system.ScreenDrawingPass;

/** INTERNAL. One lifetime per READY scene. No GPU work or recording buffers while unused. */
public final class SceneDrawing implements RenderAPI, Runnable {
    static final int WORLD = 0, BEFORE = 1, AFTER = 2;
    private final DrawingPlatform platform = new DrawingPlatform();
    private final Array<DrawingBatch> registrations = new Array<>(true, 0);
    private PixscapeEngine engine;
    private OrthographicCamera camera;
    private RenderBuildDrawListSystem boundary;
    private LayerParallaxDisplayOffsetResolver offsets;
    private ScreenDrawingPass screen;
    private int screenRegistrations;
    private EntityDrawings groups;
    private DrawingBatch active;
    private boolean traversing;
    private boolean removed;
    private int limit;
    private int phase = -1;
    private int width, height;
    private String tag;
    private int shader;

    public SceneDrawing(PixscapeEngine engine, OrthographicCamera camera) {
        this.camera = camera;
        this.engine = engine;
    }

    void check() {
        platform.checkThread();
        if (engine == null) {
            throw new IllegalStateException("Retired drawing scene");
        }
    }

    private void layer(int layer) {
        if (layer < 0 || layer > 511) {
            throw new IllegalArgumentException("Invalid layer " + layer);
        }
        ((PixscapeApiImpl) engine.api()).requireGameObjectSpawnLayer(layer, false);
    }

    @Override
    public Disposable world(int layer, WorldProducer producer) {
        return world(layer, 0, producer);
    }

    @Override
    public Disposable world(int layer, int z, WorldProducer producer) {
        check();
        if (producer == null || z < SortKey64.MIN_Z || z > SortKey64.MAX_Z) {
            throw new IllegalArgumentException("Expected a producer and signed 16-bit Z");
        }
        layer(layer);
        return add(new DrawingBatch.World(this, layer, z, producer));
    }

    @Override
    public Disposable beforeHud(ScreenProducer producer) {
        return register(BEFORE, producer);
    }

    @Override
    public Disposable afterHud(ScreenProducer producer) {
        return register(AFTER, producer);
    }

    @Override
    public Disposable represent(EntityRef target, Placement placement, WorldProducer producer) {
        check();
        if (placement == null || producer == null) {
            throw new IllegalArgumentException("Expected a placement and producer");
        }
        ((PixscapeApiImpl) engine.api()).requireDrawingTarget(target);
        if (groups == null) {
            groups = new EntityDrawings();
        }
        DrawingBatch.World batch = new DrawingBatch.World(this, 0, 0, producer);
        groups.register(batch, target, placement);
        return add(batch);
    }

    private Disposable register(int when, ScreenProducer producer) {
        check();
        if (producer == null) {
            throw new IllegalArgumentException("Expected a screen producer");
        }
        if (screen == null) {
            screen = new ScreenDrawingPass(engine.getMetricsBatch());
        }
        Disposable registration = add(new DrawingBatch.Screen(this, when, producer));
        screenRegistrations++;
        return registration;
    }

    private Disposable add(DrawingBatch batch) {
        if (boundary == null) {
            boundary = engine.getWorld().getSystem(RenderBuildDrawListSystem.class);
            offsets = new LayerParallaxDisplayOffsetResolver(engine.getLayerState(), camera);
            tag = engine.getCurrentSceneAtlasTag();
            shader = ShaderRegistry.indexOf(engine.getDefaultShaderName());
        }
        registrations.add(batch);
        return batch;
    }

    void remove(DrawingBatch batch) {
        if (batch.phase != WORLD) {
            screenRegistrations--;
            // A self-removing producer can still draw until its phase has been submitted.
            if (screenRegistrations == 0 && (active == null || active.phase == WORLD)) {
                screen = null;
            }
        }
        if (traversing) {
            removed = true;
        } else {
            registrations.removeValue(batch, true);
            release(batch);
        }
    }

    private void release(DrawingBatch batch) {
        if (batch instanceof DrawingBatch.World && ((DrawingBatch.World) batch).group != null) {
            groups.release((DrawingBatch.World) batch);
            if (groups.empty()) {
                groups = null;
            }
        }
        batch.release();
    }

    public void beginFrame() {
        check();
        limit = registrations.size;
        if (limit > 0) {
            width = Gdx.graphics.getWidth();
            height = Gdx.graphics.getHeight();
            platform.captureViewport();
            boundary.getDynamicEntityRenderState().drawings = groups;
            boundary.setFrameDrawing(this);
        }
        traversing = true;
    }

    /** Invoked once by list construction after the expert producers. */
    @Override
    public void run() {
        if (!traversing || phase != -1) {
            throw new IllegalStateException("Invalid world recording phase");
        }
        invoke(WORLD, null);
        EntityDrawings current = boundary.getDynamicEntityRenderState().drawings;
        if (current != null) {
            current.begin(engine.getVfxState().activeCount);
            invoke(WORLD, Placement.BEFORE);
            invoke(WORLD, Placement.REPLACE);
            invoke(WORLD, Placement.AFTER);
        }
    }

    public void screen(boolean after) {
        ScreenDrawingPass pass = screen;
        if (pass == null || limit == 0 || width <= 0 || height <= 0) {
            return;
        }
        pass.commands.clearFrame();
        try {
            invoke(after ? AFTER : BEFORE, null);
            if (pass.commands.activeCount != 0) {
                pass.submit(width, height, platform);
            }
        } finally {
            pass.commands.clearFrame();
            if (screenRegistrations == 0) {
                screen = null;
            }
        }
    }

    private void invoke(int when, Placement placement) {
        phase = when;
        for (int i = 0; i < limit; i++) {
            DrawingBatch batch = registrations.get(i);
            if (batch.phase != when || batch.disposed) {
                continue;
            }
            if (when == WORLD) {
                DrawingBatch.World world = (DrawingBatch.World) batch;
                if (world.placement != placement) {
                    continue;
                }
                if (placement == null ? !engine.getLayerState().enabled[batch.layer] : !groups.prepare(world, boundary)) {
                    continue;
                }
            }
            active = batch;
            try {
                batch.reset();
                batch.invoke();
                if (placement != null) {
                    groups.recorded((DrawingBatch.World) batch, engine.getVfxState().activeCount);
                }
            } finally {
                active = null;
            }
        }
    }

    void requireActive(DrawingBatch batch) {
        check();
        if (active != batch || phase != batch.phase) {
            throw new IllegalStateException("Batch used outside its drawing callback");
        }
    }

    @Override
    public Vector2 worldToScreen(int layer, float x, float y, Vector2 out) {
        check();
        if (active == null) {
            throw new IllegalStateException("Projection requires a drawing callback");
        }
        if (out == null || !Float.isFinite(x) || !Float.isFinite(y)) {
            throw new IllegalArgumentException("Expected a point and output vector");
        }
        layer(layer);
        offsets.resolveLayer(layer, out);
        x += out.x;
        y += out.y;
        float[] m = camera.combined.val;
        float cx = m[Matrix4.M00] * x + m[Matrix4.M01] * y + m[Matrix4.M03];
        float cy = m[Matrix4.M10] * x + m[Matrix4.M11] * y + m[Matrix4.M13];
        int[] viewport = platform.viewport;
        return out.set((viewport[0] + (cx + 1f) * .5f * viewport[2]) * width / Gdx.graphics.getBackBufferWidth(),
                (viewport[1] + (cy + 1f) * .5f * viewport[3]) * height / Gdx.graphics.getBackBufferHeight());
    }

    public void finishFrame() {
        if (limit != 0) {
            boundary.setFrameDrawing(null);
            if (groups != null) {
                boundary.getDynamicEntityRenderState().drawings = null;
                groups.finish();
            }
        }
        traversing = false;
        phase = -1;
        if (removed) {
            int kept = 0;
            for (int i = 0; i < registrations.size; i++) {
                DrawingBatch batch = registrations.get(i);
                if (batch.disposed) {
                    release(batch);
                } else {
                    registrations.set(kept++, batch);
                }
            }
            registrations.truncate(kept);
            removed = false;
        }
    }

    public void retire() {
        for (int i = 0; i < registrations.size; i++) {
            registrations.get(i).release();
        }
        registrations.clear();
        groups = null;
        boundary = null;
        screenRegistrations = 0;
        screen = null;
        offsets = null;
        camera = null;
        engine = null;
    }

    PixscapeEngine engine() {
        return engine;
    }

    String atlasTag() {
        return tag;
    }

    int shader() {
        return shader;
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    VfxRenderState commands() {
        return phase == WORLD ? engine.getVfxState() : screen.commands;
    }
}
