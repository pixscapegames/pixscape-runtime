package games.pixscape.runtime.engine;

import com.artemis.*;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.assets.AssetManager;
import com.badlogic.gdx.assets.loaders.FileHandleResolver;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.GdxRuntimeException;
import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.utils.ObjectIntMap;
import com.badlogic.gdx.utils.Queue;
import games.pixscape.runtime.api.GameObjectFactory.Footprints;
import games.pixscape.runtime.api.*;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.configuration.PlatformTarget;
import games.pixscape.runtime.configuration.RuntimeConfig;
import games.pixscape.runtime.gameobject.GameObjectAssetId;
import games.pixscape.runtime.gameobject.GameObjectRuntimeFragment;
import games.pixscape.runtime.gameobject.GameObjectRuntimeFragmentSpawner;
import games.pixscape.runtime.gameobject.SpawnResult;
import games.pixscape.runtime.helper.RuntimeFs;
import games.pixscape.runtime.hud.ActiveHudScreen;
import games.pixscape.runtime.hud.HudScreenAssetId;
import games.pixscape.runtime.hud.HudScreenRuntime;
import games.pixscape.runtime.hud.MaterializedHud;
import games.pixscape.runtime.loading.*;
import games.pixscape.runtime.particle.ParticleEffectPath;
import games.pixscape.runtime.profiling.SystemProfiler;
import games.pixscape.runtime.profiling.SystemProfilers;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.InternalTextures;
import games.pixscape.runtime.render.batch.BatchFactory;
import games.pixscape.runtime.render.batch.GLCaps;
import games.pixscape.runtime.render.batch.MetricsBatch;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.render.batch.performance.RenderStatsSink;
import games.pixscape.runtime.service.*;
import games.pixscape.runtime.system.*;
import games.pixscape.runtime.tiled.TileChunk;
import games.pixscape.runtime.tiled.TiledMapOwnership;
import games.pixscape.runtime.tiled.animation.TileAnimationStateSupport;
import games.pixscape.runtime.tiled.profile.RuntimeTilesetProfiles;

import java.util.function.Consumer;
import java.util.function.Supplier;


/**
 * Primary {@code HIGH_LEVEL} Runtime lifecycle and gameplay entry point.
 *
 * <p>Pixscape supports one active engine per application/LibGDX graphics context. Disposing one
 * engine and later creating another is supported; concurrent independent engines sharing the
 * same graphics context are not. Lifecycle methods and built-in systems run synchronously on the
 * calling thread, normally the LibGDX render thread, and the engine is not thread-safe.</p>
 *
 * <p>Scene and Runtime World rebuilds invalidate borrowed ECS, render, physics, atlas, and other
 * derived objects. Reacquire those objects from this engine after a rebuild.</p>
 */
public final class PixscapeEngine {

    public static final String RUNTIME_DIR_NAME = RuntimeFs.DIR_RUNTIME_PROJECT;
    private static final String PHYSICS_LOG_TAG = "PreviewPhysics";

    private FileHandle userRootDir;
    private FileHandle runtimeProjectDir;
    private PlatformTarget platformTarget = PlatformTarget.AUTO;
    private boolean forwardLighting;
    private boolean lightingEnabled;
    private Boolean forwardLightingOverride;
    private AssetManager suppliedAssetManager;
    private FileAvailabilityService fileAvailability;
    private SceneAvailabilityPlan activeSceneAvailability;
    private SceneAvailabilityPlan pendingSceneAvailability;
    private SceneLoadHandleImpl activeSceneLoad;
    private Queue<DeferredGameObjectSpawn> pendingGameObjectSpawns = new Queue<>();
    private Queue<DeferredGameObjectSpawn> deliveringGameObjectSpawns;
    private boolean assetManagerConfigurationLocked;
    private final AssetManagerFactory assetManagerFactory;
    private final ObjectIntMap<String> particleReserves = new ObjectIntMap<>();
    // Zero selects the factory default and preserves lazy snapshots in scenes without effects.
    private int vfxReserve;

    /**
     * Sets this engine's initial world VFX storage for subsequent scene loads.
     * Each load captures the setting when it starts. Changing it leaves the current
     * world, the project-only world and any load in progress untouched.
     *
     * <p>Allow for all simultaneously stored quads, including direct submissions
     * rejected later. An explicit reserve prepares the VFX columns and independent
     * UV and color snapshots before READY, even without declared effects. Within
     * that capacity a late gradient needs no new VFX arrays. Exceeding it can
     * allocate larger arrays and copy active data. The general frame queue,
     * screen draws, effect pools, admission budget and GPU resources are independent.
     * Without this call, scenes start at 16,384 slots and snapshots remain lazy
     * when no effect is prepared.</p>
     *
     * @param initialQuads initial number of world quads, from 1 through 2^27
     * @return this engine
     * @throws IllegalArgumentException if the size is outside the supported range
     */
    public PixscapeEngine setVfxReserve(int initialQuads) {
        // Match VfxRenderState's column limit without allocating storage in the setter.
        if (initialQuads <= 0 || initialQuads > (1 << 27)) {
            throw new IllegalArgumentException("Invalid world VFX reserve");
        }
        vfxReserve = initialQuads;
        return this;
    }

    /**
     * Prepares simulations and shared emission controls for a declared effect at scene load.
     * The last count for each normalized name replaces earlier requests. This counts
     * simultaneous effects, independently of the world VFX quad reserve.
     * The default is one; zero disables preallocation. This does not add a Runtime Availability
     * declaration. Settings live with this engine and may be replaced before the next load.
     * Exhaustion allocates from the prepared template without file I/O. Pools retain up to
     * max(16, initialInstances) free effects and are released with their scene.
     */
    public PixscapeEngine prepareParticlePool(String effectPathOrName, int initialInstances) {
        if (initialInstances < 0) {
            throw new IllegalArgumentException("Particle reserve must be non-negative.");
        }
        particleReserves.put(ParticleEffectPath.normalize(effectPathOrName), initialInstances);
        return this;
    }

    private RuntimeConfig cfg;
    private String sceneAtlasFile;
    private String sceneAtlasTag = "main";
    private boolean loaded;
    private boolean sceneLoaded;
    private SceneMetaRuntime activeSceneMeta;
    private int configuredLogLevel = Application.LOG_INFO;

    // World + rendering
    private World world;
    private OrthographicCamera worldCamera;

    private DynamicEntityRenderState dynamicEntityState;
    private LayerStateSOA layerState;
    private DrawList drawList;
    private FrameRenderQueue frameQueue;
    private VfxRenderState vfxState;
    private boolean projectVfxPending;
    private TiledRenderState tiledState;
    private MetricsBatch metricsBatch;
    private float ambientMulR = 1f;
    private boolean useNormalMaps = true;
    private float ambientMulG = 1f;
    private float ambientMulB = 1f;

    private RenderStats stats;
    private RenderStatsSink statsSink;
    private SystemProfiler systemProfiler = SystemProfilers.DISABLED;

    private AtlasRuntimeService atlasRuntimeService;
    private String defaultShaderName;
    private HudScreenRuntime hudScreenRuntime;
    private Object graphicsContext = InternalTextures.contextToken();
    private RuntimeException lastSceneDefaultHudFailure;

    private final IdentityRegistry identityRegistry = new IdentityRegistry();
    private final TagRegistry tagRegistry = new TagRegistry();
    private final AnimationRegistry animationRegistry = new AnimationRegistry();
    private final TileAnimationRegistry animatedTileRegistry = new TileAnimationRegistry();
    private RuntimeTilesetProfiles tilesetProfiles = RuntimeTilesetProfiles.empty();
    private PixscapeApiImpl publicApi;
    private SceneCamera cameraControl;
    private ActionExecutions actions;
    // Captured at scene construction, which can precede READY by several load steps.
    private OrthographicCamera sceneCamera;
    private SceneDrawing drawing;
    private boolean rendering;

    private void requireOutsideRender() {
        if (rendering) {
            throw new IllegalStateException("Cannot replace or reenter the rendering scene");
        }
    }


    private Consumer<WorldConfigurationBuilder> preRenderSystemCustomizer;
    private Consumer<WorldConfigurationBuilder> postRenderSystemCustomizer;
    private Supplier<BaseSystem> renderSubmitSystemSupplier;

    // Box2D (lazy)
    private Box2dWorldService box2dWorldService;
    private Box2dSyncSystem box2dSyncSystem;


    public PixscapeEngine() {
        this(new AssetManagerFactory() {
            @Override
            public AssetManager create(FileHandleResolver resolver) {
                return new AssetManager(resolver);
            }
        });
    }

    PixscapeEngine(AssetManagerFactory assetManagerFactory) {
        if (assetManagerFactory == null) throw new IllegalArgumentException("assetManagerFactory is null");
        this.assetManagerFactory = assetManagerFactory;
    }

    interface AssetManagerFactory {
        AssetManager create(FileHandleResolver resolver);
    }

    /**
     * Applies filtering once to any explicit classic pages and the current world texture
     * array, if any. Call on the Runtime/GL thread, outside batch submission, after
     * {@link #loadScene(String)} returns or a progressive load reaches {@link SceneLoadPhase#READY}.
     * Normal scene preparation has already published the pages and built the array; this method
     * never creates a missing array or loads resources.
     *
     * <p>Both filters must be {@link Texture.TextureFilter#Nearest} or
     * {@link Texture.TextureFilter#Linear}. Runtime arrays have no mipmaps, so all mipmap filters
     * are rejected, even if an individual borrowed page has mipmaps. No mipmaps are generated.
     * Arguments, scene availability and GL availability are checked before any texture changes.</p>
     *
     * <p>No preference is retained for later loads/rebuilds. Publication and reconstruction restore
     * the project's scene MIN and MAG filters on retained color pages and the new array. Independent
     * normal pages, fonts and HUD textures are not targeted. Any consumers sharing the same color pages
     * or array (including shared normals, borrowed textures and array layer zero) see the change.</p>
     *
     * @return this engine
     * @throws IllegalArgumentException if either filter is null or is not Nearest or Linear
     * @throws IllegalStateException if no scene is ready, its atlas is absent, or GL is unavailable
     */
    public PixscapeEngine applyFilter(Texture.TextureFilter minFilter, Texture.TextureFilter magFilter) {
        if ((minFilter != Texture.TextureFilter.Nearest && minFilter != Texture.TextureFilter.Linear)
                || (magFilter != Texture.TextureFilter.Nearest && magFilter != Texture.TextureFilter.Linear)) {
            throw new IllegalArgumentException("Atlas minFilter and magFilter must be Nearest or Linear; "
                    + "null and mipmap filters are unsupported.");
        }
        if (!sceneLoaded || world == null || atlasRuntimeService == null) {
            throw new IllegalStateException("No scene is ready. Load a scene before applying atlas filters.");
        }
        String tag = getCurrentSceneAtlasTag();
        TextureAtlas atlas = atlasRuntimeService.getAtlas(tag);
        if (atlas == null && !atlasRuntimeService.hasCatalogue(tag)) {
            throw new IllegalStateException("No color atlas is published for scene: " + tag);
        }
        AtlasRuntimeService.TextureArrayBundle bundle = atlasRuntimeService.bundle(tag);
        if (Gdx.gl == null) {
            throw new IllegalStateException("Atlas filtering requires the Runtime/GL thread with an active GL context.");
        }

        if (atlas != null) {
            for (Texture page : AtlasRuntimeService.getPageTextures(atlas)) {
                page.setFilter(minFilter, magFilter);
            }
        }
        if (bundle != null && bundle.textureArray != null) {
            bundle.textureArray.setFilter(minFilter, magFilter);
        }
        return this;
    }

    /**
     * Selects the AssetManager used for Pixscape project/scene resources.
     *
     * <p>Configure this before {@link #loadProject(FileHandle)} or scene loading begins.
     * A supplied manager is borrowed: Pixscape queues, gets, and unloads only the
     * references it acquires, and never globally clears or disposes the manager. This
     * permits application, splash, and Pixscape assets to share one normal LibGDX loading
     * queue. Applications may instead keep independent managers. Passing {@code null}
     * before loading restores the default internally owned manager behavior.</p>
     *
     * @param assetManager borrowed application manager, or {@code null} for an internal one
     * @return this engine
     */
    public PixscapeEngine setAssetManager(AssetManager assetManager) {
        if (assetManagerConfigurationLocked) {
            throw new IllegalStateException(
                    "AssetManager must be configured before Pixscape project/scene loading begins.");
        }
        this.suppliedAssetManager = assetManager;
        return this;
    }

    /**
     * Configures the existing general system extension point after Pixscape rendering.
     *
     * <p>This source-compatible method has the same phase and replacement semantics as
     * {@link #setPostRenderSystemCustomizer(Consumer)}. Systems added by the most recent
     * call to either method run after render submission and {@link games.pixscape.runtime.system.DirtyFlushSystem},
     * but before the synchronous {@link World#process()} call returns.</p>
     *
     * <p>The callback must add fresh system instances on every invocation. Artemis systems
     * belong to exactly one World and cannot be reused after that World is disposed.</p>
     *
     * @param customizer builder callback invoked while each application World is configured,
     *                   or {@code null} to clear the post-render callback
     * @return this engine
     */
    public PixscapeEngine setConfigurationCustomizer(Consumer<WorldConfigurationBuilder> customizer) {
        return setPostRenderSystemCustomizer(customizer);
    }

