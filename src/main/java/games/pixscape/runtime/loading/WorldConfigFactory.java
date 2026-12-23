package games.pixscape.runtime.loading;

import com.artemis.BaseSystem;
import com.artemis.World;
import com.artemis.WorldConfiguration;
import com.artemis.WorldConfigurationBuilder;
import com.artemis.managers.WorldSerializationManager;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.OrthographicCamera;
import games.pixscape.runtime.profiling.ProfiledSystem;
import games.pixscape.runtime.profiling.SystemProfiler;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.service.AnimationRegistry;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.TileAnimationRegistry;
import games.pixscape.runtime.spatial.SpatialLayerRuntimeRegistry;
import games.pixscape.runtime.system.*;
import games.pixscape.runtime.tiled.profile.RuntimeTilesetProfiles;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Runtime implementation detail. Public Java visibility does not make this type part of the
 * supported compatibility API. It assembles the engine's ordered Artemis system pipeline.
 */
public final class WorldConfigFactory {

    private static final int INITIAL_VFX_CAPACITY = 16384;
    public static final int DEFAULT_VFX_BUDGET = Integer.MAX_VALUE;
    public static final int DEFAULT_ECS_ENTITY_CAPACITY_HINT = 150_000;
    public static final int DEFAULT_DYNAMIC_ECS_RENDER_CAPACITY = 4096;
    public static final int DEFAULT_FRAME_QUEUE_CAPACITY = 4096;
    public static final int DEFAULT_TILED_VISIBLE_SLOTS_CAPACITY = 4096;
    private static final float DEFAULT_PIXELS_PER_METER = 100f;

