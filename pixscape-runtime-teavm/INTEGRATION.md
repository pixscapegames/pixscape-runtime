# TeaVM on WebGL2

Use JDK 21, the supplied Gradle wrapper, gdx-teavm 1.7.1 and TeaVM 0.17.1. Both Runtime
JARs require Java 21 (class file version 65). The game lives in `:core`. Keep Desktop and Android
on the common Runtime. Only `:teavm` needs the optional Web JAR.

## Maven Local

From the Runtime root, publish the common and Web modules with a single
command. Run it again after changing the Runtime.

```powershell
.\gradlew.bat --no-parallel --max-workers=1 publishToMavenLocal
```

Both publications use the same development version from `appVersion`.
This snapshot is for Maven Local. It is not a Maven Central release. The local task needs no signing key.
Use the value of `appVersion` from the Runtime's `gradle.properties`. For a new game, set
`pixscapeRuntimeVersion=0.5.0-SNAPSHOT` in `gradle.properties` and configure
the repositories in `settings.gradle`. The filter restricts Maven Local to the two Pixscape coordinates. An existing game can use the same repository filter in
its project repositories instead.

```groovy
pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.PREFER_SETTINGS
    repositories {
        exclusiveContent {
            forRepository { mavenLocal() }
            filter {
                includeModule('games.pixscape', 'pixscape-runtime')
                includeModule('games.pixscape', 'pixscape-runtime-teavm')
            }
        }
        mavenCentral()
        maven {
            url = uri('https://jitpack.io')
            content {
                includeVersion('com.github.tommyettinger', 'textratypist', '2.6.1')
                includeVersion('com.github.tommyettinger', 'regexodus', '0.1.22')
            }
        }
    }
}
if (!providers.gradleProperty('bootstrap').isPresent()) {
    include 'core', 'teavm'
}
```

The versions used here require JitPack for TextraTypist 2.6.1 and Regexodus
0.1.22. Keep the two-module filter. Maven Central alone does not supply these
coordinates. No Web compiler dependency belongs in the shared game module.

## Extract the matching convention

Add this task to the game root `build.gradle`. It resolves only the configured
Web JAR and checks the selected coordinate before replacing the copied script.
The root build must not reference omitted game projects during bootstrap.

```groovy
def webConvention = configurations.create('webConvention') {
    canBeConsumed = false
    transitive = false
}
dependencies {
    add('webConvention', "games.pixscape:pixscape-runtime-teavm:$pixscapeRuntimeVersion")
}
tasks.register('extractWebConvention') {
    doLast {
        def jar = webConvention.singleFile
        def id = webConvention.incoming.artifacts.artifacts.first().id.componentIdentifier
        def expected = "games.pixscape:pixscape-runtime-teavm:$pixscapeRuntimeVersion"
        if (!(id instanceof ModuleComponentIdentifier) || id.displayName != expected.toString()) {
            throw new GradleException("Expected $expected, found $id")
        }
        def path = 'gradle/pixscape-teavm.gradle'
        def script = zipTree(jar).matching { include path }.singleFile
        def target = rootProject.file(path)
        target.parentFile.mkdirs()
        target.bytes = script.bytes
        logger.lifecycle("Extracted $path from $id ($jar)")
    }
}
```

Run the following command from the game after the first publication and
whenever you change the version or republish a snapshot. Use a separate
invocation for the build so Gradle reads the updated convention. Keep the
copy unmodified. Keep game-specific settings in the Web build.

```powershell
.\gradlew.bat --no-parallel --max-workers=1 --refresh-dependencies -Pbootstrap extractWebConvention
```

## Configure the game

In `core/build.gradle`, expose the common Runtime to the launcher. Ordinary
component libraries can be added here with `implementation`.

```groovy
plugins { id 'java-library' }
dependencies {
    api "games.pixscape:pixscape-runtime:$pixscapeRuntimeVersion"
}
```

In `teavm/build.gradle`, compile the launcher only. Keep the global
exclusion within this project so it also covers the path through `:core`.
The Web module supplies the non-transitive `gdx-box2d-gwt` binary.

