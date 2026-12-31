package games.pixscape.runtime.system;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.IntArray;
import games.pixscape.runtime.HeadlessGl;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.light.ConeLightComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.lighting.SpriteSurfaceSupport;
import org.junit.*;

import java.lang.reflect.Field;
import java.util.Arrays;

public class RenderSpriteDirtyUnionTest {
    @Rule
    public final HeadlessGl gl = new HeadlessGl();
    private World world;
    private DirtyTrackerSystem dirty;
    private RenderSpriteSyncSystem sync;
    private UpdateWorldGeometrySystem geometry;
    private DynamicEntityRenderState state;
    private IntArray work;
    private static final int ALL = DirtyBits.GEOMETRY | DirtyBits.MATERIAL | DirtyBits.COLOR
            | DirtyBits.ORDER | DirtyBits.LAYER;

    @Before
    public void setup() throws Exception {
        state = new DynamicEntityRenderState(4);
        dirty = new DirtyTrackerSystem(16);
        geometry = new UpdateWorldGeometrySystem();
        sync = new RenderSpriteSyncSystem(state);
        world = new World(new WorldConfigurationBuilder().with(dirty, geometry, sync).build());
        Field field = RenderSpriteSyncSystem.class.getDeclaredField("work");
        field.setAccessible(true);
        work = (IntArray) field.get(sync);
    }

    @After
    public void teardown() {
        if (world != null) world.dispose();
    }

    @Test
    public void dirtyRemovalCannotResurrectReleasedSlot() {
        int id = sprite();
        world.process();
        Assert.assertEquals(1, state.activeCount);
        dirty.material(id);
        world.edit(id).remove(VisibilityComponent.class);
        world.process();
        Assert.assertEquals(DynamicEntityRenderState.NO_SLOT, state.renderSlotForEntity(id));
        Assert.assertEquals(0, state.activeCount);
    }

    @Test
    public void noDirtySkipsWorkAndSingleCategoriesRemainAvailableToConsumers() {
        int e = sprite();
        world.process();
        dirty.clearFrame();
        float[] before = record(e);
        for (int mask : new int[]{0, DirtyBits.GEOMETRY, DirtyBits.MATERIAL, DirtyBits.COLOR,
                DirtyBits.ORDER, DirtyBits.LAYER, DirtyBits.GEOMETRY | DirtyBits.ORDER, ALL}) {
            dirty.clearFrame();
            dirty.mark(e, mask);
            sync.prepareRuntimeAvailability();
            assertWork(mask == 0 ? new int[0] : new int[]{e});
            Assert.assertEquals(mask, dirty.coarseBits(e));
            Assert.assertArrayEquals(before, record(e), 0f);
            assertTicketsMatch(e);
        }
    }

    @Test
    public void repeatedColorWritesShareOneTicketUntilFlush() {
        int a = sprite(), b = sprite();
        world.process();
        dirty.clearFrame();

        dirty.color(b);
        dirty.mark(a, ALL);
        dirty.color(a);
        dirty.color(b);
        world.process();
        assertWork(a, b);
        Assert.assertEquals(2, dirty.colorEntities().size);
        Assert.assertEquals(ALL, dirty.packedBits(a));
        Assert.assertEquals(DirtyBits.COLOR, dirty.packedBits(b));
        assertTicketsMatch(a);
        assertTicketsMatch(b);

        dirty.clearFrame();
        world.process();
        assertWork();
        Assert.assertEquals(0, dirty.colorEntities().size);
    }

