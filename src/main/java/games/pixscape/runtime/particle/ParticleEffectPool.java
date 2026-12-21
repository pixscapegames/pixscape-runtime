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

import games.pixscape.runtime.api.ParticleSource.Parameter;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Pool;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;

/*
 * Derived from libGDX ParticleEffectPool and modified by Pixscape only for
 * package relocation and use with Pixscape's ParticleEffect fork.
 */

/**
 * {@code SUPPORTED_EXPERT} pool for copies of one {@link ParticleEffect} template.
 *
 * <p>Each obtained effect belongs to this pool until returned exactly once through
 * {@link PooledEffect#free()}. Returning it resets emitter state and restores template scaling;
 * callers must not retain or use the effect after freeing it.</p>
 */
public class ParticleEffectPool extends Pool<ParticleEffectPool.PooledEffect> {
    private final ParticleEffect effect;

    public ParticleEffectPool(ParticleEffect effect, int initialCapacity, int max) {
        super(initialCapacity, max);
        this.effect = effect;
    }

    private int dormant;

    // Pool.fill pushes in creation order. Keep the original started instance on top,
    // deferring random draws for additional copies until they would have been built.
    void reserve(int count) {
        int missing = count - getFree();
        if (missing <= 0) return;
        int previous = getFree();
        Array<PooledEffect> existing = null;
        if (previous > 0) {
            // Increasing a previously prepared reserve must not change its borrow order.
            existing = new Array<>(previous);
            while (getFree() > 0) existing.add(obtain());
        }
        dormant = previous == 0 ? missing - 1 : missing;
        try {
            fill(missing);
        } finally {
            dormant = 0;
            for (int i = previous - 1; i >= 0; i--) {
                super.free(existing.get(i));
            }
        }
    }

    protected PooledEffect newObject() {
        PooledEffect pooledEffect = new PooledEffect(effect);
        if (dormant > 0) {
            dormant--;
            pooledEffect.pendingStart = true;
        } else {
            pooledEffect.start();
        }
        return pooledEffect;
    }

    /** Cold atlas publication: update the template and dormant instances, retaining storage. */
    public void rebindAtlas(TextureAtlas atlas) {
        effect.loadEmitterImages(atlas);
        Array<PooledEffect> dormant = new Array<PooledEffect>(getFree());
        while (getFree() > 0) {
            dormant.add(obtain());
        }
        try {
            for (int i = 0; i < dormant.size; i++) {
                dormant.get(i).loadEmitterImages(atlas);
            }
        } finally {
            // Reverse order preserves the pool's reuse order.
            for (int i = dormant.size - 1; i >= 0; i--) {
                free(dormant.get(i));
            }
        }
    }

    ParticleEffect template() {
        return effect;
    }

    void publish(ParticleImages images) {
        images.apply(effect);
        Array<PooledEffect> dormant = new Array<>(getFree());
        while (getFree() > 0) {
            dormant.add(obtain());
        }
        // Already reset. Another reset would consume random values and perturb live emitters.
        for (int i = dormant.size - 1; i >= 0; i--) {
            PooledEffect copy = dormant.get(i);
            restoreImages(copy);
            super.free(copy);
        }
    }

    private void restoreImages(PooledEffect copy) {
        Array<ParticleEmitter> templates = effect.getEmitters();
        Array<ParticleEmitter> emitters = copy.getEmitters();
        for (int i = 0; i < Math.min(templates.size, emitters.size); i++) {
            emitters.get(i).restoreImages(templates.get(i));
        }
    }

    public void free(PooledEffect effect) {
        // A live standalone preview can outlast the owning fallback pool and its pixels.
        // Never put an adopted native instance back into that classic pool.
        Array<ParticleEmitter> templates = this.effect.getEmitters();
        for (int i = 0; i < Math.min(templates.size, effect.getEmitters().size); i++) {
            if (effect.getEmitters().get(i).transferredFrom(templates.get(i))) {
                return;
            }
        }
        if (effect.controlled) {
            for (int i = 0; i < templates.size; i++) {
                effect.getEmitters().get(i).resetControls(templates.get(i));
            }
            effect.controlled = false;
        }
        restoreImages(effect);
        super.free(effect);

        effect.reset(false); // copy parameters exactly to avoid introducing error
        if (effect.xSizeScale != this.effect.xSizeScale || effect.ySizeScale != this.effect.ySizeScale
                || effect.motionScale != this.effect.motionScale) {
            Array<ParticleEmitter> emitters = effect.getEmitters();
            Array<ParticleEmitter> templateEmitters = this.effect.getEmitters();
            for (int i = 0; i < emitters.size; i++) {
                ParticleEmitter emitter = emitters.get(i);
                ParticleEmitter templateEmitter = templateEmitters.get(i);
                emitter.matchSize(templateEmitter);
                emitter.matchMotion(templateEmitter);
            }
            effect.xSizeScale = this.effect.xSizeScale;
            effect.ySizeScale = this.effect.ySizeScale;
            effect.motionScale = this.effect.motionScale;
        }
    }

    public class PooledEffect extends ParticleEffect {
        private boolean controlled;

        /** INTERNAL. Each change starts from this pool's untouched template. */
        public void direction(float degrees, boolean mirror) {
            controlled = true;
            for (int i = 0; i < getEmitters().size; i++) {
                getEmitters().get(i).direction(effect.getEmitters().get(i), degrees, mirror);
            }
        }

        public void moveWhole(float x, float y) {
            for (int i = 0; i < getEmitters().size; i++) {
                getEmitters().get(i).setPosition(x, y, true);
            }
        }

        public void size(float x, float y) {
            controlled = true;
            for (int i = 0; i < getEmitters().size; i++) {
                getEmitters().get(i).size(x, y);
            }
        }

        /** INTERNAL. Null parameter selects the packed RGBA tint. */
        public void control(int index, Parameter parameter, float multiplier, int tint) {
            int count = getEmitters().size;
            if (index < -1 || index >= count) {
                throw new IllegalArgumentException("Invalid emitter index " + index);
            }
            controlled = true;
            int end = index < 0 ? count : index + 1;
            for (int i = Math.max(0, index); i < end; i++) {
                ParticleEmitter emitter = getEmitters().get(i);
                if (parameter == null) {
                    emitter.tint(tint);
                    continue;
                }
                switch (parameter) {
                    case SIZE:
                        emitter.size(multiplier, multiplier);
                        break;
                    case SPEED:
                        emitter.speed(multiplier);
                        break;
                    case RATE:
                        emitter.rate(multiplier);
                        break;
                    case ALPHA:
                        emitter.opacity(multiplier);
                        break;
                }
            }
        }

        boolean pendingStart;
        PooledEffect(ParticleEffect effect) {
            super(effect);
        }

        public void free() {
            ParticleEffectPool.this.free(this);
        }
    }
}
