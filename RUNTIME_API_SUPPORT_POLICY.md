# Pixscape Runtime API Support Policy

Pixscape Runtime exposes three API support levels:

```text
HIGH_LEVEL
SUPPORTED_EXPERT
INTERNAL
```

These levels describe which parts of the Runtime are intended for application developers, how much compatibility they provide, and which parts remain free to evolve with the implementation.

Java visibility alone does not define the supported API. A `public` class may still be an internal Runtime detail when public visibility is required by Artemis, serialization, tooling, testing, or other technical constraints.

Support levels describe API compatibility and maintenance intent. They do not define a support SLA or a commercial support commitment.

Availability is defined by each operation, not by Java visibility or a non-null facade.
Strict creation and lookup methods must provide the usable result they promise or report failure;
tolerant entity/capability queries and borrowed lifecycle-bound resources retain their documented
absence and stale-handle semantics. Progressive scene loads and deferred spawns have explicit
completion boundaries. Do not use an extra render or simulation step to obtain a result promised
synchronously. Tests must assert usable resources and associations, not only absence of exceptions.

Atlas asset resolution by ID and logical name uses the complete publication index, including
misses. Name matching ignores case, directories and extensions, and preserves the first matching
atlas group for homonyms; IDs disambiguate. Externally owned atlas edits require republication at
a safe lifecycle point. Region views expose immutable metadata and publication status.
They never provide a borrowed page texture.

### Project atlas filtering

Each domain in `project.json` has independent minification (MIN) and magnification (MAG) settings. MIN applies when a texture is displayed smaller than its original size. MAG applies when displayed larger. The following project fragment smooths reduced scene artwork and enlarged HUD elements.

```json
{
  "sceneAtlasMinFilter": "Linear",
  "sceneAtlasMagFilter": "Nearest",
  "hudAtlasMinFilter": "Nearest",
  "hudAtlasMagFilter": "Linear"
}
```

Each omitted field defaults independently to `Linear`. A supplied value must be the exact string `"Linear"` or `"Nearest"`. Nulls, other types and mipmap filters fail project loading with the field name. No mipmaps are generated. `RuntimeConfig.sceneFilters()` and `hudFilters()` return immutable `AtlasFilter.Pair` values in MIN, MAG order.

After scene readiness, call `engine.applyFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Linear)` on the GL thread between batches to temporarily use nearest minification and linear magnification. This changes every current scene color page and its array, including embedded normals and the white layer. Borrowers of the same texture see the change. The call leaves the configuration, independent normal pages, HUD, framebuffers and lookup tables unchanged. Scene publication, reload, array reconstruction and context restoration restore the project setting even on retained color pages. A change to either scene axis restores both project values. Updating only HUD sampling or confirming unchanged settings preserves a scene override.

The HUD keeps the physical packing profile `hud-fixed-2048-linear-clamp`. Sampling applies after validation to its pages and array, including shared images, bitmap fonts and skin regions. Standalone `HudScreenRuntime` and `HudScreenLoader` accept an explicit pair such as `AtlasFilter.Pair.of(AtlasFilter.Nearest, AtlasFilter.Linear)` and default to `AtlasFilter.Pair.LINEAR_LINEAR`. Use `HudResources.setAtlasFilter` between batches to change live HUD sampling. The resource retains this choice through context restoration.

## 1. API levels

### `HIGH_LEVEL`

`HIGH_LEVEL` is the primary API for normal game development.

It includes `PixscapeEngine`, `PixscapeAPI`, scene loading, entity and asset references, and the domain APIs exposed through `games.pixscape.runtime.api`.

The high-level API is designed to hide Runtime implementation details such as render storage, synchronization systems, dirty tracking, compiler caches, and internal ECS state.

Use this level whenever it provides the functionality you need.

### `SUPPORTED_EXPERT`

`SUPPORTED_EXPERT` provides deliberate access to lower-level Runtime features for experienced LibGDX and Artemis users.

Typical expert use includes:

- custom Artemis systems and ECS access;
- authored component access;
- custom render integration;
- diagnostics and profiling;
- advanced physics integration;
- native Box2D access;
- Tiled and Spatial tooling or queries;
- Runtime loaders, registries, compilers, and authoring tools intended for extension.

These APIs are supported integration points, not accidental implementation leaks.

They may expose stronger lifecycle, ownership, ordering, mutation, or performance constraints than the high-level API. Their documented behavior is part of the contract, but their internal layout may evolve more freely.

### `INTERNAL`

`INTERNAL` covers replaceable Runtime implementation machinery.

This includes, for example:

- synchronization and pipeline systems;
- temporary or derived render storage;
- cache and publication intermediates;
- renderer construction details;
- internal loading and preparation machinery;
- implementation-specific Spatial, Tiled, physics, and rendering helpers.

Some of these types are Java-public for technical or first-party tooling reasons. That does not make them part of the supported compatibility API.

Applications may technically reference them, but such code can require changes on any Runtime upgrade.

## 2. Compatibility

Before Runtime 1.0, breaking changes may still occur in supported APIs while the architecture matures.

Changes to `HIGH_LEVEL` APIs should be kept deliberate, documented, and limited to cases where the design genuinely needs to evolve.

Changes to `SUPPORTED_EXPERT` APIs may occur more often, especially when required by architecture or performance work. When they affect a documented integration point, the change should be called out and migration guidance provided when practical.

`INTERNAL` APIs carry no compatibility guarantee.

TA5.3 migration for expert renderers. Recompile custom batch implementations and callers of the long `MetricsBatch.draw` overload. Its binary signature changed. Keep the four material bounds, then pass eight floats in Batch corner order. Replace the former vertical cuts `blV, tlV, trV, brV` with `u, blV, u, tlV, u2, trV, u2, brV` for the same rectangle. An implementation handling VFX must consume all four pairs independently. The default method rejects unsupported mappings. The short rectangle overload remains available. VFX insertion now requires a priority mode. Direct edits of material bounds alone do not update a slot's initialized corners. Populate the intended bounds at insertion.

After Runtime 1.0:

| Level | Compatibility |
|---|---|
| `HIGH_LEVEL` | The documented public contract follows SemVer: a breaking change requires a major Runtime version. It remains the preferred API, with extra effort to avoid breaks; deprecation should normally precede removal, and unavoidable breaks should include migration guidance. |
| `SUPPORTED_EXPERT` | The documented public contract also follows SemVer: a breaking change requires a major Runtime version. Its stronger lifecycle, ownership, ordering, mutation, and performance constraints remain part of that contract. Undocumented layout and implementation details remain free to evolve. |
| `INTERNAL` | No compatibility guarantee. Types may be renamed, moved, changed, or removed between releases. |

Semantic versioning applies to the supported API, not to every Java-public class in the Runtime.

## 3. Main supported boundaries

The following table summarizes the intended API surface. It is not an exhaustive class inventory; Javadoc on individual types or members may define more specific rules.

| Area | Level |
|---|---|
| `PixscapeEngine`, `PixscapeAPI`, scene lifecycle and loading handles | `HIGH_LEVEL` |
| Domain APIs, facades, factories, refs and views under `runtime.api` | `HIGH_LEVEL` |
| `runtime.api.Quad`, its corner order, local UVs, packed colors and twenty-float layout | `HIGH_LEVEL` |
| `ECSAPI` and direct Artemis World/component/system access exposed by the engine | `SUPPORTED_EXPERT` |
| Custom system and render integration hooks exposed by `PixscapeEngine` | `SUPPORTED_EXPERT` |
| Authored ECS components and authored physics, Tiled and Spatial data | `SUPPORTED_EXPERT` |
| Registries, diagnostics, profiling and supported query/compiler tools | `SUPPORTED_EXPERT` |
| Native Box2D objects obtained through supported Runtime APIs | `SUPPORTED_EXPERT` |
| Supported particle authoring and pooling types | `SUPPORTED_EXPERT` |
| `MaterializedHud`, its indexed typed widget accessors, and `HudDialog` | `SUPPORTED_EXPERT` (borrowed native Scene2D/Textra objects) |
| Pipeline machinery and derived storage without an explicit expert contract | `INTERNAL` |
| Renderer construction and implementation-specific render state | `INTERNAL` |
| Resource preparation, cache publication and other engine choreography | `INTERNAL` |

A supported type can contain individual members with a different contract. In particular, a high-level API may expose an expert getter or native object without making the returned implementation high-level.

### Deferred gameplay events

Create an `EventBus` from `games.pixscape.runtime.tools.events` on its owner thread.
Keep the channels and share those same instances with producers and listeners.
Each factory call creates a separate channel, even for the same signature.

```java
var bus = new EventBus(256);
var deaths = bus.entityPoints(64);
var drops = bus.points(128);
var spawn = deaths.subscribe(loot::spawn);
var display = drops.subscribe(hud::show);

// The monster system receives deaths. Count overflow explicitly.
if (!deaths.tryPublish(entityId, x, y)) {
    missedSpawns++;
}
bus.flush(); // Deliver deaths before updating loot.

// The loot system receives drops. Treat overflow here as an error.
drops.publish(dropX, dropY);
bus.flush(); // Deliver drops before updating the HUD.

// At teardown
spawn.unsubscribe();
display.close();
bus.clear();
```

The two preallocated batches each hold up to 256 messages overall, including
at most 64 deaths and 128 drops. Size each channel from 1 to the bus limit.
Check `bus.refusals()` and `peakPending()` on the bus and individual channels.
The ID and coordinates are copied. The entity may already be gone at delivery.

Each flush delivers one batch in global publication order. Listeners run in
registration order. Unsubscribing takes effect immediately. Messages and
subscriptions created in a callback wait for the next flush. A failed
callback propagates its exception and abandons the current batch's remaining
deliveries. The next batch survives. Recursive flush and clear during delivery
throw `IllegalStateException`, as does strict publication on overflow.

Outside delivery, clear discards pending messages and detaches listeners.
Channels, storage and counters survive. Release the bus and its channels to
retire scene storage. On the tested Java 21 JVM, warmed publication, delivery
with non-allocating listeners and capacity refusal via tryPublish measured
zero allocated bytes on the calling thread. This excludes setup, subscription
changes, exceptions and arbitrary game code. Other platforms were not
measured for allocations.

### Entity actions

`PixscapeAPI.actions()` returns the HIGH_LEVEL `ActionsAPI` for the READY scene.
The default method lets other implementations opt out with `UnsupportedOperationException`.
The engine clock, pooled execution state and preflight helpers on `PixscapeApiImpl` are INTERNAL.

```java
ActionsAPI actions = engine.api().actions();
actions.reserve(64);
ActionDefinition move = actions.moveTo(800f, 400f, 0.6f, Interpolation.sine);
long first = actions.start(mage, move);
long second = actions.start(elf, move);
actions.cancel(first);
boolean running = actions.isRunning(second);
```

Only `start` schedules work. Each execution captures the initial property on the next
positive `update`, after the World delta is set and before the HUD acts. Rendering does
not advance the clock. A zero duration still waits for that step. The last valid start
on an entity's position, rotation, scale or alpha channel wins. Delays coexist.
Retiring the scene invalidates the facade and tokens. Reacquire the facade for a new
scene. Definitions can be reused with other targets and scenes. Curves are borrowed
and must be safe to share.

Transforms use local member coordinates and respect Physics and Tiled restrictions.
Angles are signed radians without wrapping. Alpha uses the existing sprite tint and
leaves visibility unchanged. Invalid samples stop their action. Initial facade access,
definition construction and capacity growth can allocate. Retain references and
definitions for repeated use.

`sequence` forwards remaining time immediately, including instantaneous steps at
an exact boundary. `parallel` visits unfinished branches in declaration order with
the same delta and consumes the longest branch. Branches must claim disjoint
channels, including nested steps. A composition owns the union of its channels
until it stops. A valid conflicting start cancels the entire previous composition.

`repeat` recaptures each cycle's initial values. Zero repetitions do nothing.
`forever` requires a positive cycle duration. Its duration is positive infinity.
`run` shares a caller-provided Runnable and executes it once per visit. A runtime
exception from it cancels that execution. Public starts from a callback wait for
the next positive update. Keep callbacks safe to share and avoid retaining stale
scene references in them.