    /**
     * Adds advanced render-integration systems after Pixscape core synchronization and
     * before draw-list construction, sorting, Spatial composition, frame-queue extraction,
     * and default or custom submission.
     *
     * <pre>
     * core runtime sync
     *     -&gt; pre-render custom systems
     *     -&gt; draw-list build -&gt; sort -&gt; Spatial composition -&gt; queue extraction
     *     -&gt; submit -&gt; dirty flush -&gt; post-render custom systems
     * </pre>
     *
     * <p>Application systems must treat World state as read-only during pre-render.
     * Sprite, tile, and VFX synchronization has already run. Systems may inspect the
     * World and populate supported frame render sources such as {@link #getVfxState()}
     * for the current submission.</p>
     *
     * <p>Apply World changes before {@link #render()} for the current frame or in a
     * {@link #setPostRenderSystemCustomizer(Consumer) post-render system} for the next.
     * The engine does not enforce this restriction or defer writes. An unsupported
     * write can change a component while its dirty flag is cleared before the next
     * synchronization, leaving rendered data stale indefinitely.</p>
     *
     * <p>The callback is invoked while each candidate Artemis World is being configured.
     * That candidate is not yet published by {@link #getWorld()}, which may still return the
     * previous World or {@code null}; use the callback's {@link WorldConfigurationBuilder}
     * argument to register fresh system instances. The project bootstrap World created by
     * {@link #loadProject(FileHandle)} does not invoke application customizers. Setting this
     * callback does not insert systems into an already-built
     * World; it applies on the next
     * runtime/scene World build.
     * Added systems execute synchronously on the thread calling {@link #render()}, normally
     * the LibGDX render thread; no thread-safety guarantee is provided.</p>
     *
     * @param customizer builder callback for pre-render systems, or {@code null} to clear it
     * @return this engine
     */
    public PixscapeEngine setPreRenderSystemCustomizer(
            Consumer<WorldConfigurationBuilder> customizer) {
        this.preRenderSystemCustomizer = customizer;
        return this;
    }

    /**
     * Adds integration systems after render submission and dirty flushing, but before
     * {@link World#process()} returns.
     *
     * <p>This phase is appropriate for overlays, diagnostics, picking, gizmos,
     * application/editor integration, inspection, and mutations intended for a subsequent
     * frame. Current-frame Pixscape queue extraction and submission are already complete;
     * this hook must not be used to alter that submitted frame.</p>
     *
     * <p>The callback is invoked while each candidate Artemis World is being configured.
     * That candidate is not yet published by {@link #getWorld()}, which may still return the
     * previous World or {@code null}; use the callback's {@link WorldConfigurationBuilder}
     * argument to register fresh system instances. Artemis systems belong to exactly one
     * World and cannot be reused after disposal. The project bootstrap World created by
     * {@link #loadProject(FileHandle)} does not invoke application customizers. This method and
     * {@link #setConfigurationCustomizer(Consumer)} configure the same
     * post-render callback slot, so the most recent call replaces the previous callback.
     * Setting it does not insert systems into an already-built World; it applies on the next
     * runtime/scene World build.
     * Added systems execute synchronously on the thread calling {@link #render()}, normally
     * the LibGDX render thread; no thread-safety guarantee is provided.</p>
     *
     * @param customizer builder callback for post-render systems, or {@code null} to clear it
     * @return this engine
     */
    public PixscapeEngine setPostRenderSystemCustomizer(
            Consumer<WorldConfigurationBuilder> customizer) {
        this.postRenderSystemCustomizer = customizer;
        return this;
    }

    /**
     * Replaces Pixscape's default GPU submission system with an expert Artemis system.
     *
     * <p>Pixscape still performs synchronization, culling, draw-list construction, sorting,
     * Spatial composition, and {@link games.pixscape.runtime.system.RenderExtractFrameQueueSystem}
     * before the supplied system runs. The custom system runs after queue extraction and
     * before dirty flushing. It owns submission of that frame's engine-owned
     * {@link FrameRenderQueue}; Pixscape does not also run {@link RenderSubmitSystem}.</p>
     *
     * <p>Each entry is one drawable region. Submit its four vertices in BL, TL, TR, BR order
     * using FrameRenderQueue.drawX/drawY/drawU/drawV. Multiple entries may borrow the same
     * source tile slot and can bracket another entity. The atlas bounds describe the source
     * image for shader clamping. A rectangular UV pair cannot encode a sloped edge.</p>
     *
     * <p>The custom system is responsible for its GPU calls, any batch begin/end lifecycle,
     * and any render-stat reporting it requires. Engine getters provide borrowed access to
     * the queue, camera, layer state, internal {@link MetricsBatch}, and metrics; ownership
     * remains with Pixscape, so the custom system must not dispose those objects.</p>
     *
     * <p>The supplier is invoked while each candidate World is configured and may be invoked
     * again whenever scene/runtime lifecycle rebuilds the Artemis World. It must return a
     * non-null system suitable for the new World; callers must not assume that one system
     * instance can be reused across Worlds. The candidate World is not yet published through
     * {@link #getWorld()} when configuration occurs. Systems execute synchronously during
     * {@link #render()}, normally on the LibGDX render thread.</p>
     *
     * <p>Changing the supplier does not replace the submit system in an already-built World;
     * the selection applies on the next runtime/scene World build.</p>
     *
     * <p>Passing {@code null} restores the default {@link RenderSubmitSystem} for subsequent
     * World builds.</p>
     *
     * @param supplier supplier of a fresh custom submit system, or {@code null} for default submission
     * @return this engine
     */
    public PixscapeEngine setRenderSubmitSystemSupplier(Supplier<BaseSystem> supplier) {
        this.renderSubmitSystemSupplier = supplier;
        return this;
    }

    public PixscapeEngine setSystemProfiler(SystemProfiler profiler) {
        this.systemProfiler = SystemProfilers.orDisabled(profiler);
        return this;
    }

    public SystemProfiler getSystemProfiler() {
        return systemProfiler;
    }

    /**
     * Sets the LibGDX runtime log level used by this engine.
     *
     * <p>Accepted values are {@link Application#LOG_NONE}, {@link Application#LOG_ERROR},
     * {@link Application#LOG_INFO}, and {@link Application#LOG_DEBUG}. The configured
     * level is stored on the engine and applied immediately when {@link Gdx#app} is
     * available; otherwise it is applied during runtime initialization.</p>
     *
     * @param logLevel LibGDX log level constant
     * @return this engine for fluent configuration
     * @throws IllegalArgumentException if {@code logLevel} is not a standard LibGDX level
     */
    public PixscapeEngine setLogLevel(int logLevel) {
        validateLogLevel(logLevel);
        this.configuredLogLevel = logLevel;
        applyConfiguredLogLevel();
        return this;
    }

    /**
     * Returns the LibGDX runtime log level configured for this engine.
     *
     * <p>The default is {@link Application#LOG_INFO}.</p>
     */
    public int getLogLevel() {
        return configuredLogLevel;
    }

    // ---------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------

    /**
     * Loads {@code project.json} and initializes runtime state once.
     */
    public PixscapeEngine loadProject(FileHandle userRootDir) {
        requireOutsideRender();
        if (userRootDir == null) throw new GdxRuntimeException("userRootDir is null");
        if (loaded) {
            if (!this.userRootDir.path().equals(userRootDir.path())) {
                throw new IllegalStateException("Dispose the current project before loading a different project.");
            }
            return this;
        }
        this.userRootDir = userRootDir;
        this.runtimeProjectDir = userRootDir.child(RUNTIME_DIR_NAME);
        ensureFileAvailability();

        if (!runtimeProjectDir.exists()) {
            throw new GdxRuntimeException(
                    "Missing runtime project directory: " + runtimeProjectDir.path()
                            + " (expected '" + RUNTIME_DIR_NAME + "' under user root)"
            );
        }

        this.cfg = RuntimeProjectIO.loadProject(runtimeProjectDir);
        resetSceneAtlasTag();
        RuntimeProjectIO.loadAnimations(runtimeProjectDir, animationRegistry);
        RuntimeProjectIO.loadTileAnimations(runtimeProjectDir, animatedTileRegistry);
        tilesetProfiles = RuntimeProjectIO.loadTilesetProfiles(runtimeProjectDir);

        if (cfg.runtimeRootDir == null || isBlank(cfg.runtimeRootDir)) {
            cfg.runtimeRootDir = runtimeProjectDir.path();
        }

        if (cfg.scenes.size > 0) {
            initRuntime(cfg, runtimeProjectDir, false);
        } else {
            applyConfiguredLogLevel();
            disposeWorldAndRuntime();
        }

        loaded = true;

        return this;
    }

    /**
     * Checks whether the exact, case-sensitive scene name is declared in the loaded project configuration.
     * This does not check file availability or scene loading state, access disk, load a scene,
     * change the active scene, or resolve an empty name to the default scene.
     *
     * @param sceneName exact configured scene name
     * @return true if the name is declared in the project configuration
     * @throws IllegalStateException if {@link #loadProject(FileHandle)} has not completed
     * @throws IllegalArgumentException if sceneName is null
     */
    public boolean hasScene(String sceneName) {
        if (!loaded) {
            throw new IllegalStateException("loadProject() must be called before hasScene().");
        }
        if (sceneName == null) {
            throw new IllegalArgumentException("sceneName must not be null.");
        }
        return cfg.getSceneMeta(sceneName) != null;
    }

    /**
     * Loads a scene through the complete FILES, SCENE and RUNTIME readiness pipeline.
     *
     * <p>This is a blocking convenience where the platform can block. HTML cannot
     * synchronously wait for outstanding lazy network downloads; use
     * {@link #beginLoadScene(String)} there. On return, the scene is active and all
     * known heavyweight Runtime preparation is complete. Any declared default HUD
     * is already attached and accessible via {@link #getActiveHud()}.</p>
     *
     * <p>Loading uses the same pipeline as {@link #beginLoadScene(String)}. If failure occurs
     * after scene construction starts, the failed candidate is discarded and no scene remains
     * active; the previously active scene is not restored.</p>
     *
     * @param sceneName configured scene name; blank resolves through the current/default scene
     * @return this engine after the requested scene is active and ready
     * @throws IllegalArgumentException if the resolved scene is unknown
     * @throws RuntimeException         if file, scene, or Runtime preparation fails
     */
    public PixscapeEngine loadScene(String sceneName) {
        int initialVfxQuads = vfxReserve;
        if (!loaded) {
            loadProject(userRootDir);
        }
        SceneLoadHandleImpl handle = beginLoadScene(sceneName, initialVfxQuads);
        handle.update();
        if (isWebGlApplication() && handle.phase() == SceneLoadPhase.FILES
                && !handle.isFailed()) {
            IllegalStateException failure = new IllegalStateException(
                    "HTML cannot synchronously wait for outstanding scene downloads. "
                            + "Use beginLoadScene(...) and call SceneLoadHandle.update() "
                            + "from the render loop.");
            handle.fail(failure);
        }
        while (!handle.isReady() && !handle.isFailed()) handle.update();
        if (handle.isFailed()) throwSceneLoadFailure(handle.failure());
        return this;
    }

    /**
     * Starts a complete progressive scene load.
     *
     * <p>The operation includes exact file availability, scene construction and
     * Runtime availability. Call {@link SceneLoadHandle#update()} from the normal
     * application loop. Pixscape does not render a loading screen. This is the normal
     * HTML path when scene resources require deferred network downloads.</p>
     *
     * <p>Only one non-terminal handle may exist at a time. The handle advances synchronously on
     * the thread calling {@link SceneLoadHandle#update()}, normally the LibGDX render thread.
     * Reaching {@link SceneLoadPhase#READY} means the requested scene has already been published
     * as the active scene. A declared default HUD must be usable at that point.
     * Failure to install it fails the load in RUNTIME with the original exception.</p>
     *
     * <p>Before construction starts, a failure leaves any active scene untouched. Once scene
     * construction starts, the old Runtime World is retired; a later failure discards the failed
     * World and leaves the engine project-loaded with no active scene.</p>
     *
     * @param sceneName configured scene name; blank resolves through the current/default scene
     * @return the new engine-owned load handle
     * @throws IllegalStateException    if the project is not loaded or another load is active
     * @throws IllegalArgumentException if the resolved scene is unknown
     */
    public SceneLoadHandle beginLoadScene(String sceneName) {
        return beginLoadScene(sceneName, vfxReserve);
    }

