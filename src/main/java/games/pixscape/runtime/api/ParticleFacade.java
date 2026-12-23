package games.pixscape.runtime.api;

import games.pixscape.runtime.particle.ParticleEffect;

/**
 * High-level particle emitter controls for one entity.
 * Setters may establish the minimum authored transform and emitter capability.
 */
public interface ParticleFacade {
    boolean exists();

    /**
     * {@code SUPPORTED_EXPERT} synchronously realizes and borrows this entity's live effect.
     * Uses only scene-prepared resources; never loads files, processes the World, or advances
     * particles. Valid immediately after spawn/oneshot and before the first frame, even when
     * hidden or paused. Repeated calls reuse the same instance while its resource is unchanged.
     * Lookup is O(1); acquisition initializes only this effect's emitters/storage.
     *
     * <p>Call on the Runtime thread outside World processing/render submission. The returned
     * Pixscape fork is LibGDX-compatible and owned by the Runtime. Do not update, draw, reset,
     * free or dispose it, replace its emitter/sprite collections, or dispose borrowed textures.
     * Configure emitter parameters before emission. Entity position, looping and playback
     * remain controlled by the facades. Native parameter changes follow LibGDX pooling rules:
     * they can survive reuse, so assign complete values on every acquisition, not increments.
     *
     * <p>The reference expires on entity/capability removal, effect replacement, automatic
     * completion, resource invalidation, scene replacement or engine disposal. Do not retain
     * or use it afterward, even if a pool later returns the same Java object to another entity.
     *
     * <p>The ECS advances this effect. For manual simulation use {@link ParticlesAPI#copyPrepared(String)}.
     *
     * @return the borrowed effect, or null for a stale/deleted entity handle
     * @throws IllegalStateException for a live entity without particle/transform capability,
     *         a missing particle system, or a resource absent from Runtime Availability
     */
    ParticleEffect prepareEffect();

    /**
     * Changes the authored particle resource request.
     *
     * <p>The replacement must already be prepared by scene Runtime Availability. Successful
     * replacement remains atomic; the caller never owns or disposes the pooled effect.</p>
     *
     * @throws IllegalArgumentException when the effect path or atlas tag is blank
     * @throws IllegalStateException    when the requested effect was not prepared before READY
     */
    ParticleFacade setEffect(String effectPath, String atlasTag);

    ParticleFacade setLooping(boolean looping);

    ParticleFacade setAutoStart(boolean autoStart);

    /**
     * Applies to all emitters of this instance; does not enable local-light reception.
     */
    ParticleFacade setIgnoreAmbientLighting(boolean ignore);

    boolean isIgnoringAmbientLighting();

    ParticleFacade play();

    ParticleFacade pause();

    ParticleFacade resume();

    ParticleFacade restart();

    ParticleFacade stop();

    /**
     * Stops new emission, lets existing particles finish, then removes this runtime emitter.
     */
    ParticleFacade complete();

    boolean isPaused();

    boolean isLooping();
}
