package games.pixscape.runtime.render.lighting;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.utils.Json;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.physics.PhysicsBodyComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.render.DynamicEntityRenderState;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.LayerStateSOA;
import games.pixscape.runtime.render.TiledRenderState;
import games.pixscape.runtime.service.NormalMapBinding;
import games.pixscape.runtime.spatial.ActorSpatialRectangleData;
import games.pixscape.runtime.spatial.ActorSpatialRectangles;
import games.pixscape.runtime.system.LightingGeometrySystem;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static games.pixscape.runtime.component.SurfaceLightingComponent.Surface.*;
import static org.junit.Assert.*;

public class GroundPublicationTest {
    private final DynamicEntityRenderState dynamic = new DynamicEntityRenderState(4);
    private final FrameRenderQueue queue = new FrameRenderQueue(4);
    private final LightingGeometrySystem geometry = new LightingGeometrySystem(dynamic,
            new TiledRenderState(4), queue, new LayerStateSOA(1));
    private final World world = new World(new WorldConfigurationBuilder().with(geometry).build());
    private final int entity = world.create();
    private final int slot = dynamic.acquireSlotForEntity(entity);
    private final float[] corners = {-1, 0, -1, 2, 1, 2, 1, 0};

    @Before
    public void setup() {
        dynamic.enabled[slot] = true;
        dynamic.x1[slot] = dynamic.x2[slot] = -1;
        dynamic.x3[slot] = dynamic.x4[slot] = 1;
        dynamic.y2[slot] = dynamic.y3[slot] = 2;
        dynamic.offsetX[slot] = 153;
        dynamic.offsetY[slot] = -32;
    }

    @After
    public void dispose() {
        world.dispose();
    }

    private SurfaceLightingComponent ground() {
        SurfaceLightingComponent a = world.getMapper(SurfaceLightingComponent.class).create(entity);
        a.surface = GROUND;
        a.altitude = -8.125f;
        return a;
    }

    private LightingSurface quad(boolean ground) {
        LightingSurface s = queue.lighting.entities.get(entity);
        assertTrue(s.actor);
        assertTrue(s.imageQuad);
        assertEquals(!ground, s.twoSided);
        assertEquals(!ground, s.approximate);
        assertSame(ForwardTopology.NATIVE, s.forwardTopology);
        assertNull(s.forwardAttributes);
        assertNull(s.receiverVertices);
        assertNull(s.localReceiverVertices);
        assertTrue(s.selfShadowExclusionId > 0);
        for (int offset : new int[]{0, 24}) {
            assertEquals(ground ? 0 : 1, s.receiverLightingMode(offset), 0);
            assertEquals(s.selfShadowExclusionId, s.receiverShadowGroup(offset));
        }
        if (ground) {
            assertFalse(s.shadowCaster);
            assertNull(s.actorShadowRectangle);
            assertNull(s.shadowVertices);
            assertEquals(0, s.shadowVertexCount);
            assertEquals(0, queue.lighting.casters.size);
        }
        return s;
    }

    @Test
    public void hotSwitchReusesNativeQuadAndRestoresSpriteSettingsAndDefaultOnRemoval() {
        world.process();
        LightingSurface s = quad(false);
        float[] defaults = s.vertices.clone();
        int identity = s.selfShadowExclusionId;
        SurfaceLightingComponent a = world.getMapper(SurfaceLightingComponent.class).create(entity);
        a.shadowCaster = true;
        a.altitude = 4;
        a.anchorU = .2f;
        a.anchorV = .8f;
        a.directionX = 3;
        a.directionY = -2;
        world.process();
        float[] custom = s.vertices.clone();
        assertSame(s, queue.lighting.casters.first().surface);
        a.shadowCaster = false;
        a.surface = GROUND;
        a.receiveLight = false;
        world.process();
        assertSame(s, quad(true));
        assertFalse(s.receiveLight);
        GroundGeometryTest.assertGround(corners, s.vertices, 4);
        assertEquals(identity, s.casterShadowGroup());
        a.surface = SPRITE;
        world.process();
        assertSame(s, quad(false));
        assertArrayEquals(custom, s.vertices, 0);
        a.surface = GROUND;
        world.process();
        assertSame(s, quad(true));
        world.getMapper(SurfaceLightingComponent.class).remove(entity);
        world.process();
        assertSame(s, quad(false));
        assertTrue(s.receiveLight);
        assertArrayEquals(defaults, s.vertices, 0);
    }

    @Test
    public void dormantRepresentationPhysicsAndAnimationRemainIndependentOfGround() {
        SurfaceLightingComponent a = ground();
        a.directionX = a.directionY = 0; // Inactive sprite direction would reject a sheet.
        world.getMapper(PhysicsBodyComponent.class).create(entity);
        world.getMapper(SpatialRepresentationComponent.class).create(entity).rectangles = new ActorSpatialRectangles();
        AnimationComponent animation = world.getMapper(AnimationComponent.class).create(entity);
        animation.currentClip = "walk";
        geometry.prepareRuntimeAvailability();
        LightingSurface s = quad(true);
        assertTrue(s.receiveLight);
        world.process();
        GroundGeometryTest.assertGround(corners, s.vertices, a.altitude);
        s.normalMap = new Json().fromJson(NormalMapBinding.class, "{}");
        animation.frame = 2;
        animation.currentClip = "idle";
        dynamic.x3[slot] = corners[4] = 3.25f;
        world.process();
        assertSame(s, quad(true));
        assertNull(s.normalMap);
        GroundGeometryTest.assertGround(corners, s.vertices, a.altitude);
    }

