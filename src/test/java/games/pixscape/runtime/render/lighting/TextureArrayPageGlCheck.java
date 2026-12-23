package games.pixscape.runtime.render.lighting;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.BufferUtils;
import games.pixscape.runtime.component.ShaderFloatParam;
import games.pixscape.runtime.component.ShaderParamsComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.InternalTextures;
import games.pixscape.runtime.render.LayerStateSOA;
import games.pixscape.runtime.render.ShaderMode;
import games.pixscape.runtime.render.batch.GLCaps;
import games.pixscape.runtime.render.batch.TextureArrayMeshBatch;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.render.batch.performance.RenderStatsSink;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.ShaderRegistry;
import games.pixscape.runtime.service.TextureRegistry;
import games.pixscape.runtime.system.RenderSubmitSystem;
import org.junit.Assert;

import java.io.File;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.nio.FloatBuffer;

/** Standalone desktop check. The only argument is a fresh directory for captures and observations. */
public final class TextureArrayPageGlCheck extends ApplicationAdapter {
    private static final int SIZE = 256;
    private static final int WIDTH = 288;
    private final Array<Texture> pages = new Array<>();
    private final Array<Pixmap> sources = new Array<>();
    private final File output;
    private Throwable failure;

    private TextureArrayPageGlCheck(File output) {
        this.output = output;
    }

    public static void main(String[] args) {
        File directory = new File(args[0]);
        Assert.assertTrue("Use a new capture directory", directory.mkdirs());
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setInitialVisible(false);
        config.disableAudio(true);
        config.setWindowedMode(WIDTH, 64);
        config.setOpenGLEmulation(Lwjgl3ApplicationConfiguration.GLEmulation.GL30, 3, 3);
        TextureArrayPageGlCheck check = new TextureArrayPageGlCheck(directory);
        new Lwjgl3Application(check, config);
        if (check.failure != null) {
            throw new AssertionError("Page selection", check.failure);
        }
    }

    @Override
    public void create() {
        try (PrintWriter log = new PrintWriter(new File(output, "observations.csv"), "UTF-8")) {
            ShaderRegistry.initDefaults();
            log.println("case,pages,casters,draws,binds,shadowDraws,d2Draws,d2Uploads,d2Bytes,leftId,rightId,d1,d2,replayDraws,geometryUploads,shaderSwitches,flushes");
            for (int count : new int[]{1, 4, 5, 8, 9}) {
                while (pages.size < count) {
                    addPage(pages.size);
                }
                AtlasRuntimeService.TextureArrayBundle bundle =
                        AtlasRuntimeService.buildTextureArrayFromTextures(pages, 16, 16, GLCaps.detect());
                try {
                    render(bundle, log, "direct", false, -1, 0, 1, .5f);
                    render(bundle, log, "legacy", false, 1, 0, 1, .5f);
                    render(bundle, log, "forward", true, 2, 0, 1, .5f);
                    if (count == 9) {
                        render(bundle, log, "ambient", false, 0, 0, 1, .5f);
                        render(bundle, log, "litNoShadow", true, 0, 0, 1, .5f);
                        render(bundle, log, "frame1", true, 2, 1, 1, .5f);
                        render(bundle, log, "faded", true, 2, 0, .35f, .5f);
                        render(bundle, log, "threshold", true, 2, 0, .35f, .2f);
                        installMask();
                        render(bundle, log, "maskOpen", true, 2, 0, 1, .5f);
                        render(bundle, log, "maskClosed", true, 2, 0, 1, .5f);
                        render(bundle, log, "maskLegacy", false, 1, 0, 1, .5f);
                    }
                } finally {
                    bundle.textureArray.dispose();
                }
            }
            Assert.assertFalse(log.checkError());
        } catch (Throwable error) {
            failure = error;
        } finally {
            for (Texture page : pages) {
                page.dispose();
            }
            for (Pixmap pixmap : sources) {
                pixmap.dispose();
            }
            ShaderRegistry.disposeAll();
            InternalTextures.dispose();
            TextureRegistry.clear();
            Gdx.app.exit();
        }
    }