    @Test
    public void firstAppearanceOrderAndFullStateArePreservedForOverlappingCategories() {
        int a = sprite(), b = sprite(), c = sprite(), d = sprite();
        world.process();
        dirty.clearFrame();
        // Category priority wins over the chronological order in which marks are issued.
        dirty.material(c);
        dirty.order(d);
        dirty.geometry(b, GeometryDirty.ALL);
        dirty.geometry(a, GeometryDirty.ALL);
        dirty.color(c);
        dirty.material(a);
        dirty.order(b);
        dirty.layer(d);
        dirty.layer(a);
        sync.prepareRuntimeAvailability();
        assertWork(b, a, c, d);
        dirty.clearFrame();

        TransformComponent transform = world.getMapper(TransformComponent.class).get(a);
        transform.x = 11f;
        transform.y = 13f;
        world.getMapper(DimensionsComponent.class).get(a).height = 20f;
        TextureRegionComponent uv = world.getMapper(TextureRegionComponent.class).get(a);
        uv.u1 = .1f;
        uv.v1 = .2f;
        uv.u2 = .7f;
        uv.v2 = .8f;
        RenderMaterialComponent material = world.getMapper(RenderMaterialComponent.class).get(a);
        material.textureHandle = 42;
        material.shaderIdx = 3;
        material.blendModeId = BlendMode.ALPHA.id;
        world.getMapper(TintComponent.class).create(a).rgba = 0x336699CC;
        EntityIndexComponent index = world.getMapper(EntityIndexComponent.class).get(a);
        index.layerIndex = 3;
        index.zIndex = 17;
        dirty.geometry(a, GeometryDirty.ALL);
        dirty.mark(a, ALL);
        geometry.prepareRuntimeAvailability();
        Assert.assertEquals(0, dirty.geomSub(a));
        Assert.assertEquals(ALL, dirty.coarseBits(a));
        sync.prepareRuntimeAvailability();
        assertWork(a);
        int s = state.renderSlotForEntity(a);
        Assert.assertArrayEquals(new float[]{11, 13, 11, 33, 21, 33, 21, 13, .1f, .2f, .7f, .8f}, geometryAndUv(s), .0001f);
        Assert.assertEquals(42, state.textureHandle[s]);
        Assert.assertEquals(3, state.shader[s]);
        Assert.assertEquals(BlendMode.ALPHA.id, state.blend[s]);
        Assert.assertEquals(Color.toFloatBits(.2f, .4f, .6f, .8f), state.colorPacked[s], 0f);
        Assert.assertEquals(.8f, state.a[s], .0001f);
        Assert.assertEquals(3, state.layerIndex[s]);
        Assert.assertEquals(17, state.z[s]);
        Assert.assertEquals(a, state.runtimeOrder[s]);
        Assert.assertEquals(SortKey64.packLocalForBlend(3, BlendMode.ALPHA.id, 3, 17, a), state.sortKey[s]);
        Assert.assertEquals(ALL, dirty.coarseBits(a));
        assertTicketsMatch(a);
    }

    @Test
    public void consumedEarlierCategoriesDoNotSuppressRemainingWork() {
        int a = sprite(), b = sprite();
        world.process();
        dirty.clearFrame();
        dirty.mark(a, ALL);
        dirty.mark(b, ALL);
        dirty.consumeMask(DirtyBits.GEOMETRY | DirtyBits.MATERIAL, e -> {
        });
        assertTicketsMatch(a);
        assertTicketsMatch(b);
        sync.prepareRuntimeAvailability();
        assertWork(a, b);
        Assert.assertEquals(DirtyBits.COLOR | DirtyBits.ORDER | DirtyBits.LAYER, dirty.coarseBits(a));
        dirty.consume(DirtyBits.COLOR, e -> {
        });
        dirty.geometry(b, GeometryDirty.POSITION);
        sync.prepareRuntimeAvailability();
        assertWork(b, a);
        assertTicketsMatch(a);
        assertTicketsMatch(b);
        dirty.consumeMask(ALL, e -> {
        });
        sync.prepareRuntimeAvailability();
        assertWork();
    }

    @Test
    public void deletionDenseMoveAndReusedEntityReceiveOneCompleteRecord() {
        int a = sprite(), b = sprite(), c = sprite();
        world.process();
        dirty.clearFrame();
        int removedSlot = state.renderSlotForEntity(b);
        float[] survivor = record(c);
        long survivorKey = state.sortKey[state.renderSlotForEntity(c)];
        dirty.mark(b, ALL);
        world.delete(b);
        world.process();
        Assert.assertEquals(DynamicEntityRenderState.NO_SLOT, state.renderSlotForEntity(b));
        Assert.assertEquals(removedSlot, state.renderSlotForEntity(c));
        Assert.assertArrayEquals(survivor, record(c), 0f);
        Assert.assertEquals(survivorKey, state.sortKey[state.renderSlotForEntity(c)]);
        assertTicketsMatch(b);
        int replacement = sprite();
        Assert.assertEquals("Artemis must exercise entity-id reuse", b, replacement);
        world.getMapper(RenderMaterialComponent.class).get(replacement).textureHandle = 99;
        world.getMapper(EntityIndexComponent.class).get(replacement).layerIndex = 2;
        world.process();
        assertWork(replacement);
        int s = state.renderSlotForEntity(replacement);
        Assert.assertEquals(99, state.textureHandle[s]);
        Assert.assertEquals(2, state.layerIndex[s]);
        Assert.assertEquals(3, state.activeCount);
        Assert.assertEquals(a, state.entityIdForSlot(state.renderSlotForEntity(a)));
        Assert.assertArrayEquals(new float[]{-5, -5, -5, 5, 5, 5, 5, -5, 0, 0, 1, 1}, geometryAndUv(s), 0f);
        dirty.clearEntity(replacement);
        sync.prepareRuntimeAvailability();
        assertWork();
    }

