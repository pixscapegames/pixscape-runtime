package games.pixscape.runtime.render.lighting;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.BufferUtils;
import games.pixscape.runtime.component.SurfaceLightingComponent.Surface;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.service.TextureRegistry;
import games.pixscape.runtime.tiled.TiledLayerData;
import games.pixscape.runtime.tiled.TiledProjection;

import java.lang.reflect.Field;
import java.nio.FloatBuffer;

import static games.pixscape.runtime.render.lighting.GroundLightingGlCheck.*;
import static org.junit.Assert.*;

final class GroundReceiverGlCheck {
    static void verify(GroundGlScene s) throws Exception {
        shadows(s);
        cameras(s);
        directions(s);
        horizon(s);
    }

    private static void shadows(GroundGlScene s) {
        s.layout(true, 0, 0);
        s.point.shadowQuality = 1;
        s.publish();
        Pixmap start = s.read();
        s.animation.currentClip = "idle";
        s.publish();
        Pixmap idle = s.read();
        assertTrue("Clip height", maxDelta(start, idle) > 40);
        idle.dispose();
        s.animation.currentClip = "walk";
        s.moveActor(-240, 250);
        s.publish();
        Pixmap moved = s.read();
        assertTrue("Moving actor", maxDelta(start, moved) > 40);
        start.dispose();
        s.illuminate(640, -500, 1300, 4000);
        s.publish();
        Pixmap shifted = s.read();
        assertTrue("Moving light", maxDelta(moved, shifted) > 40);
        moved.dispose();
        s.material(s.actor).alphaThreshold = .2f;
        s.publish();
        Pixmap opaque = s.read();
        assertTrue("Alpha hole closes", maxDelta(shifted, opaque) > 40);
        shifted.dispose();
        s.material(s.actor).alphaThreshold = .8f;
        s.publish();
        Pixmap transparent = s.read();
        assertTrue("Alpha rejects whole caster", maxDelta(opaque, transparent) > 40);
        opaque.dispose();
        s.material(s.actor).shadowCaster = false;
        s.publish();
        assertEquals(0, s.queue.lighting.casters.size);
        Pixmap cleared = s.read();
        assertEquals(0, maxDelta(transparent, cleared));
        transparent.dispose();
        cleared.dispose();
        // Actor is behind the left edge, light farther left. Its silhouette enters the view.
        s.camera.zoom = .25f;
        s.moveActor(-900, 0);
        s.illuminate(-2000, 0, 1050, 3500);
        s.material(s.actor).alphaThreshold = .5f;
        s.material(s.actor).shadowCaster = true;
        s.publish();
        assertFalse(s.d.visible[s.actor]);
        assertFalse(s.d.visible[s.lamp]);
        Pixmap shadow = s.read();
        s.material(s.actor).shadowCaster = false;
        s.publish();
        Pixmap clear = s.read();
        assertTrue("Offscreen caster", maxDelta(clear, shadow) > 40);
        shadow.dispose();
        clear.dispose();
    }

    private static void cameras(GroundGlScene s) {
        s.point.shadowQuality = 0;
        s.resize(640, 360, true);
        s.camera.viewportHeight = 2304;
        s.camera.position.set(312.375f, -185.25f, 0);
        for (int i = 0; i < 12; i++) {
            s.d.layerIndex[s.floors[i]] = i & 1;
        }
        for (float zoom : new float[]{.5f, 1, 1.25f, 2}) {
            s.camera.zoom = zoom;
            float x = zoom == .5f ? 1450 : 1940;
            s.illuminate(x, -285, 600, 1500);
            s.layout(false, 0, 100);
            s.publish();
            Pixmap full = s.read();
            s.layout(true, 0, 100);
            s.publish();
            if (zoom == .5f) {
                assertTrue(s.queue.size < 12 && s.queue.size > 0);
                assertFalse(s.d.visible[s.lamp]);
            }
            Pixmap pieces = s.read();
            System.out.println(s.name + " zoom=" + zoom + " visible=" + s.queue.size);
            compare(s, s.name + " camera " + zoom, full, pieces, false);
            full.dispose();
            pieces.dispose();
        }
        s.camera.zoom = 1;
        s.camera.position.set(0, 0, 0);
        s.camera.viewportHeight = 3072;
        s.illuminate(0, 0, 1300, 4000);
        s.layout(true, 0, 100);
        s.publish();
        Pixmap plain = s.read();
        TiledLayerData map = new TiledLayerData(4, 3, 1024, 1024, 16, TiledProjection.ISO);
        map.defaultTileAltitude = 100;
        TiledLayerLightingGeometry geometry = new TiledLayerLightingGeometry();
        geometry.ensure(map, null);
        FrameRenderQueue q = s.queue;
        for (int i = 1; i < 12; i += 2) {
            q.sourceDomain[i] = FrameRenderQueue.SOURCE_TILED;
            q.lighting.tiles.put(q.sourceSlot[i], geometry.receiver(map, i % 4, i / 4, 1, (byte) 0,
                    new float[]{q.x1[i], q.y1[i], q.x2[i], q.y2[i], q.x3[i], q.y3[i], q.x4[i], q.y4[i]}));
        }
        Pixmap tiled = s.read();
        compare(s, s.name + " Ground/Tiled", plain, tiled, false);
        q.lighting.tiles.clear();
        plain.dispose();
        tiled.dispose();
        s.layout(true, 0, 0);
        for (int i = 0; i < 12; i++) {
            int slot = s.floors[i];
            s.d.textureHandle[slot] = TextureRegistry.handleOf(i % 2 == 0 ? s.white : s.other);
            s.asset(slot).assetId = i % 5;
        }
        s.publish();
        Pixmap pages = s.read();
        assertEquals(s.forward ? 10 : 1, s.forward ? s.submit.forwardRenderer().worldDraws : s.stats.receiverDraws);
        // Compare each page to an isolated draw with the same coverage and UVs.
        for (int i = 0; i < 5; i++) {
            for (int j = 0; j < 12; j++) {
                s.d.enabled[s.floors[j]] = i == j;
            }
            s.publish();
            Pixmap single = s.read();
            int x = i % 4 * 160 + 80, y = i / 4 * 120 + 60;
            assertEquals(single.getPixel(x, y), pages.getPixel(x, y));
            single.dispose();
        }
        pages.dispose();
    }

