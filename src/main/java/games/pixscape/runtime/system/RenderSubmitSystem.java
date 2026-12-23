package games.pixscape.runtime.system;

import com.artemis.BaseSystem;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.ObjectIntMap;
import com.badlogic.gdx.utils.ObjectMap;
import games.pixscape.runtime.render.WorldRenderView;
import games.pixscape.runtime.component.ShaderParamsComponent;
import games.pixscape.runtime.profiling.ProfiledSystem;
import games.pixscape.runtime.profiling.SystemProfilePhases;
import games.pixscape.runtime.profiling.SystemProfiler;
import games.pixscape.runtime.profiling.SystemProfilers;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.batch.MetricsBatch;
import games.pixscape.runtime.render.batch.MultiTextureMeshBatch;
import games.pixscape.runtime.render.batch.TextureArrayMeshBatch;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.render.batch.performance.RenderStatsSink;
import games.pixscape.runtime.render.lighting.LightingSurface;
import games.pixscape.runtime.service.ShaderRegistry;
import games.pixscape.runtime.service.AtlasRuntimeService.TextureArrayBundle;

public final class RenderSubmitSystem extends BaseSystem implements ProfiledSystem, AmbientContributionRenderer.MaterialReplay {
    private static final int MAX_REPEAT_DRAWS_PER_SLOT = 1024;
    private static final float AXIS_EPSILON = 0.0001f;

    private final LayerStateSOA layerState;
    private final FrameRenderQueue frameQueue;
    private final OrthographicCamera cam;
    private float ambientMulR;
    private float ambientMulG;
    private float ambientMulB;

    private final MetricsBatch metricsBatch;
    private final RenderStats stats;
    private final RenderStatsSink statsSink;
    private final ShaderMode fallbackShaderMode;
    private WorldLightComposition composition;
    private AmbientContributionRenderer ambientContribution;
    private games.pixscape.runtime.render.lighting.LightingRenderer lighting;
    private games.pixscape.runtime.render.lighting.ForwardLightingRenderer forward;
    private final boolean preferForward;
    private boolean forwardEffective;
    private int preparedSurfaceRevision = -1;
    private int batchRegistryRevision = -1;
    private boolean preparedNormalMaps;
    private final DirectWorldPass direct = new DirectWorldPass();
    private final LightingGeometrySystem.ShadowPreparation framePreparation = this::prepareLightingFrame;
    private LightParameterBinding lightParameters;
    private float time = 0f;
    private boolean useNormalMaps = true;

    /**
     * Configure before prepareComposition, never during submission.
     */
    public void setUseNormalMaps(boolean enabled) {
        useNormalMaps = enabled;
    }

    private SystemProfiler profiler = SystemProfilers.DISABLED;
    private final int[] repeatRange = new int[4];

    private final ObjectMap<ShaderProgram, ObjectIntMap<String>> uniformLocationCache = new ObjectMap<>();

    public RenderSubmitSystem(LayerStateSOA layerState,
                              FrameRenderQueue frameQueue,
                              OrthographicCamera cam,
                              float ambientMulR,
                              float ambientMulG,
                              float ambientMulB,
                              MetricsBatch batch,
                              RenderStats stats,
                              RenderStatsSink statsSink) {
        this(layerState, frameQueue, cam, ambientMulR, ambientMulG, ambientMulB, batch, stats, statsSink, false);
    }

    public RenderSubmitSystem(LayerStateSOA layerState, FrameRenderQueue frameQueue, OrthographicCamera cam,
                              float ambientMulR, float ambientMulG, float ambientMulB, MetricsBatch batch,
                              RenderStats stats, RenderStatsSink statsSink, boolean forwardLighting) {
        this.preferForward = forwardLighting;
        this.layerState = layerState;
        this.frameQueue = frameQueue;
        this.cam = cam;
        this.ambientMulR = ambientMulR;
        this.ambientMulG = ambientMulG;
        this.ambientMulB = ambientMulB;
        this.metricsBatch = batch;
        this.stats = stats;
        this.statsSink = statsSink;
        this.fallbackShaderMode = resolveFallbackShaderMode(batch);
    }

    /**
     * INTERNAL engine propagation; consumes final frame values without resource/geometry work.
     */
    public void setAmbientLight(float r, float g, float b) {
        ambientMulR = r;
        ambientMulG = g;
        ambientMulB = b;
    }