    @Test
    public void animatedFlippedSpriteAndLightsRetainTheirRenderData() {
        int animated = sprite(), point = sprite(), cone = sprite();
        world.getMapper(AnimationComponent.class).create(animated);
        RenderRepeatComponent repeat = world.getMapper(RenderRepeatComponent.class).create(animated);
        repeat.repeatX = true;
        repeat.repeatY = true;
        world.getMapper(TransformComponent.class).get(animated).scaleX = -1f;
        PointLightComponent light = world.getMapper(PointLightComponent.class).create(point);
        light.r = .2f;
        light.g = .4f;
        light.b = .6f;
        light.intensity = .5f;
        world.getMapper(ConeLightComponent.class).create(cone).intensity = .25f;
        world.process();
        assertWork(animated, point, cone);
        int s = state.renderSlotForEntity(animated), p = state.renderSlotForEntity(point), c = state.renderSlotForEntity(cone);
        Assert.assertEquals(1f, state.u1[s], 0f);
        Assert.assertEquals(0f, state.u2[s], 0f);
        Assert.assertEquals(RenderRepeatFlags.NONE, state.repeatFlags[s]);
        Assert.assertEquals(InternalTextures.whiteHandle(), state.textureHandle[p]);
        Assert.assertEquals(InternalTextures.whiteHandle(), state.textureHandle[c]);
        Assert.assertEquals(Color.toFloatBits(.2f, .4f, .6f, 1f), state.colorPacked[p], 0f);
        Assert.assertEquals(1f, state.a[c], 0f);
        Assert.assertEquals(0f, state.u1[p], 0f);
        Assert.assertEquals(1f, state.u2[p], 0f);
        float[] pointBefore = record(point), coneBefore = record(cone);
        dirty.clearFrame();
        dirty.mark(point, ALL);
        dirty.mark(cone, ALL);
        sync.prepareRuntimeAvailability();
        assertWork(point, cone);
        Assert.assertArrayEquals(pointBefore, record(point), 0f);
        Assert.assertArrayEquals(coneBefore, record(cone), 0f);
        for (float intensity : new float[]{0f, .25f, 1f, 3f, 10f}) {
            light.intensity = intensity;
            world.getMapper(ConeLightComponent.class).get(cone).intensity = intensity;
            dirty.clearFrame();
            dirty.color(point);
            dirty.color(cone);
            sync.prepareRuntimeAvailability();
            Assert.assertEquals(Color.toFloatBits(.2f, .4f, .6f, 1f), state.colorPacked[p], 0f);
            Assert.assertEquals(Color.WHITE.toFloatBits(), state.colorPacked[c], 0f);
        }
    }

    @Test
    public void requestedFlipComposesOnceWithBaseUvsScaleRepeatAndDeformation() throws Exception {
        int e = sprite();
        world.getMapper(AssetRefComponent.class).create(e);
        world.getMapper(TintComponent.class).create(e);
        games.pixscape.runtime.engine.PixscapeEngine engine = new games.pixscape.runtime.engine.PixscapeEngine();
        Field engineWorld = engine.getClass().getDeclaredField("world");
        engineWorld.setAccessible(true);
        engineWorld.set(engine, world);
        world.process();
        games.pixscape.runtime.api.SpriteFacade visual = engine.api().entities().ofEntityId(e).sprite();
        TransformComponent transform = world.getMapper(TransformComponent.class).get(e);
        TextureRegionComponent uv = world.getMapper(TextureRegionComponent.class).get(e);
        // AnimationSystem supplies the clip orientation in the base region.
        uv.u1 = .8f;
        uv.u2 = .2f;
        uv.v1 = .1f;
        uv.v2 = .9f;
        transform.scaleX = -2f;
        transform.originX = 3f;
        transform.originY = 7f;
        visual.setRepeat(true, true);
        dirty.geometry(e, GeometryDirty.ALL);
        world.process();
        int slot = state.renderSlotForEntity(e);
        float[] before = Arrays.copyOf(geometryAndUv(slot), 8);
        for (int mask = 0; mask < 4; mask++) {
            visual.setFlip((mask & 1) != 0, (mask & 2) != 0);
            sync.prepareRuntimeAvailability();
            Assert.assertArrayEquals(before, Arrays.copyOf(geometryAndUv(slot), 8), 0f);
            Assert.assertEquals((mask & 1) == 0 ? .2f : .8f, state.u1[slot], 0f);
            Assert.assertEquals((mask & 2) == 0 ? .1f : .9f, state.v1[slot], 0f);
            Assert.assertNotEquals(RenderRepeatFlags.NONE, state.repeatFlags[slot]);
            float[] rendered = record(e);
            dirty.clearFrame();
            visual.setFlip((mask & 1) != 0, (mask & 2) != 0);
            sync.prepareRuntimeAvailability();
            assertWork();
            Assert.assertArrayEquals(rendered, record(e), 0f);
        }
        visual.setRepeat(false, false);
        world.getMapper(QuadDeformComponent.class).create(e).trX = 4;
        transform.rotationRad = .54f;
        dirty.geometry(e, GeometryDirty.ALL);
        world.process();
        before = Arrays.copyOf(geometryAndUv(slot), 8);
        visual.setFlip(false, false);
        sync.prepareRuntimeAvailability();
        Assert.assertArrayEquals(before, Arrays.copyOf(geometryAndUv(slot), 8), 0f);
        Assert.assertEquals(.8f, uv.u1, 0f);
        Assert.assertEquals(.1f, uv.v1, 0f);
    }