    private SceneLoadHandleImpl beginLoadScene(String sceneName, int initialVfxQuads) {
        requireOutsideRender();
        if (!loaded) throw new IllegalStateException("loadProject() must be called before scene loading.");
        if (activeSceneLoad != null
                && !activeSceneLoad.isReady() && !activeSceneLoad.isFailed()) {
            throw new IllegalStateException("Another scene load is already active.");
        }
        String resolved = resolveSceneName(sceneName);
        SceneMetaRuntime meta = cfg.getSceneMeta(resolved);
        if (meta == null) {
            throw new IllegalArgumentException("Unknown scene: " + resolved);
        }
        lastSceneDefaultHudFailure = null;
        releasePendingSceneAvailability();
        // Pair the plan with its input, even if metadata changes during progressive loading.
        String atlasFile = meta.getClass() == SceneMetaRuntime.class ? meta.file : null;
        pendingSceneAvailability = new SceneAvailabilityPlan(
                fileAvailability, cfg, runtimeProjectDir, resolved, tilesetProfiles);
        activeSceneLoad = new SceneLoadHandleImpl(pendingSceneAvailability, initialVfxQuads, atlasFile);
        return activeSceneLoad;
    }

    /**
     * {@code SUPPORTED_EXPERT}: spawns an in-memory Game Object serialization fragment into the
     * currently loaded scene. The mutable fragment and raw result are not HIGH_LEVEL APIs.
     *
     * <p>The hierarchy is validated before its entities are published into the active world.</p>
     *
     * @param fragment   Game Object fragment to instantiate
     * @param rootWorldX world-space X coordinate of the new root
     * @param rootWorldY world-space Y coordinate of the new root
     * @return the placed instance, including its root and members
     * @throws IllegalStateException if no world is initialized
     */
    public SpawnResult spawnGameObjectFragment(
            GameObjectRuntimeFragment fragment, float rootWorldX, float rootWorldY) {
        if (world == null || !sceneLoaded) {
            throw new IllegalStateException("No scene is active. Call loadScene() successfully first.");
        }
        if (activeSceneMeta == null) {
            throw new IllegalStateException(
                    "Active scene metadata is required to allocate stable identities.");
        }
        GameObjectRuntimeFragmentSpawner spawner =
                new GameObjectRuntimeFragmentSpawner(
                        identityRegistry, activeSceneMeta, atlasRuntimeService);
        return spawner.spawn(world, fragment, rootWorldX, rootWorldY);
    }

    /**
     * Spawns a scene-prepared Game Object asset by name.
     *
     * <p>The definition must be declared in scene Runtime Availability. Loading validates and
     * prepares it once before READY; any number of independent instances can then be spawned.</p>
     * <p>Returns only after composed transforms, materializable bodies and all authored joints
     * are ready, without stepping or processing the World. Native creation under a Box2D lock
     * is rejected before mutation; use {@link #spawnGameObjectDeferred} from contact callbacks.</p>
     *
     * @param name       Game Object name or canonical logical asset ID
     * @param rootWorldX world-space X coordinate of the new root
     * @param rootWorldY world-space Y coordinate of the new root
     * @return the complete spawned instance
     * @throws IllegalStateException if the project or world is not initialized
     */
    public GameObjectInstance spawnGameObject(String name, float rootWorldX, float rootWorldY) {
        return spawnGameObject(name, rootWorldX, rootWorldY, 0);
    }

    /** Same spawn contract, targeting an exported scene-layer index. */
    public GameObjectInstance spawnGameObject(String name, float rootWorldX, float rootWorldY, int layerIndex) {
        if (!sceneLoaded || activeSceneAvailability == null || world == null) {
            throw new IllegalStateException("No scene is active. Call loadScene() successfully first.");
        }
        String logicalId = GameObjectAssetId.normalize(name);
        return spawnPreparedGameObject(logicalId, rootWorldX, rootWorldY, layerIndex, null);
    }

    private GameObjectInstance spawnPreparedGameObject(String logicalId, float x, float y,
                                                       int layerIndex, EntityRef capturedDestination) {
        return spawnPreparedGameObject(logicalId, activeSceneAvailability.requireGameObject(logicalId),
                x, y, layerIndex, capturedDestination, 1f, Footprints.KEEP_AUTHORED);
    }

    private GameObjectInstance spawnPreparedGameObject(String logicalId,
            GameObjectRuntimeFragmentSpawner.PreparedGameObject model, float x, float y,
            int layerIndex, EntityRef capturedDestination, float size, Footprints footprints) {
        api(); // Initializes the shared API-owned layer resolver if needed.
        int destination = publicApi.requireGameObjectSpawnLayer(layerIndex, model.hasFootprints());
        if (capturedDestination != null
                && (!capturedDestination.exists() || capturedDestination.entityId() != destination)) {
            throw new IllegalStateException("Deferred Game Object destination was removed or replaced: layer index " + layerIndex + ".");
        }
        SpawnResult result = activeSceneAvailability.spawnGameObject(world, logicalId, x, y, layerIndex, size, footprints);
        return new SpawnedGameObjectInstance(world, result, api().entities(),
                model.memberNames());
    }

    /** Acquires or explicitly reloads a scene-local immutable definition, never an instance. */
    public GameObjectFactory prepareGameObject(String name, FileHandle readyFile) {
        if (!sceneLoaded || activeSceneAvailability == null || world == null) {
            throw new IllegalStateException("No scene is READY for Game Object preparation.");
        }
        final String logicalId = GameObjectAssetId.normalize(name);
        final SceneAvailabilityPlan scene = activeSceneAvailability;
        final GameObjectRuntimeFragmentSpawner.PreparedGameObject model = readyFile == null
                ? scene.requireGameObject(logicalId) : scene.prepareGameObject(readyFile, logicalId);
        final Object preparationIdentity = model.preparationIdentity();
        final int count = model.memberNames().memberCount();
        return new GameObjectFactory() {
            private final GameObjectMemberInfo[] members = bindMembers();

            private GameObjectMemberInfo[] bindMembers() {
                GameObjectMemberInfo[] views = new GameObjectMemberInfo[count];
                for (int i = 0; i < count; i++) {
                    final int index = i;
                    views[i] = new GameObjectMemberInfo() {
                        @Override
                        public boolean hasAnimation(int animationId) {
                            return current().hasAnimation(index, animationId);
                        }

                        @Override
                        public void copyPlacement(float size, MemberPlacement out) {
                            current().copyPlacement(index, size, out);
                        }
                    };
                }
                return views;
            }

            private GameObjectRuntimeFragmentSpawner.PreparedGameObject current() {
                if (sceneLoaded && activeSceneAvailability == scene && world != null) {
                    GameObjectRuntimeFragmentSpawner.PreparedGameObject prepared = scene.requireGameObject(logicalId);
                    if (prepared.preparationIdentity() == preparationIdentity) {
                        return prepared;
                    }
                }
                throw new IllegalStateException("Game Object factory was retired; prepare it again for the current scene/asset.");
            }

            @Override
            public GameObjectMemberInfo requireMemberInfo(String name) {
                return members[requireMemberIndex(current().memberNames(), name)];
            }

            @Override
            public GameObjectInstance spawn(float x, float y, int layerIndex) {
                return spawnScaled(x, y, layerIndex, 1f, Footprints.KEEP_AUTHORED);
            }

            @Override
            public GameObjectInstance spawnScaled(float x, float y, int layerIndex, float size, Footprints footprints) {
                return spawnPreparedGameObject(logicalId, current(), x, y, layerIndex, null, size, footprints);
            }

            @Override
            public int nodeCount() {
                return current().nodeCount();
            }

            @Override
            public int jointCount() {
                return current().jointCount();
            }
        };
    }

    private static int requireMemberIndex(GameObjectRuntimeFragmentSpawner.PreparedMemberNames memberNames, String name) {
        int index = memberNames.find(name);
        if (index == -1) {
            throw new IllegalArgumentException("Ambiguous Game Object member name: " + name);
        }
        if (index == -2) {
            throw new IllegalArgumentException("Missing Game Object member name: " + name);
        }
        return index;
    }

    /**
     * See {@link GameObjectsAPI#spawnDeferred} for scheduling, completion and cancellation.
     */
    public void spawnGameObjectDeferred(String name, float x, float y,
                                        Consumer<GameObjectInstance> success, Consumer<Throwable> failure) {
        spawnGameObjectDeferred(name, x, y, 0, success, failure);
    }

    /** Captures the resolved layer incarnation; errors retain the existing queued callback channel. */
    public void spawnGameObjectDeferred(String name, float x, float y, int layerIndex,
                                        Consumer<GameObjectInstance> success, Consumer<Throwable> failure) {
        if (success == null || failure == null) throw new IllegalArgumentException("Spawn callbacks are required.");
        if (!sceneLoaded || activeSceneAvailability == null || world == null) {
            throw new IllegalStateException("No scene is READY for a deferred Game Object spawn.");
        }
        EntityRef destination = null;
        Throwable destinationFailure = null;
        try {
            api();
            destination = api().entities().ofEntityId(publicApi.requireGameObjectSpawnLayer(layerIndex, false));
        } catch (RuntimeException | Error problem) {
            destinationFailure = problem;
        }
        pendingGameObjectSpawns.addLast(new DeferredGameObjectSpawn(
                activeSceneAvailability, world, name, x, y, layerIndex, destination, destinationFailure, success, failure));
    }

    private final class DeferredGameObjectSpawn {
        final SceneAvailabilityPlan scene;
        final World targetWorld;
        final String name;
        final float x, y;
        final int layerIndex;
        final EntityRef destination;
        final Throwable destinationFailure;
        final Consumer<GameObjectInstance> success;
        final Consumer<Throwable> failure;

        DeferredGameObjectSpawn(SceneAvailabilityPlan scene, World targetWorld, String name, float x, float y,
                                int layerIndex, EntityRef destination, Throwable destinationFailure,
                                Consumer<GameObjectInstance> success, Consumer<Throwable> failure) {
            this.scene = scene;
            this.targetWorld = targetWorld;
            this.name = name;
            this.x = x;
            this.y = y;
            this.layerIndex = layerIndex;
            this.destination = destination;
            this.destinationFailure = destinationFailure;
            this.success = success;
            this.failure = failure;
        }

        void execute() {
            GameObjectInstance instance;
            try {
                if (scene != activeSceneAvailability || targetWorld != world || !sceneLoaded) {
                    throw new IllegalStateException("Deferred Game Object spawn cancelled: its scene or World was retired.");
                }
                if (destinationFailure != null) {
                    fail(destinationFailure);
                    return;
                }
                instance = spawnPreparedGameObject(GameObjectAssetId.normalize(name), x, y, layerIndex, destination);
            } catch (RuntimeException | Error problem) {
                fail(problem);
                return;
            }
            try {
                success.accept(instance);
            } catch (RuntimeException | Error problem) {
                logSpawnCallbackFailure(problem);
            }
        }

        void fail(Throwable problem) {
            try {
                failure.accept(problem);
            } catch (RuntimeException | Error callbackProblem) {
                logSpawnCallbackFailure(callbackProblem);
            }
        }
    }

    private static void logSpawnCallbackFailure(Throwable problem) {
        if (Gdx.app != null) Gdx.app.error("GameObjectSpawn", "Spawn callback failed.", problem);
    }

    private void deliverGameObjectSpawns() {
        if (deliveringGameObjectSpawns != null || pendingGameObjectSpawns.size == 0) return;
        if (box2dWorldService != null && box2dWorldService.world != null
                && box2dWorldService.world.isLocked()) return;
        // Detach this batch: callback submissions always belong to a later render.
        deliveringGameObjectSpawns = pendingGameObjectSpawns;
        pendingGameObjectSpawns = new Queue<>();
        try {
            while (deliveringGameObjectSpawns.size > 0) deliveringGameObjectSpawns.removeFirst().execute();
        } finally {
            deliveringGameObjectSpawns = null;
        }
    }

    private void cancelGameObjectSpawns() {
        if (pendingGameObjectSpawns.size == 0
                && (deliveringGameObjectSpawns == null || deliveringGameObjectSpawns.size == 0)) return;
        Queue<DeferredGameObjectSpawn> cancelled = pendingGameObjectSpawns;
        pendingGameObjectSpawns = new Queue<>();
        IllegalStateException reason = new IllegalStateException(
                "Deferred Game Object spawn cancelled: its scene or World was retired.");
        while (cancelled.size > 0) cancelled.removeFirst().fail(reason);
        if (deliveringGameObjectSpawns != null) {
            while (deliveringGameObjectSpawns.size > 0) deliveringGameObjectSpawns.removeFirst().fail(reason);
        }
    }

    private static final class SpawnedGameObjectInstance implements GameObjectInstance {
        private final EntityRef root;
        private final EntityRef[] members;
        private final GameObjectRuntimeFragmentSpawner.PreparedMemberNames memberNames;

        SpawnedGameObjectInstance(World world, SpawnResult result, EntitiesAPI entities,
                                  GameObjectRuntimeFragmentSpawner.PreparedMemberNames memberNames) {
            this.memberNames = memberNames;
            root = entities.ofEntityId(result.rootEntityId());
            IntBag created = result.createdEntityIds();
            ComponentMapper<GameObjectMemberComponent> membership =
                    world.getMapper(GameObjectMemberComponent.class);
            members = new EntityRef[memberNames.memberCount()];
            int index = 0;
            for (int i = 0; i < created.size(); i++) {
                int entityId = created.get(i);
                if (!membership.has(entityId)) {
                    continue;
                }
                EntityRef ref = entities.ofEntityId(entityId);
                members[index++] = ref;
            }
        }

