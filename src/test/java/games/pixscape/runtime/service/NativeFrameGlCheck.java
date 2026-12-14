package games.pixscape.runtime.service;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.Array;
import games.pixscape.runtime.animation.AnimationClipDefData;
import games.pixscape.runtime.animation.AnimationDefData;
import games.pixscape.runtime.component.AnimationComponent;
import games.pixscape.runtime.component.AssetRefComponent;
import games.pixscape.runtime.component.ParticleEmitterComponent;
import games.pixscape.runtime.component.RenderMaterialComponent;
import games.pixscape.runtime.component.TextureRegionComponent;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.particle.MissingParticleAtlasRegionException;
import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.particle.ParticleEmitter;
import games.pixscape.runtime.render.InternalTextures;
import games.pixscape.runtime.render.ShaderMode;
import games.pixscape.runtime.render.VfxRenderState;
import games.pixscape.runtime.render.batch.GLCaps;
import games.pixscape.runtime.render.batch.TextureArrayMeshBatch;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.system.AnimationSystem;
import games.pixscape.runtime.system.DirtyTrackerSystem;
import games.pixscape.runtime.render.BlendMode;
import games.pixscape.runtime.system.RenderParticleSyncSystem;
import org.junit.Assert;

import java.io.File;
import java.io.PrintWriter;

/** Desktop regression. Supply a fresh directory and optionally "control" to keep classic access. */
public final class NativeFrameGlCheck extends ApplicationAdapter {
    private static final String TAG = "test";
    private FileHandle out;
    private boolean control;
    private Throwable failure;

    public static void main(String[] args) {
        NativeFrameGlCheck check = new NativeFrameGlCheck();
        check.out = new FileHandle(new File(args[0]));
        Assert.assertFalse(check.out.exists());
        check.out.mkdirs();
        check.control = args.length == 2 && "control".equals(args[1]);
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setInitialVisible(false);
        config.disableAudio(true);
        config.setWindowedMode(384, 96);
        config.setOpenGLEmulation(Lwjgl3ApplicationConfiguration.GLEmulation.GL30, 3, 3);
        new Lwjgl3Application(check, config);
        if (check.failure != null) {
            throw new AssertionError(check.failure);
        }
    }

    private static final class Publication extends AtlasRuntimeService {
        void install(TextureAtlas atlas, Array<Texture> pages, boolean detach) {
            loadBorrowed(TAG, atlas);
            TextureArrayBundle b = buildTextureArrayFromTextures(pages, 16, 16, GLCaps.detect());
            bundles.put(TAG, b);
            b.publicationToken();
            AtlasAssetBinding binding = resolveBinding(7, TAG);
            for (int i = 0; i < binding.regionCount(); i++) {
                AtlasRegionMetadata m = binding.frameAt(i);
                Assert.assertEquals(3 + 5 * i, m.index);
                Assert.assertEquals(m.page.layer(), b.handle2layer.get(m.textureHandle(), -1));
            }
            if (detach) {
                binding.detach();
                for (Texture page : pages) {
                    int handle = TextureRegistry.handleOf(page);
                    TextureRegistry.release(page);
                    Assert.assertNull(TextureRegistry.getByHandle(handle));
                }
                atlas.getRegions().clear();
                atlases.remove(TAG);
                Assert.assertThrows(IllegalStateException.class, binding::firstRegion);
                Assert.assertNull(getAtlas(TAG));
            }
        }
    }

    static AnimationRegistry clips(int count) {
        AnimationDefData def = new AnimationDefData();
        def.assetId = 7;
        def.name = "run";
        def.frameCount = count;
        def.currentClip = "forward";
        for (boolean reverse : new boolean[]{false, true}) {
            AnimationClipDefData clip = new AnimationClipDefData();
            clip.name = reverse ? "reverse" : "forward";
            clip.start = reverse ? count - 1 : 0;
            clip.end = reverse ? 0 : count - 1;
            clip.flipX = reverse;
            def.clips.add(clip);
        }
        AnimationRegistry result = new AnimationRegistry();
        result.put(def);
        return result;
    }

    static int animated(World world) {
        int id = world.create();
        AssetRefComponent src = world.getMapper(AssetRefComponent.class).create(id);
        src.assetId = 7;
        src.atlasTag = TAG;
        AnimationComponent a = world.getMapper(AnimationComponent.class).create(id);
        a.currentClip = "forward";
        a.fps = 8;
        world.getMapper(TextureRegionComponent.class).create(id);
        world.getMapper(RenderMaterialComponent.class).create(id);
        return id;
    }