    @Test
    public void stabilizedWorkBufferIsReused() {
        int e = sprite();
        world.process();
        dirty.clearFrame();
        dirty.mark(e, ALL);
        sync.prepareRuntimeAvailability();
        int[] backing = work.items;
        for (int i = 0; i < 100; i++) sync.prepareRuntimeAvailability();
        Assert.assertSame(backing, work.items);
        assertWork(e);
    }

    private int sprite() {
        int e = world.create();
        TransformComponent t = world.getMapper(TransformComponent.class).create(e);
        t.x = t.y = -5f;
        DimensionsComponent d = world.getMapper(DimensionsComponent.class).create(e);
        d.width = d.height = 10f;
        world.getMapper(OrientedBoundsComponent.class).create(e);
        world.getMapper(AABBComponent.class).create(e);
        world.getMapper(EntityIndexComponent.class).create(e);
        world.getMapper(VisibilityComponent.class).create(e);
        TextureRegionComponent uv = world.getMapper(TextureRegionComponent.class).create(e);
        uv.valid = true;
        uv.u2 = uv.v2 = 1f;
        world.getMapper(RenderMaterialComponent.class).create(e).textureHandle = 7;
        return e;
    }

    private void assertWork(int... expected) {
        Assert.assertArrayEquals(expected, Arrays.copyOf(work.items, work.size));
    }

    private void assertTicketsMatch(int e) {
        IntArray[] lists = {dirty.geometryEntities(), dirty.materialEntities(), dirty.colorEntities(), dirty.orderEntities(), dirty.layerEntities()};
        int[] bits = {DirtyBits.GEOMETRY, DirtyBits.MATERIAL, DirtyBits.COLOR, DirtyBits.ORDER, DirtyBits.LAYER};
        for (int i = 0; i < bits.length; i++)
            Assert.assertEquals((dirty.coarseBits(e) & bits[i]) != 0, lists[i].contains(e));
    }

    private float[] geometryAndUv(int s) {
        return new float[]{state.x1[s], state.y1[s], state.x2[s], state.y2[s], state.x3[s], state.y3[s], state.x4[s], state.y4[s], state.u1[s], state.v1[s], state.u2[s], state.v2[s]};
    }

    private float[] record(int e) {
        int s = state.renderSlotForEntity(e);
        float[] result = Arrays.copyOf(geometryAndUv(s), 20);
        result[12] = state.textureHandle[s];
        result[13] = state.shader[s];
        result[14] = state.blend[s];
        result[15] = state.colorPacked[s];
        result[16] = state.a[s];
        result[17] = state.layerIndex[s];
        result[18] = state.z[s];
        result[19] = state.repeatFlags[s];
        return result;
    }

