package games.pixscape.runtime.render.lighting;

import com.artemis.World;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.BufferUtils;
import games.pixscape.runtime.component.ShaderFloatParam;
import games.pixscape.runtime.component.ShaderParamsComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.render.InternalTextures;
import games.pixscape.runtime.render.batch.GLCaps;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.AtlasRuntimeService.TextureArrayBundle;
import games.pixscape.runtime.service.ShaderRegistry;
import games.pixscape.runtime.service.TextureRegistry;
import org.junit.Assert;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.FloatBuffer;

/** A shadow-only draw after the registry has released all color pages. No receivers need these handles. */
public final class ShadowArrayGlCheck extends ApplicationAdapter {
    private static final int SIZE = 256;
    private Throwable failure;
    private TextureArrayBundle active;
    private final LightingFrame frame = new LightingFrame();
    private final RenderStats stats = new RenderStats();

    public static void verify() {
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setInitialVisible(false);
        config.disableAudio(true);
        config.setWindowedMode(64, 64);
        config.setOpenGLEmulation(Lwjgl3ApplicationConfiguration.GLEmulation.GL30, 3, 3);
        ShadowArrayGlCheck check = new ShadowArrayGlCheck();
        new Lwjgl3Application(check, config);
        if (check.failure != null) {
            throw new AssertionError("Native shadow array", check.failure);
        }
    }

    @Override
    public void create() {
        World world = new World();
        LightingRenderer renderer = new LightingRenderer(() -> active, false);
        Array<Texture> pages = new Array<>();
        TextureArrayBundle first = null, next = null;
        try {
            ShaderRegistry.initDefaults();
            InternalTextures.initIfNeeded();
            for (int i = 0; i < 17; i++) {
                Pixmap pixels = new Pixmap(16, 16, Pixmap.Format.RGBA8888);
                pixels.setColor(Color.WHITE);
                pixels.fillRectangle(i == 16 ? 8 : 0, 0, 8, 16);
                Texture texture = new Texture(pixels);
                pages.add(texture);
                int handle = TextureRegistry.handleOf(texture);
                addCaster(frame, plane(i == 0 ? 0 : 50 + i, i == 0 ? 16 : 1, 32), handle, i + 1);
            }
            addCaster(frame, plane(0, 24, 16), TextureRegistry.WHITE_HANDLE, 99);
            first = AtlasRuntimeService.buildTextureArrayFromTextures(pages, 16, 16, GLCaps.detect());
            active = first;
            pages.reverse();
            next = AtlasRuntimeService.buildTextureArrayFromTextures(pages, 16, 16, GLCaps.detect());
            PointLightComponent component = world.getMapper(PointLightComponent.class).create(world.create());
            component.shadowQuality = 1;
            component.shadowResolution = SIZE;
            world.process();
            LightingFrame.Light light = new LightingFrame.Light();
            light.quality = 1;
            light.resolution = SIZE;
            light.radius = 250;
            light.z = 64;
            frame.lights.add(light);
            renderer.prepareShadows(world);
            LightingFrame.Caster front = frame.casters.first();
            int original = front.texture;
            for (int invalid : new int[]{0, 4095}) {
                front.texture = invalid;
                Assert.assertThrows(LightingAdmissionException.class, () -> renderer.prepareFrame(frame));
            }
            front.texture = original;
            for (Texture page : pages) {
                int handle = TextureRegistry.findHandle(page);
                TextureRegistry.release(page);
                Assert.assertNull(TextureRegistry.getByHandle(handle));
                Assert.assertTrue(page.getTextureObjectHandle() != 0);
            }
            renderer.prepareFrame(frame);
            Assert.assertTrue(light.arrayShadows);
            Assert.assertEquals(1, front.shadowLayer);
            Assert.assertEquals(0, frame.casters.peek().shadowLayer);
            // A relink after EGL loss resets sampler uniforms to unit zero.
            Field field = LightingRenderer.class.getDeclaredField("secondShadow");
            field.setAccessible(true);
            var shader = (com.badlogic.gdx.graphics.glutils.ShaderProgram) field.get(renderer);
            shader.bind();
            shader.setUniformi("u_firstIdentity", 0);
            trace(renderer);
            var unit = BufferUtils.newIntBuffer(1);
            Gdx.gl.glGetUniformiv(shader.getHandle(), shader.getUniformLocation("u_firstIdentity"), unit);
            Assert.assertEquals(1, unit.get(0));
            assertDepths(renderer, SIZE / 8);
            active = next;
            Assert.assertThrows(LightingAdmissionException.class, () -> renderer.renderShadows(frame, stats));
            renderer.prepareFrame(frame);
            Assert.assertEquals(17, front.shadowLayer);
            renderer.renderShadows(frame, stats);
            assertDepths(renderer, SIZE / 8);
            front.texture = frame.casters.get(16).texture;
            renderer.prepareFrame(frame);
            Assert.assertEquals(1, front.shadowLayer);
            renderer.renderShadows(frame, stats);
            assertDepths(renderer, -SIZE / 8);
            checkCapacity(renderer, original);
            active = null;
            Assert.assertThrows(LightingAdmissionException.class, () -> renderer.prepareFrame(frame));
            Assert.assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        } catch (Throwable error) {
            failure = error;
        } finally {
            renderer.dispose();
            world.dispose();
            if (first != null) {
                first.textureArray.dispose();
            }
            if (next != null) {
                next.textureArray.dispose();
            }
            for (Texture page : pages) {
                TextureRegistry.release(page);
                page.getTextureData().consumePixmap().dispose();
                page.dispose();
            }
            ShaderRegistry.disposeAll();
            InternalTextures.dispose();
            TextureRegistry.clear();
            Gdx.app.exit();
        }
    }

