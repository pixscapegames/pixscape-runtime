package games.pixscape.runtime.api;

import games.pixscape.runtime.tiled.TiledEntityRole;

import com.artemis.*;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.physics.box2d.Body;
import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.LongMap;
import com.badlogic.gdx.utils.ObjectIntMap;
import com.badlogic.gdx.utils.ObjectMap;
import com.badlogic.gdx.utils.Pool;
import games.pixscape.runtime.animation.AnimationClipDef;
import games.pixscape.runtime.animation.AnimationDef;
import games.pixscape.runtime.animation.AnimationReference;
import games.pixscape.runtime.animation.AnimationGeometry;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.light.ConeLightComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.physics.PhysicsCompiledFixturesComponent;
import games.pixscape.runtime.component.physics.PhysicsRuntimeBodyComponent;
import games.pixscape.runtime.component.physics.PhysicsShapesComponent;
import games.pixscape.runtime.component.spatial.SpatialBlocksComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.engine.PixscapeEngine;
import games.pixscape.runtime.gameobject.GameObjectAssetId;
import games.pixscape.runtime.hierarchy.WorldTransformState;
import games.pixscape.runtime.hierarchy.GameObjectHierarchyValidator;
import games.pixscape.runtime.hierarchy.GameObjectTopologyState;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.particle.ParticleEffectPool.PooledEffect;
import games.pixscape.runtime.particle.ParticleEffectPath;
import games.pixscape.runtime.particle.ParticleCopies;
import games.pixscape.runtime.particle.ParticleEmitter.Particle;
import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.physics.PreparedPhysicsBodyCandidate;
import games.pixscape.runtime.property.PropertySet;
import games.pixscape.runtime.property.PropertyType;
import games.pixscape.runtime.render.GeometryDirty;
import games.pixscape.runtime.render.lighting.SpriteSurfaceSupport;
import games.pixscape.runtime.render.PhysicsDirtyBits;
import games.pixscape.runtime.render.SortKey64;
import games.pixscape.runtime.service.*;
import games.pixscape.runtime.spatial.SpatialCompiledLayerCache;
import games.pixscape.runtime.spatial.SpatialProjectedFaceCache;
import games.pixscape.runtime.system.*;
import games.pixscape.runtime.tiled.TileChunk;
import games.pixscape.runtime.tiled.TileTransformFlags;
import games.pixscape.runtime.tiled.TiledLayerData;
import games.pixscape.runtime.tiled.TiledProjection;
import games.pixscape.runtime.tiled.animation.TileAnimationDef;
import games.pixscape.runtime.tiled.animation.TileAnimationPlayback;
import games.pixscape.runtime.tiled.animation.TileAnimationResolver;
import games.pixscape.runtime.tiled.animation.TileAnimationStateSupport;

/**
 * Runtime implementation detail. Public Java visibility does not make this type part of the
 * supported compatibility API. Applications obtain the supported facade through
 * {@link PixscapeEngine#api()}.
 */
public final class PixscapeApiImpl implements PixscapeAPI {

    private static final class EntityReferenceTracker
            implements EntitySubscription.SubscriptionListener {
        private static final int INITIAL_CAPACITY = 64;
        private final HierarchyRemoval removals = new HierarchyRemoval();

        private final PixscapeEngine engine;
        private World world;
        private EntitySubscription subscription;
        private int worldGeneration;
        private Emissions emissions;
        private int[] entityGenerations = new int[INITIAL_CAPACITY];

        EntityReferenceTracker(PixscapeEngine engine) {
            this.engine = engine;
        }

        EntityHandle capture(int entityId) {
            bindCurrentWorld();
            return new EntityHandle(this, entityId, worldGeneration, generation(entityId));
        }

        private int generation(int entityId) {
            int entityGeneration = 0;
            if (isActive(world, entityId)) {
                ensureCapacity(entityId);
                entityGeneration = entityGenerations[entityId];
                if (entityGeneration == 0) {
                    entityGeneration = 1;
                    entityGenerations[entityId] = entityGeneration;
                }
            }
            return entityGeneration;
        }

        World world(EntityHandle handle) {
            bindCurrentWorld();
            if (handle.worldGeneration != worldGeneration
                    || handle.entityGeneration == 0
                    || !isActive(world, handle.entityId)
                    || handle.entityId >= entityGenerations.length
                    || entityGenerations[handle.entityId] != handle.entityGeneration) {
                return null;
            }
            return world;
        }

        @Override
        public void inserted(IntBag entities) {
            int[] ids = entities.getData();
            for (int i = 0, n = entities.size(); i < n; i++) {
                int entityId = ids[i];
                ensureCapacity(entityId);
                if (entityGenerations[entityId] == 0) {
                    entityGenerations[entityId] = 1;
                }
            }
        }

        @Override
        public void removed(IntBag entities) {
            int[] ids = entities.getData();
            for (int i = 0, n = entities.size(); i < n; i++) {
                int entityId = ids[i];
                ensureCapacity(entityId);
                if (emissions != null) {
                    emissions.removed(entityId);
                }
                int next = entityGenerations[entityId] + 1;
                entityGenerations[entityId] = next != 0 ? next : 1;
            }
        }

        private void bindCurrentWorld() {
            bind(engine.getWorld());
        }

        private void bind(World current) {
            if (current == world) return;
            if (emissions != null) {
                emissions.retire();
                emissions = null;
            }

            if (subscription != null) {
                subscription.removeSubscriptionListener(this);
                subscription = null;
            }
            world = current;
            worldGeneration++;
            if (worldGeneration == 0) worldGeneration = 1;
            entityGenerations = new int[INITIAL_CAPACITY];
            if (world != null) {
                subscription = world.getAspectSubscriptionManager().get(Aspect.all());
                subscription.addSubscriptionListener(this);
            }
        }

        private void ensureCapacity(int entityId) {
            if (entityId < entityGenerations.length) return;
            int capacity = entityGenerations.length;
            while (capacity <= entityId) capacity <<= 1;
            int[] grown = new int[capacity];
            System.arraycopy(entityGenerations, 0, grown, 0, entityGenerations.length);
            entityGenerations = grown;
        }

        private static boolean isActive(World world, int entityId) {
            if (world == null || entityId < 0) return false;
            try {
                return world.getEntity(entityId) != null
                        && world.getEntityManager().isActive(entityId);
            } catch (IndexOutOfBoundsException ignored) {
                return false;
            }
        }
    }

    private static final class EntityHandle {
        private final EntityReferenceTracker tracker;
        // Only a private prepared effect may rebind its own slot. Published refs always use fresh handles.
        private int entityId;
        private final int worldGeneration;
        private int entityGeneration;

        EntityHandle(EntityReferenceTracker tracker,
                     int entityId,
                     int worldGeneration,
                     int entityGeneration) {
            this.tracker = tracker;
            this.entityId = entityId;
            this.worldGeneration = worldGeneration;
            this.entityGeneration = entityGeneration;
        }

        World world() {
            return tracker.world(this);
        }

        boolean exists() {
            return world() != null;
        }
    }

    private static World spriteCapabilityWorld(EntityHandle handle) {
        World world = handle.world();
        if (world == null) return null;
        int entityId = handle.entityId;
        return world.getMapper(TransformComponent.class).has(entityId)
                && world.getMapper(DimensionsComponent.class).has(entityId)
                && world.getMapper(AssetRefComponent.class).has(entityId)
                && world.getMapper(VisibilityComponent.class).has(entityId)
                && world.getMapper(EntityIndexComponent.class).has(entityId)
                && world.getMapper(TintComponent.class).has(entityId)
                ? world : null;
    }

    private static World animationCapabilityWorld(EntityHandle handle) {
        World world = spriteCapabilityWorld(handle);
        if (world == null) return null;
        int entityId = handle.entityId;
        return world.getMapper(AnimationComponent.class).has(entityId)
                && world.getMapper(TextureRegionComponent.class).has(entityId)
                && world.getMapper(RenderMaterialComponent.class).has(entityId)
                ? world : null;
    }

    private static World quadDeformCapabilityWorld(EntityHandle handle) {
        World world = spriteCapabilityWorld(handle);
        if (world == null) return null;
        int entityId = handle.entityId;
        return world.getMapper(OrientedBoundsComponent.class).has(entityId)
                && world.getMapper(AABBComponent.class).has(entityId)
                && world.getMapper(TextureRegionComponent.class).has(entityId)
                && world.getMapper(RenderMaterialComponent.class).has(entityId)
                ? world : null;
    }

