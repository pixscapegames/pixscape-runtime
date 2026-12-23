package games.pixscape.runtime.service;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import games.pixscape.runtime.api.CoordinatesAPI;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import games.pixscape.runtime.api.AssetRegionRef;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.api.Quad;
import games.pixscape.runtime.api.RenderAPI;
import games.pixscape.runtime.api.SpatialActorDef;
import games.pixscape.runtime.engine.PixscapeEngine;
import games.pixscape.runtime.particle.ParticleCopies;
import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.particle.ParticleEmitter.Particle;
import games.pixscape.runtime.render.LayerParallaxDisplayOffsetResolver;
import games.pixscape.runtime.render.SortKey64;
import games.pixscape.runtime.render.VfxRenderState;
import games.pixscape.runtime.system.RenderBuildDrawListSystem;
import games.pixscape.runtime.system.RenderParticleSyncSystem;
import games.pixscape.runtime.system.ScreenDrawingPass;

import java.util.function.BooleanSupplier;

/** INTERNAL. One lifetime per READY scene. No GPU work or recording buffers while unused. */
public final class SceneDrawing implements RenderAPI, Runnable {
    static final int WORLD = 0, BEFORE = 1, AFTER = 2;
    private final SceneCoordinates coordinates = new SceneCoordinates(this);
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
    private int removed;
    private int limit;
    private int phase = -1;
    private int width, height;
    private String tag;
    private int shader;

    private ParticleCopies copies;
    private float[] particleScratch;
    private BooleanSupplier outsideLoad;

    public SceneDrawing(PixscapeEngine engine, OrthographicCamera camera, BooleanSupplier outsideLoad) {
        this.outsideLoad = outsideLoad;
        this.camera = camera;
        this.engine = engine;
    }

    /** INTERNAL. Use the same thread, frame boundary and identity checks as drawing. */
    public Pixmap copyPixels(AssetRegionRef region) {
        check();
        if (traversing || !outsideLoad.getAsBoolean()) {
            throw new IllegalStateException("Pixel extraction requires a READY scene outside rendering");
        }
        String atlas = engine.getCurrentSceneAtlasTag();
        AtlasRegionMetadata frame = AtlasAssetBinding.resolveFrame(engine.getAtlasRuntimeService(), atlas, region);
        return RegionPixels.extract(atlas, frame);
    }

    private void idle() {
        check();
        if (traversing || !outsideLoad.getAsBoolean()) {
            throw new IllegalStateException("Particle copies require a READY scene outside rendering");
        }
    }

    public ParticleEffect acquire(Object owner, String name) {
        idle();
        if (copies == null) {
            RenderParticleSyncSystem system = engine.getWorld().getSystem(RenderParticleSyncSystem.class);
            if (system == null) {
                throw new IllegalStateException("No prepared particle system");
            }
            tag = engine.getCurrentSceneAtlasTag();
            copies = system.applicationCopies(tag, owner);
            particleScratch = new float[Quad.FLOATS];
        }
        return copies.acquire(name);
    }

    public ParticleCopies particles() {
        check();
        if (copies == null) {
            throw new IllegalArgumentException("Expected a particle from this scene");
        }
        return copies;
    }

    public void release(ParticleEffect effect) {
        idle();
        particles().release(effect);
    }