```groovy
plugins {
    id 'java'
    id 'com.github.xpenatan.gdx-teavm' version '1.7.1'
}
configurations.configureEach {
    exclude group: 'com.badlogicgames.gdx', module: 'gdx-box2d'
}
dependencies {
    implementation project(':core')
    implementation "games.pixscape:pixscape-runtime-teavm:$pixscapeRuntimeVersion"
}
gdxTeaVM {
    assets(rootProject.file('assets').absolutePath)
    webDefaults {
        mainClass = 'game.Launcher'
        obfuscated = false
    }
    js { }
    wasm { }
}
apply from: rootProject.file('gradle/pixscape-teavm.gradle')
```

Configure all Java modules in the root build. Gradle derives the JVM
attributes from the real compilation target.

```groovy
subprojects {
    plugins.withType(JavaPlugin) {
        java.toolchain.languageVersion = JavaLanguageVersion.of(21)
        tasks.withType(JavaCompile).configureEach {
            options.release = 21
        }
    }
}
```

### Named TeaVM targets

With gdx-teavm 1.7.1, the convention wires both default generators and
the compiler tasks for named targets such as `js("release")` and
`wasm("release")`. Each release build runs `discoverArtemis` even on a
fresh checkout. No development build is required. After a Runtime update
or snapshot republication, re-extract the convention from the resolved
Web JAR as shown above, then start a separate Gradle invocation.

On Windows, long compiler command lines can cause CreateProcess error 206.
If needed, put this setting inside the existing `gdxTeaVM` block in
`teavm/build.gradle`. The plugin can override an earlier task-level
`configureEach` setting when it configures named targets.

```groovy
webDefaults {
    if (System.getProperty('os.name').startsWith('Windows')) {
        outOfProcess.set(false)
    }
}
```

## Check a distribution in isolation

The example snapshot is for development. For a signed test distribution,
follow the [release instructions](../RELEASE.md). Extract the ZIP to an empty
directory next to the game named `repository`. Set `pixscapeRuntimeVersion`
to the exact version in the archive. Replace the local `exclusiveContent` block
with the following block, leaving Central and filtered JitPack available for
external dependencies. Use a fresh Gradle user home without init scripts.

```groovy
exclusiveContent {
    forRepository {
        maven {
            url = uri('../repository')
            if (providers.gradleProperty('pomOnly').isPresent()) {
                metadataSources {
                    mavenPom()
                    ignoreGradleMetadataRedirection()
                }
            }
        }
    }
    filter {
        includeModule('games.pixscape', 'pixscape-runtime')
        includeModule('games.pixscape', 'pixscape-runtime-teavm')
    }
}
```

Extract the convention as above. Inspect both graphs, then repeat with
`-PpomOnly` to check Maven metadata independently.

```powershell
.\gradlew.bat :core:dependencies :teavm:dependencies --configuration runtimeClasspath
.\gradlew.bat -PpomOnly :core:dependencies :teavm:dependencies --configuration runtimeClasspath
```

Check the versions and SHA-256 digests of the resolved JARs against the
archive. The Web module depends on the matching common Runtime, excludes
native Box2D on that edge and supplies non-transitive `gdx-box2d-gwt:1.14.2`
and ASM Tree 9.9 at runtime. The Web project exclusion also covers `:core`.
The plugin supplies gdx-teavm 1.7.1 and the TeaVM 0.17.1 compiler APIs.
Keep both out of Desktop and Android. The common Runtime has no Web dependency.

Only switch the two Pixscape coordinates to Maven Central after confirming
both are available there at the intended release version. Remove local
repository overrides for that public distribution and refresh the convention.

## Reflection and incremental builds

The convention runs `discoverArtemis` before each generator. ASM reads
bytecode from the launcher, game projects and dependency JARs without
loading game classes. Keep each class in one place. Duplicate scanned
classes fail discovery. The task reads `runtime-preserved.txt` from the
single resolved Web JAR and regenerates `teavm/build/discovery/`. Inspect
`kept.txt` and `reasons.tsv` after adding or removing Java types. Rebuild
normally without cleaning. Keep all service entries from the Web JAR.

* `runtime-preserved.txt` keeps specific classes reachable. `RuntimeRules`
  separately grants lookup, no-argument construction and instance field
  access for the standard serialized models. These include scene and
  effect data, `PropertySet`, `TileDefinitionData`, HUD images and progress
  bars, the nested `GameObjectAsset` records and their LibGDX collections.
  The Runtime reads the tileset profile container directly. Games using
  the standard formats need no extra policy, service or prefab class list.
  Keep any rules for game-specific data that discovery cannot reach.
  The Web substitution handles the depth write mask.