    private static ShaderMode resolveFallbackShaderMode(MetricsBatch batch) {
        if (batch instanceof TextureArrayMeshBatch) {
            return ShaderMode.TEXTURE_ARRAY;
        } else if (batch instanceof MultiTextureMeshBatch) {
            return ShaderMode.MULTI_TEXTURE;
        } else {
            return ShaderMode.TEXTURE_2D;
        }
    }

    private WorldRenderView repeatView = new WorldRenderView();
    private boolean sharedView;

    @Override
    protected void initialize() {
        CullingSystem culling = world.getSystem(CullingSystem.class);
        if (culling != null) {
            repeatView = culling.frameView();
            sharedView = true;
        }
    }

    @Override
    protected void begin() {
        time += world.getDelta();
        cam.update();
    }

    @Override
    protected void processSystem() {
        if (profiler.enabled()) {
            long startNs = profiler.begin(SystemProfilePhases.RENDER_SUBMIT);
            try {
                render();
            } finally {
                profiler.end(SystemProfilePhases.RENDER_SUBMIT, startNs);
            }
        } else {
            render();
        }
    }

    @Override
    protected void end() {
        statsSink.accumulate(stats, Gdx.graphics.getDeltaTime());
    }

    /**
     * Existing setup/viewport boundary. Off performs no lighting preparation.
     */
    public void prepareComposition() {
        if (batchRegistryRevision != ShaderRegistry.surfaceRevision()) {
            metricsBatch.abort();
            batchRegistryRevision = ShaderRegistry.surfaceRevision();
        }
        if (!frameQueue.lightingEnabled) return;
        if (lighting == null || preparedSurfaceRevision != ShaderRegistry.surfaceRevision() || preparedNormalMaps != useNormalMaps)
            replaceLightingResources(preferForward && games.pixscape.runtime.render.lighting.ActiveLights.count(world) > 0);
        prepareSelectedResources();
    }

    /**
     * Activation is a cold boundary: edits made while Off may change the effective renderer.
     */
    public void prepareLightingActivation() {
        boolean selected = preferForward && games.pixscape.runtime.render.lighting.ActiveLights.count(world) > 0;
        if (lighting != null && selected != forwardEffective) replaceLightingResources(selected);
        prepareComposition();
    }

    private void replaceLightingResources(boolean selectForward) {
        WorldLightComposition nextComposition = selectForward ? null : new WorldLightComposition();
        games.pixscape.runtime.render.lighting.LightingRenderer nextLighting = metricsBatch instanceof MultiTextureMeshBatch
                ? new games.pixscape.runtime.render.lighting.LightingRenderer()
                : new games.pixscape.runtime.render.lighting.LightingRenderer(
                        () -> metricsBatch instanceof TextureArrayMeshBatch ? ((TextureArrayMeshBatch) metricsBatch).getBundle() : null, false);
        AmbientContributionRenderer nextAmbient = selectForward ? null : new AmbientContributionRenderer(nextLighting);
        games.pixscape.runtime.render.lighting.ForwardLightingRenderer nextForward = selectForward ? new games.pixscape.runtime.render.lighting.ForwardLightingRenderer() : null;
        direct.begin();
        try {
            nextLighting.setUseNormalMaps(useNormalMaps);
            if (selectForward) {
                if (!(metricsBatch instanceof TextureArrayMeshBatch))
                    throw new IllegalArgumentException("Forward lighting requires the color texture-array batch");
                nextForward.setUseNormalMaps(useNormalMaps);
                nextForward.prepare(world, ((TextureArrayMeshBatch) metricsBatch).getBundle());
                nextLighting.prepareShadows(world);
            } else {
                nextComposition.prepare();
                nextAmbient.prepare();
                nextLighting.prepare(world, nextComposition);
            }
        } catch (RuntimeException | Error failure) {
            nextLighting.dispose();
            if (nextForward != null) nextForward.dispose();
            if (nextComposition != null) nextComposition.dispose();
            if (nextAmbient != null) nextAmbient.dispose();
            LightingGeometrySystem geometry = world.getSystem(LightingGeometrySystem.class);
            if (geometry != null) geometry.setShadowPreparation(lighting == null ? null : framePreparation);
            throw failure;
        } finally {
            direct.end();
        }
        disposeLightingResources();
        composition = nextComposition;
        ambientContribution = nextAmbient;
        lighting = nextLighting;
        forward = nextForward;
        forwardEffective = selectForward;
        preparedNormalMaps = useNormalMaps;
        preparedSurfaceRevision = ShaderRegistry.surfaceRevision();
        if (lightParameters == null) lightParameters = new LightParameterBinding(world);
        LightingGeometrySystem geometry = world.getSystem(LightingGeometrySystem.class);
        if (geometry != null) geometry.setShadowPreparation(framePreparation);
    }