        @Override
        public EntityRef root() {
            return root;
        }

        @Override
        public EntityRef[] members() {
            EntityRef[] snapshot = new EntityRef[members.length];
            System.arraycopy(members, 0, snapshot, 0, members.length);
            return snapshot;
        }

        @Override
        public EntityRef requireMember(String name) {
            return members[requireMemberIndex(memberNames, name)];
        }

        @Override
        public boolean exists() {
            return root != null && root.exists();
        }

        @Override
        public void despawn() {
            if (root != null) root.remove();
        }
    }

    private void rebuildWorld(RuntimeConfig config,
                              FileHandle projectDir,
                              SceneMetaRuntime meta, int initialVfxQuads) {

        if (config == null) throw new IllegalArgumentException("config is null");
        if (projectDir == null) throw new IllegalArgumentException("projectDir is null");
        if (worldCamera == null) worldCamera = new OrthographicCamera();

        if (box2dSyncSystem != null) {
            box2dSyncSystem.setStepEnabled(false);
            box2dSyncSystem.setEnabled(false);
            box2dSyncSystem.setBox2d(null);
        }
        box2dSyncSystem = null;

        identityRegistry.bind(null, null);
        disposeWorld();

        if (box2dWorldService != null) {
            box2dWorldService.dispose();
            box2dWorldService = null;
        }

        dynamicEntityState = new DynamicEntityRenderState();
        drawList = new DrawList();
        frameQueue = new FrameRenderQueue(false);
        projectVfxPending = false;
        vfxState = initialVfxQuads == 0 ? new VfxRenderState() : new VfxRenderState(initialVfxQuads);
        tiledState = new TiledRenderState();

        GLCaps caps = GLCaps.detect();
        new RenderContext(dynamicEntityState, layerState, drawList, frameQueue, vfxState, tiledState, metricsBatch, caps);

        applyAmbientFromMeta(meta);
        int defaultShaderIdx = ShaderRegistry.indexOf(defaultShaderName);
        FileHandle effectsRoot = resolveEffectsRoot(projectDir, config);

        OrthographicCamera camera = worldCamera;
        WorldBootstrapResult result =
                WorldConfigFactory.buildWorld(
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
                        createRenderSubmitSystemSupplier(),
                        meta,
                        0,
                        animatedTileRegistry,
                        animationRegistry,
                        tilesetProfiles,
                        systemProfiler,
                        preRenderSystemCustomizer,
                        postRenderSystemCustomizer
                );

        world = result.getWorld();
        sceneCamera = camera;
        bindRuntimeRegistries(meta);

        box2dSyncSystem = world.getSystem(Box2dSyncSystem.class);
        if (box2dSyncSystem != null) {
            box2dSyncSystem.setEnabled(false);
            box2dSyncSystem.setStepEnabled(false);
        }

    }

    private SceneCamera cameraControl() {
        if (!sceneLoaded || sceneCamera == null) {
            throw new IllegalStateException("Camera control requires a READY scene.");
        }
        if (cameraControl == null) {
            cameraControl = new SceneCamera(sceneCamera, api().ecs());
        }
        return cameraControl;
    }

    /** The scene owns its pooled executions. Unused scenes need no action storage or listener. */
    ActionExecutions actions() {
        if (!sceneLoaded || world == null) {
            throw new IllegalStateException("Actions require a READY scene.");
        }
        if (actions == null) {
            actions = new ActionExecutions(api());
        }
        return actions;
    }

    /**
     * Sets the active Artemis World's delta, advances scene actions, then advances the HUD once.
     *
     * <p>This method does not call {@link World#process()} and does not by itself advance
     * the complete world simulation. It does call Scene2D act for an active HUD, including
     * when no World exists. Normal usage calls it once before {@link #render()}.</p>
     *
     * @param dt frame delta time in seconds
     * @throws IllegalArgumentException if the delta is not finite, before any frame state changes
     */
    public void update(float dt) {
        if (!Float.isFinite(dt)) {
            throw new IllegalArgumentException("Frame delta must be finite.");
        }
        if (world != null) {
            world.setDelta(dt);
        }
        if (actions != null && sceneLoaded) {
            actions.advance(dt);
        }
        if (cameraControl != null && sceneLoaded) {
            cameraControl.advance(dt);
        }
        if (hudScreenRuntime != null) {
            hudScreenRuntime.act(dt);
        }
    }

    /**
     * Synchronously processes the configured Artemis World, draws the independent HUD above it,
     * and then flushes deferred atlas disposals.
     *
     * <p>Despite its name, this is more than a stateless GPU draw call. Depending on Runtime
     * configuration, the {@link World#process()} pass includes physics/runtime systems,
     * animation, geometry and render synchronization, culling, custom pre-render systems,
     * draw-list construction, sorting, Spatial composition, frame-queue extraction,
     * default or custom submission, dirty flushing, and custom post-render systems. All
     * systems run synchronously on the calling thread, normally the LibGDX render thread;
     * the engine and its render integration objects are not thread-safe.</p>
     *
     * <p>Ordinary LibGDX rendering does not require a system hook:</p>
     * <pre>{@code
     * engine.update(delta);
     *
     * // Optional application rendering before Pixscape.
     * // Begin and end the application's own Batch normally.
     *
     * engine.render();
     *
     * // Optional application rendering after Pixscape.
     * // Begin and end the application's own Batch normally.
     * }</pre>
     *
     * <p>The HUD pass is never mixed into the ECS draw list and runs after world processing.
     * A HUD may draw even when no World exists.</p>
     *
     * <p>With default submission, Pixscape calls {@link MetricsBatch#begin} and
     * {@link MetricsBatch#end} and the internal batch is ended before this method returns
     * normally. Pixscape owns and closes that batch; callers must not dispose it. External
     * callers own their separate LibGDX batches and may use them before or after Pixscape once
     * each batch's own begin/end lifecycle is respected.</p>
     *
     * <p>Pixscape does not capture and restore the caller's complete OpenGL state. Submission
     * binds shader programs and textures and changes blending; concrete internal batches may
     * also select texture unit zero and change depth-mask state. Framebuffer, viewport,
     * scissor, culling, depth state, and color mask are not preserved as a caller-state
     * snapshot. External rendering after this call must establish every GL state it relies
     * on rather than assuming the pre-Pixscape state was restored.</p>
     */
    public void render() {
        render(null);
    }

    /**
     * One-frame observation after world submission, before HUD and deferred texture disposal.
     * The callback is not an ECS system and is never retained across scene loading.
     */
    public void render(Runnable afterWorld) {
        if (activeSceneLoad != null
                && !activeSceneLoad.isReady() && !activeSceneLoad.isFailed()) return;
        requireOutsideRender();
        restoreGraphics(activeSceneAvailability);
        if (world != null) {
            // Deferred completions can synchronously replace the world and its drawing scope.
            deliverGameObjectSpawns();
        }
        SceneDrawing frame = drawing;
        if (frame != null) {
            frame.beginFrame();
        }
        rendering = true;
        try {
            if (world != null) {
                processWorld();
                if (afterWorld != null) {
                    afterWorld.run();
                }
            }
            if (frame != null) {
                frame.screen(false);
            }
            if (hudScreenRuntime != null) {
                hudScreenRuntime.draw();
            }
            if (frame != null) {
                frame.screen(true);
            }
        } finally {
            rendering = false;
            if (frame != null) {
                frame.finishFrame();
            }
        }
        if (atlasRuntimeService != null) {
            atlasRuntimeService.flushDeferredDisposals();
        }
    }

    /**
     * Sets the borrowed Runtime camera's viewport dimensions and resizes the independent HUD.
     *
     * <p>Pixscape does not own or dispose a camera supplied through
     * {@link #setWorldCamera(OrthographicCamera)}.</p>
     */
    public void resize(int w, int h) {
        requireOutsideRender();
        if (worldCamera != null) {
            worldCamera.viewportWidth = w;
            worldCamera.viewportHeight = h;
            if (cameraControl != null && worldCamera == sceneCamera) {
                cameraControl.refresh();
            } else {
                worldCamera.update();
            }
        }
        if (hudScreenRuntime != null) hudScreenRuntime.resize(w, h);
    }

    /**
     * Returns the input bridge for the active HUD. Applications should place it before World
     * input in their {@code InputMultiplexer} so handled widget gestures are not duplicated.
     */
    public InputProcessor getHudInputProcessor() {
        if (hudScreenRuntime == null) {
            throw new IllegalStateException("PixscapeEngine must be initialized before HUD input is requested.");
        }
        return hudScreenRuntime.inputProcessor();
    }

    /**
     * Returns the currently active, engine-owned HUD, or {@code null} when no HUD is active.
     *
     * <p>The returned object is borrowed and is the live native Scene2D actor tree; applications
     * must not dispose it or its shared resources. The same instance is returned while that HUD
     * remains active. Its actors may be accessed and mutated directly on the LibGDX render thread.
     * References become invalid when the HUD is replaced or removed, the Scene changes, or this
     * engine is disposed. A retained Java reference does not extend the lifetime of its resources;
     * reacquire the HUD and reattach application listeners after each activation.</p>
     *
     * <p>At READY a declared default HUD is attached to its Stage. A scene without a default
     * starts with no HUD. This method also returns {@code null} after {@link #dispose()}.</p>
     */
    public MaterializedHud getActiveHud() {
        if (hudScreenRuntime == null) return null;
        ActiveHudScreen activeScreen = hudScreenRuntime.activeScreen();
        if (activeScreen == null || activeScreen.isDisposed()) return null;
        return activeScreen.materializedHud();
    }

    /**
     * Returns the cause of the most recent default HUD activation failure, or {@code null}.
     *
     * <p>Secondary diagnostic only. Default activation failure fails the load. Consult
     * {@link SceneLoadHandle#failure()} or the exception from {@link #loadScene(String)}.
     * Cleanup preserves this cause until another scene load starts or the engine is disposed.
     * File preparation failures do not set it.</p>
     */
    public Throwable getLastHudFailure() {
        return lastSceneDefaultHudFailure;
    }

    /**
     * Returns whether the active HUD's native Stage currently owns keyboard focus.
     */
    public boolean hasHudKeyboardFocus() {
        if (hudScreenRuntime == null) {
            throw new IllegalStateException("PixscapeEngine must be initialized before HUD focus is requested.");
        }
        return hudScreenRuntime.hasKeyboardFocus();
    }

    /**
     * Disposes world and runtime resources; the instance must be reinitialized afterwards.
     */
    public void dispose() {
        requireOutsideRender();
        if (activeSceneLoad != null && !activeSceneLoad.isReady() && !activeSceneLoad.isFailed()) {
            activeSceneLoad.fail(new IllegalStateException("Scene loading cancelled by engine disposal"));
        }
        disposeWorldAndRuntime();
        animationRegistry.clear();
        releasePendingSceneAvailability();
        releaseActiveSceneAvailability();
        if (fileAvailability != null) {
            fileAvailability.dispose();
            fileAvailability = null;
        }

        loaded = false;
        sceneLoaded = false;
        activeSceneMeta = null;
        activeSceneLoad = null;
        resetSceneAtlasTag();
        assetManagerConfigurationLocked = false;
    }

    /**
     * Supplies the camera borrowed by subsequently built Runtime Worlds.
     *
     * <p>The configured engine field changes immediately, but systems in an already-built
     * World retain the camera reference captured when that World was constructed. Configure
     * the camera before runtime initialization or a World rebuild when possible; a late
     * replacement is used by systems after the next World build and does not retroactively
     * rewire existing systems. This also applies during progressive loading between World
     * construction and READY. Culling, parallax, default rendering and drawing projections
     * all use the camera borrowed at construction. Pixscape never disposes it.</p>
     *
     * <p>To move the current view, mutate that instance between frames and call
     * {@link OrthographicCamera#update()}. Default submission also updates its camera.
     * {@link #resize(int, int)} updates the configured camera. To switch instances,
     * configure the replacement before loading the scene again and register new drawings
     * at READY. Passing {@code null} allows a later build to create the default camera.</p>
     *
     * @param cam borrowed application camera, or {@code null} for a later default
     * @return this engine
     */
    public PixscapeEngine setWorldCamera(OrthographicCamera cam) {
        requireOutsideRender();
        this.worldCamera = cam;
        return this;
    }

    /**
     * Returns the borrowed expert physics service for the current World, or {@code null}.
     */
    public Box2dWorldService getBox2dWorldService() {
        return box2dWorldService;
    }

    /**
     * Returns the borrowed expert physics synchronization system for the current World.
     */
    public Box2dSyncSystem getBox2dSyncSystem() {
        return box2dSyncSystem;
    }

    /**
     * Returns a borrowed mapper from the current World.
     *
     * @throws IllegalStateException if no World is active
     */
    public <T extends Component> ComponentMapper<T> mapper(Class<T> type) {
        if (world == null) throw new IllegalStateException("World is not initialized.");
        return world.getMapper(type);
    }

