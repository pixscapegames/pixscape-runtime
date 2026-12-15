# World atlas storage and interoperability

**Status — TA4.** Forward, both shadow depths, Legacy receivers and standard ambient contributions sample the same published world color array. The TA2 metadata catalogue is implemented. Storage migration and explicit pixel extraction remain future work. See [API support policy](RUNTIME_API_SUPPORT_POLICY.md) for the existing boundaries.

## Asset API in TA2

`AssetsAPI.region(id)` and `region(name)` select ordinal zero. The new `region(id, frameIndex)` takes a zero-based ordinal in the sorted group. Unavailable assets and invalid ordinals throw IllegalArgumentException. Use the ID for homonyms. A reference is a shared read-only view. Its name, assetId, width, height, frameIndex, declaredIndex, frameCount, u1, v1, u2 and v2 remain readable as snapshot values. Use `isCurrent()` to check publication lifetime. Reacquire after replacement, unload or scene retirement.

`AssetRegionRef.region()` temporarily makes a fresh defensive TextureRegion on explicit request. Only the snapshot is mutable. Its texture is borrowed and expires with the publication. Stale or descriptor-only views reject classic access. There is no implicit file or GPU work. Remove this public bridge in TA6 when application drawing and explicit pixel access are available.

## Scope and current behavior

A native scene should pay once for each world color page, in a single texture array per published generation. This does not cover the HUD, fonts, normal maps, parameter textures, internal white resources, framebuffer attachments, shadow distance, identity and depth, editor previews or application-owned images.

Today the scene plan acquires a LibGDX `TextureAtlas`. Its page textures supply regions, registry identities and the source data for a second upload into an array. Studio can still use standalone textures for surfaces, shadows, receiver coverage and ambient contribution. File-backed pages may be decoded twice. The current one-shot array upload releases CPU pixels and cannot restore itself after context loss.

A supplied manager is borrowed. Today a matching preloaded classic atlas can be reused by identity. Loading can change the host's filter to Linear. These are observations to compare during migration. Do not require double storage or the filter change in future tests.

## Catalogue and ownership in TA2

The existing AtlasAssetIndexBuilder accepts a loaded atlas or parsed TextureAtlasData. Both routes visit regions in encounter order and validate the same groups before assigning slots. AtlasAssetIndex.fromDescriptor(tag, data) builds a caller-owned CPU catalogue. Use it on the Runtime thread and dispose it on retirement or cancellation. Positive integral page dimensions are required in the descriptor. A missing size or out-of-page rectangle fails explicitly. There is no PNG fallback. Classic input uses the dimensions of its actual texture. Only referenced pages contribute layers.

The descriptor path retains no parser, Texture or TextureAtlas. One Page object per source carries dimensions, source when known, local layer and a publication token. The Page object is the page identity within that publication. Source text alone cannot disambiguate projects or revisions. Opaque textures may lack a source path. Each AtlasRegionMetadata contains one immutable frame, including packing bounds, exposed size, original size, offsets, rotation, UV endpoints and flips. Packed origins use the minimum endpoint independently of orientation. Preserve quarter-texel correction for 1x1 regions. Rendering support for arbitrary rotations does not follow from faithful storage.

AtlasAssetBinding.frameAt(ordinal) and reference(ordinal) index the ordered group directly. metadata() means ordinal zero. The public asset suffix must be a positive decimal integer. Sort by declared index, allow gaps, reject duplicate, mixed or ambiguous groups. Preserve the first encountered group for normalized name collisions. Use ID for exact lookup. Unmarked regions remain outside both asset indexes. The packed internal white pixel consumes its page's ordinary slot. It is distinct from the 1x1 white texture, handle 1 and array layer 0.

Each index owns a unique token. AtlasRuntimeService.isCurrent(tag, frame) checks exact ownership even across engines with the same tag and revision. Replacement retires the old token and detaches borrowed classic regions. A bundle rebuild publishes a fresh catalogue only after upload succeeds. Bundle creation from an unchanged publication preserves the catalogue. Normal-only revisions do not retire color data. The layer cache is cleared at bundle exchange. Runtime and Studio must finish mutations before publication and rebind dependent state at safe points.

