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

    /** Move an emitting source in its scene layer. Completion freezes the last position. */
    void setPosition(long token, float x, float y);

    /** Live multipliers. SIZE and ALPHA affect all rendered particles. SPEED scales native
     * velocity, not gravity, travel speed or simulation time. RATE scales future periodic births.
     * The native first burst and minimum count are independent of periodic emission. */
    enum Parameter { SIZE, SPEED, RATE, ALPHA }

    /** Apply to every emitter. SIZE multiplies the launch size. */
    default void set(long token, Parameter parameter, float multiplier) {
        set(token, -1, parameter, multiplier);
    }

    /** Zero-based emitter in file order, or -1 for all. Multipliers replace previous values. */
    default void set(long token, int emitter, Parameter parameter, float multiplier) {
        throw new UnsupportedOperationException("Live particle parameters are unavailable.");
    }

    /** RGBA8888 tint multiplier for live and future particles. Use -1 to restore white. */
    default void tint(long token, int rgba) {
        tint(token, -1, rgba);
    }

    default void tint(long token, int emitter, int rgba) {
        throw new UnsupportedOperationException("Live particle tint is unavailable.");
    }

    /** Select whole-effect translation for future position writes, including action samples.
     * By default only native attached emitters transport living particles. */
    default void moveWholeEffect(long token, boolean enabled) {
        throw new UnsupportedOperationException("Particle translation is unavailable.");
    }

    /** Rotate the original angular ranges for future births. Zero points along authored +X. */
    default void directionDeg(long token, float degrees) {
        directionDeg(token, degrees, false);
    }

    default void directionRad(long token, float radians) {
        directionDeg(token, radians * com.badlogic.gdx.math.MathUtils.radiansToDegrees);
    }

    /** Reflect the original angular distribution about Y before applying the rotation. */
    default void directionDeg(long token, float degrees, boolean mirrorX) {
        throw new UnsupportedOperationException("Particle direction is unavailable.");
    }

    /** Detach all actions and stop emitting. Live particles expire normally, with controls frozen. */
    void complete(long token);

    /** Schedule normal deferred removal. */
    void remove(long token);
}