    @Override
    public void create() {
        try (PrintWriter log = new PrintWriter(out.child("commands.csv").file(), "UTF-8")) {
            ShaderRegistry.initDefaults();
            String file = Gdx.files.classpath("games/pixscape/runtime/particle/libgdx-standard.p").readString("UTF-8").trim();
            log.println("pages,filter,step,ordinal,layer,particles,draws,binds,flushes");
            for (int n : new int[]{1, 4, 5, 8, 9, 17}) {
                String multi = file + (n > 1 ? "\nspark.png" : "");
                out.child("test.p").writeString(file + "\n\n\n"
                        + multi.replace("spriteMode: single", "spriteMode: random").replace("additive: false", "additive: true")
                        + "\n\n\n" + multi.replace("spriteMode: single", "spriteMode: animated") + "\n", false);
                run(n, log);
            }
        } catch (Throwable t) {
            failure = t;
        } finally {
            ShaderRegistry.disposeAll();
            InternalTextures.dispose();
            Gdx.app.exit();
        }
    }

    private static TextureAtlas atlas(Array<Texture> pages, boolean reverse) {
        TextureAtlas atlas = new TextureAtlas();
        for (int k = 0; k < pages.size; k++) {
            int i = reverse ? pages.size - 1 - k : k;
            Texture page = pages.get(k);
            TextureAtlas.AtlasRegion region = atlas.addRegion("run__a7", page, 0, 0, i == 2 ? 12 : 16, 16);
            region.index = 3 + 5 * i;
            if (i == 2) {
                region.offsetX = 2;
                region.originalWidth = 16;
            }
            if (i == 0 || i == pages.size - 1) {
                atlas.addRegion(i == 0 ? "smoke" : "spark", page, 0, 0, 16, 16);
            }
        }
        return atlas;
    }

    private void run(int count, PrintWriter log) {
        MathUtils.random.setSeed(9124);
        Publication service = new Publication();
        Array<Texture> pages = new Array<>();
        Array<Pixmap> pixels = new Array<>();
        for (int i = 0; i < count; i++) {
            Pixmap p = new Pixmap(16, 16, Pixmap.Format.RGBA8888);
            pixels.add(p);
            p.setColor((i + 1) / 18f, 1f - i / 18f, .4f, .8f);
            p.fillRectangle(i % 2 == 0 ? 0 : 6, 0, 10, 16);
            pages.add(new Texture(p));
        }
        service.install(atlas(pages, false), pages, !control);
        VfxRenderState state = new VfxRenderState();
        RenderParticleSyncSystem sync = new RenderParticleSyncSystem(state,
                new OrthographicCamera(384, 96), 0, service, out);
        World world = new World(new WorldConfigurationBuilder().with(
                new DirtyTrackerSystem(16), new AnimationSystem(clips(count), service), sync).build());
        TextureArrayMeshBatch batch = new TextureArrayMeshBatch(128);
        try {
            int id = animated(world);
            AnimationComponent animation = world.getMapper(AnimationComponent.class).get(id);
            RenderMaterialComponent material = world.getMapper(RenderMaterialComponent.class).get(id);
            TextureRegionComponent region = world.getMapper(TextureRegionComponent.class).get(id);
            Array<String> paths = Array.with("test.p");
            sync.prepareRuntimeAvailability(TAG, paths);
            int fx = world.create();
            world.getMapper(TransformComponent.class).create(fx).x = 72;
            ParticleEmitterComponent emitter = world.getMapper(ParticleEmitterComponent.class).create(fx);
            emitter.atlasTag = TAG;
            emitter.effectPath = "test.p";
            emitter.ignoreAmbientLighting = true;
            ParticleEffect effect = sync.prepareEffect(fx);
            ParticleEmitter first = effect.getEmitters().first();
            first.getAngle().setHigh(72f);
            Assert.assertEquals(3, effect.getEmitters().size);
            Assert.assertEquals(0, first.getActiveCount());
            world.setDelta(.125f);
            for (int step = 0; step < count + 3; step++) {
                if (step == count) {
                    animation.currentClip = "reverse";
                    animation.stateTime = 0;
                    animation.frame = -1;
                    animation.loop = false;
                }
                world.process();
                AtlasRegionMetadata frame = service.resolveBinding(7, TAG).frameAt(animation.frame);
                Assert.assertEquals(frame.textureHandle(), material.textureHandle);
                Assert.assertEquals(frame.pixelWidth(), region.pixW);
                Assert.assertEquals(step < count ? frame.u1() : frame.u2(), region.u1, 0f);
                Assert.assertTrue(state.activeCount >= 3);
                Assert.assertTrue(state.ignoreAmbientLighting[0]);
                Assert.assertEquals(BlendMode.ALPHA.id, state.blend[0]);
                Assert.assertTrue(java.util.Arrays.stream(state.blend, 0, state.activeCount)
                        .anyMatch(value -> value == BlendMode.ADDITIVE_ALPHA.id));
                for (Texture.TextureFilter filter : new Texture.TextureFilter[]{Texture.TextureFilter.Nearest,
                        Texture.TextureFilter.Linear}) {
                    draw(service, batch, state, region, frame, step, count, filter, log);
                }
            }
            if (!control) {
                Assert.assertThrows(IllegalStateException.class, first::getSprites);
                Assert.assertThrows(IllegalStateException.class, first.getParticles()[0]::getTexture);
                AtlasRegionMetadata old = service.resolveBinding(7, TAG).frameAt(animation.frame);
                Assert.assertThrows(MissingParticleAtlasRegionException.class,
                        () -> service.loadBorrowed(TAG, new TextureAtlas()));
                Assert.assertTrue(old.isCurrent());
                animation.playing = false;
                int live = first.getActiveCount();
                double time = animation.stateTime;
                pages.reverse();
                service.install(atlas(pages, true), pages, true);
                Assert.assertThrows(IllegalStateException.class, old::textureHandle);
                sync.rebindAtlas(TAG, paths);
                Assert.assertSame(effect, sync.prepareEffect(fx));
                Assert.assertEquals(live, first.getActiveCount());
                Assert.assertEquals(72f, first.getAngle().getHighMin(), 0f);
                world.setDelta(0f);
                world.process();
                Assert.assertEquals(time, animation.stateTime, 0d);
                AtlasRegionMetadata next = service.resolveBinding(7, TAG).frameAt(animation.frame);
                Assert.assertEquals(next.textureHandle(), material.textureHandle);
                Assert.assertEquals(count, service.particleImage(TAG, "smoke").page.layer());
                Assert.assertEquals(service.particleImage(TAG, "smoke").textureHandle(), state.textureHandle[0]);
                draw(service, batch, state, region, next, count + 3, count, Texture.TextureFilter.Linear, log);
                animation.playing = true;
                world.setDelta(count);
                world.process();
                Assert.assertEquals(0, animation.frame);
            }
        } finally {
            world.dispose();
            batch.close();
            service.unloadAll();
            for (Texture texture : pages) {
                TextureRegistry.release(texture);
                texture.dispose();
            }
            for (Pixmap pixmap : pixels) {
                pixmap.dispose();
            }
        }
    }