Reserve one slot per node in each simultaneous execution, including the root and
every occurrence of a shared definition. Count a loop body once, regardless of
its repetition count. Third-party implementations may opt out of the five
composition factories with the default `UnsupportedOperationException`.

### Reading sprite clip metadata

`AnimationDefinition` and `AnimationClipInfo` are read-only, project-scoped HIGH_LEVEL views.
Reacquire them after project replacement. The definition's `currentClip()` names its authored
default. Reading an entity's selection requires its active asset and its own clip name.

```java
AnimationDefinition asset = engine.api().animations().definition(entity.sprite().assetId());
AnimationClipInfo selected = asset.clipInfo(entity.animation().clip());
AnimationClipInfo authored = asset.defaultClipInfo();
```

The indexed lookup returns the same immutable object for an exact name and null for a null,
blank or unknown name. Bounds include both endpoints and preserve reverse playback order.
Clip duration uses the inclusive frame count divided by authored FPS. Instance playback may
use a different rate. Reading metadata never changes playback or the default selection.

### Adding sprite animations to one instance

After scene READY, an animation must have a registered definition and a binding
in the entity's atlas. Include its images through scene dependencies or declare
the asset in Runtime Availability before export. Atlas availability alone does
not give a sprite permission to play the animation. A dynamic spawn initially
owns only its creation asset.

```java
AnimationsAPI animations = engine.api().animations();
AnimationRef mage = animations.spawn("mage_idle", x, y);
AnimationFacade a = mage.animation();
a.addAnimation("mage_baton"); // Idle continues until the game requests the attack.
a.play("mage_baton", "default").setLoop(false);

// In the game loop, after a normal update:
if (a.isFinished()) {
    a.play("mage_idle", "default").setLoop(true);
}

// An independent instance can add and select in one tick.
AnimationRef otherMage = animations.spawn("mage_idle", x + 150, y);
int attackId = animations.definition("mage_baton").assetId();
otherMage.animation().addAnimation(attackId).play(attackId, null).setLoop(false);
```

[AnimationFacade](src/main/java/games/pixscape/runtime/api/AnimationFacade.java)
is available through `entity.animation()`, `animations.get(entity)` and
`animationRef.animation()`. Both `addAnimation` overloads return the same facade.
They validate the asset even on repeat calls and append its canonical ID at most
once. Lookup uses the registry and atlas indexes, then checks only the instance's
own IDs. No loading, playback reset or render invalidation occurs.
`hasAnimation(attackId, null)` immediately checks the definition's default clip.
`hasClip` and single-argument `play(String)` address the active asset's clips.
An invalid clip in a subsequent selection leaves the association intact.

Names are exact and case-sensitive. Unknown IDs, null, blank or unknown names
and missing bindings throw `IllegalArgumentException` before mutation. Incomplete
or stale handles are inert. Implementations inheriting the interface defaults
throw `UnsupportedOperationException`. Changes belong to this live instance,
including a spawned Game Object member. They do not update a model, other
instances or project files. Reloading the original scene restores its authored
associations. Explicit expert scene serialization still includes the component's
animation IDs.

A Spatial visual uses its exact animation asset and clip settings first.
Otherwise it uses its own initial representation, even when its footprint
belongs to an ancestor. After READY, adding and playing an available asset
in the same tick needs no Spatial setters on a configured character.
Adding an asset only changes the association list. No representation is
borrowed from another visual. A required visual without either setting fails.

### Visual scale and Runtime Physics

`EntityRef.transform().setScale(...)`, `setScaleX(...)`, and `setScaleY(...)` change
visual scale. The sprite and animation scale shortcuts use the same contract.
An ordinary sprite or animation with its own Body accepts negative, uniform, and
non-uniform finite scale, including when that Body has joints. Box2D writeback
preserves this scale. Fixtures, spatial volumes, and joints are neither resized
nor rebuilt automatically; Studio shape/joint adjustment behavior is not a Runtime
operation. A sign change flips the image without reflecting an asymmetric or
offset collision, and a non-centered origin can also shift the image.

Scale propagates through the hierarchy, but a realized native Body is an independent
world-pose boundary. Game Objects require positive uniform scale; single-axis setters
must leave a valid pair. Resizing a Game Object containing authored Physics, including
its own Body or an unrealized Body, is rejected in Runtime and authoring modes. An
unchanged valid pair is allowed. Ancestors of Bodies require unit scale. An ordinary
leaf with its own Body may use finite signed, nonuniform or zero visual scale. A purely
visual child remains independently mutable even under a physical parent.

Position, rotation and origin setters reject changes to an entity whose own realized
Body is owned by Runtime Physics, including while stepping is paused. A bodyless
ancestor may move without transporting realized descendant Bodies; writeback reconstructs
their local transforms from native poses. Configured but unrealized Bodies retain authored
pose semantics. Use `gameObjects().place(...)` for rigid physical assembly movement and
`reparent(...)` for world-pose-preserving hierarchy changes, after their structural
publication boundaries and outside the Box2D lock. Neither command forces processing or stepping.

## 4. ECS, authored state, and serialized data

Pixscape intentionally keeps Artemis available as an expert extension layer.

Authored components may be inspected and deliberately modified by expert code. Such changes must respect the documented validation, dirty/invalidation, identity, unit, and lifecycle rules.

Authored state, derived Runtime state, and exported file representations are not equivalent.

For example:

- authored transform, animation, physics, Tiled, Spatial, visibility, tint, layer, identity, and similar gameplay state can form part of the expert API;
- runtime bodies, compiled fixture caches, texture-region synchronization state, render caches, and similar derived data remain implementation details.

An exported file can contain a calculated value or cache that is needed to read the current format. Documenting that value for a file reader does not make its Java field a supported API or freely mutable gameplay state.

Likewise, classifying a type or field as `INTERNAL` does not remove the need to preserve the documented public-format rules when an implementation change affects serialized data.

A component being public does not imply that every field is caller-owned or safe to mutate.

When a high-level facade exists, it remains the preferred API for ordinary gameplay code.

## 5. Public serialized formats

The Java API support levels and file-format compatibility are separate contracts. Format versions are distinct from the Runtime library version.