    /**
     * Returns a borrowed system from the current World.
     *
     * @throws IllegalStateException if no World is active
     */
    public <T extends BaseSystem> T system(Class<T> type) {
        if (world == null) throw new IllegalStateException("World is not initialized.");
        return world.getSystem(type);
    }

    public IdentityRegistry getIdentityRegistry() {
        return identityRegistry;
    }

    public TagRegistry getTagRegistry() {
        return tagRegistry;
    }

    public ShaderRegistry getShaderRegistry() {
        return ShaderRegistry.getInstance();
    }

    public TileAnimationRegistry getAnimatedTileRegistry() {
        return animatedTileRegistry;
    }

    public AnimationRegistry getAnimationRegistry() {
        return animationRegistry;
    }

    public RuntimeTilesetProfiles getTilesetProfiles() {
        return tilesetProfiles;
    }

    /**
     * Returns the high-level API facade for runtime gameplay access.
     *
     * <p>The returned instance is cached for this engine instance and
     * coexists with direct engine/ECS access methods.</p>
     */
    public PixscapeAPI api() {
        if (publicApi == null) {
            publicApi = new PixscapeApiImpl(this, () -> actions().facade, this::cameraControl);
        }
        return publicApi;
    }

    public int findEntityByStableId(int stableId) {
        IdentityRegistry registry = getIdentityRegistry();
        return registry.findByStableId(stableId);
    }

    public int firstEntityByName(String name) {
        IdentityRegistry registry = getIdentityRegistry();
        return registry.firstByName(name);
    }

    public void findEntitiesByName(String name, IntBag out) {
        if (out == null) {
            throw new IllegalArgumentException("out is null");
        }
        out.setSize(0);
        if (name == null || isBlank(name)) {
            return;
        }
        IdentityRegistry registry = getIdentityRegistry();
        if (registry == null) {
            return;
        }
        IntArray hits = registry.getByName(name);
        for (int i = 0; i < hits.size; i++) {
            out.add(hits.get(i));
        }
    }

    public int firstEntityByTag(String tag) {
        if (tag == null || isBlank(tag)) {
            return -1;
        }
        TagRegistry registry = getTagRegistry();
        return registry != null ? registry.first(tag) : -1;
    }

    public void findEntitiesByTag(String tag, IntBag out) {
        if (out == null) {
            throw new IllegalArgumentException("out is null");
        }
        out.setSize(0);
        if (tag == null || isBlank(tag)) {
            return;
        }
        TagRegistry registry = getTagRegistry();
        if (registry == null) {
            return;
        }
        IntArray hits = registry.get(tag);
        for (int i = 0; i < hits.size; i++) {
            out.add(hits.get(i));
        }
    }

    // ---------------------------------------------------------------------
    // Getters
    // ---------------------------------------------------------------------

    /**
     * Returns the borrowed expert project configuration owned by this engine.
     */
    public RuntimeConfig config() {
        return cfg;
    }

    /**
     * Returns borrowed metadata for the active scene, or {@code null} when none is active.
     */
    public SceneMetaRuntime getActiveSceneMeta() {
        return activeSceneMeta;
    }

    public FileHandle userRootDir() {
        return userRootDir;
    }

    public FileHandle runtimeProjectDir() {
        return runtimeProjectDir;
    }

    /**
     * Returns the borrowed current Artemis World, including a bootstrap or explicitly empty World,
     * or {@code null} when none exists. A non-null World does not imply a READY scene.
     * Callers must reacquire it after scene replacement and must not dispose or process it.
     */
    public World getWorld() {
        return world;
    }

    /**
     * Returns the camera borrowed by the current Runtime configuration.
     *
     * <p>This is the camera currently configured on the engine. After a late
     * {@link #setWorldCamera(OrthographicCamera)} call, it can differ from the reference held
     * by systems in an already-built World until the next World build. Keep the instance
     * used to build the scene to move the active view and call {@link OrthographicCamera#update()}
     * on it between frames. Reload the scene to use a replacement. The application owns a
     * supplied camera; Pixscape never disposes it. Pixscape reads captured camera references
     * during core rendering and default submission updates them; callers must not assume
     * exclusive mutation during {@link #render()}.</p>
     */
    public OrthographicCamera getCamera() {
        return worldCamera;
    }

    /**
     * Returns the engine-owned derived SOA for synchronized dynamic ECS render sources.
     *
     * <p>Core synchronization writes it before the pre-render phase. Expert mutation is
     * phase-sensitive and must preserve its invariants; it is not authored scene state.
     * Reacquire it after scene/runtime World rebuilds, and never dispose it.</p>
     */
    public DynamicEntityRenderState getDynamicEntityRenderState() {
        return dynamicEntityState;
    }

    /**
     * Returns engine-owned derived layer render state built from authored layer components.
     *
     * <p>It is current after core synchronization and is consumed by later render phases.
     * Expert mutation is phase-sensitive. Reacquire it after lifecycle rebuilds and do not
     * dispose it.</p>
     */
    public LayerStateSOA getLayerState() {
        return layerState;
    }

    /**
     * Returns the engine-owned frame-local draw-list workspace.
     *
     * <p>Pixscape builds, sorts, and Spatially composes this list after pre-render systems,
     * then extracts the frame queue from it. It is derived data, is reset each frame, and
     * must not be retained as persistent scene state or disposed. Direct mutation outside
     * the owning pipeline phases is unsupported.</p>
     */
    public DrawList getDrawList() {
        return drawList;
    }

    /**
     * Returns the engine-owned, frame-local submit queue.
     *
     * <p>{@link games.pixscape.runtime.system.RenderExtractFrameQueueSystem} populates this
     * derived queue after build, sort, and Spatial composition. A default or custom submit
     * system sees it immediately after extraction. Its entries are not authored or persistent
     * scene state and may change on every frame. Mutation is an expert, phase-sensitive
     * operation; callers must not dispose the queue or retain entry assumptions across
     * scene/runtime World rebuilds.</p>
     */
    public FrameRenderQueue getFrameQueue() {
        return frameQueue;
    }

    /**
     * Returns the engine-owned frame-local VFX render-source SOA.
     *
     * <p>Core VFX synchronization clears and populates it before pre-render systems, and the
     * draw-list pipeline consumes it afterward. Expert current-frame production is
     * phase-sensitive. It is derived data; do not retain entries across frames/rebuilds or
     * dispose it.</p>
     */
    public VfxRenderState getVfxState() {
        if (projectVfxPending) {
            // Match the documented factory reserve before the first public access.
            if (vfxState.activeCount == 0) {
                vfxState.setCapacity(16384);
            } else {
                vfxState.ensureCapacity(16384);
            }
            projectVfxPending = false;
        }
        return vfxState;
    }

    /**
     * Returns Pixscape's borrowed expert view of the engine-owned internal batch.
     *
     * <p>Default submission owns its begin/end lifecycle and the engine closes it during
     * disposal. A custom submitter that elects to use it assumes responsibility for a correct
     * per-frame begin/end sequence and must leave it ended before returning. Callers must not
     * close or dispose it and should reacquire it after runtime reinitialization.</p>
     */
    public MetricsBatch getMetricsBatch() {
        return metricsBatch;
    }

    /**
     * Returns engine-owned mutable metrics for the current rendering lifecycle.
     *
     * <p>Render systems update this derived diagnostic object. It is not scene state, is not
     * thread-safe, may be replaced during runtime reinitialization, and must not be disposed.</p>
     */
    public RenderStats getRenderStats() {
        return stats;
    }

    /**
     * Returns the borrowed expert rolling render-statistics sink owned by this engine.
     */
    public RenderStatsSink getRenderStatsSink() {
        return statsSink;
    }

    /**
     * Returns the borrowed expert atlas service; published atlas contents are lifecycle-bound.
     */
    public AtlasRuntimeService getAtlasRuntimeService() {
        return atlasRuntimeService;
    }

    public String getCurrentSceneAtlasTag() {
        SceneMetaRuntime meta = cfg == null ? null : cfg.getCurrentSceneMeta();
        // Expert metadata is mutable. Only the immutable file string determines the tag.
        if (meta != null && meta.getClass() != SceneMetaRuntime.class) {
            // A custom getFile() need not return the backing field.
            return atlasTagOrMain(RuntimeConfig.sceneDirName(meta));
        }
        String file = meta == null ? null : meta.file;
        if (file != sceneAtlasFile) {
            sceneAtlasTag = atlasTagOrMain(RuntimeConfig.sceneDirName(meta));
            sceneAtlasFile = file;
        }
        return sceneAtlasTag;
    }

    private static String atlasTagOrMain(String tag) {
        return tag == null || isBlank(tag) ? "main" : tag;
    }

    private void resetSceneAtlasTag() {
        sceneAtlasFile = null;
        sceneAtlasTag = "main";
    }

    public String getDefaultShaderName() {
        return defaultShaderName;
    }

    // ---------------------------------------------------------------------
    // Internal init / reset
    // ---------------------------------------------------------------------

    private Supplier<BaseSystem> createRenderSubmitSystemSupplier() {
        if (renderSubmitSystemSupplier != null) {
            return renderSubmitSystemSupplier;
        }
        return createDefaultRenderSubmitSystemSupplier();
    }

    private Supplier<BaseSystem> createDefaultRenderSubmitSystemSupplier() {
        // A system customizer can change the next camera before this supplier runs.
        OrthographicCamera camera = worldCamera;
        return () -> {
            RenderSubmitSystem submit = new RenderSubmitSystem(
                    layerState,
                    frameQueue,
                    camera,
                    ambientMulR,
                    ambientMulG,
                    ambientMulB,
                    metricsBatch,
                    stats,
                    statsSink,
                    forwardLighting
            );
            submit.setUseNormalMaps(useNormalMaps);
            return submit;
        };
    }

    private void retireWorldBindings() {
        if (actions != null) {
            actions.retire();
            actions = null;
        }
        if (cameraControl != null) {
            cameraControl.retire();
            cameraControl = null;
        }
        sceneCamera = null;
        if (drawing != null) {
            drawing.retire();
            drawing = null;
        }
        if (publicApi != null) {
            publicApi.onWorldRetired();
        }
    }

    private void disposeWorld() {
        retireWorldBindings();
        if (world == null) {
            return;
        }
        try {
            world.dispose();
        } finally {
            world = null;
            // Application system disposal may query the API and rebind it to the retiring World.
            if (publicApi != null) {
                publicApi.onWorldRetired();
            }
        }
    }

    /**
     * Disposes world and GPU-side runtime resources.
     */
    private void disposeWorldAndRuntime() {
        sceneLoaded = false;
        cancelGameObjectSpawns();
        identityRegistry.bind(null, null);

        if (hudScreenRuntime != null) {
            hudScreenRuntime.dispose();
            hudScreenRuntime = null;
        }
        lastSceneDefaultHudFailure = null;

        if (activeSceneAvailability != null) activeSceneAvailability.releaseHudResources();
        // World after HUD; World systems may still touch their own services.
        disposeWorld();

        // Box2D service after world dispose
        if (box2dWorldService != null) {
            box2dWorldService.dispose();
            box2dWorldService = null;
        }
        box2dSyncSystem = null;

        if (metricsBatch != null) {
            metricsBatch.close();
            metricsBatch = null;
        }

        if (atlasRuntimeService != null) {
            atlasRuntimeService.unloadAll();
            atlasRuntimeService = null;
        }
        releaseActiveSceneAvailability();

        dynamicEntityState = null;
        layerState = null;
        drawList = null;
        frameQueue = null;
        projectVfxPending = false;
        vfxState = null;
        tiledState = null;
        stats = null;
        statsSink = null;
        defaultShaderName = null;
        tagRegistry.bind(null);
        ShaderRegistry.disposeAll();
    }

    private void discardFailedSceneLoad(Throwable failure) {
        sceneLoaded = false;
        activeSceneMeta = null;
        identityRegistry.bind(null, null);

        if (box2dSyncSystem != null) {
            box2dSyncSystem.setStepEnabled(false);
            box2dSyncSystem.setEnabled(false);
            box2dSyncSystem.setBox2d(null);
        }
        box2dSyncSystem = null;

        cleanupAfterFailure(failure, this::disposeWorld);
        if (box2dWorldService != null) {
            cleanupAfterFailure(failure, box2dWorldService::dispose);
            box2dWorldService = null;
        }
        tagRegistry.bind(null);

        if (layerState != null) {
            layerState.clear();
            layerState.physicsParallaxX = Float.NaN;
            layerState.physicsParallaxY = Float.NaN;
        }

        dynamicEntityState = new DynamicEntityRenderState();
        drawList = new DrawList();
        frameQueue = new FrameRenderQueue(false);
        projectVfxPending = false;
        vfxState = new VfxRenderState();
        tiledState = new TiledRenderState();

        applyAmbientFromMeta(null);
    }

