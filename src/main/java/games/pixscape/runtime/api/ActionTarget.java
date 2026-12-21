package games.pixscape.runtime.api;

/**
 * Optional capabilities for plain Java objects. Implement only those that apply.
 * Coordinates are in the consumer's frame. Calls run on the engine thread.
 * Identity, not equals(), determines ownership. EntityRef, Actor and Vector2
 * are supported directly and need no wrapper.
 */
public interface ActionTarget {
    /** Return false when a borrowed target is no longer usable. */
    default boolean alive() {
        return true;
    }

    interface Point extends ActionTarget {
        float x();
        float y();
    }

    /** A point in a known world layer. Conversion precedes motion offsets. */
    interface LayerPoint extends Point {
        int layer();
    }

    /** Current simulation pose for attachments that must precede hierarchy publication. */
    interface Pose extends LayerPoint {
        float originX();
        float originY();
        float rotationRad();
        float scaleX();
        float scaleY();
    }

    interface Position extends Point {
        void setPosition(float x, float y);
    }

    interface Rotation extends ActionTarget {
        float rotationRad();
        void setRotationRad(float radians);
    }

    interface Scale extends ActionTarget {
        float scaleX();
        float scaleY();
        void setScale(float x, float y);
    }

    interface Alpha extends ActionTarget {
        float alpha();
        void setAlpha(float alpha);
    }

    interface Tint extends Alpha {
        float red();
        float green();
        float blue();
        void setTint(float red, float green, float blue, float alpha);
    }

    interface Removable extends ActionTarget {
        void remove();
    }
}
