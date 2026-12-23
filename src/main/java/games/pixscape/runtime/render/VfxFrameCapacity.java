package games.pixscape.runtime.render;

/** Internal loading bridge between particle preparation and the render columns. */
public final class VfxFrameCapacity {
    private VfxFrameCapacity() {
    }

    public static void reserve(VfxRenderState source, FrameRenderQueue queue) {
        int capacity = source.getCapacity();
        if (capacity == 0) {
            return;
        }
        // Emitter tint is uniform at each instant. World draws share these slots and
        // can supply independent corner colors later, outside the effect descriptor.
        source.colors.reserve(capacity, source.activeCount);
        if (queue != null) {
            queue.reserveVfxStorage(capacity);
        }
    }
}