    /**
     * Fully initializes runtime resources and creates an empty world.
     */
    private void initRuntime(
            RuntimeConfig config, FileHandle projectDir, boolean includeApplicationSystems) {
        applyConfiguredLogLevel();
        disposeWorldAndRuntime();

        if (config == null) throw new IllegalArgumentException("config is null");
        if (projectDir == null) throw new IllegalArgumentException("projectDir is null");

        if (worldCamera == null) worldCamera = new OrthographicCamera();

        ShaderRegistry.initDefaults(platformTarget, projectDir, config.shadersDir);
        hudScreenRuntime = new HudScreenRuntime(
                projectDir, ShaderRegistry.get(RuntimeFs.HUD_TEXTURE_ARRAY), config.hudFilters());

        dynamicEntityState = new DynamicEntityRenderState();
        layerState = new LayerStateSOA();
        drawList = new DrawList();
        frameQueue = new FrameRenderQueue(false);
        // The project-only world has no scene emitters or application systems. Keep
        // a functional minimum until an expert actually borrows the state.
        projectVfxPending = !includeApplicationSystems;
        vfxState = projectVfxPending ? new VfxRenderState(16) : new VfxRenderState();
        tiledState = new TiledRenderState();

        GLCaps caps = GLCaps.detect();
        atlasRuntimeService = new AtlasRuntimeService();
        atlasRuntimeService.setSceneFilters(config.sceneFilters());
        BatchFactory.Result r = BatchFactory.create(atlasRuntimeService, caps);
        metricsBatch = r.batch;
        defaultShaderName = r.defaultShaderName;

        stats = new RenderStats();
        statsSink = new RenderStatsSink(0.5f);

        new RenderContext(dynamicEntityState, layerState, drawList, frameQueue, vfxState, tiledState, metricsBatch, caps);

        layerState.setCapacity(32);
        SceneMetaRuntime meta = config.getCurrentSceneMeta();
        applyAmbientFromMeta(meta);

        int defaultShaderIdx = ShaderRegistry.indexOf(defaultShaderName);
        Supplier<BaseSystem> submitSupplier = includeApplicationSystems
                ? createRenderSubmitSystemSupplier()
                : createDefaultRenderSubmitSystemSupplier();
        Consumer<WorldConfigurationBuilder> preRenderCustomizer = includeApplicationSystems
                ? preRenderSystemCustomizer : null;
        Consumer<WorldConfigurationBuilder> postRenderCustomizer = includeApplicationSystems
                ? postRenderSystemCustomizer : null;

        WorldBootstrapResult result =
                WorldConfigFactory.buildWorld(
                        worldCamera,
                        dynamicEntityState,
                        layerState,
                        drawList,
                        frameQueue,
                        vfxState,
                        tiledState,
                        stats,
                        defaultShaderIdx,
                        atlasRuntimeService,
                        null,
                        submitSupplier,
                        null,
                        0,
                        animatedTileRegistry,
                        animationRegistry,
                        tilesetProfiles,
                        systemProfiler,
                        preRenderCustomizer,
                        postRenderCustomizer
                );

        world = result.getWorld();
        bindRuntimeRegistries(meta);
        rebuildRuntimeRegistries();

        box2dSyncSystem = world.getSystem(Box2dSyncSystem.class);
        if (box2dSyncSystem != null) {
            box2dSyncSystem.setEnabled(false);
        }
        logRuntimeInitialized(caps);

        sceneLoaded = false;
    }


    /**
     * Initializes a runtime with default configuration and no scene file.
     */
    public PixscapeEngine initEmptyRuntime() {
        requireOutsideRender();
        applyConfiguredLogLevel();
        if (activeSceneLoad != null && !activeSceneLoad.isReady() && !activeSceneLoad.isFailed()) {
            activeSceneLoad.fail(new IllegalStateException("Scene loading cancelled by engine disposal"));
        }
        disposeWorldAndRuntime();
        animationRegistry.clear();
        this.cfg = new RuntimeConfig();
        resetSceneAtlasTag();

        ShaderRegistry.initDefaults(platformTarget, null, null);

        if (worldCamera == null) {
            worldCamera = new OrthographicCamera();
        }

        dynamicEntityState = new DynamicEntityRenderState();
        layerState = new LayerStateSOA();
        drawList = new DrawList();
        frameQueue = new FrameRenderQueue(false);
        projectVfxPending = false;
        vfxState = new VfxRenderState();
        tiledState = new TiledRenderState();

        GLCaps caps = GLCaps.detect();
        atlasRuntimeService = new AtlasRuntimeService();
        BatchFactory.Result r = BatchFactory.create(atlasRuntimeService, caps);
        metricsBatch = r.batch;
        defaultShaderName = r.defaultShaderName;

        stats = new RenderStats();
        statsSink = new RenderStatsSink(0.5f);

        new RenderContext(dynamicEntityState, layerState, drawList, frameQueue, vfxState, tiledState, metricsBatch, caps);

        layerState.setCapacity(32);
        applyAmbientFromMeta(null);

        int defaultShaderIdx = ShaderRegistry.indexOf(defaultShaderName);
        WorldBootstrapResult result =
                WorldConfigFactory.buildWorld(
                        worldCamera,
                        dynamicEntityState,
                        layerState,
                        drawList,
                        frameQueue,
                        vfxState,
                        tiledState,
                        stats,
                        defaultShaderIdx,
                        atlasRuntimeService,
                        null,
                        createRenderSubmitSystemSupplier(),
                        null,
                        0,
                        animatedTileRegistry,
                        animationRegistry,
                        tilesetProfiles,
                        systemProfiler,
                        preRenderSystemCustomizer,
                        postRenderSystemCustomizer
                );

        world = result.getWorld();
        bindRuntimeRegistries(null);
        rebuildRuntimeRegistries();

        logRuntimeInitialized(caps);

        return this;
    }


    /**
     * Rebuilds the ECS world while keeping existing render resources.
     * Retires previous drawing registrations. Load a scene to publish a new drawing scope.
     */
    public void rebuildWorldOnly(RuntimeConfig config, FileHandle projectDir) {
        requireOutsideRender();
        if (config == null) throw new IllegalArgumentException("config is null");
        if (projectDir == null) throw new IllegalArgumentException("projectDir is null");
        if (worldCamera == null) worldCamera = new OrthographicCamera();
        if (dynamicEntityState == null || layerState == null || drawList == null || frameQueue == null || vfxState == null
                || tiledState == null
                || metricsBatch == null || stats == null || statsSink == null) {
            initRuntime(config, projectDir, true);
            return;
        }

        // A world-only rebuild reuses storage but starts a new command stream.
        getVfxState().clearFrame();
        identityRegistry.bind(null, null);

        SceneMetaRuntime meta = config.getCurrentSceneMeta();
        applyAmbientFromMeta(meta);
        int defaultShaderIdx = (defaultShaderName != null) ? ShaderRegistry.indexOf(defaultShaderName) : 0;
        FileHandle effectsRoot = resolveEffectsRoot(projectDir, config);

        OrthographicCamera camera = worldCamera;
        WorldBootstrapResult result =
                WorldConfigFactory.buildWorld(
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
                        createRenderSubmitSystemSupplier(),
                        null,
                        0,
                        animatedTileRegistry,
                        animationRegistry,
                        tilesetProfiles,
                        systemProfiler,
                        preRenderSystemCustomizer,
                        postRenderSystemCustomizer
                );

        retireWorldBindings();
        world = result.getWorld();
        sceneCamera = camera;
        bindRuntimeRegistries(meta);
        rebuildRuntimeRegistries();

        box2dSyncSystem = world.getSystem(Box2dSyncSystem.class);
        if (box2dSyncSystem != null) {
            box2dSyncSystem.setEnabled(false);
            box2dSyncSystem.setStepEnabled(false);
        }
        Gdx.app.debug(
                PHYSICS_LOG_TAG,
                "rebuildWorldOnly worldId=" + System.identityHashCode(world)
                        + " box2dSyncSystem=" + (box2dSyncSystem != null)
        );
    }

    // ---------------------------------------------------------------------
    // Scene loading
    // ---------------------------------------------------------------------

    private void constructScene(SceneAvailabilityPlan candidate, SceneLoader loader, int initialVfxQuads) {
        if (candidate == null || !candidate.isComplete()) {
            throw new IllegalStateException("Scene file availability is not complete.");
        }
        SceneMetaRuntime meta = cfg.getSceneMeta(candidate.sceneName());
        sceneLoaded = false;
        activeSceneMeta = null;
        if (hudScreenRuntime != null) {
            hudScreenRuntime.hide();
        }
        if (activeSceneAvailability != null) {
            activeSceneAvailability.releaseHudResources();
        }
        rebuildWorld(cfg, runtimeProjectDir, meta, initialVfxQuads);
        retireActiveSceneAvailability();

        loader.loadInto(world, false);
        SceneLoadingInvocationStrategy invocation =
                (SceneLoadingInvocationStrategy) world.getInvocationStrategy();
        invocation.synchronizeEntitySubscriptions();
    }

    private void prepareSceneRuntime(
            SceneAvailabilityPlan candidate, int step, int initialVfxQuads) {
        if (world == null) throw new IllegalStateException("Candidate World is unavailable.");
        if (cfg == null) throw new IllegalStateException("loadProject() must be called before loadScene().");
        SceneMetaRuntime meta = cfg.getSceneMeta(candidate.sceneName());
        if (meta == null) throw new IllegalArgumentException(
                "Unknown scene: " + candidate.sceneName());

        switch (step) {
            case 0:
                rebuildRuntimeRegistries();
                rebuildTiledLayersRuntime();
                rebindAtlas(candidate.sceneTag());
                forceFullDirtyAfterLoad();
                candidate.prepareGameObjects(new GameObjectRuntimeFragmentSpawner(
                        identityRegistry, meta, atlasRuntimeService));
                return;
            case 1:
                requireSystem(RenderParticleSyncSystem.class)
                        .prepareRuntimeAvailability(
                                candidate.sceneTag(), meta.runtimeParticleEffectPaths, particleReserves);
                api();
                publicApi.prepareParticleControls(candidate.sceneTag(), meta.runtimeParticleEffectPaths, particleReserves);
                if (initialVfxQuads != 0) {
                    // Also covers late world producers. Idempotent if particles already reserved it.
                    VfxFrameCapacity.reserve(vfxState, frameQueue);
                }
                return;
            case 2:
                requireSystem(RenderTiledSyncSystem.class)
                        .prepareRuntimeAvailability();
                return;
            case 3:
                preparePhysicsRuntime(meta);
                return;
            case 4:
                preparePersistentRenderAndRegistries();
                return;
            case 5:
                // Same context/viewport preparation as a frame boundary, without processing World.
                prepareRenderResources();
                return;
            default:
                throw new IllegalArgumentException("Unknown Runtime availability step: " + step);
        }
    }

    private void preparePhysicsRuntime(SceneMetaRuntime meta) {
        setPhysicsPoseAuthority(PhysicsPoseAuthority.Mode.AUTHORING);
        requireSystem(GameObjectHierarchySystem.class).prepareRuntimeAvailability();
        PhysicsService.rebuildPreparedBodyCaches(world, meta.pixelsPerMeter);
        applyPhysicsFromScene(meta, false);
        if (meta.physicsEnabled) {
            box2dSyncSystem.prepareRuntimeAvailability();
        }
    }

    private void preparePersistentRenderAndRegistries() {
        requireSystem(UpdateWorldGeometrySystem.class).prepareRuntimeAvailability();
        requireSystem(LayerStateBuildSystem.class).prepareRuntimeAvailability();
        requireSystem(RenderSpriteSyncSystem.class).prepareRuntimeAvailability();
        requireSystem(GameObjectCompositionSystem.class).prepareRuntimeAvailability();
        LightingGeometrySystem lightingGeometry = world.getSystem(LightingGeometrySystem.class);
        if (lightingGeometry != null) lightingGeometry.prepareRuntimeAvailability();
        rebuildRuntimeRegistries();
        requireSystem(DirtyFlushSystem.class).finishRuntimeAvailability();
    }

    private void publishReadyScene(SceneAvailabilityPlan candidate, String atlasFile) {
        SceneMetaRuntime meta = cfg.getSceneMeta(candidate.sceneName());
        if (meta.physicsEnabled) {
            setPhysicsPoseAuthority(PhysicsPoseAuthority.Mode.RUNTIME_PHYSICS);
            box2dSyncSystem.setStepEnabled(true);
        }
        // Keep the candidate pending through every fallible step, including HUD installation.
        applySceneDefaultHud(meta, candidate);
        drawing = new SceneDrawing(this, sceneCamera, () -> activeSceneLoad == null
                || activeSceneLoad.isReady() || activeSceneLoad.isFailed());
        api();
        publicApi.onSceneReady(drawing, sceneCamera);

        activeSceneAvailability = candidate;
        pendingSceneAvailability = null;
        activeSceneMeta = meta;
        cfg.currentSceneName = candidate.sceneName();
        if (atlasFile != null) {
            sceneAtlasFile = atlasFile;
            sceneAtlasTag = atlasTagOrMain(candidate.sceneTag());
        }
        sceneLoaded = true;
    }