* `ArtemisRules` uses the declaring class of a private or inherited mapper,
  World, recognized system or explicitly wired field. Static, final,
  synthetic and `@SkipWire` fields are excluded from injection.
* Components, mapper type arguments and nested models reached via field
  descriptors and generic signatures receive lookup by name, no-argument
  construction and JSON field access. JSON skips static, transient and
  synthetic fields. A field marked `@SkipWire` can still be serialized.
* An arbitrary model reached only through a string, erased type or
  polymorphic value may have no discoverable link. Add
  `pixscapeJsonModels=game.SaveData,game.OtherData` to the game's
  `gradle.properties` for specific models in scanned inputs. Use JVM binary
  names, including `$` for nested classes. Unknown names fail discovery.
  The same JSON rules apply recursively. For reachability alone,
  `preservedClasses.add('game.Type')` inside `webDefaults` is additive.
  It grants no reflective methods. Custom method access, constructors with
  arguments and additional engine model grants require a separate policy.

### WasmGC compiler workaround

TeaVM 0.17.1 can dereference a missing generic type in
`ReflectionMetadataGenerator.generateFieldReflection` for an annotated
field. The convention checks the generator and the single
`teavm-core-0.17.1.jar` on its classpath. The compiler service also checks
the WasmGC platform tag. Only reflected fields with runtime-visible
annotations and no signature are listed in `annotated.txt`. `FieldTypes`
supplies their raw types in the compiler model, including primitives and
arrays. It leaves JVM bytecode, annotations, existing generic types and
the JavaScript path unchanged. This uses TeaVM compiler internals.
Recheck the service API on upgrades. To test without the workaround run
`./gradlew :teavm:generateWasmGC -PpixscapeWasmFieldTypes=false --stacktrace`.

## Build and launch

Keep `pixscape-project/` and the `shaders/` tree extracted from the resolved
common Runtime JAR under the asset root.
Request GL30 with `WebApplicationConfiguration.useGL30 = true` and set
`canvasID` to the actual canvas ID. Set up a world camera, call
`loadProject(Gdx.files.internal(""))`, resize, call `beginLoadScene` and
update the handle until ready. Check failure before drawing. Call
`engine.update(delta)` and `engine.render()` once per frame and dispose
the engine on shutdown. External draws must establish their own program
and texture state.

```powershell
.\gradlew.bat :teavm:gdx_teavm_web_js_build :teavm:gdx_teavm_web_wasm_build
```

After a successful build, serve `teavm/build/dist/js/webapp` or
`teavm/build/dist/wasm/webapp` over HTTP. Serve Wasm as
`application/wasm` and use a browser with WasmGC support.

## Platform compatibility

Keep the non-transitive `gdx-box2d-gwt` binary on the TeaVM classpath.
It supplies a Java implementation backed by JBox2D, independent of the
GWT compiler. Desktop and Android keep native Box2D. Fixed steps alone
do not guarantee bit-identical physics across these implementations.
JavaScript rounding can also change the timing of gameplay events.
Check deterministic replays on each target before relying on them.

### Migration from GWT

This is a breaking change for GWT consumers. The common Runtime no longer
ships `PixscapeRuntime.gwt.xml` or GWT super-source replacements. Both
Maven modules still publish source and Javadoc JARs. The sources JAR alone
cannot restore GWT compilation.

Move the browser launcher to `:teavm` using the setup above. Replace GWT
module inheritance, source classifiers and the compiler plugin with the
versioned Web module and its matching Gradle convention. Load the common
Runtime shaders from the published JAR. Keep desktop and mobile launchers
on the common module. Serve the resulting webapp over HTTP.

### Migrating the Java baseline

Both libraries now require Java 21. Older JVMs cannot load their class files.
Upgrade the build toolchain and the desktop runtime, including any bundled
JRE. Rebuild consumers against both matching artifacts. The Gradle variants
advertise JVM 21 and the POM declares `maven.compiler.release` 21.

Android still targets devices from API 21. Set the Android Java toolchain
and both `compileOptions` compatibility levels to 21, keep core library
desugaring enabled and use the Android boot classpath supplied by AGP.
Language support does not make every JDK library method available. Avoid
`List.getFirst()` and `List.reversed()` on this baseline. Check the resulting
DEX when introducing new shared Java APIs. TeaVM also supplies its own
class library, so verify library calls on both browser targets.