    private void prepareSelectedResources() {
        if (forwardEffective) {
            forward.prepare(world, ((TextureArrayMeshBatch) metricsBatch).getBundle());
            lighting.prepareShadows(world);
        } else {
            composition.prepare();
            ambientContribution.prepare();
            lighting.prepare(world, composition);
        }
        LightingGeometrySystem geometry = world.getSystem(LightingGeometrySystem.class);
        if (geometry != null) geometry.setShadowPreparation(framePreparation);
    }

    /**
     * Uses the already published light set; no second World traversal per frame.
     */
    private void prepareLightingFrame(games.pixscape.runtime.render.lighting.LightingFrame frame) {
        boolean selected = preferForward && frame.lights.size > 0;
        if (selected != forwardEffective) replaceLightingResources(selected);
        lighting.prepareFrame(frame);
    }

    private void disposeLightingResources() {
        if (ambientContribution != null) ambientContribution.dispose();
        if (lighting != null) lighting.dispose();
        if (composition != null) composition.dispose();
        if (forward != null) forward.dispose();
    }

    public boolean isForwardEffective() {
        return frameQueue.lightingEnabled && forwardEffective;
    }

    public games.pixscape.runtime.render.lighting.ForwardLightingRenderer forwardRenderer() {
        return forward;
    }

    public games.pixscape.runtime.render.lighting.LightingRenderer lightingRenderer() {
        return lighting;
    }

    @Override
    protected void dispose() {
        disposeLightingResources();
    }

    private void checkNativeQueue() {
        TextureArrayBundle bundle = metricsBatch instanceof TextureArrayMeshBatch
                ? ((TextureArrayMeshBatch) metricsBatch).getBundle() : null;
        if (bundle == null || !bundle.nativePages()) {
            frameQueue.requirePublication(null);
            return;
        }
        frameQueue.requirePublication(bundle.publicationToken());
        // Move color admission ahead of the first draw, including all multipass replays.
        for (int i = 0; i < frameQueue.size; i++) {
            int handle = frameQueue.textureHandle[i];
            if (handle != 0) {
                bundle.requireColor(handle);
            }
            if (frameQueue.lightingEnabled && useNormalMaps && !forwardEffective) {
                LightingSurface surface = frameQueue.sourceDomain[i] == FrameRenderQueue.SOURCE_TILED
                        ? frameQueue.lighting.tiles.get(frameQueue.sourceSlot[i])
                        : frameQueue.lighting.entities.get(frameQueue.sourceEntity[i]);
                if (surface != null && surface.normalMap != null) {
                    bundle.normalLayer(surface.normalMap.textureHandle);
                }
            }
        }
    }

    void render() {
        checkNativeQueue();
        if (!frameQueue.lightingEnabled) {
            stats.forwardLighting = false;
            direct.begin();
            try {
                renderPass(LightCompositionPass.DIRECT, 0);
            } catch (RuntimeException | Error failure) {
                metricsBatch.abort(failure);
                throw failure;
            } finally {
                direct.end();
            }
            return;
        }
        frameQueue.lighting.time = time;
        stats.forwardLighting = forwardEffective;
        if (forwardEffective) {
            forward.render(frameQueue, layerState, cam, lighting, ambientMulR, ambientMulG, ambientMulB, stats);
            return;
        }
        Throwable failure = null;
        try {
            lighting.currentPublication();
            ambientContribution.beginFrame(frameQueue);
            composition.beginOriginal();
            if (frameQueue.lighting.timer != null) frameQueue.lighting.timer.begin(0);
            int drawsBefore = stats.drawCalls;
            renderPass(LightCompositionPass.ORIGINAL, 0);
            stats.colorDraws += stats.drawCalls - drawsBefore;
            if (frameQueue.lighting.timer != null) frameQueue.lighting.timer.end(0);
            lighting.render(frameQueue, layerState, cam, composition, stats);
            drawsBefore = stats.drawCalls;
            if (frameQueue.lighting.diagnostic == 0)
                ambientContribution.render(frameQueue, cam, composition, stats, this);
            stats.ambientDraws += stats.drawCalls - drawsBefore;
            if (frameQueue.lighting.timer != null) frameQueue.lighting.timer.begin(4);
            composition.compose(frameQueue.lighting.diagnostic == 0 ? ambientMulR : 0,
                    frameQueue.lighting.diagnostic == 0 ? ambientMulG : 0, frameQueue.lighting.diagnostic == 0 ? ambientMulB : 0, stats);
            if (frameQueue.lighting.timer != null) frameQueue.lighting.timer.end(4);
        } catch (RuntimeException | Error error) {
            failure = error;
            metricsBatch.abort(error);
            ambientContribution.abort();
            lighting.abort();
            throw error;
        } finally {
            composition.end(failure);
        }
    }

