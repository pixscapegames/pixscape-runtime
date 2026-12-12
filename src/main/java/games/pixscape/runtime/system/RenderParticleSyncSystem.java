package games.pixscape.runtime.system;

import com.artemis.Aspect;
import com.artemis.BaseSystem;
import com.artemis.ComponentMapper;
import com.artemis.EntitySubscription;
import com.artemis.annotations.All;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntIntMap;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.IntSet;
import com.badlogic.gdx.utils.ObjectIntMap;
import com.badlogic.gdx.utils.ObjectSet;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.particle.*;
import games.pixscape.runtime.particle.ParticleEmitter.Particle;
import games.pixscape.runtime.profiling.ProfiledSystem;
import games.pixscape.runtime.profiling.SystemProfilePhases;
import games.pixscape.runtime.profiling.SystemProfiler;
import games.pixscape.runtime.profiling.SystemProfilers;
import games.pixscape.runtime.render.BlendMode;
import games.pixscape.runtime.render.RenderRepeatFlags;
import games.pixscape.runtime.render.SortKey64;
import games.pixscape.runtime.render.VfxRenderState;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.PhysicsService;
import games.pixscape.runtime.service.TextureRegistry;

/**
 * SOA version of particles: updates ParticleEffect and
 * injects each active particle Sprite into VfxRenderState.
 */
@All({ParticleEmitterComponent.class, TransformComponent.class})
public final class RenderParticleSyncSystem extends BaseSystem implements ProfiledSystem {

    private final OrthographicCamera camera;
    private final VfxRenderState vfxState;

    // perf cache: avoids TextureRegistry.handleOf(tex) for each particle
    private Texture lastTex = null;
    private int lastTexHandle = 0;

    // cache : entityId -> ParticleEffect
    private final IntMap<ParticleEffectPool.PooledEffect> effects = new IntMap<>();
    private final IntMap<String> effectPaths = new IntMap<>();
    private final IntMap<String> effectAtlasTags = new IntMap<>();
    private final IntIntMap appliedLooping = new IntIntMap();
    // Only explicit acquisitions before aspect insertion need this one-time capability check.
    private final IntSet pendingPreparedEffects = new IntSet();

    private ComponentMapper<ParticleEmitterComponent> mEmitter;
    private ComponentMapper<TransformComponent> mTransform;
    private ComponentMapper<VisibilityComponent> mVis;
    private ComponentMapper<EntityIndexComponent> mEntityIndex;
    private ComponentMapper<LayerComponent> mLayerIndex;
    private ComponentMapper<ParticleOverridesComponent> mOverrides;

    private EntitySubscription subscription;
    private EntitySubscription layerSubscription;
    private final IntIntMap layerVisibility = new IntIntMap();

    // default “material” params
    private final int defaultShaderIdx;
    private final AtlasRuntimeService atlasRuntimeService;
    private ParticleRuntimeAvailability particleAvailability;
    private SystemProfiler profiler = SystemProfilers.DISABLED;
    private transient Runnable layerVisitObserver;

    void setLayerVisitObserver(Runnable observer) {
        layerVisitObserver = observer;
    }

    public RenderParticleSyncSystem(VfxRenderState vfxState,
                                    OrthographicCamera camera,
                                    int defaultShaderIdx,
                                    AtlasRuntimeService atlasRuntimeService,
                                    FileHandle effectsRoot) {
        this.vfxState = vfxState;
        this.camera = camera;
        this.defaultShaderIdx = defaultShaderIdx;
        this.atlasRuntimeService = atlasRuntimeService;
        this.particleAvailability =
                new ParticleRuntimeAvailability(atlasRuntimeService, effectsRoot);
    }

    public void setEffectsRoot(FileHandle effectsRoot) {
        this.particleAvailability =
                new ParticleRuntimeAvailability(atlasRuntimeService, effectsRoot);
    }

    /**
     * Strictly prepares every authored and explicitly declared scene dependency.
     */
    public void prepareRuntimeAvailability(
            String defaultAtlasTag, Array<String> declaredEffectPaths) {
        prepareRuntimeAvailability(defaultAtlasTag, declaredEffectPaths, new ObjectIntMap<String>());
    }

