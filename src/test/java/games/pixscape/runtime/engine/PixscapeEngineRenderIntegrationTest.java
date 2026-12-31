package games.pixscape.runtime.engine;

import com.artemis.BaseSystem;
import com.artemis.World;
import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.GLTexture;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.GdxNativesLoader;
import com.badlogic.gdx.utils.IntIntMap;
import games.pixscape.runtime.api.SpriteFacade;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.loading.SceneMetaRuntime;
import games.pixscape.runtime.loading.WorldConfigFactory;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.NormalMapAtlas;
import games.pixscape.runtime.service.TextureArrayUploads;
import games.pixscape.runtime.system.DirtyTrackerSystem;
import games.pixscape.runtime.system.RenderSubmitSystem;
import org.junit.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

public class PixscapeEngineRenderIntegrationTest {
    @Test
    public void factoryExposesEachWorldsLiveOwningSceneUnderTheSharedType() {
        // Studio supplies a subclass; consumers resolve the Runtime type.
        SceneMetaRuntime first = new SceneMetaRuntime() {
        }, second = new SceneMetaRuntime();
        World a = createSceneWorld(first), b = createSceneWorld(second), absent = createSceneWorld(null);
        try {
            Assert.assertSame(first, a.getRegistered(SceneMetaRuntime.class));
            Assert.assertSame(second, b.getRegistered(SceneMetaRuntime.class));
            Assert.assertNull(absent.getRegistered(SceneMetaRuntime.class));
            first.lightingEnabled = false;
            second.lightingEnabled = true;
            Assert.assertFalse(a.getRegistered(SceneMetaRuntime.class).lightingEnabled);
            Assert.assertTrue(b.getRegistered(SceneMetaRuntime.class).lightingEnabled);
            first.lightingEnabled = true;
            Assert.assertTrue(a.getRegistered(SceneMetaRuntime.class).lightingEnabled);
        } finally {
            absent.dispose();
            b.dispose();
            a.dispose();
            InternalTextures.dispose();
            games.pixscape.runtime.service.TextureRegistry.clear();
        }
    }

    private static World createSceneWorld(SceneMetaRuntime meta) {
        return WorldConfigFactory.buildWorld(new com.badlogic.gdx.graphics.OrthographicCamera(),
                new DynamicEntityRenderState(), new LayerStateSOA(), new DrawList(), new FrameRenderQueue(),
                new VfxRenderState(), new TiledRenderState(),
                new games.pixscape.runtime.render.batch.performance.RenderStats(), 0,
                new games.pixscape.runtime.service.AtlasRuntimeService(), null, null, meta, 16,
                new games.pixscape.runtime.service.TileAnimationRegistry(),
                new games.pixscape.runtime.service.AnimationRegistry(), null).getWorld();
    }

    @Test
    public void frameObserverRunsAfterSubmissionWithoutAnApplicationSystemAndIsNotRetained() throws Exception {
        List<String> events = new ArrayList<>();
        World observed = new World(new com.artemis.WorldConfigurationBuilder().with(new BaseSystem() {
            @Override
            protected void processSystem() {
                events.add("world");
            }
        }).build());
        PixscapeEngine engine = new PixscapeEngine();
        java.lang.reflect.Field field = PixscapeEngine.class.getDeclaredField("world");
        field.setAccessible(true);
        field.set(engine, observed);
        try {
            engine.render(() -> events.add("capture"));
            engine.render();
            Assert.assertEquals(java.util.Arrays.asList("world", "capture", "world"), events);
            field.set(engine, null);
            engine.render(() -> events.add("unexpected"));
            Assert.assertEquals(3, events.size());
        } finally {
            field.set(engine, null);
            observed.dispose();
        }
    }

    private Application previousApp;
    private GL20 previousGl;
    private GL20 previousGl20;
    private GL30 previousGl30;
    private Graphics previousGraphics;
    private com.badlogic.gdx.Files previousFiles;
    private int filterWrites;
    private int mipmapGenerations;

