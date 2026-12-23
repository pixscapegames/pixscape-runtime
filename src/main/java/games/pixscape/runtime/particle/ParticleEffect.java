/*******************************************************************************
 * Copyright 2011 See AUTHORS file.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 ******************************************************************************/

package games.pixscape.runtime.particle;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.*;

import java.io.*;

/*
 * Derived from libGDX ParticleEffect and modified by Pixscape: relocated to
 * the Runtime particle package, uses Pixscape's emitter fork, and avoids
 * iterator allocation in Runtime-sensitive loops.
 */

/**
 * {@code SUPPORTED_EXPERT} LibGDX-compatible 2D particle effect fork.
 *
 * <p>The familiar emitter lifecycle, standard {@code .p} parser/writer, atlas-prefix lookup,
 * standalone {@link Batch} drawing, and scaling behavior are supported. Pixscape Runtime uses
 * the same model but updates effects and extracts emitter sprite state into its render pipeline.
 * Prefer the high-level particle facades for ordinary gameplay.</p>
 *
 * <p>Classic drawing and image loading throw {@link IllegalStateException} if any emitter
 * uses native scene images. Native copies retain their source mode. Advance application copies
 * with {@link #update(float)} and draw their particles through the scene drawing API.</p>
 *
 * <p>Atlas-based loads borrow atlas textures. Directory-based image loads create textures owned
 * by this effect, which are released by {@link #dispose()}. Callers must not dispose borrowed
 * Runtime/Studio effects or mutate an effect while its owning runtime pipeline is processing it.</p>
 */
public class ParticleEffect implements Disposable {
    private final Array<ParticleEmitter> emitters;
    private BoundingBox bounds;
    private boolean ownsTexture;
    protected float xSizeScale = 1f;
    protected float ySizeScale = 1f;
    protected float motionScale = 1f;

    public ParticleEffect() {
        emitters = new Array<>(8);
    }

    public ParticleEffect(ParticleEffect effect) {
        emitters = new Array<>(true, effect.emitters.size);
        for (int i = 0, n = effect.emitters.size; i < n; i++)
            emitters.add(newEmitter(effect.emitters.get(i)));
    }

    public void start() {
        for (int i = 0, n = emitters.size; i < n; i++)
            emitters.get(i).start();
    }

    /**
     * Resets the effect so it can be started again like a new effect. Any changes to scale are reverted. See
     * {@link #reset(boolean)}.
     */
    public void reset() {
        reset(true, true);
    }

    /**
     * Resets the effect so it can be started again like a new effect.
     *
     * @param resetScaling Whether to restore the original size and motion parameters if they were scaled. Repeated scaling and
     *                     resetting may introduce error.
     */
    public void reset(boolean resetScaling) {
        reset(resetScaling, true);
    }

    /**
     * Resets the effect so it can be started again like a new effect.
     *
     * @param resetScaling Whether to restore the original size and motion parameters if they were scaled. Repeated scaling and
     *                     resetting may introduce error.
     * @param start        Whether to start the effect after resetting.
     */
    public void reset(boolean resetScaling, boolean start) {
        for (int i = 0, n = emitters.size; i < n; i++)
            emitters.get(i).reset(start);
        if (resetScaling && (xSizeScale != 1f || ySizeScale != 1f || motionScale != 1f)) {
            scaleEffect(1f / xSizeScale, 1f / ySizeScale, 1f / motionScale);
            xSizeScale = ySizeScale = motionScale = 1f;
        }
    }

    public void update(float delta) {
        for (int i = 0, n = emitters.size; i < n; i++)
            emitters.get(i).update(delta);
    }

    // Check the whole effect before even the first emitter can advance or change the batch.
    private void requireClassicImages() {
        for (int i = 0; i < emitters.size; i++) {
            emitters.get(i).requireClassicImages();
        }
    }

    public void draw(Batch spriteBatch) {
        requireClassicImages();
        for (int i = 0, n = emitters.size; i < n; i++)
            emitters.get(i).draw(spriteBatch);
    }

    public void draw(Batch spriteBatch, float delta) {
        requireClassicImages();
        for (int i = 0, n = emitters.size; i < n; i++)
            emitters.get(i).draw(spriteBatch, delta);
    }