    public void prepareRuntimeAvailability(String defaultAtlasTag, Array<String> declaredEffectPaths,
                                           ObjectIntMap<String> reserves) {
        prepareAuthoredParticles(reserves);
        if (declaredEffectPaths == null) return;
        for (int i = 0; i < declaredEffectPaths.size; i++) {
            String path = ParticleEffectPath.normalize(declaredEffectPaths.get(i));
            particleAvailability.prepare(defaultAtlasTag, path, reserves.get(path, 1));
        }
    }

    private void prepareAuthoredParticles(ObjectIntMap<String> reserves) {
        IntBag entities = subscription.getEntities();
        int[] data = entities.getData();
        for (int i = 0, n = entities.size(); i < n; i++) {
            ParticleEmitterComponent emitter = mEmitter.get(data[i]);
            if (emitter == null || emitter.effectPath == null
                    || emitter.effectPath.length() == 0) continue;
            String path = ParticleEffectPath.normalize(emitter.effectPath);
            particleAvailability.prepare(emitter.atlasTag, path, reserves.get(path, 1));
        }
    }

    ParticleRuntimeAvailability particleAvailability() {
        return particleAvailability;
    }

    /**
     * INTERNAL authoring-integration query for already prepared particle state.
     * This method never loads, prepares, mutates, or logs.
     */
    public boolean isPrepared(String atlasTag, String effectPath) {
        if (atlasTag == null || atlasTag.trim().length() == 0) return false;
        if (effectPath == null || effectPath.trim().length() == 0) return false;
        return particleAvailability.isPrepared(atlasTag, effectPath);
    }

    /**
     * Fails unless scene loading or an explicit authoring publication prepared this resource.
     */
    public void requirePrepared(String atlasTag, String effectPath) {
        if (!particleAvailability.isPrepared(atlasTag, effectPath)) {
            throw new IllegalStateException("Particle effect is unavailable: '"
                    + ParticleEffectPath.normalize(effectPath) + "' with atlas '"
                    + atlasTag + "'. Add it to Runtime Availability before scene loading.");
        }
    }

    /** INTERNAL synchronous native-access boundary; no file loading or World processing. */
    public ParticleEffect prepareEffect(int entityId) {
        ParticleEmitterComponent emitter = mEmitter.getSafe(entityId, null);
        TransformComponent transform = mTransform.getSafe(entityId, null);
        if (emitter == null || transform == null || !world.getEntityManager().isActive(entityId)) {
            throw new IllegalStateException("Particle/transform capability is missing for entityId=" + entityId);
        }
        ParticleEffectPool.PooledEffect effect = effects.get(entityId);
        if (effect == null || !matchesAuthoredEffect(entityId, emitter)) {
            requirePrepared(emitter.atlasTag, emitter.effectPath);
            effect = ensureEffect(entityId, emitter);
        }
        if (effect == null) {
            throw new IllegalStateException("Cannot realize prepared particle for entityId=" + entityId);
        }
        positionEffect(effect, transform);
        synchronizeLooping(entityId, effect, emitter.looping);
        if (!subscription.getActiveEntityIds().get(entityId)) {
            pendingPreparedEffects.add(entityId);
        }
        return effect;
    }

    private void releaseEffect(int entityId) {
        ParticleEffectPool.PooledEffect effect = effects.remove(entityId);
        effectPaths.remove(entityId);
        effectAtlasTags.remove(entityId);
        appliedLooping.remove(entityId, 0);
        if (effect != null) {
            effect.free();
        }
    }

    @Override
    protected void initialize() {
        subscription = world.getAspectSubscriptionManager().get(
                Aspect.all(ParticleEmitterComponent.class, TransformComponent.class)
        );
        layerSubscription = world.getAspectSubscriptionManager()
                .get(Aspect.all(LayerComponent.class).exclude(EntityIndexComponent.class));

        EntitySubscription.SubscriptionListener removalListener = new EntitySubscription.SubscriptionListener() {
            @Override
            public void inserted(IntBag entities) {
                // Resources are prepared before READY or by an explicit authoring publication.
            }

            @Override
            public void removed(IntBag entities) {
                int[] data = entities.getData();
                for (int i = 0, n = entities.size(); i < n; i++) {
                    int e = data[i];
                    releaseEffect(e);
                }
            }
        };
        subscription.addSubscriptionListener(removalListener);
        // Aspect.all reports deletions even for entities created and deleted before insertion.
        world.getAspectSubscriptionManager().get(Aspect.all()).addSubscriptionListener(removalListener);
    }

