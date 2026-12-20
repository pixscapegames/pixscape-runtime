package games.pixscape.runtime.particle;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.math.MathUtils;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

public class ParticleRuntimeAvailabilityTest {
    @Test
    public void reservedSlotsAllocateNothingOnFirstEmissionAndReuse() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        AtlasRuntimeService service = new AtlasRuntimeService();
        service.loadBorrowed("main", atlasWithRegion("smoke"));
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, file.parent());
        Random previous = MathUtils.random;
        try {
            MathUtils.random = new Random(17);
            available.prepare("main", file.name(), 2);
            ParticleEffectPool.PooledEffect loan = available.obtain("main", file.name());
            ParticleEmitter emitter = loan.getEmitters().first();
            ParticleEmitter lazy = new ParticleEmitter(emitter);
            int count = emitter.getMaxParticleCount();
            for (int i = 0; i < 20000; i++) {
                lazy.reset();
                lazy.addParticles(count);
            }
            MathUtils.random.setSeed(42);
            lazy.reset();
            lazy.addParticles(count);
            long expected = MathUtils.random.nextLong();
            var counter = new games.pixscape.runtime.AllocationCounter();
            MathUtils.random.setSeed(42);
            emitter.preAllocateParticles();
            emitter.reset();
            long start = counter.bytes();
            emitter.addParticles(count);
            long first = counter.bytes() - start;
            Assert.assertEquals(count, emitter.getActiveCount());
            Assert.assertEquals(expected, MathUtils.random.nextLong());
            Assert.assertEquals("First emission", 0, first);
            float[][] colors = new float[count][];
            for (int i = 0; i < count; i++) {
                colors[i] = emitter.particles[i].tint;
                Assert.assertNotNull(colors[i]);
            }
            start = counter.bytes();
            for (int i = 0; i < 1000; i++) {
                emitter.reset();
                emitter.addParticles(count);
            }
            long cycles = counter.bytes() - start;
            Assert.assertEquals(0, cycles);
            for (int i = 0; i < count; i++) {
                Assert.assertSame(colors[i], emitter.particles[i].tint);
            }
            loan.free();
        } finally {
            MathUtils.random = previous;
            available.clear();
            service.unloadAll();
        }
    }

    @Test
    public void preparedPoolLookupAndReuseDoNotBuildKeys() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        String path = file.name();
        AtlasRuntimeService service = new AtlasRuntimeService();
        service.loadBorrowed("main", atlasWithRegion("smoke"));
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, file.parent());
        try {
            available.prepare("main", path, 1);
            var counter = new games.pixscape.runtime.AllocationCounter();
            long start = 0;
            boolean ok = true;
            for (int i = -20000; i < 1000; i++) {
                if (i == 0) {
                    start = counter.bytes();
                }
                ok &= available.isPrepared("main", path) && !available.isPrepared("main", "missing.p");
                available.obtain("main", path).free();
            }
            long bytes = counter.bytes() - start;
            Assert.assertTrue(ok);
            Assert.assertEquals(1, available.effectConstructionCount());
            Assert.assertEquals(0, bytes);
        } finally {
            available.clear();
            service.unloadAll();
        }
    }

    @Test
    public void nativeImagesRejectClassicAccessThroughoutTheirLifetime() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        TextureAtlas atlas = atlasWithRegion("smoke");
        AtlasRuntimeService service = new AtlasRuntimeService();
        service.loadBorrowed("main", atlas);
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, file.parent());
        available.prepare("main", file.name());
        ParticleCopies copies = new ParticleCopies(available, service, "main", new Object());
        ParticleEffectPool.PooledEffect loan = available.obtain("main", file.name());
        ParticleEffect copy = copies.acquire(file.name());
        try {
            checkClassicRefusal(available.preparedTemplate("main", file.name()), atlas, file);
            checkClassicRefusal(loan, atlas, file);
            checkClassicRefusal(new ParticleEffect(loan), atlas, file);
            checkClassicRefusal(copy, atlas, file);
            copy.getEmitters().first().preAllocateParticles();
            checkClassicRefusal(copy, atlas, file);
            copy.start();
            copy.update(.01f);
            ParticleEmitter.Particle p = copy.getEmitters().first().getParticles()[0];
            checkClassicRefusal(copy, atlas, file);
            int age = copies.age(p);
            copy.update(.04f);
            Assert.assertEquals(age + 40, copies.age(p));
            service.loadBorrowed("main", atlasWithRegion("smoke"));
            Assert.assertSame(service.particleImage("main", "smoke"), copies.frame(p));
            copies.release(copy);
            checkClassicRefusal(copy, atlas, file);
            Assert.assertThrows(IllegalArgumentException.class, () -> copies.age(p));
        } finally {
            copies.retire();
            loan.free();
            available.clear();
            service.unloadAll();
        }
    }

    @Test
    public void mixedDrawAndImageLoadsCheckTheSecondEmitterBeforeTouchingTheFirst() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        TextureAtlas atlas = atlasWithRegion("smoke");
        AtlasRuntimeService service = new AtlasRuntimeService();
        service.loadBorrowed("main", atlas);
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, file.parent());
        available.prepare("main", file.name());
        ParticleEffect mixed = new ParticleEffect();
        mixed.load(file, atlas);
        mixed.start();
        mixed.update(.01f);
        mixed.getEmitters().add(new ParticleEmitter(available.preparedTemplate("main", file.name()).getEmitters().first()));
        try {
            checkClassicRefusal(mixed, atlas, file);
        } finally {
            available.clear();
            service.unloadAll();
        }
    }

    private static void checkClassicRefusal(ParticleEffect effect, TextureAtlas atlas, FileHandle file) throws Exception {
        ParticleEmitter emitter = effect.getEmitters().peek();
        Batch spy = (Batch) Proxy.newProxyInstance(Batch.class.getClassLoader(), new Class<?>[]{Batch.class},
                (proxy, method, args) -> {
                    throw new AssertionError(method.getName());
                });
        rejects(effect, emitter::getSprites);
        rejects(effect, () -> emitter.setSprites(new Array<>()));
        rejects(effect, () -> emitter.setSprites(Array.with(atlas.createSprite("smoke"))));
        rejects(effect, () -> emitter.draw(spy));
        rejects(effect, () -> emitter.draw(spy, .0005f));
        rejects(effect, () -> emitter.draw(spy, .05f));
        rejects(effect, () -> effect.draw(spy));
        rejects(effect, () -> effect.draw(spy, .0005f));
        rejects(effect, () -> effect.draw(spy, .05f));
        rejects(effect, () -> effect.loadEmitterImages(atlas));
        rejects(effect, () -> effect.loadEmitterImages(file.parent()));
        rejects(effect, () -> effect.load(file, atlas));
        rejects(effect, () -> effect.load(file, file.parent()));
        for (ParticleEmitter.Particle p : emitter.getParticles()) {
            if (p != null) {
                rejects(effect, p::getTexture);
                rejects(effect, () -> p.draw(spy));
            }
        }
    }

    private static void rejects(ParticleEffect effect, Runnable operation) throws Exception {
        List<Object> before = state(effect);
        Random previous = MathUtils.random;
        try {
            MathUtils.random = new Random(87);
            IllegalStateException failure = Assert.assertThrows(IllegalStateException.class, operation::run);
            Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("native"));
            Assert.assertEquals(new Random(87).nextLong(), MathUtils.random.nextLong());
            Assert.assertEquals(before, state(effect));
        } finally {
            MathUtils.random = previous;
        }
    }

    private static List<Object> state(ParticleEffect effect) throws Exception {
        List<Object> result = new ArrayList<>();
        StringWriter settings = new StringWriter();
        effect.save(settings);
        result.add(settings.toString());
        for (ParticleEmitter e : effect.getEmitters()) {
            result.add(e);
            result.add(e.nativeImages());
            result.add(e.getActiveCount());
            result.add(e.getActiveArray());
            result.add(Arrays.toString(e.getActiveArray()));
            result.add(e.getParticles());
            result.add(e.durationTimer);
            for (ParticleEmitter.Particle p : e.getParticles()) {
                result.add(p);
                if (p != null) {
                    result.add(p.nativeFrame());
                    result.add(p.slot);
                    result.add(p.life);
                    result.add(p.currentLife);
                    result.add(p.getColor().cpy());
                    result.add(p.getOriginX());
                    result.add(p.getOriginY());
                    result.add(Arrays.toString(p.getVertices()));
                }
            }
        }
        return result;
    }

    @Test
    public void applicationCopiesOwnTheirConfigurationAndSlots() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        AtlasRuntimeService service = new AtlasRuntimeService();
        service.loadBorrowed("main", atlasWithRegion("smoke"));
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, file.parent());
        available.prepare("main", file.name());
        Object owner = new Object();
        ParticleCopies copies = new ParticleCopies(available, service, "main", owner);
        ParticleEffect template = available.preparedTemplate("main", file.name());
        ParticleEffectPool.PooledEffect ecs = available.obtain("main", file.name());
        ParticleEffect a = copies.acquire(file.name());
        ParticleEffect b = copies.acquire(file.name());
        ParticleEmitter emitter = a.getEmitters().first();
        emitter.getTint().getColors()[0] = 0.125f;
        emitter.getTransparency().getScaling()[0] = .25f;
        emitter.getTransparency().getTimeline()[0] = .05f;
        emitter.getDuration().setLow(325);
        emitter.getXScale().setHigh(777);
        emitter.setContinuous(false);
        emitter.setAttached(true);
        emitter.getLifeOffset().setActive(true);
        emitter.getLifeOffset().setHigh(33);
        a.setPosition(65, 78);
        a.start();
        a.update(.0006f);
        Assert.assertEquals(0, emitter.getActiveCount());
        a.update(.0006f);
        ParticleEmitter.Particle p = emitter.getParticles()[0];
        Assert.assertEquals(34, copies.age(p));
        Assert.assertThrows(IllegalArgumentException.class, () -> copies.release(template));
        Assert.assertThrows(IllegalArgumentException.class, () -> copies.release(ecs));
        Assert.assertThrows(IllegalArgumentException.class, () -> ParticleCopies.released(new Object(), a));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> new ParticleCopies(available, service, "main", new Object()).age(p));
        ParticleEffect c = copies.acquire(file.name());
        ParticleEffectPool.PooledEffect later = available.obtain("main", file.name());
        for (ParticleEffect other : new ParticleEffect[]{template, ecs, b, c, later}) {
            ParticleEmitter untouched = other.getEmitters().first();
            Assert.assertNotSame(emitter.getActiveArray(), untouched.getActiveArray());
            Assert.assertNotSame(emitter.getParticles(), untouched.getParticles());
            Assert.assertNotSame(p, untouched.getParticles()[0]);
            Assert.assertNotSame(emitter.getImagePaths(), untouched.getImagePaths());
            Assert.assertNotEquals(.125f, untouched.getTint().getColors()[0], 0);
            Assert.assertNotEquals(.25f, untouched.getTransparency().getScaling()[0], 0);
            Assert.assertEquals(0, untouched.getTransparency().getTimeline()[0], 0);
            Assert.assertNotEquals(777, untouched.getXScale().getHighMax(), 0);
            Assert.assertEquals(1000, untouched.getDuration().getLowMin(), 0);
            Assert.assertTrue(untouched.isContinuous());
            Assert.assertFalse(untouched.isAttached());
            Assert.assertEquals(0, untouched.getX(), 0);
            Assert.assertEquals(0, untouched.getActiveCount());
        }
        Assert.assertEquals(2, available.obtainCount());
        a.update(.51f);
        Assert.assertThrows(IllegalArgumentException.class, () -> copies.age(p));
        emitter.reset();
        a.update(.01f);
        Assert.assertSame(p, emitter.getParticles()[0]);
        Assert.assertEquals(43, copies.age(p));
        copies.release(a);
        copies.release(a);
        Assert.assertThrows(IllegalArgumentException.class, () -> copies.age(p));
        Assert.assertTrue(ParticleCopies.released(owner, a));
        Assert.assertFalse(ParticleCopies.released(owner, c));
        copies.retire();
        Assert.assertTrue(ParticleCopies.released(owner, b));
        Assert.assertTrue(ParticleCopies.released(owner, c));
        ecs.free();
        later.free();
        available.clear();
        service.unloadAll();
    }

    @Test
    public void copyOnlyImageParticipatesInPublicationUntilLastReturn() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        FileHandle custom = new FileHandle(temporaryFolder.newFile("multi.p"));
        String source = file.readString().trim() + "\nother.png\n";
        custom.writeString(source + "\n\n" + source, false);
        TextureAtlas initial = atlasWithRegion("smoke");
        initial.getRegions().add(atlasWithRegion("other").getRegions().first());
        AtlasRuntimeService service = new AtlasRuntimeService();
        service.loadBorrowed("main", initial);
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(service, custom.parent());
        available.prepare("main", custom.name(), 0);
        ParticleCopies copies = new ParticleCopies(available, service, "main", new Object());
        ParticleEffect effect = copies.acquire(custom.name());
        Assert.assertEquals(2, effect.getEmitters().size);
        ParticleEmitter random = effect.getEmitters().first();
        random.setSpriteMode(ParticleEmitter.SpriteMode.random);
        effect.getEmitters().get(1).setSpriteMode(ParticleEmitter.SpriteMode.animated);
        random.preAllocateParticles();
        TextureAtlas incomplete = atlasWithRegion("smoke");
        available.clear();
        Assert.assertThrows(RuntimeException.class, () -> service.loadBorrowed("main", incomplete));
        effect.start();
        effect.update(.28f);
        ParticleEmitter.Particle p = random.getParticles()[0];
        ParticleEmitter.Particle animated = effect.getEmitters().get(1).getParticles()[0];
        int slot = p.getImageSlot();
        Assert.assertEquals(1, animated.getImageSlot());
        float[] before = p.getVertices().clone();
        int oldHandle = p.renderHandle();
        TextureAtlas replacement = atlasWithRegion("other");
        replacement.getRegions().add(atlasWithRegion("smoke").getRegions().first());
        for (TextureAtlas.AtlasRegion region : replacement.getRegions()) {
            region.rotate = true;
            region.degrees = 90;
        }
        service.loadBorrowed("main", replacement);
        Assert.assertSame(p, random.getParticles()[0]);
        Assert.assertEquals(slot, p.getImageSlot());
        Assert.assertNotEquals(oldHandle, p.renderHandle());
        Assert.assertEquals(280, copies.age(p));
        Assert.assertEquals(service.particleImage("main", "other").textureHandle(), animated.renderHandle());
        for (int i = 0; i < 20; i += 5) {
            Assert.assertEquals(before[i], p.getVertices()[i], 0);
            Assert.assertEquals(before[i + 1], p.getVertices()[i + 1], 0);
        }
        Assert.assertFalse(java.util.Arrays.equals(before, p.getVertices()));
        Assert.assertThrows(RuntimeException.class, () -> service.loadBorrowed("main", incomplete));
        Assert.assertEquals(280, copies.age(p));
        effect.update(.01f);
        Assert.assertEquals(290, copies.age(p));
        copies.release(effect);
        service.loadBorrowed("main", incomplete);
        service.unloadAll();
    }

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
            Assert.assertSame(service.particleImage("main", "smoke"), p.nativeFrame());
            Assert.assertThrows(IllegalStateException.class, p::getTexture);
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
        ParticleEffectPool.PooledEffect other = availability.obtain("other", file.name());
        rebound.start();
        other.start();
        rebound.update(.01f);
        other.update(.01f);
        Assert.assertSame(atlases.particleImage("main", "smoke"),
                rebound.getEmitters().first().getParticles()[0].nativeFrame());
        Assert.assertSame(atlases.particleImage("other", "smoke"),
                other.getEmitters().first().getParticles()[0].nativeFrame());
        other.free();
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
        checkClassicRefusal(live, atlasWithRegion("smoke"), file);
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
    public void extraReservePreservesRandomStreamUntilConcurrentUse() throws Exception {
        FileHandle file = fixture("libgdx-standard.p");
        AtlasRuntimeService atlases = new AtlasRuntimeService();
        atlases.loadBorrowed("main", atlasWithRegion("smoke"));
        java.util.Random saved = com.badlogic.gdx.math.MathUtils.random;
        try {
            long[][] samples = new long[2][3];
            for (int i = 0; i < samples.length; i++) {
                com.badlogic.gdx.math.MathUtils.random = new java.util.Random(27);
                ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(atlases, file.parent());
                available.prepare("main", file.name(), i + 1);
                for (int j = 0; j < 3; j++) {
                    if (j > 0) available.obtain("main", file.name());
                    samples[i][j] = com.badlogic.gdx.math.MathUtils.random.nextLong();
                }
            }
            Assert.assertArrayEquals(samples[0], samples[1]);
        } finally {
            com.badlogic.gdx.math.MathUtils.random = saved;
        }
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
        Assert.assertThrows(IllegalStateException.class, emitter::getSprites);
        effect.start();
        effect.update(.01f);
        Assert.assertSame(atlases.particleImage("main", "smoke"), emitter.getParticles()[0].nativeFrame());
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

    @Test
    public void preparedCopiesReuseOnlyMatchingNamesAndStillResolveTheCurrentAtlas() throws Exception {
        class RecordingAtlas extends AtlasRuntimeService {
            String lookup;

            @Override
            public games.pixscape.runtime.service.AtlasRegionMetadata particleImage(String tag, String name) {
                lookup = name;
                return super.particleImage(tag, name);
            }
        }
        FileHandle file = fixture("libgdx-standard.p");
        RecordingAtlas atlas = new RecordingAtlas();
        atlas.loadBorrowed("main", atlasWithRegion("smoke"));
        ParticleRuntimeAvailability available = new ParticleRuntimeAvailability(atlas, file.parent());
        try {
            available.prepare("main", file.name(), 1);
            ParticleEffect copy = new ParticleEffect(available.preparedTemplate("main", file.name()));
            String prepared = atlas.particleImage("main", "smoke").regionName();
            Array<String> paths = copy.getEmitters().first().getImagePaths();
            paths.set(0, "dir.v2\\smoke.png");
            atlas.lookup = null;
            available.bindImages("main", copy);
            Assert.assertSame(prepared, atlas.lookup);
            for (String missing : new String[]{"Smoke", "smoke2", "smok", "other"}) {
                paths.set(0, "dir/" + missing + ".png");
                Assert.assertThrows(MissingParticleAtlasRegionException.class,
                        () -> available.bindImages("main", copy));
                Assert.assertEquals(missing, atlas.lookup);
            }
        } finally {
            available.clear();
        }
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
