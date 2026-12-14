# Migrating ParticleEmitter clients to autonomous particles

Rebuild all consumers against the new runtime and retest custom emitters, method references and collections. `ParticleEmitter.Particle` extends an internal geometry class, `ParticleQuad`. It no longer extends `Sprite` or `TextureRegion`. The public nested type is still the client type. Old source relying on those assignments or inherited methods must change. Existing bytecode can fail verification, linking or casts, even if other method descriptors still match. No binary compatibility is promised.

## Emitter configuration and prepared effects

The same code works before and after the migration. Keep existing .p files, timelines and emitter configuration. This example assumes a particle entity and an effect with at least one emitter.

```java
ParticleEffect effect = source.particles().prepareEffect();
if (effect != null) {
    ParticleEmitter emitter = effect.getEmitters().first();
    emitter.getEmission().setLow(10f);
    emitter.getEmission().setHigh(24f);
}
```

Call on the Runtime thread outside World processing, before emission. A stale entity returns null. Missing capabilities or resources fail explicitly. Preparation does not advance time. Repeated acquisition can return the same live instance. Initialize all configurable values you rely on after each acquisition. Pool reuse can preserve edits. The facade controls playback, looping and effect position. Never update, draw, dispose or free this borrowed effect, change emitter or sprite collections, or dispose textures. Use a separate application-owned effect for custom simulation or drawing.

## Individual geometry

Previously, a caller with a live index could use these inherited operations.

```java
Sprite sprite = emitter.getParticles()[i];
sprite.setX(12f);
sprite.rotate(5f);
float[] vertices = sprite.getVertices();
float u = sprite.getU();
```

For an application-controlled simulation, use the actual particle and read UV pairs directly in LibGDX Batch order. The selected image slot is local to this emitter. It is independent of page and layer indices.

```java
ParticleEmitter.Particle[] particles = emitter.getParticles();
boolean[] active = emitter.getActiveArray();
for (int i = 0; i < emitter.getCapacity(); i++) {
    if (!active[i]) {
        continue;
    }
    ParticleEmitter.Particle p = particles[i];
    p.setPosition(12f, p.getY());
    p.setScale(1.25f, 1f);
    p.setRotation(p.getRotation() + 5f);
    p.setColor(1f, 0.75f, 0.5f, 0.8f);
    int imageSlot = p.getImageSlot();
    float[] vertices = p.getVertices();
    float u = vertices[Batch.U1];
    float v = vertices[Batch.V1];
}
```

Read all four corner pairs for orientation. A first corner alone does not describe the UV rectangle. Use the setters to synchronize packed color. The borrowed vertex array, bounding rectangle and Color are mutable scratch state. Reread after any changes. Simulation curves may overwrite edits on the next step.

Only active slots identify live particles. Never change the arrays. Death, reset, capacity changes or reuse end a borrow even when Java identity repeats. Discard references on pool return, reacquisition, replacement, completion, unload, scene change or disposal. A compatible republication remaps frames in place. Reread UVs and reacquire external texture borrows. Current dimensions and pivot survive a repack. A new activation or animation frame uses its own dimensions and origin.

## Explicit classic operations

Previously, code could write `Sprite copy = new Sprite(p);` or pass the particle as a region. For a live, axis-aligned UV rectangle on a genuine classic texture, copy values explicitly.

```java
float[] v = p.getVertices();
Sprite copy = new Sprite(p.getTexture());
copy.setRegion(v[Batch.U1], v[Batch.V2], v[Batch.U3], v[Batch.V1]);
copy.setBounds(p.getX(), p.getY(), p.getWidth(), p.getHeight());
copy.setOrigin(p.getOriginX(), p.getOriginY());
copy.setScale(p.getScaleX(), p.getScaleY());
copy.setRotation(p.getRotation());
copy.setColor(p.getColor());
```

For arbitrary corners, use `p.draw(batch)` or `batch.draw(p.getTexture(), p.getVertices(), 0, 20)` with an active caller-owned Batch. These calls and the copy require a real live classic texture. Native geometry and UV access do not. Missing or retired native pages throw IllegalStateException on classic access. The Sprite copy borrows the same texture and does not extend its lifetime. Never dispose a borrowed page. For standalone sprites, the supplying owner must keep the original texture live throughout use.

`Particle(Sprite)` still copies values and borrows the texture. `newParticle(Sprite)` remains the classic subclass hook. Native allocation uses metadata directly and does not call that hook. `setSprites(Array<Sprite>)` supplies explicit classic sprites. On an independently managed emitter, `getSprites()` can materialize and switch that emitter to classic bindings. It requires all requested pages. Avoid it for inspection or native extraction. The existing effect copy constructor copies a definition, not the live simulation. A Particle can no longer be passed to a Sprite constructor or to `Particle(Sprite)`.

## Removed inherited signatures

The following public signatures were reachable on Particle in TA5. This includes the static split overload now called on TextureRegion directly. Use geometry setters for transforms, Batch corners for UVs and a separate classic sprite for texture or region editing.

```text
TextureRegion[][] split(Texture, int, int)
TextureRegion[][] split(int, int)
boolean isFlipX()
boolean isFlipY()
float getPackedColor()
float getU()
float getU2()
float getV()
float getV2()
int getRegionHeight()
int getRegionWidth()
int getRegionX()
int getRegionY()
void draw(Batch, float)
void rotate(float)
void rotate90(boolean)
void scale(float)
void scroll(float, float)
void set(Sprite)
void setCenterX(float)
void setCenterY(float)
void setFlip(boolean, boolean)
void setOriginBasedPosition(float, float)
void setOriginCenter()
void setPackedColor(float)
void setRegion(Texture)
void setRegion(TextureRegion)
void setRegion(TextureRegion, int, int, int, int)
void setRegion(float, float, float, float)
void setRegion(int, int, int, int)
void setRegionHeight(int)
void setRegionWidth(int)
void setRegionX(int)
void setRegionY(int)
void setTexture(Texture)
void setU(float)
void setU2(float)
void setV(float)
void setV2(float)
void setX(float)
void setY(float)
void translateX(float)
void translateY(float)
```
