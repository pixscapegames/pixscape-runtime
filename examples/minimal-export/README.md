# Minimal Pixscape Runtime project

This is a small, hand-assembled example of the **current** export layout. It was
constructed from the Runtime/Studio format contract, not exported by Studio.
The original 16 × 16 PNG was generated specifically for this example. The
example files are distributed under the accompanying Apache-2.0 `LICENSE`.
No `tiled-iso-demo` artwork is included.

Copy this directory's contents into `assets/pixscape-project/` in a configured
LibGDX game. Pass the parent, `assets/` (resolved through the game's internal
file root), to `PixscapeEngine.loadProject(...)`, then call
`engine.loadScene("Simple")`. See the site's Engine Lifecycle guide for the
complete application setup.

After the scene reaches `READY`, call `resize`, `update` and `render`. With the
default camera centered at `(0, 0)` and an 800 × 600 viewport, look just above
and to the right of center for a blue 16 × 16 square with a red border. Its
lower-left corner is at pixel `(432, 332)` measured from the bottom left.

The scene contains a layer and a sprite named `Square` with distinct stable
IDs. The atlas region `square__a1` supplies asset 1. Archetype 2 includes
`OrientedBoundsComponent` and `AABBComponent` so the Runtime can compute the
sprite's bounds from its transform and dimensions during scene preparation.
The hand-assembled scene stores no precalculated bounds.

`animations.json`, `tiled-animations.json` and `tileset-profiles.json` are empty
because this scene has no animation or tiled map. No HUD, Game Object, particle,
audio or custom shader is needed. Runtime supplies its core shaders from its own
resources. Application code still supplies a camera/viewport and chooses the
scene; JSON alone does not create a runnable application.

From `pixscape-runtime/schemas`, run `npm ci` and
`npm run validate -- ../examples/minimal-export`. From the Runtime root,
run these checks with the Gradle wrapper (`gradlew.bat` on Windows).

- `./gradlew test --tests '*PublishedExportLoadTest.minimalExampleLoadsWithRuntimeAndAtlasDescriptor'`
  loads the scene, checks both bounds components on the sprite and reads the
  atlas descriptor without OpenGL.
- `./gradlew minimalExportGlSmoke` requires a desktop OpenGL 3.2 context.
  It checks the background and the square's position, size and colors in
  the framebuffer on frames 1 and 12.
