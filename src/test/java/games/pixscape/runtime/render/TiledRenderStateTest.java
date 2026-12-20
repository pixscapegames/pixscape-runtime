package games.pixscape.runtime.render;

import games.pixscape.runtime.tiled.TileChunk;
import games.pixscape.runtime.tiled.TiledLayerData;
import org.junit.Assert;
import org.junit.Test;

public class TiledRenderStateTest {
    @Test
    public void preparedLayersCanAllEnterTheCameraTogether() throws Exception {
        TiledRenderState state = new TiledRenderState(8);
        state.registerRefs(7);
        var storage = TiledRenderState.class.getDeclaredField("visibleTileLayerPreparedOrder");
        storage.setAccessible(true);
        for (int i = 0; i < 7; i++) {
            state.prepareOrderForLayer(i, new TiledLayerData(1, 1, 16, 16, 1)).prepare(state);
        }
        Assert.assertEquals(0, state.getVisibleTileLayerCount());
        Object prepared = storage.get(state);
        for (int i = 0; i < 7; i++) {
            state.addVisibleRef(i);
            state.addPreparedLocalTileLayer(i, i, 0, 0, i, 1, state.orderForLayer(i));
        }
        Assert.assertSame(prepared, storage.get(state));
    }


    @Test
    public void runtimeGroupsKeepInterleavedFallbackRangesAndInvalidateOnlyTheirOwnOrder() {
        TiledRenderState state = new TiledRenderState(8);
        state.registerRefs(5);
        TiledRenderOrder orderA = state.prepareOrderForLayer(42, new TiledLayerData(1, 1, 16, 16, 1));
        TiledRenderOrder orderB = state.prepareOrderForLayer(43, new TiledLayerData(1, 1, 16, 16, 1));
        orderA.prepare(state);
        orderB.prepare(state);
        state.addVisibleRef(0);
        state.addPreparedLocalTileLayer(42, 3, 17, 99L, 0, 1, orderA);
        state.addVisibleRef(1);
        state.addPreparedLocalTileLayer(43, 3, 18, 100L, 1, 1, orderB);

        state.addVisibleRef(2);
        state.addVisibleRef(3);
        state.appendVisibleTileLayerRefs(42, 2, 2);

        assertLayerRefs(state, 42, 0, 2, 3);
        assertLayerRefs(state, 43, 1);
        Assert.assertFalse(orderA.isPrepared());
        Assert.assertNull(state.visibleTileLayerPreparedOrder(0));
        Assert.assertTrue(orderB.isPrepared());
        Assert.assertSame(orderB, state.visibleTileLayerPreparedOrder(1));

        state.addVisibleRef(4);
        state.appendVisibleTileLayerRefs(43, 4, 1);

        assertLayerRefs(state, 42, 0, 2, 3);
        assertLayerRefs(state, 43, 1, 4);
        Assert.assertEquals(2, state.getVisibleTileLayerCount());
        Assert.assertEquals(5, state.getVisibleRefCount());
        Assert.assertEquals(0, state.visibleLayerForEntity(42));
        Assert.assertEquals(1, state.visibleLayerForEntity(43));
        Assert.assertEquals(3, state.visibleTileLayerLayerIndex(0));
        Assert.assertEquals(3, state.visibleTileLayerLayerIndex(1));
        Assert.assertEquals(17, state.visibleTileLayerZIndex(0));
        Assert.assertEquals(18, state.visibleTileLayerZIndex(1));
        Assert.assertEquals(99L, state.visibleTileLayerLocalKey(0));
        Assert.assertEquals(100L, state.visibleTileLayerLocalKey(1));
        for (int ref : new int[]{0, 2, 3}) {
            Assert.assertEquals(42, state.entityForVisibleRef(ref));
        }
        for (int ref : new int[]{1, 4}) {
            Assert.assertEquals(43, state.entityForVisibleRef(ref));
        }
        Assert.assertFalse(orderB.isPrepared());
        Assert.assertNull(state.visibleTileLayerPreparedOrder(1));
    }

