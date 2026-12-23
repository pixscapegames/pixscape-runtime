package games.pixscape.runtime.api;

/** Draw in logical surface units, bottom-left origin, independently of camera and Stage. */
public interface ScreenBatch extends CommonBatch {
    /** Logical width of the entire output, including any world letterbox bars. */
    int width();

    /** Logical height of the entire output. */
    int height();
}
