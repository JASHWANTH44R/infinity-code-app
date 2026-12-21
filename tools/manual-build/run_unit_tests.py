#!/usr/bin/env python3
"""
Gradle-free unit-test runner for Infinity ICS.

Compiles app/src/test Kotlin/Java sources against the main classes produced
by build_apk.py plus test dependencies (JUnit4, AndroidX Test, coroutines-test,
Robolectric, org.json, Conscrypt), then runs each test class in its own JVM
with JUnitCore and reports exact pass/fail/skip counts.

Robolectric/AndroidX-instrumented-style tests (detected by source scan:
RobolectricTestRunner, AndroidJUnit4, ApplicationProvider, Compose test
rules, @Config) need the Robolectric android-all runtime + merged Android
resources. They are compiled but, by default, not run; pass --include-robolectric
to attempt them anyway (first run downloads android-all via Robolectric's
own resolver, which needs network from Java -- usually unavailable in this VM).

Examples:
  # Full: build main classes first (compile-only), then test
  python3 tools/manual-build/run_unit_tests.py --project ~/workspace/infinity-ics-app

  # Reuse an existing manual-build work dir (main classes already compiled)
  python3 tools/manual-build/run_unit_tests.py --project /tmp/ics-pipeline-src \
      --work ~/workspace/toolchain/ics-manual-build
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_apk as B  # noqa: E402

ROBOLECTRIC_MARKERS = (
    "RobolectricTestRunner", "org.robolectric", "AndroidJUnit4",
    "ApplicationProvider", "createComposeRule", "createAndroidComposeRule",
    "androidx.compose.ui.test", "@Config(",
)

RUNNER_JAVA = """
import org.junit.runner.JUnitCore;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
public class ManualTestRunner {
  public static void main(String[] args) throws Exception {
    int run = 0, failed = 0, ignored = 0;
    for (String cls : args) {
      try {
        Result r = JUnitCore.runClasses(Class.forName(cls));
        run += r.getRunCount(); failed += r.getFailureCount();
        ignored += r.getIgnoreCount();
        System.out.println("RESULT " + cls + " run=" + r.getRunCount()
            + " fail=" + r.getFailureCount() + " ignore=" + r.getIgnoreCount());
        for (Failure f : r.getFailures()) {
          String msg = String.valueOf(f.getMessage()).replaceAll("\\\\s+", " ");
          if (msg.length() > 300) msg = msg.substring(0, 300);
          System.out.println("FAILURE " + cls + " :: " + f.getTestHeader() + " :: " + msg);
        }
      } catch (Throwable t) {
        failed += 1;
        System.out.println("RESULT " + cls + " run=0 fail=1 ignore=0");
        System.out.println("FAILURE " + cls + " :: <class-load> :: " + t);
      }
    }
    System.out.println("TOTAL run=" + run + " fail=" + failed + " ignore=" + ignored);
    System.exit(failed == 0 ? 0 : 1);
  }
}
"""


def test_direct_deps(versions):
    v = lambda k, d: versions.get(k, d)
    return [
        ("androidx.compose.ui", "ui-test-junit4", None),
        ("androidx.test", "core", v("core", "1.6.1")),
        ("androidx.test.ext", "junit", v("junitVersion", "1.3.0")),
        ("junit", "junit", v("junit", "4.13.2")),
        ("org.jetbrains.kotlinx", "kotlinx-coroutines-test",
         v("kotlinxCoroutinesTest", "1.10.2")),
        ("org.robolectric", "robolectric", v("robolectric", "4.16.1")),
        ("org.json", "json", "20240303"),
        ("org.conscrypt", "conscrypt-openjdk-uber", "2.6.3"),
    ]


def ensure_main_classes(args):
    work = Path(args.work).expanduser()
    classes = work / "classes"
    report = work / "report.json"
    if args.main_classes:
        return Path(args.main_classes).expanduser(), None
    if classes.exists() and report.exists() and not args.rebuild_main:
        data = json.loads(report.read_text())
        if data.get("config", {}).get("project") == str(
                Path(args.project).expanduser().resolve()):
            print(f"reusing main classes from {classes} "
                  f"(pass --rebuild-main to recompile)", flush=True)
            return classes, data
    print("compiling main sources via build_apk.py --compile-only ...", flush=True)
    cmd = [sys.executable, str(Path(__file__).parent / "build_apk.py"),
           "--project", args.project, "--work", args.work,
           "--toolchain", args.toolchain, "--cache", args.cache,
           "--compile-only"]
    r = subprocess.run(cmd)
    if r.returncode != 0:
        raise SystemExit("main compile failed; see build_apk.py output above")
    return classes, json.loads(report.read_text()) if report.exists() else None


def main(argv=None):
    home = Path.home()
    p = argparse.ArgumentParser(description="Gradle-free JUnit4 unit tests for Infinity ICS")
    p.add_argument("--project", default=str(home / "workspace/infinity-ics-app"))
    p.add_argument("--work", default=str(home / "workspace/toolchain/ics-manual-build"))
    p.add_argument("--toolchain", default=os.environ.get(
        "ICS_TOOLCHAIN", str(home / "workspace/toolchain")))
    p.add_argument("--cache", default=str(home / "workspace/toolchain/aars"))
    p.add_argument("--main-classes", default=None,
                   help="pre-compiled main classes dir (skips build_apk compile)")
    p.add_argument("--rebuild-main", action="store_true")
    p.add_argument("--include-robolectric", action="store_true",
                   help="also run Robolectric/AndroidX tests (needs android-all)")
    p.add_argument("--filter", default=None, help="regex on test class name")
    p.add_argument("--timeout", type=int, default=180, help="per-class timeout (s)")
    p.add_argument("--jobs", type=int, default=4)
    args = p.parse_args(argv)

    started = time.time()
    project = Path(args.project).expanduser().resolve()
    work = Path(args.work).expanduser()
    test_work = work / "unit-tests"
    test_work.mkdir(parents=True, exist_ok=True)
    tc = B.Toolchain(args.toolchain)
    resolver = B.Resolver(args.cache)
    versions = B.read_versions(project)

    main_classes, build_report = ensure_main_classes(args)
    runtime_jars = []
    if build_report and build_report.get("compile_jars"):
        runtime_jars = [Path(p) for p in build_report["compile_jars"]
                        if Path(p).exists()]

    # Resolve runtime (if not reused) + test deps together so versions unify.
    managed = resolver.bom_managed(B.boms(versions))
    direct = B.direct_runtime_deps(versions) + test_direct_deps(versions)
    chosen = resolver.resolve(direct, managed)
    downloaded = resolver.download_all(chosen)
    print(f"[resolve] artifacts={len(chosen)} downloaded={len(downloaded)}", flush=True)

    jars = []  # resolved set below already includes runtime + test deps
    for (g, art), (v, path) in sorted(downloaded.items()):
        if (g, art) in B.NON_RUNTIME or art == "desugar_jdk_libs":
            continue
        if path.suffix == ".aar":
            lib = B.Library((g, art), v, path, test_work / "libs")
            jars.extend(lib.jars)
        else:
            jars.append(path)
    # For JVM tests keep desktop/jvm variants (Compose/Robolectric need them);
    # dedupe by class with android variants still preferred where both exist,
    # except test-only jars whose classes must not be shadowed.
    jars = [j for j in jars if "kotlin-compose-compiler" not in Path(j).name]
    # org.json (real) and Conscrypt must precede android.jar stubs at runtime;
    # they are ordinary jars here, android.jar is appended last below.
    test_jars, dup = B.dedupe_jars(jars, test_work / "jars")
    print(f"[dedupe] jars={len(test_jars)} duplicate_classes_stripped="
          f"{dup['duplicate_classes_stripped']}", flush=True)

    # Compose compiler plugin for test sources that use @Composable.
    plugin = resolver.download(
        "org.jetbrains.kotlin", "kotlin-compose-compiler-plugin-embeddable",
        versions.get("kotlin", "2.4.21"))

    _, stdlib = tc.kotlin_compiler_cp()
    test_src_root = project / "app/src/test/java"
    sources = sorted([p for p in test_src_root.rglob("*.kt")] +
                     [p for p in test_src_root.rglob("*.java")])
    compile_cp = [main_classes, stdlib] + test_jars + [tc.android_jar]
    test_classes = test_work / "classes"
    info = B.compile_sources(tc, sources, compile_cp, test_classes, test_work,
                             plugin, friend_paths=str(main_classes))
    print(f"[compile-tests] {info}", flush=True)

    # Classify test classes by their source file.
    robo_sources = set()
    for src in sources:
        text = src.read_text(errors="replace")
        if any(m in text for m in ROBOLECTRIC_MARKERS):
            robo_sources.add(src.stem)
    all_classes, helper_classes = [], []
    for class_file in sorted(test_classes.rglob("*Test.class")):
        if "$" in class_file.name:
            continue
        fqcn = str(class_file.relative_to(test_classes))[:-len(".class")] \
            .replace("/", ".")
        # Exclude helper/fixture classes that merely end in "Test" but declare
        # no @Test methods and no @RunWith (JUnit would report them as
        # initializationError failures).
        blob = class_file.read_bytes()
        if b"Lorg/junit/Test;" not in blob and b"Lorg/junit/runner/RunWith;" not in blob:
            helper_classes.append(fqcn)
            continue
        all_classes.append(fqcn)
    if helper_classes:
        print(f"[discover] excluded non-test helper classes: {helper_classes}",
              flush=True)
    if args.filter:
        all_classes = [c for c in all_classes if re.search(args.filter, c)]
    robo = [c for c in all_classes if c.rsplit(".", 1)[-1] in robo_sources]
    plain = [c for c in all_classes if c not in robo]
    to_run = all_classes if args.include_robolectric else plain
    skipped_classes = [] if args.include_robolectric else robo
    print(f"[discover] test_classes={len(all_classes)} plain={len(plain)} "
          f"robolectric={len(robo)} running={len(to_run)}", flush=True)

    # Compile the tiny JUnit runner.
    runner_src = test_work / "ManualTestRunner.java"
    runner_src.write_text(RUNNER_JAVA)
    junit_jar = next((j for j in test_jars if "junit-junit" in Path(j).name), None)
    hamcrest = next((j for j in test_jars if "hamcrest-core" in Path(j).name), None)
    B.run([str(tc.jdk / "bin" / "javac"), "-cp",
           ":".join(str(x) for x in [junit_jar, hamcrest] if x),
           "-d", str(test_work / "runner"), str(runner_src)], capture=True)

    runtime_cp = [test_work / "runner", test_classes, main_classes,
                  project / "app/src/test/resources",
                  project / "app/src/main/assets"] + test_jars + [tc.android_jar]
    cp_str = ":".join(str(p) for p in runtime_cp)

    def run_one(fqcn):
        cmd = [str(tc.java), "-Xmx1g", "-cp", cp_str, "ManualTestRunner", fqcn]
        try:
            r = subprocess.run(cmd, capture_output=True, text=True,
                               timeout=args.timeout, cwd=str(project))
            out = r.stdout + r.stderr
        except subprocess.TimeoutExpired as e:
            out = (e.stdout or b"").decode() if isinstance(e.stdout, bytes) else (e.stdout or "")
            out += f"\nRESULT {fqcn} run=0 fail=1 ignore=0\nFAILURE {fqcn} :: <timeout> :: exceeded {args.timeout}s"
        m = re.search(rf"RESULT {re.escape(fqcn)} run=(\d+) fail=(\d+) ignore=(\d+)", out)
        failures = [ln for ln in out.splitlines() if ln.startswith("FAILURE ")]
        if not m:
            tail = " | ".join(out.strip().splitlines()[-3:])[:300]
            return fqcn, 0, 1, 0, [f"FAILURE {fqcn} :: <runner> :: {tail}"]
        return fqcn, int(m.group(1)), int(m.group(2)), int(m.group(3)), failures

    results = []
    with ThreadPoolExecutor(max_workers=args.jobs) as ex:
        for res in ex.map(run_one, to_run):
            results.append(res)
            fqcn, run_n, fail_n, ign_n, _ = res
            print(f"  {'PASS' if fail_n == 0 else 'FAIL'} {fqcn} "
                  f"run={run_n} fail={fail_n} ignore={ign_n}", flush=True)

    total_run = sum(r[1] for r in results)
    total_fail = sum(r[2] for r in results)
    total_ignore = sum(r[3] for r in results)
    summary = {
        "test_classes_discovered": len(all_classes),
        "helper_classes_excluded": helper_classes,
        "classes_run": len(to_run),
        "classes_skipped_robolectric": len(skipped_classes),
        "skipped_robolectric_classes": skipped_classes,
        "tests_run": total_run,
        "tests_passed": total_run - total_fail,
        "tests_failed": total_fail,
        "tests_ignored": total_ignore,
        "failures": [f for r in results for f in r[4]],
        "elapsed_s": round(time.time() - started, 1),
    }
    (test_work / "summary.json").write_text(json.dumps(summary, indent=2))
    print("\n=== UNIT TESTS ===")
    print(f"classes: {len(to_run)} run, {len(skipped_classes)} skipped (Robolectric)")
    print(f"tests:   {total_run} run, {total_run - total_fail} passed, "
          f"{total_fail} failed, {total_ignore} ignored "
          f"({summary['elapsed_s']}s)")
    for f in summary["failures"][:40]:
        print(" ", f)
    print(f"summary: {test_work}/summary.json")
    return 1 if total_fail else 0


if __name__ == "__main__":
    sys.exit(main())