    private void applySceneDefaultHud(SceneMetaRuntime meta, SceneAvailabilityPlan candidate) {
        String id = HudScreenAssetId.normalizeOptional(meta.defaultHudScreenId);
        if (id == null) {
            if (hudScreenRuntime != null) {
                hudScreenRuntime.hide();
            }
            return;
        }
        try {
            if (hudScreenRuntime == null) {
                throw new IllegalStateException("HUD service is unavailable.");
            }
            if (candidate.hudResources() == null) {
                throw new IllegalStateException("Scene HUD environment was not prepared.");
            }
            hudScreenRuntime.showBorrowing(id, candidate.hudResources());
        } catch (RuntimeException failure) {
            lastSceneDefaultHudFailure = failure;
            if (Gdx.app != null) {
                Gdx.app.error("PixscapeHud", "RUNTIME: failed to activate default HUD " + id
                        + " for scene " + candidate.sceneName(), failure);
            }
            throw failure;
        }
    }

    HudScreenRuntime hudScreenRuntime() {
        return hudScreenRuntime;
    }

    private void failSceneLoad(SceneAvailabilityPlan candidate, boolean constructionStarted, Throwable failure) {
        if (constructionStarted) {
            // install can already have switched sessions when retiring the preceding screen fails.
            if (hudScreenRuntime != null) {
                cleanupAfterFailure(failure, hudScreenRuntime::hide);
            }
            cleanupAfterFailure(failure, () -> discardFailedSceneLoad(failure));
            if (atlasRuntimeService != null) {
                cleanupAfterFailure(failure, this::detachSceneBatch);
                cleanupAfterFailure(failure, () -> atlasRuntimeService.unload(candidate.sceneTag()));
                if (activeSceneAvailability != null) {
                    cleanupAfterFailure(failure, () -> atlasRuntimeService.unload(activeSceneAvailability.sceneTag()));
                }
            }
            cleanupAfterFailure(failure, this::releaseActiveSceneAvailability);
        }
        cleanupAfterFailure(failure, this::releasePendingSceneAvailability);
    }

    private static void cleanupAfterFailure(Throwable failure, Runnable cleanup) {
        try {
            cleanup.run();
        } catch (RuntimeException secondary) {
            if (secondary != failure) {
                failure.addSuppressed(secondary);
            }
        }
    }

    private <T extends BaseSystem> T requireSystem(Class<T> type) {
        T system = world != null ? world.getSystem(type) : null;
        if (system == null) {
            throw new IllegalStateException(
                    "Required Runtime availability system is missing: " + type.getName());
        }
        return system;
    }

    private void ensureFileAvailability() {
        assetManagerConfigurationLocked = true;
        if (fileAvailability != null) return;
        if (suppliedAssetManager != null) {
            fileAvailability = new FileAvailabilityService(suppliedAssetManager, false);
        } else {
            final FileHandle projectRoot = runtimeProjectDir;
            FileHandleResolver resolver = new FileHandleResolver() {
                @Override
                public FileHandle resolve(String fileName) {
                    String normalized = FileAvailabilityService.normalizePath(fileName);
                    String rootPath = FileAvailabilityService.normalizePath(projectRoot.path());
                    if (normalized.equals(rootPath)) return projectRoot;
                    String prefix = rootPath.endsWith("/") ? rootPath : rootPath + "/";
                    if (normalized.startsWith(prefix)) {
                        return projectRoot.child(normalized.substring(prefix.length()));
                    }
                    return Gdx.files.internal(normalized);
                }
            };
            fileAvailability = new FileAvailabilityService(assetManagerFactory.create(resolver), true);
        }
    }

    // Called at safe boundaries on the GL thread. The backend has reloaded managed
    // resources by now. Keep the CPU scene alive and reject any retired GPU token.
    private void restoreGraphics(SceneAvailabilityPlan scene) {
        Object current = InternalTextures.contextToken();
        if (graphicsContext == current || scene == null) {
            return;
        }
        AtlasRuntimeService.TextureArrayBundle bundle = atlasRuntimeService.bundle(scene.sceneTag());
        if (bundle != null && bundle.contextLost()) {
            detachSceneBatch();
            frameQueue.clear();
            AtlasRuntimeService.TextureArrayBundle next = atlasRuntimeService.rebuildBundle(scene.sceneTag());
            metricsBatch.setTextureArrayBundle(next);
            atlasRuntimeService.flushDeferredDisposals();
        }
        if (scene.hudResources() != null) {
            scene.hudResources().restoreContext();
        }
        if (hudScreenRuntime != null) {
            hudScreenRuntime.restoreContext();
        }
        graphicsContext = current;
    }

    private void detachSceneBatch() {
        if (metricsBatch != null) {
            metricsBatch.abort();
            metricsBatch.setTextureArrayBundle(null);
        }
    }

    private void retireActiveSceneAvailability() {
        if (activeSceneAvailability == null) return;
        if (atlasRuntimeService != null) {
            detachSceneBatch();
            atlasRuntimeService.unload(activeSceneAvailability.sceneTag());
        }
        releaseActiveSceneAvailability();
    }

    private void releaseActiveSceneAvailability() {
        if (activeSceneAvailability == null) return;
        SceneAvailabilityPlan previous = activeSceneAvailability;
        activeSceneAvailability = null;
        try {
            cancelGameObjectSpawns();
        } finally {
            previous.release();
        }
    }

    private void releasePendingSceneAvailability() {
        if (pendingSceneAvailability == null) return;
        SceneAvailabilityPlan previous = pendingSceneAvailability;
        pendingSceneAvailability = null;
        previous.release();
    }

    private void rebuildTiledLayersRuntime() {
        TiledMapOwnership.validateWorld(world);
        ComponentMapper<TiledLayerComponent> mTiled =
                world.getMapper(TiledLayerComponent.class);
        ComponentMapper<EntityIndexComponent> mEntityIndex =
                world.getMapper(EntityIndexComponent.class);
        IntBag bag = world.getAspectSubscriptionManager()
                .get(Aspect.all(TiledLayerComponent.class))
                .getEntities();

        int[] dataArr = bag.getData();

        for (int i = 0; i < bag.size(); i++) {

            int e = dataArr[i];
            TiledLayerComponent tiled = mTiled.get(e);
            if (tiled == null) continue;
            if (!mEntityIndex.has(e)) {
                throw new IllegalArgumentException(
                        "Tiled map entity " + e + " has no EntityIndexComponent.");
            }

            tiled.ensureSparseTileStorageConsistency();

            tiled.data = tiled.createLayerData();

            tiled.data.beginContentMutation();
            try {
                for (int t = 0; t < tiled.tileXs.size; t++) {
                    int gx = tiled.tileXs.get(t);
                    int gy = tiled.tileYs.get(t);
                    int assetId = tiled.tileAssetIds.get(t);
                    byte flags = tiled.tileTransformFlags.get(t);
                    float altitude = tiled.sparseTileAltitude(t);
                    float height = tiled.sparseTileHeight(t);
                    int spatialFlags = tiled.sparseTileSpatialFlags(t);

                    tiled.data.setTile(gx, gy, assetId, flags);
                    if (tiled.hasSparseSpatialOverride(t)) {
                        tiled.data.setTileSpatialOverride(gx, gy, altitude, height, spatialFlags);
                    }

                    int cx = gx / tiled.data.chunkSize;
                    int cy = gy / tiled.data.chunkSize;

                    TileChunk chunk = tiled.data.getChunk(cx, cy);

                    if (chunk != null) {
                        int lx = gx - (cx * tiled.data.chunkSize);
                        int ly = gy - (cy * tiled.data.chunkSize);
                        TileAnimationStateSupport.syncWorldCell(chunk, lx, ly, animatedTileRegistry);
                    }
                }
            } finally {
                tiled.data.endContentMutation();
            }

            tiled.data.markAllChunksContentDirty();
        }
    }

    private void forceFullDirtyAfterLoad() {
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
        if (dirty == null) return;

        IntBag sprites = world.getAspectSubscriptionManager()
                .get(Aspect.all(
                        OrientedBoundsComponent.class,
                        TextureRegionComponent.class,
                        RenderMaterialComponent.class,
                        EntityIndexComponent.class
                ))
                .getEntities();

        int[] data = sprites.getData();
        for (int i = 0, n = sprites.size(); i < n; i++) {
            int e = data[i];
            dirty.mark(e, DirtyBits.EVERYTHING);
            dirty.geometry(e, GeometryDirty.ALL);
        }
    }

    private void rebindAtlas(String sceneTag) {
        if (world == null) return;
        if (atlasRuntimeService == null) {
            throw new IllegalStateException("Atlas runtime service is not initialized.");
        }
        if (sceneTag == null || isBlank(sceneTag)) {
            throw new IllegalStateException("Scene tag must not be null or blank.");
        }
        if (!atlasRuntimeService.hasCatalogue(sceneTag)) {
            throw new IllegalStateException("No atlas loaded for scene: " + sceneTag);
        }
        AtlasRuntimeService.TextureArrayBundle bundle = atlasRuntimeService.getOrBuildBundle(sceneTag);
        if (metricsBatch != null) {
            metricsBatch.setTextureArrayBundle(bundle);
        }

        rebuildSceneAssets(sceneTag);
        markAllTiledChunksContentDirty();

        SceneLoader.forceFullRenderDirty(world);
    }

    private void markAllTiledChunksContentDirty() {
        if (world == null) return;

        ComponentMapper<TiledLayerComponent> mTiled = world.getMapper(TiledLayerComponent.class);
        IntBag tiledBag = world.getAspectSubscriptionManager()
                .get(Aspect.all(TiledLayerComponent.class))
                .getEntities();

        int[] data = tiledBag.getData();
        for (int i = 0, n = tiledBag.size(); i < n; i++) {
            TiledLayerComponent tiled = mTiled.get(data[i]);
            if (tiled == null || tiled.data == null) continue;
            tiled.data.markAllChunksContentDirty();
        }
    }

    private void rebuildSceneAssets(String sceneTag) {
        ComponentMapper<AssetRefComponent> mSrc = world.getMapper(AssetRefComponent.class);
        ComponentMapper<TextureRegionComponent> mTR = world.getMapper(TextureRegionComponent.class);
        ComponentMapper<RenderMaterialComponent> mMat = world.getMapper(RenderMaterialComponent.class);
        DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);

        IntBag bag = world.getAspectSubscriptionManager()
                .get(Aspect.all(
                        AssetRefComponent.class,
                        TextureRegionComponent.class,
                        RenderMaterialComponent.class))
                .getEntities();

        AnimationSystem animations = world.getSystem(AnimationSystem.class);
        int[] data = bag.getData();

