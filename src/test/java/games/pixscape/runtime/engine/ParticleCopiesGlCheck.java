package games.pixscape.runtime.engine;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.ScreenUtils;
import games.pixscape.runtime.api.AssetRegionRef;
import games.pixscape.runtime.api.ParticlesAPI;
import games.pixscape.runtime.api.Quad;
import games.pixscape.runtime.api.RenderAPI;
import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.particle.ParticleEmitter;
import games.pixscape.runtime.particle.ParticleEmitter.Particle;
import org.junit.Assert;

import java.io.File;
import java.net.URL;

final class ParticleCopiesGlCheck {
    static FileHandle fixture() throws Exception {
        FileHandle root = DrawingFixture.create(2);
        FileHandle project = root.child(PixscapeEngine.RUNTIME_DIR_NAME);
        FileHandle json = project.child("project.json");
        json.writeString(json.readString().replace("\"nextPhysicsShapeId\":1",
                "\"nextPhysicsShapeId\":1,\"runtimeAvailability\":{\"particles\":[\"test.p\",\"extra.p\"]}"), false);
        URL path = ParticleEffect.class.getResource("libgdx-standard.p");
        Assert.assertNotNull(path);
        String effect = new FileHandle(new File(path.toURI())).readString();
        project.child("effects/test.p").writeString(effect.replace("spriteMode: single", "spriteMode: animated")
                .replace("particles/smoke.png", "page1__a1.png\npage2__a2.png"), false);
        project.child("effects/extra.p").writeString(effect, false);
        FileHandle atlas = project.child("atlases/test.atlas");
        atlas.writeString(atlas.readString().replace("trim__a500", "smoke\nbounds:0,0,20,20\ntrim__a500"), false);
        return root;
    }

    private static void classicDrawing(FileHandle root) {
        FileHandle file = root.child(PixscapeEngine.RUNTIME_DIR_NAME).child("effects/extra.p");
        Texture texture = new Texture(8, 8, Pixmap.Format.RGBA8888);
        TextureAtlas atlas = new TextureAtlas();
        atlas.addRegion("smoke", texture, 0, 0, 8, 8);
        SpriteBatch batch = new SpriteBatch();
        try {
            ParticleEffect classic = new ParticleEffect();
            classic.load(file, atlas);
            ParticleEmitter emitter = classic.getEmitters().first();
            Assert.assertSame(texture, emitter.getSprites().first().getTexture());
            emitter.setSprites(emitter.getSprites());
            classic.start();
            classic.update(.01f);
            Particle p = emitter.getParticles()[0];
            Assert.assertSame(texture, p.getTexture());
            float before = emitter.durationTimer;
            batch.begin();
            classic.draw(batch);
            Assert.assertEquals(before, emitter.durationTimer, 0f);
            classic.draw(batch, .02f);
            batch.end();
            Assert.assertEquals(before + 20, emitter.durationTimer, 0f);
            Assert.assertTrue(batch.renderCalls > 0);
            classic.dispose();
            Assert.assertTrue(Gdx.gl.glIsTexture(texture.getTextureObjectHandle()));
        } finally {
            batch.dispose();
            atlas.dispose();
        }
    }

