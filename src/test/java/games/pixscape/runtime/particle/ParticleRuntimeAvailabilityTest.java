package games.pixscape.runtime.particle;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.ObjectSet;
import games.pixscape.runtime.service.AtlasRuntimeService;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.StringWriter;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.URL;

public class ParticleRuntimeAvailabilityTest {
    @Test
    public void flippedAnimationKeepsLogicalCornersAcrossPackingAndPoolReuse() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        AtlasRuntimeService service = new AtlasRuntimeService();
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, file.parent());
        TextureAtlas atlas = atlasWithRegion("smoke");
        TextureAtlas.AtlasRegion rotated = atlasWithRegion("other").getRegions().first();
        rotated.rotate = true;
        rotated.degrees = 90;
        atlas.getRegions().add(rotated);
        service.loadBorrowed("main", atlas);
        try {
            available.prepare("main", file.name(), 1);
            ParticleEffectPool.PooledEffect live = available.obtain("main", file.name());
            ParticleEmitter emitter = live.getEmitters().first();
            emitter.getImagePaths().add("other.png");
            emitter.setSpriteMode(ParticleEmitter.SpriteMode.animated);
            available.bindImages("main", live);
            emitter.setFlip(true, false);
            live.start();
            live.update(.01f);
            ParticleEmitter.Particle p = emitter.getParticles()[0];
            float right = rotated.getU2();
            float left = rotated.getU();
            float top = rotated.getV();
            float bottom = rotated.getV2();
            assertCorners(p, right, bottom, right, top, left, top, left, bottom);
            live.update(.27f);
            Assert.assertEquals(1, p.getImageSlot());
            assertCorners(p, right, top, left, top, left, bottom, right, bottom);
            TextureAtlas next = atlasWithRegion("other");
            next.getRegions().add(atlasWithRegion("smoke").getRegions().first());
            service.loadBorrowed("main", next);
            int life = p.currentLife;
            available.rebindAtlas("main", ObjectSet.with(file.name()), Array.with((ParticleEffect) live));
            Assert.assertEquals(life, p.currentLife);
            assertCorners(p, right, bottom, right, top, left, top, left, bottom);
            live.free();
            live = available.obtain("main", file.name());
            live.getEmitters().first().setFlip(true, false);
            live.start();
            live.update(.01f);
            assertCorners(live.getEmitters().first().getParticles()[0], right, bottom, right, top, left, top, left, bottom);
            live.free();
        } finally {
            available.clear();
            service.unloadAll();
        }
    }

    private static void assertCorners(ParticleEmitter.Particle p, float... uv) {
        float[] vertices = p.getVertices();
        for (int k = 0; k < 4; k++) {
            Assert.assertEquals(uv[k * 2], vertices[5 * k + 3], 0f);
            Assert.assertEquals(uv[k * 2 + 1], vertices[5 * k + 4], 0f);
        }
    }

    @Test
    public void liveQuadKeepsItsOwnTransformAcrossResizedAndTrimmedPublication() throws Exception {
        Assert.assertFalse(Sprite.class.isAssignableFrom(ParticleEmitter.Particle.class));
        Assert.assertFalse(TextureRegion.class.isAssignableFrom(ParticleEmitter.Particle.class));
        FileHandle file = fixture("libgdx-standard.p");
        AtlasRuntimeService service = new AtlasRuntimeService();
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, file.parent());
        service.loadBorrowed("main", atlasWithRegion("smoke"));
        try {
            available.prepare("main", file.name(), 2);
            ParticleEffectPool.PooledEffect live = available.obtain("main", file.name());
            live.start();
            live.update(.01f);
            ParticleEmitter emitter = live.getEmitters().first();
            ParticleEmitter.Particle p = emitter.getParticles()[0];
            Assert.assertTrue(emitter.getActiveArray()[0]);
            Assert.assertEquals(emitter.getCapacity(), emitter.getParticles().length);
            int life = p.currentLife;
            p.setPosition(7f, -3f);
            p.setOrigin(2f, 4f);
            p.setSize(14f, 17f);
            p.setScale(.75f, 1.25f);
            p.setRotation(19f);
            p.setColor(.2f, .4f, .7f, .8f);
            p.setAlpha(.5f);
            p.flip(true, false);
            float[] original = p.getVertices().clone();
            TextureAtlas next = atlasWithRegion("smoke");
            TextureAtlas.AtlasRegion region = next.getRegions().first();
            region.setRegion(1, 2, 4, 5);
            region.packedWidth = 4;
            region.packedHeight = 5;
            region.originalWidth = 12;
            region.originalHeight = 16;
            region.offsetX = 3;
            region.offsetY = 2;
            service.loadBorrowed("main", next);
            Assert.assertThrows(IllegalStateException.class, p::renderHandle);
            Assert.assertThrows(IllegalStateException.class, p::getTexture);
            available.rebindAtlas("main", ObjectSet.with(file.name()), Array.with((ParticleEffect) live));
            Assert.assertSame(p, emitter.getParticles()[0]);
            Assert.assertEquals(0, p.getImageSlot());
            Assert.assertEquals(life, p.currentLife);
            Assert.assertEquals(2f, p.getOriginX(), 0f);
            Assert.assertEquals(4f, p.getOriginY(), 0f);
            Assert.assertEquals(14f, p.getWidth(), 0f);
            Assert.assertEquals(17f, p.getHeight(), 0f);
            Assert.assertEquals(.5f, p.getColor().a, 0f);
            float[] v = p.getVertices();
            for (int i = 0; i < 20; i += 5) {
                Assert.assertEquals(original[i], v[i], 0f);
                Assert.assertEquals(original[i + 1], v[i + 1], 0f);
                Assert.assertEquals(original[i + 2], v[i + 2], 0f);
            }
            Assert.assertEquals(region.getU2(), v[Batch.U1], 0f);
            Assert.assertEquals(region.getV2(), v[Batch.V1], 0f);
            Assert.assertEquals(region.getU(), v[Batch.U3], 0f);
            Assert.assertEquals(region.getV(), v[Batch.V3], 0f);
            Assert.assertSame(region.getTexture(), p.getTexture());
            live.free();
            ParticleEffectPool.PooledEffect reused = available.obtain("main", file.name());
            Assert.assertSame(live, reused);
            reused.start();
            reused.update(.01f);
            Assert.assertEquals(12f, p.getWidth(), 0f);
            Assert.assertEquals(16f, p.getHeight(), 0f);
            Assert.assertEquals(3f, p.getOriginX(), 0f);
            Assert.assertEquals(6f, p.getOriginY(), 0f);
            reused.free();
        } finally {
            available.clear();
            service.unloadAll();
        }
    }

    @Test
    public void atlasReplacementRebindsRetainedPoolWithoutParsingOrRecreatingEffects() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        AtlasRuntimeService atlases = new AtlasRuntimeService();
        TextureAtlas first = atlasWithRegion("smoke");
        TextureAtlas next = atlasWithRegion("smoke");
        atlases.loadBorrowed("main", first);
        atlases.loadBorrowed("other", first);
        ParticleRuntimeAvailability availability = new ParticleRuntimeAvailability(atlases, file.parent());
        availability.prepare("main", file.name(), 2);
        availability.prepare("other", file.name(), 1);
        ParticleEffectPool.PooledEffect dormant = availability.obtain("main", file.name());
        dormant.free();
        int constructions = availability.effectConstructionCount();
        int parses = availability.fileParseCount();
        atlases.loadBorrowed("main", next);
        availability.rebindAtlas("main", com.badlogic.gdx.utils.ObjectSet.with(file.name()));
        ParticleEffectPool.PooledEffect rebound = availability.obtain("main", file.name());
        Assert.assertSame(dormant, rebound);
        Assert.assertSame(next.findRegion("smoke").getTexture(), rebound.getEmitters().first().getSprites().first().getTexture());
        Assert.assertSame(first.findRegion("smoke").getTexture(),
                availability.obtain("other", file.name()).getEmitters().first().getSprites().first().getTexture());
        Assert.assertEquals(constructions, availability.effectConstructionCount());
        Assert.assertEquals(parses, availability.fileParseCount());
        Assert.assertEquals(2, availability.poolConstructionCount());
        rebound.free();
        // A removed dependency must not try to resolve a region absent from the next atlas.
        atlases.loadBorrowed("main", new TextureAtlas());
        availability.rebindAtlas("main", new com.badlogic.gdx.utils.ObjectSet<>());
        Assert.assertFalse(availability.isPrepared("main", file.name()));
        Assert.assertTrue(availability.isPrepared("other", file.name()));
        availability.clear();
    }

    @Test
    public void detachedImagesSupportCopiesRandomAnimationAndDormantPoolRebinding() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        AtlasRuntimeService service = new AtlasRuntimeService();
        TextureAtlas atlas = atlasWithRegion("smoke");
        atlas.getRegions().add(atlasWithRegion("other").getRegions().first());
        service.loadBorrowed("main", atlas);
        for (TextureAtlas.AtlasRegion region : atlas.getRegions()) {
            games.pixscape.runtime.service.TextureRegistry.release(region.getTexture());
        }
        atlas.getRegions().clear();
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, file.parent());
        available.prepare("main", file.name(), 2);
        ParticleEffectPool.PooledEffect live = available.obtain("main", file.name());
        ParticleEffectPool.PooledEffect spare = available.obtain("main", file.name());
        spare.free();
        ParticleEmitter emitter = live.getEmitters().first();
        emitter.getImagePaths().add("other.png");
        emitter.setSpriteMode(ParticleEmitter.SpriteMode.animated);
        available.bindImages("main", live);
        ParticleEffect copy = new ParticleEffect(live);
        ParticleEmitter random = copy.getEmitters().first();
        random.setSpriteMode(ParticleEmitter.SpriteMode.random);
        random.setPremultipliedAlpha(true);
        copy.start();
        live.start();
        live.update(.01f);
        copy.update(.01f);
        ParticleEmitter.Particle p = emitter.getParticles()[0];
        Assert.assertEquals(service.particleImage("main", "smoke").textureHandle(), p.renderHandle());
        Assert.assertThrows(IllegalStateException.class, p::getTexture);
        Assert.assertThrows(IllegalStateException.class, emitter::getSprites);
        live.update(.27f);
        Assert.assertEquals(service.particleImage("main", "other").textureHandle(), p.renderHandle());
        ParticleEmitter.Particle selected = random.getParticles()[0];
        int slot = selected.slot;
        int life = p.currentLife;
        float[] vertices = p.getVertices().clone();
        TextureAtlas next = atlasWithRegion("other");
        next.getRegions().add(atlasWithRegion("smoke").getRegions().first());
        service.loadBorrowed("main", next);
        for (TextureAtlas.AtlasRegion region : next.getRegions()) {
            games.pixscape.runtime.service.TextureRegistry.release(region.getTexture());
        }
        next.getRegions().clear();
        Assert.assertThrows(IllegalStateException.class, p::renderHandle);
        available.rebindAtlas("main", com.badlogic.gdx.utils.ObjectSet.with(file.name()),
                com.badlogic.gdx.utils.Array.with(live, copy));
        Assert.assertEquals(slot, selected.slot);
        Assert.assertEquals(life, p.currentLife);
        Assert.assertArrayEquals(vertices, p.getVertices(), 0f);
        Assert.assertEquals(service.particleImage("main", "other").textureHandle(), p.renderHandle());
        Assert.assertEquals(service.particleImage("main", slot == 0 ? "smoke" : "other").textureHandle(),
                selected.renderHandle());
        ParticleEffectPool.PooledEffect reused = available.obtain("main", file.name());
        Assert.assertSame(spare, reused);
        reused.start();
        reused.update(.01f);
        Assert.assertEquals(service.particleImage("main", "smoke").textureHandle(),
                reused.getEmitters().first().getParticles()[0].renderHandle());
        reused.free();
        live.free();
        copy.dispose();
        available.clear();
        service.unloadAll();
        Assert.assertThrows(IllegalStateException.class, selected::renderHandle);
    }

    @Test
    public void liveStandaloneCopyTransfersWithoutReturningNativeHandlesToTheClassicPool() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        TextureAtlas standalone = atlasWithRegion("smoke");
        ParticleEffect template = new ParticleEffect();
        template.load(file, standalone);
        ParticleEffectPool pool = new ParticleEffectPool(template, 1, 2);
        ParticleEffectPool.PooledEffect moving = pool.obtain();
        moving.update(.02f);
        ParticleEmitter.Particle p = moving.getEmitters().first().getParticles()[0];
        int life = p.currentLife;
        Texture original = standalone.findRegion("smoke").getTexture();
        Assert.assertSame(original, p.getTexture());
        AtlasRuntimeService service = new AtlasRuntimeService();
        TextureAtlas next = atlasWithRegion("smoke");
        service.loadBorrowed("main", next);
        games.pixscape.runtime.service.TextureRegistry.release(next.findRegion("smoke").getTexture());
        next.getRegions().clear();
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, file.parent());
        available.bindImages("main", moving);
        Assert.assertEquals(life, p.currentLife);
        Assert.assertThrows(IllegalStateException.class, p::getTexture);
        Assert.assertEquals(service.particleImage("main", "smoke").textureHandle(), p.renderHandle());
        moving.free();
        Assert.assertEquals(0, pool.getFree());
        ParticleEffectPool.PooledEffect nextPreview = pool.obtain();
        Assert.assertSame(original, nextPreview.getEmitters().first().getSprites().first().getTexture());
        nextPreview.free();
        pool.clear();
        service.unloadAll();
    }

    private GL20 previousGl;

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Before
    public void installGlProxy() {
        previousGl = Gdx.gl;
        Gdx.gl = (GL20) Proxy.newProxyInstance(
                GL20.class.getClassLoader(),
                new Class<?>[]{GL20.class},
                (proxy, method, args) -> null);
    }

    @After
    public void restoreGlProxy() {
        Gdx.gl = previousGl;
    }

    @Test
    public void knownFirstObtainReusesPreparedTemplateAndPool() throws Exception {
        File root = temporaryFolder.newFolder("effects");
        writeEffect(new FileHandle(new File(root, "known.p")));

        AtlasRuntimeService atlases = new AtlasRuntimeService();
        atlases.loadBorrowed("main", new TextureAtlas());
        ParticleRuntimeAvailability availability =
                new ParticleRuntimeAvailability(atlases, new FileHandle(root));

        availability.prepare("main", "known.p");
        int parses = availability.fileParseCount();
        int templates = availability.templateConstructionCount();
        int pools = availability.poolConstructionCount();

        ParticleEffectPool.PooledEffect first = availability.obtain("main", "known.p");
        first.free();

        Assert.assertEquals(parses, availability.fileParseCount());
        Assert.assertEquals(templates, availability.templateConstructionCount());
        Assert.assertEquals(pools, availability.poolConstructionCount());
        Assert.assertEquals(1, availability.obtainCount());
    }

    @Test
    public void unpreparedGameplayObtainFailsWithoutPreparingResource() throws Exception {
        File root = temporaryFolder.newFolder("dynamic-effects");
        writeEffect(new FileHandle(new File(root, "dynamic.p")));

        AtlasRuntimeService atlases = new AtlasRuntimeService();
        atlases.loadBorrowed("main", new TextureAtlas());
        ParticleRuntimeAvailability availability =
                new ParticleRuntimeAvailability(atlases, new FileHandle(root));

        Assert.assertFalse(availability.isPrepared("main", "dynamic.p"));
        IllegalStateException failure = Assert.assertThrows(
                IllegalStateException.class,
                () -> availability.obtain("main", "dynamic.p"));

        Assert.assertTrue(failure.getMessage().contains("Runtime Availability"));
        Assert.assertFalse(availability.isPrepared("main", "dynamic.p"));
        Assert.assertEquals(0, availability.fileParseCount());
        Assert.assertEquals(0, availability.templateConstructionCount());
        Assert.assertEquals(0, availability.poolConstructionCount());
        Assert.assertEquals(0, availability.obtainCount());
    }

    @Test
    public void reserveAllocatesRealEffectsAndParticlesThenGrowsAndReusesWithoutParsing() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        AtlasRuntimeService atlases = new AtlasRuntimeService();
        atlases.loadBorrowed("main", atlasWithRegion("smoke"));
        ParticleRuntimeAvailability availability = new ParticleRuntimeAvailability(atlases, file.parent());
        availability.prepare("main", file.name(), 2);
        Assert.assertEquals(2, availability.effectConstructionCount());
        ParticleEffectPool.PooledEffect a = availability.obtain("main", file.name());
        ParticleEffectPool.PooledEffect b = availability.obtain("main", file.name());
        for (ParticleEmitter emitter : a.getEmitters()) {
            for (ParticleEmitter.Particle particle : emitter.getParticles()) Assert.assertNotNull(particle);
        }
        Assert.assertEquals(2, availability.effectConstructionCount());
        ParticleEffectPool.PooledEffect overflow = availability.obtain("main", file.name());
        Assert.assertEquals(3, availability.effectConstructionCount());
        a.scaleEffect(3f);
        a.allowCompletion();
        a.update(.1f);
        a.free();
        ParticleEffectPool.PooledEffect reused = availability.obtain("main", file.name());
        Assert.assertSame(a, reused);
        Assert.assertEquals(1f, reused.xSizeScale, 0f);
        Assert.assertEquals(0, reused.getEmitters().first().getActiveCount());
        Assert.assertFalse(reused.getEmitters().first().getAllowCompletion());
        Assert.assertEquals(1, availability.fileParseCount());
        reused.free();
        b.free();
        overflow.free();
        availability.clear();
        Assert.assertFalse(availability.isPrepared("main", file.name()));
        Assert.assertThrows(IllegalStateException.class, () -> availability.obtain("main", file.name()));
    }

    @Test
    public void libgdxFixtureLoadsAtlasImageAndParticipatesInRuntimePool() throws Exception {
        FileHandle fixture = fixture("libgdx-standard.p");
        TextureAtlas atlas = atlasWithRegion("smoke");
        AtlasRuntimeService atlases = new AtlasRuntimeService();
        atlases.loadBorrowed("main", atlas);
        ParticleRuntimeAvailability availability =
                new ParticleRuntimeAvailability(atlases, fixture.parent());

        availability.prepare("main", fixture.name());
        ParticleEffectPool.PooledEffect effect = availability.obtain("main", fixture.name());

        ParticleEmitter emitter = effect.findEmitter("compat-smoke");
        Assert.assertNotNull(emitter);
        Assert.assertEquals(1, emitter.getImagePaths().size);
        Assert.assertEquals("particles/smoke.png", emitter.getImagePaths().first());
        Assert.assertEquals(1, emitter.getSprites().size);
        Assert.assertSame(atlas.findRegion("smoke").getTexture(),
                emitter.getSprites().first().getTexture());
        Assert.assertEquals(4, emitter.getCapacity());
        effect.free();

        ParticleEffectPool.PooledEffect reused = availability.obtain("main", fixture.name());
        Assert.assertSame(effect, reused);
        reused.free();
    }

    @Test
    public void libgdxFixtureSupportsAtlasRegionPrefix() throws Exception {
        FileHandle fixture = fixture("libgdx-standard.p");
        TextureAtlas atlas = atlasWithRegion("fx-smoke");
        ParticleEffect effect = new ParticleEffect();

        effect.load(fixture, atlas, "fx-");

        Assert.assertEquals(1, effect.findEmitter("compat-smoke").getSprites().size);
        Assert.assertSame(atlas.findRegion("fx-smoke").getTexture(),
                effect.findEmitter("compat-smoke").getSprites().first().getTexture());
    }

    @Test
    public void forkInternalsRetainOnlyRequiredVisibility() throws Exception {
        Assert.assertTrue(Modifier.isPrivate(
                ParticleEffect.class.getDeclaredField("bounds").getModifiers()));
        Assert.assertTrue(Modifier.isPrivate(
                ParticleEffect.class.getDeclaredField("ownsTexture").getModifiers()));
        Assert.assertTrue(Modifier.isProtected(
                ParticleEffect.class.getDeclaredField("xSizeScale").getModifiers()));
        Assert.assertTrue(Modifier.isProtected(ParticleEffect.class
                .getDeclaredMethod("loadTexture", FileHandle.class).getModifiers()));
        Assert.assertTrue(Modifier.isPublic(
                ParticleEmitter.class.getDeclaredField("particles").getModifiers()));
        Assert.assertTrue(Modifier.isPublic(
                ParticleEmitter.class.getDeclaredMethod("getParticles").getModifiers()));
    }

    private static FileHandle fixture(String name) throws Exception {
        URL resource = ParticleRuntimeAvailabilityTest.class.getResource(name);
        Assert.assertNotNull("Missing particle fixture: " + name, resource);
        return new FileHandle(new File(resource.toURI()));
    }

    private static TextureAtlas atlasWithRegion(String name) {
        TextureAtlas atlas = new TextureAtlas();
        TextureAtlas.AtlasRegion region =
                new TextureAtlas.AtlasRegion(new TestTexture(), 0, 0, 8, 8);
        region.name = name;
        region.index = -1;
        region.packedWidth = 8;
        region.packedHeight = 8;
        region.originalWidth = 8;
        region.originalHeight = 8;
        atlas.getRegions().add(region);
        return atlas;
    }

    private static void writeEffect(FileHandle file) throws Exception {
        ParticleEffect source = new ParticleEffect();
        source.getEmitters().add(new ParticleEmitter());
        StringWriter writer = new StringWriter();
        source.save(writer);
        file.writeString(writer.toString(), false, "UTF-8");
    }

    private static final class TestTexture extends Texture {
        TestTexture() {
            super();
        }

        @Override
        public int getWidth() {
            return 8;
        }

        @Override
        public int getHeight() {
            return 8;
        }
    }
}