    /**
     * Fresh Artemis worlds assign dense indices, independent of serialized keys, stable IDs
     * and render slots. Use the existing dirty tracker floor for empty or unknown content.
     * Allow a quarter of the scene for additional creations, rounded up to 64 entries.
     * This is a startup estimate, never a limit on custom systems or deferred spawns.
     */
    static int initialEntityCapacity(SceneMetaRuntime meta) {
        int count = meta == null ? 0 : meta.loadedEntityCount;
        long withMargin = count + (count + 3L) / 4L;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1024L, (withMargin + 63L) & ~63L));
    }

    private WorldConfigFactory() {
    }

    /**
     * Single-hook overload.
     * <p>
     * The customizer is treated as post-render, matching the previous behavior.
     */
    public static WorldBootstrapResult buildWorld(
            OrthographicCamera camera,
            DynamicEntityRenderState dynamicEntityState,
            LayerStateSOA layerState,
            DrawList drawList,
            FrameRenderQueue frameQueue,
            VfxRenderState vfxState,
            TiledRenderState tiledState,
            RenderStats stats,
            int defaultShaderIdx,
            AtlasRuntimeService atlasRuntimeService,
            FileHandle effectsRoot,
            Supplier<BaseSystem> submitSupplier,
            SceneMetaRuntime meta,
            int tiledBudget,
            TileAnimationRegistry animatedTileRegistry,
            AnimationRegistry animationRegistry,
            Consumer<WorldConfigurationBuilder> customizer
    ) {
        return buildWorld(
                camera,
                dynamicEntityState,
                layerState,
                drawList,
                frameQueue,
                vfxState,
                tiledState,
                stats,
                defaultShaderIdx,
                atlasRuntimeService,
                effectsRoot,
                submitSupplier,
                meta,
                tiledBudget,
                animatedTileRegistry,
                animationRegistry,
                null,
                customizer
        );
    }

    /**
     * Builds a Pixscape ECS world and exposes two extension hooks for editor/runtime callers.
     *
     * <p><b>System order matters.</b> Artemis executes systems in the order they are added
     * to the {@link WorldConfigurationBuilder}. The two customizers are intentionally split
     * because some Studio systems must feed the current frame render state before the draw
     * list is built, while others are editor tools/overlays that must run after rendering.</p>
     *
     * <h4>preRenderCustomizer</h4>
     * <p>Runs after core sync systems and before:</p>
     * <ul>
     *     <li>{@link RenderBuildDrawListSystem}</li>
     *     <li>{@link RenderSortSystem}</li>
     *     <li>the submit/render system supplied by {@code submitSupplier}</li>
     * </ul>
     *
     * <p>Use this hook only for systems that write into frame render source state and must be
     * visible in the current frame draw list.</p>
     *
     * <p>Examples:</p>
     * <ul>
     *     <li>Studio standalone fallback systems</li>
     *     <li>Animation fallback registration (playback runs before world geometry)</li>
     *     <li>Tiled fallback</li>
     *     <li>Particle fallback</li>
     * </ul>
     *
     * <h4>postRenderCustomizer</h4>
     * <p>Runs after the submit/render system and after {@link DirtyFlushSystem}.</p>
     *
     * <p>Use this hook for editor tools, UI refresh, picking, gizmos, and overlays that do
     * not need to feed the current frame draw list.</p>
     *
     * <p>Examples:</p>
     * <ul>
     *     <li>Ghost previews</li>
     *     <li>UI refresh dispatch</li>
     *     <li>Light icon overlays</li>
     *     <li>Picking</li>
     *     <li>Gizmos</li>
     * </ul>
     *
     * <p>If unsure: systems that mutate frame render source state for rendering belong in
     * {@code preRenderCustomizer}; systems that inspect input/UI or draw editor overlays
     * belong in {@code postRenderCustomizer}.</p>
     */
    public static WorldBootstrapResult buildWorld(
            OrthographicCamera camera,
            DynamicEntityRenderState dynamicEntityState,
            LayerStateSOA layerState,
            DrawList drawList,
            FrameRenderQueue frameQueue,
            VfxRenderState vfxState,
            TiledRenderState tiledState,
            RenderStats stats,
            int defaultShaderIdx,
            AtlasRuntimeService atlasRuntimeService,
            FileHandle effectsRoot,
            Supplier<BaseSystem> submitSupplier,
            SceneMetaRuntime meta,
            int tiledBudget,
            TileAnimationRegistry animatedTileRegistry,
            AnimationRegistry animationRegistry,
            Consumer<WorldConfigurationBuilder> preRenderCustomizer,
            Consumer<WorldConfigurationBuilder> postRenderCustomizer
    ) {
        return buildWorld(
                camera,
                dynamicEntityState,
                layerState,
                drawList,
                frameQueue,
                vfxState,
                tiledState,
                stats,
                defaultShaderIdx,
                atlasRuntimeService,
                effectsRoot,
                submitSupplier,
                meta,
                tiledBudget,
                animatedTileRegistry,
                animationRegistry,
                null,
                null,
                preRenderCustomizer,
                postRenderCustomizer
        );
    }

    public static WorldBootstrapResult buildWorld(
            OrthographicCamera camera,
            DynamicEntityRenderState dynamicEntityState,
            LayerStateSOA layerState,
            DrawList drawList,
            FrameRenderQueue frameQueue,
            VfxRenderState vfxState,
            TiledRenderState tiledState,
            RenderStats stats,
            int defaultShaderIdx,
            AtlasRuntimeService atlasRuntimeService,
            FileHandle effectsRoot,
            Supplier<BaseSystem> submitSupplier,
            SceneMetaRuntime meta,
            int tiledBudget,
            TileAnimationRegistry animatedTileRegistry,
            AnimationRegistry animationRegistry,
            SystemProfiler systemProfiler,
            Consumer<WorldConfigurationBuilder> preRenderCustomizer,
            Consumer<WorldConfigurationBuilder> postRenderCustomizer
    ) {
        return buildWorld(
                camera,
                dynamicEntityState,
                layerState,
                drawList,
                frameQueue,
                vfxState,
                tiledState,
                stats,
                defaultShaderIdx,
                atlasRuntimeService,
                effectsRoot,
                submitSupplier,
                meta,
                tiledBudget,
                animatedTileRegistry,
                animationRegistry,
                null,
                systemProfiler,
                preRenderCustomizer,
                postRenderCustomizer
        );
    }

    public static WorldBootstrapResult buildWorld(
            OrthographicCamera camera,
            DynamicEntityRenderState dynamicEntityState,
            LayerStateSOA layerState,
            DrawList drawList,
            FrameRenderQueue frameQueue,
            VfxRenderState vfxState,
            TiledRenderState tiledState,
            RenderStats stats,
            int defaultShaderIdx,
            AtlasRuntimeService atlasRuntimeService,
            FileHandle effectsRoot,
            Supplier<BaseSystem> submitSupplier,
            SceneMetaRuntime meta,
            int tiledBudget,
            TileAnimationRegistry animatedTileRegistry,
            AnimationRegistry animationRegistry,
            RuntimeTilesetProfiles tilesetProfiles,
            SystemProfiler systemProfiler,
            Consumer<WorldConfigurationBuilder> preRenderCustomizer,
            Consumer<WorldConfigurationBuilder> postRenderCustomizer
    ) {
        return buildWorld(
                camera, dynamicEntityState, layerState, drawList, frameQueue, vfxState, tiledState,
                stats, defaultShaderIdx, atlasRuntimeService, effectsRoot, submitSupplier, meta,
                tiledBudget, animatedTileRegistry, animationRegistry, tilesetProfiles, systemProfiler,
                new LayerParallaxDisplayOffsetResolver(layerState, camera),
                preRenderCustomizer, postRenderCustomizer);
    }

    /**
     * Builds a world with its injected display-space offset authority.
     */
    public static WorldBootstrapResult buildWorld(
            OrthographicCamera camera,
            DynamicEntityRenderState dynamicEntityState,
            LayerStateSOA layerState,
            DrawList drawList,
            FrameRenderQueue frameQueue,
            VfxRenderState vfxState,
            TiledRenderState tiledState,
            RenderStats stats,
            int defaultShaderIdx,
            AtlasRuntimeService atlasRuntimeService,
            FileHandle effectsRoot,
            Supplier<BaseSystem> submitSupplier,
            SceneMetaRuntime meta,
            int tiledBudget,
            TileAnimationRegistry animatedTileRegistry,
            AnimationRegistry animationRegistry,
            RuntimeTilesetProfiles tilesetProfiles,
            SystemProfiler systemProfiler,
            LayerDisplayOffsetResolver displayOffsetResolver,
            Consumer<WorldConfigurationBuilder> preRenderCustomizer,
            Consumer<WorldConfigurationBuilder> postRenderCustomizer
    ) {

        int ecsStart = 0;
        int ecsEnd = DEFAULT_DYNAMIC_ECS_RENDER_CAPACITY;
        int entityCapacityHint = initialEntityCapacity(meta);
        int vfxStart = 0;
        int vfxEnd = vfxStart + DEFAULT_VFX_BUDGET;

        configureRenderStorageCapacities(dynamicEntityState, drawList, frameQueue, vfxState, tiledState, ecsEnd);

        WorldConfigurationBuilder builder = new WorldConfigurationBuilder();
        builder.register(new SceneLoadingInvocationStrategy());

        TileAnimationRegistry effectiveAnimatedTileRegistry =
                animatedTileRegistry != null ? animatedTileRegistry : new TileAnimationRegistry();
        if (animationRegistry == null) {
            throw new IllegalArgumentException("animationRegistry must not be null");
        }
        SpatialLayerRuntimeRegistry spatialRuntimeRegistry = new SpatialLayerRuntimeRegistry();
        addCoreSyncSystems(
                builder,
                camera,
                dynamicEntityState,
                vfxState,
                tiledState,
                layerState,
                entityCapacityHint,
                meta,
                atlasRuntimeService,
                defaultShaderIdx,
                effectsRoot,
                vfxStart,
                vfxEnd,
                effectiveAnimatedTileRegistry,
                animationRegistry,
                tilesetProfiles,
                systemProfiler,
                spatialRuntimeRegistry,
                displayOffsetResolver
        );

        if (preRenderCustomizer != null) {
            preRenderCustomizer.accept(builder);
        }

        addRenderPipelineSystems(
                builder,
                atlasRuntimeService,
                tilesetProfiles,
                camera,
                dynamicEntityState,
                vfxState,
                tiledState,
                layerState,
                drawList,
                frameQueue,
                stats,
                ecsEnd,
                vfxStart,
                vfxEnd,
                meta,
                submitSupplier,
                systemProfiler,
                spatialRuntimeRegistry,
                displayOffsetResolver
        );

        builder.with(profiled(new DirtyFlushSystem(), systemProfiler));

        if (postRenderCustomizer != null) {
            postRenderCustomizer.accept(builder);
        }

        WorldConfiguration configuration = builder.build();
        // Keep the owning scene model available to world-local consumers (including editor history).
        // Register under the shared type even when Studio supplies a SceneMeta subclass.
        if (meta != null) configuration.register(SceneMetaRuntime.class.getName(), meta);
        World world = new World(configuration);

        return new WorldBootstrapResult(
                world,
                ecsStart,
                ecsEnd,
                vfxStart,
                vfxEnd,
                ecsEnd,
                effectiveAnimatedTileRegistry
        );
    }

    private static void addCoreSyncSystems(
            WorldConfigurationBuilder builder,
            OrthographicCamera worldCamera,
            DynamicEntityRenderState dynamicEntityState,
            VfxRenderState vfxState,
            TiledRenderState tiledState,
            LayerStateSOA layerState,
            int entityCapacityHint,
            SceneMetaRuntime meta,
            AtlasRuntimeService atlasRuntimeService,
            int defaultShaderIdx,
            FileHandle effectsRoot,
            int vfxStartIndex,
            int vfxEndIndex,
            TileAnimationRegistry animatedTileRegistry,
            AnimationRegistry animationRegistry,
            RuntimeTilesetProfiles tilesetProfiles,
            SystemProfiler systemProfiler,
            SpatialLayerRuntimeRegistry spatialRuntimeRegistry,
            LayerDisplayOffsetResolver displayOffsetResolver
    ) {
        builder.with(
                new WorldSerializationManager(),
                new DirtyTrackerSystem(entityCapacityHint),
                new PhysicsPoseAuthority(),
                new GameObjectHierarchySystem(entityCapacityHint),
                profiled(new Box2dSyncSystem(null), systemProfiler),
                new GameObjectPhysicsWritebackSystem(),
                profiled(new AnimationSystem(animationRegistry, atlasRuntimeService), systemProfiler),
                profiled(new UpdateWorldGeometrySystem(), systemProfiler),
                profiled(new TiledEntityAnimationSystem(animatedTileRegistry, atlasRuntimeService), systemProfiler),
                profiled(new LayerStateBuildSystem(layerState, meta), systemProfiler),
                profiled(new RenderSpriteSyncSystem(dynamicEntityState), systemProfiler),
                new GameObjectCompositionSystem(dynamicEntityState, entityCapacityHint),
                profiled(new ParallaxDisplaySystem(dynamicEntityState, displayOffsetResolver), systemProfiler),
                profiled(new CullingSystem(worldCamera, dynamicEntityState), systemProfiler),
                profiled(new TiledAnimationSystem(animatedTileRegistry), systemProfiler),
                profiled(new RenderTiledSyncSystem(
                        worldCamera,
                        tiledState,
                        atlasRuntimeService,
                        defaultShaderIdx,
                        animatedTileRegistry,
                        tilesetProfiles,
                        spatialRuntimeRegistry,
                        displayOffsetResolver
                ), systemProfiler),
                profiled(new RenderParticleSyncSystem(
                        vfxState,
                        worldCamera,
                        defaultShaderIdx,
                        atlasRuntimeService,
                        effectsRoot
                ), systemProfiler)
        );
    }

    static void configureRenderStorageCapacities(DynamicEntityRenderState dynamicEntityState,
                                                 DrawList drawList,
                                                 FrameRenderQueue frameQueue,
                                                 VfxRenderState vfxState,
                                                 TiledRenderState tiledState,
                                                 int ecsCapacity) {
        dynamicEntityState.setRenderCapacity(ecsCapacity);
        dynamicEntityState.setEntityCapacity(Math.min(DEFAULT_ECS_ENTITY_CAPACITY_HINT, Math.max(1024, ecsCapacity)));
        drawList.setCapacity(ecsCapacity);
        frameQueue.setCapacity(DEFAULT_FRAME_QUEUE_CAPACITY);
        // A supplied state may already hold a caller's explicit physical reserve
        // and live slots. The admission limit is independent of this allocation.
        if (vfxState.getCapacity() == 0) {
            vfxState.setCapacity(INITIAL_VFX_CAPACITY);
        }
        tiledState.setCapacity(DEFAULT_TILED_VISIBLE_SLOTS_CAPACITY);
    }

    private static void addRenderPipelineSystems(
            WorldConfigurationBuilder builder,
            AtlasRuntimeService atlasRuntimeService,
            RuntimeTilesetProfiles tilesetProfiles,
            OrthographicCamera worldCamera,
            DynamicEntityRenderState dynamicEntityState,
            VfxRenderState vfxState,
            TiledRenderState tiledState,
            LayerStateSOA layerState,
            DrawList drawList,
            FrameRenderQueue frameQueue,
            RenderStats stats,
            int entityCapacityHint,
            int vfxStartIndex,
            int vfxEndIndex,
            SceneMetaRuntime meta,
            Supplier<BaseSystem> submitSupplier,
            SystemProfiler systemProfiler,
            SpatialLayerRuntimeRegistry spatialRuntimeRegistry,
            LayerDisplayOffsetResolver displayOffsetResolver
    ) {
        builder.with(
                profiled(new RenderBuildDrawListSystem(
                        dynamicEntityState,
                        tiledState,
                        vfxState,
                        layerState,
                        drawList,
                        stats,
                        entityCapacityHint,
                        vfxStartIndex,
                        vfxEndIndex
                ), systemProfiler),
                profiled(new RenderSortSystem(
                        dynamicEntityState,
                        tiledState,
                        vfxState,
                        drawList,
                        vfxStartIndex,
                        vfxEndIndex
                ), systemProfiler),
                profiled(new SpatialRenderOrderSystem(
                        dynamicEntityState,
                        tiledState,
                        drawList,
                        spatialRuntimeRegistry,
                        displayOffsetResolver
                ), systemProfiler),
                profiled(new RenderExtractFrameQueueSystem(
                        dynamicEntityState,
                        tiledState,
                        vfxState,
                        displayOffsetResolver,
                        drawList,
                        frameQueue,
                        stats,
                        entityCapacityHint,
                        vfxStartIndex,
                        vfxEndIndex
                ), systemProfiler)
        );

        if (submitSupplier != null) {
            builder.with(new LightingGeometrySystem(dynamicEntityState, tiledState, frameQueue, layerState, atlasRuntimeService));
            builder.with(profiled(submitSupplier.get(), systemProfiler));
        }
    }

    private static <T extends BaseSystem> T profiled(T system, SystemProfiler profiler) {
        if (system instanceof ProfiledSystem) {
            ((ProfiledSystem) system).setSystemProfiler(profiler);
        }
        return system;
    }
}
