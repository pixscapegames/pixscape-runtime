package games.pixscape.runtime.api;

import games.pixscape.runtime.particle.ParticleEffect;

/**
 * A prepared, World-bound control for independent ECS emissions. Runtime thread only.
 * Keep the source, not a component or a native simulation. Tokens are opaque, nonzero
 * and never reassigned. Operations on foreign or expired tokens have no effect.
 * A fading emission remains live until its entity is removed by the World.
 */
public interface ParticleSource {
    /** Synchronous configuration before the first simulation step. */
    interface Initializer {
        /**
         * Borrowed only for this call, under the rules of {@link ParticleFacade#prepareEffect()}.
         * Set complete parameters on every acquisition. Do not retain, advance or free the effect,
         * change the World, or replace its resources here.
         */
        void configure(ParticleEffect effect);
    }

    /** Resolve an exact, unambiguous scene layer name now. Default index is zero. */
    ParticleSource layer(String name);

    /** Select a scene layer for future emissions. */
    ParticleSource layer(int index);

    /** Select the render order within the layer. Defaults to zero. */
    ParticleSource order(int zIndex);

    /** Set a finite, nonnegative multiplier. Defaults to one. */
    ParticleSource size(float multiplier);

    /** Bypass ambient lighting for future emissions. Defaults to false. */
    ParticleSource ignoreAmbientLighting(boolean ignore);

    /** Set the playback mode for play. Defaults to false. */
    ParticleSource loop(boolean looping);

    /** Play using the current settings. Subsequent changes only affect new emissions. */
    long play(float x, float y);

    /** Play with synchronous initialization. Failure schedules removal before propagating. */
    long play(float x, float y, Initializer initializer);

    /** Play once without changing the configured loop mode. */
    long oneshot(float x, float y);

    /** Play once with the same borrowing and failure rules as play. */
    long oneshot(float x, float y, Initializer initializer);

    /** True until actual removal, including during a fade. */
    boolean isActive(long token);

    /** Current Artemis index for observation, or -1 if inactive. Never use the index as identity. */
    int entityId(long token);

    /** Move a live emission in its scene layer. */
    void setPosition(long token, float x, float y);

    /** Stop emitting and let the last particles expire. */
    void complete(long token);

    /** Schedule normal deferred removal. */
    void remove(long token);
}