    void renderPass(int pass, int first) {
        renderPass(pass, first, frameQueue.size);
    }

    @Override
    public void replayAmbientMaterials(int first, int end) {
        if (metricsBatch instanceof TextureArrayMeshBatch) {
            TextureArrayBundle bundle = ((TextureArrayMeshBatch) metricsBatch).getBundle();
            frameQueue.requirePublication(bundle == null || !bundle.nativePages() ? null : bundle.publicationToken());
        }
        renderPass(LightCompositionPass.AMBIENT, first, end);
    }

    private void renderPass(int pass, int first, int end) {

        cam.update();
        if (!sharedView) {
            repeatView.capture(cam);
        }

        TextureArrayMeshBatch activeTextureArrayBatch = null;
        if (metricsBatch instanceof TextureArrayMeshBatch) {
            TextureArrayMeshBatch taBatch = (TextureArrayMeshBatch) metricsBatch;
            if (taBatch.getBundle() != null && !taBatch.getBundle().nativePages()) {
                activeTextureArrayBatch = taBatch;
            }
        }

        metricsBatch.begin(cam.combined, stats);

        ShaderProgram curShader = null;
        int curShaderIdx = -1;

        int curBlendId = Integer.MIN_VALUE;
        float curPackedColor = Float.NaN;

        float curCutoutThreshold = Float.NaN;


        int size = end;

        final boolean hasLayerMeta = layerState.maxLayerIndex() >= 0;
        final ShaderProgram standardShader = ShaderRegistry.get(fallbackShaderMode.defaultShaderName());

        for (int i = first; i < size; i++) {
            boolean light = frameQueue.light[i] != 0;
            if (LightCompositionPass.skip(pass, light, frameQueue.blend[i])) continue;
            final int texHandle = frameQueue.textureHandle[i];
            if (texHandle == 0) continue;

            int layerIdx = frameQueue.layerIndex[i];

            if (hasLayerMeta) {
                if (layerIdx < 0 || layerIdx >= layerState.enabled.length) continue;
                if (layerIdx > layerState.maxLayerIndex() || !layerState.enabled[layerIdx]) continue;
            }

            if (activeTextureArrayBatch != null && !activeTextureArrayBatch.hasTextureHandle(texHandle)) {
                if (pass == LightCompositionPass.ORIGINAL || pass == LightCompositionPass.AMBIENT) {
                    throw new games.pixscape.runtime.render.lighting.LightingAdmissionException(
                            "Missing native lighting texture handle " + texHandle);
                }
                continue;
            }

            // Identity draws need no batch-state transition, but retain their ordered E admission.
            if (pass == LightCompositionPass.ORIGINAL && AmbientContributionRenderer.isIdentityOriginal(frameQueue, i)) {
                ShaderProgram actual = ShaderRegistry.getByIdx(frameQueue.shader[i]);
                if (actual == null) actual = standardShader;
                if (standardShader != null && actual == standardShader) {
                    AmbientContributionRenderer.admit(frameQueue, i, actual, standardShader);
                    continue;
                }
            }
            // Shader switch
            final int shaderIdx = frameQueue.shader[i];

            if (shaderIdx != curShaderIdx) {
                curShaderIdx = shaderIdx;

                ShaderProgram sh = ShaderRegistry.getByIdx(shaderIdx);

                if (sh == null) {
                    sh = standardShader;
                }

                if (sh != curShader) {
                    metricsBatch.setShader(sh, stats);
                    curShader = sh;

                    curCutoutThreshold = Float.NaN;

                    if (curShader != null) {
                        setUniform1fCached(curShader, "u_time", time);
                        setUniform2fCached(curShader, "u_layerOffset", 0f, 0f);
                        setUniform3fCached(curShader, "u_ambientMul", 1f, 1f, 1f);
                    }
                }
                metricsBatch.setParameterLayout(ShaderRegistry.getParameterLayout(shaderIdx), stats);
                curBlendId = Integer.MIN_VALUE;
            }

            // Blend switch
            if (pass == LightCompositionPass.ORIGINAL)
                AmbientContributionRenderer.admit(frameQueue, i, curShader, standardShader);
            int materialPass = AmbientContributionRenderer.materialPass(pass, frameQueue, i);
            if (LightCompositionPass.skip(materialPass, light, frameQueue.blend[i])) continue;
            final int blendId = frameQueue.blend[i];

            int blendKey = blendId + (light ? 16 : 0) + materialPass * 32;
            if (blendKey != curBlendId) {
                int flushesBeforeBlend = stats.flushes;
                metricsBatch.flush(stats);
                if (stats.flushes > flushesBeforeBlend) stats.flushStateChanges++;

                BlendMode blendMode = BlendMode.fromId(blendId);

                LightCompositionPass.apply(materialPass, light, blendId, metricsBatch, curShader, stats);

                if (stats != null) {
                    stats.blendSwitches++;
                }

                curBlendId = blendKey;

                if (!blendMode.blending) {
                    stats.batchesOpaque++;
                } else {
                    stats.batchesAlpha++;
                }

                if (curShader != null) {
                    float th = (blendId == BlendMode.CUTOUT.id) ? 0.5f : -1f;

                    if (Float.isNaN(curCutoutThreshold) || th != curCutoutThreshold) {
                        metricsBatch.flush(stats);
                        curShader.bind();
                        setUniform1fCached(curShader, "u_cutoutThreshold", th);
                        curCutoutThreshold = th;
                    }
                }
            }

            // Color change
            curPackedColor = AmbientContributionRenderer.applyColors(metricsBatch, frameQueue, i, pass, curPackedColor);

            ShaderParamsComponent params = frameQueue.shaderParameters[i];
            int entityId = frameQueue.sourceEntity[i];
            metricsBatch.setEntityParameters(light ? lightParameters.bind(entityId,
                    ShaderRegistry.getParameterLayout(shaderIdx), params == null ? null : params.floats)
                    : params == null ? null : params.floats, stats);

            byte repeat = frameQueue.repeatFlags[i];
            if ((repeat & RenderRepeatFlags.ANY) == 0) {
                drawNormalEntry(i, texHandle);
            } else {
                drawRepeatedEntry(i, texHandle, repeat);
            }
        }

        metricsBatch.end(stats);
    }