    @Test
    public void spatialCasterIsRetiredWhenFootprintIsRemovedAndGroundIsPrepared() {
        world.getMapper(TransformComponent.class).create(entity);
        world.getMapper(SpatialFootprintComponent.class).create(entity);
        ActorSpatialRectangles rectangles = new ActorSpatialRectangles();
        rectangles.staticRectangle = new ActorSpatialRectangleData();
        world.getMapper(SpatialRepresentationComponent.class).create(entity).rectangles = rectangles;
        SurfaceLightingComponent a = world.getMapper(SurfaceLightingComponent.class).create(entity);
        a.shadowCaster = true;
        world.process();
        LightingSurface s = queue.lighting.casters.first().surface;
        assertNotNull(s.actorShadowRectangle);
        assertNotNull(s.shadowVertices);
        world.getMapper(SpatialFootprintComponent.class).remove(entity);
        a.shadowCaster = false;
        a.surface = GROUND;
        geometry.prepareRuntimeAvailability();
        assertSame(s, quad(true));
        world.process();
        assertSame(s, quad(true));
        GroundGeometryTest.assertGround(corners, s.vertices, 0);
    }

    @Test
    public void localMeshRebuildsAfterQueueResetAndDoesNotContaminateNativeQuads() {
        DimensionsComponent dim = world.getMapper(DimensionsComponent.class).create(entity);
        dim.width = dim.height = 2;
        SurfaceLightingComponent a = world.getMapper(SurfaceLightingComponent.class).create(entity);
        LocalSurfaceDescription local = new LocalSurfaceDescription();
        local.xyz = new float[]{-.5f, .5f, 0, .5f, -.5f, 0, -.5f, .5f, 2};
        local.uv = new float[]{0, 0, 1, 0, 0, 1};
        local.normals = new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1};
        local.triangles = new int[]{0, 1, 2};
        a.description = local;
        world.process();
        LightingSurface mesh = queue.lighting.entities.get(entity);
        assertFalse(mesh.imageQuad);
        assertEquals(-1, mesh.receiverLightingMode(0), 0);
        queue.setCapacity(8);
        geometry.prepareRuntimeAvailability();
        world.process();
        assertArrayEquals(mesh.vertices, queue.lighting.entities.get(entity).vertices, 0);
        a.description = null;
        geometry.prepareRuntimeAvailability();
        LightingSurface nativeQuad = quad(false);
        world.process();
        assertSame(nativeQuad, quad(false));
        a.surface = GROUND;
        world.process();
        assertSame(nativeQuad, quad(true));
        GroundGeometryTest.assertGround(corners, nativeQuad.vertices, 0);
    }

    @Test
    public void recycledEntityAndPooledComponentStartAsAnUnrelatedSprite() {
        SurfaceLightingComponent a = ground();
        a.receiveLight = false;
        world.process();
        LightingSurface previous = quad(true);
        dynamic.releaseSlotForEntity(entity);
        world.delete(entity);
        world.process();
        assertNull(queue.lighting.entities.get(entity));
        int next = world.create();
        assertEquals(entity, next);
        SurfaceLightingComponent fresh = world.getMapper(SurfaceLightingComponent.class).create(next);
        assertSame(a, fresh);
        assertEquals(SPRITE, fresh.surface);
        assertTrue(fresh.receiveLight);
        assertEquals(0, fresh.altitude, 0);
        dynamic.enabled[dynamic.acquireSlotForEntity(next)] = true;
        world.process();
        LightingSurface s = quad(false);
        assertNotSame(previous, s);
        assertNotEquals(previous.selfShadowExclusionId, s.selfShadowExclusionId);
    }

    @Test
    public void preparationAndPublicationRejectInvalidCombinationsWithoutRepair() {
        SurfaceLightingComponent a = ground();
        a.surface = null;
        reject("invalid surface");
        assertNull(a.surface);
        a.surface = GROUND;
        a.shadowCaster = true;
        reject("shadowCaster");
        a.shadowCaster = false;
        a.description = new LocalSurfaceDescription();
        reject("LocalSurfaceDescription");
        a.description = null;
        for (float altitude : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            a.altitude = altitude;
            reject("altitude");
        }
        a.altitude = 0;
        world.getMapper(SpatialFootprintComponent.class).create(entity);
        reject("Spatial owner " + entity);
        assertEquals(GROUND, a.surface);
        assertNull(queue.lighting.entities.get(entity));
    }

    private void reject(String cause) {
        for (Runnable action : new Runnable[]{geometry::prepareRuntimeAvailability, world::process}) {
            LightingAdmissionException error = assertThrows(LightingAdmissionException.class, action::run);
            assertTrue(error.getMessage(), error.getMessage().contains("entity " + entity));
            assertTrue(error.getMessage(), error.getMessage().contains(cause));
        }
    }
}