TextureRegistry is the only allocator for the 12-bit sort domain. Zero is invalid. The 4,094 ordinary slots are 2 through 4,095. Capacity is checked before registration. A descriptor-only slot cannot be submitted as a classic textureHandle. Only these CPU-only slots return to the allocator after invalidation. An index checks its token before resolving a logical handle. Stale views can read immutable values but cannot recover a layer, handle or borrowed region. Classic raw handles stay non-recyclable even after release. Deferred arrays, retained geometry, shadow replay, standalone caches, other documents and external owners can all outlive a publication. Do not clear the registry at scene change. Require a proven reader retirement boundary before extending recycling to renderable resources.

### Studio standalone rendering through TA8

A Studio standalone image is a real classic Texture with its own registry slot. It can be ready before any atlas exists. Never require a layer or a native catalogue entry for it. Preserve StudioAssetVisualResolver, project-relative StandaloneTextureCache ownership, lazy animation frame lists, independent particle fallback, tile bindings, thumbnails, inspector and Game Object previews. Reimports invalidate the affected atlas pixels until a replacement is published. Preserve the active GPU snapshot during debounce, packing and failure. Submit through the existing frame queue and standalone batch when the active bundle lacks the handle. Rebind to the published atlas at the normal barrier. Do not dispose or repurpose the source texture during that handoff.

External classic textures belong to their provider or AssetManager. A scene can borrow the same objects as another engine. Retiring one catalogue does not authorize disposal of the host texture. The native world storage target excludes these objects and Studio's editor resources.

## Remaining publication and identity targets

- Retain the existing indexed asset groups, name collision rules and frame ordering. Resolve hits and misses in average O(1) after normalization. Build complete indices at load time. Never scan or decode during a lookup.
- Separate project and content revision, publication generation, logical page identity, local layer, frame index and driver object name. Reuse the existing handle allocator for the sort-key domain. Never encode a layer or a GL name as a persistent handle.
- Each frame needs its page, page dimensions, packed bounds, original size, offsets, rotation, UV endpoints and orientation. Preserve tiny-region UV adjustments, atlas order for homonyms, transforms and tile flags. Store frames independently even when their UVs match. Array order currently follows first region encounter and layer zero is white.
- Prepare the index, array, mapping, effects, material variants and dependent caches as one candidate. Validate all references before publishing at a safe GL boundary. A stale completion cannot publish. On failure or cancellation, discard only the candidate and release its acquisitions. Drain readers and retained draws before retiring their generation.
- Region views and native commands expire with their generation. Reject stale references even if the driver reuses an object name. Retain resolvable sources to rebuild all managed and unmanaged dependencies after real context loss. Restore filtering before rendering.

## Future native GPU path

A dedicated resource type and namespaced key should coexist with LibGDX's normal atlas loader. Register the loader once per manager. Resolve the real descriptor through the project's resolver. Share ownership through ordinary manager references, including preloads. A shared manager alone must never request classic world textures. Classic atlases loaded by the application remain under application control. Do not silently adopt or mutate them.

Parse the descriptor independently of GPU pages. Use a bounded queue and transfer one page at a time on the GL thread. Aim for one cold decode per source page where supported and one pixel upload per layer. Release intermediate buffers promptly. Keep file access, allocation, ownership changes and recovery outside submission. Studio may retain both representations where its editing tools require them.

Every native world pass must resolve the same layer and UV convention, including alpha, opacity, custom masks, normal lookup, ambient exemptions and both shadow depths. Preserve six-face replay without second-depth geometry uploads. Preserve draw order, material rows, blending, clipping and animation state across rebind. Keep hot paths allocation-free after warm-up.

## Remaining application boundary targets