    @Override
    protected void processSystem() {
        if (profiler.enabled()) {
            long startNs = profiler.begin(SystemProfilePhases.RENDER_PARTICLE_SYNC);
            try {
                processSystemInternal();
            } finally {
                profiler.end(SystemProfilePhases.RENDER_PARTICLE_SYNC, startNs);
            }
            return;
        }

        processSystemInternal();
    }

    private void processSystemInternal() {
        // A caller can remove capability again before the first aspect synchronization.
        for (IntSet.IntSetIterator ids = pendingPreparedEffects.iterator(); ids.hasNext;) {
            int id = ids.next();
            if (!mEmitter.has(id) || !mTransform.has(id)) {
                releaseEffect(id);
            }
        }
        pendingPreparedEffects.clear();
        float dt = world.getDelta();

        vfxState.clearFrame();

        IntBag bag = subscription.getEntities();
        int[] data = bag.getData();
        int count = bag.size();
        if (count == 0) return;
        refreshLayerVisibility();

        for (int i = 0; i < count; i++) {
            int e = data[i];

            ParticleEmitterComponent comp = mEmitter.get(e);
            TransformComponent t = mTransform.get(e);
            if (comp == null || t == null) continue;

            ParticleEffectPool.PooledEffect fx = effects.get(e);
            if (fx != null) {
                fx = ensureEffect(e, comp);
            }

            synchronizeLooping(e, fx, comp.looping);

            if (mVis != null && mVis.has(e) && !mVis.get(e).isVisible()) {
                continue;
            }
            if (!isLayerVisible(e)) continue;

            ParticleOverridesComponent ov = (mOverrides != null) ? mOverrides.getSafe(e, null) : null;

            if (fx == null) {
                fx = ensureEffect(e, comp);
                if (fx == null) {
                    continue;
                }
            }

            positionEffect(fx, t);

            if (comp.restartRequested) {
                applyLooping(e, fx, comp.looping);
                fx.reset(true, true);
                comp.restartRequested = false;
            }
            if (comp.playRequested) {
                applyLooping(e, fx, comp.looping);
                fx.start();
                comp.playRequested = false;
            }
            if (comp.completionRequested) {
                fx.allowCompletion();
                comp.completionRequested = false;
            }
            if (comp.paused) {
                continue;
            }

            // simulation
            fx.update(dt);

            if (comp.autoRemoveWhenComplete && fx.isComplete()) {
                effects.remove(e);
                effectPaths.remove(e);
                effectAtlasTags.remove(e);
                appliedLooping.remove(e, 0);
                fx.free();
                PhysicsService.deleteEntityAndDependentJoints(world, e);
                continue;
            }

            // culling effect-level : bounding box vs camera
            if (!isEffectVisible(fx)) {
                continue;
            }

            // enabled=false => the effect lives but nothing is rendered
            if (ov != null && !ov.enabled) {
                continue;
            }

            // inject all active particles into the frame-local VFX SOA.
            int layerIndex = resolveLayerIndex(e);
            int zIndex = resolveZIndex(e);
            collectEffect(fx, layerIndex, zIndex, e, ov, comp.ignoreAmbientLighting);
        }
    }

    // ------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------

    static void positionEffect(ParticleEffect fx, TransformComponent transform) {
        fx.setPosition(transform.x, transform.y);
    }

    private boolean matchesAuthoredEffect(int entityId, ParticleEmitterComponent emitter) {
        return normalized(emitter.effectPath).equals(effectPaths.get(entityId))
                && normalized(emitter.atlasTag).equals(effectAtlasTags.get(entityId));
    }

    private static String normalized(String value) {
        return value != null ? value : "";
    }