The schema files present in this repository are described in [schemas/README.md](schemas/README.md). They define the current file structures, while semantic validation and the declared resource dependencies are also required to interpret an export correctly.

A reader written in another language can resolve the documented type identifiers in an exported file without loading the corresponding Java classes. Moving or renaming a Java class must therefore be treated as a format-affecting change when its name is used as a serialized type identifier.

The currently documented formats do not imply universal compatibility with older files, automatic migration, or permanent stability beyond their stated contracts.

## 6. Expert lifecycle and ownership

Expert APIs may expose borrowed, native, frame-local, or engine-owned objects.

Their Javadocs define the applicable rules, including:

- ownership and mutation rights;
- lifetime;
- rebuild or invalidation behavior;
- required pipeline phase;
- thread expectations;
- dirty or publication requirements;
- borrowed versus copied results;
- allocation or hot-path constraints where relevant.

Borrowed Runtime objects should not be assumed to survive a World, scene, renderer, physics, or other documented rebuild.

Runtime lifecycle methods and built-in systems execute synchronously on the calling thread, normally the LibGDX render thread. Pixscape Runtime does not provide a general thread-safety guarantee.

## 7. Rendering

High-level rendering behavior is accessed through the normal Pixscape APIs.

Advanced rendering remains intentionally extensible. Explicitly documented expert views such as DynamicEntityRenderState, LayerStateSOA, VfxRenderState and FrameRenderQueue retain their phase-specific mutation contracts; their algorithms and general cache construction remain internal. The engine's documented pre/post system hooks, custom submission integration, render queue access, diagnostics, and supported borrowed render state form the expert boundary.

Internal draw-list construction, sorting, synchronization, renderer construction, concrete batching machinery, and other pipeline stages are not compatibility contracts.

Supporting custom rendering does not require freezing the renderer's internal architecture.

## 8. Physics

`PhysicsAPI` is the normal bridge from gameplay code to Runtime physics.

It may return borrowed native Box2D objects such as `World` and `Body`. Using those objects directly is supported expert integration and follows normal Box2D rules together with Pixscape's documented lifecycle constraints.

Authored physics ECS data, supported physics authoring/query services, validation tools, and compiler utilities also belong to the expert surface.

Runtime body components, compiled caches, preparation candidates, and publication machinery remain internal.

Body membership changes (addition/removal of authored body or transform components) are observed
at ECS synchronization. In-place edits to authored physics definitions, including Tiled collision
flags, must publish the appropriate physics dirty bits through `DirtyTrackerSystem.physics`.
High-level setters and physics services handle their own invalidation.
`DirtyTrackerSystem.physics(entityId, PhysicsDirtyBits...)`, `joint(entityId, JointDirtyBits...)`
and `layer(entityId)` are supported expert producer notifications where required by the
authored-data contract. This does not expose tracker queues, consumption, acknowledgment,
revision bookkeeping or cache candidates as caller-owned API. Use the engine thread before
the relevant consumer, outside native stepping/callbacks, and assign complete valid state
before notifying. Joint notification publishes dependency relations immediately; native
reconciliation remains at the normal Physics boundary.

Physics dirtiness does not compile shape geometry or material/filter values. For existing
nonempty shapes, `PhysicsService.ensurePhysics(entityId)` prepares their current sources,
publishes the cache and marks Physics. An empty set receives a default shape; there is no
general empty-geometry replacement API. Reacquire source views and native objects after
replacement. Current Physics masks may rebuild the Body and incident joints; this is not
a promise of an in-place filter update or preservation of native velocities.

Layer-name/index and membership edits require `layer(changedEntityId)`. Scene-layer metadata
marks invalidate numeric destinations as well as names; the next numeric lookup may rebuild
O(L) layer entries, then hits and misses are O(1) average. Ordinary content moves do not
rebuild that destination index. Renumbering does not automatically move content. Structural
changes still become visible at normal Artemis publication; ambiguous destinations reject.
 Internal compiled-fixture
publication must also invalidate its owner. There is no per-frame scan to discover unannounced
physics edits. Initial preparation and explicit physics reactivation still reconcile the whole
physical domain; normal frames reconcile only structural notifications and dirty entities.

Native objects should normally be acquired through supported APIs rather than by coupling application code to Runtime storage components.

## 9. Tiled and Spatial

High-level Tiled and Spatial functionality is exposed through their normal Runtime APIs.

For expert tooling and custom systems, supported surfaces include authored logical data and documented query, compiler, definition, lookup, and diagnostic types.

Derived render storage, synchronization helpers, cache owners, planners, collectors, ordering intermediates, and similar pipeline implementation details remain internal.

Expert mutation of authored data must follow the documented dirty, rebuild, identity, and playback rules.

## 10. Engine lifecycle

Pixscape supports **one active `PixscapeEngine` per application / LibGDX graphics context**.

An application may rebuild the engine's Artemis `World`, load another scene, or otherwise use the supported lifecycle on that engine.

Disposing an engine and later creating another is supported.

Running multiple independent Pixscape engines concurrently against the same LibGDX graphics context is outside the supported contract.

Entity references, typed references, borrowed ECS objects, render state, physics objects, and other derived objects may become stale after the corresponding World, scene, or Runtime rebuild. Reacquire them as documented.

Stable identity is optional for Runtime creations that do not need it. Identities loaded
from Studio and identities required by existing relations are preserved. `ensureStableId(...)`
is the explicit assignment operation; repeated calls preserve an existing identity without
consuming another ID. `stableId()` is a read: it does not create an identity component,
assign an ID, or change the allocator. Its `-1` result can mean either an unassigned
identity on a live entity or a stale reference. You should use `ref.exists()` to check
whether the referenced entity still exists, never `ref.stableId() != -1`. Typed references
may additionally require their capability, as documented by their `exists()` method.
For raw entity IDs, use `entities().existsEntityId(entityId)`; raw IDs can be recycled.

The `PixscapeEngine` Javadoc is the authoritative reference for engine lifecycle details.

## 11. Scene readiness and Runtime Availability

`SceneLoadPhase.READY` is the Runtime resource-readiness boundary.

Before READY, direct scene dependencies and resources declared through Runtime Availability are acquired. Resource types requiring persistent Runtime preparation are also prepared before the scene becomes ready.

