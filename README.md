<img src="pixscape_logo.png" alt="Pixscape logo" width="80">

# Pixscape Runtime

[![Version](https://img.shields.io/badge/version-0.5.0-orange.svg)](CHANGELOG.md)<br>
[![Maven Central](https://img.shields.io/maven-central/v/games.pixscape/pixscape-runtime.svg)](https://central.sonatype.com/artifact/games.pixscape/pixscape-runtime)<br>
[![Platforms](https://img.shields.io/badge/platforms-Windows%20%7C%20Linux%20%7C%20macOS%20%7C%20Android%20%7C%20HTML5-green.svg)](#what-you-can-build)<br>
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)<br>

**Bring 2D artwork to life in 2.5D worlds with Java and LibGDX.**

Build scenes in Pixscape Studio and write gameplay in Java. Use altitude, spatial ordering, lighting and shadows to give sprites and tiles depth, or build traditional 2D scenes.

[Documentation](https://pixscape.games/docs) · [Studio Free](https://github.com/pixscapegames/pixscape-studio-free) · [Changelog](CHANGELOG.md)

[![Pixscape — Enchanted Forest](https://raw.githubusercontent.com/lrobbens/lrobbens/5418af6b5a14f668ad77162400faa8a9e360361f/pixscape.gif)](https://pixscape.games/)

## What you can build

- **2.5D environments** with walls, raised surfaces and characters that move in front of or behind scenery.
- **Dynamic lighting** with point and cone lights, shadows and optional normal maps.
- **Orthogonal and isometric worlds** with multiple Tiled maps, animated tiles and layered scenery.
- **Reusable Game Objects** with hierarchies, runtime spawning, animation clips, particles, tags and typed custom properties.
- **Physics and interfaces** with Box2D bodies, shapes and joints, plus HUD screens designed in Studio.
- **Desktop, Android and web games** with shared Java code and TeaVM support for JavaScript and WebAssembly (WasmGC).

## Built for Java developers

Use `PixscapeEngine` to load scenes and `PixscapeAPI` to control gameplay. Compose actions with LibGDX interpolations, follow actors with the camera and draw in the world or before and after the HUD. A standalone `EventBus` handles deferred gameplay events. You can also add custom Artemis-ODB systems.

The Runtime prepares scene dependencies and assets listed in **Runtime Availability** before the scene reaches `READY`. Rendering uses texture arrays, culling and cached Tiled data. The main update and rendering paths reuse buffers to avoid per-frame allocations after warm-up.

The default **multipass renderer** supports multiple lights. The experimental **Forward** renderer supports one active light at a time. You can toggle normal maps for the entire scene.

## Requirements

- **JDK 21** and LibGDX 1.14.2. Desktop games require Java 21 or later.
- **Windows, Linux and macOS** with OpenGL 3 and LibGDX GL30 enabled.
- **Android** with OpenGL ES 3.0.
- **Web** with TeaVM and WebGL2.

## Get started

Export your project from [Pixscape Studio Free](https://pixscape.games/). Use Maven Central for Pixscape and JitPack for TextraTypist and RegExodus.

```gradle
repositories {
    mavenCentral()
    maven {
        url = uri('https://jitpack.io')
        content {
            includeVersion('com.github.tommyettinger', 'textratypist', '2.6.1')
            includeVersion('com.github.tommyettinger', 'regexodus', '0.1.22')
        }
    }
}
```

Add Runtime **0.5.0** to your game's `core/build.gradle`.

```gradle
dependencies {
    implementation "games.pixscape:pixscape-runtime:0.5.0"
}
```

For web builds, set `pixscapeRuntimeVersion=0.5.0` in `gradle.properties` and add `games.pixscape:pixscape-runtime-teavm:0.5.0` only to `:teavm`. See the [TeaVM setup](pixscape-runtime-teavm/INTEGRATION.md#extract-the-matching-convention) and [GWT migration notes](pixscape-runtime-teavm/INTEGRATION.md#migration-from-gwt).

[Read the documentation](https://pixscape.games/docs) for setup and gameplay examples. The [API support policy](RUNTIME_API_SUPPORT_POLICY.md) covers high-level APIs, expert integrations and internal code.

## License

[Apache License 2.0](LICENSE).