    private void draw(Publication service, TextureArrayMeshBatch batch, VfxRenderState v,
                      TextureRegionComponent tr, AtlasRegionMetadata frame, int step, int count,
                      Texture.TextureFilter filter, PrintWriter log) {
        AtlasRuntimeService.TextureArrayBundle bundle = service.bundle(TAG);
        bundle.textureArray.setFilter(filter, filter);
        Gdx.gl.glClearColor(0, 0, 0, 1);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        RenderStats stats = new RenderStats();
        batch.setTextureArrayBundle(bundle);
        batch.setShader(ShaderRegistry.get(ShaderMode.TEXTURE_ARRAY.defaultShaderName()), stats);
        batch.begin(new Matrix4().setToOrtho2D(-192, -48, 384, 96), stats);
        batch.setBlendMode(true, GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA, stats);
        batch.setColor(1f, 1f, 1f, .8f);
        batch.draw(frame.textureHandle(), -120, -30, -120, 30, -60, 30, -60, -30,
                tr.u1, tr.v1, tr.u2, tr.v2, stats);
        for (int i = 0; i < v.activeCount; i++) {
            batch.setBlendMode(true, GL20.GL_SRC_ALPHA,
                    v.blend[i] == BlendMode.ADDITIVE_ALPHA.id ? GL20.GL_ONE : GL20.GL_ONE_MINUS_SRC_ALPHA, stats);
            batch.setPackedColor(v.colorPacked[i]);
            batch.draw(v.textureHandle[i], v.x1[i], v.y1[i], v.x2[i], v.y2[i], v.x3[i], v.y3[i],
                    v.x4[i], v.y4[i], v.u1[i], v.v1[i], v.u2[i], v.v2[i], stats);
        }
        batch.end(stats);
        Assert.assertTrue(stats.drawCalls > 0);
        Pixmap p = Pixmap.createFromFrameBuffer(0, 0, 384, 96);
        try {
            PixmapIO.writePNG(out.child(count + "-" + filter + "-" + step + ".png"), p);
        } finally {
            p.dispose();
        }
        Assert.assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        log.println(count + "," + filter + "," + step + "," + frame.ordinal + "," + frame.page.layer()
                + "," + v.activeCount + "," + stats.drawCalls + "," + stats.textureBinds + "," + stats.flushes);
    }
}
