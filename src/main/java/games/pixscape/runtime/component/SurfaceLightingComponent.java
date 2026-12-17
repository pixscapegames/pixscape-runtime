package games.pixscape.runtime.component;

import com.artemis.PooledComponent;
import games.pixscape.runtime.render.lighting.LocalSurfaceDescription;

/**
 * Authored lighting geometry of an image or animation.
 */
public final class SurfaceLightingComponent extends PooledComponent {
    public enum Surface {
        SPRITE, GROUND;

        /** Only for an explicitly supplied field. An omitted field keeps the historical default. */
        public static boolean accepts(String token) {
            return SPRITE.name().equals(token) || GROUND.name().equals(token);
        }
    }

    public Surface surface = Surface.SPRITE;
    public boolean receiveLight = true;
    public boolean shadowCaster = false;
    /**
     * Absolute anchor Z in world pixels. A classic sprite rises by this amount from its
     * reference pose. Ground keeps its projected quad fixed. Spatial owners override it.
     */
    public float altitude = 0;
    /**
     * Stable foot in the complete, untrimmed image, bottom-left UV convention.
     */
    public float anchorU = .5f, anchorV = 0;
    /**
     * Horizontal sheet direction in common XYZ, never turned towards a light.
     */
    public float directionX = 1, directionY = -1;
    public float alphaThreshold = .5f;
    public LocalSurfaceDescription description;

    public SurfaceLightingComponent copy() {
        SurfaceLightingComponent c = new SurfaceLightingComponent();
        c.set(this);
        return c;
    }

    public void set(SurfaceLightingComponent source) {
        surface = source.surface;
        receiveLight = source.receiveLight;
        shadowCaster = source.shadowCaster;
        altitude = source.altitude;
        anchorU = source.anchorU;
        anchorV = source.anchorV;
        directionX = source.directionX;
        directionY = source.directionY;
        alphaThreshold = source.alphaThreshold;
        description = source.description == null ? null : source.description.copy();
    }

    /** Returns null for a valid surface. The owner includes inherited footprints. */
    public String incompatibility(int spatialOwner) {
        if (surface == Surface.SPRITE) {
            return Float.isFinite(altitude) ? null : "SPRITE requires a finite altitude";
        }
        if (surface != Surface.GROUND) {
            return "invalid surface (expected SPRITE or GROUND)";
        }
        if (shadowCaster) {
            return "GROUND cannot have shadowCaster enabled";
        }
        if (description != null) {
            return "GROUND cannot have a LocalSurfaceDescription";
        }
        if (spatialOwner >= 0) {
            return "GROUND cannot have Spatial owner " + spatialOwner;
        }
        if (!Float.isFinite(altitude)) {
            return "GROUND requires a finite altitude";
        }
        return null;
    }

    @Override
    protected void reset() {
        surface = Surface.SPRITE;
        receiveLight = true;
        shadowCaster = false;
        altitude = 0;
        anchorU = .5f;
        anchorV = 0;
        directionX = 1;
        directionY = -1;
        alphaThreshold = .5f;
        description = null;
    }
}
