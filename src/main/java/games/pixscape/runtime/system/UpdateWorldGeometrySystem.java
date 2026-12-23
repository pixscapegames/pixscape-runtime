package games.pixscape.runtime.system;

import com.artemis.BaseSystem;
import com.artemis.ComponentMapper;
import com.artemis.annotations.SkipWire;
import com.badlogic.gdx.utils.IntArray;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.helper.QuadGeometryHelper;
import games.pixscape.runtime.helper.OrientedBoundsHelper;
import games.pixscape.runtime.hierarchy.WorldTransformState;
import games.pixscape.runtime.profiling.ProfiledSystem;
import games.pixscape.runtime.profiling.SystemProfilePhases;
import games.pixscape.runtime.profiling.SystemProfiler;
import games.pixscape.runtime.profiling.SystemProfilers;
import games.pixscape.runtime.render.GeometryDirty;
import games.pixscape.runtime.render.lighting.SpriteSurfaceSupport;

/**
 * Recompute world geometry (axes/oriented bounds/AABB) ONLY for entities
 * marked GEOMETRY dirty via DirtyTrackerSystem (outside components).
 * <p>
 * - Reads GeometryDirty submask (pos/origin/rot/scale/size/quad) to avoid unnecessary trig recomputation.
 * - Does not consume/remove: DirtyFlushSystem flushes at end of frame.
 */
public final class UpdateWorldGeometrySystem extends BaseSystem implements ProfiledSystem {

    private DirtyTrackerSystem dirty;
    @SkipWire
    private GameObjectHierarchySystem hierarchy;

    private ComponentMapper<SurfaceLightingComponent> surfaces;
    private ComponentMapper<TransformComponent> mT;
    private ComponentMapper<AnimationComponent> animations;
    private ComponentMapper<DimensionsComponent> mD;
    private ComponentMapper<OrientedBoundsComponent> mB;
    private ComponentMapper<AABBComponent> mA;
    private ComponentMapper<QuadDeformComponent> mQuad;
    private ComponentMapper<PolygonComponent> mPolygon;
    private ComponentMapper<PolylineComponent> mPolyline;

    private final OrientedBoundsComponent logical = new OrientedBoundsComponent();
    private final float[] tmpCorners = new float[8];
    private SystemProfiler profiler = SystemProfilers.DISABLED;

    @Override
    protected void initialize() {
        hierarchy = world.getSystem(GameObjectHierarchySystem.class);
    }

    @Override
    protected void processSystem() {
        if (profiler.enabled()) {
            long startNs = profiler.begin(SystemProfilePhases.UPDATE_WORLD_GEOMETRY);
            try {
                processSystemInternal();
            } finally {
                profiler.end(SystemProfilePhases.UPDATE_WORLD_GEOMETRY, startNs);
            }
            return;
        }

        processSystemInternal();
    }