    public AssetRegionRef copyQuad(Particle particle, Quad out) {
        idle();
        if (out == null) {
            throw new IllegalArgumentException("Expected an output quad");
        }
        AtlasRegionMetadata frame = particles().frame(particle);
        if (frame.groupId == 0) {
            throw new IllegalStateException("Particle image has no public asset identity");
        }
        AtlasAssetBinding binding = engine.getAtlasRuntimeService().resolveBinding(
                frame.groupId, tag);
        if (binding == null || binding.frameAt(frame.ordinal) != frame) {
            throw new IllegalStateException("Particle image is no longer published");
        }
        QuadRegionMath.fromAtlas(frame, particle.getVertices(), 0, out, particleScratch);
        return binding.reference(frame.ordinal);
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
        // Reclaim at least half the array per scan. Never disturb the frozen traversal.
        if (!traversing && removed > 0 && removed >= registrations.size - removed) {
            compact();
        }
        batch.registration = registrations.size;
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
        removed++;
        if (!traversing) {
            registrations.set(batch.registration, null);
            release(batch);
            if (removed == registrations.size) {
                registrations.clear();
                removed = 0;
            }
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
            if (current.actorCount > 0) {
                invokeActors();
            }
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
            if (batch == null || batch.phase != when || batch.disposed || batch instanceof JavaActor) {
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
            record(batch, placement != null);
        }
    }

    private long nextSerial;

    boolean rendering() {
        return traversing;
    }

    boolean invoking(JavaActor actor) {
        return active == actor;
    }

    @Override
    public Actor actor(SpatialActorDef def, ActorProducer producer) {
        check();
        if (def == null || producer == null || def.layer() < 0 || def.radius() <= 0 || def.width() <= 0) {
            throw new IllegalArgumentException("Expected a complete Spatial actor definition and producer");
        }
        ((PixscapeApiImpl) engine.api()).requireGameObjectSpawnLayer(def.layer(), true);
        if (nextSerial == Long.MAX_VALUE) {
            throw new IllegalStateException("Spatial actor sequence exhausted");
        }
        ActorData data = new ActorData(def, nextSerial + 1);
        JavaActor actor = new JavaActor(this, def.z(), data, producer);
        if (groups == null) {
            groups = new EntityDrawings();
        }
        groups.registerActor(actor);
        add(actor);
        nextSerial = data.serial;
        return actor;
    }

    private void invokeActors() {
        for (int i = 0; i < limit; i++) {
            DrawingBatch batch = registrations.get(i);
            if (!(batch instanceof JavaActor) || batch.disposed) {
                continue;
            }
            JavaActor actor = (JavaActor) batch;
            if (engine.getLayerState().enabled[actor.layer]) {
                offsets.resolveLayer(actor.layer, actor.data.offset);
                groups.activate(actor);
                record(actor, true);
            }
        }
    }

    private void record(DrawingBatch batch, boolean grouped) {
        active = batch;
        try {
            batch.reset();
            batch.invoke();
            if (grouped) {
                groups.recorded((DrawingBatch.World) batch, engine.getVfxState().activeCount);
            }
        } finally {
            active = null;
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
        if (!coordinates.worldToScreen(layer, x, y, out)) {
            throw new IllegalStateException("World viewport unavailable");
        }
        return out;
    }

    /** INTERNAL scene-scoped coordinate facade. */
    public CoordinatesAPI coordinates() {
        return coordinates;
    }

    OrthographicCamera camera() {
        return camera;
    }

    int[] worldViewport(int layer, Vector2 offset) {
        if (active != null) {
            layer(layer);
            offsets.resolveLayer(layer, offset);
        } else {
            engine.api().layers().cameraCenter(layer, offset);
            offset.set(camera.position.x - offset.x, camera.position.y - offset.y);
            platform.captureViewport();
        }
        return platform.viewport;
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
        if (removed > 0) {
            compact();
        }
    }

    private void compact() {
        int kept = 0;
        for (int i = 0; i < registrations.size; i++) {
            DrawingBatch batch = registrations.get(i);
            if (batch == null) {
                continue;
            }
            if (batch.disposed) {
                release(batch);
            } else {
                batch.registration = kept;
                registrations.set(kept++, batch);
            }
        }
        registrations.truncate(kept);
        removed = 0;
    }

    public void retire() {
        if (copies != null) {
            copies.retire();
            copies = null;
            particleScratch = null;
        }
        for (int i = 0; i < registrations.size; i++) {
            if (registrations.get(i) != null) {
                registrations.get(i).release();
            }
        }
        registrations.clear();
        groups = null;
        boundary = null;
        screenRegistrations = 0;
        screen = null;
        offsets = null;
        camera = null;
        engine = null;
        outsideLoad = null;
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
