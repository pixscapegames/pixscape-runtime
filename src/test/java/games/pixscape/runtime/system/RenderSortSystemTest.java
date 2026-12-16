package games.pixscape.runtime.system;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import games.pixscape.runtime.render.*;
import org.junit.Assert;
import org.junit.Test;

public class RenderSortSystemTest {

    @Test
    public void sortsMixedDomainsByResolvedSortKey() {
        DynamicEntityRenderState ecsState = new DynamicEntityRenderState(4);
        TiledRenderState tiledState = new TiledRenderState(4);
        VfxRenderState vfxState = new VfxRenderState(4);
        DrawList drawList = new DrawList(4);
        int tiledRef = tiledState.registerRef();

        int ecsSlot = ecsState.acquireSlotForEntity(120);
        ecsState.sortKey[ecsSlot] = SortKey64.packLocalForBlend(1, 1, 0, 0, 30);
        tiledState.setLocalRenderDataForRef(tiledRef, 1, 1, 1, 0, 0, 0, SortKey64.packLocalForBlend(1, 1, 0, 0, 10),
                0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f,
                0f, 0f, 1f, 1f, 1f, 1f, (byte) 0);
        vfxState.addParticleQuad(1, 1, 1, 0, 0, 0, 0, 20,
                0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f,
                0f, 0f, 1f, 1f, 1f, (byte) 0, -1, games.pixscape.runtime.render.VfxAdmission.Priority.EXPLICIT);

        drawList.addEcsSlot(ecsSlot);
        drawList.addTiledSlot(tiledRef);
        drawList.addVfxSlot(0);

        World world = new World(new WorldConfigurationBuilder()
                .with(new RenderSortSystem(ecsState, tiledState, vfxState, drawList, -1, -1))
                .build());

        world.process();

        Assert.assertEquals(RenderSourceDomain.SOURCE_TILED, drawList.getDomain(0));
        Assert.assertEquals(tiledRef, drawList.get(0));
        Assert.assertNotEquals(120, drawList.get(0));
        Assert.assertEquals(RenderSourceDomain.SOURCE_VFX, drawList.getDomain(1));
        Assert.assertEquals(0, drawList.get(1));
        Assert.assertEquals(RenderSourceDomain.SOURCE_ECS, drawList.getDomain(2));
        Assert.assertEquals(ecsSlot, drawList.get(2));
    }
}