    private void installMask() {
        FileHandle root = Gdx.files.absolute(output.getAbsolutePath());
        FileHandle dir = root.child("shaders/custom/material/witness");
        dir.child("shader.json").writeString("{\"name\":\"witness\",\"contract\":\"surface-v1\","
                + "\"lighting\":\"UNLIT\",\"parameters\":{\"cut\":0}}", false, "UTF-8");
        dir.child("surface.glsl").writeString("return base;", false, "UTF-8");
        dir.child("mask.glsl").writeString("return step(pixscapeEntityFloat(PIXSCAPE_PARAM_cut),uv.x);", false, "UTF-8");
        ShaderRegistry.reloadForProject(root, "shaders");
        Assert.assertTrue(ShaderRegistry.isUnlit(ShaderRegistry.indexOf("witness")));
    }

    private void addPage(int page) {
        Pixmap pixels = new Pixmap(16, 16, Pixmap.Format.RGBA8888);
        sources.add(pixels);
        pixels.setBlending(Pixmap.Blending.None);
        pixels.setColor((page + 1) / 10f, 1f - page / 10f, .35f, 1);
        pixels.fillRectangle(page % 2 == 0 ? 0 : 8, 0, 8, 16);
        pixels.setColor(1, .5f, 0, .5f);
        pixels.fillRectangle(1, 0, 13, 2);
        pages.add(new Texture(pixels));
    }