    private void processSystemInternal() {
        if (dirty == null) return;

        final IntArray list = dirty.geometryEntities();
        if (list == null || list.size == 0) return;

        for (int i = list.size - 1; i >= 0; i--) {
            final int e = list.get(i);

            if (!world.getEntityManager().isActive(e)) continue;

            final int sub = dirty.geomSub(e);
            if (sub == GeometryDirty.NONE) {
                // Coarse GEOMETRY without sub => logically nothing to do.
                // (rendering can still consume coarse via its own pass)
                continue;
            }

            TransformComponent t = mT.getSafe(e, null);
            DimensionsComponent d = mD.getSafe(e, null);
            OrientedBoundsComponent b = mB.getSafe(e, null);
            AABBComponent a = mA.getSafe(e, null);

            if (t == null || d == null || b == null || a == null) {
                // prevents keeping a "blocking" submask indefinitely
                dirty.clearAllGeomSub(e);
                continue;
            }

            WorldTransformState worldState = hierarchy != null ? hierarchy.worldTransforms() : null;
            boolean resolved = worldState != null && worldState.isResolved(e);
            float worldX = resolved ? worldState.x[e] : t.x;
            float worldY = resolved ? worldState.y[e] : t.y;
            float worldRotation = resolved ? worldState.rotationRad[e] : t.rotationRad;
            float worldScaleX = resolved ? worldState.scaleX[e] : t.scaleX;
            float worldScaleY = resolved ? worldState.scaleY[e] : t.scaleY;

            float localMinX = 0f, localMinY = 0f, width = d.width, height = d.height;
            AnimationComponent animation = animations.getSafe(e, null);
            if (animation != null) {
                // Zero is a valid transient edit (placement disabled until undo or resize).
                // It collapses this axis without dividing by the edited dimensions.
                if (!Float.isFinite(width) || !Float.isFinite(height)) {
                    throw new IllegalArgumentException("Invalid logical animation dimensions for entity " + e);
                }
                localMinX = animation.visual.left * width;
                localMinY = animation.visual.bottom * height;
                width *= animation.visual.width;
                height *= animation.visual.height;
            }
            PolygonComponent polygon = mPolygon.getSafe(e, null);
            PolylineComponent polyline = mPolyline.getSafe(e, null);
            float[] vertices = polygon != null ? polygon.vertices : polyline != null ? polyline.vertices : null;
            if (vertices != null && vertices.length >= 2 && (vertices.length & 1) == 0) {
                localMinX = vertices[0];
                localMinY = vertices[1];
                float maxX = localMinX, maxY = localMinY;
                for (int v = 2; v < vertices.length; v += 2) {
                    localMinX = Math.min(localMinX, vertices[v]);
                    localMinY = Math.min(localMinY, vertices[v + 1]);
                    maxX = Math.max(maxX, vertices[v]);
                    maxY = Math.max(maxY, vertices[v + 1]);
                }
                width = maxX - localMinX;
                height = maxY - localMinY;
            }

            // Carry the signed endpoints in the axes, never in the half-extents.
            // Undo that change of basis for the pivot and local deformation offsets.
            boolean reverseX = animation != null && d.width < 0f;
            boolean reverseY = animation != null && d.height < 0f;
            float offsetScaleX = reverseX ? -worldScaleX : worldScaleX;
            float offsetScaleY = reverseY ? -worldScaleY : worldScaleY;

            // 1) ROTATION / SCALE / SIZE => axes + half-extents (+ caches)
            if ((sub & GeometryDirty.AXES_MASK) != 0) {
                OrientedBoundsHelper.setAxesAndExtents(b, width, height,
                        worldRotation, worldScaleX, worldScaleY);
                if (reverseX) {
                    b.ux = -b.ux;
                    b.uy = -b.uy;
                    b.hx = -b.hx;
                }
                if (reverseY) {
                    b.vx = -b.vx;
                    b.vy = -b.vy;
                    b.hy = -b.hy;
                }
            }

            // 2) POSITION/ORIGIN/(ROTATION/SCALE)/SIZE => center + AABB
            if ((sub & GeometryDirty.AABB_MASK) != 0) {

                OrientedBoundsHelper.setCenter(b, width, height, t.originX - localMinX, t.originY - localMinY,
                        worldX, worldY, offsetScaleX, offsetScaleY);

                // Project once after world TRS. The same center drives picking, culling,
                // rendering and the inverse lighting projection, never child transforms.
                SurfaceLightingComponent surface = surfaces.getSafe(e, null);
                if (surface != null && surface.altitude != 0f && SpriteSurfaceSupport.usesSpriteAltitude(world, e, surface)) {
                    b.cy += surface.altitude;
                }

                if (animation != null) {
                    // Sorting and the shadow pivot retain the authored reference pose.
                    logical.ux = b.ux;
                    logical.uy = b.uy;
                    logical.vx = b.vx;
                    logical.vy = b.vy;
                    logical.hx = .5f * Math.abs(d.width) * Math.abs(worldScaleX);
                    logical.hy = .5f * Math.abs(d.height) * Math.abs(worldScaleY);
                    OrientedBoundsHelper.setCenter(logical, d.width, d.height, t.originX, t.originY,
                            worldX, worldY, offsetScaleX, offsetScaleY);
                    if (surface != null && surface.altitude != 0f && SpriteSurfaceSupport.usesSpriteAltitude(world, e, surface)) {
                        logical.cy += surface.altitude;
                    }
                    QuadGeometryHelper.toWorldCorners(logical, t, mQuad.getSafe(e, null), offsetScaleX, offsetScaleY,
                            animation.visual.referenceQuad);
                    animation.visual.displayLeft = worldScaleX < 0f
                            ? 1f - animation.visual.left - animation.visual.width : animation.visual.left;
                    animation.visual.displayBottom = worldScaleY < 0f
                            ? 1f - animation.visual.bottom - animation.visual.height : animation.visual.bottom;
                }
                QuadGeometryHelper.toWorldCorners(
                        b, t, mQuad.getSafe(e, null), offsetScaleX, offsetScaleY, tmpCorners);

                float x1 = tmpCorners[0], y1 = tmpCorners[1];
                float x2 = tmpCorners[2], y2 = tmpCorners[3];
                float x3 = tmpCorners[4], y3 = tmpCorners[5];
                float x4 = tmpCorners[6], y4 = tmpCorners[7];

                float minX = Math.min(Math.min(x1, x2), Math.min(x3, x4));
                float maxX = Math.max(Math.max(x1, x2), Math.max(x3, x4));
                float minY = Math.min(Math.min(y1, y2), Math.min(y3, y4));
                float maxY = Math.max(Math.max(y1, y2), Math.max(y3, y4));

                a.minX = minX;
                a.minY = minY;
                a.maxX = maxX;
                a.maxY = maxY;
            }

            // 3) Consume geometry logic (submask)
            dirty.clearAllGeomSub(e);
        }
    }

    /**
     * Runs persistent geometry preparation without advancing the normal World pipeline.
     */
    public void prepareRuntimeAvailability() {
        processSystemInternal();
    }

    @Override
    public void setSystemProfiler(SystemProfiler profiler) {
        this.profiler = SystemProfilers.orDisabled(profiler);
    }
}