    private void drawNormalEntry(int index, int texHandle) {
        drawNormalEntry(index, texHandle, 0f, 0f);
    }

    private void drawNormalEntry(int index, int texHandle, float dx, float dy) {
        metricsBatch.draw(
                texHandle,
                frameQueue.x1[index] + dx, frameQueue.drawY(index, 0) + dy,
                frameQueue.x2[index] + dx, frameQueue.drawY(index, 1) + dy,
                frameQueue.x3[index] + dx, frameQueue.drawY(index, 2) + dy,
                frameQueue.x4[index] + dx, frameQueue.drawY(index, 3) + dy,
                frameQueue.u1[index], frameQueue.atlasTopV(index),
                frameQueue.u2[index], frameQueue.atlasBottomV(index),
                frameQueue.drawU(index, 0), frameQueue.drawV(index, 0), frameQueue.drawU(index, 1), frameQueue.drawV(index, 1),
                frameQueue.drawU(index, 2), frameQueue.drawV(index, 2), frameQueue.drawU(index, 3), frameQueue.drawV(index, 3),
                stats
        );

        stats.drawnQuads++;
    }

    private void drawRepeatedEntry(int index, int texHandle, byte repeat) {
        float x1 = frameQueue.x1[index];
        float y1 = frameQueue.y1[index];
        float x2 = frameQueue.x2[index];
        float y2 = frameQueue.y2[index];
        float x3 = frameQueue.x3[index];
        float y3 = frameQueue.y3[index];
        float x4 = frameQueue.x4[index];
        float y4 = frameQueue.y4[index];

        // V1 repeat is axis-aligned only. Rotated quads can be added here later
        // once repeat ranges are computed from oriented bounds.
        if (!isAxisAligned(x1, y1, x2, y2, x3, y3, x4, y4)) {
            drawNormalEntry(index, texHandle);
            return;
        }

        float baseMinX = min4(x1, x2, x3, x4);
        float baseMaxX = max4(x1, x2, x3, x4);
        float baseMinY = min4(y1, y2, y3, y4);
        float baseMaxY = max4(y1, y2, y3, y4);

        float stepX = baseMaxX - baseMinX;
        float stepY = baseMaxY - baseMinY;

        if (((repeat & RenderRepeatFlags.REPEAT_X) != 0 && stepX <= 0f)
                || ((repeat & RenderRepeatFlags.REPEAT_Y) != 0 && stepY <= 0f)) {
            drawNormalEntry(index, texHandle);
            return;
        }

        if (!repeatView.bounded) {
            drawNormalEntry(index, texHandle);
            return;
        }
        float viewportMinX = repeatView.minX;
        float viewportMaxX = repeatView.maxX;
        float viewportMinY = repeatView.minY;
        float viewportMaxY = repeatView.maxY;

        boolean hasVisibleCopies = RenderRepeatRangeCalculator.calculateVisibleRange(
                viewportMinX,
                viewportMaxX,
                viewportMinY,
                viewportMaxY,
                baseMinX,
                baseMaxX,
                baseMinY,
                baseMaxY,
                repeat,
                MAX_REPEAT_DRAWS_PER_SLOT,
                repeatRange
        );

        if (!hasVisibleCopies) {
            return;
        }

        for (int iy = repeatRange[2]; iy <= repeatRange[3]; iy++) {
            float dy = iy * stepY;

            for (int ix = repeatRange[0]; ix <= repeatRange[1]; ix++) {
                float dx = ix * stepX;
                if (frameQueue.hasVfxUvs(index)) {
                    drawNormalEntry(index, texHandle, dx, dy);
                    continue;
                }

                metricsBatch.draw(
                        texHandle,
                        x1 + dx, y1 + dy,
                        x2 + dx, y2 + dy,
                        x3 + dx, y3 + dy,
                        x4 + dx, y4 + dy,
                        frameQueue.u1[index], frameQueue.atlasTopV(index),
                        frameQueue.u2[index], frameQueue.atlasBottomV(index),
                        stats
                );

                stats.drawnQuads++;
            }
        }
    }