    private void checkCapacity(LightingRenderer renderer, int handle) {
        frame.casters.clear();
        int shader = ShaderRegistry.indexOf("Lit Pulse");
        Assert.assertNotNull(ShaderRegistry.getSurface(shader));
        for (int i = 0; i < 1024; i++) {
            LightingSurface surface = plane(48, 1, 32);
            surface.materialShader = shader;
            surface.materialParameters = new ShaderParamsComponent();
            surface.materialParameters.floats.add(new ShaderFloatParam("speed", 10 + i));
            addCaster(frame, surface, handle, i + 1);
        }
        checkBatches(renderer, 2);
        // Equal override rows share one entry. Geometry alone now limits the mesh.
        for (LightingFrame.Caster caster : frame.casters) {
            caster.surface.materialParameters = frame.casters.first().surface.materialParameters;
        }
        checkBatches(renderer, 1);
        for (int i = 0; i < 1025; i++) {
            frame.casters.add(frame.casters.first());
        }
        checkBatches(renderer, 2);
        addCaster(frame, plane(48, 1, 32), handle, 1025);
        checkBatches(renderer, 3);
    }

    private void checkBatches(LightingRenderer renderer, int expected) {
        frame.staticCasterRevision++;
        stats.reset();
        renderer.prepareFrame(frame);
        Assert.assertEquals(expected * 12288L * 20 * 4, renderer.shadowReplayBytes());
        renderer.renderShadows(frame, stats);
        Assert.assertEquals(expected, renderer.shadowUploads);
        Assert.assertEquals(expected * 12, renderer.shadowDraws);
        Assert.assertEquals(expected * 11, stats.replayDraws);
        Assert.assertEquals(0, renderer.twoDepthShadowUploads);
    }

