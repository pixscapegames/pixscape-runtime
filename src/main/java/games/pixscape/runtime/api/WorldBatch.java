package games.pixscape.runtime.api;

/** Draw in scene coordinates at the registered layer and signed Z. */
public interface WorldBatch extends CommonBatch {
    /** Exempt subsequent commands from ambient modulation. Initially false. */
    void setIgnoreAmbientLighting(boolean ignore);
}