    private ParticleEffectPool.PooledEffect ensureEffect(int entityId, ParticleEmitterComponent emitter) {
        ParticleEffectPool.PooledEffect previous = effects.get(entityId);
        if (previous != null && matchesAuthoredEffect(entityId, emitter)) {
            return previous;
        }
        ParticleEffectPool.PooledEffect replacement = createEffect(emitter);
        if (replacement == null) {
            return previous;
        }
        boolean preservePlaying = previous != null && !emitter.paused && !previous.isComplete();
        applyLooping(entityId, replacement, emitter.looping);
        if (emitter.autoStart) {
            replacement.start();
        }
        effects.put(entityId, replacement);
        effectPaths.put(entityId, normalized(emitter.effectPath));
        effectAtlasTags.put(entityId, normalized(emitter.atlasTag));
        if (preservePlaying) {
            emitter.playRequested = true;
        }
        if (previous != null) {
            previous.free();
        }
        return replacement;
    }

    private ParticleEffectPool.PooledEffect createEffect(ParticleEmitterComponent emitter) {
        if (emitter.effectPath == null || emitter.effectPath.isEmpty()) return null;

        if (atlasRuntimeService == null ||
                emitter.atlasTag == null ||
                emitter.atlasTag.isEmpty()) {
            return null;
        }
        if (!particleAvailability.isPrepared(emitter.atlasTag, emitter.effectPath)) return null;
        return particleAvailability.obtain(emitter.atlasTag, emitter.effectPath);
    }

    private void synchronizeLooping(int entityId, ParticleEffect fx, boolean looping) {
        if (fx == null || appliedLooping.get(entityId, -1) == (looping ? 1 : 0)) return;
        applyLooping(entityId, fx, looping);
    }

    private void applyLooping(int entityId, ParticleEffect fx, boolean looping) {
        if (fx == null) return;
        Array<ParticleEmitter> emitters = fx.getEmitters();
        for (int i = 0, n = emitters.size; i < n; i++) {
            ParticleEmitter emitter = emitters.get(i);
            if (emitter != null) {
                emitter.setContinuous(looping);
            }
        }
        appliedLooping.put(entityId, looping ? 1 : 0);
    }

    private boolean isEffectVisible(ParticleEffect fx) {
        BoundingBox box = fx.getBoundingBox();
        if (!box.isValid()) return false;

        float halfW = camera.viewportWidth * 0.5f * camera.zoom;
        float halfH = camera.viewportHeight * 0.5f * camera.zoom;
        float camX = camera.position.x;
        float camY = camera.position.y;

        float viewMinX = camX - halfW;
        float viewMaxX = camX + halfW;
        float viewMinY = camY - halfH;
        float viewMaxY = camY + halfH;

        float minX = box.min.x;
        float maxX = box.max.x;
        float minY = box.min.y;
        float maxY = box.max.y;

        boolean overlapX = maxX >= viewMinX && minX <= viewMaxX;
        boolean overlapY = maxY >= viewMinY && minY <= viewMaxY;

        return overlapX && overlapY;
    }

    /**
     * Invalidates particle instances and prepared pools without preparing resources.
     */
    public void invalidateAllEffects() {
        pendingPreparedEffects.clear();
        for (IntMap.Entries<ParticleEffectPool.PooledEffect> it = effects.entries(); it.hasNext(); ) {
            IntMap.Entry<ParticleEffectPool.PooledEffect> entry = it.next();
            ParticleEffectPool.PooledEffect fx = entry.value;
            if (fx != null) {
                fx.free();
            }
        }

        effects.clear();
        effectPaths.clear();
        effectAtlasTags.clear();
        appliedLooping.clear();
        particleAvailability.clear();
        lastTex = null;
        lastTexHandle = 0;
    }

    /**
     * INTERNAL authoring publication boundary. Rebinds pools and existing effects without
     * restarting emitters, advancing simulation, or changing their live particle storage.
     */
    public void rebindAtlas(String atlasTag, Array<String> declaredEffectPaths) {
        if (atlasRuntimeService.getAtlas(atlasTag) == null) {
            return;
        }
        ObjectSet<String> required = new ObjectSet<String>();
        IntBag entities = subscription.getEntities();
        for (int i = 0; i < entities.size(); i++) {
            ParticleEmitterComponent emitter = mEmitter.get(entities.get(i));
            if (atlasTag.equals(emitter.atlasTag) && emitter.effectPath != null && !emitter.effectPath.isEmpty()) {
                required.add(ParticleEffectPath.normalize(emitter.effectPath));
            }
        }
        if (declaredEffectPaths != null) {
            for (String path : declaredEffectPaths) {
                required.add(ParticleEffectPath.normalize(path));
            }
        }
        particleAvailability.rebindAtlas(atlasTag, required);
        for (IntMap.Entry<ParticleEffectPool.PooledEffect> entry : effects) {
            if (atlasTag.equals(effectAtlasTags.get(entry.key))) {
                entry.value.loadEmitterImages(atlasRuntimeService.getAtlas(atlasTag));
            }
        }
        lastTex = null;
        lastTexHandle = 0;
    }

