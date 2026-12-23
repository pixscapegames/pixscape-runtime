package games.pixscape.runtime.api;

import games.pixscape.runtime.particle.ParticleEffect;
import games.pixscape.runtime.particle.ParticleEmitter.Particle;

/**
 * Spawns particle emitters from resources prepared by scene Runtime Availability.
 * Gameplay calls never initiate particle file or atlas preparation.
 */
public interface ParticlesAPI {
    /**
     * Creates independent settings for an available effect in the current World.
     * Sources of the same effect share its prepared capacity. No entity is created
     * and no simulation is borrowed until playback. Use on the Runtime thread.
     * Implementations without reusable sources may reject this optional operation.
     * @throws IllegalStateException if the effect is unavailable
     */
    default ParticleSource createSource(String effectPath) {
        throw new UnsupportedOperationException("Reusable particle sources are unavailable");
    }

    /**
     * Copy a prepared native scene template after READY, outside World processing and rendering.
     * Configure, position, start and advance the returned simulation yourself on the Runtime thread.
     * For ECS simulation use {@link ParticleFacade#prepareEffect()} instead.
     * Keep the emitter structure, image paths and slot arrays intact. Draw active particles
     * with {@link CommonBatch#draw(Particle)}. Classic sprite and Batch operations are unavailable.
     * Shared images follow compatible publications. Use releaseCopy, never dispose or pool this object.
     * @throws IllegalStateException if not prepared, not native or outside the acquisition phase
     */
    ParticleEffect copyPrepared(String effectName);

    /**
     * Remove producers first. Return this engine's copy outside processing on the Runtime thread.
     * Repeated returns, including after scene retirement, have no effect. Discard all aliases.
     */
    void releaseCopy(ParticleEffect copy);

    /**
     * Simulated milliseconds including life offset for an active slot of a current application copy.
     * A recycled slot may reuse the same Java object. Read it again from the active array.
     */
    int ageMillis(Particle particle);

    /**
     * Outside rendering, capture final corners and local UVs into a reusable quad.
     * The returned view survives release but expires on republication or scene retirement.
     * @throws IllegalArgumentException for invalid slots or unrepresentable vertices
     * @throws IllegalStateException if this native image has no public asset identity
     */
    AssetRegionRef copyQuad(Particle particle, Quad out);

    /**
     * @throws IllegalStateException if the effect was not prepared before READY
     */
    ParticleRef spawn(String effectPathOrName, float x, float y);

    /**
     * @throws IllegalStateException if the effect was not prepared before READY
     */
    ParticleRef oneshot(String effectPathOrName, float x, float y);
}