    @Test
    public void defaultSheetsFollowCornerPublicationEvenAcrossDisabledLightingAndSlotReuse() {
        for (int visit = 0; visit < 2; visit++) {
            world.dispose();
            FrameRenderQueue queue = new FrameRenderQueue(4);
            queue.setLightingEnabled(true);
            state = new DynamicEntityRenderState(4);
            dirty = new DirtyTrackerSystem(16);
            sync = new RenderSpriteSyncSystem(state);
            LightingGeometrySystem lights = new LightingGeometrySystem(state, new TiledRenderState(4), queue,
                    new LayerStateSOA(1));
            world = new World(new WorldConfigurationBuilder().with(dirty, new UpdateWorldGeometrySystem(),
                    sync, lights).build());
            int peer = sprite(), e = sprite();
            assertSheet(queue, e);
            assertSheet(queue, e);
            world.delete(peer);
            assertSheet(queue, e);
            Assert.assertEquals(0, state.renderSlotForEntity(e));

            queue.setLightingEnabled(false);
            TransformComponent transform = world.getMapper(TransformComponent.class).get(e);
            transform.x += 121;
            transform.scaleX = -1;
            world.getMapper(DimensionsComponent.class).get(e).height = 23;
            world.getMapper(QuadDeformComponent.class).create(e).blY = 3;
            dirty.geometry(e, GeometryDirty.ALL);
            world.process();
            dirty.clearFrame();
            queue.setLightingEnabled(true);
            assertSheet(queue, e);

            SurfaceLightingComponent surface = world.getMapper(SurfaceLightingComponent.class).create(e);
            surface.anchorU = .25f;
            surface.altitude = 2;
            assertSheet(queue, e);
            surface.anchorV = .5f;
            surface.directionX = 2;
            assertSheet(queue, e);
            world.edit(e).remove(SurfaceLightingComponent.class);
            assertSheet(queue, e);
            queue.lighting.entities.remove(e);
            assertSheet(queue, e);

            world.delete(e);
            world.process();
            dirty.clearFrame();
            int first = sprite(), second = sprite();
            Assert.assertTrue(e == first || e == second);
            assertSheet(queue, e);
        }
    }

    @Test
    public void defaultSheetFollowsItsParentWithoutASeparateChildEdit() {
        world.dispose();
        FrameRenderQueue queue = new FrameRenderQueue(4);
        queue.setLightingEnabled(true);
        dirty = new DirtyTrackerSystem(16);
        state = new DynamicEntityRenderState(4);
        world = new World(new WorldConfigurationBuilder().with(dirty, new GameObjectHierarchySystem(16),
                new UpdateWorldGeometrySystem(), new RenderSpriteSyncSystem(state),
                new LightingGeometrySystem(state, new TiledRenderState(4), queue, new LayerStateSOA(1))).build());
        games.pixscape.runtime.service.IdentityRegistry ids = new games.pixscape.runtime.service.IdentityRegistry();
        games.pixscape.runtime.loading.SceneMetaRuntime meta = new games.pixscape.runtime.loading.SceneMetaRuntime();
        meta.nextEntityStableId = 3;
        ids.bind(world, meta);
        try {
            int root = world.create();
            world.getMapper(PixscapeIdentityComponent.class).create(root).stableId = 1;
            world.getMapper(GameObjectComponent.class).create(root);
            world.getMapper(EntityIndexComponent.class).create(root);
            TransformComponent transform = world.getMapper(TransformComponent.class).create(root);
            int child = sprite();
            world.getMapper(PixscapeIdentityComponent.class).create(child).stableId = 2;
            world.getMapper(GameObjectMemberComponent.class).create(child).parentStableId = 1;
            assertSheet(queue, child);
            float original = queue.lighting.entities.get(child).vertices[0];
            transform.x = 33;
            transform.rotationRad = .61f;
            dirty.geometry(root, GeometryDirty.ALL);
            assertSheet(queue, child);
            Assert.assertNotEquals(original, queue.lighting.entities.get(child).vertices[0], 0);
        } finally {
            ids.bind(null, null);
        }
    }

    private void assertSheet(FrameRenderQueue queue, int e) {
        world.process();
        dirty.clearFrame();
        int slot = state.renderSlotForEntity(e);
        float[] corners = {state.x1[slot], state.y1[slot], state.x2[slot], state.y2[slot],
                state.x3[slot], state.y3[slot], state.x4[slot], state.y4[slot]};
        SurfaceLightingComponent a = world.getMapper(SurfaceLightingComponent.class).getSafe(e, null);
        float[] expected = new float[48];
        SpriteSurfaceSupport.sheet(expected, corners, a == null ? .5f : a.anchorU, a == null ? 0 : a.anchorV,
                a == null ? 0 : a.altitude, a == null ? 1 : a.directionX, a == null ? -1 : a.directionY);
        float[] actual = queue.lighting.entities.get(e).vertices;
        for (int i = 0; i < expected.length; i++) {
            Assert.assertEquals("float " + i, Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]));
        }
    }
}