    /** INTERNAL authoring boundary: transfers a live standalone preview without restarting it. */
    public void adoptAtlasEffect(int entityId, ParticleEffectPool.PooledEffect effect) {
        ParticleEmitterComponent emitter = mEmitter.getSafe(entityId, null);
        if (emitter == null || effect == null) {
            throw new IllegalArgumentException("A live particle emitter and effect are required.");
        }
        requirePrepared(emitter.atlasTag, emitter.effectPath);
        effect.loadEmitterImages(atlasRuntimeService.getAtlas(emitter.atlasTag));
        ParticleEffectPool.PooledEffect previous = effects.put(entityId, effect);
        if (previous != null && previous != effect) {
            previous.free();
        }
        effectPaths.put(entityId, normalized(emitter.effectPath));
        effectAtlasTags.put(entityId, normalized(emitter.atlasTag));
        applyLooping(entityId, effect, emitter.looping);
        lastTex = null;
        lastTexHandle = 0;
    }

    private void collectEffect(ParticleEffect fx,
                               int layerIndex,
                               int zIndex,
                               int sourceEmitter,
                               ParticleOverridesComponent ov,
                               boolean ignoreAmbientLighting) {
        Array<ParticleEmitter> emitters = fx.getEmitters();
        for (int ei = 0, en = emitters.size; ei < en; ei++) {
            ParticleEmitter emitter = emitters.get(ei);

            int blendId;
            if (emitter.isPremultipliedAlpha()) {
                blendId = BlendMode.PREMULT_ALPHA.id;
            } else if (emitter.isAdditive()) {
                blendId = BlendMode.ADDITIVE_ALPHA.id;
            } else {
                blendId = BlendMode.ALPHA.id;
            }

            Particle[] particles = emitter.getParticles();
            boolean[] active = emitter.getActiveArray();
            if (particles == null || active == null) continue;

            int cap = emitter.getCapacity();
            for (int pi = 0; pi < cap; pi++) {
                if (!active[pi]) continue;
                Particle p = particles[pi];
                if (p == null) continue;

                pushParticle(p, blendId, layerIndex, zIndex, sourceEmitter, ov, ignoreAmbientLighting);
            }
        }
    }