- Metadata queries return native region information without exposing a classic texture. Resolve animation frames by ordered ordinal. A future explicit `createPixmap` operation may decode the exported page and return a caller-owned RGBA8888 image. Restore original bounds, undo packing rotation and make discarded margins transparent. The caller disposes the result, even after creating its own LibGDX texture. No implicit decode, GPU readback or managed cache of classic pages.
- Preserve emitter parameters, simulation, pooling and extraction. Native particles need a frame descriptor and geometry. Drawing through a classic Sprite or Batch requires actual application-owned textures. Preserve active simulations across atlas replacement.
- Prefer scoped native quad submission with explicit world or screen coordinates, stage in the render order, projection and supported materials. A scope borrows its resources. It cannot outlive the invocation. Keep Scene2D, TextraTypist and HUD resources in their own domain.
- External sources without decodable pixels require an explicit provider or a reported unsupported operation. Never manufacture a texture handle or keep disposed textures as placeholders.

## VFX corner coordinates and color (TA5.4)

A VFX quad has four independent normalized UV pairs in LibGDX Batch order (bottom left, top left, top right, bottom right). Each pair belongs to its position. Preserve both triangles (012, 230) and the shared 02 diagonal. Packing rotation maps logical image corners to the page once. Apply logical flips by exchanging complete pairs. Geometry, pivot, trim and negative scale have separate semantics. A frame replacement installs its own mapping and reapplies persistent logical flips. A direct vertex edit belongs to the current frame only.

Treat the material rectangle as addressing information. Its extrema cannot identify either orientation or deformation. The rectangle entry point seeds all corners on every slot reuse. The particle producer copies the four live pairs before returning the borrowed vertices. The queue snapshots the active VFX columns into reusable storage indexed by the original VFX slot. Sorting transports slot IDs. Ordinary quads retain their signed bounds and independent vertical cuts. Preserve the same corner lookup for color, ambient contribution, material replay and receiver coverage. Keep the existing repeat policy and separate normal coordinates. No new individual color texture is required. Standalone Studio sprites keep their own borrow and the same logical corner order.

The two buffers each reserve eight floats per VFX slot. No equivalent columns are allocated per ordinary draw. Both the source and queue store UV pairs consecutively per slot. The corner storage is internal and does not establish a general public mesh or drawing API.

## Native animation and particle consumers (TA5 and TA5.2)

AnimationSystem reads `frameAt(ordinal)`. The declared atlas index orders a group but never addresses its array. TextureRegionComponent keeps a transient animation revision. Initial scene hydration retains the historical base image until playback updates it. A later publication reapplies a paused or unchanged frame and its flip without advancing time. Tiled entity animation checks the same revision even when the frame asset ID is unchanged. Chunk dirtying and layer order remain independent of page order.

The case-sensitive particle index refers to existing metadata, including unmarked entries. The first occurrence in atlas order wins, independently of ordinal sorting. Path and extension removal happens at preparation. The published frame supplies pixel dimensions, packed bounds, orientation, UVs and the internal page handle. Normal association uses color frame metadata and the independent classic normal page. The current cold atlas adapters can still build a color catalogue from a classic atlas.

ParticleImages prepares complete rows before applying them. The template and its ordinary pool copies share immutable rows. Live effects retain independently editable paths and emitter values. Each active slot is a ParticleEmitter.Particle extending the internal ParticleQuad. Neither Sprite nor TextureRegion is a base type. This array of objects keeps individual motion, pivot, size, scale, rotation, color and flip state. The quad owns its twenty Batch floats and recomputes dirty positions on demand using LibGDX corner conventions. It has either native metadata or an explicit classic texture borrow. Native simulation writes the four UV pairs directly. It never needs a page-backed source sprite. RenderParticleSyncSystem extracts vertices, tint and the validated frame handle. The batch resolves that handle in the current array. Classic standalone emitters keep their supplied sprites and use the existing registry. Sort keys, blend order and GPU vertex layouts stay unchanged.

The borrowed particle array is for simulation and geometry extraction. Use `getSprites()` for mutable LibGDX sprites or classic copies. This explicit opt-in materializes only the requested emitter's sprites with borrowed pages. Direct Batch drawing and texture access require a live classic page. See [Particle migration](PARTICLE_MIGRATION.md) for access and lifetime rules. Missing or retired native pages reject classic access. Never retain borrowed objects over a publication or pool return. Native consumers must never call the classic bridge. External callers remain responsible for their own sprites and batches.

