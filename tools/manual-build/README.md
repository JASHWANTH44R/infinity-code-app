# Manual build pipeline (no Gradle)

Gradle cannot run in the Muse VM: Java TCP loopback is denied, so the Gradle
daemon client cannot connect. `build_apk.py` reproduces the parts of an AGP
**debug** build needed for a runnable APK, using only the toolchain already on
disk (`~/workspace/toolchain`: JDK 21, Gradle's embeddable Kotlin compiler,
Android SDK platform 37 / build-tools 37.0.0) plus Python + curl/urllib for
dependency downloads (Java networking does not work in the VM; Python's does,
through the proxy).

## Build an APK

```bash
python3 tools/manual-build/build_apk.py \
    --project ~/workspace/infinity-ics-app \
    --out /tmp/infinity-ics-debug.apk
```

Defaults: `applicationId=com.infinityics.app`, namespace `com.infinitycode`,
`versionCode=1`, `versionName=1.0.0`, `minSdk=24`, `targetSdk=36`. Override
with `--application-id`, `--namespace`, `--version-code`, `--version-name`,
`--min-sdk`, `--target-sdk`. Other flags: `--work` (scratch dir, default
`~/workspace/toolchain/ics-manual-build` (the VM's /tmp is a 512 MB tmpfs, too small for a full build)), `--cache` (artifact cache, default
`~/workspace/toolchain/aars` — **outside the project, never commit these
binaries**), `--keystore` (default `~/workspace/toolchain/ics-debug.keystore`,
generated on first run with the standard `androiddebugkey`/`android`
credentials), `--toolchain`, `--skip-ksp`, `--compile-only`.

The script never edits app sources. A machine-readable report (warnings,
dropped manifest entries, duplicate-class handling, dex info, KSP outcome)
is written to `<work>/report.json`; logs (`ksp.log`, `kotlinc-*.log`,
`aapt2-link.log`, `d8.log`, `badging.txt`, `apksigner-verify.txt`) sit next
to it.

## What it does

1. **Resolve/download** — direct dependencies mirror `app/build.gradle.kts`
   (implementation + debugImplementation; versions read from
   `gradle/libs.versions.toml`), BOMs (Compose, Firebase, Sora) seed managed
   versions. Transitives come from Gradle module metadata when present
   (exactly one variant chosen: android runtime > standard-jvm runtime > api;
   desktop/native/js variants are never selected) and from POMs otherwise.
   Highest version wins. AARs are kept whole in the cache and extracted to the
   work dir preserving `res/`, `AndroidManifest.xml`, `assets/`, `jni/`,
   `R.txt`, `classes.jar` and `libs/*.jar`.
2. **Manifest merge** — Python XML merge: permissions/features/queries
   de-duplicated, application children de-duplicated by `android:name` with
   child merging (meta-data/intent-filters — required for
   `androidx.startup.InitializationProvider`), `${applicationId}` and other
   placeholders substituted, relative class names expanded against each
   library's package, `tools:node="remove"/"replace"` honoured for common
   cases, app attributes win. Anything dropped is reported. Debug semantics:
   `android:debuggable="true"`, `android:extractNativeLibs="true"` (legacy
   JNI packaging so PRoot can `execve()` from `nativeLibraryDir`).
3. **Resources** — `aapt2 compile` per res dir (app + libraries), then
   `aapt2 link` against platform-37 `android.jar` with `-R` overlay semantics
   (libraries first, app last, so app resources win), `--custom-package`
   for the namespace, `--extra-packages` for every library package,
   `--non-final-ids`. Produces binary manifest, `resources.arsc`, compiled
   `res/`, and `R.java` for app + libraries.
4. **BuildConfig + Room KSP** — `BuildConfig.java` is generated in the
   namespace with `APPLICATION_ID`, `VERSION_CODE/NAME`, `DEBUG=true`,
   `FIRESTORE_PROJECT_ID`, `PUSH_FCM_SUPPORTED=true`, and
   `SUPABASE_URL`/`SUPABASE_PUBLISHABLE_KEY` taken from `SUPABASE_URL` /
   `SUPABASE_PUBLISHABLE_KEY` env vars or the public defaults in
   `app/build.gradle.kts`. Room codegen runs standalone via KSP 2.3.14:
   `com.google.devtools.ksp.cmdline.KSPJvmMain` from
   `symbol-processing-aa-embeddable` (+ `symbol-processing-common-deps`,
   `symbol-processing-api`) with `androidx.room:room-compiler:2.7.1` as the
   processor. If KSP fails, the build continues **without** the generated
   `InfinityDatabase_Impl`/DAO impls and reports the exact error — Room-backed
   screens would then crash at runtime on first `InfinityDatabase.getInstance()`.
5. **Compile** — embeddable Kotlin compiler 2.4.21 + Compose compiler plugin,
   `-jvm-target 17`, same opt-ins as `toolchain/compile_main.sh`, classpath =
   de-duplicated dependency jars + `android.jar`, followed by `javac` for the
   Java sources (kotlinc does not emit bytecode for them: vendored Termux
   view, generated `R.java`, `BuildConfig.java`). Duplicate classes across
   jars (android vs jvm variants, repackaged jars, …) are stripped
   first/highest-priority-wins and reported.
6. **Dex** — `d8` over app classes + dependency jars (test-only, desktop and
   jvm-stub variants excluded), multidex output. Core-library desugaring uses
   `desugar_jdk_libs` 2.1.5 (`--desugared-lib` config from
   `desugar_jdk_libs_configuration`) at `--min-api <minSdk>`; if that fails it
   retries `--min-api 26` without desugaring and reports the downgrade.
7. **Package/sign** — binary manifest + `resources.arsc` (stored
   uncompressed) + `classes*.dex` + assets (app wins) + `lib/<abi>/*.so`
   (app `arm64-v8a`/`armeabi-v7a`, debug `x86_64`, library `jni/`; stored
   uncompressed) + merged `META-INF/services/*` and other jar resources
   (incl. Kotlin module metadata). Then `zipalign -p 4`, `apksigner sign`
   with the local debug keystore, `apksigner verify --print-certs`, and
   `aapt2 dump badging`.

## Run unit tests

```bash
python3 tools/manual-build/run_unit_tests.py \
    --project ~/workspace/infinity-ics-app
# reuse an existing manual-build work dir (main classes already compiled):
python3 tools/manual-build/run_unit_tests.py \
    --project /tmp/ics-pipeline-src --work ~/workspace/toolchain/ics-manual-build
```

Compiles `app/src/test` against the main classes + test dependencies and runs
each test class in its own JVM via JUnit4, printing exact run/pass/fail/ignore
counts and writing `<work>/unit-tests/summary.json`. Robolectric/AndroidX
tests (detected by source scan) are compiled but skipped by default — they
need Robolectric's `android-all` runtime, which Robolectric downloads from
Java (networking that does not work in this VM). `--include-robolectric`
attempts them anyway. Other flags: `--filter <regex>`, `--timeout`,
`--jobs`, `--rebuild-main`, `--main-classes`.

## Known differences from a Gradle/AGP build

- Debug only: no R8/minification, no resource shrinking, no ABI splits,
  no Play/F-Droid flavors, no `google-services.json` processing (Firebase
  Messaging is included; without google-services config, FCM registration
  will fail at runtime exactly as in a flavorless Gradle debug build).
- Manifest merging implements the common cases, not the full AGP merger
  (e.g. no `tools:selector`, no attribute-level `tools:replace` lists beyond
  whole-element replace). Dropped entries are listed in the report.
- Resource linking uses aapt2 overlay semantics rather than AGP's resource
  merger; identical-name resources resolve app > library, but AGP's
  "duplicate value" errors become silent overrides.
- Dependency resolution is a simplified Gradle: no capability/conflict
  resolution beyond highest-version-wins, no variant attributes beyond
  usage/environment/platform-type. Duplicate classes are stripped and
  reported instead of failing the build.
- The debug keystore is local to this VM; APKs signed with it will not
  update-install over builds signed with any other key.
