# TeaVM on WebGL2

Use JDK 21, Gradle 9.6.1, gdx-teavm 1.7.1 and TeaVM 0.17.1. Both Runtime
JARs target Java 8. The game lives in `:core`. Keep Desktop, Android and
GWT on the common Runtime. Only `:teavm` needs the optional Web JAR.

## Install the convention

Copy `pixscape-runtime-teavm/src/main/resources/gradle/pixscape-teavm.gradle`
to `gradle/pixscape-teavm.gradle` in the game root. The same file ships in
the Web JAR. From the game root, extract it with
`jar xf libs/pixscape-runtime-teavm-0.2.6-SNAPSHOT.jar gradle/pixscape-teavm.gradle`.
Keep this copy in sync with the Web JAR. Apply it once at the bottom of the
Web build as shown below. No game service or component list is required.

## Local checkout example

In `settings.gradle`, adjust the two paths to the Runtime checkout. Reuse
the Runtime version properties from its `gradle.properties`. Keep an existing
JitPack declaration if the game already has one. This standalone example
restricts JitPack to the two dependencies that need it.

```groovy
pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.PREFER_SETTINGS
    repositories {
        mavenCentral()
        maven {
            url = uri('https://jitpack.io')
            content {
                includeModule('com.github.tommyettinger', 'textratypist')
                includeModule('com.github.tommyettinger', 'regexodus')
            }
        }
    }
}
include 'core', 'teavm', 'pixscape-runtime', 'pixscape-runtime:pixscape-runtime-teavm'
project(':pixscape-runtime').projectDir = file('../../pixscape-runtime')
project(':pixscape-runtime:pixscape-runtime-teavm').projectDir = file('../../pixscape-runtime/pixscape-runtime-teavm')
```

In `core/build.gradle`, expose the common Runtime to the launcher. Ordinary
component libraries can be added here with `implementation`.

```groovy
plugins { id 'java-library' }
dependencies {
    api project(':pixscape-runtime')
}
```

In `teavm/build.gradle`, compile the launcher only. Keep the global
exclusion within this project so it also covers the path through `:core`.
The Web module supplies the non-transitive Box2D GWT binary.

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
    implementation project(':pixscape-runtime:pixscape-runtime-teavm')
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

When targeting Java 8 in the game, resolve the Web compiler dependencies
with JVM 21 attributes. The following root build configuration was used
for the Java projects in the example.

```groovy
subprojects {
    plugins.withType(JavaPlugin) {
        java.toolchain.languageVersion = JavaLanguageVersion.of(21)
        tasks.named('compileJava') { options.release = 8 }
        if (name != 'pixscape-runtime') {
            java.disableAutoTargetJvm()
            configurations.configureEach {
                if (name.endsWith('Classpath')) {
                    attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21)
                }
            }
        }
    }
}
```

On Windows, long compiler command lines can cause CreateProcess error 206.
Only if needed, add the following workaround to `teavm/build.gradle`.

```groovy
tasks.matching { it.name in ['generateJavaScript', 'generateWasmGC'] }.configureEach {
    outOfProcess.set(false)
}
```

## Standalone JAR example

Keep the repositories, game and launcher above. Include only game projects
in settings. Put both JARs in `libs/` and extract the convention. File
dependencies carry no transitive dependency metadata. Replace the Runtime
project dependency in `:core` with these lines inside `dependencies`.

```groovy
api files('../libs/pixscape-runtime-0.2.6-SNAPSHOT.jar')
api 'com.badlogicgames.gdx:gdx:1.14.2'
api 'com.badlogicgames.gdx:gdx-ai:1.8.2'
api 'com.badlogicgames.gdx:gdx-box2d:1.14.2'
api 'net.onedaybeard.artemis:artemis-odb:2.3.0'
api 'net.onedaybeard.artemis:artemis-odb-serializer-json-libgdx:2.3.0'
api 'com.github.tommyettinger:textratypist:2.6.1'
```

In `:teavm`, keep `implementation project(':core')` and the Web exclusion.
Replace the Web project dependency with these lines.

```groovy
implementation files('../libs/pixscape-runtime-teavm-0.2.6-SNAPSHOT.jar')
implementation 'org.ow2.asm:asm-tree:9.9'
implementation('com.badlogicgames.gdx:gdx-box2d-gwt:1.14.2') { transitive = false }
```

This distribution uses local files. It requires no engine checkout or
Maven Local installation. The Web module has no Maven publication.

## Reflection and incremental builds

The convention runs `discoverArtemis` before each generator. ASM reads
bytecode from the launcher, game projects and dependency JARs without
loading game classes. Keep each class in one place. Duplicate scanned
classes fail discovery. The task reads `runtime-preserved.txt` from the
single resolved Web JAR and regenerates `teavm/build/discovery/`. Inspect
`kept.txt` and `reasons.tsv` after adding or removing Java types. Rebuild
normally without cleaning. Keep all service entries from the Web JAR.

* `RuntimeRules` covers the standard World, sprite and light data and the
  supported HUD types. The Web substitution handles the depth write mask.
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

Keep `pixscape-project/` and Runtime `shaders/` under the asset root.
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