    @Test
    public void secondPublicationForSameLayerIsRejectedWithoutReplacingTheFirst() {
        TiledRenderState state = new TiledRenderState(4);
        state.registerRefs(2);
        state.addVisibleRef(0);
        state.addVisibleRef(1);
        TiledRenderOrder order = state.prepareOrderForLayer(42, new TiledLayerData(1, 1, 16, 16, 1));
        order.prepare(state);
        state.addPreparedLocalTileLayer(42, 3, 17, 99L, 0, 1, order);

        Assert.assertThrows(IllegalStateException.class,
                () -> state.addLocalTileLayer(42, 4, 18, 100L, 1, 1));
        Assert.assertThrows(IllegalStateException.class,
                () -> state.addPreparedLocalTileLayer(42, 4, 18, 100L, 1, 1, null));

        Assert.assertEquals(1, state.getVisibleTileLayerCount());
        Assert.assertEquals(0, state.visibleLayerForEntity(42));
        Assert.assertEquals(3, state.visibleTileLayerLayerIndex(0));
        Assert.assertEquals(17, state.visibleTileLayerZIndex(0));
        Assert.assertEquals(99L, state.visibleTileLayerLocalKey(0));
        Assert.assertSame(order, state.visibleTileLayerPreparedOrder(0));
        Assert.assertTrue(order.isPrepared());
        assertLayerRefs(state, 42, 0);
    }

    @Test
    public void contiguousAppendExtendsExistingGroupWithoutCopyingRefs() {
        TiledRenderState state = new TiledRenderState(4);
        state.registerRefs(2);
        state.addVisibleRef(0);
        TiledRenderOrder order = state.prepareOrderForLayer(42, new TiledLayerData(1, 1, 16, 16, 1));
        order.prepare(state);
        state.addPreparedLocalTileLayer(42, 3, 17, 99L, 0, 1, order);
        state.addVisibleRef(1);

        state.appendVisibleTileLayerRefs(42, 1, 1);

        Assert.assertEquals(1, state.getVisibleTileLayerCount());
        Assert.assertSame(state.getVisibleRefs(), state.visibleTileLayerRefs(0));
        Assert.assertNull(state.visibleTileLayerPreparedOrder(0));
        Assert.assertFalse(order.isPrepared());
        assertLayerRefs(state, 42, 0, 1);
        Assert.assertEquals(42, state.entityForVisibleRef(1));
    }

    @Test
    public void interleavedAppendsKeepOneGroupPerLayerAndReuseStorageAcrossFrames() {
        TiledRenderState state = new TiledRenderState(8);
        state.registerRefs(5);
        int[] extension = null;
        for (int frame = 0; frame < 3; frame++) {
            state.clearVisibleRefs();
            Assert.assertEquals(-1, state.visibleLayerForEntity(42));
            Assert.assertEquals(-1, state.visibleLayerForEntity(43));
            state.addVisibleRef(0);
            state.addLocalTileLayer(42, 3, 17, 99L, 0, 1);
            state.addVisibleRef(1);
            state.addLocalTileLayer(43, 4, 18, 100L, 1, 1);
            state.addVisibleRef(2);
            state.appendVisibleTileLayerRefs(42, 2, 1);
            state.addVisibleRef(3);
            state.appendVisibleTileLayerRefs(43, 3, 1);
            state.addVisibleRef(4);
            state.appendVisibleTileLayerRefs(42, 4, 1);

            Assert.assertEquals(2, state.getVisibleTileLayerCount());
            Assert.assertEquals(5, state.getVisibleRefCount());
            assertLayerRefs(state, 42, 0, 2, 4);
            assertLayerRefs(state, 43, 1, 3);
            Assert.assertEquals(99L, state.visibleTileLayerLocalKey(0));
            Assert.assertEquals(100L, state.visibleTileLayerLocalKey(1));
            Assert.assertEquals(42, state.entityForVisibleRef(2));
            Assert.assertEquals(43, state.entityForVisibleRef(3));
            if (extension != null) {
                Assert.assertSame(extension, state.visibleTileLayerRefs(0));
            }
            extension = state.visibleTileLayerRefs(0);
        }
        state.clearVisibleRefs();
        state.addVisibleRef(4);
        state.addLocalTileLayer(99, 0, 0, 1L, 0, 1);
        Assert.assertSame(state.getVisibleRefs(), state.visibleTileLayerRefs(0));
        assertLayerRefs(state, 99, 4);
        Assert.assertEquals(-1, state.visibleLayerForEntity(42));
    }

    @Test
    public void appendRejectsMissingLayerAndInvalidRangeWithoutChangingPublication() {
        TiledRenderState state = new TiledRenderState(4);
        state.registerRefs(2);
        state.addVisibleRef(0);
        state.addLocalTileLayer(42, 0, 0, 1L, 0, 1);

        Assert.assertThrows(IllegalStateException.class, () -> state.appendVisibleTileLayerRefs(99, 0, 1));
        Assert.assertThrows(IllegalArgumentException.class, () -> state.appendVisibleTileLayerRefs(42, 1, 1));
        Assert.assertThrows(IllegalArgumentException.class, () -> state.appendVisibleTileLayerRefs(42, 0, 0));
        assertLayerRefs(state, 42, 0);
        Assert.assertEquals(1, state.getVisibleTileLayerCount());
    }