    private static boolean hasQuadDeformation(QuadDeformComponent component) {
        return component != null
                && (component.blX != 0f || component.blY != 0f
                || component.brX != 0f || component.brY != 0f
                || component.trX != 0f || component.trY != 0f
                || component.tlX != 0f || component.tlY != 0f);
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

    private static boolean isFinite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    private static void requireFinite(String operation, float value) {
        if (!isFinite(value)) {
            throw new IllegalArgumentException(
                    operation + " requires a finite value, got " + value + ".");
        }
    }

    private static void requireFinite(String operation, float first, float second) {
        if (!isFinite(first) || !isFinite(second)) {
            throw new IllegalArgumentException(
                    operation + " requires finite values, got " + first + ", " + second + ".");
        }
    }

    private final PixscapeEngine engine;
    private final EntityReferenceTracker entityReferences;
    private final SceneLayerResolver sceneLayers;
    private final java.util.function.Supplier<ActionsAPI> sceneActions;
    private final java.util.function.Supplier<CameraAPI> sceneCamera;
    private RenderAPI drawing;
    private LayersApiImpl layers;

    /** INTERNAL. IDs alone cannot prove engine ownership or incarnation. */
    public void requireDrawingTarget(EntityRef target) {
        if (!(target instanceof EntityRefImpl) || ((EntityRefImpl) target).engine != engine || !target.exists()) {
            throw new IllegalArgumentException("Expected a live entity from this World");
        }
        World world = engine.getWorld();
        int id = target.entityId();
        if (TiledEntityRole.of(world, id) != TiledEntityRole.NONE
                || !world.getMapper(TextureRegionComponent.class).has(id)
                || !world.getMapper(RenderMaterialComponent.class).has(id)
                || !world.getMapper(TransformComponent.class).has(id)
                || world.getMapper(PointLightComponent.class).has(id)
                || world.getMapper(ConeLightComponent.class).has(id)) {
            throw new IllegalArgumentException("Expected a sprite or animation on entity " + id);
        }
    }

    /** INTERNAL scene publication. */
    public void onSceneReady(RenderAPI drawing, OrthographicCamera camera) {
        this.drawing = drawing;
        sceneLayers.bind(engine.getWorld());
        layers = new LayersApiImpl(sceneLayers, engine.getWorld(), camera, engine.getLayerState());
    }

    @Override
    public LayersAPI layers() {
        if (layers == null) {
            throw new IllegalStateException("Layers require a READY scene");
        }
        return layers;
    }

    @Override
    public CoordinatesAPI coordinates() {
        return ((SceneDrawing) render()).coordinates();
    }

    @Override
    public RenderAPI render() {
        if (drawing == null) {
            throw new IllegalStateException("Drawing requires a READY scene");
        }
        return drawing;
    }
    private final ECSAPI ecs;
    private final EntitiesAPI entities;
    private final TiledAPI tiled;
    private final GameObjectsAPI gameObjects;
    private final AssetsApiImpl assets;
    private final SpritesApiImpl sprites;
    private final AnimationsAPI animations;
    private final ParticlesAPI particles;
    private final PhysicsAPI physics;

    public PixscapeApiImpl(PixscapeEngine engine) {
        this(engine, () -> engine.api().actions());
    }

    /** INTERNAL. Lazy binding keeps unused scenes free of action storage and listeners. */
    public PixscapeApiImpl(PixscapeEngine engine, java.util.function.Supplier<ActionsAPI> sceneActions) {
        this(engine, sceneActions, () -> engine.api().camera());
    }

    /** INTERNAL. Lazy camera access must bind the camera of the active World. */
    public PixscapeApiImpl(PixscapeEngine engine, java.util.function.Supplier<ActionsAPI> sceneActions,
                           java.util.function.Supplier<CameraAPI> sceneCamera) {
        this.sceneCamera = sceneCamera;
        this.engine = engine;
        this.sceneActions = sceneActions;
        this.entityReferences = new EntityReferenceTracker(engine);
        this.sceneLayers = new SceneLayerResolver();
        this.ecs = new EcsApiImpl(engine);
        this.entities = new EntitiesApiImpl(
                engine, ecs, sceneLayers, entityReferences);
        this.tiled = new TiledApiImpl(engine, ecs, entities, entityReferences);
        this.assets = new AssetsApiImpl(engine);
        this.sprites = new SpritesApiImpl(engine, entities, assets);
        this.animations = new AnimationsApiImpl(engine, entities, assets, sprites);
        this.particles = new ParticlesApiImpl();
        this.physics = new PhysicsApiImpl(engine);
        this.gameObjects = new GameObjectsApiImpl(engine);
    }

    /** INTERNAL lifecycle boundary: release borrowed World bindings before its disposal. */
    public void onWorldRetired() {
        drawing = null;
        if (layers != null) {
            layers.retire();
            layers = null;
        }
        entityReferences.bind(null);
        sceneLayers.bind(null);
    }

    /** INTERNAL spawn preflight, sharing RenderOrderFacade's indexed destination resolution. */
    public int requireGameObjectSpawnLayer(int layerIndex, boolean hasFootprints) {
        World world = engine.getWorld();
        sceneLayers.bind(world);
        int layer = sceneLayers.requireLayerEntityId(layerIndex);
        if (hasFootprints) {
            SpatialScenePolicy.requireActorLayer(world, layer);
        }
        return layer;
    }

    @Override
    public CameraAPI camera() {
        return sceneCamera.get();
    }

    @Override
    public ActionsAPI actions() {
        return sceneActions.get();
    }

    @Override
    public EntitiesAPI entities() {
        return entities;
    }

    @Override
    public TiledAPI tiled() {
        return tiled;
    }

    @Override
    public ECSAPI ecs() {
        return ecs;
    }

    @Override
    public AssetsAPI assets() {
        return assets;
    }

    @Override
    public SpritesAPI sprites() {
        return sprites;
    }

    @Override
    public AnimationsAPI animations() {
        return animations;
    }

    @Override
    public ParticlesAPI particles() {
        return particles;
    }

    @Override
    public PhysicsAPI physics() {
        return physics;
    }

    @Override
    public GameObjectsAPI gameObjects() {
        return gameObjects;
    }

    static final class PhysicsApiImpl implements PhysicsAPI {
        private static final float DEFAULT_PIXELS_PER_METER = 100f;
        private final PixscapeEngine engine;

        PhysicsApiImpl(PixscapeEngine engine) {
            this.engine = engine;
        }

        @Override
        public boolean isRunning() {
            World ecsWorld = engine.getWorld();
            SceneMetaRuntime meta = engine.getActiveSceneMeta();
            Box2dWorldService service = engine.getBox2dWorldService();
            Box2dSyncSystem sync = engine.getBox2dSyncSystem();
            return ecsWorld != null
                    && meta != null
                    && meta.physicsEnabled
                    && service != null
                    && !service.isDisposed()
                    && service.world != null
                    && sync != null
                    && sync.isEnabled()
                    && sync.isStepEnabled()
                    && sync.getBox2d() == service;
        }

        @Override
        public float pixelsPerMeter() {
            SceneMetaRuntime meta = engine.getActiveSceneMeta();
            Box2dWorldService service = engine.getBox2dWorldService();
            Box2dSyncSystem sync = engine.getBox2dSyncSystem();
            if (meta != null && meta.physicsEnabled
                    && service != null && !service.isDisposed() && service.world != null
                    && sync != null && sync.getBox2d() == service
                    && isValidScale(service.ppm)) {
                return service.ppm;
            }
            if (meta != null && isValidScale(meta.pixelsPerMeter)) {
                return meta.pixelsPerMeter;
            }
            return DEFAULT_PIXELS_PER_METER;
        }

        @Override
        public float parallaxX() {
            SceneMetaRuntime meta = engine.getActiveSceneMeta();
            return meta == null || Float.isNaN(meta.physicsParallaxX)
                    ? 1f : meta.physicsParallaxX;
        }

        @Override
        public float parallaxY() {
            SceneMetaRuntime meta = engine.getActiveSceneMeta();
            return meta == null || Float.isNaN(meta.physicsParallaxY)
                    ? 1f : meta.physicsParallaxY;
        }

        @Override
        public Vector2 removeParallax(Vector2 renderedWorldPosition,
                                      OrthographicCamera camera,
                                      Vector2 out) {
            if (renderedWorldPosition == null) {
                throw new IllegalArgumentException("renderedWorldPosition must not be null");
            }
            if (camera == null) {
                throw new IllegalArgumentException("camera must not be null");
            }
            if (out == null) {
                throw new IllegalArgumentException("out must not be null");
            }
            float renderedX = renderedWorldPosition.x;
            float renderedY = renderedWorldPosition.y;
            return out.set(
                    renderedX - (1f - parallaxX()) * camera.position.x,
                    renderedY - (1f - parallaxY()) * camera.position.y);
        }

        @Override
        public com.badlogic.gdx.physics.box2d.World box2dWorld() {
            Box2dWorldService service = engine.getBox2dWorldService();
            if (service == null || service.isDisposed()) return null;
            return service.world;
        }

        @Override
        public Body body(EntityRef entity) {
            if (entity == null || !entity.exists()) return null;
            World world = engine.getWorld();
            int entityId = entity.entityId();
            if (world == null || !isActive(world, entityId)) {
                return null;
            }
            PhysicsRuntimeBodyComponent runtimeBody = world
                    .getMapper(PhysicsRuntimeBodyComponent.class)
                    .getSafe(entityId, null);
            Body body = runtimeBody != null ? runtimeBody.body : null;
            com.badlogic.gdx.physics.box2d.World nativeWorld = box2dWorld();
            return body != null && nativeWorld != null && body.getWorld() == nativeWorld
                    ? body : null;
        }

        private static boolean isValidScale(float value) {
            return value > 0f && !Float.isNaN(value) && !Float.isInfinite(value);
        }

        private static boolean isActive(World world, int entityId) {
            if (entityId < 0) return false;
            try {
                return world.getEntityManager().isActive(entityId);
            } catch (IndexOutOfBoundsException ignored) {
                return false;
            }
        }
    }

    private static String currentAtlasTag(PixscapeEngine engine) {
        String tag = engine != null ? engine.getCurrentSceneAtlasTag() : null;
        return isBlank(tag) ? "main" : tag;
    }

    private static int createSpriteEntity(PixscapeEngine engine,
                                          AtlasAssetBinding binding,
                                          String atlasTag,
                                          float x,
                                          float y) {
        World world = requireWorld(engine);
        int e = world.create();

        TransformComponent transform = world.edit(e).create(TransformComponent.class);
        transform.x = x;
        transform.y = y;

        DimensionsComponent dimensions = world.edit(e).create(DimensionsComponent.class);
        dimensions.width = binding.metadata().pixelWidth();
        dimensions.height = binding.metadata().pixelHeight();

        world.edit(e).create(OrientedBoundsComponent.class);
        world.edit(e).create(AABBComponent.class);
        VisibilityComponent visibility = world.edit(e).create(VisibilityComponent.class);
        visibility.visible = true;
        visibility.culledByFrustum = false;
        visibility.inView = true;
        world.edit(e).create(EntityIndexComponent.class);
        world.edit(e).create(TintComponent.class);

        AssetRefComponent assetRef = world.edit(e).create(AssetRefComponent.class);
        assetRef.assetId = binding.assetId();
        assetRef.atlasTag = atlasTag;

        TextureRegionComponent textureRegion = world.edit(e).create(TextureRegionComponent.class);
        RenderMaterialComponent material = world.edit(e).create(RenderMaterialComponent.class);

        applySpriteBinding(binding, atlasTag, textureRegion, material);
        markSpawnDirty(world, e);
        return e;
    }

    private static void configureAnimationFromDef(PixscapeEngine engine, int entityId, AnimationDef def, AtlasAssetBinding binding) {
        configureAnimationFromDef(engine, entityId, def, binding, null);
    }

    private static void configureAnimationFromDef(PixscapeEngine engine, int entityId, AnimationDef def,
                                                  AtlasAssetBinding binding, AnimationReference prepared) {
        if (def == null) {
            throw new IllegalArgumentException("def must not be null");
        }

        World world = requireWorld(engine);
        AnimationComponent animation = world.getMapper(AnimationComponent.class).has(entityId)
                ? world.getMapper(AnimationComponent.class).get(entityId)
                : world.getMapper(AnimationComponent.class).create(entityId);
        world.getMapper(AssetRefComponent.class).get(entityId).assetId = def.assetId();

        AnimationClipDef clip = def.clip(def.currentClip());
        AtlasRegionMetadata first = binding.frameAt(Math.min(clip.start(), binding.regionCount() - 1));
        if (prepared == null) {
            animation.reference = AnimationGeometry.reference(
                    first, 0, 0, clip.anchorX(), clip.anchorY(), clip.flipX());
        } else {
            animation.usePreparedReference(prepared);
        }
        DimensionsComponent logical = world.getMapper(DimensionsComponent.class).get(entityId);
        logical.width = first.originalWidth;
        logical.height = first.originalHeight;
        animation.animationAssetIds.clear();
        animation.animationAssetIds.add(def.assetId());
        animation.currentClip = def.currentClip();
        animation.fps = def.fps();
        animation.playing = true;
        animation.loop = true;
        animation.frame = -1;
        animation.stateTime = 0f;
        markSpawnDirty(world, entityId);
    }

    private static int createParticleEntity(PixscapeEngine engine, String effectPathOrName, float x, float y, boolean looping) {
        if (effectPathOrName == null || effectPathOrName.trim().isEmpty()) {
            throw new IllegalArgumentException("Particle effect path/name must not be blank.");
        }

        World world = requireWorld(engine);
        String effectPath = normalizeEffectPath(effectPathOrName);
        String atlasTag = currentAtlasTag(engine);
        requirePreparedParticle(world, effectPath, atlasTag);
        int e = world.create();
        initializeParticle(world, e, effectPath, atlasTag, x, y, looping);
        return e;
    }

    private static void initializeParticle(World world, int e, String effectPath, String atlasTag,
                                           float x, float y, boolean looping) {
        TransformComponent transform = world.edit(e).create(TransformComponent.class);
        transform.x = x;
        transform.y = y;
        world.edit(e).create(EntityIndexComponent.class);
        VisibilityComponent visibility = world.edit(e).create(VisibilityComponent.class);
        visibility.visible = true;
        visibility.culledByFrustum = false;
        visibility.inView = true;

        ParticleEmitterComponent emitter = world.edit(e).create(ParticleEmitterComponent.class);
        emitter.effectPath = effectPath;
        emitter.atlasTag = atlasTag;
        emitter.looping = looping;
        emitter.autoRemoveWhenComplete = !looping;
        emitter.autoStart = true;
        emitter.paused = false;
        emitter.playRequested = true;

        markSpawnDirty(world, e);
        GameObjectHierarchySystem hierarchy = world.getSystem(GameObjectHierarchySystem.class);
        if (hierarchy != null) hierarchy.registerPreparedSpawn(e);
    }

    private static void requirePreparedParticle(
            World world, String effectPath, String atlasTag) {
        RenderParticleSyncSystem particles = world.getSystem(RenderParticleSyncSystem.class);
        if (particles == null) {
            throw new IllegalStateException(
                    "Required Runtime particle availability system is missing.");
        }
        particles.requirePrepared(atlasTag, effectPath);
    }

    private static String normalizeEffectPath(String effectPathOrName) {
        return ParticleEffectPath.normalize(effectPathOrName);
    }

    private static World requireWorld(PixscapeEngine engine) {
        World world = engine != null ? engine.getWorld() : null;
        if (world == null) {
            throw new IllegalStateException("World is not initialized. Call loadScene() first.");
        }
        return world;
    }

    private static AtlasAssetBinding requireSpriteBinding(PixscapeEngine engine,
                                                          int assetId,
                                                          String atlasTag) {
        AtlasAssetBinding binding = findSpriteBinding(engine, assetId, atlasTag);
        if (binding == null) {
            throw new IllegalArgumentException(
                    "Asset #" + assetId + " is not available in current scene atlas. "
                            + "Add it to Runtime Availability before export."
            );
        }
        return binding;
    }

    private static AtlasAssetBinding findSpriteBinding(PixscapeEngine engine,
                                                       int assetId,
                                                       String atlasTag) {
        AtlasRuntimeService atlasService = engine.getAtlasRuntimeService();
        return atlasService != null ? atlasService.resolveBinding(assetId, atlasTag) : null;
    }

    private static void applySpriteBinding(
            AtlasAssetBinding binding,
            String atlasTag,
            TextureRegionComponent textureRegion,
            RenderMaterialComponent material) {
        AtlasRegionMetadata metadata = binding.metadata();
        textureRegion.u1 = metadata.u1();
        textureRegion.v1 = metadata.v1();
        textureRegion.u2 = metadata.u2();
        textureRegion.v2 = metadata.v2();
        textureRegion.pixW = metadata.pixelWidth();
        textureRegion.pixH = metadata.pixelHeight();
        textureRegion.valid = true;
        material.textureHandle = metadata.textureHandle();
        material.debugAtlasTag = atlasTag;
    }

    private static void markSpawnDirty(World world, int entityId) {
        DirtyTrackerSystem dirty = world != null ? world.getSystem(DirtyTrackerSystem.class) : null;
        if (dirty == null) return;
        dirty.geometry(entityId, GeometryDirty.ALL);
        dirty.material(entityId);
        dirty.color(entityId);
        dirty.order(entityId);
        dirty.layer(entityId);
    }

    static final class EcsApiImpl implements ECSAPI {
        private final PixscapeEngine engine;

        EcsApiImpl(PixscapeEngine engine) {
            this.engine = engine;
        }

        @Override
        public World world() {
            return engine.getWorld();
        }

        @Override
        public <T extends Component> ComponentMapper<T> mapper(Class<T> componentType) {
            return engine.mapper(componentType);
        }

        @Override
        public <T extends BaseSystem> T system(Class<T> systemType) {
            return engine.system(systemType);
        }

        @Override
        public IdentityRegistry identityRegistry() {
            return engine.getIdentityRegistry();
        }

        @Override
        public TagRegistry tagRegistry() {
            return engine.getTagRegistry();
        }
    }

    static final class EntitiesApiImpl implements EntitiesAPI {
        private final PixscapeEngine engine;
        private final ECSAPI ecs;
        private final SceneLayerResolver sceneLayers;
        private final EntityReferenceTracker entityReferences;

        EntitiesApiImpl(PixscapeEngine engine, ECSAPI ecs,
                        SceneLayerResolver sceneLayers,
                        EntityReferenceTracker entityReferences) {
            this.engine = engine;
            this.ecs = ecs;
            this.sceneLayers = sceneLayers;
            this.entityReferences = entityReferences;
        }

        @Override
        public EntityRef ofEntityId(int entityId) {
            return new EntityRefImpl(
                    engine, ecs, sceneLayers, entityReferences.capture(entityId));
        }

        @Override
        public EntityRef ofStableId(int stableId) {
            return ofEntityId(engine.findEntityByStableId(stableId));
        }

        @Override
        public EntityRef requireEntityId(int entityId) {
            if (!existsEntityId(entityId)) {
                throw new IllegalStateException("Entity does not exist for entityId=" + entityId);
            }
            return ofEntityId(entityId);
        }

        @Override
        public EntityRef requireStableId(int stableId) {
            int entityId = entityIdOf(stableId);
            if (entityId < 0) {
                throw new IllegalStateException("Entity does not exist for stableId=" + stableId);
            }
            return ofEntityId(entityId);
        }

        @Override
        public EntityRef requireTag(String tag) {
            int entityId = engine.firstEntityByTag(tag);
            if (entityId < 0) {
                throw new IllegalStateException("Entity does not exist for tag='" + tag + "'");
            }
            return ofEntityId(entityId);
        }

        @Override
        public EntityRef[] findAllByTag(String tag) {
            IntArray entityIds = engine.getTagRegistry().get(tag);
            EntityRef[] refs = new EntityRef[entityIds.size];
            for (int i = 0; i < entityIds.size; i++) {
                refs[i] = new EntityRefImpl(
                        engine, ecs, sceneLayers,
                        entityReferences.capture(entityIds.get(i)));
            }
            return refs;
        }

        @Override
        public EntityRef[] findAllByLayerName(String layerName) {
            sceneLayers.bind(engine.getWorld());
            IntArray entityIds = sceneLayers.membersByName(layerName);
            EntityRef[] refs = new EntityRef[entityIds.size];
            for (int i = 0; i < entityIds.size; i++) {
                refs[i] = ofEntityId(entityIds.get(i));
            }
            return refs;
        }

        @Override
        public EntityRef[] findAllByTiledLayerName(String layerName) {
            sceneLayers.bind(engine.getWorld());
            IntArray entityIds = sceneLayers.tiledMembersByName(layerName);
            EntityRef[] refs = new EntityRef[entityIds.size];
            for (int i = 0; i < entityIds.size; i++) {
                refs[i] = ofEntityId(entityIds.get(i));
            }
            return refs;
        }

        @Override
        public EntityRef requireName(String name) {
            int entityId = engine.firstEntityByName(name);
            if (entityId < 0) {
                throw new IllegalStateException("Entity does not exist for name='" + name + "'");
            }
            return ofEntityId(entityId);
        }

        @Override
        public int entityIdOf(int stableId) {
            return engine.findEntityByStableId(stableId);
        }

        @Override
        public int findEntityId(int stableId, int defaultValue) {
            int entityId = entityIdOf(stableId);
            return entityId >= 0 ? entityId : defaultValue;
        }

        @Override
        public int stableIdOf(int entityId) {
            return engine.getIdentityRegistry().getStableId(entityId);
        }

        @Override
        public int ensureStableId(int entityId) {
            return engine.getIdentityRegistry().ensureStableId(entityId);
        }

        @Override
        public boolean existsEntityId(int entityId) {
            World world = engine.getWorld();
            return world != null && entityId >= 0 && world.getEntityManager().isActive(entityId);
        }

        @Override
        public boolean existsStableId(int stableId) {
            return entityIdOf(stableId) >= 0;
        }

        @Override
        public void destroy(EntityRef ref) {
            if (ref == null) return;
            ref.remove();
        }

        @Override
        public void destroyEntityId(int entityId) {
            World world = engine.getWorld();
            if (world == null || entityId < 0 || !world.getEntityManager().isActive(entityId)) return;
            entityReferences.removals.schedule(world, entityId);
        }

        @Override
        public void destroyStableId(int stableId) {
            destroyEntityId(entityIdOf(stableId));
        }
    }

    static final class EntityRefImpl implements EntityRef {
        private final PixscapeEngine engine;
        private final ECSAPI ecs;
        private final SceneLayerResolver sceneLayers;
        private final EntityHandle handle;
        private EntityRef cachedParent;
        private TransformFacade transform;
        private SpriteFacade sprite;
        private QuadDeformFacade quadDeform;
        private AuthoredGeometryFacade geometry;
        private AnimationFacade animation;
        private ParticleFacade particles;
        private ShaderFacade shader;
        private LightFacade light;
        private CustomProperties properties;
        private SpatialEntityFacade spatial;
        private RenderOrderFacade renderOrder;

        EntityRefImpl(PixscapeEngine engine, ECSAPI ecs,
                      SceneLayerResolver sceneLayers,
                      EntityHandle handle) {
            this.engine = engine;
            this.ecs = ecs;
            this.sceneLayers = sceneLayers;
            this.handle = handle;
        }

        @Override
        public int entityId() {
            return handle.entityId;
        }

        @Override
        public int stableId() {
            return handle.exists()
                    ? engine.getIdentityRegistry().getStableId(handle.entityId)
                    : -1;
        }

        @Override
        public boolean exists() {
            return handle.exists();
        }

        @Override
        public EntityRef parent() {
            World world = handle.world();
            GameObjectTopologyState topology = navigationTopology(world);
            int parent = topology == null || TiledEntityRole.of(world, handle.entityId) != TiledEntityRole.NONE
                    ? -1 : topology.parentEntityId[handle.entityId];
            // Topology remains authoritative. Reuse only the view, never a relationship.
            if (parent < 0) {
                cachedParent = null;
            } else if (cachedParent == null || cachedParent.entityId() != parent || !cachedParent.exists()) {
                cachedParent = engine.api().entities().ofEntityId(parent);
            }
            return cachedParent;
        }

        @Override
        public Array<EntityRef> children(Array<EntityRef> out) {
            return collectHierarchy(out, false);
        }

        @Override
        public Array<EntityRef> descendants(Array<EntityRef> out) {
            return collectHierarchy(out, true);
        }

        private GameObjectTopologyState navigationTopology(World world) {
            if (world == null) {
                return null;
            }
            GameObjectHierarchySystem hierarchy = world.getSystem(GameObjectHierarchySystem.class);
            return hierarchy != null && handle.entityId < hierarchy.topology().getEntityCapacity()
                    ? hierarchy.topology() : null;
        }

        private Array<EntityRef> collectHierarchy(Array<EntityRef> out, boolean recursive) {
            if (out == null) {
                throw new IllegalArgumentException("out must not be null");
            }
            out.clear();
            World world = handle.world();
            GameObjectTopologyState topology = navigationTopology(world);
            if (topology == null) {
                return out;
            }
            TiledEntityRole role = TiledEntityRole.of(world, handle.entityId);
            if (role != TiledEntityRole.NONE && role != TiledEntityRole.OBJECT_LAYER) {
                return out;
            }
            int root = handle.entityId;
            int current = topology.firstChildEntityId[root];
            while (current >= 0) {
                if (TiledEntityRole.of(world, current) == TiledEntityRole.NONE) {
                    out.add(engine.api().entities().ofEntityId(current));
                    if (recursive && topology.firstChildEntityId[current] >= 0) {
                        current = topology.firstChildEntityId[current];
                        continue;
                    }
                }
                // Ascend only within this subtree to find the next sibling, without a visit stack.
                while (recursive && current != root && topology.nextSiblingEntityId[current] < 0) {
                    current = topology.parentEntityId[current];
                }
                if (current == root) {
                    break;
                }
                current = topology.nextSiblingEntityId[current];
            }
            return out;
        }

        @Override
        public TransformFacade transform() {
            if (transform == null) transform = new TransformFacadeImpl(handle);
            return transform;
        }

        @Override
        public SpriteFacade sprite() {
            if (sprite == null) sprite = new SpriteFacadeImpl(engine, handle);
            return sprite;
        }

        @Override
        public QuadDeformFacade quadDeform() {
            if (quadDeform == null) quadDeform = new QuadDeformFacadeImpl(handle);
            return quadDeform;
        }

        @Override
        public AuthoredGeometryFacade geometry() {
            if (geometry == null) geometry = new AuthoredGeometryFacadeImpl(handle);
            return geometry;
        }

        @Override
        public AnimationFacade animation() {
            if (animation == null) animation = new AnimationFacadeImpl(engine, handle);
            return animation;
        }

        @Override
        public ParticleFacade particles() {
            if (particles == null) particles = new ParticleFacadeImpl(handle);
            return particles;
        }

        @Override
        public ShaderFacade shader() {
            if (shader == null) shader = new ShaderFacadeImpl(handle);
            return shader;
        }

        @Override
        public LightFacade light() {
            if (light == null) light = new LightFacadeImpl(engine, handle);
            return light;
        }

        @Override
        public CustomProperties properties() {
            if (properties == null) properties = new CustomPropertiesImpl(handle);
            return properties;
        }

        @Override
        public SpatialEntityFacade spatial() {
            if (spatial == null) {
                spatial = new SpatialEntityFacadeImpl(engine, sceneLayers, handle);
            }
            return spatial;
        }

        @Override
        public RenderOrderFacade renderOrder() {
            if (renderOrder == null) {
                renderOrder = new RenderOrderFacadeImpl(
                        sceneLayers, handle);
            }
            return renderOrder;
        }

        @Override
        public ECSAPI ecs() {
            return ecs;
        }

        @Override
        public void remove() {
            World world = handle.world();
            if (world != null) handle.tracker.removals.schedule(world, handle.entityId);
        }
    }

    static final class CustomPropertiesImpl implements CustomProperties {
        private final EntityHandle handle;

        CustomPropertiesImpl(EntityHandle handle) {
            this.handle = handle;
        }

        @Override
        public int size() {
            PropertySet properties = properties();
            return properties != null ? properties.size() : 0;
        }

        @Override
        public boolean isEmpty() {
            return size() == 0;
        }

        @Override
        public boolean contains(String name) {
            PropertySet properties = properties();
            return properties != null && properties.contains(name);
        }

        @Override
        public PropertyType typeOf(String name) {
            PropertySet properties = properties();
            return properties != null ? properties.typeOf(name) : null;
        }

        @Override
        public String getString(String name, String fallback) {
            PropertySet properties = properties();
            return properties != null ? properties.getString(name, fallback) : fallback;
        }

        @Override
        public boolean getBoolean(String name, boolean fallback) {
            PropertySet properties = properties();
            return properties != null ? properties.getBoolean(name, fallback) : fallback;
        }

        @Override
        public int getInt(String name, int fallback) {
            PropertySet properties = properties();
            return properties != null ? properties.getInt(name, fallback) : fallback;
        }

        @Override
        public double getDouble(String name, double fallback) {
            PropertySet properties = properties();
            return properties != null ? properties.getDouble(name, fallback) : fallback;
        }

        @Override
        public ListProperty getListValue(String name) {
            PropertySet properties = properties();
            return properties != null ? properties.getListValue(name) : null;
        }

        @Override
        public EnumProperty getEnumValue(String name) {
            PropertySet properties = properties();
            return properties != null ? properties.getEnumValue(name) : null;
        }

        @Override
        public float getFloat(String name, float fallback) {
            PropertySet properties = properties();
            return properties != null ? properties.getFloat(name, fallback) : fallback;
        }

        @Override
        public int getColorRgba8888(String name, int fallback) {
            PropertySet properties = properties();
            return properties != null ? properties.getColorRgba8888(name, fallback) : fallback;
        }

        @Override
        public int getObjectStableId(String name, int fallbackStableId) {
            PropertySet properties = properties();
            return properties != null
                    ? properties.getObjectStableId(name, fallbackStableId)
                    : fallbackStableId;
        }

        @Override
        public ClassProperty getClassValue(String name) {
            PropertySet properties = properties();
            return properties != null ? properties.getClassValue(name) : null;
        }

        @Override
        public ImportedProperty getImportedValue(String name) {
            PropertySet properties = properties();
            return properties != null ? properties.getImportedValue(name) : null;
        }

        private PropertySet properties() {
            World world = handle.world();
            if (world == null) return null;
            CustomPropertiesComponent component = world
                    .getMapper(CustomPropertiesComponent.class)
                    .getSafe(handle.entityId, null);
            return component != null ? component.properties : null;
        }

    }

    static final class RenderOrderFacadeImpl implements RenderOrderFacade {
        private final SceneLayerResolver sceneLayers;
        private final EntityHandle handle;
        private EntityIndexComponent validatedEntityIndex;

        RenderOrderFacadeImpl(SceneLayerResolver sceneLayers,
                              EntityHandle handle) {
            this.sceneLayers = sceneLayers;
            this.handle = handle;
        }

        @Override
        public boolean exists() {
            return resolveEntityIndex();
        }

        @Override
        public int layerIndex() {
            if (isGameObjectMember()) {
                return resolveEntityIndex() ? effectiveMemberLayerIndex() : -1;
            }
            return resolveEntityIndex() ? validatedEntityIndex.layerIndex : -1;
        }

        @Override
        public int zIndex() {
            if (isGameObjectMember()) return resolveEntityIndex() ? validatedEntityIndex.zIndex : 0;
            return resolveEntityIndex() ? validatedEntityIndex.zIndex : 0;
        }

        @Override
        public RenderOrderFacade layerIndex(int layerIndex) {
            if (!resolveEntityIndex()) return this;
            requireIndependentLayer("layerIndex(int)");
            validateZIndex(validatedEntityIndex.zIndex, "layerIndex(int)");
            int resolved = layers().requireLayerIndex(layerIndex);
            apply(resolved, validatedEntityIndex.zIndex);
            return this;
        }

        @Override
        public RenderOrderFacade zIndex(int zIndex) {
            if (!resolveEntityIndex()) return this;
            validateZIndex(zIndex, "zIndex(int)");
            if (isGameObjectMember()) {
                applyLocalZ(zIndex);
                return this;
            }
            apply(validatedEntityIndex.layerIndex, zIndex);
            return this;
        }

        @Override
        public RenderOrderFacade set(int layerIndex, int zIndex) {
            if (!resolveEntityIndex()) return this;
            requireIndependentLayer("set(int, int)");
            int resolved = layers().requireLayerIndex(layerIndex);
            validateZIndex(zIndex, "set(int, int)");
            apply(resolved, zIndex);
            return this;
        }

        private boolean resolveEntityIndex() {
            World world = handle.world();
            if (world == null) {
                validatedEntityIndex = null;
                return false;
            }
            validatedEntityIndex = world.getMapper(EntityIndexComponent.class)
                    .getSafe(handle.entityId, null);
            return validatedEntityIndex != null;
        }

        private SceneLayerResolver layers() {
            sceneLayers.bind(handle.world());
            return sceneLayers;
        }

        private static void validateZIndex(int zIndex, String operation) {
            if (zIndex < SortKey64.MIN_Z || zIndex > SortKey64.MAX_Z) {
                throw new IllegalArgumentException("zIndex " + zIndex
                        + " is outside the supported range [" + SortKey64.MIN_Z
                        + ", " + SortKey64.MAX_Z + "] for render-order operation "
                        + operation + ".");
            }
        }

        private void requireIndependentLayer(String operation) {
            if (isGameObjectMember()) {
                throw new IllegalStateException("Render-order operation " + operation
                        + " cannot change the global layer of a Game Object member; "
                        + "the top-level root owns effective Layer placement.");
            }
        }

        private boolean isGameObjectMember() {
            World world = handle.world();
            return world != null && world.getMapper(GameObjectMemberComponent.class)
                    .has(handle.entityId);
        }

        private int effectiveMemberLayerIndex() {
            World world = handle.world();
            if (world == null) return -1;
            IdentityRegistry identities = IdentityRegistry.boundTo(world);
            if (identities == null) return -1;
            int entityId = handle.entityId;
            ComponentMapper<GameObjectMemberComponent> members =
                    world.getMapper(GameObjectMemberComponent.class);
            for (int depth = 0; depth < 256; depth++) {
                GameObjectMemberComponent member = members.getSafe(entityId, null);
                if (member == null) {
                    EntityIndexComponent rootIndex = world.getMapper(EntityIndexComponent.class)
                            .getSafe(entityId, null);
                    return rootIndex != null ? rootIndex.layerIndex : -1;
                }
                entityId = identities.findByStableId(member.parentStableId);
                if (entityId < 0) return -1;
            }
            return -1;
        }

        private void applyLocalZ(int zIndex) {
            if (validatedEntityIndex.zIndex == zIndex) return;
            validatedEntityIndex.zIndex = zIndex;
            World world = handle.world();
            DirtyTrackerSystem dirty = world != null ? world.getSystem(DirtyTrackerSystem.class) : null;
            if (dirty != null) dirty.order(handle.entityId);
        }

        private void apply(int layerIndex, int zIndex) {
            apply(handle.world(), handle.entityId, validatedEntityIndex, layerIndex, zIndex);
        }

        private static void apply(World world, int id, EntityIndexComponent index, int layerIndex, int zIndex) {
            boolean layerChanged = index.layerIndex != layerIndex;
            boolean orderChanged = index.zIndex != zIndex;
            if (!layerChanged && !orderChanged) return;

            index.layerIndex = layerIndex;
            index.zIndex = zIndex;

            DirtyTrackerSystem dirty = world != null ? world.getSystem(DirtyTrackerSystem.class) : null;
            if (dirty == null) return;
            if (layerChanged) {
                dirty.layer(id);
                dirty.order(id);
            } else if (orderChanged) {
                dirty.order(id);
            }
        }

    }

    /** INTERNAL. Use the same sampled axes for the attachment point and inherited channels. */
    public static Vector2 actionImageToWorld(ActionTarget.Pose pose, float x, float y,
                                            float angle, float sx, float sy, Vector2 out) {
        float dx = (x - pose.originX()) * sx;
        float dy = (y - pose.originY()) * sy;
        float cos = MathUtils.cos(angle), sin = MathUtils.sin(angle);
        return out.set(pose.x() + dx * cos - dy * sin, pose.y() + dx * sin + dy * cos);
    }

    /** INTERNAL. A value rejected by a transform constraint, including during an action. */
    public static final class RejectedTransform extends IllegalArgumentException {
        private RejectedTransform(String message) {
            super(message);
        }

        private RejectedTransform(IllegalArgumentException reason) {
            super(reason.getMessage(), reason);
        }
    }

    /** INTERNAL. A pose is unavailable for projection or owned by Physics. */
    public static final class UnavailableTransform extends IllegalStateException {
        private UnavailableTransform(String message) {
            super(message);
        }
    }

    /** INTERNAL. Validate the existing capability without creating a component or writing a pose. */
    private static TransformFacadeImpl actionTransform(EntityRef target) {
        if (!(target instanceof EntityRefImpl)) {
            throw new IllegalArgumentException("Expected a Runtime entity reference.");
        }
        TransformFacadeImpl transform = (TransformFacadeImpl) target.transform();
        if (transform.t(false) == null) {
            throw new RejectedTransform("Action requires an existing transform.");
        }
        return transform;
    }

    /** INTERNAL. Preflight uses the same guards as the actual facade writes. */
    public static void requireActionPosition(EntityRef target) {
        TransformFacadeImpl.requirePhysicsMutationAllowed(actionTransform(target).handle);
    }

    /** INTERNAL. */
    public static void requireActionRotation(EntityRef target, float angle) {
        actionTransform(target).requireRotation(angle);
    }

    /** INTERNAL. */
    public static void requireActionScale(EntityRef target, float sx, float sy) {
        actionTransform(target).requireScale(sx, sy);
    }

    private static WorldTransformState publishedPose(World world, int id) {
        GameObjectHierarchySystem hierarchy = world.getSystem(GameObjectHierarchySystem.class);
        WorldTransformState poses = hierarchy == null ? null : hierarchy.worldTransforms();
        return poses != null && poses.isResolved(id) ? poses : null;
    }

    private static boolean needsPublishedPose(World world, int id) {
        return world.getMapper(GameObjectMemberComponent.class).has(id)
                || world.getMapper(PhysicsRuntimeBodyComponent.class).has(id);
    }

    static final class TransformFacadeImpl implements TransformFacade {
        private final EntityHandle handle;

        TransformFacadeImpl(EntityHandle handle) {
            this.handle = handle;
        }

        @Override
        public float x() {
            TransformComponent t = t(false);
            return t != null ? t.x : 0f;
        }

        @Override
        public float y() {
            TransformComponent t = t(false);
            return t != null ? t.y : 0f;
        }

        @Override
        public Vector2 xy() {
            return xy(new Vector2());
        }

        @Override
        public Vector2 xy(Vector2 out) {
            if (out == null) {
                throw new IllegalArgumentException("out must not be null");
            }
            TransformComponent t = t(false);
            return t != null ? out.set(t.x, t.y) : out.set(0f, 0f);
        }

        private WorldTransformState pose(TransformComponent transform) {
            if (transform == null) {
                throw new UnavailableTransform("Coordinate conversion requires a live entity with a transform.");
            }
            World world = handle.world();
            WorldTransformState poses = publishedPose(world, handle.entityId);
            if (poses == null && needsPublishedPose(world, handle.entityId)) {
                throw new UnavailableTransform("Entity pose has not been resolved yet.");
            }
            return poses;
        }

        private Vector2 convert(float x, float y, Vector2 out, boolean inverse, boolean vector) {
            TransformComponent transform = t(false);
            WorldTransformState poses = pose(transform);
            int id = handle.entityId;
            float m00, m01, m02, m10, m11, m12;
            if (poses != null) {
                m00 = poses.m00[id];
                m01 = poses.m01[id];
                m02 = poses.m02[id];
                m10 = poses.m10[id];
                m11 = poses.m11[id];
                m12 = poses.m12[id];
            } else {
                // Match GameObjectTransformMath.toMemberFrame before the first published pose.
                boolean gameObject = handle.world().getMapper(GameObjectComponent.class).has(id);
                float cos = (float) Math.cos(transform.rotationRad);
                float sin = (float) Math.sin(transform.rotationRad);
                m00 = cos * transform.scaleX;
                m01 = -sin * transform.scaleY;
                m10 = sin * transform.scaleX;
                m11 = cos * transform.scaleY;
                m02 = transform.x;
                m12 = transform.y;
                if (gameObject) {
                    m02 = transform.x + transform.originX - m00 * transform.originX - m01 * transform.originY;
                    m12 = transform.y + transform.originY - m10 * transform.originX - m11 * transform.originY;
                }
            }

            if (!inverse) {
                float tx = m00 * x + m01 * y;
                float ty = m10 * x + m11 * y;
                return vector ? out.set(tx, ty) : out.set(tx + m02, ty + m12);
            }
            float determinant = m00 * m11 - m01 * m10;
            if (!Float.isFinite(determinant) || Math.abs(determinant) <= 0.000001f) {
                throw new UnavailableTransform("Entity frame is not invertible.");
            }
            float dx = vector ? x : x - m02;
            float dy = vector ? y : y - m12;
            return out.set((m11 * dx - m01 * dy) / determinant, (m00 * dy - m10 * dx) / determinant);
        }

        @Override
        public Vector2 localToWorld(float x, float y, Vector2 out) {
            if (out == null) {
                throw new IllegalArgumentException("out must not be null");
            }
            requireFinite("Local point", x, y);
            return convert(x, y, out, false, false);
        }

        @Override
        public Vector2 worldToLocal(float x, float y, Vector2 out) {
            if (out == null) {
                throw new IllegalArgumentException("out must not be null");
            }
            requireFinite("World point", x, y);
            return convert(x, y, out, true, false);
        }

        @Override
        public Vector2 localVectorToWorld(float x, float y, Vector2 out) {
            if (out == null) {
                throw new IllegalArgumentException("out must not be null");
            }
            requireFinite("Local vector", x, y);
            return convert(x, y, out, false, true);
        }

        @Override
        public Vector2 worldVectorToLocal(float x, float y, Vector2 out) {
            if (out == null) {
                throw new IllegalArgumentException("out must not be null");
            }
            requireFinite("World vector", x, y);
            return convert(x, y, out, true, true);
        }

        @Override
        public float originX() {
            TransformComponent t = t(false);
            return t != null ? t.originX : 0f;
        }

        @Override
        public float originY() {
            TransformComponent t = t(false);
            return t != null ? t.originY : 0f;
        }

        @Override
        public float rotationRad() {
            TransformComponent t = t(false);
            return t != null ? t.rotationRad : 0f;
        }

        @Override
        public float scaleX() {
            TransformComponent t = t(false);
            return t != null ? t.scaleX : 1f;
        }

        @Override
        public float scaleY() {
            TransformComponent t = t(false);
            return t != null ? t.scaleY : 1f;
        }

        private DimensionsComponent dimensions() {
            World world = handle.world();
            DimensionsComponent d = world == null ? null
                    : world.getMapper(DimensionsComponent.class).getSafe(handle.entityId, null);
            if (d == null) {
                throw new UnavailableTransform("Expected logical image dimensions.");
            }
            return d;
        }

        @Override
        public Vector2 origin(Vector2 out) {
            if (out == null) {
                throw new IllegalArgumentException("Expected an output vector");
            }
            TransformComponent t = t(false);
            WorldTransformState poses = pose(t);
            int id = handle.entityId;
            return poses == null ? out.set(t.x, t.y) : out.set(poses.x[id], poses.y[id]);
        }

        @Override
        public Vector2 imageToWorld(float x, float y, Vector2 out) {
            if (out == null) {
                throw new IllegalArgumentException("Expected an output vector");
            }
            requireFinite("Image point", x, y);
            TransformComponent t = t(false);
            WorldTransformState poses = pose(t);
            int id = handle.entityId;
            float dx = x - t.originX, dy = y - t.originY;
            if (poses != null) {
                return out.set(poses.m00[id] * dx + poses.m01[id] * dy + poses.x[id],
                        poses.m10[id] * dx + poses.m11[id] * dy + poses.y[id]);
            }
            if (!Float.isFinite(dx) || !Float.isFinite(dy)) {
                throw new RejectedTransform("Image offset exceeds the finite local vector range.");
            }
            return convert(dx, dy, out, false, true).add(t.x, t.y);
        }

        @Override
        public Vector2 center(Vector2 out) {
            DimensionsComponent d = dimensions();
            return imageToWorld(d.width * .5f, d.height * .5f, out);
        }

        @Override
        public Vector2 bottomCenter(Vector2 out) {
            return imageToWorld(dimensions().width * .5f, 0f, out);
        }

        @Override
        public Rectangle bounds(Rectangle out) {
            if (out == null) {
                throw new IllegalArgumentException("Expected an output rectangle");
            }
            DimensionsComponent d = dimensions();
            TransformComponent t = t(false);
            WorldTransformState poses = pose(t);
            int id = handle.entityId;
            float x = poses == null ? t.x : poses.x[id], y = poses == null ? t.y : poses.y[id];
            float a, b, c, e;
            if (poses != null) {
                a = poses.m00[id];
                b = poses.m01[id];
                c = poses.m10[id];
                e = poses.m11[id];
            } else {
                float cos = (float) Math.cos(t.rotationRad), sin = (float) Math.sin(t.rotationRad);
                a = cos * t.scaleX;
                b = -sin * t.scaleY;
                c = sin * t.scaleX;
                e = cos * t.scaleY;
            }
            // Each axis is the sum of two independent projected intervals.
            float left = -t.originX, right = d.width - t.originX;
            float bottom = -t.originY, top = d.height - t.originY;
            float minX = Math.min(a * left, a * right) + Math.min(b * bottom, b * top) + x;
            float minY = Math.min(c * left, c * right) + Math.min(e * bottom, e * top) + y;
            float maxX = Math.max(a * left, a * right) + Math.max(b * bottom, b * top) + x;
            float maxY = Math.max(c * left, c * right) + Math.max(e * bottom, e * top) + y;
            return out.set(minX, minY, maxX - minX, maxY - minY);
        }

        @Override
        public float scaledRectangleRadiusFromOrigin() {
            DimensionsComponent d = dimensions();
            TransformComponent t = t(false);
            WorldTransformState poses = pose(t);
            int id = handle.entityId;
            float sx = poses == null ? t.scaleX : poses.scaleX[id];
            float sy = poses == null ? t.scaleY : poses.scaleY[id];
            float dx = Math.max(Math.abs(t.originX), Math.abs(d.width - t.originX)) * Math.abs(sx);
            float dy = Math.max(Math.abs(t.originY), Math.abs(d.height - t.originY)) * Math.abs(sy);
            return (float) Math.sqrt(dx * dx + dy * dy);
        }

        @Override
        public TransformFacade setPose(float x, float y, float radians) {
            if (handle.world() == null) {
                return this;
            }
            requireFinite("Transform position", x, y);
            requireRotation(radians);
            TransformComponent t = t(true);
            int changed = GeometryDirty.NONE;
            if (t.x != x || t.y != y) {
                t.x = x;
                t.y = y;
                changed = GeometryDirty.POSITION;
            }
            if (t.rotationRad != radians) {
                t.rotationRad = radians;
                changed |= GeometryDirty.ROTATION;
            }
            if (changed != GeometryDirty.NONE) {
                markGeometry(changed);
            }
            return this;
        }

        @Override
        public TransformFacade setPosition(float x, float y) {
            if (handle.world() == null) return this;
            requireFinite("Transform position", x, y);
            requirePhysicsMutationAllowed(handle);
            TransformComponent t = t(true);
            if (t == null) return this;
            position(handle.world(), handle.entityId, t, x, y);
            return this;
        }

        private static void position(World world, int id, TransformComponent t, float x, float y) {
            if (t.x != x || t.y != y) {
                t.x = x;
                t.y = y;
                DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
                if (dirty != null) {
                    dirty.geometry(id, GeometryDirty.POSITION);
                }
            }
        }

        @Override
        public TransformFacade setX(float x) {
            if (handle.world() == null) return this;
            requireFinite("Transform x", x);
            requirePhysicsMutationAllowed(handle);
            TransformComponent t = t(true);
            if (t != null && t.x != x) {
                t.x = x;
                markGeometry(GeometryDirty.POSITION);
            }
            return this;
        }

        @Override
        public TransformFacade setY(float y) {
            if (handle.world() == null) return this;
            requireFinite("Transform y", y);
            requirePhysicsMutationAllowed(handle);
            TransformComponent t = t(true);
            if (t != null && t.y != y) {
                t.y = y;
                markGeometry(GeometryDirty.POSITION);
            }
            return this;
        }

        @Override
        public TransformFacade moveBy(float dx, float dy) {
            if (handle.world() == null) return this;
            requireFinite("Transform movement", dx, dy);
            requirePhysicsMutationAllowed(handle);
            if (dx != 0f || dy != 0f) {
                TransformComponent t = t(true);
                if (t != null) {
                    float x = t.x + dx;
                    float y = t.y + dy;
                    requireFinite("Transform position", x, y);
                    t.x = x;
                    t.y = y;
                    markGeometry(GeometryDirty.POSITION);
                }
            }
            return this;
        }

        private void requireTiledTransform(float angle, float sx, float sy, float ox, float oy) {
            TiledEntityRole role = TiledEntityRole.of(handle.world(), handle.entityId);
            try {
                TiledEntityRole.requireTransform(role, angle, sx, sy, ox, oy);
            } catch (IllegalArgumentException rejected) {
                throw new RejectedTransform(rejected);
            }
        }

        private void requireRotation(float radians) {
            requireFinite("Transform rotation", radians);
            TransformComponent current = t(false);
            requireTiledTransform(radians, scaleX(), scaleY(),
                    current == null ? 0f : current.originX, current == null ? 0f : current.originY);
            requirePhysicsMutationAllowed(handle);
        }

        @Override
        public TransformFacade setRotationRad(float radians) {
            if (handle.world() == null) {
                return this;
            }
            requireRotation(radians);
            TransformComponent t = t(true);
            if (t != null && t.rotationRad != radians) {
                t.rotationRad = radians;
                markGeometry(GeometryDirty.ROTATION);
            }
            return this;
        }

        @Override
        public TransformFacade rotateByRad(float radians) {
            if (handle.world() == null) return this;
            requireFinite("Transform rotation delta", radians);
            TransformComponent current = t(false);
            requireTiledTransform(rotationRad() + radians, scaleX(), scaleY(),
                    current == null ? 0f : current.originX, current == null ? 0f : current.originY);
            requirePhysicsMutationAllowed(handle);
            if (radians != 0f) {
                TransformComponent t = t(true);
                if (t != null) {
                    float rotation = t.rotationRad + radians;
                    requireFinite("Transform rotation", rotation);
                    t.rotationRad = rotation;
                    markGeometry(GeometryDirty.ROTATION);
                }
            }
            return this;
        }

        @Override
        public TransformFacade setScale(float uniform) {
            return setScale(uniform, uniform);
        }

        private void requireScale(float sx, float sy) {
            requireFinite("Transform scale", sx, sy);
            TransformComponent current = t(false);
            requireTiledTransform(rotationRad(), sx, sy,
                    current == null ? 0f : current.originX, current == null ? 0f : current.originY);
            requireScaleMutationAllowed(sx, sy);
        }

        @Override
        public TransformFacade setScale(float sx, float sy) {
            if (handle.world() == null) {
                return this;
            }
            requireScale(sx, sy);
            TransformComponent t = t(true);
            if (t != null && (t.scaleX != sx || t.scaleY != sy)) {
                t.scaleX = sx;
                t.scaleY = sy;
                markGeometry(GeometryDirty.SCALE);
            }
            return this;
        }

        @Override
        public TransformFacade setScaleX(float sx) {
            return setScale(sx, scaleY());
        }

        @Override
        public TransformFacade setScaleY(float sy) {
            return setScale(scaleX(), sy);
        }

        @Override
        public TransformFacade setOrigin(float ox, float oy) {
            if (handle.world() == null) return this;
            requireFinite("Transform origin", ox, oy);
            requireTiledTransform(rotationRad(), scaleX(), scaleY(), ox, oy);
            requirePhysicsMutationAllowed(handle);
            TransformComponent t = t(true);
            if (t != null && (t.originX != ox || t.originY != oy)) {
                t.originX = ox;
                t.originY = oy;
                markGeometry(GeometryDirty.ORIGIN);
            }
            return this;
        }

        private TransformComponent t(boolean create) {
            World world = handle.world();
            if (world == null) return null;
            ComponentMapper<TransformComponent> mapper = world.getMapper(TransformComponent.class);
            if (create) {
                return mapper.has(handle.entityId)
                        ? mapper.get(handle.entityId)
                        : mapper.create(handle.entityId);
            }
            return mapper.getSafe(handle.entityId, null);
        }

        private void markGeometry(int subMask) {
            World world = handle.world();
            DirtyTrackerSystem dirty = world != null
                    ? world.getSystem(DirtyTrackerSystem.class) : null;
            if (dirty != null) dirty.geometry(handle.entityId, subMask);
        }

        private void requireScaleMutationAllowed(float sx, float sy) {
            World world = handle.world();
            // Validate the complete candidate before creating or changing the transform.
            boolean isGameObject = world.getMapper(GameObjectComponent.class).has(handle.entityId);
            if (isGameObject && (sx <= 0f || Float.compare(sx, sy) != 0)) {
                throw new RejectedTransform(
                        "Game Object parent scale must be finite, positive, and uniform.");
            }
            GameObjectHierarchySystem hierarchy = world.getSystem(GameObjectHierarchySystem.class);
            boolean hasOwnCompositionBody = isGameObject
                    && world.getMapper(PhysicsBodyComponent.class).has(handle.entityId);
            boolean hasPhysicsDescendants = !hasOwnCompositionBody && hierarchy != null
                    && hierarchy.containsPhysicsInDescendants(handle.entityId);
            if (isGameObject && (hasOwnCompositionBody || hasPhysicsDescendants)) {
                TransformComponent current = t(false);
                if (current == null || current.scaleX != sx || current.scaleY != sy) {
                    throw new RejectedTransform(
                            "Cannot resize a composition containing authored Physics, including its root.");
                }
                return;
            }
            if (!hasPhysicsDescendants) {
                return;
            }
            PhysicsPoseAuthority authority = world.getSystem(PhysicsPoseAuthority.class);
            if (authority != null && authority.isRuntimePhysics()) {
                throw new UnavailableTransform(
                        "Scale mutation is not allowed while Runtime Physics owns a descendant Body.");
            }
            if (Float.compare(sx, 1f) != 0 || Float.compare(sy, 1f) != 0) {
                throw new RejectedTransform(
                        "Physics Game Object hierarchy requires parent scale (1, 1).");
            }
        }

        private static void requirePhysicsMutationAllowed(EntityHandle handle) {
            requirePhysicsMutationAllowed(handle.world(), handle.entityId);
        }

        private static void requirePhysicsMutationAllowed(World world, int id) {
            if (world == null) return;
            PhysicsPoseAuthority authority = world.getSystem(PhysicsPoseAuthority.class);
            if (authority == null || !authority.isRuntimePhysics()) return;

            PhysicsRuntimeBodyComponent runtime = world.getMapper(PhysicsRuntimeBodyComponent.class)
                    .getSafe(id, null);
            if (runtime != null && runtime.body != null) {
                throw new UnavailableTransform(
                        "Transform mutation is not allowed while Runtime Physics owns this realized Body.");
            }
        }
    }

    static final class SpatialEntityFacadeImpl implements SpatialEntityFacade {
        private final PixscapeEngine engine;
        private final SceneLayerResolver sceneLayers;
        private final EntityHandle handle;
        private EntityRef cachedOwner;

        SpatialEntityFacadeImpl(PixscapeEngine engine, SceneLayerResolver sceneLayers, EntityHandle handle) {
            this.engine = engine;
            this.sceneLayers = sceneLayers;
            this.handle = handle;
        }

        @Override
        public boolean hasOwnFootprint() {
            return footprint(false) != null;
        }

        @Override
        public EntityRef resolvedOwner() {
            World world = handle.world();
            if (world == null) {
                return null;
            }
            GameObjectCompositionSystem composition = world.getSystem(GameObjectCompositionSystem.class);
            int owner = composition != null ? composition.spatialOwner(handle.entityId)
                    : hasOwnFootprint() ? handle.entityId : -1;
            if (owner < 0) {
                cachedOwner = null;
                return null;
            }
            if (cachedOwner == null || cachedOwner.entityId() != owner || !cachedOwner.exists()) {
                cachedOwner = engine.api().entities().ofEntityId(owner);
            }
            return cachedOwner;
        }

        @Override
        public boolean center(Vector2 out) {
            if (out == null) {
                throw new IllegalArgumentException("Expected an output vector");
            }
            EntityRef owner = resolvedOwner();
            if (owner == null) {
                return false;
            }
            World world = handle.world();
            int id = owner.entityId();
            WorldTransformState poses = publishedPose(world, id);
            if (poses == null && needsPublishedPose(world, id)) {
                return false;
            }
            return SpatialActorPose.center(id, world.getMapper(TransformComponent.class).getSafe(id, null),
                    world.getMapper(SpatialFootprintComponent.class).getSafe(id, null), poses, out);
        }

        @Override
        public SpatialEntityFacade addFootprint() {
            if (handle.world() != null && !hasOwnFootprint()) {
                footprint(true);
                footprintChanged();
            }
            return this;
        }

        @Override
        public SpatialEntityFacade removeFootprint() {
            World world = handle.world();
            if (world != null && hasOwnFootprint()) {
                validateFootprintChange(world, false);
                world.getMapper(games.pixscape.runtime.component.spatial.SpatialFootprintComponent.class)
                        .remove(handle.entityId);
                publishFootprintOwnership(world);
                footprintChanged();
            }
            return this;
        }

        private void footprintChanged() {
            World world = handle.world();
            DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
            if (dirty != null) {
                dirty.order(handle.entityId);
            }
        }

        @Override
        public float altitude() {
            games.pixscape.runtime.component.spatial.SpatialFootprintComponent c = footprint(false);
            return c != null ? c.altitude : 0f;
        }

        @Override
        public SpatialEntityFacade setAltitude(float altitude) {
            if (handle.world() == null) return this;
            requireFinite("Spatial altitude", altitude);
            footprint(true).altitude = altitude;
            footprintChanged();
            return this;
        }

        @Override
        public boolean participatesInRenderOrder() {
            World world = handle.world();
            if (world == null) {
                return false;
            }
            SpatialRenderOrderSystem system = world.getSystem(SpatialRenderOrderSystem.class);
            return system != null && system.participatesInRenderOrder(handle.entityId);
        }

        private float imageSize(boolean width) {
            World world = handle.world();
            if (world == null) {
                return 0f;
            }
            DimensionsComponent size = world.getMapper(DimensionsComponent.class).getSafe(handle.entityId, null);
            float result = size == null ? 0f : width ? size.width : size.height;
            if (!Float.isFinite(result) || result <= 0f) {
                throw new IllegalStateException("Spatial rectangle requires positive image dimensions.");
            }
            return result;
        }

        @Override
        public float rectangleHeight() {
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = requiredRectangle();
            return (rectangle == null ? 0f : rectangle.height) * imageSize(false);
        }

        @Override
        public float rectangleWidth() {
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = requiredRectangle();
            return (rectangle == null ? 0f : rectangle.width) * imageSize(true);
        }

        @Override
        public float rectangleX() {
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = requiredRectangle();
            return rectangle == null ? 0f : rectangle.x * imageSize(true);
        }

        @Override
        public float rectangleY() {
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = requiredRectangle();
            return rectangle == null ? 0f : rectangle.y * imageSize(false);
        }

        @Override
        public float shadowPivotX() {
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = requiredRectangle();
            return rectangle == null ? 0f : rectangle.pivotX;
        }

        @Override
        public float shadowPivotY() {
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = requiredRectangle();
            return rectangle == null ? 0f : rectangle.pivotY;
        }

        @Override
        public SpatialEntityFacade setRectangle(float x, float y, float width, float height) {
            if (handle.world() == null) {
                return this;
            }
            requireFinite("Spatial rectangle placement", x, y);
            requireFinite("Spatial rectangle size", width, height);
            if (width <= 0f || height <= 0f) {
                throw new IllegalArgumentException("Spatial rectangle dimensions must be strictly positive.");
            }
            float imageWidth = imageSize(true), imageHeight = imageSize(false);
            x /= imageWidth;
            y /= imageHeight;
            width /= imageWidth;
            height /= imageHeight;
            requireFinite("Normalized Spatial rectangle position", x, y);
            requireFinite("Normalized Spatial rectangle size", width, height);
            if (width <= 0f || height <= 0f) {
                throw new IllegalArgumentException("Normalized Spatial rectangle dimensions must remain strictly positive.");
            }
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = activeRectangle(comp(false), false);
            if (rectangle != null && rectangle.x == x && rectangle.y == y && rectangle.width == width && rectangle.height == height) {
                return this;
            }
            rectangle = activeRectangle(comp(true), true);
            rectangle.x = x;
            rectangle.y = y;
            rectangle.width = width;
            rectangle.height = height;
            return this;
        }

        @Override
        public SpatialEntityFacade setShadowPivot(float x, float y) {
            if (handle.world() == null) return this;
            requireFinite("Spatial shadow pivot", x, y);
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = activeRectangle(comp(false), false);
            if (rectangle != null && rectangle.pivotX == x && rectangle.pivotY == y) {
                return this;
            }
            rectangle = activeRectangle(comp(true), true);
            rectangle.pivotX = x;
            rectangle.pivotY = y;
            return this;
        }

        private games.pixscape.runtime.spatial.ActorSpatialRectangleData requiredRectangle() {
            if (handle.world() == null) {
                return null;
            }
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = activeRectangle(comp(false), false);
            if (rectangle == null) {
                throw new IllegalStateException("Spatial visual has no authored representation for its active image/clip.");
            }
            return rectangle;
        }

        private games.pixscape.runtime.spatial.ActorSpatialRectangleData activeRectangle(SpatialRepresentationComponent c, boolean create) {
            if (c == null) return null;
            World world = handle.world();
            AnimationComponent animation = world.getMapper(AnimationComponent.class).getSafe(handle.entityId, null);
            AssetRefComponent asset = world.getMapper(AssetRefComponent.class).getSafe(handle.entityId, null);
            String clip = animation == null ? null : animation.currentClip;
            int assetId = asset == null ? 0 : asset.assetId;
            if (!create) {
                return c.rectangles == null ? null : c.rectangles.resolve(assetId, clip);
            }
            if (c.rectangles == null) {
                c.rectangles = new games.pixscape.runtime.spatial.ActorSpatialRectangles();
            }
            games.pixscape.runtime.spatial.ActorSpatialRectangleData rectangle = c.rectangles.get(assetId, clip);
            if (rectangle == null) {
                games.pixscape.runtime.spatial.ActorSpatialRectangleData inherited = c.rectangles.resolve(assetId, clip);
                rectangle = inherited == null ? new games.pixscape.runtime.spatial.ActorSpatialRectangleData() : inherited.copy();
                c.rectangles.put(assetId, clip, rectangle);
                c.rectangles.bindInitial(assetId, clip);
            }
            return rectangle;
        }

        private games.pixscape.runtime.component.spatial.SpatialFootprintComponent footprint(boolean create) {
            World world = handle.world();
            if (world == null) {
                return null;
            }
            if (create) {
                TiledEntityRole.requireActorCapability(world, handle.entityId, "Footprint");
            }
            ComponentMapper<games.pixscape.runtime.component.spatial.SpatialFootprintComponent> mapper =
                    world.getMapper(games.pixscape.runtime.component.spatial.SpatialFootprintComponent.class);
            if (create && !mapper.has(handle.entityId)) {
                GameObjectTopologyState topology = validateFootprintChange(world, true);
                games.pixscape.runtime.service.SpatialRepresentationAuthoring.PreparedSubtree representations =
                        games.pixscape.runtime.service.SpatialRepresentationAuthoring.prepareSubtree(world, handle.entityId,
                                topology);
                games.pixscape.runtime.component.spatial.SpatialFootprintComponent result = mapper.create(handle.entityId);
                representations.apply();
                publishFootprintOwnership(world);
                return result;
            }
            return mapper.getSafe(handle.entityId, null);
        }

        private GameObjectTopologyState validateFootprintChange(World world, boolean adding) {
            GameObjectHierarchySystem hierarchy = world.getSystem(GameObjectHierarchySystem.class);
            GameObjectTopologyState topology = hierarchy == null ? null : hierarchy.topologyForRemoval();
            int entity = handle.entityId;
            int parent = topology != null && entity < topology.getEntityCapacity() ? topology.parentEntityId[entity] : -1;
            GameObjectHierarchyValidator.validateLightingChange(world, topology, entity, parent, adding,
                    adding ? "add footprint" : "remove footprint");
            return topology;
        }

        private void publishFootprintOwnership(World world) {
            GameObjectCompositionSystem composition = world.getSystem(GameObjectCompositionSystem.class);
            if (composition != null) {
                composition.refreshSpatialOwners(handle.entityId);
            }
        }

        @Override
        public float footprintRadius() {

            games.pixscape.runtime.component.spatial.SpatialFootprintComponent value = footprint(false);
            return value == null ? 0f : value.radiusPx;

        }
        @Override
        public float footprintOffsetX() {
            games.pixscape.runtime.component.spatial.SpatialFootprintComponent value = footprint(false);
            return value == null ? 0f : value.localOffsetXPx;
        }
        @Override
        public float footprintOffsetY() {
            games.pixscape.runtime.component.spatial.SpatialFootprintComponent value = footprint(false);
            return value == null ? 0f : value.localOffsetYPx;
        }

        @Override public SpatialEntityFacade setFootprint(float offsetX, float offsetY, float radius) {
            if (handle.world() == null) {
                return this;
            }
            requireFinite("Spatial footprint offset", offsetX, offsetY);
            requireFinite("Spatial footprint radius", radius);
            if (radius <= 0f) {
                throw new IllegalArgumentException("Spatial footprint radius must be positive.");
            }
            games.pixscape.runtime.component.spatial.SpatialFootprintComponent value = footprint(true);
            value.localOffsetXPx = offsetX;
            value.localOffsetYPx = offsetY;
            value.radiusPx = radius;
            footprintChanged();
            return this;
        }

        private SpatialRepresentationComponent comp(boolean create) {
            World world = handle.world();
            if (world == null) {
                return null;
            }
            ComponentMapper<SpatialRepresentationComponent> mapper = world.getMapper(SpatialRepresentationComponent.class);
            return create
                    ? (mapper.has(handle.entityId)
                    ? mapper.get(handle.entityId) : mapper.create(handle.entityId))
                    : mapper.getSafe(handle.entityId, null);
        }
    }

    static final class SpriteFacadeImpl implements SpriteFacade {
        private final PixscapeEngine engine;
        private final EntityHandle handle;

        SpriteFacadeImpl(PixscapeEngine engine, EntityHandle handle) {
            this.engine = engine;
            this.handle = handle;
        }

        @Override
        public boolean exists() {
            return spriteCapabilityWorld(handle) != null;
        }

        @Override
        public int assetId() {
            AssetRefComponent c = src(false);
            return c != null ? c.assetId : -1;
        }

        @Override
        public SpriteFacade setAssetId(int assetId) {
            AssetRefComponent src = src(false);
            return src != null ? assignAsset(assetId, src.atlasTag) : this;
        }

        @Override
        public SpriteFacade setAsset(int assetId, String atlasTag) {
            String normalizedTag = isBlank(atlasTag) ? "main" : atlasTag;
            return assignAsset(assetId, normalizedTag);
        }

        @Override
        public SpriteFacade setVisible(boolean visible) {
            VisibilityComponent c = vis(true);
            if (c != null) c.visible = visible;
            return this;
        }

        @Override
        public SpriteFacade setTint(float r, float g, float b, float a) {
            TintComponent c = tint(true);
            if (c == null) return this;
            requireFinite("Sprite tint red", r);
            requireFinite("Sprite tint green", g);
            requireFinite("Sprite tint blue", b);
            requireFinite("Sprite tint alpha", a);
            c.rgba = Color.rgba8888(clamp01(r), clamp01(g), clamp01(b), clamp01(a));
            markColor();
            return this;
        }

        @Override
        public SpriteFacade setAlpha(float alpha) {
            TintComponent c = tint(true);
            if (c == null) return this;
            requireFinite("Sprite alpha", alpha);
            int nextA = (int) (clamp01(alpha) * 255f + 0.5f);
            int currentA = c.rgba & 0xFF;
            if (currentA != nextA) {
                c.rgba = (c.rgba & 0xFFFFFF00) | (nextA & 0xFF);
                markColor();
            }
            return this;
        }

        @Override
        public SpriteFacade setSize(float width, float height) {
            DimensionsComponent d = dim(true);
            if (d == null) return this;
            requireFinite("Sprite size", width, height);
            if (d.width != width || d.height != height) {
                d.width = width;
                d.height = height;
                markGeometry(GeometryDirty.SIZE);
            }
            return this;
        }

        @Override
        public float altitude() {
            World world = spriteCapabilityWorld(handle);
            if (world == null) {
                return 0f;
            }
            int e = handle.entityId;
            SurfaceLightingComponent surface = world.getMapper(SurfaceLightingComponent.class).getSafe(e, null);
            return surface != null && SpriteSurfaceSupport.usesSpriteAltitude(world, e, surface) ? surface.altitude : 0f;
        }

        @Override
        public SpriteFacade setAltitude(float altitude) {
            World world = spriteCapabilityWorld(handle);
            if (world == null) {
                return this;
            }
            requireFinite("Sprite altitude", altitude);
            int e = handle.entityId;
            ComponentMapper<SurfaceLightingComponent> surfaces = world.getMapper(SurfaceLightingComponent.class);
            SurfaceLightingComponent surface = surfaces.getSafe(e, null);
            if (!SpriteSurfaceSupport.usesSpriteAltitude(world, e, surface)) {
                throw new IllegalStateException("Entity " + e + " requires a classic non-Spatial sprite for sprite altitude.");
            }
            if ((surface == null ? 0f : surface.altitude) != altitude) {
                surfaces.create(e).altitude = altitude;
                markGeometry(GeometryDirty.POSITION);
            }
            return this;
        }

        @Override
        public boolean flipX() {
            VisualFlipComponent flip = comp(VisualFlipComponent.class, false);
            return flip != null && flip.flipX;
        }

        @Override
        public boolean flipY() {
            VisualFlipComponent flip = comp(VisualFlipComponent.class, false);
            return flip != null && flip.flipY;
        }

        @Override
        public SpriteFacade setFlip(boolean x, boolean y) {
            VisualFlipComponent flip = comp(VisualFlipComponent.class, x || y);
            if (flip != null && (flip.flipX != x || flip.flipY != y)) {
                flip.flipX = x;
                flip.flipY = y;
                markMaterial();
            }
            return this;
        }

        @Override
        public boolean repeatsX() {
            RenderRepeatComponent repeat = comp(RenderRepeatComponent.class, false);
            return repeat != null && repeat.repeatX;
        }

        @Override
        public boolean repeatsY() {
            RenderRepeatComponent repeat = comp(RenderRepeatComponent.class, false);
            return repeat != null && repeat.repeatY;
        }

        @Override
        public SpriteFacade setRepeat(boolean repeatX, boolean repeatY) {
            World world = spriteCapabilityWorld(handle);
            if (world == null) return this;
            if (repeatX || repeatY) {
                QuadDeformComponent quad = world.getMapper(QuadDeformComponent.class)
                        .getSafe(handle.entityId, null);
                if (hasQuadDeformation(quad)) {
                    throw repeatQuadConflict();
                }
            }
            RenderRepeatComponent repeat = comp(
                    RenderRepeatComponent.class, repeatX || repeatY);
            if (repeat == null) return this;
            if (repeat.repeatX != repeatX || repeat.repeatY != repeatY) {
                repeat.repeatX = repeatX;
                repeat.repeatY = repeatY;
                markMaterial();
            }
            return this;
        }

        private SpriteFacade assignAsset(int assetId, String atlasTag) {
            World world = spriteCapabilityWorld(handle);
            if (world == null) return this;
            AssetRefComponent src = world.getMapper(AssetRefComponent.class).get(handle.entityId);
            String normalizedTag = isBlank(atlasTag) ? "main" : atlasTag;
            AtlasAssetBinding binding = requireSpriteBinding(
                    engine, assetId, normalizedTag);
            if (src.assetId == assetId && normalizedTag.equals(src.atlasTag)) return this;

            TextureRegionComponent tr = world.getMapper(TextureRegionComponent.class)
                    .has(handle.entityId)
                    ? world.getMapper(TextureRegionComponent.class).get(handle.entityId)
                    : world.getMapper(TextureRegionComponent.class).create(handle.entityId);
            RenderMaterialComponent mat = world.getMapper(RenderMaterialComponent.class)
                    .has(handle.entityId)
                    ? world.getMapper(RenderMaterialComponent.class).get(handle.entityId)
                    : world.getMapper(RenderMaterialComponent.class).create(handle.entityId);

            applySpriteBinding(binding, normalizedTag, tr, mat);
            src.assetId = assetId;
            src.atlasTag = normalizedTag;
            markMaterial();
            return this;
        }

        private static float clamp01(float v) {
            return Math.max(0f, Math.min(1f, v));
        }

        private AssetRefComponent src(boolean create) {
            return comp(AssetRefComponent.class, create);
        }

        private VisibilityComponent vis(boolean create) {
            return comp(VisibilityComponent.class, create);
        }

        private TintComponent tint(boolean create) {
            return comp(TintComponent.class, create);
        }

        private DimensionsComponent dim(boolean create) {
            return comp(DimensionsComponent.class, create);
        }

        private <T extends Component> T comp(Class<T> type, boolean create) {
            World world = spriteCapabilityWorld(handle);
            if (world == null) return null;
            ComponentMapper<T> mapper = world.getMapper(type);
            if (create) {
                return mapper.has(handle.entityId)
                        ? mapper.get(handle.entityId) : mapper.create(handle.entityId);
            }
            return mapper.getSafe(handle.entityId, null);
        }

        private void markGeometry(int sub) {
            DirtyTrackerSystem d = dirty();
            if (d != null) d.geometry(handle.entityId, sub);
        }

        private void markMaterial() {
            DirtyTrackerSystem d = dirty();
            if (d != null) d.material(handle.entityId);
        }

        private void markColor() {
            DirtyTrackerSystem d = dirty();
            if (d != null) d.color(handle.entityId);
        }

        private DirtyTrackerSystem dirty() {
            World w = spriteCapabilityWorld(handle);
            return w != null ? w.getSystem(DirtyTrackerSystem.class) : null;
        }
    }

    static final class QuadDeformFacadeImpl implements QuadDeformFacade {
        private final EntityHandle handle;

        QuadDeformFacadeImpl(EntityHandle handle) {
            this.handle = handle;
        }

        @Override
        public boolean exists() {
            return quadDeformCapabilityWorld(handle) != null;
        }

        @Override
        public boolean isDeformed() {
            return hasQuadDeformation(component());
        }

        @Override
        public float bottomLeftX() {
            QuadDeformComponent quad = component();
            return quad != null ? quad.blX : 0f;
        }

        @Override
        public float bottomLeftY() {
            QuadDeformComponent quad = component();
            return quad != null ? quad.blY : 0f;
        }

        @Override
        public float bottomRightX() {
            QuadDeformComponent quad = component();
            return quad != null ? quad.brX : 0f;
        }

        @Override
        public float bottomRightY() {
            QuadDeformComponent quad = component();
            return quad != null ? quad.brY : 0f;
        }

        @Override
        public float topRightX() {
            QuadDeformComponent quad = component();
            return quad != null ? quad.trX : 0f;
        }

        @Override
        public float topRightY() {
            QuadDeformComponent quad = component();
            return quad != null ? quad.trY : 0f;
        }

        @Override
        public float topLeftX() {
            QuadDeformComponent quad = component();
            return quad != null ? quad.tlX : 0f;
        }

        @Override
        public float topLeftY() {
            QuadDeformComponent quad = component();
            return quad != null ? quad.tlY : 0f;
        }

        @Override
        public QuadDeformFacade setBottomLeft(float x, float y) {
            World world = quadDeformCapabilityWorld(handle);
            if (world == null) return this;
            requireFinite("Quad deformation bottom-left", x, y);
            QuadDeformComponent quad = component(world);
            return apply(world, x, y,
                    quad != null ? quad.brX : 0f, quad != null ? quad.brY : 0f,
                    quad != null ? quad.trX : 0f, quad != null ? quad.trY : 0f,
                    quad != null ? quad.tlX : 0f, quad != null ? quad.tlY : 0f);
        }

        @Override
        public QuadDeformFacade setBottomRight(float x, float y) {
            World world = quadDeformCapabilityWorld(handle);
            if (world == null) return this;
            requireFinite("Quad deformation bottom-right", x, y);
            QuadDeformComponent quad = component(world);
            return apply(world,
                    quad != null ? quad.blX : 0f, quad != null ? quad.blY : 0f,
                    x, y,
                    quad != null ? quad.trX : 0f, quad != null ? quad.trY : 0f,
                    quad != null ? quad.tlX : 0f, quad != null ? quad.tlY : 0f);
        }

        @Override
        public QuadDeformFacade setTopRight(float x, float y) {
            World world = quadDeformCapabilityWorld(handle);
            if (world == null) return this;
            requireFinite("Quad deformation top-right", x, y);
            QuadDeformComponent quad = component(world);
            return apply(world,
                    quad != null ? quad.blX : 0f, quad != null ? quad.blY : 0f,
                    quad != null ? quad.brX : 0f, quad != null ? quad.brY : 0f,
                    x, y,
                    quad != null ? quad.tlX : 0f, quad != null ? quad.tlY : 0f);
        }

        @Override
        public QuadDeformFacade setTopLeft(float x, float y) {
            World world = quadDeformCapabilityWorld(handle);
            if (world == null) return this;
            requireFinite("Quad deformation top-left", x, y);
            QuadDeformComponent quad = component(world);
            return apply(world,
                    quad != null ? quad.blX : 0f, quad != null ? quad.blY : 0f,
                    quad != null ? quad.brX : 0f, quad != null ? quad.brY : 0f,
                    quad != null ? quad.trX : 0f, quad != null ? quad.trY : 0f,
                    x, y);
        }

        @Override
        public QuadDeformFacade set(
                float blX, float blY,
                float brX, float brY,
                float trX, float trY,
                float tlX, float tlY) {
            World world = quadDeformCapabilityWorld(handle);
            if (world == null) return this;
            requireFinite("Quad deformation BL", blX, blY);
            requireFinite("Quad deformation BR", brX, brY);
            requireFinite("Quad deformation TR", trX, trY);
            requireFinite("Quad deformation TL", tlX, tlY);
            return apply(world, blX, blY, brX, brY, trX, trY, tlX, tlY);
        }

        @Override
        public QuadDeformFacade reset() {
            World world = quadDeformCapabilityWorld(handle);
            if (world == null) return this;
            ComponentMapper<QuadDeformComponent> mapper =
                    world.getMapper(QuadDeformComponent.class);
            QuadDeformComponent quad = mapper.getSafe(handle.entityId, null);
            if (quad == null) return this;
            boolean changed = hasQuadDeformation(quad);
            mapper.remove(handle.entityId);
            if (changed) markQuadDirty(world);
            return this;
        }

        private QuadDeformFacade apply(
                World world,
                float blX, float blY,
                float brX, float brY,
                float trX, float trY,
                float tlX, float tlY) {
            ComponentMapper<QuadDeformComponent> mapper =
                    world.getMapper(QuadDeformComponent.class);
            QuadDeformComponent quad = mapper.getSafe(handle.entityId, null);
            boolean allZero = blX == 0f && blY == 0f
                    && brX == 0f && brY == 0f
                    && trX == 0f && trY == 0f
                    && tlX == 0f && tlY == 0f;
            boolean changed = quad == null
                    ? !allZero
                    : quad.blX != blX || quad.blY != blY
                    || quad.brX != brX || quad.brY != brY
                    || quad.trX != trX || quad.trY != trY
                    || quad.tlX != tlX || quad.tlY != tlY;

            if (!changed) {
                if (allZero && quad != null) mapper.remove(handle.entityId);
                return this;
            }
            if (allZero) {
                mapper.remove(handle.entityId);
                markQuadDirty(world);
                return this;
            }
            if (isRepeatActive(world)) {
                throw repeatQuadConflict();
            }
            if (quad == null) quad = mapper.create(handle.entityId);
            quad.blX = blX;
            quad.blY = blY;
            quad.brX = brX;
            quad.brY = brY;
            quad.trX = trX;
            quad.trY = trY;
            quad.tlX = tlX;
            quad.tlY = tlY;
            markQuadDirty(world);
            return this;
        }

        private QuadDeformComponent component() {
            World world = quadDeformCapabilityWorld(handle);
            return world != null ? component(world) : null;
        }

        private QuadDeformComponent component(World world) {
            return world.getMapper(QuadDeformComponent.class)
                    .getSafe(handle.entityId, null);
        }

        private boolean isRepeatActive(World world) {
            RenderRepeatComponent repeat = world.getMapper(RenderRepeatComponent.class)
                    .getSafe(handle.entityId, null);
            return repeat != null && (repeat.repeatX || repeat.repeatY);
        }

        private void markQuadDirty(World world) {
            DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
            if (dirty != null) dirty.geometry(handle.entityId, GeometryDirty.QUAD);
        }
    }

    static final class AuthoredGeometryFacadeImpl implements AuthoredGeometryFacade {
        private final EntityHandle handle;

        AuthoredGeometryFacadeImpl(EntityHandle handle) {
            this.handle = handle;
        }

        @Override
        public boolean exists() {
            return kind() != AuthoredGeometryKind.NONE;
        }

        @Override
        public AuthoredGeometryKind kind() {
            World world = handle.world();
            if (world == null) return AuthoredGeometryKind.NONE;
            int entityId = handle.entityId;
            if (world.getMapper(PolygonComponent.class).has(entityId)) {
                return AuthoredGeometryKind.POLYGON;
            }
            if (world.getMapper(PolylineComponent.class).has(entityId)) {
                return AuthoredGeometryKind.POLYLINE;
            }
            if (world.getMapper(DimensionsComponent.class).has(entityId)) {
                return AuthoredGeometryKind.RECTANGLE;
            }
            return AuthoredGeometryKind.NONE;
        }

        @Override
        public float width() {
            DimensionsComponent dimensions = dimensions();
            return dimensions != null ? dimensions.width : 0f;
        }

        @Override
        public float height() {
            DimensionsComponent dimensions = dimensions();
            return dimensions != null ? dimensions.height : 0f;
        }

        @Override
        public int vertexCount() {
            AuthoredGeometryKind kind = kind();
            if (kind == AuthoredGeometryKind.RECTANGLE) return 4;
            float[] vertices = vertices(kind);
            return vertices != null ? vertices.length / 2 : 0;
        }

        @Override
        public float localX(int vertexIndex) {
            return localCoordinate(vertexIndex, 0);
        }

        @Override
        public float localY(int vertexIndex) {
            return localCoordinate(vertexIndex, 1);
        }

        @Override
        public boolean closed() {
            AuthoredGeometryKind kind = kind();
            return kind == AuthoredGeometryKind.RECTANGLE
                    || kind == AuthoredGeometryKind.POLYGON;
        }

        private float localCoordinate(int vertexIndex, int axis) {
            AuthoredGeometryKind kind = kind();
            int count = vertexCount();
            if (vertexIndex < 0 || vertexIndex >= count) {
                throw new IndexOutOfBoundsException(
                        "Authored geometry vertex index " + vertexIndex
                                + " is outside [0, " + count + ").");
            }
            if (kind == AuthoredGeometryKind.RECTANGLE) {
                DimensionsComponent dimensions = dimensions();
                float width = dimensions != null ? dimensions.width : 0f;
                float height = dimensions != null ? dimensions.height : 0f;
                if (axis == 0) {
                    return vertexIndex == 1 || vertexIndex == 2 ? width : 0f;
                }
                return vertexIndex >= 2 ? height : 0f;
            }
            return vertices(kind)[vertexIndex * 2 + axis];
        }

        private DimensionsComponent dimensions() {
            World world = handle.world();
            return world != null
                    ? world.getMapper(DimensionsComponent.class)
                    .getSafe(handle.entityId, null)
                    : null;
        }

        private float[] vertices(AuthoredGeometryKind kind) {
            World world = handle.world();
            if (world == null) return null;
            if (kind == AuthoredGeometryKind.POLYGON) {
                PolygonComponent polygon = world.getMapper(PolygonComponent.class)
                        .getSafe(handle.entityId, null);
                return polygon != null ? polygon.vertices : null;
            }
            if (kind == AuthoredGeometryKind.POLYLINE) {
                PolylineComponent polyline = world.getMapper(PolylineComponent.class)
                        .getSafe(handle.entityId, null);
                return polyline != null ? polyline.vertices : null;
            }
            return null;
        }
    }

    private static IllegalStateException repeatQuadConflict() {
        return new IllegalStateException(
                "Quad deformation and sprite Repeat cannot be active together.");
    }

    static final class AnimationFacadeImpl implements AnimationFacade {
        private final PixscapeEngine engine;
        private final EntityHandle handle;

        // A frame is a texture-free publication witness. The facade already owns the entity handle.
        private AtlasRegionMetadata validatedFrame;
        private int validatedAssetId;

        AnimationFacadeImpl(PixscapeEngine engine, EntityHandle handle) {
            this.engine = engine;
            this.handle = handle;
        }

        @Override
        public boolean exists() {
            return anim() != null;
        }

        @Override
        public String clip() {
            AnimationComponent a = anim();
            return a != null && a.currentClip != null ? a.currentClip : "";
        }

        @Override
        public boolean hasClip(String clipName) {
            if (anim() == null) return false;
            AnimationDef def = activeDef();
            return def != null && def.clip(clipName) != null;
        }

        @Override
        public boolean hasAnimation(int animationAssetId, String clipName) {
            return canPlay(engine.getAnimationRegistry().getByAssetId(animationAssetId), clipName);
        }

        @Override
        public boolean hasAnimation(String animationName, String clipName) {
            return canPlay(engine.getAnimationRegistry().getByName(animationName), clipName);
        }

        @Override
        public AnimationFacade addAnimation(int animationAssetId) {
            World world = animationCapabilityWorld(handle);
            return world == null ? this : addAnimation(world, requireDefinition(animationAssetId));
        }

        @Override
        public AnimationFacade addAnimation(String animationName) {
            World world = animationCapabilityWorld(handle);
            return world == null ? this : addAnimation(world, requireDefinition(animationName));
        }

        private AnimationFacade addAnimation(World world, AnimationDef def) {
            int id = def.assetId();
            AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(handle.entityId);
            requireSpriteBinding(engine, id, asset.atlasTag);
            AnimationComponent animation = world.getMapper(AnimationComponent.class).get(handle.entityId);
            if (!animation.animationAssetIds.contains(id)) {
                animation.animationAssetIds.add(id);
            }
            return this;
        }

        private boolean canPlay(AnimationDef def, String requestedClip) {
            World world = animationCapabilityWorld(handle);
            if (world == null || def == null) {
                return false;
            }
            AnimationComponent animation = world.getMapper(AnimationComponent.class).get(handle.entityId);
            if (!animation.animationAssetIds.contains(def.assetId())) {
                return false;
            }
            String clipName = requestedClip != null ? requestedClip : def.currentClip();
            if (def.clip(clipName) == null) {
                return false;
            }
            AssetRefComponent assetRef = world.getMapper(AssetRefComponent.class).get(handle.entityId);
            return findSpriteBinding(engine, def.assetId(), assetRef.atlasTag) != null;
        }

        @Override
        public int frame() {
            AnimationComponent a = anim();
            return a != null ? a.frame : -1;
        }

        @Override
        public float stateTime() {
            AnimationComponent a = anim();
            return a != null ? (float) a.stateTime : 0f;
        }

        @Override
        public AnimationFacade play() {
            AnimationComponent a = anim();
            if (a != null) a.playing = true;
            return this;
        }

        @Override
        public AnimationFacade pause() {
            AnimationComponent a = anim();
            if (a != null) a.playing = false;
            return this;
        }

        @Override
        public AnimationFacade stop() {
            AnimationComponent a = anim();
            if (a != null) {
                a.playing = false;
                a.stateTime = 0f;
                a.manualFrame = -1;
                a.frame = -1;
                markMaterial();
            }
            return this;
        }

        @Override
        public AnimationFacade restart() {
            AnimationComponent a = anim();
            if (a != null) {
                a.stateTime = 0f;
                a.manualFrame = -1;
                a.frame = -1;
                a.playing = true;
                markMaterial();
            }
            return this;
        }

        @Override
        public AnimationFacade setAnimation(int assetId) {
            if (anim() == null) return this;
            return applyAnimation(requireDefinition(assetId), null, false);
        }

        @Override
        public AnimationFacade setAnimation(String animationName) {
            if (anim() == null) return this;
            return applyAnimation(requireDefinition(animationName), null, false);
        }

        @Override
        public AnimationFacade play(String clipName) {
            AnimationComponent a = anim();
            if (a == null) return this;
            requireClip(activeDef(), clipName);
            selectClip(a, clipName);
            a.playing = true;
            return this;
        }

        @Override
        public AnimationFacade play(int animationAssetId, String clipName) {
            if (anim() == null) return this;
            return applyAnimation(requireDefinition(animationAssetId), clipName, true);
        }

        @Override
        public AnimationFacade play(String animationName, String clipName) {
            if (anim() == null) return this;
            return applyAnimation(requireDefinition(animationName), clipName, true);
        }

        @Override
        public AnimationFacade setClip(String clipName) {
            AnimationComponent a = anim();
            if (a == null) return this;
            requireClip(activeDef(), clipName);
            selectClip(a, clipName);
            return this;
        }

        @Override
        public AnimationFacade setLoop(boolean loop) {
            AnimationComponent a = anim();
            if (a != null) a.loop = loop;
            return this;
        }

        @Override
        public AnimationFacade setFps(float fps) {
            AnimationComponent a = anim();
            if (a == null) return this;
            if (fps < 0f || Float.isNaN(fps) || Float.isInfinite(fps)) {
                throw new IllegalArgumentException(
                        "Animation fps must be finite and >= 0, got " + fps + ".");
            }
            if (a.fps == 0f && fps > 0f && a.manualFrame >= 0 && a.stateTime == 0d) {
                int local = Math.abs(a.manualFrame - requireClip(activeDef(), a.currentClip).start());
                a.stateTime = frameStart(local, fps);
            }
            a.fps = fps;
            return this;
        }

        @Override
        public AnimationFacade setStateTime(float stateTime) {
            AnimationComponent a = anim();
            if (a != null) {
                requireFinite("Animation state time", stateTime);
                a.stateTime = Math.max(0f, stateTime);
                a.manualFrame = -1;
                a.frame = -1;
                markMaterial();
            }
            return this;
        }

        @Override
        public boolean isPlaying() {
            AnimationComponent a = anim();
            return a != null && a.playing;
        }

        @Override
        public boolean isLooping() {
            AnimationComponent a = anim();
            return a != null && a.loop;
        }

        @Override
        public float fps() {
            AnimationComponent a = anim();
            return a != null ? a.fps : 0f;
        }

        @Override
        public boolean isFinished() {
            AnimationComponent a = anim();
            if (a == null || a.loop || a.fps <= 0f) return false;
            AnimationDef def = activeDef();
            AnimationClipDef clip = def != null ? def.clip(a.currentClip) : null;
            if (clip == null) return false;
            return a.stateTime >= clip.frameCount() / a.fps;
        }

        private AnimationComponent anim() {
            World world = animationCapabilityWorld(handle);
            if (world == null) return null;
            return world.getMapper(AnimationComponent.class).get(handle.entityId);
        }

        private AnimationDef activeDef() {
            World world = animationCapabilityWorld(handle);
            if (world == null) return null;
            AssetRefComponent assetRef = world.getMapper(AssetRefComponent.class).get(handle.entityId);
            return engine.getAnimationRegistry().getByAssetId(assetRef.assetId);
        }

        private AnimationDef requireDefinition(int assetId) {
            AnimationDef def = engine.getAnimationRegistry().getByAssetId(assetId);
            if (def == null) {
                throw new IllegalArgumentException(
                        "Unknown Animation asset id: " + assetId + ".");
            }
            return def;
        }

        private AnimationDef requireDefinition(String animationName) {
            AnimationDef def = engine.getAnimationRegistry().getByName(animationName);
            if (def == null) {
                throw new IllegalArgumentException(
                        "Unknown or blank Animation asset name: '" + animationName + "'.");
            }
            return def;
        }

        private AnimationFacade applyAnimation(
                AnimationDef def, String requestedClip, boolean startPlaying) {
            World world = animationCapabilityWorld(handle);
            if (world == null) return this;

            AnimationComponent animation = world.getMapper(AnimationComponent.class).get(handle.entityId);
            AssetRefComponent asset = world.getMapper(AssetRefComponent.class).get(handle.entityId);
            AnimationClipDef clip = requireSelection(animation, asset, def, requestedClip);
            asset.assetId = def.assetId();
            animation.fps = def.fps();
            selectClip(animation, clip.name());
            if (startPlaying) {
                animation.playing = true;
            }
            return this;
        }

        private AnimationClipDef requireSelection(AnimationComponent animation, AssetRefComponent asset,
                                                  AnimationDef def, String requestedClip) {
            if (!animation.animationAssetIds.contains(def.assetId())) {
                throw new IllegalArgumentException(
                        "Animation entity " + handle.entityId + " does not own Animation asset #"
                                + def.assetId() + " ('" + def.name() + "').");
            }

            String clipName = requestedClip != null ? requestedClip : def.currentClip();
            AnimationClipDef clip = requireClip(def, clipName);
            int assetId = def.assetId();
            AtlasRuntimeService atlas = engine.getAtlasRuntimeService();
            // Unloading can retire a publication without advancing its revision.
            if (atlas == null || atlas.publicationReadStamp() == 0) {
                validatedFrame = null;
                requireSpriteBinding(engine, assetId, asset.atlasTag);
            } else if (validatedAssetId != assetId || validatedFrame == null
                    || !atlas.isCurrent(asset.atlasTag, validatedFrame)) {
                validatedFrame = requireSpriteBinding(engine, assetId, asset.atlasTag).metadata();
                validatedAssetId = assetId;
            }
            return clip;
        }

        private static AnimationClipDef requireClip(AnimationDef def, String clipName) {
            AnimationClipDef clip = def == null ? null : def.clip(clipName);
            if (clip == null) {
                throw new IllegalArgumentException("Unknown or blank animation clip: '" + clipName + "'.");
            }
            return clip;
        }

        private static double frameStart(int frame, float fps) {
            // Use the automatic clock's rounded interval. Zero FPS has no time axis.
            return frame == 0 || fps == 0f ? 0d : frame * (double) (1f / fps);
        }

        @Override
        public AnimationFacade setLocalFrame(int frame) {
            AnimationComponent a = anim();
            if (a == null) {
                return this;
            }
            AnimationClipDef clip = requireClip(activeDef(), a.currentClip);
            if (frame < 0 || frame >= clip.frameCount()) {
                throw new IllegalArgumentException("Local frame " + frame + " outside clip '" + a.currentClip + "'.");
            }
            a.stateTime = frameStart(frame, a.fps);
            a.manualFrame = AnimationGeometry.globalFrame(clip.start(), clip.end(), frame);
            return this;
        }

        @Override
        public AnimationFacade sampleClip(int assetId, String clipName, float elapsed, Playback playback) {
            AnimationComponent a = anim();
            if (a == null) {
                return this;
            }
            requireFinite("Clip time", elapsed);
            if (playback == null) {
                throw new IllegalArgumentException("Expected a clip playback mode.");
            }
            AnimationDef def = requireDefinition(assetId);
            AssetRefComponent asset = handle.world().getMapper(AssetRefComponent.class).get(handle.entityId);
            AnimationClipDef clip = requireSelection(a, asset, def, clipName);
            boolean loop = playback == Playback.LOOP;
            float time = Math.max(0f, elapsed);
            if (!loop) {
                time = Math.min(time, clip.duration());
            }
            int frame = AnimationGeometry.sample(clip, def.fps(), time, loop);
            if (asset.assetId != assetId || !clip.name().equals(a.currentClip)) {
                asset.assetId = assetId;
                a.currentClip = clip.name();
                a.frame = -1;
                markMaterial();
            } else if (a.manualFrame == frame && a.stateTime == time && !a.playing
                    && a.loop == loop && a.fps == def.fps()) {
                return this;
            }
            a.fps = def.fps();
            a.loop = loop;
            a.playing = false;
            a.stateTime = time;
            a.manualFrame = frame;
            return this;
        }

        private void selectClip(AnimationComponent animation, String clipName) {
            animation.currentClip = clipName;
            animation.manualFrame = -1;
            animation.frame = -1;
            animation.stateTime = 0f;
            markMaterial();
        }

        private void markMaterial() {
            World world = animationCapabilityWorld(handle);
            DirtyTrackerSystem d = world != null ? world.getSystem(DirtyTrackerSystem.class) : null;
            if (d != null) d.material(handle.entityId);
        }
    }

    static final class ParticleFacadeImpl implements ParticleFacade {
        private final EntityHandle handle;

        ParticleFacadeImpl(EntityHandle handle) {
            this.handle = handle;
        }

        @Override
        public boolean exists() {
            return emitter(false) != null;
        }

        @Override
        public ParticleEffect prepareEffect() {
            World world = handle.world();
            if (world == null) {
                return null;
            }
            RenderParticleSyncSystem particles = world.getSystem(RenderParticleSyncSystem.class);
            if (particles == null) {
                throw new IllegalStateException("Required Runtime particle system is missing.");
            }
            return particles.prepareEffect(handle.entityId);
        }

        @Override
        public ParticleFacade setEffect(String effectPath, String atlasTag) {
            World world = handle.world();
            if (world == null) return this;
            if (isBlank(effectPath)) {
                throw new IllegalArgumentException("Particle effect path must not be blank.");
            }
            if (isBlank(atlasTag)) {
                throw new IllegalArgumentException("Particle atlas tag must not be blank.");
            }
            String normalizedEffectPath = ParticleEffectPath.normalize(effectPath);
            requirePreparedParticle(world, normalizedEffectPath, atlasTag);
            ParticleEmitterComponent c = emitter(true);
            if (c != null) {
                c.effectPath = normalizedEffectPath;
                c.atlasTag = atlasTag;
            }
            return this;
        }

        @Override
        public ParticleFacade setLooping(boolean looping) {
            ParticleEmitterComponent c = emitter(true);
            if (c != null) c.looping = looping;
            return this;
        }

        @Override
        public ParticleFacade setAutoStart(boolean autoStart) {
            ParticleEmitterComponent c = emitter(true);
            if (c != null) c.autoStart = autoStart;
            return this;
        }

        @Override
        public ParticleFacade setIgnoreAmbientLighting(boolean ignore) {
            ParticleEmitterComponent c = emitter(true);
            if (c != null) c.ignoreAmbientLighting = ignore;
            return this;
        }

        @Override
        public boolean isIgnoringAmbientLighting() {
            ParticleEmitterComponent c = emitter(false);
            return c != null && c.ignoreAmbientLighting;
        }

        @Override
        public ParticleFacade play() {
            ParticleEmitterComponent c = emitter(true);
            if (c != null) {
                c.playRequested = true;
                c.paused = false;
            }
            return this;
        }

        @Override
        public ParticleFacade pause() {
            ParticleEmitterComponent c = emitter(false);
            if (c != null) c.paused = true;
            return this;
        }

        @Override
        public ParticleFacade resume() {
            ParticleEmitterComponent c = emitter(false);
            if (c != null) c.paused = false;
            return this;
        }

        @Override
        public ParticleFacade restart() {
            ParticleEmitterComponent c = emitter(true);
            if (c != null) {
                c.restartRequested = true;
                c.paused = false;
            }
            return this;
        }

        @Override
        public ParticleFacade stop() {
            ParticleEmitterComponent c = emitter(false);
            if (c != null) {
                c.paused = true;
                c.playRequested = false;
                c.restartRequested = false;
            }
            return this;
        }

        @Override
        public ParticleFacade complete() {
            requestCompletion(emitter(false));
            return this;
        }

        private static void requestCompletion(ParticleEmitterComponent c) {
            if (c != null) {
                c.looping = false;
                c.autoRemoveWhenComplete = true;
                c.paused = false;
                c.playRequested = false;
                c.restartRequested = false;
                c.completionRequested = true;
            }
        }

        @Override
        public boolean isPaused() {
            ParticleEmitterComponent c = emitter(false);
            return c != null && c.paused;
        }

        @Override
        public boolean isLooping() {
            ParticleEmitterComponent c = emitter(false);
            return c != null && c.looping;
        }

        private ParticleEmitterComponent emitter(boolean create) {
            World world = handle.world();
            if (world == null) return null;
            if (create) {
                ComponentMapper<TransformComponent> transforms = world.getMapper(TransformComponent.class);
                if (!transforms.has(handle.entityId)) transforms.create(handle.entityId);
            }
            ComponentMapper<ParticleEmitterComponent> mapper = world.getMapper(ParticleEmitterComponent.class);
            return create
                    ? (mapper.has(handle.entityId)
                    ? mapper.get(handle.entityId) : mapper.create(handle.entityId))
                    : mapper.getSafe(handle.entityId, null);
        }
    }

    static final class ShaderFacadeImpl implements ShaderFacade {
        private final EntityHandle handle;

        ShaderFacadeImpl(EntityHandle handle) {
            this.handle = handle;
        }

        @Override
        public boolean exists() {
            return renderCapabilityWorld() != null;
        }

        @Override
        public String shader() {
            RenderMaterialComponent m = mat();
            if (m == null) return null;
            return ShaderRegistry.getName(m.shaderIdx);
        }

        @Override
        public ShaderFacade use(String shaderName) {
            RenderMaterialComponent m = mat();
            if (m == null) return this;
            if (isBlank(shaderName)) {
                throw new IllegalArgumentException("Shader name must not be blank.");
            }
            int shaderIdx = ShaderRegistry.indexOf(shaderName);
            if (shaderIdx < 0) throw new IllegalArgumentException("Unknown shader: " + shaderName);
            if (m.shaderIdx != shaderIdx) {
                m.shaderIdx = shaderIdx;
                markMaterial();
            }
            return this;
        }

        @Override
        public ShaderFacade clear() {
            RenderMaterialComponent m = mat();
            if (m != null && m.shaderIdx != 0) {
                m.shaderIdx = 0;
                markMaterial();
            }
            return clearFloats();
        }

        @Override
        public ShaderFacade setFloat(String uniform, float value) {
            if (renderCapabilityWorld() == null) return this;
            requireUniformName(uniform);

            ShaderParamsComponent params = params(true);
            if (params != null) {
                for (int i = 0; i < params.floats.size; i++) {
                    ShaderFloatParam param = params.floats.get(i);
                    if (param != null && uniform.equals(param.name)) {
                        param.value = value;
                        markMaterial();
                        return this;
                    }
                }

                params.floats.add(new ShaderFloatParam(uniform, value));
                markMaterial();
            }

            return this;
        }

        @Override
        public float getFloat(String uniform, float defaultValue) {
            ShaderParamsComponent params = params(false);
            if (params == null || uniform == null || isBlank(uniform)) return defaultValue;

            for (int i = 0; i < params.floats.size; i++) {
                ShaderFloatParam param = params.floats.get(i);
                if (param != null && uniform.equals(param.name)) {
                    return param.value;
                }
            }

            return defaultValue;
        }

        @Override
        public boolean hasFloat(String uniform) {
            ShaderParamsComponent params = params(false);
            if (params == null || uniform == null || isBlank(uniform)) return false;

            for (int i = 0; i < params.floats.size; i++) {
                ShaderFloatParam param = params.floats.get(i);
                if (param != null && uniform.equals(param.name)) {
                    return true;
                }
            }

            return false;
        }

        @Override
        public ShaderFacade removeFloat(String uniform) {
            if (renderCapabilityWorld() == null) return this;
            requireUniformName(uniform);
            ShaderParamsComponent params = params(false);
            if (params == null) return this;

            for (int i = params.floats.size - 1; i >= 0; i--) {
                ShaderFloatParam param = params.floats.get(i);
                if (param != null && uniform.equals(param.name)) {
                    params.floats.removeIndex(i);
                    markMaterial();
                    break;
                }
            }

            return this;
        }

        @Override
        public ShaderFacade clearFloats() {
            ShaderParamsComponent params = params(false);
            if (params != null && params.floats.size > 0) {
                params.floats.clear();
                markMaterial();
            }
            return this;
        }

        private RenderMaterialComponent mat() {
            World world = renderCapabilityWorld();
            return world != null
                    ? world.getMapper(RenderMaterialComponent.class)
                    .get(handle.entityId) : null;
        }

        private ShaderParamsComponent params(boolean create) {
            World world = renderCapabilityWorld();
            if (world == null) return null;
            ComponentMapper<ShaderParamsComponent> mapper =
                    world.getMapper(ShaderParamsComponent.class);
            return create
                    ? (mapper.has(handle.entityId)
                    ? mapper.get(handle.entityId) : mapper.create(handle.entityId))
                    : mapper.getSafe(handle.entityId, null);
        }

        private World renderCapabilityWorld() {
            World world = handle.world();
            if (world == null) return null;
            return world.getMapper(RenderMaterialComponent.class).has(handle.entityId)
                    ? world : null;
        }

        private static void requireUniformName(String uniform) {
            if (isBlank(uniform)) {
                throw new IllegalArgumentException("Shader uniform name must not be blank.");
            }
        }

        private void markMaterial() {
            World world = renderCapabilityWorld();
            DirtyTrackerSystem d = world != null ? world.getSystem(DirtyTrackerSystem.class) : null;
            if (d != null) d.material(handle.entityId);
        }
    }

    static final class LightFacadeImpl implements LightFacade {
        private final PixscapeEngine engine;
        private final EntityHandle handle;

        LightFacadeImpl(PixscapeEngine engine, EntityHandle handle) {
            this.engine = engine;
            this.handle = handle;
        }

        private PointLightComponent point() {
            World world = handle.world();
            return world == null ? null : world.getMapper(PointLightComponent.class).getSafe(handle.entityId, null);
        }

        private ConeLightComponent cone() {
            World world = handle.world();
            return world == null ? null : world.getMapper(ConeLightComponent.class).getSafe(handle.entityId, null);
        }

        private ConeLightComponent requireCone() {
            ConeLightComponent c = cone();
            if (c == null && hasPoint())
                throw new IllegalStateException("Light " + handle.entityId + " is not a cone.");
            return c;
        }

        @Override
        public boolean hasPoint() {
            return point() != null;
        }

        @Override
        public boolean hasCone() {
            return cone() != null;
        }

        @Override
        public boolean enabled() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.enabled : c != null && c.enabled;
        }

        @Override
        public LightFacade setEnabled(boolean value) {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            if (p == null && c == null || (p != null ? p.enabled : c.enabled) == value) return this;
            World world = handle.world();
            if (value) {
                VisibilityComponent visibility = world.getMapper(VisibilityComponent.class).getSafe(handle.entityId, null);
                if ((engine.isLightingEnabled() && engine.prefersForwardLighting()) && (visibility == null || visibility.visible)
                        && games.pixscape.runtime.render.lighting.ActiveLights.count(world) != 0) {
                    throw new IllegalArgumentException("Forward rendering supports at most one active light; cannot enable entity " + handle.entityId + ".");
                }
                requirePreparedShadows(world, shadowQuality(), shadowResolution());
            }
            if (p != null) p.enabled = value;
            if (c != null) c.enabled = value;
            // The render record owns its enabled gate. Material dirtiness refreshes it without geometry.
            DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
            if (dirty != null) dirty.material(handle.entityId);
            return this;
        }

        private static void requirePreparedShadows(World world, int quality, int resolution) {
            RenderSubmitSystem submit = world.getSystem(RenderSubmitSystem.class);
            if (quality != 0 && (submit == null || !submit.lightingRenderer().hasPreparedShadowResolution(resolution))) {
                throw new IllegalStateException("Shadowed light activation requires a prepared shadow target of resolution " + resolution + ".");
            }
        }

        private void markColor() {
            DirtyTrackerSystem dirty = handle.world().getSystem(DirtyTrackerSystem.class);
            if (dirty != null) dirty.color(handle.entityId);
        }

        @Override
        public LightFacade setColor(float r, float g, float b) {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            if (p == null && c == null) return this;
            unit("Light red", r);
            unit("Light green", g);
            unit("Light blue", b);
            if (p != null ? p.r == r && p.g == g && p.b == b : c.r == r && c.g == g && c.b == b) return this;
            if (p != null) {
                p.r = r;
                p.g = g;
                p.b = b;
            }
            if (c != null) {
                c.r = r;
                c.g = g;
                c.b = b;
            }
            markColor();
            return this;
        }

        private static void unit(String name, float value) {
            requireFinite(name, value);
            if (value < 0f || value > 1f) throw new IllegalArgumentException(name + " must be in [0,1].");
        }

        @Override
        public float red() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.r : c != null ? c.r : 0;
        }