    private void pushParticle(Sprite sprite,
                              int blendId,
                              int layerIndex,
                              int zIndex,
                              int sourceEmitter,
                              ParticleOverridesComponent ov,
                              boolean ignoreAmbientLighting) {
        float[] v = sprite.getVertices();

        float x1 = v[Batch.X1], y1 = v[Batch.Y1], u1 = v[Batch.U1], vv1 = v[Batch.V1];
        float x2 = v[Batch.X2], y2 = v[Batch.Y2], u2 = v[Batch.U2], vv2 = v[Batch.V2];
        float x3 = v[Batch.X3], y3 = v[Batch.Y3], u3 = v[Batch.U3], vv3 = v[Batch.V3];
        float x4 = v[Batch.X4], y4 = v[Batch.Y4], u4 = v[Batch.U4], vv4 = v[Batch.V4];

        float sizeMul = 1f;
        float alphaMul = 1f;
        int tintRgba = -1;

        if (ov != null) {
            sizeMul = ov.sizeMul;
            alphaMul = ov.alphaMul;
            tintRgba = ov.tintRgba;
        }

        // positions (+ sizeMul around the center)
        if (sizeMul != 1f) {
            float cx = (x1 + x2 + x3 + x4) * 0.25f;
            float cy = (y1 + y2 + y3 + y4) * 0.25f;

            x1 = cx + (x1 - cx) * sizeMul;
            y1 = cy + (y1 - cy) * sizeMul;
            x2 = cx + (x2 - cx) * sizeMul;
            y2 = cy + (y2 - cy) * sizeMul;
            x3 = cx + (x3 - cx) * sizeMul;
            y3 = cy + (y3 - cy) * sizeMul;
            x4 = cx + (x4 - cx) * sizeMul;
            y4 = cy + (y4 - cy) * sizeMul;
        }

        // UV rect
        float uMin = Math.min(Math.min(u1, u2), Math.min(u3, u4));
        float uMax = Math.max(Math.max(u1, u2), Math.max(u3, u4));
        float vMin = Math.min(Math.min(vv1, vv2), Math.min(vv3, vv4));
        float vMax = Math.max(Math.max(vv1, vv2), Math.max(vv3, vv4));

        // color (spriteColor * tintRgba), then alphaMul
        Color col = sprite.getColor();
        float r = col.r, g = col.g, b = col.b, a = col.a;

        if (tintRgba != -1) {
            float tr = ((tintRgba >>> 24) & 0xff) / 255f;
            float tg = ((tintRgba >>> 16) & 0xff) / 255f;
            float tb = ((tintRgba >>> 8) & 0xff) / 255f;
            float ta = (tintRgba & 0xff) / 255f;
            r *= tr;
            g *= tg;
            b *= tb;
            a *= ta;
        }
        if (alphaMul != 1f) a *= alphaMul;

        // clamp
        if (r < 0f) r = 0f;
        else if (r > 1f) r = 1f;
        if (g < 0f) g = 0f;
        else if (g > 1f) g = 1f;
        if (b < 0f) b = 0f;
        else if (b > 1f) b = 1f;
        if (a < 0f) a = 0f;
        else if (a > 1f) a = 1f;

        float colorPacked = Color.toFloatBits(r, g, b, a);

        // --- material / texture array ---
        Texture tex = sprite.getTexture();
        int texHandle;
        if (tex == lastTex) {
            texHandle = lastTexHandle;
        } else {
            texHandle = TextureRegistry.handleOf(tex);
            lastTex = tex;
            lastTexHandle = texHandle;
        }

        // sort
        int runtimeOrder = vfxState.activeCount & ((1 << SortKey64.TIE_BITS) - 1);

        long sortKey = SortKey64.packForBlend(
                defaultShaderIdx,
                blendId,
                texHandle,
                layerIndex,
                zIndex,
                runtimeOrder
        );

        int slot = vfxState.addParticleQuad(
                texHandle,
                defaultShaderIdx,
                blendId,
                layerIndex,
                zIndex,
                0,
                0,
                sortKey,
                x1,
                y1,
                x2,
                y2,
                x3,
                y3,
                x4,
                y4,
                uMin,
                vMin,
                uMax,
                vMax,
                colorPacked,
                RenderRepeatFlags.NONE,
                sourceEmitter
        );
        vfxState.ignoreAmbientLighting[slot] = ignoreAmbientLighting;
    }

    private int resolveLayerIndex(int entityId) {
        EntityIndexComponent index = mEntityIndex.getSafe(entityId, null);
        return index != null ? index.getLayerIndex() : 0;
    }

    boolean isLayerVisible(int entityId) {
        EntityIndexComponent index = mEntityIndex.getSafe(entityId, null);
        if (index == null) return true;

        int layerIndex = index.getLayerIndex();
        return layerVisibility.get(layerIndex, 1) == 1;
    }

    private int resolveZIndex(int entityId) {
        EntityIndexComponent index = mEntityIndex.getSafe(entityId, null);
        return index != null ? index.getZIndex() : 0;
    }

    private void refreshLayerVisibility() {
        layerVisibility.clear();
        IntBag bag = layerSubscription.getEntities();
        int[] data = bag.getData();
        for (int i = 0, n = bag.size(); i < n; i++) {
            int e = data[i];
            LayerComponent li = mLayerIndex.getSafe(e, null);
            if (layerVisitObserver != null) layerVisitObserver.run();
            if (li == null) continue;
            VisibilityComponent vis = mVis.getSafe(e, null);
            boolean visible = (vis == null) || vis.isVisible();
            layerVisibility.put(li.layerIndex, visible ? 1 : 0);
        }
    }

    @Override
    public void setSystemProfiler(SystemProfiler profiler) {
        this.profiler = SystemProfilers.orDisabled(profiler);
    }
}
