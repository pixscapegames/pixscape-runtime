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
import com.badlogic.gdx.graphics.g2d.TextureAtlas.AtlasRegion;
import games.pixscape.runtime.service.NormalMapBinding;
import com.badlogic.gdx.utils.Array;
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
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;

/** Standalone desktop check. Pass a fresh output directory. The optional ta3 flag retains classic pages for historical captures. */
public final class ReceiverArrayGlCheck extends ApplicationAdapter {
    private static final int SIZE = 256;
    private static final int WIDTH = 544;
    private final int[] colors = new int[17];
    private final Array<Texture> normals = new Array<>();
    private boolean detached;
    private int arrayBinds, pageBinds, allocations, calls;
    private final Array<Texture> pages = new Array<>();
    private final Array<Pixmap> sources = new Array<>();
    private final File output;
    private Throwable failure;

    private ReceiverArrayGlCheck(File output) {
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
        ReceiverArrayGlCheck check = new ReceiverArrayGlCheck(directory);
        Assert.assertTrue(args.length == 1 || args.length == 2 && "ta3".equals(args[1]));
        check.detached = args.length == 1;
        new Lwjgl3Application(check, config);
        if (check.failure != null) {
            throw new AssertionError("Page selection", check.failure);
        }
    }

    @Override
    public void create() {
        try (PrintWriter log = new PrintWriter(new File(output, "observations.csv"), "UTF-8")) {
            ShaderRegistry.initDefaults();
            installMask();
            log.println("case,draws,binds,flushes,receivers,shadows,arrayBinds,pageBinds,allocations,glDraws,uploads,bytes");
            for (int count : new int[]{1, 4, 5, 8, 9, 17}) {
                while (pages.size < count) {
                    addPage(pages.size);
                }
                check(count, log);
            }
            Assert.assertFalse(log.checkError());
        } catch (Throwable error) {
            failure = error;
        } finally {
            for (Texture normal : normals) {
                normal.dispose();
            }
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
        pixels.setColor((page + 1) / 18f, 1f - page / 18f, .35f, 1);
        pixels.fillRectangle(page % 2 == 0 ? 0 : 8, 0, 8, 16);
        pixels.setColor(1, .5f, 0, .5f);
        pixels.fillRectangle(1, 0, 13, 2);
        Texture color = new Texture(pixels);
        // Match the native atlas and array sampler policy. Nearest is a separate diagnostic.
        color.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        pages.add(color);
        if (page < 5) {
            pixels = new Pixmap(16, 16, Pixmap.Format.RGBA8888);
            sources.add(pixels);
            pixels.setColor(.5f, .5f, 1, 1);
            pixels.fill();
            pixels.setColor(.15f, .6f, .7f, 1);
            if (page > 0) {
                pixels.fillRectangle(0, 0, page * 3, 16);
            }
            normals.add(new Texture(pixels));
        }
    }

    private void check(int count, PrintWriter log) throws Exception {
        Array<Texture> published = new Array<>(pages);
        published.addAll(normals);
        AtlasRuntimeService.TextureArrayBundle bundle =
                AtlasRuntimeService.buildTextureArrayFromTextures(published, 16, 16, GLCaps.detect());
        try {
            for (int i = 0; i < count; i++) {
                colors[i] = TextureRegistry.handleOf(pages.get(i));
                if (detached) {
                    TextureRegistry.release(pages.get(i));
                    Assert.assertNull(TextureRegistry.getByHandle(colors[i]));
                }
            }
            render(bundle, log, "legacy", 1, count);
            render(bundle, log, "ambient", -1, count);
            if (count == 17) {
                render(bundle, log, "mapped", 2, count);
                render(bundle, log, "mixed", 0, count);
                render(bundle, log, "order", -1, count);
                render(bundle, log, "inverse", -1, count);
                render(bundle, log, "replay", -1, count);
                render(bundle, log, "wrong", -1, count);
                render(bundle, log, "capacity", 0, 2050);
                render(bundle, log, "inactive", 0, count);
                render(bundle, log, "sharedColor", 0, count);
                render(bundle, log, "parameters", 0, 1026);
                render(bundle, log, "repeat", -1, count);
            }
        } finally {
            bundle.textureArray.dispose();
        }
    }

    private GL30 observe(final GL30 gl) {
        return (GL30) Proxy.newProxyInstance(GL30.class.getClassLoader(), new Class[]{GL30.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("glBindTexture")) {
                        if ((int) args[0] == GL30.GL_TEXTURE_2D_ARRAY && (int) args[1] != 0) {
                            arrayBinds++;
                        } else {
                            for (Texture page : pages) {
                                if (page.getTextureObjectHandle() == (int) args[1]) {
                                    pageBinds++;
                                }
                            }
                        }
                    } else if (name.equals("glGenTexture") || name.startsWith("glTexImage")
                            || name.startsWith("glTexSubImage3")) {
                        allocations++;
                    } else if (name.equals("glDrawElements") || name.equals("glDrawArrays")) {
                        calls++;
                    }
                    return method.invoke(gl, args);
                });
    }