        @Override
        public float green() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.g : c != null ? c.g : 0;
        }

        @Override
        public float blue() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.b : c != null ? c.b : 0;
        }

        @Override
        public float intensity() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.intensity : c != null ? c.intensity : 0;
        }

        @Override
        public float radius() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.radius : c != null ? c.radius : 0;
        }

        @Override
        public float falloff() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.falloff : c != null ? c.falloff : 0;
        }

        @Override
        public float height() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.height : c != null ? c.height : 0;
        }

        @Override
        public int shadowQuality() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.shadowQuality : c != null ? c.shadowQuality : 0;
        }

        @Override
        public int shadowResolution() {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            return p != null ? p.shadowResolution : c != null ? c.shadowResolution : 0;
        }

        @Override
        public LightFacade setIntensity(float value) {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            if (p == null && c == null) return this;
            requireFinite("Light intensity", value);
            if (value < 0f) throw new IllegalArgumentException("Invalid light intensity: " + value);
            if ((p != null ? p.intensity : c.intensity) == value) return this;
            if (p != null) p.intensity = value;
            if (c != null) c.intensity = value;
            // LightingGeometrySystem and LightParameterBinding read the authored parameter directly.
            return this;
        }

        @Override
        public LightFacade setFalloff(float value) {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            if (p == null && c == null) return this;
            requireFinite("Light falloff", value);
            if (value <= 0f) throw new IllegalArgumentException("Invalid light falloff: " + value);
            if ((p != null ? p.falloff : c.falloff) == value) return this;
            if (p != null) p.falloff = value;
            if (c != null) c.falloff = value;
            // LightingGeometrySystem and LightParameterBinding read the authored parameter directly.
            return this;
        }

        @Override
        public LightFacade setHeight(float value) {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            if (p == null && c == null) return this;
            requireFinite("Light height", value);
            if ((p != null ? p.height : c.height) == value) return this;
            if (p != null) p.height = value;
            if (c != null) c.height = value;
            // LightingGeometrySystem and LightParameterBinding read the authored parameter directly.
            return this;
        }

        @Override
        public LightFacade setRadius(float value) {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            if (p == null && c == null) return this;
            requireFinite("Light radius", value);
            if (value <= 0f || value > Float.MAX_VALUE / 2f)
                throw new IllegalArgumentException("Invalid light radius: " + value);
            if ((p != null ? p.radius : c.radius) == value) return this;
            World world = handle.world();
            DimensionsComponent dimensions = world.getMapper(DimensionsComponent.class).getSafe(handle.entityId, null);
            TransformComponent transform = world.getMapper(TransformComponent.class).getSafe(handle.entityId, null);
            float diameter = value * 2f;
            float originX = 0f, originY = 0f;
            if (dimensions != null && transform != null) {
                TransformFacadeImpl.requirePhysicsMutationAllowed(handle);
                originX = transform.originX + (diameter - dimensions.width) * .5f;
                originY = transform.originY + (diameter - dimensions.height) * .5f;
                requireFinite("Light origin", originX, originY);
            }
            if (p != null) p.radius = value;
            if (c != null) c.radius = value;
            if (dimensions != null) {
                dimensions.width = diameter;
                dimensions.height = diameter;
                if (transform != null) {
                    transform.originX = originX;
                    transform.originY = originY;
                }
                DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
                if (dirty != null) dirty.geometry(handle.entityId, GeometryDirty.SIZE | GeometryDirty.ORIGIN);
            }
            return this;
        }

        @Override
        public LightFacade setShadowQuality(int value) {
            PointLightComponent p = point();
            ConeLightComponent c = cone();
            if (p == null && c == null) return this;
            if (value < 0 || value > 2) throw new IllegalArgumentException("Light shadow quality must be in [0,2].");
            if ((p != null ? p.shadowQuality : c.shadowQuality) == value) return this;
            requirePreparedShadows(handle.world(), value, shadowResolution());
            if (p != null) p.shadowQuality = value;
            if (c != null) c.shadowQuality = value;
            return this;
        }

        @Override
        public float coneAngleDeg() {
            ConeLightComponent c = cone();
            return c != null ? c.coneAngleDeg : 0f;
        }

        @Override
        public LightFacade setConeAngleDeg(float value) {
            ConeLightComponent c = requireCone();
            if (c == null) return this;
            requireFinite("Cone coneAngleDeg", value);
            if (value <= 0f || value > 360f) throw new IllegalArgumentException("Invalid cone coneAngleDeg: " + value);
            if (c.coneAngleDeg != value) c.coneAngleDeg = value;
            return this;
        }

        @Override
        public float inclinationDeg() {
            ConeLightComponent c = cone();
            return c != null ? c.inclinationDeg : 0f;
        }

        @Override
        public LightFacade setInclinationDeg(float value) {
            ConeLightComponent c = requireCone();
            if (c == null) return this;
            requireFinite("Cone inclinationDeg", value);
            if (value < -90f || value > 90f)
                throw new IllegalArgumentException("Invalid cone inclinationDeg: " + value);
            if (c.inclinationDeg != value) c.inclinationDeg = value;
            return this;
        }

        @Override
        public float softness() {
            ConeLightComponent c = cone();
            return c != null ? c.softness : 0f;
        }

        @Override
        public LightFacade setSoftness(float value) {
            ConeLightComponent c = requireCone();
            if (c == null) return this;
            requireFinite("Cone softness", value);
            if (value < 0f || value > 1f) throw new IllegalArgumentException("Invalid cone softness: " + value);
            if (c.softness != value) c.softness = value;
            return this;
        }

    }

    static final class AssetsApiImpl implements AssetsAPI {
        private final PixscapeEngine engine;

        AssetsApiImpl(PixscapeEngine engine) {
            this.engine = engine;
        }

        @Override
        public AssetRegionRef region(String name) {
            return requireByName(name).reference(0);
        }

        @Override
        public AssetRegionRef region(int assetId) {
            return region(assetId, 0);
        }

        @Override
        public AssetRegionRef region(int assetId, int frameIndex) {
            return requireById(assetId).reference(frameIndex);
        }

        @Override
        public Pixmap createPixmap(AssetRegionRef region) {
            return ((SceneDrawing) engine.api().render()).copyPixels(region);
        }

        @Override
        public boolean contains(String name) {
            try {
                return resolveByName(name) != null;
            } catch (IllegalStateException ex) {
                return false;
            }
        }

        @Override
        public boolean contains(int assetId) {
            return resolveById(assetId) != null;
        }

        AtlasAssetBinding resolveById(int assetId) {
            if (assetId <= 0) return null;
            AtlasRuntimeService atlasService = engine.getAtlasRuntimeService();
            if (atlasService == null) return null;
            return atlasService.resolveBinding(assetId, currentAtlasTag(engine));
        }

        AtlasAssetBinding resolveByName(String name) {
            AtlasRuntimeService atlasService = engine.getAtlasRuntimeService();
            return atlasService != null
                    ? atlasService.resolveBindingByName(name, currentAtlasTag(engine)) : null;
        }

        AtlasAssetBinding requireById(int assetId) {
            AtlasAssetBinding binding = resolveById(assetId);
            if (binding == null) {
                throw new IllegalArgumentException(
                        "Asset #" + assetId + " is not available in current scene atlas. Add it to Runtime Availability before export."
                );
            }
            return binding;
        }

        AtlasAssetBinding requireByName(String name) {
            AtlasAssetBinding binding = resolveByName(name);
            if (binding == null) {
                throw new IllegalArgumentException(
                        "Asset '" + name + "' is not available in current scene atlas. Add it to Runtime Availability before export."
                );
            }
            return binding;
        }
    }

    static final class SpritesApiImpl implements SpritesAPI {
        private final PixscapeEngine engine;
        private final EntitiesAPI entities;
        private final AssetsApiImpl assets;

        SpritesApiImpl(PixscapeEngine engine, EntitiesAPI entities, AssetsApiImpl assets) {
            this.engine = engine;
            this.entities = entities;
            this.assets = assets;
        }

        @Override
        public SpriteRef spawn(int assetId, float x, float y) {
            return spawn(assets.requireById(assetId), x, y);
        }

        @Override
        public SpriteRef spawn(String name, float x, float y) {
            return spawn(assets.requireByName(name), x, y);
        }

        SpriteRef spawn(AtlasAssetBinding binding, float x, float y) {
            return new SpriteRefImpl(spawnEntity(binding, x, y));
        }

        EntityRef spawnEntity(AtlasAssetBinding binding, float x, float y) {
            int entityId = createSpriteEntity(
                    engine,
                    binding,
                    currentAtlasTag(engine),
                    x,
                    y);
            return entities.ofEntityId(entityId);
        }
    }

    static final class SpriteRefImpl implements SpriteRef {
        private final EntityRef entity;

        SpriteRefImpl(EntityRef entity) {
            this.entity = entity;
        }

        @Override
        public int entityId() {
            return entity.entityId();
        }

        @Override
        public EntityRef entity() {
            return entity;
        }

        @Override
        public TransformFacade transform() {
            return entity.transform();
        }

        @Override
        public SpriteFacade sprite() {
            return entity.sprite();
        }

        @Override
        public ShaderFacade shader() {
            return entity.shader();
        }

        @Override
        public SpriteRef position(float x, float y) {
            transform().setPosition(x, y);
            return this;
        }

        @Override
        public SpriteRef scale(float scale) {
            transform().setScale(scale);
            return this;
        }

        @Override
        public SpriteRef scale(float sx, float sy) {
            transform().setScale(sx, sy);
            return this;
        }

        @Override
        public SpriteRef rotationRad(float radians) {
            transform().setRotationRad(radians);
            return this;
        }

        @Override
        public SpriteRef tint(float r, float g, float b, float a) {
            sprite().setTint(r, g, b, a);
            return this;
        }

        @Override
        public SpriteRef alpha(float alpha) {
            sprite().setAlpha(alpha);
            return this;
        }

        @Override
        public SpriteRef shader(String shaderName) {
            shader().use(shaderName);
            return this;
        }

        @Override
        public void remove() {
            entity.remove();
        }
    }

    final class AnimationsApiImpl implements AnimationsAPI {
        private final PixscapeEngine engine;
        private final EntitiesAPI entities;
        private final AssetsApiImpl assets;
        private final SpritesApiImpl sprites;

        AnimationsApiImpl(
                PixscapeEngine engine,
                EntitiesAPI entities,
                AssetsApiImpl assets,
                SpritesApiImpl sprites) {
            this.engine = engine;
            this.entities = entities;
            this.assets = assets;
            this.sprites = sprites;
        }

        @Override
        public AnimationDefinition definition(int assetId) {
            AnimationDef def = engine.getAnimationRegistry().getByAssetId(assetId);
            if (def == null) {
                throw new IllegalArgumentException(
                        "Unknown Animation asset id: " + assetId + ".");
            }
            return def;
        }

        @Override
        public AnimationDefinition definition(String name) {
            AnimationDef def = engine.getAnimationRegistry().getByName(name);
            if (def == null) {
                throw new IllegalArgumentException(
                        "Unknown or blank Animation asset name: '" + name + "'.");
            }
            return def;
        }

        @Override
        public Effect prepareEffect(String name, int layer, int order, float originX, float originY, float scale) {
            sceneLayers.requireLayerIndex(layer);
            requireFinite("Effect origin", originX, originY);
            requireFinite("Effect scale", scale);
            AnimationDef def = (AnimationDef) definition(name);
            AtlasAssetBinding binding = assets.requireById(def.assetId());
            AnimationClipDef clip = def.clip(def.currentClip());
            AtlasRegionMetadata first = binding.frameAt(Math.min(clip.start(), binding.regionCount() - 1));
            AnimationReference reference = AnimationGeometry.reference(
                    first, 0, 0, clip.anchorX(), clip.anchorY(), clip.flipX());
            ActionsAPI clock = actions();
            return new Effect() {
                private final EntityHandle slot = entityReferences.capture(-1);
                private final EntityRef actor = new EntityRefImpl(engine, ecs, sceneLayers, slot);
                private long tracking;

                @Override
                public long start(ActionDefinition attachment) {
                    stop();
                    entityReferences.bindCurrentWorld();
                    if (slot.worldGeneration != entityReferences.worldGeneration || clock != actions()) {
                        throw new IllegalStateException("Prepared animation belongs to a previous scene.");
                    }
                    int id = createSpriteEntity(engine, binding, currentAtlasTag(engine), 0, 0);
                    slot.entityId = id;
                    slot.entityGeneration = entityReferences.generation(id);
                    try {
                        configureAnimationFromDef(engine, id, def, binding, reference);
                        actor.renderOrder().set(layer, order);
                        actor.transform().setOrigin(originX, originY).setScale(scale);
                        actor.animation().pause();
                        tracking = clock.start(actor, attachment);
                        return tracking;
                    } catch (RuntimeException | Error failure) {
                        stop();
                        throw failure;
                    }
                }

                @Override
                public boolean sync() {
                    return tracking != 0 && clock.sync(tracking);
                }

                @Override
                public void time(float seconds) {
                    if (slot.exists()) {
                        actor.animation().setStateTime(seconds);
                    }
                }

                @Override
                public int entityId() {
                    return slot.exists() ? slot.entityId : -1;
                }

                @Override
                public void stop() {
                    if (slot.entityId >= 0) {
                        if (tracking != 0) {
                            clock.cancel(tracking);
                            tracking = 0;
                        }
                        if (slot.exists()) {
                            actor.remove();
                        }
                        slot.entityId = -1;
                        slot.entityGeneration = 0;
                    }
                }
            };
        }

        @Override
        public AnimationRef spawn(int assetId, float x, float y) {
            AnimationDef def = engine.getAnimationRegistry().getByAssetId(assetId);
            if (def == null) {
                throw new IllegalArgumentException(
                        "Unknown Animation asset id: " + assetId + ".");
            }
            AtlasAssetBinding binding = assets.requireById(def.assetId());
            EntityRef entity = sprites.spawnEntity(binding, x, y);
            configureAnimationFromDef(engine, entity.entityId(), def, binding);
            return new AnimationRefImpl(entity);
        }

        @Override
        public AnimationRef spawn(String name, float x, float y) {
            AnimationDef def = engine.getAnimationRegistry().getByName(name);
            if (def == null) {
                throw new IllegalArgumentException(
                        "Unknown or blank Animation asset name: '" + name + "'.");
            }
            AtlasAssetBinding binding = assets.resolveById(def.assetId());
            if (binding == null) {
                throw new IllegalArgumentException(
                        "Animation '" + name + "' is not available in current scene atlas. Add it to Runtime Availability before export."
                );
            }
            EntityRef entity = sprites.spawnEntity(binding, x, y);
            configureAnimationFromDef(engine, entity.entityId(), def, binding);
            return new AnimationRefImpl(entity);
        }

        @Override
        public AnimationFacade get(EntityRef entity) {
            if (entity == null) throw new IllegalArgumentException("entity must not be null");
            return entity.animation();
        }
    }

    static final class AnimationRefImpl implements AnimationRef {
        private final EntityRef entity;

        AnimationRefImpl(EntityRef entity) {
            this.entity = entity;
        }

        @Override
        public int entityId() {
            return entity.entityId();
        }

        @Override
        public EntityRef entity() {
            return entity;
        }

        @Override
        public TransformFacade transform() {
            return entity.transform();
        }

        @Override
        public SpriteFacade sprite() {
            return entity.sprite();
        }

        @Override
        public AnimationFacade animation() {
            return entity.animation();
        }

        @Override
        public ShaderFacade shader() {
            return entity.shader();
        }

        @Override
        public AnimationRef play() {
            animation().play();
            return this;
        }

        @Override
        public AnimationRef play(String clip) {
            animation().play(clip);
            return this;
        }

        @Override
        public AnimationRef loop(boolean loop) {
            animation().setLoop(loop);
            return this;
        }

        @Override
        public AnimationRef fps(float fps) {
            animation().setFps(fps);
            return this;
        }

        @Override
        public AnimationRef scale(float scale) {
            transform().setScale(scale);
            return this;
        }

        @Override
        public AnimationRef rotationRad(float radians) {
            transform().setRotationRad(radians);
            return this;
        }

        @Override
        public void remove() {
            entity.remove();
        }
    }

    /**
     * INTERNAL scene load step after simulation preparation. Visit the authored particle
     * subscription and the declarations once, never during source lookup or playback.
     */
    public void prepareParticleControls(String atlas, Array<String> paths, ObjectIntMap<String> reserves) {
        World world = requireWorld(engine);
        String tag = isBlank(atlas) ? "main" : atlas.trim();
        IntBag ids = world.getAspectSubscriptionManager().get(
                Aspect.all(ParticleEmitterComponent.class, TransformComponent.class)).getEntities();
        ComponentMapper<ParticleEmitterComponent> emitters = world.getMapper(ParticleEmitterComponent.class);
        for (int i = 0; i < ids.size(); i++) {
            ParticleEmitterComponent emitter = emitters.get(ids.get(i));
            if (emitter != null && emitter.effectPath != null && !emitter.effectPath.isEmpty()
                    && emitter.atlasTag != null && tag.equals(emitter.atlasTag.trim())) {
                String path = normalizeEffectPath(emitter.effectPath);
                emissions(world).controls(tag, path, reserves.get(path, 1));
            }
        }
        if (paths != null) {
            for (int i = 0; i < paths.size; i++) {
                String path = normalizeEffectPath(paths.get(i));
                emissions(world).controls(tag, path, reserves.get(path, 1));
            }
        }
    }

    private Emissions emissions(World world) {
        entityReferences.bind(world);
        if (entityReferences.emissions == null) {
            entityReferences.emissions = new Emissions(this);
        }
        return entityReferences.emissions;
    }

    // The tracker owns this index only until World retirement. A retained source cannot
    // retain the engine, World, native effects or user initializers through it afterwards.
    private static final class Emissions {
        PixscapeApiImpl api;
        final IntMap<Emission> byEntity;
        final LongMap<Emission> byToken;
        private final ObjectMap<String, ObjectMap<String, Controls>> atlases = new ObjectMap<>(1);
        private int reserved;

        Emissions(PixscapeApiImpl api) {
            this.api = api;
            byEntity = new IntMap<>(4);
            byToken = new LongMap<>(4);
        }

        // The same normalized keys as ParticleRuntimeAvailability. Repeated declarations
        // and additional sources never add another reserve. Authoring can publish late.
        Controls controls(String tag, String path, int capacity) {
            ObjectMap<String, Controls> resources = atlases.get(tag);
            if (resources == null) {
                resources = new ObjectMap<>(4);
                atlases.put(tag, resources);
            }
            Controls pool = resources.get(path);
            if (pool == null) {
                reserve(capacity);
                pool = new Controls(capacity);
                resources.put(path, pool);
            }
            return pool;
        }

        private void reserve(int capacity) {
            int used = Math.max(reserved, byEntity.size);
            if (capacity > (1 << 29) - used) {
                throw new IllegalArgumentException("Particle control index too large");
            }
            int total = used + capacity;
            byEntity.ensureCapacity(total + 1 - byEntity.size);
            byToken.ensureCapacity(total + 1 - byToken.size);
            reserved = total;
        }

        void removed(int id) {
            Emission entry = byEntity.remove(id);
            if (entry != null) {
                byToken.remove(entry.token);
                entry.detach();
                Controls controls = entry.source.controls;
                entry.source = null;
                controls.free(entry);
            }
        }

        void retire() {
            api = null;
            byEntity.clear();
            byToken.clear();
            atlases.clear();
        }
    }

    private static final class Controls extends Pool<Emission> {
        Controls(int capacity) {
            super(capacity);
            fill(capacity);
        }

        @Override
        protected Emission newObject() {
            return new Emission();
        }
    }

    /** INTERNAL. Only the scene clock receives this pooled capability, never application code. */
    public static final class Emission implements ActionTarget.Position, ActionTarget.LayerPoint,
            ActionTarget.Rotation, ActionTarget.Scale, ActionTarget.Removable {
        private Source source;
        private long token;
        private long follow;
        private int id, generation, layer;
        private boolean stopped, whole;
        private float rotation, sx, sy;
        private java.util.function.Consumer<Object> cancel;

        private Emission() {
        }

        public void detachOnStop(java.util.function.Consumer<Object> cancel) {
            this.cancel = cancel;
        }

        private void detach() {
            follow = 0;
            stopped = true;
            if (cancel != null) {
                cancel.accept(this);
                cancel = null;
            }
        }

        @Override
        public boolean alive() {
            if (stopped || source == null || source.entityId(token) != id) {
                return false;
            }
            World world = source.scope.api.entityReferences.world;
            return world.getMapper(TransformComponent.class).has(id)
                    && world.getMapper(ParticleEmitterComponent.class).has(id);
        }

        @Override
        public int layer() {
            return layer;
        }

        private TransformComponent transform() {
            return source.scope.api.entityReferences.world.getMapper(TransformComponent.class).get(id);
        }

        @Override
        public float x() {
            return transform().x;
        }

        @Override
        public float y() {
            return transform().y;
        }

        @Override
        public void setPosition(float x, float y) {
            source.setPosition(token, x, y);
        }

        @Override
        public float rotationRad() {
            return rotation;
        }

        @Override
        public void setRotationRad(float radians) {
            source.directionRad(token, radians);
        }

        @Override
        public float scaleX() {
            return sx;
        }

        @Override
        public float scaleY() {
            return sy;
        }

        @Override
        public void setScale(float x, float y) {
            requireFinite("Particle scale", x, y);
            sx = Math.abs(x);
            sy = Math.abs(y);
            effect().size(sx, sy);
        }

        @Override
        public void remove() {
            source.remove(token);
        }

        private PooledEffect effect() {
            return (PooledEffect) source.scope.api.entityReferences.world
                    .getSystem(RenderParticleSyncSystem.class).prepareEffect(id);
        }
    }

    /** INTERNAL. Route the borrow directly to its owning clock without returning a pooled alias. */
    public static long startEmission(ActionsAPI clock, ParticleSource source, long token, ActionDefinition action) {
        if (source instanceof Source) {
            Source owner = (Source) source;
            Emission entry = owner.active(token);
            if (entry != null && owner.scope.api.actions() == clock) {
                return clock.start(entry, action);
            }
        }
        throw new IllegalArgumentException("Expected a live emission of this scene and source.");
    }

    private static final class Source implements ParticleSource {
        // A single scalar allocator across engines prevents collisions even for copied tokens.
        // Never wrap, including after World replacement.
        private static long lastToken;

        private static synchronized long nextToken() {
            // Action tokens are positive. Crossing the two opaque handles must be harmless.
            if (lastToken == Long.MIN_VALUE) {
                throw new IllegalStateException("Particle emission tokens exhausted");
            }
            return --lastToken;
        }

        private final Emissions scope;
        private final String path;
        private final String atlas;
        private final Controls controls;
        private int layer;
        private int order;
        private float size = 1f;
        private boolean ignoreAmbient;
        private boolean loop;

        Source(Emissions scope, String path, String atlas) {
            this.scope = scope;
            this.path = path;
            this.atlas = atlas;
            controls = scope.controls(atlas, path, 1);
        }

        private PixscapeApiImpl owner() {
            PixscapeApiImpl api = scope.api;
            if (api == null || api.entityReferences.world != api.engine.getWorld()) {
                throw new IllegalStateException("Particle source belongs to a retired World");
            }
            return api;
        }

        @Override
        public ParticleSource layer(String name) {
            layer = owner().sceneLayers.requireIndex(name);
            return this;
        }

        @Override
        public ParticleSource layer(int index) {
            layer = owner().sceneLayers.requireLayerIndex(index);
            return this;
        }

        @Override
        public ParticleSource order(int zIndex) {
            RenderOrderFacadeImpl.validateZIndex(zIndex, "particle source");
            order = zIndex;
            return this;
        }

        @Override
        public ParticleSource size(float multiplier) {
            if (multiplier < 0f || !isFinite(multiplier)) {
                throw new IllegalArgumentException("Invalid particle size " + multiplier);
            }
            size = multiplier;
            return this;
        }

        @Override
        public ParticleSource ignoreAmbientLighting(boolean ignore) {
            ignoreAmbient = ignore;
            return this;
        }

        @Override
        public ParticleSource loop(boolean looping) {
            loop = looping;
            return this;
        }

        @Override
        public long play(float x, float y) {
            return play(x, y, null);
        }

        @Override
        public long play(float x, float y, Initializer initializer) {
            return start(x, y, loop, initializer);
        }

        @Override
        public long playFollowing(ActionDefinition follow) {
            if (!(follow instanceof Motion)) {
                throw new IllegalArgumentException("Expected a direct follow motion.");
            }
            ActionsAPI clock = owner().actions();
            long token = play(0, 0);
            try {
                Emission entry = scope.byToken.get(token);
                entry.follow = clock.start(this, token, follow);
                if (!clock.sync(entry.follow)) {
                    throw new IllegalStateException("Could not place the new particle emission.");
                }
                return token;
            } catch (RuntimeException | Error failure) {
                remove(token);
                throw failure;
            }
        }

        @Override
        public boolean sync(long token) {
            Emission entry = active(token);
            return entry != null && entry.follow != 0 && scope.api.actions().sync(entry.follow);
        }

        @Override
        public void cancelFollow(long token) {
            Emission entry = active(token);
            if (entry != null && entry.follow != 0) {
                scope.api.actions().cancel(entry.follow);
                entry.follow = 0;
            }
        }

        @Override
        public long oneshot(float x, float y) {
            return oneshot(x, y, null);
        }

        @Override
        public long oneshot(float x, float y, Initializer initializer) {
            return start(x, y, false, initializer);
        }

        private long start(float x, float y, boolean looping, Initializer initializer) {
            PixscapeApiImpl api = owner();
            World world = api.entityReferences.world;
            requireFinite("Particle position", x, y);
            api.sceneLayers.requireLayerIndex(layer);
            requirePreparedParticle(world, path, atlas);
            long token = nextToken();
            int id = world.create();
            try {
                initializeParticle(world, id, path, atlas, x, y, looping);
                EntityIndexComponent index = world.getMapper(EntityIndexComponent.class).get(id);
                RenderOrderFacadeImpl.apply(world, id, index, layer, order);
                ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class).get(id);
                emitter.ignoreAmbientLighting = ignoreAmbient;
                emitter.restartRequested = !looping;
                if (size != 1f) {
                    world.getMapper(ParticleOverridesComponent.class).create(id).sizeMul = size;
                }
                if (initializer != null) {
                    initializer.configure(world.getSystem(RenderParticleSyncSystem.class).prepareEffect(id));
                }
                Emission entry = controls.obtain();
                entry.layer = layer;
                entry.rotation = 0;
                entry.sx = entry.sy = 1;
                entry.stopped = entry.whole = false;
                entry.source = this;
                entry.token = token;
                entry.id = id;
                entry.generation = api.entityReferences.generation(id);
                scope.byEntity.put(id, entry);
                scope.byToken.put(token, entry);
                return token;
            } catch (RuntimeException | Error failure) {
                // RenderParticleSyncSystem owns even a loan made before Artemis insertion.
                world.delete(id);
                throw failure;
            }
        }

        @Override
        public int entityId(long token) {
            return entityId(scope.byToken.get(token));
        }

        private int entityId(Emission entry) {
            if (entry == null || entry.source != this || scope.api == null) {
                return -1;
            }
            EntityReferenceTracker tracker = scope.api.entityReferences;
            int id = entry.id;
            return tracker.world == tracker.engine.getWorld()
                    && tracker.entityGenerations[id] == entry.generation
                    && EntityReferenceTracker.isActive(tracker.world, id) ? id : -1;
        }

        @Override
        public boolean isActive(long token) {
            return entityId(token) >= 0;
        }

        private Emission active(long token) {
            Emission entry = scope.byToken.get(token);
            return entry != null && !entry.stopped && entityId(entry) >= 0 ? entry : null;
        }

        @Override
        public void moveWholeEffect(long token, boolean enabled) {
            Emission entry = active(token);
            if (entry != null) {
                entry.whole = enabled;
            }
        }

        @Override
        public void directionDeg(long token, float degrees, boolean mirrorX) {
            Emission entry = active(token);
            if (entry != null) {
                requireFinite("Particle direction", degrees);
                entry.effect().direction(degrees, mirrorX);
                entry.rotation = degrees * com.badlogic.gdx.math.MathUtils.degreesToRadians;
            }
        }

        @Override
        public void set(long token, int emitter, Parameter parameter, float multiplier) {
            Emission entry = active(token);
            if (entry != null) {
                if (parameter == null || !Float.isFinite(multiplier) || multiplier < 0) {
                    throw new IllegalArgumentException("Expected a valid particle multiplier.");
                }
                entry.effect().control(emitter, parameter, multiplier, -1);
                if (parameter == Parameter.SIZE && emitter == -1) {
                    entry.sx = entry.sy = multiplier;
                }
            }
        }

        @Override
        public void tint(long token, int emitter, int rgba) {
            Emission entry = active(token);
            if (entry != null) {
                entry.effect().control(emitter, null, 0, rgba);
            }
        }

        @Override
        public void setPosition(long token, float x, float y) {
            Emission entry = active(token);
            if (entry != null) {
                int id = entry.id;
                World world = scope.api.entityReferences.world;
                requireFinite("Transform position", x, y);
                TransformFacadeImpl.requirePhysicsMutationAllowed(world, id);
                TransformComponent t = world.getMapper(TransformComponent.class).getSafe(id, null);
                if (t != null) {
                    if (entry.whole) {
                        entry.effect().moveWhole(x, y);
                    }
                    TransformFacadeImpl.position(world, id, t, x, y);
                }
            }
        }

        @Override
        public void complete(long token) {
            Emission entry = active(token);
            if (entry != null) {
                int id = entry.id;
                entry.detach();
                ParticleFacadeImpl.requestCompletion(scope.api.entityReferences.world
                        .getMapper(ParticleEmitterComponent.class).getSafe(id, null));
            }
        }

        @Override
        public void remove(long token) {
            int id = entityId(token);
            if (id >= 0) {
                scope.byToken.get(token).detach();
                EntityReferenceTracker tracker = scope.api.entityReferences;
                tracker.removals.schedule(tracker.world, id);
            }
        }
    }

    final class ParticlesApiImpl implements ParticlesAPI {
        @Override
        public ParticleSource createSource(String effectPath) {
            World world = requireWorld(engine);
            String path = normalizeEffectPath(effectPath);
            String tag = currentAtlasTag(engine).trim();
            requirePreparedParticle(world, path, tag);
            sceneLayers.bind(world);
            return new Source(emissions(world), path, tag);
        }

        private final Object owner = new Object();

        private SceneDrawing scene() {
            return (SceneDrawing) engine.api().render();
        }

        @Override
        public ParticleEffect copyPrepared(String effectName) {
            return scene().acquire(owner, effectName);
        }

        @Override
        public void releaseCopy(ParticleEffect copy) {
            if (!ParticleCopies.released(owner, copy)) {
                scene().release(copy);
            }
        }

        @Override
        public int ageMillis(Particle particle) {
            return scene().particles().age(particle);
        }

        @Override
        public AssetRegionRef copyQuad(Particle particle, Quad out) {
            return scene().copyQuad(particle, out);
        }

        @Override
        public ParticleRef spawn(String effectPathOrName, float x, float y) {
            int entityId = createParticleEntity(engine, effectPathOrName, x, y, true);
            return new ParticleRefImpl(entities.ofEntityId(entityId));
        }

        @Override
        public ParticleRef oneshot(String effectPathOrName, float x, float y) {
            int entityId = createParticleEntity(engine, effectPathOrName, x, y, false);
            EntityRef ref = entities.ofEntityId(entityId);
            ref.particles().restart();
            return new ParticleRefImpl(ref);
        }
    }

    static final class ParticleRefImpl implements ParticleRef {
        private final EntityRef entity;

        ParticleRefImpl(EntityRef entity) {
            this.entity = entity;
        }

        @Override
        public int entityId() {
            return entity.entityId();
        }

        @Override
        public EntityRef entity() {
            return entity;
        }

        @Override
        public TransformFacade transform() {
            return entity.transform();
        }

        @Override
        public ParticleFacade particles() {
            return entity.particles();
        }

        @Override
        public ParticleRef play() {
            particles().play();
            return this;
        }

        @Override
        public ParticleRef pause() {
            particles().pause();
            return this;
        }

        @Override
        public ParticleRef restart() {
            particles().restart();
            return this;
        }

        @Override
        public ParticleRef stop() {
            particles().stop();
            return this;
        }

        @Override
        public ParticleRef complete() {
            particles().complete();
            return this;
        }

        @Override
        public ParticleRef loop(boolean loop) {
            particles().setLooping(loop);
            return this;
        }

        @Override
        public ParticleRef scale(float scale) {
            transform().setScale(scale);
            return this;
        }

        @Override
        public void remove() {
            entity.remove();
        }
    }

    static final class TiledApiImpl implements TiledAPI {
        private final PixscapeEngine engine;
        private final ECSAPI ecs;
        private final EntitiesAPI entities;
        private final EntityReferenceTracker entityReferences;
        private final TiledAnimationsAPI animations;

        @Override
        public TileDefinition tile(int tilesetId, int localId) {
            return engine.getTilesetProfiles().tile(tilesetId, localId);
        }

        @Override
        public CustomProperties tilesetProperties(int tilesetId) {
            return engine.getTilesetProfiles().tilesetProperties(tilesetId);
        }

        TiledApiImpl(PixscapeEngine engine, ECSAPI ecs, EntitiesAPI entities,
                     EntityReferenceTracker entityReferences) {
            this.engine = engine;
            this.ecs = ecs;
            this.entities = entities;
            this.entityReferences = entityReferences;
            this.animations = new TiledAnimationsApiImpl(engine);
        }

        @Override
        public TiledLayerRef ofEntityId(int entityId) {
            return new TiledLayerRefImpl(engine, ecs, entityReferences.capture(entityId));
        }

        @Override
        public TiledLayerRef ofStableId(int stableId) {
            return ofEntityId(entities.entityIdOf(stableId));
        }

        @Override
        public TiledLayerRef requireEntityId(int entityId) {
            TiledLayerRef ref = ofEntityId(entityId);
            if (!ref.exists()) {
                throw new IllegalStateException("Tile layer entity does not exist for entityId=" + entityId);
            }
            return ref;
        }

        @Override
        public TiledLayerRef requireStableId(int stableId) {
            TiledLayerRef ref = ofStableId(stableId);
            if (!ref.exists()) {
                throw new IllegalStateException("Tile layer entity does not exist for stableId=" + stableId);
            }
            return ref;
        }

        @Override
        public TiledAnimationsAPI animations() {
            return animations;
        }
    }

    static final class TiledLayerRefImpl implements TiledLayerRef {
        private final PixscapeEngine engine;
        private final ECSAPI ecs;
        private final EntityHandle handle;
        private final TiledLayerFacade layer;
        private final TileEditFacade tiles;
        private final TiledSpatialFacade spatial;
        private final TileAnimationControlFacade tileAnimations;

        TiledLayerRefImpl(PixscapeEngine engine, ECSAPI ecs, EntityHandle handle) {
            this.engine = engine;
            this.ecs = ecs;
            this.handle = handle;
            this.layer = new TiledLayerFacadeImpl(engine, handle);
            this.tiles = new TileEditFacadeImpl(engine, handle);
            this.spatial = new TiledSpatialFacadeImpl(handle);
            this.tileAnimations = new TileAnimationControlFacadeImpl(engine, handle);
        }

        @Override
        public int entityId() {
            return handle.entityId;
        }

        @Override
        public int stableId() {
            return handle.exists()
                    ? engine.getIdentityRegistry().getStableId(handle.entityId)
                    : -1;
        }

        @Override
        public boolean exists() {
            World world = handle.world();
            return world != null
                    && world.getMapper(TiledLayerComponent.class).has(handle.entityId)
                    && world.getMapper(TiledLayerComponent.class)
                    .get(handle.entityId).data != null;
        }

        @Override
        public TiledLayerFacade layer() {
            return layer;
        }

        @Override
        public TileEditFacade tiles() {
            return tiles;
        }

        @Override
        public TiledSpatialFacade spatial() {
            return spatial;
        }

        @Override
        public TileAnimationControlFacade tileAnimations() {
            return tileAnimations;
        }
    }

    static final class TiledLayerFacadeImpl implements TiledLayerFacade {
        private final PixscapeEngine engine;
        private final EntityHandle handle;

        TiledLayerFacadeImpl(PixscapeEngine engine, EntityHandle handle) {
            this.engine = engine;
            this.handle = handle;
        }

        @Override
        public int width() {
            TiledLayerData d = data();
            return d != null ? d.mapWidth : 0;
        }

        @Override
        public int height() {
            TiledLayerData d = data();
            return d != null ? d.mapHeight : 0;
        }

        @Override
        public int tileWidth() {
            TiledLayerData d = data();
            return d != null ? d.tileWidth : 0;
        }

        @Override
        public int tileHeight() {
            TiledLayerData d = data();
            return d != null ? d.tileHeight : 0;
        }

        @Override
        public int chunkSize() {
            TiledLayerData d = data();
            return d != null ? d.chunkSize : 0;
        }

        @Override
        public int chunksX() {
            TiledLayerData d = data();
            return d != null ? d.getChunksX() : 0;
        }

        @Override
        public int chunksY() {
            TiledLayerData d = data();
            return d != null ? d.getChunksY() : 0;
        }

        @Override
        public boolean isInside(int x, int y) {
            TiledLayerData d = data();
            return d != null && d.isInside(x, y);
        }

        @Override
        public String atlasTag() {
            TiledLayerComponent c = comp();
            return c != null ? c.atlasTag : "";
        }

        @Override
        public TiledLayerFacade setAtlasTag(String atlasTag) {
            TiledLayerComponent c = comp();
            if (c == null) return this;
            String normalized = isBlank(atlasTag) ? "main" : atlasTag;
            if (!normalized.equals(c.atlasTag)) {
                c.atlasTag = normalized;
                if (c.data != null) {
                    c.data.markAllChunksContentDirty();
                }
            }
            return this;
        }

        @Override
        public TiledProjection projection() {
            TiledLayerData d = data();
            return d != null ? d.projection : null;
        }

        @Override
        public TiledLayerFacade setVisible(boolean visible) {
            TiledLayerData d = data();
            if (d != null) d.visible = visible;
            World world = handle.world();
            if (d != null && world.getMapper(TiledMapLayerComponent.class).has(handle.entityId)) {
                world.getMapper(VisibilityComponent.class).create(handle.entityId).visible = visible;
            }
            return this;
        }

        @Override
        public TiledLayerFacade setCollisionEnabled(boolean enabled) {
            TiledLayerData d = data();
            if (d == null) return this;
            SceneMetaRuntime scene = engine.getActiveSceneMeta();
            if (enabled && scene != null && !scene.physicsEnabled) {
                throw new IllegalStateException(
                        "Cannot enable tile layer collisions while scene physics is disabled.");
            }
            if (d.collisionEnabled != enabled) {
                d.collisionEnabled = enabled;
                World world = handle.world();
                DirtyTrackerSystem dirty = world != null
                        ? world.getSystem(DirtyTrackerSystem.class) : null;
                if (dirty != null) dirty.physics(handle.entityId, PhysicsDirtyBits.ALL);
            }
            return this;
        }

        @Override
        public TiledLayerFacade setOrigin(float x, float y) {
            TiledLayerData d = data();
            if (d == null) return this;
            requireFinite("Tile layer origin", x, y);
            TiledLayerComponent c = comp();
            if (d.originX != x || d.originY != y) {
                d.originX = x;
                d.originY = y;
                for (IntMap.Values<TileChunk> it = d.getChunks(); it.hasNext(); ) d.updateChunkBounds(it.next());
                d.markAllChunksContentDirty();
            }
            if (c != null) {
                c.originX = x;
                c.originY = y;
                World world = handle.world();
                if (world.getMapper(TiledMapLayerComponent.class).has(handle.entityId)) {
                    GameObjectMemberComponent member = world.getMapper(GameObjectMemberComponent.class).get(handle.entityId);
                    int parent = IdentityRegistry.boundTo(world).findByStableId(member.parentStableId);
                    TransformComponent root = world.getMapper(TransformComponent.class).get(parent);
                    TransformComponent local = world.getMapper(TransformComponent.class).get(handle.entityId);
                    c.originX = local.x = x - root.x;
                    c.originY = local.y = y - root.y;
                    local.refreshCaches();
                    DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
                    if (dirty != null) {
                        dirty.geometry(handle.entityId, GeometryDirty.POSITION);
                    }
                }
            }
            return this;
        }

        @Override
        public int worldToTileX(float worldX) {
            TiledLayerData d = data();
            return d != null ? d.worldToTileX(worldX) : 0;
        }

        @Override
        public int worldToTileY(float worldY) {
            TiledLayerData d = data();
            return d != null ? d.worldToTileY(worldY) : 0;
        }

        @Override
        public int worldToTileX(float worldX, float worldY) {
            TiledLayerData d = data();
            return d != null ? d.worldToTileX(worldX, worldY) : 0;
        }

        @Override
        public int worldToTileY(float worldX, float worldY) {
            TiledLayerData d = data();
            return d != null ? d.worldToTileY(worldX, worldY) : 0;
        }

        @Override
        public float tileToWorldX(int gx) {
            TiledLayerData d = data();
            return d != null ? d.tileToWorldX(gx) : 0f;
        }

        @Override
        public float tileToWorldY(int gy) {
            TiledLayerData d = data();
            return d != null ? d.tileToWorldY(gy) : 0f;
        }

        @Override
        public float tileToWorldX(int gx, int gy) {
            TiledLayerData d = data();
            return d != null ? d.tileToWorldX(gx, gy) : 0f;
        }

        @Override
        public float tileToWorldY(int gx, int gy) {
            TiledLayerData d = data();
            return d != null ? d.tileToWorldY(gx, gy) : 0f;
        }

        @Override
        public TiledLayerFacade resize(int width, int height) {
            TiledLayerData d = data();
            if (d != null) {
                if (width <= 0 || height <= 0) {
                    throw new IllegalArgumentException(
                            "Tile layer dimensions must be > 0, got "
                                    + width + " x " + height + ".");
                }
                d.rebuildWithNewSize(width, height);
                TiledLayerComponent c = comp();
                if (c != null) {
                    c.mapWidthCells = d.mapWidth;
                    c.mapHeightCells = d.mapHeight;
                }
                TileEditFacadeImpl.syncAllChunkAnimations(engine, d);
            }
            return this;
        }

        private TiledLayerComponent comp() {
            World world = handle.world();
            if (world == null) return null;
            return world.getMapper(TiledLayerComponent.class).getSafe(handle.entityId, null);
        }

        private TiledLayerData data() {
            TiledLayerComponent c = comp();
            return c != null ? c.data : null;
        }
    }

    static final class TiledSpatialFacadeImpl implements TiledSpatialFacade {
        private final EntityHandle handle;

        TiledSpatialFacadeImpl(EntityHandle handle) {
            this.handle = handle;
        }

        @Override
        public boolean enabled() {
            TiledLayerComponent c = comp();
            TiledLayerData d = c != null ? c.data : null;
            return (c != null && c.spatialEnabled) || (d != null && d.spatialEnabled);
        }

        @Override
        public TiledSpatialFacade setEnabled(boolean enabled) {
            TiledLayerComponent c = comp();
            if (enabled && c != null && !enabled()) {
                games.pixscape.runtime.service.SpatialScenePolicy.requireTiledActivation(handle.world(), handle.entityId);
            }
            if (c != null) c.spatialEnabled = enabled;
            TiledLayerData d = c != null ? c.data : null;
            if (d != null) d.spatialEnabled = enabled;
            return this;
        }

        @Override
        public float defaultAltitude() {
            TiledLayerComponent c = comp();
            TiledLayerData d = c != null ? c.data : null;
            return d != null ? d.defaultTileAltitude : (c != null ? c.defaultTileAltitude : 0f);
        }

        @Override
        public float defaultHeight() {
            TiledLayerComponent c = comp();
            TiledLayerData d = c != null ? c.data : null;
            return d != null ? d.defaultTileHeight : (c != null ? c.defaultTileHeight : 0f);
        }

        @Override
        public TiledSpatialFacade setDefaultVolume(float altitude, float height) {
            TiledLayerComponent c = comp();
            if (c != null && c.data != null) {
                requireFinite("Tiled default Spatial volume", altitude, height);
                float sanitizedHeight = Math.max(0f, height);
                if (Float.compare(c.data.defaultTileAltitude, altitude) == 0
                        && Float.compare(c.data.defaultTileHeight, sanitizedHeight) == 0
                        && Float.compare(c.defaultTileAltitude, altitude) == 0
                        && Float.compare(c.defaultTileHeight, sanitizedHeight) == 0) return this;
                World world = handle.world();
                PhysicsShapesComponent shapes = world.getMapper(PhysicsShapesComponent.class).getSafe(handle.entityId, null);
                boolean linked = false;
                if (shapes != null && shapes.shapes != null) {
                    for (int i = 0; i < shapes.shapes.size; i++) {
                        if (shapes.shapes.get(i) != null && shapes.shapes.get(i).spatialBlockId > 0) {
                            linked = true;
                            break;
                        }
                    }
                }
                PhysicsCompiledFixturesComponent compiled = null;
                PreparedPhysicsBodyCandidate physics = null;
                TiledLayerData source = c.data;
                TiledLayerData candidate = new TiledLayerData(source.mapWidth, source.mapHeight,
                        source.tileWidth, source.tileHeight, source.chunkSize, source.projection);
                candidate.originX = source.originX;
                candidate.originY = source.originY;
                candidate.defaultTileAltitude = altitude;
                candidate.defaultTileHeight = sanitizedHeight;
                SpatialBlocksComponent blocks = world.getMapper(SpatialBlocksComponent.class).getSafe(handle.entityId, null);
                if (blocks != null) {
                    SpatialCompiledLayerCache spatial = new SpatialCompiledLayerCache();
                    spatial.ensure(blocks);
                    new SpatialProjectedFaceCache().ensure(spatial, candidate);
                }
                if (linked) {
                    compiled = world.getMapper(PhysicsCompiledFixturesComponent.class)
                            .getSafe(handle.entityId, null);
                    if (compiled == null || !compiled.valid) {
                        throw new IllegalStateException("Linked Tiled physics requires a valid prepared fixture cache.");
                    }
                    SceneMetaRuntime meta = handle.tracker.engine.getActiveSceneMeta();
                    if (meta == null || !isFinite(meta.pixelsPerMeter) || meta.pixelsPerMeter <= 0f) {
                        throw new IllegalStateException("Linked Tiled physics requires a finite positive scene pixelsPerMeter.");
                    }
                    physics = PhysicsService.prepareBodyCandidate(world, handle.entityId, shapes.shapes,
                            meta.pixelsPerMeter, candidate);
                }
                // Publish only after every detached preparation has succeeded.
                c.defaultTileAltitude = altitude;
                c.defaultTileHeight = sanitizedHeight;
                c.data.defaultTileAltitude = altitude;
                c.data.defaultTileHeight = sanitizedHeight;
                c.data.markAllChunksContentDirty();
                DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
                if (linked) {
                    PhysicsService.publishPreparedCandidate(shapes, compiled, physics);
                    if (dirty != null) dirty.physics(handle.entityId, PhysicsDirtyBits.ALL);
                }
                if (dirty != null) {
                    dirty.layer(handle.entityId);
                    dirty.order(handle.entityId);
                }
            }
            return this;
        }

        @Override
        public boolean hasTileOverride(int x, int y) {
            TiledLayerData d = data();
            return d != null && d.hasTileSpatialOverride(x, y);
        }

        @Override
        public float tileAltitude(int x, int y) {
            TiledLayerData d = data();
            return d != null ? d.getTileAltitude(x, y) : 0f;
        }

        @Override
        public float tileHeight(int x, int y) {
            TiledLayerData d = data();
            return d != null ? d.getTileHeight(x, y) : 0f;
        }

        @Override
        public TiledSpatialFacade setTileVolume(int x, int y, float altitude, float height) {
            TiledLayerData d = data();
            if (d != null && d.isInside(x, y)) {
                requireFinite("Tiled cell Spatial volume", altitude, height);
                d.setTileSpatialOverride(x, y, altitude, Math.max(0f, height), 0);
            }
            return this;
        }

        @Override
        public TiledSpatialFacade clearTileOverride(int x, int y) {
            TiledLayerData d = data();
            if (d != null) d.clearTileSpatialOverride(x, y);
            return this;
        }

        private TiledLayerComponent comp() {
            World world = handle.world();
            if (world == null) return null;
            return world.getMapper(TiledLayerComponent.class).getSafe(handle.entityId, null);
        }

        private TiledLayerData data() {
            TiledLayerComponent c = comp();
            return c != null ? c.data : null;
        }
    }

    static final class TileEditFacadeImpl implements TileEditFacade {
        private final PixscapeEngine engine;
        private final EntityHandle handle;

        TileEditFacadeImpl(PixscapeEngine engine, EntityHandle handle) {
            this.engine = engine;
            this.handle = handle;
        }

        @Override
        public int get(int x, int y) {
            TiledLayerData d = data();
            return d != null ? d.getTile(x, y) : 0;
        }

        @Override
        public TileDefinition definition(int x, int y) {
            int assetId = get(x, y);
            TileAnimationDef animation = engine.getAnimatedTileRegistry().get(assetId);
            if (animation != null) assetId = animation.baseTileAssetId();
            return engine.getTilesetProfiles().tileForAsset(assetId);
        }

        @Override
        public byte getFlags(int x, int y) {
            TiledLayerData d = data();
            return d != null ? d.getTileTransformFlags(x, y) : TileTransformFlags.NONE;
        }

        @Override
        public TileEditFacade set(int x, int y, int assetId) {
            return set(x, y, assetId, TileTransformFlags.NONE);
        }

        @Override
        public TileEditFacade set(int x, int y, int assetId, byte flags) {
            mutateCell(x, y, assetId, flags);
            return this;
        }

        @Override
        public TileEditFacade set(int x, int y, String animationName) {
            return setAnimated(x, y, animationName);
        }

        @Override
        public TileEditFacade setAnimated(int x, int y, String animationName) {
            int animationId = engine.getAnimatedTileRegistry().idByName(animationName);
            mutateCell(x, y, animationId, TileTransformFlags.NONE);
            return this;
        }

        @Override
        public TileEditFacade clear(int x, int y) {
            mutateCell(x, y, 0, TileTransformFlags.NONE);
            return this;
        }

        @Override
        public TileEditFacade fillRect(int x, int y, int width, int height, int assetId) {
            return fillRect(x, y, width, height, assetId, TileTransformFlags.NONE);
        }

        @Override
        public TileEditFacade fillRect(int x, int y, int width, int height, int assetId, byte flags) {
            int maxY = y + Math.max(0, height);
            int maxX = x + Math.max(0, width);
            for (int gy = y; gy < maxY; gy++) for (int gx = x; gx < maxX; gx++) mutateCell(gx, gy, assetId, flags);
            return this;
        }

        @Override
        public TileEditFacade clearRect(int x, int y, int width, int height) {
            return fillRect(x, y, width, height, 0, TileTransformFlags.NONE);
        }

        @Override
        public TileEditFacade hLine(int x, int y, int length, int assetId) {
            return hLine(x, y, length, assetId, TileTransformFlags.NONE);
        }

        @Override
        public TileEditFacade hLine(int x, int y, int length, int assetId, byte flags) {
            int step = length >= 0 ? 1 : -1;
            for (int i = 0; i != length; i += step) mutateCell(x + i, y, assetId, flags);
            return this;
        }

        @Override
        public TileEditFacade vLine(int x, int y, int length, int assetId) {
            return vLine(x, y, length, assetId, TileTransformFlags.NONE);
        }

        @Override
        public TileEditFacade vLine(int x, int y, int length, int assetId, byte flags) {
            int step = length >= 0 ? 1 : -1;
            for (int i = 0; i != length; i += step) mutateCell(x, y + i, assetId, flags);
            return this;
        }

        @Override
        public TileEditFacade markAllDirty() {
            TiledLayerData d = data();
            if (d != null) d.markAllChunksContentDirty();
            return this;
        }

        private void mutateCell(int gx, int gy, int assetId, byte flags) {
            TiledLayerData d = data();
            if (d == null || !d.isInside(gx, gy)) return;
            d.setTile(gx, gy, assetId, flags);
            syncCell(engine, d, gx, gy);
        }

        static void syncAllChunkAnimations(PixscapeEngine engine, TiledLayerData d) {
            if (d == null) return;
            for (IntMap.Values<TileChunk> it = d.getChunks(); it.hasNext(); ) {
                TileChunk chunk = it.next();
                TileAnimationStateSupport.syncChunk(chunk, engine.getAnimatedTileRegistry());
            }
            d.markAllChunksContentDirty();
        }

        static void syncCell(PixscapeEngine engine, TiledLayerData d, int gx, int gy) {
            int cx = gx / d.chunkSize;
            int cy = gy / d.chunkSize;
            TileChunk chunk = d.getChunk(cx, cy);
            if (chunk == null) return;
            int lx = gx - cx * d.chunkSize;
            int ly = gy - cy * d.chunkSize;
            TileAnimationStateSupport.syncWorldCell(chunk, lx, ly, engine.getAnimatedTileRegistry());
        }

        private TiledLayerData data() {
            World w = handle.world();
            if (w == null) return null;
            ComponentMapper<TiledLayerComponent> mapper = w.getMapper(TiledLayerComponent.class);
            TiledLayerComponent c = mapper.getSafe(handle.entityId, null);
            return c != null ? c.data : null;
        }
    }

    static final class TiledAnimationsApiImpl implements TiledAnimationsAPI {
        private final PixscapeEngine engine;
        private final TileAnimationDefViewImpl reusableView = new TileAnimationDefViewImpl();

        TiledAnimationsApiImpl(PixscapeEngine engine) {
            this.engine = engine;
        }

        @Override
        public boolean contains(int animatedTileAssetId) {
            return engine.getAnimatedTileRegistry().contains(animatedTileAssetId);
        }

        @Override
        public boolean contains(String name) {
            return engine.getAnimatedTileRegistry().containsName(name);
        }

        @Override
        public int animationId(String name) {
            return engine.getAnimatedTileRegistry().idByName(name);
        }

        @Override
        public TileAnimationDefView get(int animatedTileAssetId) {
            TileAnimationDef def = engine.getAnimatedTileRegistry().get(animatedTileAssetId);
            if (def == null) return null;
            reusableView.bind(def);
            return reusableView;
        }

        @Override
        public TileAnimationDefView get(String name) {
            TileAnimationDef def = engine.getAnimatedTileRegistry().getByName(name);
            if (def == null) return null;
            reusableView.bind(def);
            return reusableView;
        }

        @Override
        public TiledAnimationsAPI put(int animatedTileAssetId, int[] frameAssetIds, int[] frameDurationsMs) {
            engine.getAnimatedTileRegistry().put(animatedTileAssetId, frameAssetIds, frameDurationsMs);
            return this;
        }

        @Override
        public TiledAnimationsAPI remove(int animatedTileAssetId) {
            engine.getAnimatedTileRegistry().remove(animatedTileAssetId);
            return this;
        }

        @Override
        public void clear() {
            engine.getAnimatedTileRegistry().clear();
        }
    }

    static final class TileAnimationDefViewImpl implements TileAnimationDefView {
        private TileAnimationDef def;

        void bind(TileAnimationDef def) {
            this.def = def;
        }

        @Override
        public int id() {
            return def != null ? def.id() : 0;
        }

        @Override
        public int frameCount() {
            return def != null ? def.frameCount() : 0;
        }

        @Override
        public int frameAssetId(int index) {
            return def != null ? def.frameAssetId(index) : 0;
        }

        @Override
        public int frameDurationMs(int index) {
            return def != null ? def.frameDurationMs(index) : 0;
        }
    }

    static final class TileAnimationControlFacadeImpl implements TileAnimationControlFacade {
        private final PixscapeEngine engine;
        private final EntityHandle handle;
        private TileChunk cellChunk;
        private int cellLocalIndex;
        private int cellAssetId;

        TileAnimationControlFacadeImpl(PixscapeEngine engine, EntityHandle handle) {
            this.engine = engine;
            this.handle = handle;
        }

        @Override
        public boolean isAnimated(int x, int y) {
            return resolveCell(x, y)
                    && TileAnimationResolver.isAnimated(cellAssetId, engine.getAnimatedTileRegistry());
        }

        @Override
        public boolean isPlaying(int x, int y) {
            return resolveCell(x, y)
                    && cellChunk.getAnimPlaybackState(cellLocalIndex) == TileAnimationPlayback.PLAYING;
        }

        @Override
        public boolean isPaused(int x, int y) {
            return resolveCell(x, y)
                    && cellChunk.getAnimPlaybackState(cellLocalIndex) == TileAnimationPlayback.PAUSED;
        }

        @Override
        public boolean isFinished(int x, int y) {
            return resolveAnimatedCell(x, y) && cellChunk.isAnimFinished(cellLocalIndex);
        }

        @Override
        public int currentFrame(int x, int y) {
            if (!resolveAnimatedCell(x, y)) return 0;
            int count = TileAnimationResolver.frameCount(cellAssetId, engine.getAnimatedTileRegistry());
            return TileAnimationResolver.clampFrameIndex(cellChunk.getAnimFrameIndex(cellLocalIndex), count);
        }

        @Override
        public int elapsedMs(int x, int y) {
            return resolveAnimatedCell(x, y) ? cellChunk.getAnimFrameElapsedMs(cellLocalIndex) : 0;
        }

        @Override
        public TileAnimationControlFacade play(int x, int y) {
            if (!resolveAnimatedCell(x, y)) return this;
            cellChunk.setAnimationPlaybackMode(cellLocalIndex, TileAnimationPlayback.MODE_LOOPING, false);
            cellChunk.setAnimationPlaybackState(cellLocalIndex, TileAnimationPlayback.PLAYING);
            return this;
        }

        @Override
        public TileAnimationControlFacade playOnce(int x, int y) {
            return playOnce(x, y, true);
        }

        @Override
        public TileAnimationControlFacade playOnce(int x, int y, boolean holdLastFrame) {
            if (!resolveAnimatedCell(x, y)) return this;
            int before = TileAnimationResolver.resolveVisualAssetId(
                    cellAssetId,
                    cellChunk.getAnimFrameIndex(cellLocalIndex),
                    engine.getAnimatedTileRegistry()
            );
            cellChunk.setAnimationState(
                    cellLocalIndex,
                    TileAnimationPlayback.PLAYING,
                    TileAnimationPlayback.MODE_PLAY_ONCE,
                    false,
                    holdLastFrame,
                    0,
                    0
            );
            int after = TileAnimationResolver.resolveVisualAssetId(cellAssetId, 0, engine.getAnimatedTileRegistry());
            cellChunk.invalidateAnimationVisual(cellLocalIndex, before, after);
            return this;
        }

        @Override
        public TileAnimationControlFacade pause(int x, int y) {
            if (!resolveAnimatedCell(x, y)) return this;
            if (cellChunk.isAnimFinished(cellLocalIndex)) return this;
            cellChunk.setAnimationPlaybackState(cellLocalIndex, TileAnimationPlayback.PAUSED);
            return this;
        }

        @Override
        public TileAnimationControlFacade stop(int x, int y) {
            if (!resolveCell(x, y)) return this;
            int before = TileAnimationResolver.resolveVisualAssetId(
                    cellAssetId,
                    cellChunk.getAnimFrameIndex(cellLocalIndex),
                    engine.getAnimatedTileRegistry()
            );
            cellChunk.clearAnimationState(cellLocalIndex);
            int after = TileAnimationResolver.resolveVisualAssetId(
                    cellAssetId,
                    cellChunk.getAnimFrameIndex(cellLocalIndex),
                    engine.getAnimatedTileRegistry()
            );
            cellChunk.invalidateAnimationVisual(cellLocalIndex, before, after);
            return this;
        }

        @Override
        public TileAnimationControlFacade restart(int x, int y) {
            if (!resolveAnimatedCell(x, y)) return this;
            int before = TileAnimationResolver.resolveVisualAssetId(
                    cellAssetId,
                    cellChunk.getAnimFrameIndex(cellLocalIndex),
                    engine.getAnimatedTileRegistry()
            );
            cellChunk.setAnimationState(
                    cellLocalIndex,
                    TileAnimationPlayback.PLAYING,
                    cellChunk.getAnimPlaybackMode(cellLocalIndex),
                    false,
                    cellChunk.isAnimHoldLastFrame(cellLocalIndex),
                    0,
                    0
            );
            int after = TileAnimationResolver.resolveVisualAssetId(cellAssetId, 0, engine.getAnimatedTileRegistry());
            cellChunk.invalidateAnimationVisual(cellLocalIndex, before, after);
            return this;
        }

        @Override
        public TileAnimationControlFacade setFrame(int x, int y, int frameIndex) {
            if (!resolveAnimatedCell(x, y)) return this;
            int count = TileAnimationResolver.frameCount(cellAssetId, engine.getAnimatedTileRegistry());
            int safe = TileAnimationResolver.clampFrameIndex(frameIndex, count);
            int before = TileAnimationResolver.resolveVisualAssetId(
                    cellAssetId,
                    cellChunk.getAnimFrameIndex(cellLocalIndex),
                    engine.getAnimatedTileRegistry()
            );
            cellChunk.setAnimationFrameIndex(cellLocalIndex, safe);
            int after = TileAnimationResolver.resolveVisualAssetId(cellAssetId, safe, engine.getAnimatedTileRegistry());
            cellChunk.invalidateAnimationVisual(cellLocalIndex, before, after);
            return this;
        }

        @Override
        public TileAnimationControlFacade setElapsedMs(int x, int y, int elapsedMs) {
            if (!resolveAnimatedCell(x, y)) return this;
            cellChunk.setAnimationFrameElapsedMs(cellLocalIndex, Math.max(0, elapsedMs));
            return this;
        }

        private boolean resolveAnimatedCell(int x, int y) {
            return resolveCell(x, y)
                    && TileAnimationResolver.isAnimated(cellAssetId, engine.getAnimatedTileRegistry());
        }

        private boolean resolveCell(int x, int y) {
            TiledLayerData d = data();
            if (d == null || !d.isInside(x, y)) return false;
            int cx = x / d.chunkSize;
            int cy = y / d.chunkSize;
            TileChunk chunk = d.getChunk(cx, cy);
            if (chunk == null) return false;
            int lx = x - cx * d.chunkSize;
            int ly = y - cy * d.chunkSize;
            cellChunk = chunk;
            cellLocalIndex = chunk.localIndexFor(lx, ly);
            cellAssetId = chunk.assetIds[cellLocalIndex];
            return true;
        }

        private TiledLayerData data() {
            World w = handle.world();
            if (w == null) return null;
            TiledLayerComponent c = w.getMapper(TiledLayerComponent.class)
                    .getSafe(handle.entityId, null);
            return c != null ? c.data : null;
        }

    }

    static final class GameObjectsApiImpl implements GameObjectsAPI {
        private final PixscapeEngine engine;
        private final IntArray placementRoots = new IntArray();
        private boolean placing;

        GameObjectsApiImpl(PixscapeEngine engine) {
            this.engine = engine;
        }

        @Override
        public EntityRef[] findRoots(String asset) {
            String source = GameObjectAssetId.normalize(asset);
            World world = engine.getWorld();
            if (world == null) {
                throw new IllegalStateException("Game Object queries require an active World.");
            }

            IntBag ids = world.getAspectSubscriptionManager().get(Aspect.all(GameObjectComponent.class)).getEntities();
            ComponentMapper<GameObjectComponent> objects = world.getMapper(GameObjectComponent.class);
            EntitiesAPI entities = engine.api().entities();
            // Callers may remove roots while iterating, so keep the live subscription private.
            java.util.ArrayList<EntityRef> matches = new java.util.ArrayList<>();
            for (int i = 0, n = ids.size(); i < n; i++) {
                int id = ids.get(i);
                GameObjectComponent root = objects.getSafe(id, null);
                if (root != null && source.equals(root.sourceAssetId) && entities.existsEntityId(id)) {
                    matches.add(entities.ofEntityId(id));
                }
            }
            return matches.toArray(new EntityRef[matches.size()]);
        }

        @Override
        public void reparent(EntityRef child, EntityRef parent) {
            World world = engine.getWorld();
            if (!(child instanceof EntityRefImpl) || !child.exists()
                    || ((EntityRefImpl) child).handle.world() != world
                    || parent != null && (!(parent instanceof EntityRefImpl) || !parent.exists()
                    || ((EntityRefImpl) parent).handle.world() != world)) {
                throw new IllegalArgumentException("Reparenting requires references from the active World.");
            }
            games.pixscape.runtime.hierarchy.GameObjectHierarchyMutation.reparent(world,
                    child.entityId(), parent == null ? -1 : parent.entityId());
        }

        @Override
        public GameObjectFactory prepare(String name) {
            return engine.prepareGameObject(name, null);
        }

        @Override
        public GameObjectFactory prepare(String name, FileHandle readyFile) {
            if (readyFile == null) {
                throw new IllegalArgumentException("An available Game Object file is required.");
            }
            return engine.prepareGameObject(name, readyFile);
        }

        @Override
        public void reservePlacement(int nodeCapacity, int jointCapacity) {
            if (placing || engine.getWorld() == null || nodeCapacity < 0 || jointCapacity < 0) {
                throw new IllegalArgumentException("Placement reservation requires an idle active World and non-negative capacities.");
            }
            engine.getWorld().getSystem(GameObjectHierarchySystem.class).reservePlacement(nodeCapacity, jointCapacity);
            placementRoots.ensureCapacity(nodeCapacity);
        }

        @Override
        public void place(EntityRef[] roots, float pivotX, float pivotY, float dx, float dy,
                          float rotationRad, boolean resetVelocities) {
            if (placing) {
                throw new IllegalStateException("Composition placement is not reentrant.");
            }
            if (roots == null || roots.length == 0 || engine.getWorld() == null) {
                throw new IllegalArgumentException("Composition placement requires live roots in the current World.");
            }
            placing = true;
            placementRoots.clear();
            try {
                for (EntityRef root : roots) {
                    if (!(root instanceof EntityRefImpl) || !root.exists()
                            || ((EntityRefImpl) root).handle.world() != engine.getWorld()) {
                        throw new IllegalArgumentException("Composition placement root is stale or belongs to another World.");
                    }
                    placementRoots.add(root.entityId());
                }
                engine.getWorld().getSystem(GameObjectHierarchySystem.class).placeComposition(placementRoots,
                        pivotX, pivotY, dx, dy, rotationRad, resetVelocities);
            } finally {
                placementRoots.clear();
                placing = false;
            }
        }

        @Override
        public GameObjectInstance spawn(String name, float x, float y, int layerIndex) {
            return engine.spawnGameObject(name, x, y, layerIndex);
        }

        @Override
        public void spawnDeferred(String name, float x, float y, int layerIndex,
                                  java.util.function.Consumer<GameObjectInstance> success,
                                  java.util.function.Consumer<Throwable> failure) {
            engine.spawnGameObjectDeferred(name, x, y, layerIndex, success, failure);
        }
    }
}
