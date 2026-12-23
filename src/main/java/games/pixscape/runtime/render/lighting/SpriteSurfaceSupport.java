package games.pixscape.runtime.render.lighting;

import com.artemis.World;
import games.pixscape.runtime.component.ParticleEmitterComponent;
import games.pixscape.runtime.component.RenderMaterialComponent;
import games.pixscape.runtime.component.SurfaceLightingComponent;
import games.pixscape.runtime.component.TextureRegionComponent;
import games.pixscape.runtime.component.light.ConeLightComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.system.GameObjectCompositionSystem;
import games.pixscape.runtime.tiled.TiledEntityRole;

/**
 * Physical geometry of native image quads, independent of normal-map resources.
 */
public final class SpriteSurfaceSupport {
    private SpriteSurfaceSupport() {
    }

    /** Shared image/animation eligibility, before Studio metadata and Spatial ownership checks. */
    public static boolean classicVisual(World world, int entity, SurfaceLightingComponent surface) {
        return (surface == null || surface.description == null)
                && world.getMapper(RenderMaterialComponent.class).has(entity)
                && world.getMapper(TextureRegionComponent.class).has(entity)
                && TiledEntityRole.of(world, entity) == TiledEntityRole.NONE
                && !world.getMapper(ParticleEmitterComponent.class).has(entity)
                && !world.getMapper(PointLightComponent.class).has(entity)
                && !world.getMapper(ConeLightComponent.class).has(entity);
    }

    /** O(1) from the published hierarchy. A direct footprint also works in a standalone World. */
    public static boolean usesSpriteAltitude(World world, int entity, SurfaceLightingComponent surface) {
        if ((surface != null && surface.surface != SurfaceLightingComponent.Surface.SPRITE)
                || !classicVisual(world, entity, surface)
                || world.getMapper(SpatialFootprintComponent.class).has(entity)) {
            return false;
        }
        GameObjectCompositionSystem composition = world.getSystem(GameObjectCompositionSystem.class);
        return composition == null || composition.spatialOwner(entity) < 0;
    }

    public static void sheet(float[] vertices, float[] q, float u, float v, float altitude, float dx, float dy) {
        float sx = q[0] + u * (q[6] - q[0]) + v * (q[2] - q[0]), sy = q[1] + u * (q[7] - q[1]) + v * (q[3] - q[1]);
        sheetAtAnchor(vertices, q, sx, sy, altitude, dx, dy);
    }

    /** Uses the supplied projected anchor directly, including on non-affine image quads. */
    public static void sheetAtAnchor(float[] vertices, float[] q, float sx, float sy,
                                     float altitude, float dx, float dy) {
        float x = LightingCoordinates.worldX(sx, sy, altitude), y = LightingCoordinates.worldY(sx, sy, altitude), den = dx - dy;
        if (Math.abs(den) < .000001f) throw new IllegalArgumentException("Sheet direction projects to zero width");
        float nx = -dy, ny = dx, len = (float) Math.sqrt(nx * nx + ny * ny);
        nx /= len;
        ny /= len;
        for (int i = 0; i < 6; i++) {
            int c = corner(i), o = i * 8;
            float t = (q[c * 2] - sx) / den, px = x + dx * t, py = y + dy * t;
            write(vertices, o, px, py, q[c * 2 + 1] - (px + py) * .5f, c, nx, ny, 0);
        }
    }

    /** Invert each pre-display corner at the shared absolute altitude, including a deformed TR. */
    public static void ground(float[] vertices, float[] q, float altitude) {
        for (int i = 0; i < 6; i++) {
            int c = corner(i);
            float sx = q[c * 2], sy = q[c * 2 + 1];
            write(vertices, i * 8, LightingCoordinates.worldX(sx, sy, altitude),
                    LightingCoordinates.worldY(sx, sy, altitude), altitude, c, 0, 0, 1);
        }
    }

    static int corner(int i) {
        return i == 0 || i == 3 ? 0 : i == 1 ? 1 : i == 2 || i == 4 ? 2 : 3;
    }

    private static void write(float[] a, int o, float x, float y, float z, int c, float nx, float ny, float nz) {
        a[o] = x;
        a[o + 1] = y;
        a[o + 2] = z;
        a[o + 3] = c >= 2 ? 1 : 0;
        a[o + 4] = c == 1 || c == 2 ? 1 : 0;
        a[o + 5] = nx;
        a[o + 6] = ny;
        a[o + 7] = nz;
    }
}