At the safe point a live consumer contributes its required image names before a candidate can allocate registry slots. Invalid names reject the candidate. A compatible publication remaps live slots and dormant storage without drawing random numbers or restarting the effect. Remapping replaces the frame and UVs while preserving current dimensions and pivot, even when trim offsets or source dimensions change. Activation and actual animation frame changes establish dimensions and origin from the selected frame. The original slot is retained for random images. Edited image lists that remove the selected slot use the first remaining image. Classic Studio previews transferred to the native consumer never re-enter a standalone pool with native bindings. The retired Studio template drops its sprite references with its pixels. Standalone previews without a catalogue remain valid.

TA5 keeps the existing publication adapter, render-handle allocation and GPU storage. A CPU-only descriptor still cannot submit commands. Retirement invalidates frame handles independently of the classic texture registry entry. Never recycle a handle that can escape into an unversioned reader. The detached desktop regression removes all classic access before constructing the consumers. It does not replace the loader.

### Revision reads during animation

AnimationSystem clears its one-entry tag at both boundaries of each Artemis pass. Only consecutive identical non-null String references with the same nonzero service stamp reuse a revision. Different objects take the usual value-based lookup. No binding, frame, page or handle is cached by this optimization. Initial hydration, dirty flags and ordinary capability checks still apply.

The stamp tracks writes to the service's revision table on the engine thread. An intervening successful publication changes the stamp even for another tag. A rejected candidate leaves the old publication intact. Removal preserves the last successful revision as before. Availability and handle lifetime must still be checked separately. Finish edits to a borrowed atlas before publishing it. Editing its regions cannot update an already indexed catalogue. Republish explicitly at a safe point.

Specialized services default to uncached reads. Opt in only when all observable revision changes follow the same counter, including changes triggered by callbacks. Studio Free uses the standard revision table. Background preparation does not publish on the worker thread.

## Receiver and ambient color (TA4)

The submitter shares its LightingRenderer publication check with the ordered ambient pass. Prepare the selected programs and targets before submission, then prepare the current geometry and queue for this publication. Keep the handle map immutable. A replaced, retired or disposed publication requires fresh preparation. The renderer borrows the array without taking ownership. The native path requires a valid positive handle mapped to an in-range layer. Only internal white uses layer zero. Supplying an external AssetManager leaves this policy unchanged.

Legacy receiver choice is independent of shadow choice. All retained lights visit the same ordered entries with per-light scissoring. Studio checks coverage once for this queue, including masks, missing surfaces and Unlit occluders, excluding disabled layers, light icons and skipped additive draws. One standalone entry selects the four-sampler classic receiver for that traversal, which requires live classic pages for all its draws. Explicit classic integrations keep that path. No array is required on a standalone canvas.

Both native receiver layouts carry the array layer in flat flags.x. The normal slot, normal UVs and tangent basis remain separate. A fifth normal page flushes and resolves color again. Array color uses unit 0, classic color 0–3, shadow depth 4, normals 5–8, identity 9, second depth 10 and parameters 11. Keep sampler types distinct. No new vertex fields or extra geometry uploads for shadow replay.

Ambient STANDARD samples array unit 0 or classic units 0–3. Studio switches only at contiguous boundaries after admission and prefix handling. Flush before REPLAY and resume with the correct sampler, matrix and blending. Preserve the full prefix when replay may observe destination alpha. E.rgb contributes exempt color and original alpha remains authoritative for coverage. Keep the actual material, time, parameters and UV repeat path for each replay. No sorting by layer or strategy.

The reference atlas and array use linear filtering. A standalone or test page with a different filter can change edge samples when switching representations. Keep the authored filters and measure this separately. Absence of color page binds does not remove atlas allocation, texture-backed region references or explicit LibGDX uses.

## Shadow color publication (TA3)

The native submission system lends the exact array batch publication to both lighting engines. Each service-built bundle validates the page order against its TA2 catalogue and observes its retirement token. Every bundle also has its own identity, including independent Studio GPU snapshots. Treat the public handle-to-layer map as immutable. Only publish a complete snapshot at a render-thread barrier. A descriptor-only page is never sufficient. Array preparation checks the live publication, valid handle and layer bounds without requiring a classic registry entry. Only the reserved white handle selects layer zero. A missing native layer is an admission error, including with an external AssetManager.

