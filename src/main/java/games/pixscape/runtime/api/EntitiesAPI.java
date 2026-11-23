package games.pixscape.runtime.api;

/**
 * High-level entity identity access.
 *
 * <p>A stable identity is optional for Runtime creations that do not need one.
 * Identities loaded from Studio and those required by existing relations are preserved.
 * Use {@link #ensureStableId(int)} for explicit assignment; identity reads do not allocate IDs.
 * Use {@code stableId} as the preferred persistent/public identity when one is needed.
 * {@code entityId} is runtime/ECS-oriented and may be short-lived or recycled. Single identity/name resolutions use
 * the existing indexes, but acquiring an EntityRef allocates its captured handle. Resolve once
 * during setup and retain references/facades for per-frame control; reacquire after replacement.
 * findAllByTag intentionally allocates a snapshot proportional to the matching entities.</p>
 */
public interface EntitiesAPI {
    /**
     * Returns a tolerant reference bound to the current incarnation of the provided
     * runtime {@code entityId}. An absent or later-stale reference is inert.
     */
    EntityRef ofEntityId(int entityId);

    /**
     * Returns a tolerant reference bound to the entity currently resolved from a
     * persistent/public {@code stableId}. It does not follow later reuse or replacement.
     */
    EntityRef ofStableId(int stableId);

    /**
     * Same as {@link #ofEntityId(int)} but throws when the entity does not exist at
     * acquisition time. The returned reference can later become stale and inert.
     */
    EntityRef requireEntityId(int entityId);

    /**
     * Same as {@link #ofStableId(int)} but throws when not found at acquisition time.
     * The returned reference can later become stale and inert.
     */
    EntityRef requireStableId(int stableId);

    /**
     * Strictly resolves one entity currently indexed by {@code tag}.
     *
     * <p>When several entities share the tag, no particular match is promised.
     * Use {@link #findAllByTag(String)} when all current matches are required.</p>
     * The returned reference can later become stale and inert.
     */
    EntityRef requireTag(String tag);

    /**
     * Returns a caller-owned snapshot of all entities currently indexed by
     * {@code tag}, with no ordering guarantee.
     *
     * <p>Missing, null and blank tags return an empty array. Each reference is
     * bound to the captured entity incarnation and becomes stale rather than
     * retargeting a recycled Runtime entity ID.</p>
     */
    EntityRef[] findAllByTag(String tag);

    /**
     * Returns a caller-owned snapshot of direct members of all layers whose name
     * exactly equals {@code layerName} (case-sensitive, without trimming), in the
     * current World, like the other entity searches. Null, missing or empty layers
     * return an empty array. Duplicate names are combined without duplicate entities.
     * Layer entities are excluded; data-only objects are included. Membership uses
     * {@code EntityIndexComponent.layerIndex} on top-level entities; Game Object
     * members are excluded, without traversing their hierarchies.
     * Order is unspecified; captured references become stale rather than following
     * recycled IDs or replacement Worlds. Later mutations do not change this array.
     *
     * <p>The first call, or the first call after layer/membership invalidation, builds
     * an O(L + E) index over layers and content entities. Unchanged calls cost O(1 + K)
     * for K results and allocate only the snapshot and captured references. Transform
     * and gameplay-property edits do not invalidate the index. Structural changes
     * become visible after normal ECS subscription synchronization (World processing).
     * Expert ECS edits to layer names/indices or entity membership must signal
     * {@code DirtyTrackerSystem.layer(entityId)} after the edit.</p>
     * <p>Marking a published scene layer also invalidates its numeric destination index.
     * The next numeric lookup may rebuild O(L) layer entries; subsequent hits and misses
     * are O(1) average. Ordinary content membership moves do not rebuild that index.
     * Renumbering does not move content automatically: update intended memberships explicitly.
     * Duplicate numeric destinations remain ambiguous and are rejected by placement APIs.</p>
     *
     * <pre>{@code
     * for (EntityRef point : api.entities().findAllByLayerName("spawn-points")) {
     *     int role = point.properties().getInt("role", -1);
     *     float x = point.transform().x();
     *     float y = point.transform().y();
     *     // Apply game logic according to role.
     * }
     * }</pre>
     */
    EntityRef[] findAllByLayerName(String layerName);

    /**
     * Snapshot of a Tiled layer's contents, separate from Pixscape scene-layer names.
     * Object layers yield their direct children; tile/image layers yield their
     * existing content entity. Duplicate names combine their contents. Publication,
     * invalidation and allocation costs match {@link #findAllByLayerName(String)}.
     */
    EntityRef[] findAllByTiledLayerName(String layerName);

    /**
     * Strictly resolves the entity currently indexed by {@code name}.
     * The returned reference can later become stale and inert.
     */
    EntityRef requireName(String name);

    /**
     * Resolves the current runtime {@code entityId} from an assigned {@code stableId},
     * or {@code -1} when no live entity is indexed by that stable ID. This does not
     * imply that entities without assigned identities are absent.
     * Use {@link #existsStableId(int)} to check this stable-ID lookup, or
     * {@link #existsEntityId(int)} when checking a raw runtime entity ID.
     */
    int entityIdOf(int stableId);

    int findEntityId(int stableId, int defaultValue);

    /**
     * Reads the assigned persistent/public identity of the current runtime {@code entityId},
     * or {@code -1} when no assigned identity is available (including a live entity without one).
     * Does not create an identity component, assign an ID, or advance the allocator.
     * Use {@link #existsEntityId(int)} to check the raw ID, not a comparison with {@code -1}.
     * Raw entity IDs may be recycled; retain an {@link EntityRef} and use
     * {@link EntityRef#exists()} when incarnation safety is required.
     */
    int stableIdOf(int entityId);

    /**
     * Explicitly assigns and immediately indexes a stable ID for the active runtime
     * {@code entityId} if needed, creating its identity component when absent.
     * Returns the existing identity without consuming another ID when already assigned.
     * Returns {@code -1} if the raw entity ID is inactive or no World is bound.
     * Use {@link #existsEntityId(int)} to check that raw ID before requesting assignment;
     * raw IDs do not protect against entity-ID recycling.
     */
    int ensureStableId(int entityId);

    boolean existsEntityId(int entityId);

    boolean existsStableId(int stableId);

    /**
     * Schedules entity destruction through ECS deletion.
     *
     * <p>Effects become fully visible after the next normal world processing step
     * (for example the next engine {@code render()} call that processes the world).</p>
     */
    void destroy(EntityRef ref);

    /**
     * Same semantics as {@link #destroy(EntityRef)} for a runtime entityId.
     */
    void destroyEntityId(int entityId);

    /**
     * Same semantics as {@link #destroy(EntityRef)} for a stableId lookup.
     */
    void destroyStableId(int stableId);
}