    void verify() throws Exception {
        FileHandle root = fixture();
        PixscapeEngine engine = new PixscapeEngine();
        ParticlesAPI api = engine.api().particles();
        ParticleEffect forgotten;
        try {
            Assert.assertThrows(IllegalStateException.class, () -> api.copyPrepared("test"));
            classicDrawing(root);
            engine.loadProject(root);
            engine.resize(128, 96);
            engine.loadScene("test");
            engine.setLightingEnabled(false);
            RenderAPI render = engine.api().render();
            Assert.assertThrows(IllegalArgumentException.class, () -> api.copyPrepared(" "));
            Assert.assertThrows(IllegalStateException.class, () -> api.copyPrepared("missing"));
            Assert.assertThrows(IllegalArgumentException.class, () -> api.releaseCopy(new ParticleEffect()));
            ParticleEffect a = api.copyPrepared("/test");
            ParticleEffect b = api.copyPrepared("test.p");
            ParticleEmitter emitter = a.getEmitters().first();
            Assert.assertEquals(0, emitter.getActiveCount());
            var source = api.spawn("test", 0, 0);
            ParticleEffect loan = source.particles().prepareEffect();
            Assert.assertThrows(IllegalStateException.class, loan.getEmitters().first()::getSprites);
            Assert.assertThrows(IllegalStateException.class, () -> loan.draw(null, .1f));
            Assert.assertThrows(IllegalStateException.class, emitter::getSprites);
            Assert.assertThrows(IllegalStateException.class, () -> a.draw(null, .1f));
            source.remove();
            a.start();
            a.update(.01f);
            Particle p = emitter.getParticles()[0];
            Assert.assertEquals(10, api.ageMillis(p));
            Assert.assertEquals(0, b.getEmitters().first().getActiveCount());
            Quad out = new Quad();
            Assert.assertEquals(1, api.copyQuad(p, out).assetId());
            a.update(.27f);
            Assert.assertEquals(1, p.getImageSlot());
            p.setRotation(0);
            p.setScale(1);
            p.setBounds(0, 0, 40, 40);
            p.setColor(1, 1, 1, 1);
            Assert.assertThrows(IllegalStateException.class, p::getTexture);
            Assert.assertThrows(IllegalStateException.class, () -> p.draw(null));
            Assert.assertThrows(IllegalStateException.class, () -> emitter.draw(null, .1f));
            Assert.assertEquals(280, api.ageMillis(p));
            AssetRegionRef image = api.copyQuad(p, out);
            Assert.assertEquals(2, image.assetId());
            float[] saved = new float[Quad.FLOATS];
            out.copyVertices(saved, 0);
            float[] values = p.getVertices();
            float u = values[3];
            values[3] = 1;
            Assert.assertThrows(IllegalArgumentException.class, () -> api.copyQuad(p, out));
            values[3] = u;
            ParticleEffect extra = api.copyPrepared("extra");
            extra.start();
            extra.update(.01f);
            Particle anonymous = extra.getEmitters().first().getParticles()[0];
            Assert.assertThrows(IllegalStateException.class, () -> api.copyQuad(anonymous, out));
            float[] unchanged = new float[Quad.FLOATS];
            out.copyVertices(unchanged, 0);
            Assert.assertArrayEquals(saved, unchanged, 0);
            int[] calls = {0};
            Disposable hook = render.afterHud(batch -> {
                calls[0]++;
                Assert.assertThrows(IllegalStateException.class, () -> api.releaseCopy(a));
                Assert.assertThrows(IllegalStateException.class, () -> api.copyPrepared("test"));
                batch.draw(anonymous);
                batch.draw(p);
            });
            engine.update(.017f);
            byte[] direct = pixel(engine);
            Assert.assertTrue((direct[1] & 255) > (direct[0] & 255));
            Assert.assertArrayEquals(direct, pixel(engine));
            Assert.assertEquals(2, calls[0]);
            Assert.assertEquals(280, api.ageMillis(p));
            hook.dispose();
            api.releaseCopy(extra);
            p.translate(500, 500);
            api.releaseCopy(a);
            api.releaseCopy(a);
            Assert.assertThrows(IllegalArgumentException.class, () -> api.ageMillis(p));
            Disposable replay = render.afterHud(batch -> {
                Assert.assertThrows(IllegalArgumentException.class, () -> batch.draw(p));
                batch.draw(image, out);
            });
            forgotten = api.copyPrepared("test");
            Assert.assertArrayEquals(direct, pixel(engine));
            replay.dispose();

            engine.loadScene("test");
            api.releaseCopy(b);
            render = engine.api().render();
            render.afterHud(batch -> Assert.assertThrows(IllegalArgumentException.class, () -> batch.draw(image, out)));
            engine.render();
        } finally {
            engine.dispose();
            root.deleteDirectory();
        }
        api.releaseCopy(forgotten);
    }

    private static byte[] pixel(PixscapeEngine engine) {
        Gdx.gl.glClearColor(0, 0, 0, 0);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        engine.render();
        return ScreenUtils.getFrameBufferPixels(16, 16, 1, 1, false);
    }
}