After READY, normal gameplay uses prepared resources and does not implicitly load or prepare undeclared scene resources.

Resources intended for dynamic gameplay use must therefore either:

- already be direct scene dependencies; or
- be declared through Runtime Availability.

A Runtime Availability declaration makes a Game Object asset definition available to gameplay. It is not a scene placement and does not provide a scene position. A Game Object definition is independent of its instances; placement belongs to an instance already placed in a scene or to an instance spawned with explicit world coordinates.

See the [GameObjectsAPI](src/main/java/games/pixscape/runtime/api/GameObjectsAPI.java) and [GameObjectAsset](src/main/java/games/pixscape/runtime/gameobject/GameObjectAsset.java) Javadocs for the detailed Game Object and transform contracts.

Platform delivery may itself be asynchronous or progressive. This includes browser resource delivery. That does not change the READY contract: the scene becomes ready only after the required declared resources have been acquired and prepared.

To find placed objects, use `engine.api().gameObjects().findRoots("enemy")` after READY.
The query normalizes the asset name like `prepare` and matches the recorded source ID
of each published root in the current World. It needs no factory and loads no assets.
It also finds spawned roots with matching metadata. Call it before spawning if you
intend to remove only the initial placements.

```java
for (EntityRef root : engine.api().gameObjects().findRoots("enemy")) {
    root.remove();
}
```

This setup query scans the roots and returns a caller-owned snapshot in unspecified order.
An unknown valid asset gives an empty array. Invalid names are rejected. References become
stale on deletion or World replacement. Removal is scheduled through the normal entity API.

READY includes each declared Game Object's validated definition, parent-first hierarchy order,
visual bindings and compiled physics geometry. These models belong to the scene availability
plan, borrow that scene's atlas resources and are released on scene/project replacement,
failed preparation or engine disposal. A type is prepared once regardless of how many instances
gameplay creates. Missing declarations fail without file access or lazy preparation.
`loadProject` remains idempotent for the loaded project. Dispose before loading a different
project; attempting to replace its path while still loaded fails without changing active state.

`GameObjectFactory.requireMemberInfo(name)` returns a read-only HIGH_LEVEL view of a
uniquely named non-root member. The exact name index is shared with spawned instances.
Both the factory and its views expire when their definition or scene is replaced.
`hasAnimation(id)` checks the authored set only. Adding an animation to an instance
does not edit this set or guarantee that a particular clip exists.

`copyPlacement(size, out)` predicts the initial pose at (0, 0) using both authored root
scales multiplied by a positive factor. It rejects singular frames and non-unit resizing
of hierarchies with authored Physics. Dimensions and pivot stay in local pixels.
Spatial lengths remain unscaled, including inherited footprints. Use the resolved
owner pose to locate them. If gameplay explicitly scales the footprint after spawning,
apply the same factor once to its offsets and radius. Successful queries are indexed
and allocation-free with caller-owned output. No instance or file access is needed.

Spawning copies mutable components, properties, animations, shapes and compiled fixtures,
allocates fresh scene identities and publishes only the created entities to the identity index
and prepared hierarchy. The public `gameObjects().spawn(...)` returns only after composed
transforms, all materializable bodies and all authored joints are ready. It reuses targeted
physics materialization without processing the World, synchronizing all ECS subscriptions,
or stepping Box2D. Subsequent notifications preserve those resources and native properties
applied immediately by gameplay. Normal render synchronization remains frame work.
READY does not promise allocation-free spawning.

An unsuccessful spawn rolls back its new native resources, identities and hierarchy membership;
ECS deletion is scheduled without processing unrelated entities. Existing instances are untouched.
Monotonic identity allocators are not rolled back or recycled. A joint whose endpoints or source
joints cannot be materialized makes the entire attempt fail. Members without physics or with
zero materializable fixtures still legitimately return `null` from `physics().body(...)`.

If the asset needs native physics creation while Box2D is locked, synchronous spawn throws
before allocating entities or identities. Assets needing no native physics remain permitted.
`gameObjects().spawnDeferred(name, x, y, success, failure)` is the distinct contact-callback path:
it queues against the current READY scene and runs FIFO at the start of the next normal render,
before World systems and outside the native lock, on that render's calling thread. Success
receives only a complete instance; failures are delivered after rollback. Requests submitted
during callback delivery wait for a later render. No render or simulation is forced by submission.
Scene retirement, World replacement or disposal cancels outstanding requests through failure
on the lifecycle caller's thread, without transferring them to a new scene. A load failure
before retiring the current scene does not cancel its requests. Without rendering or retirement,
requests remain queued. Both callbacks are required; callback exceptions are logged and do not
trigger a second notification or roll back a successful delivery. Engine thread affinity applies.

The expert serialization-fragment spawner remains an ECS publication operation; it is not the
high-level synchronous Game Object availability boundary.

Particle availability uses the existing LibGDX `Pool`-based effect pool. By default it fills
one effect per declared type, including its particle storage. Configure a different reserve
before loading the scene:

```java
engine.prepareParticlePool("Flame", 8); // zero is allowed; applies to subsequent scene loads
SceneLoadHandle loading = engine.beginLoadScene("demo");
// Advance loading until READY, then use the existing APIs normally:
GameObjectInstance enemy = engine.api().gameObjects().spawn("enemy", 100f, 200f);
ParticleRef flame = engine.api().particles().spawn("Flame", 100f, 200f);
```

This setting is an engine-lifetime preference and does not declare a resource or limit concurrent
instances. An exhausted particle reserve grows from its prepared template without rereading the
file. At most `max(16, reserve)` free effects are retained; overflow effects can be collected.
Effect removal returns its private effect to the pool after ECS removal. Restart, completion,
scaling and active particles are reset; entity-level looping, position and lighting controls are
applied for the new owner. Expert clients mutating native emitter configuration must restore
their own changes under the existing LibGDX pool contract.