    private static void assertLayerRefs(TiledRenderState state, int entityId, int... refs) {
        int group = state.visibleLayerForEntity(entityId);
        Assert.assertTrue(group >= 0);
        int start = state.visibleTileLayerRefStart(group);
        Assert.assertArrayEquals(refs, java.util.Arrays.copyOfRange(
                state.visibleTileLayerRefs(group), start, start + state.visibleTileLayerRefCount(group)));
    }

    @Test
    public void initialCapacityAllocatesVisibleRefsAndColumns() {
        TiledRenderState state = new TiledRenderState(4);

        Assert.assertEquals(4, state.getCapacity());
        Assert.assertEquals(0, state.getVisibleRefCount());
        Assert.assertEquals(0, state.getRefCount());
        Assert.assertNotNull(state.getVisibleRefs());
        Assert.assertNotNull(state.textureHandle);
        Assert.assertNotNull(state.sortKey);
        Assert.assertNotNull(state.x1);
        Assert.assertNotNull(state.repeatFlags);
        Assert.assertEquals(4, state.getVisibleRefs().length);
        Assert.assertEquals(4, state.textureHandle.length);
        Assert.assertEquals(4, state.sortKey.length);
    }

    @Test
    public void clearVisibleRefsKeepsExistingArrays() {
        TiledRenderState state = new TiledRenderState(4);
        int refA = state.registerRef();
        int refB = state.registerRef();
        state.addVisibleRef(refA);
        state.addVisibleRef(refB);
        int[] visibleBefore = state.getVisibleRefs();
        int[] textureBefore = state.textureHandle;

        state.clearVisibleRefs();

        Assert.assertSame(visibleBefore, state.getVisibleRefs());
        Assert.assertSame(textureBefore, state.textureHandle);
        Assert.assertEquals(0, state.getVisibleRefCount());
        Assert.assertEquals(2, state.getRefCount());
    }

    @Test
    public void addVisibleRefPreservesInsertionOrder() {
        TiledRenderState state = new TiledRenderState(4);

        state.addVisibleRef(3);
        state.addVisibleRef(1);
        state.addVisibleRef(2);

        Assert.assertEquals(3, state.getVisibleRefCount());
        Assert.assertEquals(3, state.getVisibleRefs()[0]);
        Assert.assertEquals(1, state.getVisibleRefs()[1]);
        Assert.assertEquals(2, state.getVisibleRefs()[2]);
    }

    @Test
    public void visibleMapGroupKeepsDerivedIdentityOrderAndContiguousRefRange() {
        TiledRenderState state = new TiledRenderState(4);
        int refStart = state.registerRefs(2);
        state.addVisibleRef(refStart);
        state.addVisibleRef(refStart + 1);

        state.addLocalTileLayer(42, 3, 17, 99L, 0, 2);

        Assert.assertEquals(1, state.getVisibleTileLayerCount());
        Assert.assertEquals(42, state.visibleTileLayerEntityId(0));
        Assert.assertEquals(3, state.visibleTileLayerLayerIndex(0));
        Assert.assertEquals(17, state.visibleTileLayerZIndex(0));
        Assert.assertEquals(99L, state.visibleTileLayerLocalKey(0));
        Assert.assertEquals(0, state.visibleTileLayerRefStart(0));
        Assert.assertEquals(2, state.visibleTileLayerRefCount(0));

        state.clearVisibleRefs();
        Assert.assertEquals(0, state.getVisibleTileLayerCount());
    }

    @Test(expected = IllegalArgumentException.class)
    public void visibleMapGroupRejectsRangeOutsidePublishedRefs() {
        TiledRenderState state = new TiledRenderState(4);
        state.addLocalTileLayer(42, 0, 0, 0L, 0, 1);
    }

    @Test
    public void ensureCapacityPreservesVisibleRefsAndRenderData() {
        TiledRenderState state = new TiledRenderState(2);
        int refA = state.registerRef();
        int refB = state.registerRef();
        state.addVisibleRef(refA);
        state.addVisibleRef(refB);
        writeRenderData(state, refA, 10);
        writeRenderData(state, refB, 20);

        state.ensureCapacity(5);

        Assert.assertTrue(state.getCapacity() >= 5);
        Assert.assertEquals(2, state.getVisibleRefCount());
        Assert.assertEquals(refA, state.getVisibleRefs()[0]);
        Assert.assertEquals(refB, state.getVisibleRefs()[1]);
        Assert.assertEquals(2, state.getRefCount());
        assertRenderData(state, refA, 10);
        assertRenderData(state, refB, 20);
    }