Per light, query the existing caster index and consider only candidates with drawable shadow vertices. A Studio light can fall back to classic slots when a standalone handle is absent from the current snapshot or when there is no snapshot. Validate every participating classic texture before drawing that light. A malformed layer, missing classic image or stale publication is an error. Visible non-casters and empty or out-of-range candidates do not change the choice. The explicit low-level multi-texture batch also uses classic shadow programs. The standard Runtime prepares only array shadow programs.

Preparation simulates the exact material, parameter-row, geometry and classic slot boundaries on the batch's CPU staging state. There is no page split in array mode. The flat flags.x field of the unchanged 20-float shadow vertex contains a layer or a local slot. Both program pairs share all coverage and projection code, including actor rectangles. Array color uses unit 0, classic color uses 0–3 or 0–7, the second pass reads the first identity on the next unit, and the entity table uses 11. The first face uploads each mesh once. Five first-depth and six second-depth faces replay the same meshes, parameters and source. No sorting or second-depth upload occurs.

Keep preparation, d1 and d2 on the same thread without interleaved publication. The renderer rechecks the batch token before faces and validates the prepared caster handle and layer at submission. Forward also checks the receiver publication. The end of the sequence closes replay and releases the borrow, including on failure. Resource disposal, publication deferral and reimport remain with their original owners. Preserve this contract through TA4–TA8.

## Migration gates

| Phase | Acceptance evidence |
|---|---|
| TA1 | JVM characterization and desktop observations. Compare `AtlasRegionReferenceTest` and standalone `TextureArrayPageGlCheck` using a fresh output directory and the test runtime classpath. |
| TA2 | Match indexed metadata, misses, collisions and every frame across pages. Reject stale mappings. |
| TA3 | Verify asymmetric same-UV silhouettes, threshold, opacity, custom masks, exclusion groups, distinct first and second depths, and replay. |
| TA4 | Match lit, unlit, ambient, legacy, forward, Ground and normal-mapped references across 1, 4, 5, 8, 9 and 17 pages with matched filters. Check detached pages and overflow of four normal slots. Batch and bind counts may improve. |
| TA5 | Preserve animations, sorting, emitter behavior, live rebind and resource ownership without internal classic page access. |
| TA6 | Test explicit pixel extraction, disposal, custom drawing and the game HUD overlay without a retained classic scene page. |
| TA7 | Observe zero native world 2D page creations, one active array per generation, bounded in-flight pixels and no implicit allocations on resolution. Exercise concurrent owners, cancellation and rollback. |
| TA8 | Repeat on desktop, WebGL2 and Android, including real context loss and restoration. Record memory and image differences separately. |

### Internal free quad contract for TA6