        for (int i = 0, n = bag.size(); i < n; i++) {
            int e = data[i];

            AssetRefComponent src = mSrc.get(e);
            TextureRegionComponent tr = mTR.get(e);
            RenderMaterialComponent mat = mMat.get(e);

            if (src.assetId <= 0)
                throw new IllegalStateException(
                        "AssetRef assetId must be > 0 during rebuild: e=" + e
                                + ", got " + src.assetId);

            String atlasTag = src.atlasTag;
            if (isBlank(atlasTag)) {
                throw new IllegalStateException("AssetRef atlasTag not set for entity " + e);
            }

            AtlasAssetBinding binding =
                    atlasRuntimeService.resolveBinding(src.assetId, atlasTag);

            if (binding == null) {
                tr.valid = false;
                mat.textureHandle = 0;
                continue;
            }
            AtlasRegionMetadata region = binding.metadata();

            // The tiled animation system also uses this publication stamp.
            tr.animationRevision = atlasRuntimeService.publicationRevision(atlasTag);
            tr.u1 = region.u1();
            tr.v1 = region.v1();
            tr.u2 = region.u2();
            tr.v2 = region.v2();
            tr.pixW = region.pixelWidth();
            tr.pixH = region.pixelHeight();
            tr.valid = true;

            mat.textureHandle = region.textureHandle();
            if (animations != null) {
                animations.resolveFrame(e, 0f);
            }

            if (dirty != null) {
                dirty.material(e);
            }
        }
    }

    private String resolveSceneName(String sceneName) {
        if (sceneName != null && !isBlank(sceneName)) return sceneName;

        String cur = cfg.currentSceneName;
        if (cur != null && cfg.getSceneMeta(cur) != null) return cur;

        Array<String> names = cfg.getSceneNamesSorted();
        if (names != null && names.size > 0) return names.first();

        throw new IllegalStateException("RuntimeConfig has no scenes.");
    }

    /**
     * Returns the selected renderer; renderer selection itself is a preparation-time choice.
     */
    public boolean isForwardLighting() {
        RenderSubmitSystem submit = world == null ? null : world.getSystem(RenderSubmitSystem.class);
        return lightingEnabled && submit != null && submit.isForwardEffective();
    }

    public boolean prefersForwardLighting() {
        return forwardLighting;
    }

    public boolean isLightingEnabled() {
        return lightingEnabled;
    }

    /**
     * Render-thread activation uses the scene resources validated before READY.
     * The previous mode remains effective until validation
     * succeeds; exceptions carry the admission/asset diagnostic. Individual lights are never changed.
     */
    public boolean setLightingEnabled(boolean enabled) {
        if (enabled == lightingEnabled) return true;
        if (world == null || !sceneLoaded) throw new IllegalStateException("Load a scene before changing lighting");
        // Normal bindings belong to the immutable scene publication, even while lighting is disabled.
        boolean previous = frameQueue.lightingEnabled;
        try {
            frameQueue.setLightingEnabled(enabled);
            tiledState.lightingEnabled = enabled;
            if (enabled) {
                RenderTiledSyncSystem tiled = world.getSystem(RenderTiledSyncSystem.class);
                if (tiled != null) {
                    tiled.invalidateLighting();
                    tiled.prepareRuntimeAvailability();
                }
                LightingGeometrySystem geometry = world.getSystem(LightingGeometrySystem.class);
                if (geometry != null) geometry.prepareRuntimeAvailability();
                RenderSubmitSystem submit = world.getSystem(RenderSubmitSystem.class);
                if (submit != null && submit.isEnabled()) submit.prepareLightingActivation();
            }
            lightingEnabled = enabled;
            return true;
        } catch (RuntimeException | Error failure) {
            frameQueue.setLightingEnabled(previous);
            tiledState.lightingEnabled = previous;
            throw failure;
        }
    }

    /**
     * Current linear world ambient red multiplier (HUD and ambient-exempt content are unaffected).
     */
    public float ambientRed() {
        return ambientMulR;
    }

    /**
     * Current linear world ambient green multiplier.
     */
    public float ambientGreen() {
        return ambientMulG;
    }

    /**
     * Current linear world ambient blue multiplier.
     */
    public float ambientBlue() {
        return ambientMulB;
    }

    /**
     * Changes linear world ambient RGB, each finite and in [0,1], without reloading the Scene.
     * Call on the render thread before render/World processing. O(1), allocation-free, and suitable
     * for a per-frame dawn/fade. Equal values do nothing. Multiple changes before rendering use
     * only the final values; no geometry, material table or GPU resource is rebuilt.
     * The next Scene/World initialization restores its authored ambient values. Custom submission
     * systems can read the ambient getters; the built-in Legacy and Forward consumers are updated.
     */
    public PixscapeEngine setAmbientLight(float r, float g, float b) {
        requireAmbientChannel(r);
        requireAmbientChannel(g);
        requireAmbientChannel(b);
        if (ambientMulR == r && ambientMulG == g && ambientMulB == b) return this;
        ambientMulR = r;
        ambientMulG = g;
        ambientMulB = b;
        RenderSubmitSystem submit = world == null ? null : world.getSystem(RenderSubmitSystem.class);
        if (submit != null) submit.setAmbientLight(r, g, b);
        return this;
    }

    private static void requireAmbientChannel(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value) || value < 0f || value > 1f)
            throw new IllegalArgumentException("Ambient RGB channels must be finite and in [0,1].");
    }

    private void applyAmbientFromMeta(SceneMetaRuntime meta) {
        lightingEnabled = meta != null && meta.lightingEnabled;
        if (frameQueue != null) frameQueue.setLightingEnabled(lightingEnabled);
        if (tiledState != null) tiledState.lightingEnabled = lightingEnabled;
        useNormalMaps = meta == null || meta.useNormalMaps;
        forwardLighting = forwardLightingOverride != null ? forwardLightingOverride : meta != null && meta.forwardLighting;
        if (meta == null) {
            ambientMulR = 1f;
            ambientMulG = 1f;
            ambientMulB = 1f;
            return;
        }
        ambientMulR = meta.ambientMulR;
        ambientMulG = meta.ambientMulG;
        ambientMulB = meta.ambientMulB;
    }

    private void applyPhysicsFromScene(SceneMetaRuntime meta, boolean activate) {
        if (box2dSyncSystem == null) {
            Gdx.app.debug(PHYSICS_LOG_TAG, "applyPhysicsFromScene: box2dSyncSystem missing");
            return;
        }

        if (meta == null || !meta.physicsEnabled) {
            setPhysicsPoseAuthority(PhysicsPoseAuthority.Mode.AUTHORING);
            box2dSyncSystem.setEnabled(false);
            box2dSyncSystem.setStepEnabled(false);
            if (activate && box2dWorldService != null) {
                if (box2dWorldService.world != null
                        && (box2dWorldService.world.getBodyCount() != 0
                        || box2dWorldService.world.getJointCount() != 0)) {
                    throw new IllegalStateException(
                            "Cannot dispose Box2D before native physics teardown.");
                }
                box2dSyncSystem.setBox2d(null);
                box2dWorldService.dispose();
                box2dWorldService = null;
            }
            Gdx.app.debug(PHYSICS_LOG_TAG, "applyPhysicsFromScene: physics disabled (meta=" + (meta != null) + ")");
            return;
        }

        float ppm = meta.pixelsPerMeter > 0f ? meta.pixelsPerMeter : 100f;
        if (box2dWorldService == null || box2dWorldService.isDisposed() || box2dWorldService.world == null) {
            box2dWorldService = new Box2dWorldService(
                    ppm,
                    new Vector2(meta.gravityX, meta.gravityY),
                    meta.doSleep
            );
            box2dSyncSystem.setBox2d(box2dWorldService);
        } else {
            box2dWorldService.setPpm(ppm);
            box2dWorldService.setGravity(meta.gravityX, meta.gravityY);
            box2dWorldService.setDoSleep(meta.doSleep);
        }

        box2dSyncSystem.setSceneMeta(meta);
        box2dSyncSystem.setEnabled(activate);
        box2dSyncSystem.setStepEnabled(activate);
        Gdx.app.debug(
                PHYSICS_LOG_TAG,
                "applyPhysicsFromScene: enabled ppm=" + meta.pixelsPerMeter
                        + " gravity=(" + meta.gravityX + "," + meta.gravityY + ")"
                        + " doSleep=" + meta.doSleep
                        + " stepEnabled=" + box2dSyncSystem.isStepEnabled()
        );
    }

    private void setPhysicsPoseAuthority(PhysicsPoseAuthority.Mode mode) {
        PhysicsPoseAuthority authority = world != null
                ? world.getSystem(PhysicsPoseAuthority.class) : null;
        if (authority != null) authority.setMode(mode);
    }

    private void applyConfiguredLogLevel() {
        if (Gdx.app != null) {
            Gdx.app.setLogLevel(configuredLogLevel);
        }
    }

    private static void validateLogLevel(int logLevel) {
        if (logLevel == Application.LOG_NONE
                || logLevel == Application.LOG_ERROR
                || logLevel == Application.LOG_INFO
                || logLevel == Application.LOG_DEBUG) {
            return;
        }
        throw new IllegalArgumentException("Unsupported LibGDX log level: " + logLevel);
    }

    private void logRuntimeInitialized(GLCaps caps) {
        if (Gdx.app == null) return;
        Gdx.app.log(
                "PixscapeRuntime",
                "Runtime initialized: target=" + ShaderRegistry.getResolvedPlatformTarget()
                        + ", shaderVariant=" + ShaderRegistry.getCurrentShaderVariant()
                        + ", defaultShader=" + defaultShaderName
                        + ", caps=" + caps
        );
    }

    private void bindRuntimeRegistries(SceneMetaRuntime sceneMeta) {
        identityRegistry.bind(world, sceneMeta);
        tagRegistry.bind(world);
    }

    private void prepareRenderResources() {
        RenderSubmitSystem submit = world.getSystem(RenderSubmitSystem.class);
        if (submit != null && submit.isEnabled()) submit.prepareComposition();
    }

    private void processWorld() {
        if (world == null) return;
        prepareRenderResources();
        if (systemProfiler.enabled()) {
            systemProfiler.beginFrame();
        }
        world.process();
    }

    private void rebuildRuntimeRegistries() {
        identityRegistry.rebuild();
        tagRegistry.rebuild();
    }

    private static FileHandle resolveEffectsRoot(FileHandle projectDir, RuntimeConfig config) {
        String effectsDir = (config != null && config.effectsDir != null && !isBlank(config.effectsDir))
                ? config.effectsDir
                : "effects";
        return (projectDir != null) ? projectDir.child(effectsDir) : null;
    }


    private static boolean isBlank(String s) {
        if (s == null || s.length() == 0) return true;

        for (int i = 0; i < s.length(); i++) {
            if (!Character.isWhitespace(s.charAt(i))) {
                return false;
            }
        }

        return true;
    }

    private static boolean isWebGlApplication() {
        return Gdx.app != null
                && Gdx.app.getType() == Application.ApplicationType.WebGL;
    }

    private static void throwSceneLoadFailure(Throwable failure) {
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        throw new RuntimeException("Scene loading failed.", failure);
    }

    private final class SceneLoadHandleImpl implements SceneLoadHandle {
        private static final int RUNTIME_STEP_COUNT = 6;
        private final SceneAvailabilityPlan candidate;
        private final int initialVfxQuads;
        private final String atlasFile;
        private SceneLoadPhase phase = SceneLoadPhase.FILES;
        private float progress;
        private int runtimeStep;
        private Throwable failure;
        private boolean constructionStarted;

        private SceneLoadHandleImpl(SceneAvailabilityPlan candidate, int initialVfxQuads, String atlasFile) {
            this.atlasFile = atlasFile;
            this.candidate = candidate;
            this.initialVfxQuads = initialVfxQuads;
        }

        @Override
        public void update() {
            if (isReady() || isFailed()) return;
            try {
                switch (phase) {
                    case FILES:
                        boolean available = candidate.update();
                        setProgress(0.60f * candidate.progress());
                        if (available) {
                            candidate.prepareHudResources();
                            phase = SceneLoadPhase.SCENE;
                            setProgress(0.60f);
                        }
                        return;
                    case SCENE:
                        FileHandle file = runtimeProjectDir.child(cfg.scenesDir)
                                .child(RuntimeFs.withExt(candidate.sceneTag(), RuntimeFs.EXT_JSON));
                        SceneLoader loader = new SceneLoader(file, cfg.getSceneMeta(candidate.sceneName()));
                        candidate.stageGameObjects();
                        constructionStarted = true;
                        constructScene(candidate, loader, initialVfxQuads);
                        phase = SceneLoadPhase.RUNTIME;
                        setProgress(0.70f);
                        return;
                    case RUNTIME:
                        if (runtimeStep == 0) {
                            SceneMetaRuntime meta = cfg.getSceneMeta(candidate.sceneName());
                            float fraction = atlasRuntimeService.advanceNative(candidate.sceneTag(),
                                    candidate.atlas(), candidate.normalAtlas(), meta.useNormalMaps ? tilesetProfiles : null);
                            if (fraction < 1f) {
                                setProgress(0.70f + 0.29f * fraction / RUNTIME_STEP_COUNT);
                                return;
                            }
                        }
                        restoreGraphics(candidate);
                        prepareSceneRuntime(candidate, runtimeStep, initialVfxQuads);
                        runtimeStep++;
                        setProgress(0.70f + 0.29f
                                * ((float) runtimeStep / (float) RUNTIME_STEP_COUNT));
                        if (runtimeStep == RUNTIME_STEP_COUNT) {
                            publishReadyScene(candidate, atlasFile);
                            phase = SceneLoadPhase.READY;
                            progress = 1f;
                        }
                        return;
                    case READY:
                        return;
                    default:
                        throw new IllegalStateException("Unknown scene load phase: " + phase);
                }
            } catch (RuntimeException loadFailure) {
                fail(loadFailure);
            }
        }

        private void fail(Throwable loadFailure) {
            if (failure != null || phase == SceneLoadPhase.READY) return;
            failure = loadFailure != null
                    ? loadFailure : new IllegalStateException("Scene loading failed.");
            failSceneLoad(candidate, constructionStarted, failure);
        }

        private void setProgress(float value) {
            if (value > progress) progress = Math.min(value, 0.99f);
        }

        @Override
        public float progress() {
            return progress;
        }

        @Override
        public SceneLoadPhase phase() {
            return phase;
        }

        @Override
        public boolean isReady() {
            return phase == SceneLoadPhase.READY && failure == null;
        }

        @Override
        public boolean isFailed() {
            return failure != null;
        }

        @Override
        public Throwable failure() {
            return failure;
        }
    }

    public boolean isLoaded() {
        return loaded;
    }

    /**
     * Selects the whole-world renderer before project/scene preparation. Defaults to the scene selection (Legacy when absent);
     * pass false to explicitly select the legacy reference renderer.
     */
    public PixscapeEngine setForwardLighting(boolean enabled) {
        if (loaded) throw new IllegalStateException("Forward lighting must be selected before loadProject()");
        forwardLightingOverride = enabled;
        forwardLighting = enabled;
        return this;
    }

    public PixscapeEngine setPlatformTarget(PlatformTarget target) {
        if (loaded) {
            throw new IllegalStateException("PlatformTarget must be set before loadProject().");
        }

        this.platformTarget = target != null ? target : PlatformTarget.AUTO;
        return this;
    }

    public PlatformTarget getPlatformTarget() {
        return platformTarget;
    }
}
