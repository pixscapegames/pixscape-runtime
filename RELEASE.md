# Preparing the Runtime publications

Run the repository wrapper on JDK 21. The root and `:pixscape-runtime-teavm`
publish separate `mavenJava` components under `games.pixscape` with the same
`appVersion`. Both binaries target Java 21. The shared `javaVersion` property
sets the toolchain, release, Gradle variants and compiler release in the POM.
Desktop consumers need a Java 21 or newer runtime.

## Local development

```powershell
.\gradlew.bat --no-parallel --max-workers=1 publishToMavenLocal
```

This installs both modules without requiring GPG. After changing the Runtime,
repeat this command and refresh the consumer with `--refresh-dependencies`.
Use the [Web integration guide](pixscape-runtime-teavm/INTEGRATION.md) to
resolve the version, extract the convention and check the classpaths.

For an isolated test, pass `"-Dmaven.repo.local=$testRepo"` with an absolute,
empty directory to both the publisher and the local consumer. Maven Local
metadata belongs in that directory. Never upload it.

## Signed distribution

Choose an unused release version and set `$releaseVersion` in PowerShell.
Prepare the dependencies and wrapper distribution ahead of time. Configure
the release signing key for the GnuPG command line and check its fingerprint.
Keep private keys and credentials outside the project. From a fresh build
directory, run the following command.

```powershell
.\gradlew.bat --offline --no-parallel --max-workers=1 "-PappVersion=$releaseVersion" centralBundleZip
```

The override applies to this invocation. The task rejects SNAPSHOT versions.
The existing `publishMavenJavaPublicationToCentralBundleRepository` task
selector still writes both signed publications under `build/central-bundle/`
when requested without a project prefix. The ZIP task already depends on
both publications. Run it directly. Preserve previous outputs elsewhere or
use a fresh working copy before repeating a version, including after a
partial failure. Never disable signing for a release. Combining a Central
task with local publication also requires signing.

Inspect `build/distributions/pixscape-runtime-<version>-central.zip`.
Under `games/pixscape/`, each of `pixscape-runtime` and
`pixscape-runtime-teavm` must contain just the chosen version. Each directory
contains a POM, Gradle module metadata, binary, sources and Javadoc JARs.
The ZIP includes detached signatures and MD5, SHA-1, SHA-256 and SHA-512
checksums for these ten files. Repository metadata stays outside the ZIP.

Extract to an empty directory. Verify checksums and every detached signature
against the expected public fingerprint. Resolve both modules from the
extracted repository with Gradle metadata and with POM metadata alone.
Check the published variants, Javadoc, services and classpaths as described
in the guide. Discard any ZIP made with a test key before a real release.

These tasks only write local files. Before a separate manual release, check
the [Central requirements](https://central.sonatype.org/publish/requirements/),
the public signing key, namespace access, availability of dependencies and
the [Portal upload format](https://central.sonatype.org/publish/publish-portal-upload/).
Only announce a version after both coordinates are available.