`ParticleFacade.prepareEffect()` is an explicit supported expert acquisition of the live
`games.pixscape.runtime.particle.ParticleEffect` (the LibGDX-compatible fork). It realizes only
that entity from scene-prepared resources, before its first frame if needed, without loading
files, stepping the World or advancing particles. Call outside World processing on the Runtime
thread. A valid particle entity returns a usable effect immediately, including while hidden or
paused; a stale entity handle returns null. Missing capability/resources fail explicitly.
Repeated calls reuse the current instance through indexed lookup; acquisition costs are local
to the effect. Do not update/draw/free/dispose the borrowed effect, change emitter/sprite
collections, or dispose its textures. Configure native emitter parameters before emission and
assign complete values on each acquisition because native configuration may survive pool reuse.
Position, looping and playback remain facade-controlled. References expire on removal,
automatic completion, replacement, invalidation, scene change or disposal; reacquire afterward.

Particle slots and their geometry are borrowed only while active in the current effect.
`ParticleEmitter.Particle` no longer extends LibGDX `Sprite` or `TextureRegion`. Review and
recompile clients relying on inherited methods or assignability. Explicit classic drawing
requires a classic emitter supplied with real, live textures.

Game Object `despawn()` remains removal, not pool return. Artemis may reuse reset components,
but old handles stay invalid through entity generations and World ownership. Complete Game Object
pooling would need an explicit reset contract for animations, native physics/joints, callbacks,
member references and user state; it is not part of prepared spawning. The expert mutable
fragment/asset spawn path still validates and prepares its caller-provided input per call.

At the ECS deletion boundary, the hierarchy unlinks only the deleted entities from its
parent-first traversal and sibling links. It preserves surviving world transforms without
global hierarchy validation or sorting. This also covers automatic particle completion and
entities created/deleted before their first synchronization. Component-only structural edits
and deletions leaving surviving orphans still take the existing validation/rebuild boundary.
The removal API's descendant/dependent-joint closure and the normal frame passes remain;
this is not a promise that the entire removal operation is allocation-free or world-size independent.

First-party authoring tools such as Pixscape Studio may explicitly invalidate and rebuild prepared state after an authoring change. That behavior is separate from normal gameplay resource loading.

## 12. Choosing an API level

Use the highest-level API that meets the requirement.

Move into `SUPPORTED_EXPERT` when direct ECS, LibGDX, Box2D, rendering, tooling, diagnostics, or other lower-level integration provides a real benefit.

Avoid dependencies on `INTERNAL` types in application code.

Pixscape deliberately keeps powerful expert access available without turning every implementation detail into a permanent compatibility obligation.

## 13. Gameplay lighting and HUD costs

`EntityRef.light()` reuses its facade. Resolve/retain entity references during setup; resolving a
new EntityRef each frame still allocates a handle. Intensity, RGB, attenuation and cone-angle
setters use indexed authored components. Unchanged values do nothing. Intensity and angles are
read by lighting publication without geometry invalidation; RGB uses color dirtiness only.
TransformFacade remains the single movement/azimuth API. Source height is absolute lighting Z,
not Spatial altitude. See LightFacade for units, ranges, stale behavior and type errors.

Radius changes coalesce size/origin geometry updates. Movement, radius, height, shadow quality
and activation can enlarge the set of shadow casters; the existing pre-submission publication
boundary may grow shadow replay buffers. These paths are not promised allocation-free outside
an established capacity. Enabled is an occasional command: Forward admission is a cold authored
light scan, performed before mutation. Per-frame fades should use intensity. Enabled and Visible
remain separate; zero intensity still counts as active. A second Forward light is rejected.

Shadow targets are prepared for authored shadowed lights, including disabled ones, before READY.
Activation and nonzero quality require sufficient already prepared target capacity; they never
resize targets implicitly. Resolution, renderer selection and normal-map preparation stay outside
the hot gameplay API. GPU rendering cost remains dependent on lights, casters, resolution and PCF.

`PixscapeEngine.setAmbientLight` changes the current linear RGB multipliers consumed by both
built-in renderers in O(1), without reload or resource preparation. It preserves HUD and ambient
exemptions. Scene/World initialization restores authored values. Custom submit systems may read
`ambientRed/Green/Blue`. Calls belong on the render thread before World processing/rendering.

`getActiveHud()` returns null without an active screen. Its indexed typed accessors return the
same native objects and reject missing IDs or wrong types; nullable `actor(id)` remains available.
No reflection or recursive lookup is involved. Use native widget APIs for values, visibility,
disabled state, images, focus and events, and native Textra APIs for typing. Keep and remove
listeners explicitly; attach once per activation. Do not dispose borrowed HUD resources.
All references expire when that HUD/Scene is replaced or removed. The complete authored ID index
is built at materialization; changing Actor.name or adding/reparenting native actors does not
change it. Text formatting, glyph layout and Textra parsing can allocate; update on value changes.
Dialogs reuse their actors, but native show/pack/actions may allocate and lay out the tree.

A declared default HUD is required at READY, including on return from synchronous loading.
The engine prepares the environment once. The session borrows it and attaches its materialized
tree to its Stage before publication. No first frame is needed. A Scene without a default starts
without a HUD. File and preparation failures before construction preserve the active World and
HUD. Once construction starts, failure leaves the project loaded without an active Scene.
Default activation failures retain their original exception in RUNTIME. Use the load result
for control flow. getLastHudFailure() is a secondary diagnostic cleared on the next load or
disposal. Retry with a new handle on the same engine. Later removal or replacement invalidates
borrowed actors. A temporarily unusable viewport still prevents coordinate conversions.

Only the Scene default HUD is currently an exported preparation root. There is no supported
arbitrary post-READY screen-loading API. Switching screens needs an explicit availability/export
contract; it must not be simulated by calling the internal standalone loader. Native controls and
dialogs already present in the active screen remain usable without rematerializing it.