    @Test
    public void setRenderDataForRefWritesAllDrawReadyFields() {
        TiledRenderState state = new TiledRenderState(2);
        int ref = state.registerRef();

        writeRenderData(state, ref, 40);

        Assert.assertTrue(state.isRenderableRef(ref));
        assertRenderData(state, ref, 40);
    }

    @Test
    public void clearVisibleRefsDoesNotWipeRenderData() {
        TiledRenderState state = new TiledRenderState(2);
        int ref = state.registerRef();
        state.addVisibleRef(ref);
        writeRenderData(state, ref, 50);

        state.clearVisibleRefs();

        Assert.assertEquals(0, state.getVisibleRefCount());
        Assert.assertTrue(state.isRenderableRef(ref));
        assertRenderData(state, ref, 50);
    }

    @Test
    public void registerRefsCreatesDenseStableRefs() {
        TiledRenderState state = new TiledRenderState(2);

        int refStart = state.registerRefs(3);

        Assert.assertEquals(0, refStart);
        Assert.assertEquals(3, state.getRefCount());
        Assert.assertTrue(state.getCapacity() >= 3);
    }

    @Test
    public void tiledMapResolvesTileToRenderRef() {
        TiledRenderState state = new TiledRenderState(2);
        TiledLayerData map = new TiledLayerData(2, 2, 16, 16, 2);
        TileChunk chunk = map.getChunk(0, 0);
        int refStart = state.registerRefs(chunk.cellCount());
        chunk.renderRefStartIndex = refStart;
        chunk.renderRefCount = chunk.cellCount();

        int tiledRenderRef = map.tiledRenderRefForTile(1, 1);

        Assert.assertEquals(refStart + 3, tiledRenderRef);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidCapacity() {
        new TiledRenderState(0);
    }

    private static void writeRenderData(TiledRenderState state, int ref, int base) {
        state.setLocalRenderDataForRef(
                ref,
                base + 1,
                base + 2,
                base + 3,
                base + 4,
                base + 5,
                base + 6,
                base + 7L,
                base + 0.1f,
                base + 0.2f,
                base + 0.3f,
                base + 0.4f,
                base + 0.5f,
                base + 0.6f,
                base + 0.7f,
                base + 0.8f,
                base + 0.9f,
                base + 1.1f,
                base + 1.2f,
                base + 1.3f,
                base + 1.4f,
                base + 1.5f,
                RenderRepeatFlags.REPEAT_X
        );
    }

    private static void assertRenderData(TiledRenderState state, int ref, int base) {
        Assert.assertEquals(base + 1, state.textureHandle[ref]);
        Assert.assertEquals(base + 2, state.shader[ref]);
        Assert.assertEquals(base + 3, state.blend[ref]);
        Assert.assertEquals(base + 4, state.layerIndex[ref]);
        Assert.assertEquals(base + 5, state.paramsId[ref]);
        Assert.assertEquals(base + 6, state.customParamsId[ref]);
        Assert.assertEquals(base + 7L, state.sortKey[ref]);
        Assert.assertEquals(base + 0.1f, state.x1[ref], 0f);
        Assert.assertEquals(base + 0.2f, state.y1[ref], 0f);
        Assert.assertEquals(base + 0.3f, state.x2[ref], 0f);
        Assert.assertEquals(base + 0.4f, state.y2[ref], 0f);
        Assert.assertEquals(base + 0.5f, state.x3[ref], 0f);
        Assert.assertEquals(base + 0.6f, state.y3[ref], 0f);
        Assert.assertEquals(base + 0.7f, state.x4[ref], 0f);
        Assert.assertEquals(base + 0.8f, state.y4[ref], 0f);
        Assert.assertEquals(base + 0.9f, state.u1[ref], 0f);
        Assert.assertEquals(base + 1.1f, state.v1[ref], 0f);
        Assert.assertEquals(base + 1.2f, state.u2[ref], 0f);
        Assert.assertEquals(base + 1.3f, state.v2[ref], 0f);
        Assert.assertEquals(base + 1.4f, state.colorPacked[ref], 0f);
        Assert.assertEquals(base + 1.5f, state.alpha[ref], 0f);
        Assert.assertEquals(RenderRepeatFlags.REPEAT_X, state.repeatFlags[ref]);
    }
}