    private void render(AtlasRuntimeService.TextureArrayBundle bundle, PrintWriter log, String name,
                        boolean forward, int quality, int frame, float opacity, float threshold) throws Exception {
        FrameRenderQueue queue = new FrameRenderQueue(16);
        queue.setLightingEnabled(quality >= 0);
        LayerStateSOA layers = new LayerStateSOA(1);
        layers.enabled[0] = true;
        OrthographicCamera camera = new OrthographicCamera(WIDTH, 64);
        camera.position.set(WIDTH / 2f, 32, 0);
        camera.update();
        TextureArrayMeshBatch batch = new TextureArrayMeshBatch(64);
        batch.setTextureArrayBundle(bundle);
        RenderStats stats = new RenderStats();
        RenderSubmitSystem submit = new RenderSubmitSystem(layers, queue, camera, .3f, .3f, .3f,
                batch, stats, new RenderStatsSink(100), forward);
        World world = new World(new WorldConfigurationBuilder().with(submit).build());
        try {
            submit.setEnabled(false);
            PointLightComponent component = world.getMapper(PointLightComponent.class).create(world.create());
            component.shadowQuality = Math.max(0, quality);
            component.shadowResolution = SIZE;
            component.radius = 250;
            world.process();
            int shader = ShaderRegistry.indexOf(ShaderMode.TEXTURE_ARRAY.defaultShaderName());
            for (int i = 0; i < pages.size; i++) {
                int handle = TextureRegistry.handleOf(pages.get(i == 0 ? frame : i));
                int x = i * 32;
                boolean flip = i == 2;
                queue.addQuad(handle, shader, 0, 0, 0, 0, 0, x, 0, x, 64, x + 32, 64, x + 32, 0,
                        flip ? 1 : 0, 0, flip ? 0 : 1, 1, Color.WHITE.toFloatBits(), (byte) 0,
                        FrameRenderQueue.SOURCE_TILED, i, i);
                queue.ignoreAmbientLighting[i] = i == 3 && quality == 0 && !forward;
                LightingSurface receiver = plane((i - 4) * 8, 4, 0);
                receiver.groundReceiver = i == 0;
                queue.lighting.tiles.put(i, receiver);
                LightingSurface caster = plane(i == 0 ? 0 : 34 + i * 3, i == 0 ? 16 : 1, 32);
                if (i == 0 && name.startsWith("mask")) {
                    caster.materialShader = ShaderRegistry.indexOf("witness");
                    caster.materialParameters = new ShaderParamsComponent();
                    caster.materialParameters.floats.add(new ShaderFloatParam("cut", name.equals("maskOpen") ? 0f : .6f));
                }
                caster.alphaThreshold = threshold;
                caster.materialColor = Color.toFloatBits(1f, 1f, 1f, opacity);
                addCaster(queue.lighting, caster, handle, i + 1);
            }
            // A second, opaque plane isolates the effect of swapping the foreground page.
            if (pages.size == 9) {
                addCaster(queue.lighting, plane(0, 24, 16), InternalTextures.whiteHandle(), 99);
            }
            LightingFrame lightFrame = queue.lighting;
            lightFrame.staticCasterCount = lightFrame.casters.size;
            lightFrame.staticCasterRevision = 1;
            lightFrame.casterIndex.rebuild(lightFrame, lightFrame.staticCasterCount);
            if (quality > 0 || forward) {
                LightingFrame.Light light = new LightingFrame.Light();
                light.z = 64;
                light.radius = 250;
                light.r = light.g = light.b = light.falloff = light.intensity = 1;
                light.resolution = SIZE;
                light.quality = Math.max(0, quality);
                lightFrame.lights.add(light);
            }
            submit.prepareComposition();
            if (quality > 0) {
                submit.lightingRenderer().prepareFrame(lightFrame);
            }
            Gdx.gl.glViewport(0, 0, WIDTH, 64);
            Gdx.gl.glClearColor(0, 0, 0, 0);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
            submit.setEnabled(true);
            world.process();
            String key = name + "-" + pages.size;
            capture(key, quality < 0);
            LightingRenderer renderer = submit.lightingRenderer();
            float left = 0, right = 0, d1 = 0, d2 = 0;
            if (quality > 0) {
                Assert.assertEquals(lightFrame.casters.size, renderer.selectedCasters);
                Assert.assertTrue(renderer.twoDepthShadowDraws > 0);
                Assert.assertTrue(stats.replayDraws >= renderer.twoDepthShadowDraws);
                Assert.assertEquals(0, renderer.twoDepthShadowUploads);
                Assert.assertEquals(0, renderer.twoDepthShadowUploadedBytes);
                int offset = SIZE / 8;
                left = sample(renderer, "atlas", 1, offset);
                right = sample(renderer, "atlas", 1, -offset);
                boolean visible = opacity > threshold && !name.equals("maskClosed") && !name.equals("maskLegacy");
                int back = pages.size == 9 ? 99 : 0;
                Assert.assertEquals(key + " left", visible && frame == 0 ? 1 : back, left, .001f);
                Assert.assertEquals(key + " right", visible && frame == 1 ? 1 : back, right, .001f);
                int probe = frame == 0 ? offset : -offset;
                d1 = sample(renderer, "atlas", 0, probe);
                d2 = sample(renderer, "secondAtlas", 0, probe);
                if (visible && pages.size == 9) {
                    Assert.assertEquals(.132f, d1, .005f);
                    Assert.assertEquals(.198f, d2, .005f);
                }
            }
            if (renderer == null) {
                log.println(key + "," + pages.size + ",0," + stats.drawCalls + "," + stats.textureBinds
                        + ",0,0,0,0,0,0,0,0" + counters(stats));
            } else {
                log.println(key + "," + pages.size + "," + renderer.selectedCasters + "," + stats.drawCalls
                        + "," + stats.textureBinds + "," + renderer.shadowDraws + "," + renderer.twoDepthShadowDraws
                        + "," + renderer.twoDepthShadowUploads + "," + renderer.twoDepthShadowUploadedBytes
                        + "," + left + "," + right + "," + d1 + "," + d2 + counters(stats));
            }
            Assert.assertEquals(key, GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        } finally {
            world.dispose();
            batch.close();
        }
    }

    private static String counters(RenderStats stats) {
        return "," + stats.replayDraws + "," + stats.bufferUploads + "," + stats.shaderSwitches + "," + stats.flushes;
    }

    private void capture(String key, boolean direct) {
        Pixmap frame = Pixmap.createFromFrameBuffer(0, 0, WIDTH, 64);
        try {
            PixmapIO.writePNG(Gdx.files.absolute(new File(output, key + ".png").getAbsolutePath()), frame, -1, true);
            if (direct) {
                for (int i = 0; i < pages.size; i++) {
                    int x = i * 32 + ((i % 2 == 0 && i != 2) ? 8 : 24);
                    int rgba = frame.getPixel(x, 32);
                    Assert.assertEquals(key + " red " + i, (i + 1) * 25.5, rgba >>> 24, 2);
                    Assert.assertEquals(key + " hole " + i, 0, frame.getPixel(i * 64 + 32 - x, 32) >>> 24);
                }
            }
        } finally {
            frame.dispose();
        }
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