Spatial rectangle/pivot setters edit per-entity authored settings for the current static
visual or animation asset/clip. They may create the component, collection and current entry
on first edit. These are local data allocations, not texture, animation-definition or atlas
preparation. READY and Runtime Availability requirements for those resources are unchanged.
Rectangles use logical image pixels from bottom-left and normalize by positive finite image
Dimensions. Pivots use projected-pixel offsets from the resolved footprint owner origin, independently
of image TRS; they do not require Dimensions to store settings. A pivot edit without any settings creates
a normalized full-image rectangle. Dormant settings require no own/inherited footprint.
Live getters throw for missing effective settings. Rectangle getters also require Dimensions.
A real change to an inherited pose copies its rectangle and pivot first. An equal-value
edit leaves the variant absent. The optional referenceAssetId and referenceClip point
to an exact pair in the same visual. Zero or omitted ID means bind the initial pair at
load or creation. Renames follow the source clip. Deleting the reference disables it
(ID -1, absent clip), as does an unidentified initial pose. Exact variants still work.
The key survives saves during playback, copies and export. Static settings never serve
as an animated reference.
Stale getters return zero and setters are inert. Static entries are per entity; animated
entries are keyed by asset ID and clip, not frame. Clip changes never create missing settings.
Geometry updates at normal publication and changed influence may grow shadow replay capacity.


## Render order and VFX migration

Recompile Runtime, Studio and expert clients together, including the TeaVM Web target.
Discard cached orders and rebuild from authored fields. `addRaw`, the old
`capture` method, handle-based packers and material IDs are gone. Recheck
inlined constants including `TEX_BITS`, `LOCAL_MAX` and the handle limit
(now on `TextureRegistry`). There is no conversion from old integers.

Sources and extracted quads retain a 49-bit local order and a separate layer.
Composition stores one nonnegative 58-bit key. Compare composition keys directly.
Read ranks with `rankOfLocal` or `rankOfComposition` at the corresponding site.

```java
long local = SortKey64.packLocalForBlend(shader, blend, layer, z, rank);
composition.captureLocal(domain, slot, layer, local);
```

Effective layer (0 through 511), signed Z and pass precede all other fields.
Pass 1 compares rank, shader and blend. Passes 0 and 2 compare shader, blend
and rank. Complete ties retain arrival order across domains. Atlas placement
and handle recycling cannot affect order or extend resource lifetime.
Pass 3 is reserved and representable only for low-level layout tests.
Rank is 0 through 1,048,575. Tiled canonical order still splits at 14 bits.
Only an unassigned ECS layer in a flat list defaults to layer zero.
One global sort precedes group expansion and Spatial constraints. Children
retain their drawing metadata. Never resort the extracted queue.

For each direct `VfxRenderState.addParticleQuad` supply the final argument
`VfxAdmission.Priority.AUTOMATIC` or `EXPLICIT`. Both overloads take an int rank
instead of a long key. Use a placeholder rank of zero for automatic draws. The engine
counts proposals across producers including rejections. Never mask a slot
number to derive a rank. Explicit ranks remain exact even at zero or when
equal to the physical slot. Controlled emitters alone use `PARTICLE` immediately
after a successful visibility check. Mutable direct slots are checked at list
build. Update local order fields consistently when editing a slot. Keep slot
IDs only within the producer frame and reacquire array references after growth.

The default initial world VFX reserve is 16,384 quads. With no prepared effects
the extra color storage and queue snapshots remain lazy by default.
`PixscapeEngine.setVfxReserve(int initialQuads)` is a chainable, per-engine setting
for subsequent scene loads. It accepts 1 through 2^27 inclusive, without rounding.
Allow enough heap for the requested arrays. Invalid values throw
`IllegalArgumentException` and leave the previous setting intact. The setting persists
until replaced. Both `loadScene` and `beginLoadScene` capture it at entry. Later changes
leave that load and the current world untouched, including the project-only world.

Count quads stored simultaneously by world producers, including direct slots rejected
later. An explicit call prepares the source columns, admission positions and independent
UV and color snapshots before READY even for a scene without declared effects. Up to
that capacity the first uniform draw and a later gradient need no new VFX arrays.
Exceeding it can allocate larger arrays and copy live commands. Growth retains their
indices. Reacquire borrowed arrays after growth. This guarantee covers VFX storage
only. The general frame queue, screen drawing pass, effect pools and GPU budgets have
independent capacities. The setting does not change order, priorities or rejection rules.

A configured
budget counts only eligible commands, in proposal order. An admitted automatic
rank outside the encoding fails before frame extraction. Discard the failed
workspace and start a fresh frame. Never submit an incomplete composition.
The debugger counters distinguish proposed, rejected, over-budget and admitted
commands. Order capture and comparison are O(1), admission and stable radix
sorting are linear with reusable primitive buffers.

## Scene drawing

`SpatialActorDef`, `RenderAPI.actor(SpatialActorDef, ActorProducer)`, `RenderAPI.ActorProducer` and `RenderAPI.Actor` are HIGH_LEVEL. Third-party RenderAPI implementations must add actor, preserve the recording and disposal rules, and recompile. Register after READY on the rendering thread. The scene copies layer, Z, foot, altitude and local representation. Supply an absolute pose between renders in world pixels before parallax and a counterclockwise angle in radians. Transform all corners for a rotated quad. After disposal only the self-removing producer may finish using its pose during that invocation. Dispose is idempotent. A new World requires new registrations.

Free world draws precede entity callbacks (BEFORE, REPLACE, AFTER) during capture. Scene actors follow in registration order. Each proposal consumes a rank. Admission can keep part of a group. Spatial places each nonempty group once using its explicit bounds, independently of textures. Faces constrain buckets, descending foot Y orders actors within each bucket, then global order resolves equal Y. At equal layer, Z and ordered pass, the scene actor prefix precedes nonzero material suffixes. Equal prefixes preserve registration order. ALPHA, PREMULT_ALPHA and MULTIPLY_ALPHA are ordered. Other passes are rejected. Only the VFX treatment applies. No entity, physics, picking, caster or custom receiver is created.

`RenderAPI.represent(EntityRef, Placement, WorldProducer)` and `RenderAPI.Placement` are HIGH_LEVEL. Update third-party RenderAPI implementations and recompile them. A target must be a live sprite or animation in this World. Structural nodes without images, tiled structures and lights are unsupported. Supply world coordinates before parallax, for example using `target.transform().localToWorld(...)`. The callback does not inherit tint, local transform or blend. Choose the same blend pass family as the target. An incompatible draw fails before publication.

