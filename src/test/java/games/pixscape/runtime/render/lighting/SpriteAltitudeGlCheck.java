package games.pixscape.runtime.render.lighting;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.light.ConeLightComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.render.GeometryDirty;
import games.pixscape.runtime.service.TextureRegistry;
import games.pixscape.runtime.system.DirtyTrackerSystem;

import static games.pixscape.runtime.render.lighting.GroundLightingGlCheck.*;
import static org.junit.Assert.*;

/** A 96 by 80 opaque sheet at the origin. One framebuffer pixel per projected world pixel. */
final class SpriteAltitudeGlCheck {
    static void verify(GroundGlScene s) {
        s.camera.zoom = .25f;
        s.layout(false, 0, 0);
        s.illuminate(-160, 200, 600, 2000);
        int e = s.entity(s.actor);
        var world = s.world;
        world.getMapper(SpatialFootprintComponent.class).remove(e);
        var pose = world.getMapper(TransformComponent.class).get(e);
        pose.x = -48;
        pose.y = 0;
        var size = world.getMapper(DimensionsComponent.class).create(e);
        size.width = 96;
        size.height = 80;
        world.getMapper(OrientedBoundsComponent.class).create(e);
        world.getMapper(EntityIndexComponent.class).create(e);
        var region = world.getMapper(TextureRegionComponent.class).create(e);
        region.valid = true;
        region.u2 = region.v2 = 1;
        var material = world.getMapper(RenderMaterialComponent.class).create(e);
        material.shaderIdx = s.shader;
        material.textureHandle = TextureRegistry.handleOf(s.white);
        world.getMapper(TintComponent.class).create(e).rgba = Color.rgba8888(.25f, .55f, 1, 1);
        var surface = s.material(s.actor);
        s.submit.setEnabled(false);
        world.process();
        s.submit.setEnabled(true);
        s.geometry.prepareRuntimeAvailability();
        for (boolean cone : new boolean[]{false, true}) {
            if (cone) {
                int lamp = s.entity(s.lamp);
                world.getMapper(PointLightComponent.class).remove(lamp);
                var light = world.getMapper(ConeLightComponent.class).create(lamp);
                light.inclinationDeg = -90;
                light.coneAngleDeg = 140;
                light.height = 600;
                light.radius = 2000;
                light.falloff = 1;
            }
            int initial = -1;
            for (int height : new int[]{0, 150, 0}) {
                surface.altitude = height;
                surface.shadowCaster = false;
                world.getSystem(DirtyTrackerSystem.class).geometry(e, GeometryDirty.POSITION);
                s.submit.setEnabled(false);
                world.process();
                s.submit.setEnabled(true);
                s.publish();
                assertEquals(height, s.d.y1[s.actor], 0);
                assertEquals(0, s.queue.lighting.casters.size);
                Pixmap reference = s.read();
                surface.shadowCaster = true;
                s.publish();
                assertEquals(1, s.queue.lighting.casters.size);
                var light = s.queue.lighting.lights.first();
                assertEquals(cone, light.cone);
                Pixmap shadow = s.read();
                s.enqueue(s.actor);
                Pixmap full = s.read();
                try {
                    String name = s.name + (cone ? "-Cone-" : "-Point-") + height;
                    save(name, full);
                    int pixel = full.getPixel(512, 384 + height + 40);
                    assertTrue(name, (pixel >>> 8 & 255) > (pixel >>> 24));
                    if (initial < 0) {
                        initial = pixel;
                    } else if (height == 0) {
                        assertEquals(initial, pixel);
                    } else {
                        assertNotEquals(initial, pixel);
                    }
                    checkShadow(name, reference, shadow, light, height);
                    if (height == 150) {
                        verifyOffscreenCaster(s, surface);
                    }
                } finally {
                    reference.dispose();
                    shadow.dispose();
                    full.dispose();
                }
            }
        }
    }

    private static void verifyOffscreenCaster(GroundGlScene s, SurfaceLightingComponent surface) {
        s.camera.position.y = -300;
        surface.receiveLight = false;
        s.publish();
        assertFalse(s.d.visible[s.actor]);
        Pixmap shadow = s.read();
        surface.shadowCaster = false;
        s.publish();
        Pixmap clear = s.read();
        try {
            assertTrue(maxDelta(clear, shadow) > 40);
        } finally {
            clear.dispose();
            shadow.dispose();
            s.camera.position.y = 0;
            surface.receiveLight = true;
        }
    }

    private static void checkShadow(String name, Pixmap reference, Pixmap shadow, LightingFrame.Light l, int height) {
        // The bottom framebuffer row of the isolated shadow corresponds to the top of
        // the silhouette. Use both ends of that row to locate the top-edge midpoint.
        int left = 1024, right = -1, row = 0;
        for (; row < 768; row++) {
            for (int x = 0; x < 1024; x++) {
                if (red(reference, x, row) - red(shadow, x, row) > 24) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                }
            }
            if (right >= 0) {
                break;
            }
        }
        assertTrue(name, right > left);
        float sx = (left + right + 1) * .5f - 512, sy = row + .5f - 384;
        float z = height + 80;
        float x = l.x + (0 - l.x) * l.z / (l.z - z);
        float y = l.y + (0 - l.y) * l.z / (l.z - z);
        // All rays hit the -Z cube face. A texel spans 2*Lz/resolution on the ground.
        // Allow one texel on either side of the midpoint plus pixel-center rounding.
        float tolerance = 2 * (2 * l.z / l.resolution) + 1;
        System.out.println(name + " expected XY=" + x + "," + y + " measured XY="
                + LightingCoordinates.worldX(sx, sy, 0) + "," + LightingCoordinates.worldY(sx, sy, 0)
                + " screen=" + sx + "," + sy + " tolerance=" + tolerance);
        assertEquals(name, x, LightingCoordinates.worldX(sx, sy, 0), tolerance);
        assertEquals(name, y, LightingCoordinates.worldY(sx, sy, 0), tolerance);
        assertEquals(name, LightingCoordinates.screenX(x, y), sx, tolerance);
        assertEquals(name, LightingCoordinates.screenY(x, y, 0), sy, tolerance);
    }
}