    private static boolean isAxisAligned(
            float x1, float y1,
            float x2, float y2,
            float x3, float y3,
            float x4, float y4) {
        return nearlyEqual(x1, x2)
                && nearlyEqual(x3, x4)
                && nearlyEqual(y1, y4)
                && nearlyEqual(y2, y3);
    }

    private static boolean nearlyEqual(float a, float b) {
        return Math.abs(a - b) <= AXIS_EPSILON;
    }

    private static float min4(float a, float b, float c, float d) {
        return Math.min(Math.min(a, b), Math.min(c, d));
    }

    private static float max4(float a, float b, float c, float d) {
        return Math.max(Math.max(a, b), Math.max(c, d));
    }

    private int getUniformLocationCached(ShaderProgram shader, String uniformName) {
        if (shader == null || uniformName == null || uniformName.length() == 0) {
            return -1;
        }

        ObjectIntMap<String> shaderCache = uniformLocationCache.get(shader);

        if (shaderCache == null) {
            shaderCache = new ObjectIntMap<>();
            uniformLocationCache.put(shader, shaderCache);
        }

        if (shaderCache.containsKey(uniformName)) {
            return shaderCache.get(uniformName, -1);
        }

        int location = shader.getUniformLocation(uniformName);
        shaderCache.put(uniformName, location);
        return location;
    }

    private void setUniform1fCached(ShaderProgram shader, String name, float v0) {
        int location = getUniformLocationCached(shader, name);
        if (location < 0) return;

        shader.setUniformf(location, v0);
    }

    private void setUniform2fCached(ShaderProgram shader, String name, float v0, float v1) {
        int location = getUniformLocationCached(shader, name);
        if (location < 0) return;

        shader.setUniformf(location, v0, v1);
    }

    private void setUniform3fCached(ShaderProgram shader, String name, float v0, float v1, float v2) {
        int location = getUniformLocationCached(shader, name);
        if (location < 0) return;

        shader.setUniformf(location, v0, v1, v2);
    }

    public void setSystemProfiler(SystemProfiler profiler) {
        this.profiler = SystemProfilers.orDisabled(profiler);
    }
}