Free world producers precede attached BEFORE, REPLACE and AFTER producers for admission. Each category preserves registration order. A budget can truncate a group. Drawing instead follows the native leaf's resolved order. Each quad is culled independently. Game visibility, hierarchy and layer visibility still apply. One active REPLACE is allowed per target. Even an empty or entirely rejected replacement hides the native image once invoked. Disposing before invocation cancels it. Self-disposal takes effect next frame. Children, animation, occlusion and native shadow casters continue unchanged. Drawings receive ordinary WorldBatch lighting and do not provide shadow geometry. Deleting the entity ends its binding even if its integer ID is recycled.

`PixscapeAPI.layers()` and `LayersAPI` are HIGH_LEVEL. Update third-party PixscapeAPI implementations and recompile. Acquire on the scene thread from READY and reacquire on replacement. Exact names resolve scene layers independently of content. Use `layers.convertPoint(actor, layers.requireIndex("air"), point)` for layer parallax in world units. Hidden layers retain their geometry. Queries see current properties and the World-bound camera, including before the first render. Change them before frame preparation to keep drawing in sync. Projection into HUD coordinates still requires a drawing callback.

`PixscapeAPI.render()`, `RenderAPI`, its producer interfaces, `CommonBatch`, `WorldBatch` and `ScreenBatch` are HIGH_LEVEL. Adding the render accessor requires updating third-party PixscapeAPI implementations. The registration is a scene-scoped Disposable. Install after READY on the rendering thread, dispose when done and register again for a replacement scene. Do not retain, publish or use batch views outside their invocation. Reacquire stale AssetRegionRef values before drawing. Use `CommonBatch.draw(AssetRegionRef, Quad)` for custom scene quads.

Removing `AssetRegionRef.region()` and `CommonBatch.draw(Texture, Quad)` breaks source and binary compatibility for callers, including inherited calls on world and screen batches. Migrate and recompile. All `AssetsAPI.region` overloads remain supported. For a separate LibGDX batch, obtain a caller-owned pixmap through `AssetsAPI.createPixmap(ref)`. Create and dispose your own texture and dispose the pixmap.

Native emitters, including templates, ECS loans and application copies, reject sprite access, classic image replacement and LibGDX Batch drawing with `IllegalStateException`. Native particles reject `getTexture()` and classic drawing. The check precedes simulation, batch changes and image loading, even with no active particles. Explicit classic effects retain their standalone behavior.

Use the default Z of zero or a signed 16-bit Z on an existing layer. Registration order precedes material ordering. World callbacks run once per render for enabled layers. Both screen phases run with a valid output even without a HUD. Use update for gameplay. A callback error aborts its recording and propagates. Previous passes remain visible. The view and recording implementations, queue adapters, lifecycle methods and GL state helpers are INTERNAL.

### Explicit scene pixels

AssetsAPI.createPixmap(AssetRegionRef) is a supported gameplay API. Third-party
implementations of AssetsAPI must implement this additional abstract method.
Call on the Runtime thread between frames after READY, outside scene loading.
The input is borrowed from the current publication. Each successful call yields
a new mutable RGBA8888 Pixmap owned by the caller, independent of scene and
engine retirement within the backend lifetime. Dispose each result in a finally
block. This synchronous operation can decode a whole page. Keep published sources
unchanged and accessible. Browser canvas color conversion applies. Pages without
CPU provenance report UnsupportedOperationException. Missing or invalid expected
data reports IllegalStateException with context and cause.

## Application-owned particle simulation

`ParticlesAPI.copyPrepared` and `releaseCopy`, `ageMillis`, `copyQuad` and
`CommonBatch.draw(ParticleEmitter.Particle)` are supported game APIs. They
use the Runtime particle fork. The template, publication, slot storage,
pool, render handles and registration machinery are not game APIs.

Call copyPrepared by the same scene-relative name as spawn, after READY
and outside World processing, drawing and scene loading. No file is loaded.
The returned ParticleEffect has its own simulation, initially stopped and
empty. Configure its existing emitters, setPosition, start and call update
on the Runtime thread, outside drawing. The application controls time.
Repeated rendering never advances this copy. The fork uses shared random
state, so changing the order of simulation calls may affect random results.

During each producer callback, read current active slots. A slot object may
be reused after death. Select PREMULT_ALPHA for a premultiplied emitter,
otherwise ADDITIVE_ALPHA for an additive emitter, otherwise ALPHA. Set
ambient participation separately. Particle coordinates are already in the
chosen batch's space. Do not edit the borrowed slot arrays, replace emitters,
change image lists, load sprites or use the classic Batch path on scene copies.

Outside processing, copyQuad writes final corners and local UVs to your Quad
and returns a current scene view. Exact-only images without an asset ID
support direct drawing only. Captured geometry survives release. Reacquire
the view after atlas publication and reconsider geometry if the content,
trim or frame order changed.

Dispose drawing registrations first, then call releaseCopy on the same
engine outside processing. A repeated return is harmless even after scene
retirement. Never call dispose or free on a copy or keep using its aliases.
Scene retirement revokes forgotten copies. Effects obtained via prepareEffect
remain Runtime-owned and must not be passed to releaseCopy.

Third-party ParticlesAPI and CommonBatch implementations (including WorldBatch
and ScreenBatch implementations) must implement the additional abstract
methods and recompile. Old implementations cannot service calls to them.

## Native lighting resources

Use one active engine per application. Scene atlases and normal associations are immutable during gameplay. Lighting toggles use resources validated at scene load. Internal normal entries are excluded from `AssetsAPI`. A color reference and its optional normal can have different UVs and layers. Repack scenes with normal maps in Studio, export the project again and recompile consumers with the matching Runtime. Separate normal changes belong to Studio previews only.

## Native world pages

Use `AssetsAPI.region` and the scene drawing API. Use `createPixmap` for a caller-owned CPU copy. Explicit classic atlases, standalone textures and the HUD retain their own ownership. A shared AssetManager leases descriptor metadata separately from any preloaded classic atlas. Keep exported pages accessible throughout the scene.

Expert callers must reacquire derived data after scene changes. Native scenes have no classic atlas or region. `getAtlas` returns null and classic region access throws. Use indexed frame metadata. The scene availability plan, loader and incremental upload steps are internal. Recompile consumers. World arrays are unmanaged. Rebuild and rebind at a safe boundary or reload the scene.
