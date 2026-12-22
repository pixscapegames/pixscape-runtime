# Changelog

## Unreleased

* Find published scene roots by source asset with `api.gameObjects().findRoots("enemy")`.

* Require a declared default HUD at READY. Failed activation now fails both progressive and
  synchronous loading. Scenes without a default HUD remain valid. After a late failure,
  start a new load on the same engine.

* Add a standalone [EventBus](RUNTIME_API_SUPPORT_POLICY.md#deferred-gameplay-events) for deferred entity positions and points.

* Run Artemis discovery for named gdx-teavm JavaScript and WasmGC targets,
  including release builds without a prior development build. Re-extract
  the Gradle convention from the updated Web JAR.

* **Breaking JVM change.** Both Runtime modules now require Java 21.
  Rebuild applications and update bundled runtimes. See the [Java migration notes](pixscape-runtime-teavm/INTEGRATION.md#migrating-the-java-baseline).

* **Breaking for GWT consumers.** Remove the GWT module descriptor and
  super-source files. Follow the [TeaVM migration guide](pixscape-runtime-teavm/INTEGRATION.md#migration-from-gwt).
  The Web module still needs the non-transitive `gdx-box2d-gwt` Java binary.
  The common and Web modules retain their sources and Javadoc artifacts.

* Publish the common Runtime and optional TeaVM module together with
  `publishToMavenLocal`. Both provide Java 21 binaries, sources and Javadoc.
  Use [centralBundleZip](RELEASE.md) to prepare a signed, non-SNAPSHOT
  distribution locally. The task performs no upload.

* Provide TeaVM reflection and class retention for standard scene data,
  prefab records, tileset properties, effects and HUD progress bars in the
  Web module. Games using those formats can remove duplicate policies,
  service registrations and prefab class lists.

* Add an optional TeaVM integration for WebGL2 JavaScript and WasmGC builds.
  The bundled Gradle convention discovers Artemis components, injection
  fields and nested JSON models in game projects and dependency JARs.
  Include a targeted WasmGC workaround for annotated fields on TeaVM 0.17.1.
  See [the integration notes](pixscape-runtime-teavm/INTEGRATION.md).
* Protect the original multipass world draw from inherited blend equations,
  depth testing and face culling. Restore those states and the depth write mask
  when the pass finishes or aborts.

* Schedule movement, rotation, scale, alpha and delays through `PixscapeAPI.actions()`.
  Definitions are reusable. Each execution captures its own start on the next positive
  update. Compose actions with `sequence`, `parallel`, `repeat`, `forever` and `run`.
  A single token controls the composition. Starting a conflicting action replaces
  the entire composition on that entity.

* Inspect a prepared Game Object before spawning with `GameObjectFactory.requireMemberInfo(name)`.
  Check authored animations and copy the initial placement and Spatial ownership into reusable storage.

* Read immutable clip bounds, frame counts, duration at authored FPS and horizontal flip with
  `AnimationDefinition.clipInfo(name)` and `defaultClipInfo()`. Third-party implementations
  of `AnimationDefinition` must implement `clipInfo(String)` when recompiling.

* Configure world VFX storage for future scene loads with `PixscapeEngine.setVfxReserve(int)`.
  An explicit reserve prepares UV and color snapshots before READY even in scenes without
  declared effects. The default remains 16,384 quads. Storage grows on demand.

* Animated Spatial visuals inherit their own initial occlusion rectangle and shadow pivot when a clip has no override. A first change creates an independent variant. Game Object members can play newly associated animations immediately.

* Animated sprites load in WebGL2 scenes again. Signed logical sizes preserve the pivot and drawing orientation. Zero FPS freezes time while still displaying new selections, including reverse clips and atlas replacements.

* Use `AnimationFacade.addAnimation(int)` or `addAnimation(String)` to associate an exported animation with one live sprite without interrupting playback. The asset must already be available in the entity's atlas. Select it separately with `play` or `setAnimation`. Third-party facades inherit defaults that throw `UnsupportedOperationException`.

* Sprite animations keep a stable logical rectangle across clips and assets. The optional entity `reference` stores native `width`, `height` and support `x`, `y` in reference pixels. Absent references initialize once from the active creation clip. Optional paired clip `anchorX` and `anchorY` use untrimmed bottom-left pixels before flipping. Omit both for per-frame centering. Zero is explicit. Logical resizing changes the pixel ratio for every clip. The visual quad and culling bounds include trim, signed transforms and overflow, while Spatial zones retain their logical reference. Animation now publishes before world geometry.

* Use `engine.api().layers()` from scene READY to resolve names, query visibility and Spatial admission, convert world points between layers and find the camera center. Reacquire after scene replacement. Implementors of `PixscapeAPI` must add `layers()` and recompile.

* Animate classic images and animations with `SpriteFacade.altitude()` and `setAltitude(float)`. The visual, light receiver and shadow caster rise together in world pixels while the transform stays fixed.

* Read `sceneAtlasMinFilter`, `sceneAtlasMagFilter`, `hudAtlasMinFilter` and `hudAtlasMagFilter` independently. Each defaults to `Linear` and accepts `Nearest`. Scene publication, reconstruction and context restoration reapply project sampling, including on retained color pages. A game can still override scene sampling temporarily with `PixscapeEngine.applyFilter(min, mag)`.

* Stream native world pages directly into one texture array. Use equal page sizes and allow one layer for white. Keep exports accessible for pixel copies and reconstruction. Explicit classic atlases remain independent.
* Remove the 4,095 handle ceiling. Scene handles are monotonic and expire on retirement. Recompile expert integrations and use frame metadata for native scenes.

* Forward and multipass lighting sample normal maps from the world array. Repack and re-export scenes with normal maps in the matching Studio. Recompile consumers. Lighting activation uses the scene publication prepared before READY.
* Tiled chunks store one-based positions in 16 bits up to 65,535 cells and use 32 bits for larger chunks.

* Breaking change. Removed `AssetRegionRef.region()` and `CommonBatch.draw(Texture, Quad)`, including the inherited world and screen overloads. Migrate and recompile callers. Use `AssetsAPI.region(...)` and draw the reference directly. For a separate LibGDX batch, call `AssetsAPI.createPixmap(ref)` and own both the pixmap and the texture you create from it.
* Native scene particles reject classic texture, sprite and Batch operations before changing state. Draw application particles with `CommonBatch.draw(particle)` or capture them with `ParticlesAPI.copyQuad`. Standalone classic effects keep their existing behavior.

* Copy prepared particle effects for application-controlled simulation, draw active particles and capture reusable quads. Custom ParticlesAPI and CommonBatch implementations must implement the new methods and recompile.

* Extract an independent, caller-owned RGBA8888 image from a scene frame with `AssetsAPI.createPixmap(region)`. Custom `AssetsAPI` implementations must implement this new method.

* Draw a scene-owned Spatial actor with RenderAPI.actor(SpatialActorDef, ActorProducer) without creating a sprite or entity. Custom RenderAPI implementations must implement actor and recompile.

* Attach WorldBatch drawings to a live sprite with RenderAPI.represent(). Draw before, after or instead of its native image at the same resolved position. Custom RenderAPI implementations must supply the new method.

* Keep `RenderAPI.worldToScreen()` on the current World's camera until the next World build, including during progressive loading.
* Release screen drawing buffers after the last screen producer is removed and its phase completes, even when world producers remain registered.

* Register custom world and screen drawing with PixscapeAPI.render(). Recompile custom PixscapeAPI implementations and supply the new scene-bound RenderAPI. Draw images, reusable quads and vertex ranges before or after HUD rendering or in the sorted world pass.

* Breaking change. Recompile expert render clients. Use `captureLocal` with a handle-free local order and supply an integer rank to `addParticleQuad`. Raw composition keys were removed. Stable 58-bit composition preserves submission order across equal keys and atlas repacks. The 16,384 VFX slots are an initial reserve. Explicit budgets still apply after visibility checks.
* Expert API break. Recompile callers, migrate local key construction and declare VFX priority at insertion. See [the rendering migration](RUNTIME_API_SUPPORT_POLICY.md#render-order-and-vfx-migration).

* Extract contiguous VFX runs column by column while preserving frame snapshots and draw order.

* Added `games.pixscape.runtime.api.Quad` for reusable CPU geometry with local UVs, per-corner colors, pivot transforms and twenty-float import and export.

* Sprite animations and native particles use indexed atlas frames. Compatible repacks keep the active frame and live particles. Explicit LibGDX sprite access remains available.

* Legacy lighting and standard ambient contributions now sample the scene color array. Normal maps keep their own texture slots.
* Forward and Legacy now sample the scene color array for both shadow depths. Shadow replay no longer splits on native color page changes.

* Added indexed per-frame atlas metadata and zero-based `AssetsAPI.region(assetId, frameIndex)`. Region references share immutable values and report publication validity.

## [0.2.5-SNAPSHOT]

### Custom properties
* Added `TiledAPI.tilesetProperties(int)` for O(1), allocation-free access to global tileset properties using existing tileset asset IDs. Missing tilesets return null; present empty tilesets return an empty set. Published snapshots, including nested CLASS/LIST/ENUM values, are read-only and remain valid after replacement.
* Tileset profiles format 3 carries global properties separately from tile definitions. The loader and public schemas reject previous profile versions without migration; re-export with the matching Studio. File properties converted to STRING by Studio retain their exact declared text.

* Enum definition copies use GWT-compatible array copying so the HTML player can compile the current property model.
* Added ordered heterogeneous LIST values, nested CLASS/LIST copies and recursive OBJECT remapping. Empty lists remain explicit overrides; validation rejects null items, invalid values and cycles without an arbitrary nesting/length limit.
* Added portable Tiled enum definitions with string/integer storage and flag selection, plus read-only `ListProperty`/`EnumProperty` API views. FLOAT custom properties now retain double precision; `getFloat` explicitly narrows and `getDouble` preserves stored precision.
* Scene schema 8, Game Object schema 7 and tileset profiles 3 encode these contracts. Updated generated schemas and export validation; previous versions are rejected without migration.

### Spatial participation
* Shadow pivots now use projected-pixel offsets from the resolved footprint owner's origin, independently of the footprint center. Existing offsets load unchanged, so old shadow pivots may shift; no schema bump or migration is applied.
* Game Object asset validation now enforces the same own-representation requirement as ECS hierarchy validation for visuals with an own or inherited footprint, including inheritance through nonvisual nodes. Animation lookup requires the current asset/clip rectangle only. Invalid definitions are rejected before preparation/spawn without repair or a scene-layer requirement.
* Every spatial visual requires its own authored occlusion rectangle and shadow pivot, while its footprint may be inherited through nonvisual composition nodes. Explicit activation and reparent operations prepare missing representation records (including animation clips) before publication and preserve existing settings. Loading, rendering and geometry getters no longer synthesize an implicit full-image rectangle or pivot when records are missing; no migration or load-time repair is introduced.
* Restored `LayerComponent.spatialEnabled`: at most one scene layer admits spatial actors. The renderer checks each drawable's effective layer while retaining footprint ownership/inheritance and Physics independence.
* Scene loading and explicit Tiled Spatial activation reject Depth layers belonging to different maps. Several Depth layers of the same map remain supported across the actor/map scene-layer boundary; the existing actor ordering, projection and occlusion priorities are unchanged. Nonparticipating ORTHO/ISO maps remain ordinary decor.
* The current component schema includes the restored layer flag (default false), without migration or automatic scene/map selection.

### Breaking changes
* Scenes now require schema 8 and Game Object definitions/fragments schema 7. Occlusion zones are stored in normalized image-local coordinates. Older formats are rejected; no historical reader, conversion or migration is provided.
* Removed the global `SpatialAPI`/`PixscapeAPI.spatial()` entry point. Footprint ownership follows an entity's own or nearest ancestor's footprint independently of Physics; spatial participation requires the designated scene layer. Per-entity spatial access remains available.
* Renamed tile-layer APIs: `TiledMapRef` becomes `TiledLayerRef`, `map()` becomes `layer()`, `TiledMapFacade` becomes `TiledLayerFacade`, and `TiledMapLayerData` becomes `TiledLayerData`.

### Added
* Added `AnimationFacade.hasAnimation(int, String)` and `hasAnimation(String, String)` to check entity capability, animation ownership, exact clip resolution and entity-atlas availability without mutation. A null clip selects the authored default, matching the corresponding `play` overloads.
* Added one-shot `PixscapeEngine.applyFilter(min, mag)` for current scene color atlas pages and an existing texture array after scene readiness, on the Runtime/GL thread. Both filters accept only `Nearest` or `Linear`; mipmap filters are unsupported. Publication/rebuild restores Linear; independent normal-map, font and HUD resources are unaffected.
* Added `PixscapeEngine.hasScene(String)` to check exact scene declarations after project loading, without accessing files, loading a scene or changing the active scene.
* SpriteFacade exposes per-instance `flipX()`, `flipY()` and idempotent `setFlip(x, y)` for sprites and animations. Runtime-only state survives asset/clip/frame and atlas binding changes, composes with signed scale, and mirrors UV content without changing transforms, children or physics. Spatial rectangles/shadows follow effective UVs; actor normal sampling and tangent directions now follow the same orientation in both lighting paths. Flip state is excluded from serialization.
* EntityRef exposes the published composition parent, direct children and descendants, including prepared spawns. Navigation offers independent snapshots and reusable caller-owned arrays; spawn-time GameObjectInstance inventories retain their existing semantics.
* TransformFacade exposes authored origin coordinates and local/world vector conversions using the same published frame and singular-inverse policy as points, without applying translation or origin offsets.
* Game Object direct, factory and deferred spawns accept an explicit exported scene-layer index. Destination admission is checked before allocation, including footprints on descendants; deferred requests retain the destination entity incarnation and reject removal/replacement.
* Tiled map/layer roles now enforce structural ownership, translation-only map/tile transforms and exclusion from actor footprints and Game Object assets. Object layers retain ordinary object composition; tile-layer managed collisions and volumes remain supported. Invalid scene state is diagnosed without migration or repair.
* Added independent footprint radius/offset APIs and authored image-local occlusion zones; shadow pivot offsets use the resolved footprint owner origin independently of the footprint center.
* Added `gameObjects().reparent(child, parent)` to change or remove a parent while preserving resolved world poses and native Body/joint connections. Compatible visual parents gain Game Object capability; invalid operations are rejected before mutation.
* Added a session-only composition visibility filter for editor integration, without changing authored visibility or physics.
* Added prepared Game Object factories and explicit rigid placement of physics-backed compositions.
* Added read-only tile custom properties and `findAllByTiledLayerName(...)` for Tiled-layer contents.
* Added allocation-free `PhysicsAPI.pxToM(float)` and `mToPx(float)` conversions using the current effective pixels-per-meter scale for native Box2D coordinates.
* Added `gameObjects().spawnDeferred(...)` for contact callbacks and other explicitly deferred spawns. Success receives a complete instance at the start of a subsequent render; failures and scene-retirement cancellations have a separate callback.

### Changed
* Scale validation reuses a single descendant-Physics query per call and skips it when a Game Object's own Body already determines the result. Existing scale restrictions and topology publication checks are unchanged.
* Game Object spawns without an explicit destination still use layer index 0, but now reject missing, ambiguous or Spatial-incompatible destinations instead of spawning into an invalid layer. No replacement layer is selected automatically.
* Game Object roots can render their own visuals. Physics-backed entities support visual scaling without resizing their collision shapes.
* Multiple representations can share an invisible ancestor's footprint; a descendant's own footprint takes precedence. Bodies do not interrupt spatial ownership, and each representation retains independent sorting and shadow geometry.
* Occlusion zones follow visual rotation, signed scale, flips and deformation through clipping against the visual's actual triangles. Missing settings use the full image; custom settings remain dormant when no footprint is resolved. Configured dimensions must be finite and strictly positive, even when the resulting clipped geometry is empty.
* Any authored Body selects scene physics parallax for its entire composition, including visual siblings and lights. Removing the last Body restores layer parallax.
* Compatible spatial contexts share anchor searches; isolated and incompatible contexts retain individual searches.
* Game Object composition retains unchanged sibling order and sorts only affected parent groups, while continuing to resolve frame-dependent visibility and bounds.
* Tiled animation visits the map's indexed animated chunks instead of searching every chunk; animation mutations and grid replacement maintain membership.
* Spatial sorting and shadows read the same autonomous owner pose; the physics-to-spatial projection pass is removed. Tiled synchronization retains off-screen references and direct mutation detection.
* Asset lookups by logical name now use the atlas publication index, including misses, while preserving case-insensitive aliases and first-group resolution of homonyms.
* Particle synchronization skips layer visibility scans when there are no emitters, while still clearing frame output and releasing removed effects.
* `gameObjects().spawn(...)` now returns with composed transforms, materializable bodies and all authored joints ready, without advancing simulation or processing the World. Native creation while Box2D is locked is rejected before mutation; assets without native physics remain permitted.
* Physics body synchronization now processes ECS membership changes and explicitly dirty bodies instead of scanning every authored and native body on every frame. Native body removal uses an ownership index instead of searching the Box2D world. Full reconciliation remains at initialization and physics reactivation.

### Fixed
* Detaching a Game Object member now permits immediate eligible leaf scaling while retaining physical composition scale checks. Reparenting rejects pending spawn publication before mutation instead of rebuilding from incomplete Artemis subscriptions.
* Game Object hierarchy frames and local/world conversions now use accurate trigonometry, removing distance-dependent reparent/detach drift from lookup-table angle composition. Shared hierarchy pose capture and prepared local-pose application retain authored/native pose authority without stepping or copying native Physics resources.
* Derived polygon/polyline bounds now include authored local minima, preserving negative and offset vertices during Studio editing without normalizing contours or changing stored geometry.
* Game Object definitions and runtime instances now retain authored polygon and open-polyline vertices, with independent arrays for each instance and no contour normalization or physics conversion.
* Physics bootstrap stabilization no longer rewrites authored distance-joint lengths while restoring design poses, keeping ECS configuration and the native joint consistent at scene readiness.
* Repeated deletion and restoration of the same Game Object identities on recycled ECS IDs now rebuilds published child order, keeping descendants visible after undo/redo.
* Spatial rectangle API setters reject zero, negative, non-finite and normalization-underflow dimensions before changing or creating settings. Valid zones outside the image may still produce empty derived geometry.
* Stabilized the Game Object placement allocation test by completing JVM warm-up before strict measurements.
* Contradictory spatial actor constraints now prioritize occlusion, preserving compatible placements, tile order and corner geometry.
* Removing physics bodies now cleans up their joints consistently.
* Failed Game Object materialization now releases the attempt's bodies, fixtures and joints without affecting existing instances. Delayed ECS notifications preserve newly spawned native resources and velocities set immediately after spawning.
* Removing and restoring physics before runtime-component subscription observation no longer leaves duplicate native bodies or orphan collisions after entity deletion. Body replacement retains indexed ownership across pooled-component resets and failed candidate creation.


## [0.2.4]

### Added
* Wall volumes on orthographic Tiled maps can now cast hard or PCF-filtered shadows with point and cone lights.

### Fixed
* Fixed actor draw order along walls on orthographic maps. Actors keep the correct depth when crossing tile boundaries along a continuous roof.
* Each world now exposes its own scene metadata, so systems and editor commands use the lighting settings of the scene they operate on.


## [0.2.3]

### Breaking changes
* Custom render submitters that read `FrameRenderQueue.v1` or `v2` directly must be updated and recompiled. For each queue entry, read the position with `drawX(entry, corner)` and `drawY(entry, corner)`, and the UVs with `drawU(entry, corner)` and `drawV(entry, corner)`. Submit corners 0–3 in bottom-left, top-left, top-right, bottom-right order. A split wall tile can produce two entries with an actor drawn between them. Use `atlasTopV` and `atlasBottomV` only for the full source region.

### Added
* Added Lit and Unlit `surface-v1` materials that work across renderers. They support per-entity parameters, atlas-safe sprite sampling and an optional cutout mask shared by the sprite and its shadow. Examples include Lit Pulse, Unlit Pulse and Lit Dissolve.
* Added `PixscapeEngine.setLightingEnabled(boolean)` to switch scene lighting at runtime. Unlit scenes draw directly to the caller’s target and defer lighting resources until needed. Existing scenes without a lighting flag keep their lighting.
* Added `findAllByLayerName(name)` to find the direct members of all layers with a given name.
* Added `transform().xy()` to read an entity’s position as a vector. Use `xy(out)` to reuse a vector. Positions of Game Object children are relative to their parent.
* Added `setParticleReserve(effect, count)` to prepare a chosen number of particle effects before a scene is ready.

### Changed
* Declare spawnable Game Objects in the scene’s Runtime Availability. The Runtime now validates and prepares each definition before the scene is ready. Spawning reuses that definition, and removing an instance no longer requires rebuilding the entire hierarchy.
* The supplied `glow_pulse` material is Unlit. `wave_uv` and `outline_soft` are Lit. All three retain their shader names, parameter names and original shadow silhouettes.
* Lit scenes without active local lights use the Legacy ambient pass and retain their renderer preference for when a light becomes active.
* Dispose the current project before calling `loadProject` with a different root. Loading the same project again remains safe.

### Fixed
* Fixed actor draw order at lateral isometric wall corners. An actor crossing the opening can now appear behind one wall face and in front of the other.
* Fixed HTML/GWT loading of Game Object assets containing lists of entities, shapes or joints.
* Fixed per-entity material parameter uploads on GLES3 devices such as the Samsung A33.
* Fixed world framebuffers failing to restore after Android GL context loss.


## [0.2.2]

### Breaking changes
* World rendering now requires renderable, blendable RGBA16F support (GL3/GLES3/WebGL2).
* Custom texture-array shaders must use per-entity material parameters instead of per-entity float uniforms.
* HUD documents now require schema 2; legacy HUD assets using schema 1 or fixed reference dimensions must be recreated.

### Added
* Added actor shadows with per-animation foot calibration and thickness.
* Added an ambient-light exemption for particle instances.
* Added continuous cone-light inclination.
* Added tile normal mapping.
* Added per-entity material parameters for custom shaders.
* Added Scene2D HUD screens with widget access, tables and reusable dialogs.

### Changed
* HUD screens now adapt to the available viewport; root Tables can fill it and cells can define maximum dimensions.
* Spatial actor influence and map-plane projection now follow the authored spatial height and altitude.

### Fixed
* Fixed lighting alignment on deformed images.
* Fixed vertical wall joins that could force linked image anchors into the physical wall envelope.
* Fixed Spatial projection and ordering for map-plane altitude and local wall junctions.


## [0.2.1]

### Fixed
* Fixed HTML/GWT scene loading for Tiled maps using TiledProjection.


## [0.2.0]

### Breaking changes
* Removed the legacy Layer type system. `LayerComponent` now represents a universal Layer with only its composition index and optional Spatial Actor capability.
* Removed dedicated Light, Physics and Tiled Layer semantics. Lights, physical entities and Tiled Maps now belong to ordinary Layers.
* Replaced Tiled layer identity with Tiled Map identity. `TiledLayerRef` is now `TiledMapRef`, and layer-index based Tiled API lookup has been removed in favor of explicit Map entity IDs and stable IDs.
* Tiled Map configuration is no longer stored as scene-global metadata. Projection, tile size, map dimensions, chunk size and origin are now owned by each Tiled Map.
* Schema 3 scenes using the obsolete `LayerComponent.type` representation are rejected and must be re-exported with a compatible Studio version.

### Added
* Added first-class Tiled Map entities with their own identity, Layer placement, z-index and Map configuration.
* Added support for multiple independently configured Tiled Maps in the same Scene and in the same Layer.
* Added Map-level render composition so a Tiled Map participates in global Layer/z ordering as one atomic composition block.
* Added strict Runtime validation for Tiled Map ownership, Layer references and obsolete Layer representations.

### Changed
* Spatial Actor participation is now an ordinary Layer property instead of a dedicated Layer type.
* Tiled Map Spatial Depth is now fully independent from ordinary Layer Spatial Actor participation.
* Tiled Maps can coexist with sprites, animations, lights and other ordinary entities inside the same Layer.
* Tiled rendering now preserves each Map's internal canonical tile ordering while positioning the complete Map through its Layer and z-index in global composition.
* Layer visibility and parallax now apply uniformly to ordinary content, including Tiled Maps and lights where applicable.
* Physics is now exclusively scene configuration plus entity components; Runtime no longer relies on dedicated Physics Layers.
* Tiled Map collision enable/disable now controls native Box2D activation without removing authored physics bodies, shapes, settings or identities.
* Simplified `SceneMetaRuntime` by removing obsolete Tiled scene metadata and unused Runtime state.

### Improved
* Simplified Layer-state construction and rendering by removing special-case Layer categories.
* Reduced coupling between Tiled, Spatial, Physics and Layer systems through explicit Map ownership.
* Improved support for mixed-content Layers and multiple Maps without changing the internal ordering rules of individual Tiled Maps.

### Fixed
* Fixed Tiled Map Spatial Depth changes incorrectly affecting ordinary Layer Spatial Actor state.
* Fixed Runtime Tiled collision toggling so disabling collisions preserves authored collision data and enabling them recreates native Box2D state when allowed.
* Prevented ambiguous Tiled Map lookup through Layer indices when multiple Maps share the same Layer.

### Tests
* Added regression coverage for universal Layers and removal of legacy Layer types.
* Added ownership and persistence coverage for independently configured Tiled Maps.
* Added render-composition coverage for mixed ordinary entities and Map blocks across Layer/z ordering.
* Added regression coverage for Map Spatial isolation and Runtime collision activation.
* Added schema validation coverage for obsolete schema 3 Layer representations.


## [0.1.10]

### Added
* Added typed custom properties for Runtime entities, with String, Boolean, Integer, Float, Color, Object and recursively nested Class values.
* Added read-only high-level custom-property access through `EntityRef#properties()`.
* Added persistent authored polygon and polyline geometry.
* Added read-only authored geometry access through `EntityRef#geometry()` for rectangles, polygons and polylines.
* Added direct quad deformation support and the high-level `EntityRef#quadDeform()` API.
* Added Runtime playback support for Tiled animations attached to regular entities.
* Added `EntitiesAPI#findAllByTag(String)` for retrieving all entities sharing a tag.

### Changed
* Updated the prefab asset format to version 3 to persist quad deformation; version 2 prefabs remain supported and are migrated when loaded.
* Quad deformation and sprite Repeat are now mutually exclusive when non-zero deformation is active.
* Extended the public API support contracts for authored geometry, custom properties and related expert ECS components.

### Improved
* Improved custom-property validation, copying and storage for Studio authoring and Runtime access.
* Shared Tiled animation stepping logic between tiled cells and animated Tiled entities.

### Fixed
* Fixed HTML/GWT reflection coverage for Runtime prefab fragments and newly authored Runtime data types.

### Tests
* Added regression coverage for custom-property storage, serialization and high-level access.
* Added regression coverage for Color, Object and nested Class properties.
* Added regression coverage for authored polygon/polyline serialization and geometry access.
* Added regression coverage for direct quad deformation, prefab persistence and Runtime prefab spawning.
* Added regression coverage for animated Tiled entities and shared-tag queries.


## [0.1.9]

### Breaking changes
* Replaced the legacy fixture authoring schema with persistent `PhysicsShapeData` and `PhysicsGeometryData`.
* Physics scenes and prefab data using the previous schema must be recreated or re-exported.
* Moved spatial domain classes to `games.pixscape.runtime.spatial` and Artemis spatial components to `games.pixscape.runtime.component.spatial`.
* Removed `ParticleEmitterComponent.localSpace` and `ParticleFacade#setLocalSpace(boolean)`.
* Particle effects now always follow their owning entity at `TransformComponent.x/y`; transform origin is no longer applied to emitter positioning.
* Spatial actors now require an explicitly authored physics footprint; ordinary circle fixtures are no longer inferred automatically.
* Removed Tiled layer lookup by Studio display name from `TiledAPI`; Runtime tiled layers must now be accessed by exported layer index, entity ID or stable ID.
* Runtime no longer lazily acquires or prepares undeclared scene resources after READY. Particle effects, prefab fragments and other resources used only dynamically must be declared through Runtime Availability before scene loading completes.
* Animation spawning now requires a registered Animation definition; direct atlas assets are no longer accepted as implicit animations.

### Added
* Added scene-wide persistent physics shape identities with monotonic allocation and strict load validation.
* Added an authored-to-compiled physics pipeline with polygon validation, decomposition and derived fixture caches.
* Added linked physics shapes whose geometry is derived from Spatial Block footprints.
* Added synchronization between compiled physics footprints and Spatial actor ordering.
* Added indexed atlas asset bindings grouped by Asset ID, with precomputed region metadata and animation frame groups.
* Added `EntityRef#renderOrder()` with high-level layer-index and z-index controls for runtime entities.
* Added runtime layer placement support for spawned particles, sprites, animations, prefabs and existing scene entities without requiring direct ECS component access.
* Added progressive scene loading through `SceneLoadHandle`, with phase, progress and runtime-ready state for custom loading screens.
* Added `PixscapeEngine#setAssetManager(...)` for applications that provide and manage a shared LibGDX `AssetManager`.
* Added exact resource discovery for the selected scene, including its scene data, atlas pages and declared particle effects.
* Added a high-level Physics API for runtime state, pixels-per-meter, parallax conversion and native Box2D world/body access.
* Added advanced render hooks for custom extraction, submission and integration around the Runtime render pipeline.
* Added animation state and query controls, plus repeatable sprite creation and mutation through the public Runtime API.
* Added Runtime Availability support for declared prefab fragments, including progressive file acquisition during scene loading.
* Added a formal Runtime API support policy defining `HIGH_LEVEL`, `SUPPORTED_EXPERT` and `INTERNAL` compatibility levels.
* Added atomic animation switching by asset ID or name, animation-and-clip playback, and read-only authored animation definition queries.

### Changed
* Scene READY now guarantees acquisition and required heavyweight preparation of known scene dependencies and declared Runtime Availability resources; normal gameplay no longer performs implicit scene-resource loading or particle preparation after READY.
* Particle spawning and effect replacement now require the requested effect to have been prepared before READY and reject unavailable resources before mutating ECS state.
* Reduced Spatial query and frame-preparation overhead by avoiding full scene-layer and inactive slot-range scans.
* Box2D bodies are now built from validated compiled fixtures instead of legacy fixture data.
* Scene loading and prefab spawning now rebuild derived physics state from persistent authored shapes.
* Runtime prefab spawning now allocates fresh physics shape identities and validates body and joint graphs before publication.
* Runtime asset, sprite, animation, prefab and tiled rendering consumers now resolve atlas assets through the shared indexed binding model.
* `AssetRegionRef#region()` now returns a defensive texture-region snapshot that can be modified without altering the indexed atlas binding.
* Particle creation through the Runtime API now guarantees both `TransformComponent` and `ParticleEmitterComponent` without adding rectangular render or interaction proxy components.
* Runtime layer APIs now consistently use exported numerical layer indices instead of Studio-only display names.
* Runtime scene-layer metadata now consistently distinguishes authored layer entities from rendered actors carrying layer-placement components.
* Runtime z-index mutations now enforce the render pipeline's supported range of `-32768` through `32767`.
* Scene loading now follows one availability, construction and runtime-readiness pipeline across synchronous and progressive entry points.
* Project bootstrap no longer instantiates application custom systems before the first scene World is constructed.
* `PhysicsMouseDragSystem` can now use `PhysicsAPI` directly for lifecycle, parallax and pixel-to-meter conversion.
* Sprite and animation facades now recognize authored scene actors without requiring a layer-only `LayerComponent`.
* Runtime-ready completion now waits for heavy scene state, including particles, physics, Tiled maps, Spatial data and render preparation.
* Runtime references now preserve entity incarnation identity and report stale access consistently after removal or world replacement.

### Improved
* Asset lookup by Asset ID now uses the atlas binding index instead of repeatedly scanning and regrouping atlas regions.
* Reduced repeated atlas resolution work during sprite and animation spawning, entity rebinds, prefab instantiation and tiled rendering.
* Animation systems now reuse indexed frame groups and precomputed region metadata.
* Atlas loading now builds and validates the asset index once for each published atlas, while unload operations clear the corresponding bindings.
* Centralized texture handle, UV and pixel-size resolution around shared atlas metadata.
* Scene and prefab state is now fully validated before it becomes visible through Runtime facades.
* Atlas publication now reuses pages already loaded by the configured `AssetManager` instead of loading duplicate textures.
* Released temporary texture-array CPU image backing after GPU upload, avoiding retained GWT Pixmap/canvas memory.

### Fixed
* Fixed stale or duplicated physics shape identities across scene loading and prefab instantiation.
* Prevented invalid body, fixture, polygon or joint data from being partially published.
* Fixed Spatial actor footprints becoming stale after physics or pixels-per-meter changes.
* Prevented callers from mutating the texture-region object owned by an indexed atlas binding through `AssetRegionRef`.
* Fixed Spatial actor ordering across multiple actor layers by using a single global depth domain.
* Prevented rendered actor metadata from being interpreted as authored layer metadata by Tiled, particle visibility and Spatial systems.
* Prevented invalid preserved z-index values from passing through runtime layer changes.
* Made particle effect replacement failure-atomic so a failed replacement preserves the previously published effect.
* Fixed particle extraction to preserve premultiplied-alpha blend semantics.
* Fixed Spatial participation and invalid typed Tiled references across removal, replacement and scene transitions.
* Fixed stale facade and render-order access after entity removal or world replacement.
* Fixed Runtime Availability prefab spawning on HTML/WebGL by including Runtime prefab types in GWT reflection.

### Tests
* Expanded regression coverage for physics persistence, compilation, prefabs, joints, Spatial integration and stable-frame behavior.
* Added regression coverage for atlas index construction, asset grouping, indexed API resolution, animations, prefabs and tiled rendering.
* Revalidated the indexed asset pipeline on Desktop and through forced GWT compilation.
* Added regression coverage for particle transform positioning, proxy-free particle creation and the removal of the legacy local-space API.
* Added regression coverage for runtime render-order mutation, z-index boundaries, index-only Tiled access and authored-layer isolation from rendered actors.
* Added grouped coverage for progressive loading, exact availability, shared `AssetManager` reuse and runtime-ready completion across particles, physics, Tiled, Spatial and rendering.
* Added grouped facade identity and failure-contract coverage, with forced GWT compilation and Java 8 compatibility validation.
* Added regression coverage for declared prefab availability, strict pre-READY particle preparation and deferred HTML resource delivery without post-READY gameplay loading.


## [0.1.8]

### Added
* Added runtime loading for exported `tileset-profiles.json` metadata.
* Added runtime tileset profile lookup by tile asset ID.
* Added profile-aware tiled sprite placement support for native-size tiles.
* Added support for tileset anchors, cell size, projection, offsets and native render size in tiled placement.
* Added profile-aware placement tests for tall isometric tiles, offsets and anchor behavior.
* Added efficient repeated renderables for backgrounds and parallax-style layers. Repeated images are expanded at render-submit time while preserving atlas and batch compatibility.
* Added render statistics for TextureArray batch diagnostics:
  * texture binds
  * texture array bind skips
  * shader binds
  * projection uploads
  * submitted quads
  * flushed quads
  * flushed vertices
  * capacity-triggered flushes
  * region resolve cache hits and misses
* Added the Spatial V3 wall and structure model.
* Added deterministic wall junction, merge, and split handling.
* Added compiled Spatial V3 structure geometry.
* Added canonical static tile ranks for Spatial-enabled tiled layers.
* Added source-aware Spatial layer runtime ownership to prevent scene-scoped caches from being reused with a different tiled map source.

### Changed
* Tiled runtime rendering now uses tileset profile placement when profile metadata is available.
* Tiled transform flags are still applied after base profile placement.
* Runtime project loading now carries tileset profile metadata into tiled rendering systems.
* Optimized TextureArrayMeshBatch region resolution with a small RegionResolveCache.
* Reduced redundant TextureArray state changes across batch flushes. 
* Improved TextureArray batch state tracking for projection uploads, shader uniforms and texture array binding.
* Spatial-enabled tiled layers now require canonical tile ranks; missing ranks fail explicitly instead of falling back to ordinary isometric ordering.
* Spatial layer runtime caches now use both the layer entity and tiled-map source identity when validating cached structures, projected faces and anchors.

### Fixed
* Fixed runtime placement support for tiles whose native image size differs from their logical tiled cell size.
* Fixed tall/isometric tiles requiring explicit placement metadata instead of relying on implicit tile-size assumptions.
* Fixed missing tileset profiles being reported as diagnostics instead of silently falling back to legacy placement.
* Fixed diagonal tiled transform mappings so all 8 Tiled flip/diagonal combinations match Tiled's expected rendering behavior.
* Avoided unnecessary TextureArray rebinds during repeated batch flushes when the active bundle has not changed.
* Fixed spatial ordering issues in complex tiled wall layouts.
* Fixed inconsistent rendering around wall corners, junctions, and enclosed tiled structures.
* Fixed small spatial ordering artifacts near tiled wall seams and corners by using the full circular actor footprint instead of only the actor center.
* Fixed missing actor/face relations when a circular footprint overlaps adjacent spatial slices at tiled junctions.
* Fixed Spatial ordering becoming inactive after scene changes when Artemis reused layer entity IDs and pooled component instances.
* Fixed stale projected-face anchors and missing actor/face relations after Spatial scene A → B → A activation sequences.
* Fixed Spatial tile synchronization silently using ordinary isometric ordering when a required canonical rank was missing.

### Improved
* Added deterministic ordering rules for tiled spatial junctions.
* Improved render extraction diagnostics for ECS slots, including emitted/skipped slot details and skip reasons.
* Improved dynamic actor ordering accuracy around complex 2.5D tiled structures.

### Tests
* Added runtime tileset profile manifest loading tests.
* Added regression coverage for sprite/body lifecycle rendering and spatial tiled ordering.
* Added regression tests for circle footprint spatial relations, including corners, seams, multi-slice coverage, large/small radii, deduplication, and flicker prevention.
* Added tiled profile placement helper tests.
* Added tiled render synchronization coverage for profile-aware placement and transform flags.
* Added regression coverage for canonical Spatial tile-rank enforcement, source-aware cache ownership and A → B → A scene activation.


## [0.1.7]

### Changed
* Runtime artifacts now target Java 8-compatible bytecode while continuing to build with JDK 21.


## [0.1.6]

### Added
* Added Runtime Profiler for lightweight frame, update, render, and system timing diagnostics.
* Added one-shot tiled animation playback API for triggering tiled animations from runtime code.
* Added new SOA-based spatial system foundation for deterministic 2.5D actor/block ordering.
* Added spatial rule support for authored spatial blocks and actor/tile occlusion behavior.
* Added default spatial tiled ordering for spatial-enabled isometric tiled layers.
* Added `pixscape.tiled.spatialSortVerify=true` compact verification logging for spatial tiled ordering.

### Changed
* Spatial-enabled isometric tiled layers now use spatial tiled ordering by default.
* Spatial tiled ordering now preserves ISO depth while grouping exclusive block anchors inside the same ISO diagonal.
* Shared spatial block anchors are now treated as junction anchors and no longer disable spatial tiled ordering.
* Improved spatial ordering stability by keeping tiled anchors compatible with the actor/block interval planner.
* Added `pixscape.tiled.spatialSort=false` debug opt-out to restore default ISO tiled ordering when needed.

### Fixed
* Fixed spatial tiled anchor interleaving that could make actors render on the wrong side of isometric walls.
* Fixed false spatial ordering conflicts caused by shared corner/junction tiles expanding block anchor intervals.
* Particle effect replacement is failure-atomic and keeps the previous valid effect when replacement fails.


## [0.1.5]

### Added
- Introduced the new 2.5D Spatial System for isometric and orthographic worlds.
- Added authorable `SpatialBlock` volumes for deterministic front/behind occlusion.
- Added support for altitude-aware spatial layers and multi-level environments.
- Added automatic actor-to-environment spatial sorting based on physical footprints.
- Added seamless front/behind rendering transitions for walls, columns, and architectural structures.
- Added runtime support for authored spatial occluders and linked tile groups.

### Improved
- Added Android-compatible support to `PhysicsDragMouseSystem`, allowing the same drag-based physics interactions to work consistently across Desktop and Android platforms.

### Fixed
- Fixed runtime preview culling for isometric tiled maps so chunks entering the top of the viewport are rendered before visible gaps can appear.
- Expanded isometric tiled culling bounds to account for tall tile sprites that extend beyond their chunk's logical bounds.


## [0.1.4]

### Added
- Added the high-level `PixscapeAPI` runtime entry point with dedicated accessors for assets, sprites, animations, particles, tiled maps, prefabs, entities, and expert ECS usage.
- Added runtime asset lookup through `AssetsAPI`, including atlas region resolution by asset name or asset id.
- Added sprite spawning through `SpritesAPI`, with fluent `SpriteRef` controls for transform, tint, alpha, shader, and removal.
- Added animation spawning through `AnimationsAPI`, with `AnimationRef` controls for playback, clips, looping, FPS, transform, shader, and removal.
- Added runtime animation definition loading, animation clip data, and `AnimationRegistry` support for exported animation assets.
- Added particle spawning through `ParticlesAPI`, including regular and one-shot particle effects.
- Added tiled animation registry APIs for lookup, registration, replacement, removal, and clearing of animated tile definitions.
- Added tiled layer editing helpers for setting static or animated tiles by asset id or animation name.
- Added public Javadoc coverage for the new runtime API surface.

### Changed
- Extended `PixscapeEngine` to expose and back the new runtime API facade.
- Updated runtime project loading to read exported animation metadata alongside scene and atlas data.
- Improved tiled map runtime editing so tile changes keep animated-cell playback state in sync.
- Extended GWT module configuration for the new API, animation, and tiled runtime support.

### Fixed
- Avoided ECS lockups during tiled map edits by extending tiled APIs to mutate runtime tile data through dedicated facades.
- Preserved tile animation definitions and lookup behavior when loading runtime projects.
- Expanded API, animation loading, and tile animation tests for the 0.1.4 runtime surface.


## [0.1.3]

### Breaking changes
- Moved `ShaderRegistry` from `games.pixscape.runtime.render` to `games.pixscape.runtime.service`
- Moved `TextureRegistry` from `games.pixscape.runtime.render` to `games.pixscape.runtime.service`
- Renamed `ShaderMode.SPRITE` to `ShaderMode.TEXTURE_2D`

### Added
- Added `PlatformTarget` runtime configuration for platform-specific rendering setup
- Added platform-aware shader loading support:
    - `AUTO`
    - `DESKTOP_GL30`
    - `ANDROID_ES3`
    - `HTML_WEBGL2`
- Added `PixscapeEngine#setPlatformTarget(...)` to let applications choose the runtime platform target before loading a project
- Added platform-specific shader loading:
    - Desktop GL30 uses `assets/shaders/330`
    - Android ES3 uses `assets/shaders/300es`
    - HTML WebGL2 uses `assets/shaders/300es`
- Added experimental runtime prefab fragment support based on Artemis `SaveFileFormat`.
- Added `RuntimePrefabFragmentSpawner` for ECS-based prefab instantiation without Studio dependencies.
- Added `PixscapeEngine.spawnPrefabFragment(...)` for spawning ECS prefab fragments at runtime.
- Added `PixscapeEngine.spawnPrefab(...)` convenience method to load and spawn prefab fragments from the runtime project.
- Added runtime asset resolution for spawned prefab entities using `AtlasRuntimeService.resolveCached(...)`.
- Added `preRenderCustomizer` / `postRenderCustomizer` hooks in `WorldConfigFactory`
- Added full HTML WebGL2 runtime support for Pixscape projects.
- Added GWT-safe shader uniform parameter storage using typed `Array<ShaderFloatParam>` instead of `ObjectFloatMap`.
- Added typed array factory support for shader float params to avoid GWT array cast issues.
- Added WebGL2-safe shader uniform application using cached uniform locations and explicit shader binding before uniform updates.
- Added runtime tiled map support for HTML WebGL2 preview/export.
- Added `PixscapeEngine#setLogLevel(...)` runtime API for configuring LibGDX log verbosity (`LOG_NONE`, `LOG_ERROR`, `LOG_INFO`, `LOG_DEBUG`).

### Improved
- Renamed `ShaderMode.SPRITE` to `ShaderMode.TEXTURE_2D` for clearer shader mode semantics
- Kept shader lookup simple at runtime: shaders are still resolved by name or index after platform-specific initialization
- Improved shader mode naming around texture binding strategy:
    - `TEXTURE_2D`
    - `MULTI_TEXTURE`
    - `TEXTURE_ARRAY`
- Cleaned up `ShaderRegistry` and removed unused/internal legacy code paths
- Kept legacy shader directory compatibility for `TEXTURE_2D`, which still maps to `sprite`
- Improved runtime architecture by separating Studio prefab editing pipeline from runtime instantiation pipeline.
- Prefab spawning no longer relies on manual component copying and instead uses Artemis serialization-based instantiation.
- Asset resolution for spawned entities now follows the same path as scene loading (`rebindAtlas` / runtime atlas resolution).
- Improved robustness of atlas loading by supporting multi-page atlas outputs generated by the Studio
- Improved shader uniform handling for WebGL2 by avoiding libGDX map implementations that are fragile under GWT.
- Improved render submit performance by caching shader uniform locations per shader.
- Improved tiled runtime initialization by rebuilding dense tiled data from sparse serialized layer data instead of serializing runtime-only chunk state.
- Improved runtime logging configurability by exposing public log-level control instead of relying only on the default internal INFO configuration.

### Fixed
- Updated runtime tests after shader service package moves and shader mode renaming
- Fixed physics joint serialization/remapping test to validate serialized entity reference consistency without depending on Box2D joint construction details
- Fixed outdated physics test calls that still used old joint creation signatures

### Notes
- Prefab runtime support is currently experimental and intended for internal validation.
- Prefab fragments (`.pixfragment.json`) are generated by the Studio and consumed by the runtime; they are not yet a stable public format.
- Runtime prefab spawning requires assets to be present in the exported runtime project (atlases, animations, etc.).
- HTML WebGL2 is now considered functional for runtime preview/export.
- Runtime-only tiled structures such as chunk bounds and dirty state remain transient and are rebuilt after scene load.


## [0.1.2]

### Added
- Box2D joints: Friction, Motor, Weld, Pulley, Gear
- Isometric tiled map support
- Tiled tile transformation support: flip horizontal, flip vertical, diagonal flip, and 90° rotations
- Tiled animations support

### Improved
- Tiled rendering no longer forces a full rebuild when chunks become visible again
- Render pipeline now bounds the ECS draw-list scan and appends visible tiled slots directly
- Atlas rebind now safely invalidates tiled chunks before rebuild
- Camera panning over tiled maps is smoother
- Packed and unpacked tiled rendering now produce consistent transformed quads and sorting in isometric mode
- Culling calculations were reduced
- Runtime hot paths were optimized to eliminate avoidable allocations and minimize garbage collection

### Fixed
- Restored VFX / particle rendering after draw-list extraction optimizations
- Preserved tiled transformations when tiled maps are rebuilt or resized
- Fixed tiled animation atlas dependencies during repack and cleanup
- Fixed tiled animation preview and placement ghost rendering


## [0.1.1] - 2026-03-22

### Added
- Parallax support for light layers

### Fixed
- Fixed light layers being ignored by the parallax pipeline
