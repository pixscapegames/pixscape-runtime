package games.pixscape.runtime.spatial;

import com.artemis.ComponentMapper;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.render.DynamicEntityRenderState;

/** Internal loading bridge. Reserve backing arrays without publishing a synthetic frame. */
public final class SpatialFrameCapacity {
    private SpatialFrameCapacity() {
    }

    public static void reserve(SpatialActorCollector collector, SpatialFrameSnapshotBuilder snapshot,
                               SpatialOrderingKernel kernel, DynamicEntityRenderState state,
                               ComponentMapper<SpatialRepresentationComponent> representations,
                               int draws, int anchors) {
        int actors = 0;
        for (int slot = 0; slot < state.activeCount; slot++) {
            int entity = state.renderSlotToEntityId[slot];
            if (entity < 0) continue;
            SpatialRepresentationComponent spatial = representations.getSafe(entity, null);
            if (spatial == null) continue;
            actors++;
            ActorSpatialRectangleData rectangle = collector.rectangle(entity, spatial, false);
            if (rectangle != null) state.prepareActorSpatialGeometry(slot, rectangle);
        }
        if (actors == 0) return;
        int slots = state.getRenderCapacity();
        collector.ensureActorCapacity(actors);
        collector.ensureSlotCapacity(slots);
        snapshot.ensureCapacity(slots, draws, actors);
        kernel.reserve(actors, draws, anchors);
    }
}