    private void render(AtlasRuntimeService.TextureArrayBundle bundle, PrintWriter log, String name,
                        int quality, int count) throws Exception {
        boolean shared = name.equals("sharedColor"), parameters = name.equals("parameters");
        boolean mapped = name.equals("mapped") || shared, overlap = name.equals("order") || name.equals("inverse");
        boolean replay = name.equals("replay") || name.equals("mixed");
        Constructor<NormalMapBinding> binding = NormalMapBinding.class.getDeclaredConstructor(AtlasRegion.class, AtlasRegion.class);
        binding.setAccessible(true);
        FrameRenderQueue queue = new FrameRenderQueue(count);
        queue.setLightingEnabled(true);
        LayerStateSOA layers = new LayerStateSOA(1);
        layers.enabled[0] = true;
        OrthographicCamera camera = new OrthographicCamera(WIDTH, 64);
        camera.position.set(WIDTH / 2f, 32, 0);
        camera.update();
        TextureArrayMeshBatch batch = new TextureArrayMeshBatch(64);
        batch.setTextureArrayBundle(bundle);
        RenderStats stats = new RenderStats();
        RenderSubmitSystem submit = new RenderSubmitSystem(layers, queue, camera, .3f, .3f, .3f,
                batch, stats, new RenderStatsSink(100), false);
        World world = new World(new WorldConfigurationBuilder().with(submit).build());
        try {
            submit.setEnabled(false);
            PointLightComponent component = world.getMapper(PointLightComponent.class).create(world.create());
            component.shadowQuality = Math.max(0, quality);
            component.shadowResolution = SIZE;
            component.radius = 250;
            world.process();
            int shader = ShaderRegistry.indexOf(ShaderMode.TEXTURE_ARRAY.defaultShaderName());
            for (int i = 0; i < count; i++) {
                int id = name.equals("inverse") ? count - 1 - i : i;
                int page = id % pages.size;
                int handle = colors[shared ? 6 : name.equals("wrong") ? (page + 1) % pages.size : page];
                int x = overlap ? (id / 3) * 32 : page * 32;
                boolean flip = id == 2, custom = parameters || replay && id % 4 == 2;
                int blend = overlap ? 1 : replay && id > 14 ? id - 12 : 0;
                queue.addQuad(handle, custom ? ShaderRegistry.indexOf("witness") : shader, blend, 0, 0, 0, 0,
                        x, 0, x, 64, x + 32, 64, x + 32, 0, flip ? 1 : 0, 0, flip ? 0 : 1, 1,
                        overlap ? Color.toFloatBits(1, 1, 1, .6f) : Color.WHITE.toFloatBits(), (byte) (name.equals("repeat") && id == 2 ? 1 : 0),
                        FrameRenderQueue.SOURCE_TILED, i, i);
                queue.ignoreAmbientLighting[i] = !name.equals("legacy") && !name.equals("inactive")
                        && !mapped && (id % 3 != 1 || blend > 2);
                LightingSurface receiver = plane((page - 8) * 8, 4, 0);
                receiver.groundReceiver = page % 2 == 0;
                if (custom) {
                    ShaderParamsComponent params = new ShaderParamsComponent();
                    params.floats.add(new ShaderFloatParam("cut", parameters ? id / 4096f : id / 20f));
                    queue.shaderParameters[i] = params;
                    receiver.receiveLight = false;
                }
                if (mapped && page % 3 != 1) {
                    receiver.normalMap = binding.newInstance(new AtlasRegion(pages.get(page), 0, 0, 16, 16),
                            new AtlasRegion(normals.get(page % 5), 0, 0, 16, 16));
                }
                queue.lighting.tiles.put(i, receiver);
                if (quality > 0) {
                    addCaster(queue.lighting, plane(page * 6, 4, 32), handle, page + 1);
                }
            }
            LightingFrame lightFrame = queue.lighting;
            lightFrame.staticCasterCount = lightFrame.casters.size;
            lightFrame.staticCasterRevision = 1;
            lightFrame.casterIndex.rebuild(lightFrame, lightFrame.staticCasterCount);
            if (quality >= 0) {
                LightingFrame.Light light = new LightingFrame.Light();
                light.z = 64;
                light.radius = 250;
                light.r = light.g = light.b = light.falloff = light.intensity = 1;
                light.resolution = SIZE;
                light.quality = Math.max(0, quality);
                lightFrame.lights.add(light);
            }
            submit.prepareComposition();
            if (quality >= 0) {
                submit.lightingRenderer().prepareFrame(lightFrame);
            }
            Gdx.gl.glViewport(0, 0, WIDTH, 64);
            Gdx.gl.glClearColor(0, 0, 0, 0);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
            submit.setEnabled(true);
            GL30 gl = Gdx.gl30;
            arrayBinds = pageBinds = allocations = calls = 0;
            Gdx.gl = Gdx.gl20 = Gdx.gl30 = observe(gl);
            try {
                world.process();
            } finally {
                Gdx.gl = Gdx.gl20 = Gdx.gl30 = gl;
            }
            String key = name + "-" + count;
            Pixmap frame = Pixmap.createFromFrameBuffer(0, 0, WIDTH, 64);
            try {
                PixmapIO.writePNG(Gdx.files.absolute(new File(output, key + ".png").getAbsolutePath()), frame, -1, true);
                Assert.assertTrue(key, (frame.getPixel(8, 32) >>> 8) != 0 || (frame.getPixel(24, 32) >>> 8) != 0);
            } finally {
                frame.dispose();
            }
            log.println(key + "," + stats.drawCalls + "," + stats.textureBinds + "," + stats.flushes
                    + "," + stats.receiverDraws + "," + stats.shadowDraws + "," + arrayBinds + "," + pageBinds
                    + "," + allocations + "," + calls + "," + stats.bufferUploads + "," + stats.bufferUploadBytes);
            Assert.assertEquals(key, GL20.GL_NO_ERROR, gl.glGetError());
            if (detached) {
                Assert.assertEquals(key, 0, pageBinds);
                Assert.assertTrue(key, arrayBinds >= 2);
                Assert.assertEquals(key, 0, allocations);
                if (name.equals("capacity") || parameters) {
                    Assert.assertEquals(key, 2, stats.receiverDraws);
                }
                if (mapped || name.equals("legacy")) {
                    Assert.assertEquals(1, stats.receiverDraws);
                }
                if (name.equals("ambient")) {
                    Assert.assertEquals(1, stats.ambientDraws);
                }
                if (count == 17 && (name.equals("ambient") || name.equals("inactive"))) {
                    // New identity, same physical object. Even this change invalidates prepared draws.
                    batch.setTextureArrayBundle(new AtlasRuntimeService.TextureArrayBundle(
                            bundle.textureArray, bundle.handle2layer));
                    Assert.assertThrows(LightingAdmissionException.class, world::process);
                    batch.setTextureArrayBundle(bundle);
                    submit.lightingRenderer().prepareFrame(lightFrame);
                    queue.textureHandle[0] = Integer.MAX_VALUE;
                    Assert.assertThrows(LightingAdmissionException.class, world::process);
                    queue.textureHandle[0] = colors[0];
                    world.process();
                    Assert.assertEquals(GL20.GL_NO_ERROR, gl.glGetError());
                }
            }
        } finally {
            world.dispose();
            batch.close();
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
}
