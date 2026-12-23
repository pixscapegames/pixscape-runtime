package games.pixscape.runtime.loading;

import games.pixscape.runtime.render.*;
import org.junit.Assert;
import org.junit.Test;

public class WorldConfigFactoryFrameQueueCapacityTest {

    @Test
    public void frameQueueInitialCapacityIsIndependentFromDomainCapacities() {
        DynamicEntityRenderState dynamicEntityState = new DynamicEntityRenderState();
        DrawList drawList = new DrawList();
        FrameRenderQueue frameQueue = new FrameRenderQueue();
        VfxRenderState vfxState = new VfxRenderState();
        TiledRenderState tiledState = new TiledRenderState();
        int ecsCapacity = WorldConfigFactory.DEFAULT_DYNAMIC_ECS_RENDER_CAPACITY;
        int domainCapacityTotal = ecsCapacity + 16384
                + WorldConfigFactory.DEFAULT_TILED_VISIBLE_SLOTS_CAPACITY;

        WorldConfigFactory.configureRenderStorageCapacities(
                dynamicEntityState,
                drawList,
                frameQueue,
                vfxState,
                tiledState,
                ecsCapacity
        );

        Assert.assertTrue(domainCapacityTotal > WorldConfigFactory.DEFAULT_FRAME_QUEUE_CAPACITY);
        Assert.assertEquals(ecsCapacity, dynamicEntityState.getRenderCapacity());
        Assert.assertEquals(ecsCapacity, drawList.data().length);
        Assert.assertTrue(WorldConfigFactory.DEFAULT_VFX_BUDGET > 16384);
        Assert.assertEquals(16384, vfxState.getCapacity());
        Assert.assertEquals(WorldConfigFactory.DEFAULT_TILED_VISIBLE_SLOTS_CAPACITY, tiledState.getCapacity());
        Assert.assertEquals(WorldConfigFactory.DEFAULT_FRAME_QUEUE_CAPACITY, frameQueue.getCapacity());
        Assert.assertEquals(0, frameQueue.getGrowthCount());
    }
}