* Each corner carries world X/Y, packed color and normalized page U/V in the 20-float Batch layout. Position parameters already include geometry transforms. They stay independent of the four sampled pairs and colors. Use the same corner order when a transform reverses winding. The bounds still address the material. Frame animation replaces UVs, not an explicit gradient.
* In the internal extraction overload, vertices supply UV and color. Pass null for the optional uniform color when the four packed values are authoritative, including when equal. A ParticleEmitter supplies its unquantized Color only for identical packed vertices. setColor and setAlpha intentionally reset every corner. Neither geometry recomputation nor a page change should rewrite color. A .p update can install its next uniform curve value.
* The rectangle overload sets all colors from one packed value. Gradient storage begins at the first differing slot each frame. C1 is the existing command color, including after a swap. C2 through C4 use the original source slot in the copied suffix, including later uniform slots. Use drawColor, drawU and drawV. snapshotVfxUvs captures both attributes. Never use a command index to address that suffix. Reuse starts with an empty range. Growth preserves active values. Extra storage is retained across clears. The producer may reuse its vertices immediately and its columns after extraction. Queue data expires on clear, reset or the next extraction.
* Use ABGR8888 float bits with LibGDX's even alpha byte (0 through 254), including signed zero. RGBA8888 tint is a separate integer. Pass explicit colors through unchanged without overrides. With overrides decode via NumberUtils.floatToIntColor, multiply RGB by tint RGB, multiply alpha by tint alpha and opacity, clamp, then pack once. Premultiplied emitters already multiply RGB by particle opacity. Also scale that RGB by tint alpha and global opacity exactly once. Preserve additive RGB at zero alpha when provided by the emitter. Do not premultiply again at submission.
* The shader receives the existing attributes. Native packed bytes and classic float channels normalize by 255. Ambient and light coverage retain the established LibGDX expanded alpha decoding. GLSL interpolates per triangle. Forward uses the same barycentric weights for screen position, UV and color, rounding each channel separately for new vertices and preserving native bits. Masking removes RGB only. Material replay selects all four colors again. Do not interpolate a packed float numerically, including in GWT. Use NumberUtils for bit reinterpretation.
* Keep the existing blend, cutoff, material, ordering, ambient and lighting eligibility rules. Axis-aligned repeat translates all four corners together. Forward still refuses repeats. Multipass retains its coverage limitations and replays repeated materials. Colors and UVs are outside the batch key. A custom shader must actually consume vertex color to display it. Custom MetricsBatch implementations need setPackedColors for gradient commands.
* One command references one page handle. Resolve its layer against the current array publication at submission. A snapshot copies values, never a texture, layer lease or publication lifetime. Preserve native page identity and the independent ownership of Studio standalone textures and external borrowed resources. Republish and rebind before the next extraction. This contract does not create a public drawing API.

### Public CPU geometry (TA6.1)

`games.pixscape.runtime.api.Quad` is caller-owned, mutable and usable before engine startup. Confine it to one thread at a time. The only array is private. Cache the four final XY pairs alongside packed ABGR and **content-local** UVs. Keep the eight source XY components separately in its tail. Only geometry edits invalidate positions. ParticleQuad keeps its existing simulation data and page UVs.

```java
Quad quad = new Quad().setBounds(100, 100, 64, 64).setOriginCenter().setRotation(45)
        .setVertex(Quad.TOP_RIGHT, 80, 75).setHorizontalGradient(Color.BLUE, Color.WHITE);
float[] vertices = new float[Quad.FLOATS]; // allocate once
quad.copyVertices(vertices, 0);
```

* Use BL, TL, TR, BR and triangles 012, 230 regardless of winding. In Y-up units apply signed scale about the local pivot, counterclockwise degrees, then translation. `setPosition` moves the reference box. `setBounds` rebuilds the rectangle while keeping the numeric pivot, scale, angle, colors and UVs. `setSize` scales both the deformation and pivot by the positive size ratios. `reset` restores a white unit square at zero with identity transform, origin zero and full UVs.
* Export final XY, packed ABGR, local U and V in Batch order. Import bakes XY into local points on a unit reference box with identity transform. Arrays are copied. Use finite inputs, positive sizes, UVs and channels in [0,1] and bit 24 clear in packed words. `setAlpha` preserves each RGB. Explicit gradients follow logical corners. Interpolate per triangle. No automatic material tint or premultiplication.
* Upright content starts at the top left. UV flips and quarter turns permute whole pairs, preserving XY and colors. A classic atlas SpriteBatch requires **page** UVs. Internal `QuadRegionMath` maps each local pair through the signed catalogue endpoints, using (v,1-u) for rotated packing. The inverse rejects out-of-frame values and recovers exact endpoints. Tiny regions keep their catalogue inset. Interior round trips have limited float precision.
* For simple rectangles scale the upright content and bottom-left trim offset relative to the original image, then transform around the original box pivot. For explicit quads the four points already describe content. No second offset. No resource lookup or drawing happens in Quad.

### World color admission (TA6.1.2)

CullingSystem captures the XY extent of the effective orthographic projection once per render
after display offsets are resolved. Keep the borrowed camera and layer state stable during that
render. Recompute the view for each new render, including a render without a simulation step.
The frame view, VfxAdmission and their system accessors are INTERNAL. They are neither an
application visibility query nor a public submission phase.