    private static void directions(GroundGlScene s) {
        s.resize(129, 129, true);
        s.camera.viewportWidth = s.camera.viewportHeight = 129;
        int slot = s.floors[0];
        s.layout(false, 0, 0);
        s.rect(slot, -64, -64, 128, 128);
        for (int flip = 0; flip < 4; flip++) {
            int u = (flip & 1) == 0 ? 1 : -1;
            int v = (flip & 2) == 0 ? 1 : -1;
            s.d.u1[slot] = (1 - u) / 2;
            s.d.u2[slot] = (1 + u) / 2;
            s.d.v1[slot] = (1 - v) / 2;
            s.d.v2[slot] = (1 + v) / 2;
            check(s, 1, u, v, 255);
            check(s, 2, 255 * u, v, 1);
            check(s, 3, -255 * u, v, 1);
            check(s, 4, u, 255 * v, 1);
            check(s, 5, u, -255 * v, 1);
            check(s, 6, 129 * u, 129 * v, 181);
            s.asset(slot).assetId = 31;
            s.publish();
            Pixmap nativeMap = s.read();
            s.asset(slot).assetId = 32;
            s.publish();
            Pixmap rotated = s.read();
            assertEquals(0, maxDelta(nativeMap, rotated));
            if (!s.forward) {
                // Source top-left points right, source bottom-left points up.
                int left = u == 1 ? 32 : 96, top = v == 1 ? 96 : 32;
                assertEquals(128 + 90 * u, red(rotated, left, top), 2);
                assertEquals(128 + 90 * v, red(rotated, left, 128 - top), 2);
            }
            nativeMap.dispose();
            rotated.dispose();
        }
        s.d.u1[slot] = s.d.v1[slot] = 0;
        s.d.u2[slot] = s.d.v2[slot] = 1;
        s.rect(slot, -128, -128, 256, 256);
        check(s, 6, 129, 129, 181);
        s.rect(slot, -128, -64, 256, 128);
        check(s, 6, 129 / Math.sqrt(2), 129 * Math.sqrt(2), 181);
        // Screen rotation by 90 degrees. Physical U maps to 2V and V maps to -U/2.
        s.d.x1[slot] = s.d.x4[slot] = s.d.y3[slot] = s.d.y4[slot] = 64;
        s.d.x2[slot] = s.d.x3[slot] = s.d.y1[slot] = s.d.y2[slot] = -64;
        check(s, 6, -258, 64.5, 181);
        // Effective shear after composition. The physical shear coefficient is one half.
        s.rect(slot, -64, -64, 128, 128);
        s.d.x1[slot] -= 64;
        s.d.x4[slot] -= 64;
        s.d.x2[slot] += 64;
        s.d.x3[slot] += 64;
        check(s, 6, 129, 64.5, 181);
        // A moved TR stretches the upper triangle and shears the lower one.
        s.rect(slot, -64, -64, 128, 128);
        s.d.x3[slot] += 64;
        checkAt(s, 6, 129 / Math.sqrt(1.5), 129 * Math.sqrt(1.5), 181, -32, 32);
        checkAt(s, 6, 129, 96.75, 181, 32, -32);
        s.rect(slot, -64, -64, 128, 128);
        s.material(slot).surface = Surface.SPRITE;
        s.publish();
        Pixmap sprite = s.read();
        s.material(slot).surface = Surface.GROUND;
        s.publish();
        Pixmap ground = s.read();
        s.material(slot).surface = Surface.SPRITE;
        s.publish();
        Pixmap again = s.read();
        assertTrue(maxDelta(sprite, ground) > 10);
        assertEquals(0, maxDelta(sprite, again));
        sprite.dispose();
        ground.dispose();
        again.dispose();
        s.queue.lighting.diagnostic = 0;
    }