    public void allowCompletion() {
        for (int i = 0, n = emitters.size; i < n; i++)
            emitters.get(i).allowCompletion();
    }

    public boolean isComplete() {
        for (int i = 0, n = emitters.size; i < n; i++) {
            ParticleEmitter emitter = emitters.get(i);
            if (!emitter.isComplete()) return false;
        }
        return true;
    }

    public void setDuration(int duration) {
        for (int i = 0, n = emitters.size; i < n; i++) {
            ParticleEmitter emitter = emitters.get(i);
            emitter.setContinuous(false);
            emitter.duration = duration;
            emitter.durationTimer = 0;
        }
    }

    public void setPosition(float x, float y) {
        for (int i = 0, n = emitters.size; i < n; i++)
            emitters.get(i).setPosition(x, y);
    }

    public void setFlip(boolean flipX, boolean flipY) {
        for (int i = 0, n = emitters.size; i < n; i++)
            emitters.get(i).setFlip(flipX, flipY);
    }

    public void flipY() {
        for (int i = 0, n = emitters.size; i < n; i++)
            emitters.get(i).flipY();
    }

    public Array<ParticleEmitter> getEmitters() {
        return emitters;
    }

    /**
     * Returns the emitter with the specified name, or null.
     */
    public ParticleEmitter findEmitter(String name) {
        for (int i = 0, n = emitters.size; i < n; i++) {
            ParticleEmitter emitter = emitters.get(i);
            if (emitter.getName().equals(name)) return emitter;
        }
        return null;
    }

    /**
     * Allocates all emitters particles. See {@link ParticleEmitter#preAllocateParticles()}
     */
    public void preAllocateParticles() {
        for (int i = 0, n = emitters.size; i < n; i++) {
            emitters.get(i).preAllocateParticles();
        }
    }

    public void save(Writer output) throws IOException {
        int index = 0;
        for (int i = 0, n = emitters.size; i < n; i++) {
            ParticleEmitter emitter = emitters.get(i);
            if (index++ > 0) output.write("\n");
            emitter.save(output);
        }
    }

    public void load(FileHandle effectFile, FileHandle imagesDir) {
        loadEmitters(effectFile);
        loadEmitterImages(imagesDir);
    }

    public void load(FileHandle effectFile, TextureAtlas atlas) {
        load(effectFile, atlas, null);
    }

    public void load(FileHandle effectFile, TextureAtlas atlas, String atlasPrefix) {
        loadEmitters(effectFile);
        loadEmitterImages(atlas, atlasPrefix);
    }