* Dynamic sprites retain their slots, animation state and dirty tracking. Test the existing
  padded AABB in display space. Keep the repeated axes eligible. Tiled projects the same window
  back into map space and retains its chunk selection, visual margins and exact tile tests.
* Collect active particles after simulation in one pass. Validate the handle, use final corners
  including the size override, and test with the extraction layer offset. Store accepted corners
  without the offset. Apply the offset once to the extracted geometry. Standalone Studio effects
  use the same path with the editor offset resolver.
* Direct VFX writers may still edit a returned slot before list construction. Test those final
  positions during the existing list scan. Slots are never renumbered. Preserve the source slot
  for UV and gradient snapshots, which still cover the active source range for sparse direct data.
* Keep the first 16,384 eligible VFX in submission order before sorting. Keep representable logical
  ties across ECS and VFX, including gaps left by early particle rejection. Only if the logical
  stream exceeds 14 bits, use dense admitted ranks in the existing pass-specific tie field. Do not use a masked source slot as a final tie.
  RenderStats.vfxOverflow counts refused eligible entries per frame without logging each one.
  Source capacity, logical admission and mesh flush capacity are independent.
* Keep registered user and example vertex programs conservatively when displacement is unknown.
  Color visibility has no authority over simulation, physical casters, light influence, published
  assets, editor tools or Spatial occlusion geometry. Never add a batch boundary for provenance.

### Future drawing contract (TA6.2 design only)

`api.render()` will supply `WorldBatch` and `ScreenBatch` callbacks sharing `CommonBatch`. No public invocation key or LibGDX Batch inheritance. The engine owns begin/end, flushes, materials and GPU state. Validate thread, phase, live registration, scene and generation, prevent reentrancy and close in finally. Reusing the same Java object cannot detect a saved alias inside a later valid invocation. Producers must never retain it.

Snapshot values at submission. Keep native `AssetRegionRef` identity and publication checks separate from geometry. Preserve standalone Studio ownership and external borrows. World submissions default to Z zero and must batch with compatible ECS, animation and VFX geometry in the original order. Source changes alone must not flush. Verify equal primary color draws, flushes, binds and shader changes under identical state and capacity. Track lighting, shadow, composition and HUD phases separately. TA6.1 exposes no submission API.

## Scene drawing

At READY the engine creates a registration scope. At render entry, after deferred spawn completions, it freezes membership and the output viewport. Enabled world producers follow native and expert input at the draw-list boundary. Final corners enter automatic VFX admission, preserving logical holes and the shared budget. Extraction owns the published snapshot. Producer views are private to each registration and reset without touching the GPU.

Simple rectangles fit the original image, inset the trimmed content once and then transform around the requested pivot. Explicit quads already describe content. Both map local UVs to the current frame including rotated packing. The native path resolves published metadata and array membership. A borrowed classic page uses its existing mapping and whole-page coordinates.

Before and after HUD phases record separately in logical pixels, bottom left up, with an independent orthographic projection and no world sorting. Each phase submits only after all of its callbacks succeed. Existing HUD resources and the world budget stay independent.

## Explicit CPU frame extraction

Keep one resolved file handle per published page. Loaded file-backed pages supply
the handle already used by the loader. Descriptor catalogues supply the page's
textureFile. Release the association at retirement. Do not retain the parser,
manager or decoded pixels. A custom provider must keep its file accessible and
identical to the published content. In-memory pages without provenance cannot
be extracted. Publication identity and dimensions cannot detect a same-size edit.

Only AssetsAPI.createPixmap requests pixels. Validate the current view by object
identity and ordinal before reading the page. Copy physical integer bounds,
including any reflected page axes, undo 90-degree packing and place upright
content at (offsetX, originalHeight - offsetY - uprightHeight). Leave trimmed
margins transparent black. Entity transforms and rendering UV insets do not
participate. The CPU path needs no classic texture or array mapping.

On Desktop and Android a call can decode an entire page. On GWT copy the
preloaded image into an independent readable canvas. Browser premultiplication
can change low-alpha RGB and discard hidden colors. Neither backend reconstructs
pixels removed by packing or reverses premultiplication applied by the exporter.
The caller owns each output. Creating or restoring a GPU texture from it is a
separate application responsibility.