    private static void check(GroundGlScene s, int asset, double u, double v, double z) {
        checkAt(s, asset, u, v, z, 0, 0);
    }

    private static void checkAt(GroundGlScene s, int asset, double u, double v, double z, int sx, int sy) {
        double len = Math.sqrt(u * u + v * v + z * z);
        double x = (u + v) / (Math.sqrt(2) * len), y = (v - u) / (Math.sqrt(2) * len);
        s.asset(s.floors[0]).assetId = asset;
        if (!s.forward) {
            s.queue.lighting.diagnostic = 2;
            s.publish();
            Pixmap diagnostic = s.read();
            int pixel = diagnostic.getPixel(64 + sx, 64 + sy);
            for (double value : new double[]{x, y, z / len}) {
                assertEquals("Normal " + asset, 127.5 * (value + 1), pixel >>> 24, 1.1);
                pixel <<= 8;
            }
            diagnostic.dispose();
            return;
        }
        for (int sign : new int[]{-1, 1}) {
            s.illuminate(sx + sign * 100, sy + sign * 50, 75, 500);
            s.publish();
            Pixmap lit = s.read();
            double cosine = (sign * 100 * x + 75 * z / len) / 125;
            double ramp = Math.max(0, Math.min(1, (cosine - .052335956) / (.087155743 - .052335956)));
            double expected = 255 * .75 * Math.max(.1, cosine) * ramp * ramp * (3 - 2 * ramp);
            assertEquals("Lit normal " + asset, expected, red(lit, 64 + sx, 64 + sy), 1.1);
            lit.dispose();
        }
    }

    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static void horizon(GroundGlScene s) throws Exception {
        FrameBuffer hdr = s.forward ? ((ForwardWorldTarget) field(s.submit.forwardRenderer(), "target")).diagnosticBuffer()
                : (FrameBuffer) field(field(s.submit, "composition"), "field");
        FloatBuffer pixel = BufferUtils.newFloatBuffer(4);
        for (int altitude : new int[]{-64, 0, 64}) {
            for (int map : new int[]{0, GroundGlScene.TILT}) {
                s.layout(false, map, altitude);
                s.rect(s.floors[0], -64, -64, 128, 128);
                for (boolean cone : new boolean[]{false, true}) {
                    float last = 0;
                    for (int i = -10; i <= 40; i++) {
                        s.illuminate(128, -altitude, altitude + i * .25f, 512);
                        s.publish();
                        LightingFrame.Light l = s.queue.lighting.lights.first();
                        l.cone = cone;
                        l.dx = -.70710677f;
                        l.dy = .70710677f;
                        l.cosOuter = .7f;
                        l.cosInner = .9f;
                        float value = center(s, hdr, pixel);
                        if (i <= 0) {
                            assertEquals(0, value, 0);
                        }
                        assertTrue("Continuous horizon " + i + " " + value, value >= last - .001f && value - last < .08f);
                        last = value;
                    }
                    assertTrue(last > .06f);
                }
            }
            s.layout(false, 0, altitude);
            s.illuminate(0, -altitude, altitude + 100, 200);
            s.publish();
            assertEquals(.5f, center(s, hdr, pixel), .001);
            LightingFrame.Light light = s.queue.lighting.lights.first();
            light.cone = true;
            light.dz = 1;
            light.cosInner = .9f;
            light.cosOuter = .7f;
            assertEquals(0, center(s, hdr, pixel), 0);
            light.dz = -1;
            light.radius = 101;
            assertEquals(1f / 101, center(s, hdr, pixel), .0001);
            light.radius = 100;
            assertEquals(0, center(s, hdr, pixel), 0);
            light.z = altitude;
            assertEquals(0, center(s, hdr, pixel), 0);
        }
        System.out.println(s.name + " HDR horizon passed");
    }

    private static float center(GroundGlScene s, FrameBuffer hdr, FloatBuffer pixel) {
        s.output.begin();
        s.draw();
        hdr.bind();
        pixel.clear();
        Gdx.gl.glReadPixels(64, 64, 1, 1, GL20.GL_RGBA, GL20.GL_FLOAT, pixel);
        s.output.end();
        assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        assertTrue(Float.isFinite(pixel.get(0)));
        return pixel.get(0);
    }
}