    public void loadEmitters(FileHandle effectFile) {
        requireClassicImages();
        InputStream input = effectFile.read();
        emitters.clear();
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new InputStreamReader(input), 512);
            do {
                ParticleEmitter emitter = newEmitter(reader);
                emitters.add(emitter);
            } while (reader.readLine() != null);
        } catch (IOException ex) {
            throw new GdxRuntimeException("Error loading effect: " + effectFile, ex);
        } finally {
            StreamUtils.closeQuietly(reader);
        }
    }

    public void loadEmitterImages(TextureAtlas atlas) {
        loadEmitterImages(atlas, null);
    }

    public void loadEmitterImages(TextureAtlas atlas, String atlasPrefix) {
        requireClassicImages();
        for (int i = 0, n = emitters.size; i < n; i++) {
            ParticleEmitter emitter = emitters.get(i);
            if (emitter.getImagePaths().size == 0) continue;
            Array<Sprite> sprites = new Array<Sprite>();
            Array<String> imagePaths = emitter.getImagePaths();
            for (int j = 0, m = imagePaths.size; j < m; j++) {
                String imagePath = imagePaths.get(j);
                String imageName = new File(imagePath.replace('\\', '/')).getName();
                int lastDotIndex = imageName.lastIndexOf('.');
                if (lastDotIndex != -1) imageName = imageName.substring(0, lastDotIndex);
                if (atlasPrefix != null) imageName = atlasPrefix + imageName;
                Sprite sprite = atlas.createSprite(imageName);
                if (sprite == null) throw new MissingParticleAtlasRegionException(imageName);
                sprites.add(sprite);
            }
            emitter.setSprites(sprites);
        }
    }

    public void loadEmitterImages(FileHandle imagesDir) {
        requireClassicImages();
        ownsTexture = true;
        ObjectMap<String, Sprite> loadedSprites = new ObjectMap<String, Sprite>(emitters.size);
        for (int i = 0, n = emitters.size; i < n; i++) {
            ParticleEmitter emitter = emitters.get(i);
            if (emitter.getImagePaths().size == 0) continue;
            Array<Sprite> sprites = new Array<Sprite>();
            Array<String> imagePaths = emitter.getImagePaths();
            for (int j = 0, m = imagePaths.size; j < m; j++) {
                String imagePath = imagePaths.get(j);
                String imageName = new File(imagePath.replace('\\', '/')).getName();
                Sprite sprite = loadedSprites.get(imageName);
                if (sprite == null) {
                    sprite = new Sprite(loadTexture(imagesDir.child(imageName)));
                    loadedSprites.put(imageName, sprite);
                }
                sprites.add(sprite);
            }
            emitter.setSprites(sprites);
        }
    }

    protected ParticleEmitter newEmitter(BufferedReader reader) throws IOException {
        return new ParticleEmitter(reader);
    }

    protected ParticleEmitter newEmitter(ParticleEmitter emitter) {
        return new ParticleEmitter(emitter);
    }

    protected Texture loadTexture(FileHandle file) {
        return new Texture(file, false);
    }

    /**
     * Disposes the texture for each sprite for each ParticleEmitter.
     */
    public void dispose() {
        if (!ownsTexture) return;
        for (int i = 0, n = emitters.size; i < n; i++) {
            ParticleEmitter emitter = emitters.get(i);
            Array<Sprite> sprites = emitter.getSprites();
            for (int j = 0, m = sprites.size; j < m; j++) {
                sprites.get(j).getTexture().dispose();
            }
        }
    }

    /**
     * Returns the bounding box for all active particles. z axis will always be zero.
     */
    public BoundingBox getBoundingBox() {
        if (bounds == null) bounds = new BoundingBox();

        BoundingBox bounds = this.bounds;
        bounds.inf();
        for (int i = 0, n = this.emitters.size; i < n; i++)
            bounds.ext(this.emitters.get(i).getBoundingBox());
        return bounds;
    }

    /**
     * Permanently scales all the size and motion parameters of all the emitters in this effect. If this effect originated from a
     * {@link ParticleEffectPool}, the scale will be reset when it is returned to the pool.
     */
    public void scaleEffect(float scaleFactor) {
        scaleEffect(scaleFactor, scaleFactor, scaleFactor);
    }

    /**
     * Permanently scales all the size and motion parameters of all the emitters in this effect. If this effect originated from a
     * {@link ParticleEffectPool}, the scale will be reset when it is returned to the pool.
     */
    public void scaleEffect(float scaleFactor, float motionScaleFactor) {
        scaleEffect(scaleFactor, scaleFactor, motionScaleFactor);
    }

    /**
     * Permanently scales all the size and motion parameters of all the emitters in this effect. If this effect originated from a
     * {@link ParticleEffectPool}, the scale will be reset when it is returned to the pool.
     */
    public void scaleEffect(float xSizeScaleFactor, float ySizeScaleFactor, float motionScaleFactor) {
        xSizeScale *= xSizeScaleFactor;
        ySizeScale *= ySizeScaleFactor;
        motionScale *= motionScaleFactor;
        for (int i = 0, n = emitters.size; i < n; i++) {
            ParticleEmitter particleEmitter = emitters.get(i);
            particleEmitter.scaleSize(xSizeScaleFactor, ySizeScaleFactor);
            particleEmitter.scaleMotion(motionScaleFactor);
        }
    }

    /**
     * Sets the {@link ParticleEmitter#setCleansUpBlendFunction(boolean) cleansUpBlendFunction}
     * parameter on all {@link ParticleEmitter ParticleEmitters} currently in this ParticleEffect.
     * <p>
     * IMPORTANT: If set to false and if the next object to use this Batch expects alpha blending, yor are responsible for setting
     * the Batch's blend function to (GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA) before that next object is drawn.
     */
    public void setEmittersCleanUpBlendFunction(boolean cleanUpBlendFunction) {
        for (int i = 0, n = emitters.size; i < n; i++) {
            emitters.get(i).setCleansUpBlendFunction(cleanUpBlendFunction);
        }
    }
}