    private void trace(LightingRenderer renderer) {
        GL30 gl = Gdx.gl30;
        int[] calls = new int[5];
        int[] unit = new int[1];
        int identity = renderer.shadowIdentityTexture().getTextureObjectHandle();
        GL30 proxy = (GL30) Proxy.newProxyInstance(GL30.class.getClassLoader(), new Class[]{GL30.class},
                (p, method, args) -> {
                    switch (method.getName()) {
                        case "glActiveTexture":
                            unit[0] = (int) args[0] - GL20.GL_TEXTURE0;
                            break;
                        case "glBindTexture":
                            if ((int) args[0] == GL30.GL_TEXTURE_2D_ARRAY) {
                                Assert.assertEquals(active.textureArray.getTextureObjectHandle(), args[1]);
                                Assert.assertEquals(0, unit[0]);
                                calls[0]++;
                            } else if (unit[0] == 11) {
                                Assert.assertEquals(GL20.GL_TEXTURE_2D, args[0]);
                                calls[4]++;
                            } else {
                                Assert.assertEquals(1, unit[0]);
                                Assert.assertEquals(identity, args[1]);
                                calls[1]++;
                            }
                            break;
                        case "glDrawArrays":
                            calls[2]++;
                            break;
                        case "glBufferData":
                        case "glBufferSubData":
                            calls[3]++;
                            break;
                        default:
                            break;
                    }
                    try {
                        return method.invoke(gl, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        try {
            Gdx.gl = Gdx.gl20 = Gdx.gl30 = proxy;
            renderer.renderShadows(frame, stats);
        } finally {
            Gdx.gl = Gdx.gl20 = Gdx.gl30 = gl;
        }
        Assert.assertArrayEquals(new int[]{12, 1, 12, 1, 12}, calls);
        Assert.assertEquals(11, stats.replayDraws);
        Assert.assertEquals(6, renderer.twoDepthShadowDraws);
        Assert.assertEquals(0, renderer.twoDepthShadowUploadedBytes);
    }

    private static void assertDepths(LightingRenderer renderer, int offset) throws Exception {
        Assert.assertEquals(1, sample(renderer, "atlas", 1, offset), .001f);
        Assert.assertEquals(99, sample(renderer, "atlas", 1, -offset), .001f);
        Assert.assertEquals(.132f, sample(renderer, "atlas", 0, offset), .005f);
        Assert.assertEquals(.198f, sample(renderer, "secondAtlas", 0, offset), .005f);
    }

    private static LightingSurface plane(float x, float half, float z) {
        float[] vertices = new float[48];
        for (int i = 0; i < 6; i++) {
            int o = i * 8;
            float u = i == 2 || i == 4 || i == 5 ? 1 : 0;
            float v = i == 1 || i == 2 || i == 4 ? 1 : 0;
            vertices[o] = x + (u * 2 - 1) * half;
            vertices[o + 1] = (v * 2 - 1) * half;
            vertices[o + 2] = z;
            vertices[o + 3] = u;
            vertices[o + 4] = v;
            vertices[o + 7] = 1;
        }
        LightingSurface surface = new LightingSurface(vertices);
        surface.imageQuad = true;
        surface.forwardTopology = ForwardTopology.NATIVE;
        surface.twoSided = true;
        return surface;
    }

    private static void addCaster(LightingFrame frame, LightingSurface surface, int handle, int group) {
        surface.shadowCaster = true;
        surface.selfShadowExclusionId = group;
        LightingFrame.Caster caster = new LightingFrame.Caster();
        caster.texture = handle;
        caster.u2 = caster.v2 = 1;
        caster.surface = surface;
        caster.bounds();
        frame.casters.add(caster);
    }

    private static float sample(LightingRenderer renderer, String field, int attachment, int offset) throws Exception {
        Field member = LightingRenderer.class.getDeclaredField(field);
        member.setAccessible(true);
        FrameBuffer target = (FrameBuffer) member.get(renderer);
        FloatBuffer pixel = BufferUtils.newFloatBuffer(1);
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, target.getFramebufferHandle());
        Gdx.gl30.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0 + attachment);
        Gdx.gl.glReadPixels(SIZE * 5 / 2 + offset, SIZE * 3 / 2, 1, 1, GL30.GL_RED, GL20.GL_FLOAT, pixel);
        Gdx.gl30.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, 0);
        return pixel.get(0);
    }
}