    @BeforeClass
    public static void loadNatives() {
        GdxNativesLoader.load();
    }

    @Before
    public void installLibGdxProxies() {
        previousApp = Gdx.app;
        previousGl = Gdx.gl;
        previousGl20 = Gdx.gl20;
        previousGl30 = Gdx.gl30;
        previousGraphics = Gdx.graphics;
        previousFiles = Gdx.files;

        Gdx.app = (Application) Proxy.newProxyInstance(
                Application.class.getClassLoader(),
                new Class<?>[]{Application.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
        int[] nextHandle = {1};
        GL30 gl = (GL30) Proxy.newProxyInstance(
                GL30.class.getClassLoader(),
                new Class<?>[]{GL30.class},
                (proxy, method, args) -> {
                    if ("glTexParameteri".equals(method.getName())
                            && ((Integer) args[1] == GL20.GL_TEXTURE_MIN_FILTER
                            || (Integer) args[1] == GL20.GL_TEXTURE_MAG_FILTER)) {
                        filterWrites++;
                    }
                    if ("glGenerateMipmap".equals(method.getName())) {
                        mipmapGenerations++;
                    }
                    return glDefaultValue(method.getName(), args, method.getReturnType(), nextHandle);
                });
        Gdx.gl = gl;
        Gdx.gl20 = gl;
        Gdx.gl30 = gl;
        Gdx.graphics = (Graphics) Proxy.newProxyInstance(
                Graphics.class.getClassLoader(),
                new Class<?>[]{Graphics.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
        Gdx.files = (com.badlogic.gdx.Files) Proxy.newProxyInstance(
                com.badlogic.gdx.Files.class.getClassLoader(),
                new Class<?>[]{com.badlogic.gdx.Files.class},
                (proxy, method, args) -> {
                    if (args != null && args.length == 1
                            && args[0] instanceof String
                            && FileHandle.class.equals(method.getReturnType())) {
                        String path = (String) args[0];
                        if ("internal".equals(method.getName())
                                || "classpath".equals(method.getName())) {
                            return new FileHandle("src/main/resources").child(path);
                        }
                        return new FileHandle(path);
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    @After
    public void restoreLibGdx() {
        Gdx.app = previousApp;
        Gdx.gl = previousGl;
        Gdx.gl20 = previousGl20;
        Gdx.gl30 = previousGl30;
        Gdx.graphics = previousGraphics;
        Gdx.files = previousFiles;
    }

    @Test
    public void applyFilterUpdatesColorPagesAndExistingArrayOnly() throws Exception {
        try (FilterFixture fixture = new FilterFixture(true)) {
            // Borrowed atlases can expose region pages independently of the disposal-owner set.
            fixture.atlas.getTextures().remove(fixture.second);
            int before = filterWrites;
            Assert.assertSame(fixture.engine, fixture.engine.applyFilter(
                    Texture.TextureFilter.Nearest, Texture.TextureFilter.Linear));
            assertFilters(fixture.first, Texture.TextureFilter.Nearest, Texture.TextureFilter.Linear);
            assertFilters(fixture.second, Texture.TextureFilter.Nearest, Texture.TextureFilter.Linear);
            assertFilters(fixture.service.bundle("main").textureArray,
                    Texture.TextureFilter.Nearest, Texture.TextureFilter.Linear);
            assertFilters(fixture.normal, Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            assertFilters(fixture.other, Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            Assert.assertEquals("Two pages and one array, one pair of GL writes each", 6, filterWrites - before);
            Assert.assertEquals(0, mipmapGenerations);
        }
    }

    @Test
    public void applyFilterWithoutArrayDoesNotBuildOneAndPublicationResetsFilters() throws Exception {
        try (FilterFixture fixture = new FilterFixture(false)) {
            fixture.engine.applyFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
            assertFilters(fixture.first, Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
            assertFilters(fixture.second, Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
            Assert.assertNull(fixture.service.bundle("main"));

            fixture.service.loadBorrowed("main", fixture.atlas);
            assertFilters(fixture.first, Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            assertFilters(fixture.second, Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            fixture.service.loadBorrowed("main", fixture.otherAtlas);
            assertFilters(fixture.other, Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            fixture.installArray();
            assertFilters(fixture.service.bundle("main").textureArray,
                    Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            Assert.assertEquals(0, mipmapGenerations);
        }
    }

    @Test
    public void applyFilterRejectsAllInvalidFiltersBeforeAnyTextureMutation() throws Exception {
        try (FilterFixture fixture = new FilterFixture(true)) {
            int before = filterWrites;
            for (Texture.TextureFilter filter : Texture.TextureFilter.values()) {
                if (filter == Texture.TextureFilter.Nearest || filter == Texture.TextureFilter.Linear) {
                    continue;
                }
                Assert.assertThrows(IllegalArgumentException.class,
                        () -> fixture.engine.applyFilter(filter, Texture.TextureFilter.Nearest));
                Assert.assertThrows(IllegalArgumentException.class,
                        () -> fixture.engine.applyFilter(Texture.TextureFilter.Nearest, filter));
            }
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> fixture.engine.applyFilter(null, Texture.TextureFilter.Nearest));
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> fixture.engine.applyFilter(Texture.TextureFilter.Nearest, null));
            Assert.assertEquals(before, filterWrites);
            assertFilters(fixture.first, Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            assertFilters(fixture.service.bundle("main").textureArray,
                    Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            Assert.assertEquals(0, mipmapGenerations);
        }
    }

    @Test
    public void applyFilterRequiresReadyScenePublishedAtlasAndGlBeforeMutation() throws Exception {
        Assert.assertThrows(IllegalStateException.class, () -> new PixscapeEngine().applyFilter(
                Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest));
        try (FilterFixture fixture = new FilterFixture(true)) {
            int before = filterWrites;
            setEngineField(fixture.engine, "sceneLoaded", false);
            assertFilterUnavailable(fixture.engine);
            setEngineField(fixture.engine, "sceneLoaded", true);
            setEngineField(fixture.engine, "world", null);
            assertFilterUnavailable(fixture.engine);
            setEngineField(fixture.engine, "world", fixture.world);
            setEngineField(fixture.engine, "atlasRuntimeService", null);
            assertFilterUnavailable(fixture.engine);
            setEngineField(fixture.engine, "atlasRuntimeService", fixture.service);
            GL20 gl = Gdx.gl;
            try {
                Gdx.gl = null;
                assertFilterUnavailable(fixture.engine);
            } finally {
                Gdx.gl = gl;
            }
            fixture.service.unload("main");
            assertFilterUnavailable(fixture.engine);
            Assert.assertEquals(before, filterWrites);
            assertFilters(fixture.first, Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        }
    }

    private static void assertFilterUnavailable(PixscapeEngine engine) {
        Assert.assertThrows(IllegalStateException.class,
                () -> engine.applyFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest));
    }

    private static void assertFilters(GLTexture texture, Texture.TextureFilter min, Texture.TextureFilter mag) {
        Assert.assertEquals(min, texture.getMinFilter());
        Assert.assertEquals(mag, texture.getMagFilter());
    }

    private static void setEngineField(PixscapeEngine engine, String name, Object value) throws Exception {
        java.lang.reflect.Field field = PixscapeEngine.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(engine, value);
    }

    private static final class FilterFixture implements AutoCloseable {
        final PixscapeEngine engine = new PixscapeEngine();
        final World world = new World();
        final FilterAtlasService service = new FilterAtlasService();
        final Pixmap pixels = new Pixmap(2, 2, Pixmap.Format.RGBA8888);
        final Texture first = new Texture(pixels);
        final Texture second = new Texture(pixels);
        final Texture normal = new Texture(pixels);
        final Texture other = new Texture(pixels);
        final TextureAtlas atlas = new TextureAtlas();
        final TextureAtlas normals = new TextureAtlas();
        final TextureAtlas otherAtlas = new TextureAtlas();

        FilterFixture(boolean withArray) throws Exception {
            atlas.addRegion("first__a1", first, 0, 0, 2, 2);
            atlas.addRegion("second__a2", second, 0, 0, 2, 2);
            atlas.addRegion("shared__a3", first, 0, 0, 2, 2);
            normals.addRegion("normal__a1", normal, 0, 0, 2, 2);
            otherAtlas.addRegion("other__a4", other, 0, 0, 2, 2);
            service.loadBorrowed("main", atlas, new NormalMapAtlas("main", normals, atlas, false));
            service.loadBorrowed("other", otherAtlas);
            if (withArray) {
                installArray();
            }
            setEngineField(engine, "world", world);
            setEngineField(engine, "sceneLoaded", true);
            setEngineField(engine, "atlasRuntimeService", service);
        }

        void installArray() {
            service.install(new AtlasRuntimeService.TextureArrayBundle(
                    TextureArrayUploads.uploadBorrowed(Array.with(pixels)), new IntIntMap()));
        }

        @Override
        public void close() {
            service.unloadAll();
            atlas.getTextures().add(first);
            atlas.getTextures().add(second);
            atlas.dispose();
            normals.dispose();
            otherAtlas.dispose();
            pixels.dispose();
            world.dispose();
        }
    }

    private static final class FilterAtlasService extends AtlasRuntimeService {
        void install(TextureArrayBundle bundle) {
            bundles.put("main", bundle);
        }

        @Override
        public TextureArrayBundle getOrBuildBundle(String tag) {
            throw new AssertionError("Filtering must not build a texture array");
        }

        @Override
        public TextureArrayBundle rebuildBundle(String tag) {
            throw new AssertionError("Filtering must not rebuild a texture array");
        }
    }

    @Test
    public void disposingEngineReleasesOwnedTiledStorage() throws Exception {
        PixscapeEngine engine = new PixscapeEngine();
        java.lang.reflect.Field tiledField = PixscapeEngine.class.getDeclaredField("tiledState");
        tiledField.setAccessible(true);
        tiledField.set(engine, new TiledRenderState(10000));

        engine.dispose();

        Assert.assertNull("A retained engine must not retain retired scene geometry", tiledField.get(engine));
        engine.dispose();
        Assert.assertNull(tiledField.get(engine));
    }

    @Test
    public void engineHooksAndCustomSubmitPreserveRenderPhaseOrdering() {
        PixscapeEngine engine = new PixscapeEngine();
        List<String> events = new ArrayList<>();
        SubmitProbe probe = new SubmitProbe();
        engine.setPreRenderSystemCustomizer(builder ->
                builder.with(new CurrentFrameVfxProducer(engine, events)));
        engine.setPostRenderSystemCustomizer(builder ->
                builder.with(new PostRenderProbe(engine, events, probe)));
        engine.setRenderSubmitSystemSupplier(() -> new QueueSubmitProbe(engine, events, probe));

        try {
            engine.initEmptyRuntime();
            Assert.assertNull(engine.getWorld().getSystem(RenderSubmitSystem.class));

            int layerEntity = engine.getWorld().create();
            LayerComponent layer = engine.getWorld().getMapper(LayerComponent.class).create(layerEntity);
            layer.layerIndex = 0;
            int dirtyEntity = engine.getWorld().create();
            engine.getWorld().getSystem(DirtyTrackerSystem.class).material(dirtyEntity);

            engine.update(1f / 60f);
            engine.render();

            Assert.assertEquals(3, events.size());
            Assert.assertEquals("pre", events.get(0));
            Assert.assertEquals("submit", events.get(1));
            Assert.assertEquals("post", events.get(2));
            Assert.assertTrue(probe.sawExtractedCurrentFrameVfx);
            Assert.assertTrue(probe.sawDirtyBeforeFlush);
            Assert.assertTrue(probe.sawClearedDirtyAfterFlush);
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void preRenderReadsTheCurrentTintAndPostRenderChangesTheNextFrame() {
        PixscapeEngine engine = new PixscapeEngine();
        List<Integer> observed = new ArrayList<>();
        List<Float> submitted = new ArrayList<>();
        int[] spriteId = {-1};
        Runnable[] postRender = {null};
        engine.setPreRenderSystemCustomizer(builder -> builder.with(new BaseSystem() {
            @Override
            protected void processSystem() {
                observed.add(world.getMapper(TintComponent.class).get(spriteId[0]).rgba);
            }
        }));
        engine.setRenderSubmitSystemSupplier(() -> new BaseSystem() {
            @Override
            protected void processSystem() {
                FrameRenderQueue queue = engine.getFrameQueue();
                Assert.assertEquals(1, queue.size);
                Assert.assertEquals(RenderSourceDomain.SOURCE_ECS, queue.sourceDomain[0]);
                submitted.add(queue.colorPacked[0]);
            }
        });
        engine.setPostRenderSystemCustomizer(builder -> builder.with(new BaseSystem() {
            @Override
            protected void processSystem() {
                if (postRender[0] != null) {
                    postRender[0].run();
                }
            }
        }));
        try {
            engine.initEmptyRuntime();
            engine.resize(100, 100);
            engine.getCamera().position.set(0, 0, 0);
            World world = engine.getWorld();
            world.edit(world.create()).create(LayerComponent.class).layerIndex = 0;
            int id = world.create();
            var edit = world.edit(id);
            TransformComponent transform = edit.create(TransformComponent.class);
            transform.x = transform.y = -5;
            DimensionsComponent size = edit.create(DimensionsComponent.class);
            size.width = size.height = 10;
            edit.create(OrientedBoundsComponent.class);
            edit.create(AABBComponent.class);
            edit.create(EntityIndexComponent.class).layerIndex = 0;
            edit.create(VisibilityComponent.class).visible = true;
            edit.create(AssetRefComponent.class);
            edit.create(TintComponent.class);
            TextureRegionComponent region = edit.create(TextureRegionComponent.class);
            region.valid = true;
            region.u2 = region.v2 = 1;
            edit.create(RenderMaterialComponent.class).textureHandle = InternalTextures.whiteHandle();
            SpriteFacade sprite = engine.api().entities().requireEntityId(id).sprite();
            spriteId[0] = id;
            DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
            sprite.setTint(1, 0, 0, 1);
            engine.render();
            float x = engine.getFrameQueue().x1[0];
            float y = engine.getFrameQueue().y1[0];
            engine.render();
            Assert.assertEquals(0, dirty.coarseBits(id));

            sprite.setTint(0, 1, 0, 1);
            postRender[0] = () -> sprite.setTint(0, 0, 1, 1);
            engine.render();
            postRender[0] = null;
            Assert.assertEquals(1, dirty.colorEntities().size);
            engine.render();
            engine.render();

            Assert.assertEquals(List.of(0xff0000ff, 0xff0000ff, 0x00ff00ff, 0x0000ffff, 0x0000ffff), observed);
            Assert.assertEquals(List.of(Color.RED.toFloatBits(), Color.RED.toFloatBits(),
                    Color.GREEN.toFloatBits(), Color.BLUE.toFloatBits(), Color.BLUE.toFloatBits()), submitted);
            Assert.assertEquals(x, engine.getFrameQueue().x1[0], 0);
            Assert.assertEquals(y, engine.getFrameQueue().y1[0], 0);
            Assert.assertEquals(0, dirty.coarseBits(id));
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void legacyCustomizerRetainsPostRenderPlacement() {
        PixscapeEngine engine = new PixscapeEngine();
        SubmitProbe probe = new SubmitProbe();
        engine.setRenderSubmitSystemSupplier(() -> new QueueSubmitProbe(engine, null, probe));
        engine.setConfigurationCustomizer(builder ->
                builder.with(new LegacyPostRenderProbe(engine, probe)));

        try {
            engine.initEmptyRuntime();
            int entity = engine.getWorld().create();
            engine.getWorld().getSystem(DirtyTrackerSystem.class).material(entity);
            engine.render();

            Assert.assertTrue(probe.submitted);
            Assert.assertTrue(probe.legacyRanAfterSubmitAndFlush);
        } finally {
            engine.dispose();
        }
    }

    @Test
    public void submitSupplierCreatesFreshSystemForRebuiltWorld() {
        PixscapeEngine engine = new PixscapeEngine();
        List<QueueSubmitProbe> submitters = new ArrayList<>();
        List<World> publishedWorldsAtSupply = new ArrayList<>();
        SubmitProbe probe = new SubmitProbe();
        engine.setRenderSubmitSystemSupplier(() -> {
            publishedWorldsAtSupply.add(engine.getWorld());
            QueueSubmitProbe submitter = new QueueSubmitProbe(engine, null, probe);
            submitters.add(submitter);
            return submitter;
        });

        try {
            engine.initEmptyRuntime();
            World firstWorld = engine.getWorld();
            Assert.assertEquals(1, submitters.size());
            Assert.assertNull(publishedWorldsAtSupply.get(0));
            Assert.assertSame(firstWorld, submitters.get(0).initializedWorld);

            engine.rebuildWorldOnly(engine.config(), new FileHandle("."));
            World secondWorld = engine.getWorld();

            Assert.assertNotSame(firstWorld, secondWorld);
            Assert.assertEquals(2, submitters.size());
            Assert.assertNotSame(submitters.get(0), submitters.get(1));
            Assert.assertSame(firstWorld, publishedWorldsAtSupply.get(1));
            Assert.assertSame(secondWorld, submitters.get(1).initializedWorld);

            engine.setRenderSubmitSystemSupplier(null);
            engine.rebuildWorldOnly(engine.config(), new FileHandle("."));
            Assert.assertEquals(2, submitters.size());
            Assert.assertNotNull(engine.getWorld().getSystem(RenderSubmitSystem.class));
        } finally {
            engine.dispose();
        }
    }

    private static final class CurrentFrameVfxProducer extends BaseSystem {
        private final PixscapeEngine engine;
        private final List<String> events;

        CurrentFrameVfxProducer(PixscapeEngine engine, List<String> events) {
            this.engine = engine;
            this.events = events;
        }

        @Override
        protected void processSystem() {
            events.add("pre");
            Assert.assertTrue(engine.getLayerState().enabled[0]);
            VfxRenderState vfx = engine.getVfxState();
            vfx.addParticleQuad(
                    1, 0, BlendMode.ALPHA.id, 0, 0, 0, 0, 0,
                    0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f,
                    0f, 0f, 1f, 1f, 1f,
                    RenderRepeatFlags.NONE, -1, games.pixscape.runtime.render.VfxAdmission.Priority.EXPLICIT);
        }
    }

    private static final class QueueSubmitProbe extends BaseSystem {
        private final PixscapeEngine engine;
        private final List<String> events;
        private final SubmitProbe probe;
        private World initializedWorld;

        QueueSubmitProbe(PixscapeEngine engine, List<String> events, SubmitProbe probe) {
            this.engine = engine;
            this.events = events;
            this.probe = probe;
        }

        @Override
        protected void initialize() {
            initializedWorld = world;
        }

        @Override
        protected void processSystem() {
            if (events != null) events.add("submit");
            probe.submitted = true;
            FrameRenderQueue queue = engine.getFrameQueue();
            probe.sawExtractedCurrentFrameVfx = queue.size == 1
                    && queue.sourceDomain[0] == RenderSourceDomain.SOURCE_VFX;
            DirtyTrackerSystem dirty = world.getSystem(DirtyTrackerSystem.class);
            probe.sawDirtyBeforeFlush = dirty.materialEntities().size > 0;
        }
    }

    private static final class PostRenderProbe extends BaseSystem {
        private final PixscapeEngine engine;
        private final List<String> events;
        private final SubmitProbe probe;

        PostRenderProbe(PixscapeEngine engine, List<String> events, SubmitProbe probe) {
            this.engine = engine;
            this.events = events;
            this.probe = probe;
        }

        @Override
        protected void processSystem() {
            events.add("post");
            DirtyTrackerSystem dirty = engine.getWorld().getSystem(DirtyTrackerSystem.class);
            probe.sawClearedDirtyAfterFlush = dirty.materialEntities().size == 0;
        }
    }

    private static final class LegacyPostRenderProbe extends BaseSystem {
        private final PixscapeEngine engine;
        private final SubmitProbe probe;

        LegacyPostRenderProbe(PixscapeEngine engine, SubmitProbe probe) {
            this.engine = engine;
            this.probe = probe;
        }

        @Override
        protected void processSystem() {
            DirtyTrackerSystem dirty = engine.getWorld().getSystem(DirtyTrackerSystem.class);
            probe.legacyRanAfterSubmitAndFlush = probe.submitted
                    && dirty.materialEntities().size == 0;
        }
    }

    private static final class SubmitProbe {
        private boolean submitted;
        private boolean sawExtractedCurrentFrameVfx;
        private boolean sawDirtyBeforeFlush;
        private boolean sawClearedDirtyAfterFlush;
        private boolean legacyRanAfterSubmitAndFlush;
    }

    private static Object defaultValue(Class<?> type) {
        if (type == Boolean.TYPE) return false;
        if (type == Byte.TYPE) return (byte) 0;
        if (type == Short.TYPE) return (short) 0;
        if (type == Character.TYPE) return (char) 0;
        if (type == Integer.TYPE) return 0;
        if (type == Long.TYPE) return 0L;
        if (type == Float.TYPE) return 0f;
        if (type == Double.TYPE) return 0d;
        return null;
    }

    private static Object glDefaultValue(
            String methodName, Object[] args, Class<?> returnType, int[] nextHandle) {
        if ("glCreateShader".equals(methodName)
                || "glCreateProgram".equals(methodName)
                || "glGenTexture".equals(methodName)
                || "glGenBuffer".equals(methodName)
                || "glGenVertexArray".equals(methodName)) {
            return nextHandle[0]++;
        }
        if ("glGetShaderiv".equals(methodName) && args != null && args.length >= 3) {
            ((java.nio.IntBuffer) args[2]).put(0, 1);
            return null;
        }
        if ("glGetProgramiv".equals(methodName) && args != null && args.length >= 3) {
            int parameter = (Integer) args[1];
            int value = parameter == GL20.GL_LINK_STATUS
                    || parameter == GL20.GL_VALIDATE_STATUS ? 1 : 0;
            ((java.nio.IntBuffer) args[2]).put(0, value);
            return null;
        }
        if (methodName.startsWith("glGen") && args != null && args.length >= 2
                && args[1] instanceof java.nio.IntBuffer) {
            java.nio.IntBuffer handles = (java.nio.IntBuffer) args[1];
            int count = (Integer) args[0];
            for (int i = 0; i < count; i++) handles.put(i, nextHandle[0]++);
            return null;
        }
        if ("glCheckFramebufferStatus".equals(methodName)) {
            return GL20.GL_FRAMEBUFFER_COMPLETE;
        }
        return defaultValue(returnType);
    }
}
