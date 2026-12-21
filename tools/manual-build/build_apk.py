#!/usr/bin/env python3
"""
Manual (Gradle-free) debug APK pipeline for Infinity ICS.

Why this exists: Gradle cannot run in the Muse VM (Java TCP loopback is
denied, so the Gradle daemon client cannot connect). This script reproduces
the parts of an AGP debug build that matter for a runnable APK:

  1. Resolve + download AAR/JAR dependencies (Maven POM + Gradle module
     metadata, BOMs, android-variant preference). Artifacts are cached
     OUTSIDE the project (default ~/workspace/toolchain/aars).
  2. Merge library AndroidManifest.xml files into the app manifest.
  3. aapt2 compile + link resources (app resources win), generating R.java
     for the app namespace and every library package (--non-final-ids).
  4. Generate BuildConfig.java; run Room codegen with standalone KSP
     (com.google.devtools.ksp.cmdline.KSPJvmMain from
     symbol-processing-aa-embeddable) when possible.
  5. Compile Kotlin/Java sources with the embeddable Kotlin compiler +
     Compose compiler plugin (same flags as toolchain/compile_main.sh).
  6. Dex with d8 (multidex; core-library desugaring via desugar_jdk_libs
     when available, otherwise --min-api is raised and reported).
  7. Package assets/jniLibs/META-INF services, zipalign, sign with a local
     debug keystore kept outside the project, verify with apksigner and
     aapt2 dump badging.

Nothing here edits app sources. All scratch state lives under --work
(default ~/workspace/toolchain/ics-manual-build; /tmp is a small tmpfs)
and the artifact cache.

Example:
  python3 tools/manual-build/build_apk.py \
      --project ~/workspace/infinity-ics-app \
      --out /tmp/infinity-ics-debug.apk
"""
import argparse
import copy
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
import zipfile
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

REPOS = [
    "https://dl.google.com/dl/android/maven2",
    "https://repo.maven.apache.org/maven2",
    "https://jitpack.io",
]
ANDROID_NS = "http://schemas.android.com/apk/res/android"
TOOLS_NS = "http://schemas.android.com/tools"
ET.register_namespace("android", ANDROID_NS)
ET.register_namespace("tools", TOOLS_NS)


def a(name):
    return f"{{{ANDROID_NS}}}{name}"


class Report:
    def __init__(self):
        self.data = {"warnings": [], "steps": {}}

    def warn(self, msg):
        self.data["warnings"].append(msg)
        print(f"  ! {msg}", flush=True)

    def step(self, name, **kw):
        self.data["steps"][name] = kw
        print(f"[{name}] " + " ".join(f"{k}={v}" for k, v in kw.items()), flush=True)


REPORT = Report()


def run(cmd, *, check=True, capture=False, env_extra=None, timeout=None, quiet=False):
    cmd = [str(c) for c in cmd]
    if not quiet:
        shown = [c if len(c) <= 110 else c[:107] + "..." for c in cmd[:10]]
        print("+ " + " ".join(shown) + (" ..." if len(cmd) > 10 else ""), flush=True)
    env = dict(os.environ)
    if env_extra:
        env.update(env_extra)
    r = subprocess.run(cmd, capture_output=capture, text=True, env=env, timeout=timeout)
    if check and r.returncode != 0:
        out = (r.stdout or "") + (r.stderr or "") if capture else ""
        raise SystemExit(f"command failed ({r.returncode}): {' '.join(cmd)}\n{out[-4000:]}")
    return r


# --------------------------------------------------------------------------
# Toolchain discovery
# --------------------------------------------------------------------------
class Toolchain:
    def __init__(self, root):
        self.root = Path(root).expanduser()
        jdks = sorted(self.root.glob("jdk-*"))
        self.jdk = jdks[-1] if jdks else Path(os.environ.get("JAVA_HOME", ""))
        self.java = self.jdk / "bin" / "java"
        self.keytool = self.jdk / "bin" / "keytool"
        gradles = sorted(self.root.glob("gradle-*/lib"))
        self.gradle_lib = gradles[-1] if gradles else None
        sdk = self.root / "android-sdk"
        bts = sorted((sdk / "build-tools").glob("*")) if (sdk / "build-tools").exists() else []
        self.build_tools = bts[-1] if bts else None
        plats = sorted((sdk / "platforms").glob("android-*")) if (sdk / "platforms").exists() else []
        # Prefer android-37 (Sora Editor is published against API 37).
        self.platform = next((p for p in plats if p.name == "android-37"), plats[-1] if plats else None)
        self.android_jar = self.platform / "android.jar" if self.platform else None
        for label, p in [("java", self.java), ("build-tools", self.build_tools),
                         ("android.jar", self.android_jar), ("gradle lib", self.gradle_lib)]:
            if not p or not Path(p).exists():
                raise SystemExit(f"toolchain missing {label}: {p} (root={self.root})")

    def tool(self, name):
        return self.build_tools / name

    def kotlin_compiler_cp(self):
        g = self.gradle_lib
        jars = sorted(g.glob("kotlin-compiler-embeddable-*-min.jar")) or \
            sorted(g.glob("kotlin-compiler-embeddable-*.jar"))
        stdlib = sorted(g.glob("kotlin-stdlib-*.jar"))
        coroutines = sorted(g.glob("kotlinx-coroutines-core-jvm-*.jar"))
        annotations = sorted(g.glob("annotations-*.jar"))
        parts = [jars[-1], stdlib[-1]] + coroutines[-1:] + annotations[-1:]
        return ":".join(str(p) for p in parts), stdlib[-1]


# --------------------------------------------------------------------------
# Dependency resolution (POM + Gradle module metadata)
# --------------------------------------------------------------------------
class Resolver:
    def __init__(self, cache_dir):
        self.cache = Path(cache_dir).expanduser()
        self.cache.mkdir(parents=True, exist_ok=True)
        self.meta_cache = self.cache / ".meta"
        self.meta_cache.mkdir(exist_ok=True)
        self._mem = {}

    def _meta_path(self, url):
        return self.meta_cache / hashlib.sha256(url.encode()).hexdigest()

    def fetch(self, url, big=False):
        if url in self._mem:
            return self._mem[url]
        mp = self._meta_path(url)
        if not big and mp.exists():
            data = mp.read_bytes() or None
            self._mem[url] = data
            return data
        data = None
        for _ in range(3):
            try:
                req = urllib.request.Request(url, headers={"User-Agent": "curl/8"})
                with urllib.request.urlopen(req, timeout=60) as resp:
                    data = resp.read()
                break
            except Exception:
                data = None
                time.sleep(1)
        if data is None:  # curl fallback (proxy quirks)
            r = subprocess.run(["curl", "-sfL", "--max-time", "120", url],
                               capture_output=True)
            if r.returncode == 0 and r.stdout:
                data = r.stdout
        if not big:
            mp.write_bytes(data or b"")
        self._mem[url] = data
        return data

    @staticmethod
    def repos_for(group):
        if group.startswith(("androidx.", "com.google.", "com.android")):
            return REPOS
        if group.startswith("com.github"):
            return [REPOS[2], REPOS[1], REPOS[0]]
        return [REPOS[1], REPOS[0], REPOS[2]]

    @staticmethod
    def path_of(g, art, v, ext):
        return f"{g.replace('.', '/')}/{art}/{v}/{art}-{v}.{ext}"

    def fetch_artifact(self, g, art, v, ext, big=False):
        for repo in self.repos_for(g):
            data = self.fetch(f"{repo}/{self.path_of(g, art, v, ext)}", big=big)
            if data:
                return data
        return None

    # -- POM ----------------------------------------------------------------
    def pom_deps(self, g, art, v, depth=0):
        NS = "{http://maven.apache.org/POM/4.0.0}"
        data = self.fetch_artifact(g, art, v, "pom")
        if not data:
            return [], {}
        try:
            root = ET.fromstring(data)
        except Exception:
            return [], {}
        props = {}
        pel = root.find(f"{NS}properties")
        if pel is not None:
            for c in pel:
                props[c.tag.replace(NS, "")] = c.text or ""
        props.update({"project.version": v, "project.groupId": g, "pom.version": v,
                      "project.artifactId": art})

        def sub(s):
            if not s:
                return s
            return re.sub(r"\$\{([^}]+)\}", lambda m: props.get(m.group(1), m.group(0)), s)

        managed, deps = {}, []
        parent = root.find(f"{NS}parent")
        if parent is not None and depth < 5:
            pg, pa, pv = (sub(parent.findtext(f"{NS}groupId")),
                          sub(parent.findtext(f"{NS}artifactId")),
                          sub(parent.findtext(f"{NS}version")))
            if pg and pa and pv:
                _, pm = self.pom_deps(pg, pa, pv, depth + 1)
                managed.update(pm)
        dm = root.find(f"{NS}dependencyManagement/{NS}dependencies")
        if dm is not None:
            for d in dm.findall(f"{NS}dependency"):
                dg, da, dv = (sub(d.findtext(f"{NS}groupId")),
                              sub(d.findtext(f"{NS}artifactId")),
                              sub(d.findtext(f"{NS}version")))
                if dg and da and dv and "${" not in dv:
                    managed[(dg, da)] = dv
                    if d.findtext(f"{NS}scope") == "import" and d.findtext(f"{NS}type") == "pom":
                        _, bm = self.pom_deps(dg, da, dv, depth + 1)
                        managed.update(bm)
        del_ = root.find(f"{NS}dependencies")
        if del_ is not None:
            for d in del_.findall(f"{NS}dependency"):
                scope = d.findtext(f"{NS}scope") or "compile"
                if scope in ("test", "provided", "system"):
                    continue
                if (d.findtext(f"{NS}optional") or "") == "true":
                    continue
                dg, da, dv = (sub(d.findtext(f"{NS}groupId")),
                              sub(d.findtext(f"{NS}artifactId")),
                              sub(d.findtext(f"{NS}version")))
                if not dv or "${" in dv:
                    dv = managed.get((dg, da))
                if dg and da and dv and "${" not in dv:
                    deps.append((dg, da, clean_version(dv)))
        return deps, managed

    # -- Gradle module metadata ---------------------------------------------
    def module_deps(self, g, art, v):
        """Pick ONE variant: android runtime > jvm runtime > api. None if no metadata."""
        data = self.fetch_artifact(g, art, v, "module")
        if not data:
            return None
        try:
            meta = json.loads(data)
        except Exception:
            return None
        best, best_score = None, -1
        for var in meta.get("variants", []):
            attrs = var.get("attributes", {})
            usage = attrs.get("org.gradle.usage", "")
            if usage not in ("java-api", "java-runtime"):
                continue
            if attrs.get("org.gradle.category", "library") != "library":
                continue
            env = attrs.get("org.gradle.jvm.environment", "")
            if env not in ("", "android", "standard-jvm"):
                continue  # desktop / native / js / wasm variants
            kpt = attrs.get("org.jetbrains.kotlin.platform.type", "")
            if kpt not in ("", "androidJvm", "jvm", "common"):
                continue
            name = var.get("name", "")
            if "test" in name.lower() and "release" not in name.lower():
                continue
            score = 0
            score += 40 if usage == "java-runtime" else 10
            score += {"android": 30, "standard-jvm": 15, "": 10}[env]
            score += {"androidJvm": 8, "jvm": 5, "common": 1, "": 3}[kpt]
            if "release" in name.lower():
                score += 2
            if score > best_score:
                best, best_score = var, score
        if best is None:
            return None
        avail = best.get("available-at")
        if avail:
            return [(avail["group"], avail["module"], clean_version(avail["version"]))]
        deps = []
        for d in best.get("dependencies", []):
            ver = d.get("version", {})
            dv = ver.get("requires") or ver.get("strictly") or ver.get("prefers")
            if dv:
                deps.append((d["group"], d["module"], clean_version(dv)))
        return deps

    def bom_managed(self, boms):
        managed = {}
        for g, art, v in boms:
            _, dm = self.pom_deps(g, art, v)
            managed.update(dm)
            print(f"  BOM {g}:{art}:{v} -> {len(dm)} managed versions", flush=True)
        return managed

    def resolve(self, direct, managed_seed):
        """BFS resolution; highest version wins (Gradle-like), re-expanding on upgrade."""
        managed = dict(managed_seed)
        chosen = {}
        queue = list(direct)
        expanded = set()
        while queue:
            batch = []
            for g, art, v in queue:
                if not v:
                    v = managed.get((g, art))
                if not v:
                    REPORT.warn(f"no version known for {g}:{art}; skipped")
                    continue
                v = clean_version(v)
                cur = chosen.get((g, art))
                if cur is None or version_key(v) > version_key(cur):
                    chosen[(g, art)] = v
                    if (g, art, v) not in expanded:
                        batch.append((g, art, v))
            queue = []
            if not batch:
                break

            def expand(item):
                g, art, v = item
                deps = self.module_deps(g, art, v)
                if deps is None:
                    deps, dm = self.pom_deps(g, art, v)
                    for k, val in dm.items():
                        managed.setdefault(k, val)
                return deps

            with ThreadPoolExecutor(max_workers=24) as ex:
                for item, deps in zip(batch, ex.map(expand, batch)):
                    expanded.add(item)
                    queue.extend(deps)
        return chosen

    def download(self, g, art, v):
        """Download AAR (preferred) or JAR into cache. Returns Path or None."""
        base = f"{g}-{art}-{v}"
        for ext in ("aar", "jar"):
            p = self.cache / f"{base}.{ext}"
            if p.exists() and p.stat().st_size > 0:
                return p
        for ext in ("aar", "jar"):
            data = self.fetch_artifact(g, art, v, ext, big=True)
            if data:
                p = self.cache / f"{base}.{ext}"
                p.write_bytes(data)
                return p
        return None

    def download_all(self, chosen):
        out = {}
        items = sorted(chosen.items())

        def one(item):
            (g, art), v = item
            if art.endswith("-bom"):
                return (g, art), v, None  # POM-only platform; nothing to download
            return (g, art), v, self.download(g, art, v)

        with ThreadPoolExecutor(max_workers=16) as ex:
            for (g, art), v, p in ex.map(one, items):
                if p is None:
                    if not art.endswith("-bom"):
                        REPORT.warn(f"MISSING artifact {g}:{art}:{v}")
                else:
                    out[(g, art)] = (v, p)
        return out


def clean_version(v):
    v = str(v).strip()
    if v.startswith(("[", "(")):
        v = v.strip("[]()").split(",")[0].strip()
    return v


def version_key(v):
    parts = re.split(r"[.\-+_]", str(v))
    key = []
    for p in parts:
        key.append((1, int(p), "") if p.isdigit() else (0, 0, p))
    return key


# --------------------------------------------------------------------------
# Project configuration (versions from gradle/libs.versions.toml)
# --------------------------------------------------------------------------
def read_versions(project):
    toml = Path(project) / "gradle" / "libs.versions.toml"
    versions = {}
    if toml.exists():
        in_versions = False
        for line in toml.read_text().splitlines():
            s = line.strip()
            if s.startswith("["):
                in_versions = s == "[versions]"
                continue
            if in_versions:
                m = re.match(r'([\w-]+)\s*=\s*"([^"]+)"', s)
                if m:
                    versions[m.group(1)] = m.group(2)
    return versions


def direct_runtime_deps(versions):
    """Mirror app/build.gradle.kts implementation + debugImplementation deps."""
    v = lambda k, d: versions.get(k, d)
    return [
        ("com.google.firebase", "firebase-messaging", None),
        ("androidx.activity", "activity-compose", v("activityCompose", "1.10.1")),
        ("androidx.compose.material", "material-icons-core", None),
        ("androidx.compose.material", "material-icons-extended", None),
        ("androidx.compose.material3", "material3", None),
        ("androidx.compose.ui", "ui", None),
        ("androidx.compose.ui", "ui-graphics", None),
        ("androidx.compose.ui", "ui-tooling-preview", None),
        ("androidx.compose.ui", "ui-tooling", None),          # debugImplementation
        ("androidx.compose.ui", "ui-test-manifest", None),    # debugImplementation
        ("androidx.core", "core-ktx", v("coreKtx", "1.18.0")),
        ("androidx.datastore", "datastore-preferences", v("datastorePreferences", "1.1.7")),
        ("androidx.lifecycle", "lifecycle-runtime-compose", v("lifecycleRuntimeCompose", "2.9.0")),
        ("androidx.lifecycle", "lifecycle-runtime-ktx", v("lifecycleRuntimeKtx", "2.9.0")),
        ("androidx.lifecycle", "lifecycle-viewmodel-compose", v("lifecycleViewmodelCompose", "2.9.0")),
        ("androidx.navigation", "navigation-compose", v("navigationCompose", "2.9.0")),
        ("androidx.room", "room-ktx", v("roomKtx", "2.7.1")),
        ("androidx.room", "room-runtime", v("roomRuntime", "2.7.1")),
        ("org.jetbrains.kotlinx", "kotlinx-coroutines-android", v("kotlinxCoroutinesAndroid", "1.10.2")),
        ("org.jetbrains.kotlinx", "kotlinx-coroutines-core", v("kotlinxCoroutinesCore", "1.10.2")),
        ("org.jetbrains.kotlinx", "kotlinx-serialization-json", v("kotlinxSerializationJson", "1.6.3")),
        ("com.squareup.okhttp3", "okhttp", v("okhttp", "4.12.0")),
        ("io.github.rosemoe", "editor", None),
        ("io.github.rosemoe", "language-java", v("soraEditor", "0.24.7")),
        ("com.github.termux.termux-app", "terminal-emulator", v("termuxTerminal", "v0.118.3")),
        ("androidx.documentfile", "documentfile", v("documentfile", "1.1.0")),
        ("androidx.work", "work-runtime-ktx", v("workManager", "2.9.1")),
        ("org.tukaani", "xz", v("xz", "1.10")),
        ("org.jetbrains.kotlin", "kotlin-stdlib", v("kotlin", "2.4.21")),
        ("com.android.tools", "desugar_jdk_libs", "2.1.5"),
    ]


def boms(versions):
    v = lambda k, d: versions.get(k, d)
    return [
        ("androidx.compose", "compose-bom", v("composeBom", "2025.05.00")),
        ("com.google.firebase", "firebase-bom", v("firebaseBom", "35.1.0")),
        ("io.github.rosemoe", "editor-bom", v("soraEditor", "0.24.7")),
    ]


# Artifacts resolved for compile/processor use only; never dexed.
NON_RUNTIME = {
    ("org.jetbrains.kotlin", "kotlin-compose-compiler-plugin-embeddable"),
    ("com.android.tools", "desugar_jdk_libs_configuration"),
}
# Filename fragments that must never reach dex (desktop/stub variants, test-only).
DEX_EXCLUDE_FRAGMENTS = ("-desktop-", "-jvmstubs-", "kotlin-stdlib-common",
                         "kotlin-compose-compiler", "desugar_jdk_libs_configuration")


# --------------------------------------------------------------------------
# AAR extraction + jar de-duplication
# --------------------------------------------------------------------------
class Library:
    def __init__(self, coord, version, artifact_path, work_libs):
        self.coord = coord
        self.version = version
        self.artifact = Path(artifact_path)
        self.is_aar = self.artifact.suffix == ".aar"
        self.dir = None
        self.manifest = None
        self.package = None
        self.jars = []          # classes.jar + libs/*.jar, or the jar itself
        self.res_dir = None
        self.assets_dir = None
        self.jni_dir = None
        if self.is_aar:
            self.dir = Path(work_libs) / self.artifact.stem
            self._extract()
        else:
            self.jars = [self.artifact]

    def _extract(self):
        if self.dir.exists():
            shutil.rmtree(self.dir)
        self.dir.mkdir(parents=True)
        with zipfile.ZipFile(self.artifact) as z:
            for name in z.namelist():
                if name.endswith("/"):
                    continue
                # Preserve everything AGP would use; skip lint/proguard metadata
                # only at packaging time, keep it on disk for inspection.
                dest = self.dir / name
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(z.read(name))
        if (self.dir / "classes.jar").exists():
            self.jars.append(self.dir / "classes.jar")
        libs = self.dir / "libs"
        if libs.exists():
            self.jars.extend(sorted(libs.glob("*.jar")))
        if (self.dir / "AndroidManifest.xml").exists():
            self.manifest = self.dir / "AndroidManifest.xml"
            try:
                self.package = ET.parse(self.manifest).getroot().get("package")
            except Exception as e:
                REPORT.warn(f"{self.coord}: unparseable library manifest: {e}")
        if (self.dir / "res").exists() and any((self.dir / "res").rglob("*")):
            self.res_dir = self.dir / "res"
        if (self.dir / "assets").exists() and any((self.dir / "assets").rglob("*")):
            self.assets_dir = self.dir / "assets"
        if (self.dir / "jni").exists() and any((self.dir / "jni").rglob("*.so")):
            self.jni_dir = self.dir / "jni"


def jar_priority(path):
    """Higher wins when two jars contain the same class."""
    name = Path(path).name
    score = 0
    if "-android-" in name or name.endswith("-android.jar"):
        score += 50
    if "-desktop-" in name or "-jvmstubs-" in name:
        score -= 100
    if "-jvm-" in name:
        score -= 10
    if "repackaged" in name:
        score -= 20
    return score


def dedupe_jars(jars, out_dir, extra_seen_classes=()):
    """
    Return jar paths with duplicate classes stripped (first/highest-priority
    wins). Originals are untouched; filtered copies go to out_dir.
    extra_seen_classes: class names already provided (e.g. app classes).
    """
    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    ordered = sorted(jars, key=lambda p: (-jar_priority(p), str(p)))
    seen = set(extra_seen_classes)
    result, dup_examples, dup_count, stripped = [], [], 0, 0
    for jar in ordered:
        jar = Path(jar)
        try:
            z = zipfile.ZipFile(jar)
        except Exception as e:
            REPORT.warn(f"unreadable jar {jar}: {e}")
            continue
        names = z.namelist()
        drop = set()
        for n in names:
            if n == "module-info.class" or n.startswith("META-INF/versions/"):
                drop.add(n)
            elif n.endswith(".class"):
                if n in seen:
                    drop.add(n)
                    dup_count += 1
                    if len(dup_examples) < 15:
                        dup_examples.append(f"{n} (dropped from {jar.name})")
                else:
                    seen.add(n)
        if not drop:
            result.append(jar)
            continue
        stripped += 1
        dest = out_dir / jar.name
        if dest.exists():
            dest = out_dir / f"{jar.parent.name}-{jar.name}"
        with zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED) as zo:
            for n in names:
                if n not in drop and not n.endswith("/"):
                    zo.writestr(n, z.read(n))
        # A jar stripped of every class may still carry META-INF/services etc.
        result.append(dest)
    if dup_count:
        REPORT.warn(f"duplicate classes stripped: {dup_count} across {stripped} jars; "
                    f"e.g. {dup_examples[:5]}")
    return result, {"duplicate_classes_stripped": dup_count, "jars_stripped": stripped,
                    "examples": dup_examples}


# --------------------------------------------------------------------------
# Manifest merging
# --------------------------------------------------------------------------
def expand_class_name(name, package):
    if not name or not package:
        return name
    if name.startswith("."):
        return package + name
    if "." not in name:
        return f"{package}.{name}"
    return name


class ManifestMerger:
    def __init__(self, app_manifest, application_id, namespace, version_code,
                 version_name, min_sdk, target_sdk):
        self.app_id = application_id
        self.namespace = namespace
        self.version_code = version_code
        self.version_name = version_name
        self.min_sdk = min_sdk
        self.target_sdk = target_sdk
        self.dropped = []
        self.placeholders = {
            "applicationId": application_id,
            "applicationName": namespace,
            "packageName": application_id,
        }
        self.root = ET.parse(app_manifest).getroot()
        self._prepare_app()
        self.application = self.root.find("application")
        if self.application is None:
            self.application = ET.SubElement(self.root, "application")

    # -- helpers ------------------------------------------------------------
    def subst(self, value, where):
        if value is None:
            return None

        def repl(m):
            key = m.group(1)
            if key in self.placeholders:
                return self.placeholders[key]
            REPORT.warn(f"unknown manifest placeholder ${{{key}}} in {where}; "
                        f"substituted with applicationId")
            return self.app_id

        return re.sub(r"\$\{([^}]+)\}", repl, value)

    def _prepare_app(self):
        r = self.root
        r.set("package", self.app_id)
        r.set(a("versionCode"), str(self.version_code))
        r.set(a("versionName"), str(self.version_name))
        sdk = r.find("uses-sdk")
        if sdk is None:
            sdk = ET.Element("uses-sdk")
            r.insert(0, sdk)
        sdk.set(a("minSdkVersion"), str(self.min_sdk))
        sdk.set(a("targetSdkVersion"), str(self.target_sdk))
        # Expand relative component names against the namespace (source package),
        # substitute placeholders everywhere in the app manifest.
        for el in r.iter():
            for k in list(el.attrib):
                el.set(k, self.subst(el.get(k), f"app <{el.tag}>"))
            if el.tag in ("activity", "activity-alias", "service", "receiver",
                          "provider", "application", "instrumentation"):
                name = el.get(a("name"))
                if name:
                    el.set(a("name"), expand_class_name(name, self.namespace))
                target = el.get(a("targetActivity"))
                if target:
                    el.set(a("targetActivity"), expand_class_name(target, self.namespace))

    @staticmethod
    def key_of(el):
        return (el.tag, el.get(a("name")))

    def _find_child(self, parent, el):
        key = self.key_of(el)
        if key[1] is None:
            return None
        for child in parent:
            if self.key_of(child) == key:
                return child
        return None

    def _merge_component_children(self, existing, incoming):
        """Merge meta-data / intent-filter / property children of a duplicate
        component (critical for androidx.startup InitializationProvider)."""
        for child in list(incoming):
            if child.tag in ("meta-data", "property"):
                if self._find_child(existing, child) is None:
                    existing.append(copy.deepcopy(child))
            elif child.tag == "intent-filter":
                sig = ET.tostring(child)
                if all(ET.tostring(c) != sig for c in existing if c.tag == "intent-filter"):
                    existing.append(copy.deepcopy(child))
            else:
                existing.append(copy.deepcopy(child))

    # -- library merge --------------------------------------------------------
    def merge_library(self, lib):
        if not lib.manifest:
            return
        root = ET.parse(lib.manifest).getroot()
        pkg = lib.package or ""
        lib_sdk = root.find("uses-sdk")
        if lib_sdk is not None:
            lib_min = lib_sdk.get(a("minSdkVersion"))
            if lib_min and lib_min.isdigit() and int(lib_min) > self.min_sdk:
                REPORT.warn(f"{lib.coord} requires minSdk {lib_min} > app minSdk "
                            f"{self.min_sdk}")
        for el in list(root):
            node = el.get(f"{{{TOOLS_NS}}}node")
            if node in ("remove", "removeAll"):
                self.dropped.append(f"{lib.coord}: <{el.tag} {el.get(a('name'))}> "
                                    f"tools:node={node} in library manifest")
                continue
            if el.tag == "uses-sdk":
                continue
            el = copy.deepcopy(el)
            self._normalize(el, pkg, lib)
            if el.tag == "application":
                self._merge_application(el, lib)
            elif el.tag in ("uses-permission", "uses-permission-sdk-23",
                            "uses-permission-sdk-m", "permission", "permission-group",
                            "permission-tree", "uses-feature", "uses-library",
                            "supports-screens", "compatible-screens", "queries",
                            "instrumentation", "protected-broadcast"):
                self._merge_top_level(el, lib)
            else:
                self.dropped.append(f"{lib.coord}: unsupported top-level <{el.tag}> dropped")

    def _normalize(self, el, pkg, lib):
        for node in el.iter():
            for k in list(node.attrib):
                if k.startswith(f"{{{TOOLS_NS}}}"):
                    if k != f"{{{TOOLS_NS}}}node":
                        del node.attrib[k]
                    continue
                node.set(k, self.subst(node.get(k), f"{lib.coord} <{node.tag}>"))
            if node.tag in ("activity", "activity-alias", "service", "receiver",
                            "provider", "application", "instrumentation"):
                name = node.get(a("name"))
                if name:
                    node.set(a("name"), expand_class_name(name, pkg))
                target = node.get(a("targetActivity"))
                if target:
                    node.set(a("targetActivity"), expand_class_name(target, pkg))

    def _merge_top_level(self, el, lib):
        if el.tag == "queries":
            existing = self.root.find("queries")
            if existing is None:
                self.root.append(el)
            else:
                sigs = {ET.tostring(c) for c in existing}
                for child in list(el):
                    if ET.tostring(child) not in sigs:
                        existing.append(child)
            return
        if el.tag == "instrumentation":
            self.dropped.append(f"{lib.coord}: <instrumentation> dropped (not valid in app APK)")
            return
        existing = self._find_child(self.root, el) if el.get(a("name")) else None
        if existing is None and el.tag in ("supports-screens", "compatible-screens"):
            existing = self.root.find(el.tag)
        if existing is None:
            self.root.append(el)
        elif el.tag == "uses-feature":
            # required=false anywhere wins (least restrictive).
            if el.get(a("required")) == "false":
                existing.set(a("required"), "false")
        # else: app/first declaration wins, duplicate ignored.

    def _merge_application(self, lib_app, lib):
        # Application attributes: app wins; never take identity attrs from a lib.
        for k, v in lib_app.attrib.items():
            if k.startswith(f"{{{TOOLS_NS}}}"):
                continue
            if k in (a("name"), a("label"), a("icon"), a("roundIcon"), a("theme")):
                continue
            if k not in self.application.attrib:
                self.application.set(k, v)
        for el in list(lib_app):
            node = el.get(f"{{{TOOLS_NS}}}node")
            name = el.get(a("name"))
            if node in ("remove", "removeAll"):
                self.dropped.append(f"{lib.coord}: application <{el.tag} {name}> "
                                    f"tools:node={node}")
                continue
            existing = self._find_child(self.application, el) if name else None
            if existing is not None:
                app_node = existing.get(f"{{{TOOLS_NS}}}node")
                if app_node == "remove":
                    self.dropped.append(f"{lib.coord}: <{el.tag} {name}> removed by "
                                        f"app tools:node=remove")
                    self.application.remove(existing)
                    continue
                if app_node == "replace":
                    continue  # app element fully replaces the library one
                # Merge: app attributes win, library children merged in.
                for k, v in el.attrib.items():
                    if k.startswith(f"{{{TOOLS_NS}}}"):
                        continue
                    if k not in existing.attrib:
                        existing.set(k, v)
                self._merge_component_children(existing, el)
            else:
                self.application.append(el)

    def finish(self, out_path):
        # Debug build semantics AGP would apply.
        self.application.set(a("debuggable"), "true")
        if a("extractNativeLibs") not in self.application.attrib:
            # packaging.jniLibs.useLegacyPackaging=true in build.gradle.kts:
            # PRoot must be extracted to nativeLibraryDir to execve() on Android 10+.
            self.application.set(a("extractNativeLibs"), "true")
        # Strip remaining tools: attributes (incl. node markers we honoured).
        for el in self.root.iter():
            for k in list(el.attrib):
                if k.startswith(f"{{{TOOLS_NS}}}"):
                    del el.attrib[k]
        # Components the app marked tools:node=remove with no library counterpart
        # would otherwise ship; they were already removed during merge if matched.
        tree = ET.ElementTree(self.root)
        ET.indent(tree, space="    ")
        tree.write(out_path, encoding="utf-8", xml_declaration=True)
        return out_path


# --------------------------------------------------------------------------
# BuildConfig
# --------------------------------------------------------------------------
def generate_build_config(project, gen_dir, namespace, application_id,
                          version_code, version_name):
    gradle = Path(project) / "app" / "build.gradle.kts"
    text = gradle.read_text() if gradle.exists() else ""

    def gradle_default(var, fallback):
        # val supabaseUrlValue ... .orElse("...")  (last orElse wins in the chain)
        m = re.search(rf"val {var}.*?\.orElse\(\"([^\"]*)\"\)\s*\.get\(\)", text, re.S)
        return m.group(1) if m else fallback

    def field_default(name, fallback):
        m = re.search(rf'buildConfigField\("String", "{name}", "\\"([^"]*)\\""\)', text)
        return m.group(1) if m else fallback

    supabase_url = os.environ.get("SUPABASE_URL") or \
        gradle_default("supabaseUrlValue", "")
    supabase_key = os.environ.get("SUPABASE_PUBLISHABLE_KEY") or \
        gradle_default("supabasePublishableKeyValue", "")
    firestore = field_default("FIRESTORE_PROJECT_ID", "")

    def java_str(s):
        return '"' + s.replace("\\", "\\\\").replace('"', '\\"') + '"'

    pkg_dir = Path(gen_dir) / namespace.replace(".", "/")
    pkg_dir.mkdir(parents=True, exist_ok=True)
    path = pkg_dir / "BuildConfig.java"
    path.write_text(f"""package {namespace};

public final class BuildConfig {{
  public static final boolean DEBUG = true;
  public static final String APPLICATION_ID = {java_str(application_id)};
  public static final String BUILD_TYPE = "debug";
  public static final int VERSION_CODE = {version_code};
  public static final String VERSION_NAME = {java_str(version_name)};
  public static final String FIRESTORE_PROJECT_ID = {java_str(firestore)};
  public static final String SUPABASE_URL = {java_str(supabase_url)};
  public static final String SUPABASE_PUBLISHABLE_KEY = {java_str(supabase_key)};
  public static final boolean PUSH_FCM_SUPPORTED = true;
}}
""")
    return path


# --------------------------------------------------------------------------
# Room codegen via standalone KSP
# --------------------------------------------------------------------------
def run_ksp(tc, resolver, versions, project, work, compile_cp_jars, gen_dir):
    """
    Returns (generated_source_files, info_dict). On failure returns ([], info)
    with the exact error; the APK still builds but Room will crash at runtime
    when InfinityDatabase.getInstance() is first called.
    """
    ksp_version = versions.get("googleDevtoolsKsp", "2.3.14")
    room_version = versions.get("roomCompiler", "2.7.1")
    kotlin_version = versions.get("kotlin", "2.4.21")
    info = {"ksp_version": ksp_version, "room_compiler": room_version}
    try:
        # Processor classpath: room-compiler + transitives.
        chosen = resolver.resolve(
            [("androidx.room", "room-compiler", room_version),
             ("org.jetbrains.kotlin", "kotlin-stdlib", kotlin_version)], {})
        downloaded = resolver.download_all(chosen)
        processor_jars = []
        for (g, art), (v, p) in sorted(downloaded.items()):
            if p.suffix == ".aar":
                lib = Library((g, art), v, p, Path(work) / "ksp-libs")
                processor_jars.extend(lib.jars)
            else:
                processor_jars.append(p)
        # KSP standalone runtime (not dexed, cached outside the project).
        ksp_jars = []
        for art in ("symbol-processing-aa-embeddable", "symbol-processing-common-deps",
                    "symbol-processing-api"):
            p = resolver.download("com.google.devtools.ksp", art, ksp_version)
            if p is None:
                raise RuntimeError(f"could not download {art}:{ksp_version}")
            ksp_jars.append(p)
        _, stdlib = tc.kotlin_compiler_cp()

        ksp_out = Path(work) / "ksp"
        for sub in ("kotlin", "java", "classes", "resources", "caches"):
            (ksp_out / sub).mkdir(parents=True, exist_ok=True)
        src_root = Path(project) / "app" / "src" / "main" / "java"
        libraries = ":".join(str(p) for p in compile_cp_jars)
        lang = ".".join(kotlin_version.split(".")[:2])
        args = [
            str(tc.java), "-Xmx3g",
            "-cp", ":".join(str(p) for p in ksp_jars + [stdlib]),
            "com.google.devtools.ksp.cmdline.KSPJvmMain",
            "-module-name=infinity-ics",
            f"-source-roots={src_root}",
            f"-java-source-roots={gen_dir}",
            f"-libraries={libraries}",
            f"-project-base-dir={project}",
            f"-output-base-dir={ksp_out}",
            f"-caches-dir={ksp_out}/caches",
            f"-class-output-dir={ksp_out}/classes",
            f"-kotlin-output-dir={ksp_out}/kotlin",
            f"-java-output-dir={ksp_out}/java",
            f"-resource-output-dir={ksp_out}/resources",
            f"-jdk-home={tc.jdk}",
            "-jvm-target=17",
            f"-language-version={lang}",
            f"-api-version={lang}",
            ":".join(str(p) for p in processor_jars),
        ]
        r = run(args, check=False, capture=True, timeout=900)
        log = (r.stdout or "") + (r.stderr or "")
        (Path(work) / "ksp.log").write_text(log)
        generated = sorted(
            [p for p in (ksp_out / "kotlin").rglob("*.kt")] +
            [p for p in (ksp_out / "java").rglob("*.java")])
        info["generated_files"] = [str(p.relative_to(ksp_out)) for p in generated]
        info["exit_code"] = r.returncode
        if r.returncode != 0 or not generated:
            info["error"] = log[-3000:]
            REPORT.warn(f"KSP standalone failed (exit {r.returncode}, "
                        f"{len(generated)} files generated). Room *_Impl classes "
                        f"will be MISSING; see {work}/ksp.log")
            return [], info
        impls = [p.name for p in generated if p.name.endswith("_Impl.kt")
                 or p.name.endswith("_Impl.java")]
        info["impl_classes"] = impls
        print(f"  KSP generated {len(generated)} files, impls: {impls}", flush=True)
        return generated, info
    except Exception as e:
        info["error"] = f"{type(e).__name__}: {e}"
        REPORT.warn(f"KSP standalone failed: {info['error']}. Room *_Impl classes "
                    f"will be MISSING and Room-backed screens will crash at runtime.")
        return [], info


# --------------------------------------------------------------------------
# Kotlin/Java compilation
# --------------------------------------------------------------------------
def compile_sources(tc, sources, classpath_jars, out_dir, work, compose_plugin_jar,
                    friend_paths=None):
    out_dir = Path(out_dir)
    if out_dir.exists():
        shutil.rmtree(out_dir)
    out_dir.mkdir(parents=True)
    argfile = Path(work) / f"sources-{out_dir.name}.txt"
    argfile.write_text("\n".join(str(s) for s in sources) + "\n")
    compiler_cp, _ = tc.kotlin_compiler_cp()
    cp = ":".join(str(p) for p in classpath_jars)
    cmd = [str(tc.java), "-Xmx3g", "-cp", compiler_cp,
           "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
           "-no-stdlib", "-no-reflect", "-jvm-target", "17",
           "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
           "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
           "-cp", cp]
    if compose_plugin_jar:
        cmd.append(f"-Xplugin={compose_plugin_jar}")
    if friend_paths:
        cmd.append(f"-Xfriend-paths={friend_paths}")
    cmd += ["-d", str(out_dir), f"@{argfile}"]
    r = run(cmd, check=False, capture=True, timeout=1800)
    log = (r.stdout or "") + (r.stderr or "")
    (Path(work) / f"kotlinc-{out_dir.name}.log").write_text(log)
    errors = [ln for ln in log.splitlines() if ": error:" in ln or ln.startswith("error:")]
    warnings = [ln for ln in log.splitlines() if ": warning:" in ln]
    if r.returncode != 0:
        print(log[-6000:], flush=True)
        raise SystemExit(f"kotlinc failed ({r.returncode}), {len(errors)} errors; "
                         f"see {work}/kotlinc-{out_dir.name}.log")
    # kotlinc reads Java sources for symbols but does NOT emit bytecode for
    # them; javac must compile them (app Java sources, R.java, BuildConfig).
    java_sources = [s for s in sources if str(s).endswith(".java")]
    if java_sources:
        javac_argfile = Path(work) / f"java-sources-{out_dir.name}.txt"
        javac_argfile.write_text("\n".join(str(s) for s in java_sources) + "\n")
        rj = run([str(tc.jdk / "bin" / "javac"), "-proc:none",
                  "-source", "17", "-target", "17", "-nowarn",
                  "-cp", f"{out_dir}:{cp}", "-d", str(out_dir),
                  f"@{javac_argfile}"], check=False, capture=True, timeout=900)
        jlog = (rj.stdout or "") + (rj.stderr or "")
        (Path(work) / f"javac-{out_dir.name}.log").write_text(jlog)
        if rj.returncode != 0:
            print(jlog[-6000:], flush=True)
            raise SystemExit(f"javac failed ({rj.returncode}); "
                             f"see {work}/javac-{out_dir.name}.log")
        print(f"  javac OK: {len(java_sources)} Java sources", flush=True)
    classes = len(list(out_dir.rglob("*.class")))
    print(f"  kotlinc OK: {len(sources)} sources -> {classes} classes, "
          f"{len(warnings)} warnings", flush=True)
    return {"sources": len(sources), "classes": classes, "warnings": len(warnings),
            "java_sources": len(java_sources)}


# --------------------------------------------------------------------------
# Dex + packaging + signing
# --------------------------------------------------------------------------
def dex(tc, work, app_classes_dir, jars, min_sdk, desugar_jar, desugar_config):
    dex_dir = Path(work) / "dex"
    if dex_dir.exists():
        shutil.rmtree(dex_dir)
    dex_dir.mkdir(parents=True)
    app_class_names = {
        str(p.relative_to(app_classes_dir)) for p in Path(app_classes_dir).rglob("*.class")
    }
    dex_jars, dup_info = dedupe_jars(jars, Path(work) / "dex-jars",
                                     extra_seen_classes=app_class_names)
    app_jar = Path(work) / "app-classes.jar"
    with zipfile.ZipFile(app_jar, "w", zipfile.ZIP_DEFLATED) as zo:
        for class_file in sorted(Path(app_classes_dir).rglob("*.class")):
            zo.write(class_file, class_file.relative_to(app_classes_dir))
    inputs = [str(app_jar)] + [str(p) for p in dex_jars]
    info = dict(dup_info)

    def try_d8(min_api, use_desugar):
        for f in dex_dir.glob("*.dex"):
            f.unlink()
        cmd = [str(tc.tool("d8")), "--debug", "--min-api", str(min_api),
               "--lib", str(tc.android_jar), "--output", str(dex_dir)]
        ins = list(inputs)
        if use_desugar and desugar_config:
            cmd += ["--desugared-lib", str(desugar_config)]
            if desugar_jar:
                ins.append(str(desugar_jar))
        cmd += ins
        env = {"PATH": f"{tc.jdk}/bin:{os.environ.get('PATH', '')}"}
        return run(cmd, check=False, capture=True, env_extra=env, timeout=1800)

    r = try_d8(min_sdk, use_desugar=True)
    log = (r.stdout or "") + (r.stderr or "")
    if r.returncode == 0 and desugar_config:
        info.update({"min_api": min_sdk, "core_library_desugaring": True})
    elif r.returncode == 0:
        info.update({"min_api": min_sdk, "core_library_desugaring": False})
        REPORT.warn("d8 ran without desugar_jdk_libs config; java.time etc. may "
                    "crash on API < 26 devices")
    else:
        (Path(work) / "d8-desugar-failure.log").write_text(log)
        REPORT.warn(f"d8 with desugaring at min-api {min_sdk} failed "
                    f"(exit {r.returncode}); retrying --min-api 26 without "
                    f"core-library desugaring. See d8-desugar-failure.log")
        r = try_d8(max(min_sdk, 26), use_desugar=False)
        log = (r.stdout or "") + (r.stderr or "")
        info.update({"min_api": max(min_sdk, 26), "core_library_desugaring": False})
        if r.returncode != 0:
            print(log[-6000:], flush=True)
            raise SystemExit(f"d8 failed ({r.returncode})")
    (Path(work) / "d8.log").write_text(log)
    dexes = sorted(dex_dir.glob("classes*.dex"))
    info["dex_files"] = [{"name": d.name, "bytes": d.stat().st_size} for d in dexes]
    print(f"  d8 OK: {len(dexes)} dex files, min-api {info['min_api']}, "
          f"desugaring={info['core_library_desugaring']}", flush=True)
    return dexes, info


def collect_java_resources(jars):
    """Non-class entries from dependency jars (META-INF/services merged)."""
    resources = {}   # path -> bytes
    services = {}    # service name -> [provider lines]
    conflicts = []
    for jar in jars:
        try:
            z = zipfile.ZipFile(jar)
        except Exception:
            continue
        for name in z.namelist():
            if name.endswith("/") or name.endswith(".class"):
                continue
            if name.startswith("META-INF/services/"):
                svc = name[len("META-INF/services/"):]
                lines = [ln.strip() for ln in z.read(name).decode("utf-8", "replace")
                         .splitlines() if ln.strip() and not ln.strip().startswith("#")]
                services.setdefault(svc, [])
                for ln in lines:
                    if ln not in services[svc]:
                        services[svc].append(ln)
                continue
            if name in ("META-INF/MANIFEST.MF", "META-INF/INDEX.LIST") or \
               re.match(r"META-INF/.*\.(SF|DSA|RSA)$", name) or \
               name.startswith(("META-INF/maven/", "META-INF/proguard/",
                                "META-INF/versions/", "META-INF/com.android.tools/")) or \
               name.endswith((".kotlin_metadata",)) or \
               name == "META-INF/kotlin-project-structure-metadata.json" or \
               re.match(r"(commonMain|nonJvmMain|nativeMain|jvmMain|androidMain)/", name):
                continue
            if name in resources:
                if resources[name] != z.read(name):
                    conflicts.append(f"{name} (kept first, dropped from {Path(jar).name})")
                continue
            resources[name] = z.read(name)
    for svc, providers in services.items():
        resources[f"META-INF/services/{svc}"] = ("\n".join(providers) + "\n").encode()
    if conflicts:
        REPORT.warn(f"java-resource conflicts (first wins): {conflicts[:10]}")
    return resources, sorted(services.keys())


def package_apk(work, resources_apk, dexes, app_assets, lib_assets, jni_dirs,
                java_resources, unsigned_path):
    """jni_dirs: list of (root_dir, is_app) where root contains <abi>/*.so"""
    entries = {}  # arcname -> (bytes_or_path, compress_type)
    with zipfile.ZipFile(resources_apk) as z:
        for name in z.namelist():
            if name.endswith("/"):
                continue
            data = z.read(name)
            comp = zipfile.ZIP_STORED if name == "resources.arsc" else zipfile.ZIP_DEFLATED
            entries[name] = (data, comp)
    for d in dexes:
        entries[d.name] = (Path(d).read_bytes(), zipfile.ZIP_DEFLATED)
    # Assets: libraries first, app wins.
    for assets in list(lib_assets) + ([app_assets] if app_assets else []):
        if not assets or not Path(assets).exists():
            continue
        for f in sorted(Path(assets).rglob("*")):
            if f.is_file():
                entries[f"assets/{f.relative_to(assets)}"] = \
                    (f.read_bytes(), zipfile.ZIP_DEFLATED)
    # Native libs: libraries first, app (incl. debug x86_64) wins.
    native = []
    for root, _is_app in jni_dirs:
        if not root or not Path(root).exists():
            continue
        for f in sorted(Path(root).rglob("*.so")):
            rel = f.relative_to(root)
            if len(rel.parts) >= 2:
                arc = f"lib/{rel}"
                if arc in entries:
                    REPORT.warn(f"native lib conflict {arc}: app version kept")
                entries[arc] = (f.read_bytes(), zipfile.ZIP_STORED)
                native.append(arc)
    for name, data in java_resources.items():
        entries.setdefault(name, (data, zipfile.ZIP_DEFLATED))
    with zipfile.ZipFile(unsigned_path, "w") as z:
        for name in sorted(entries):
            data, comp = entries[name]
            zi = zipfile.ZipInfo(name)
            zi.compress_type = comp
            zi.external_attr = 0o644 << 16
            z.writestr(zi, data)
    return {"entries": len(entries), "native_libs": sorted(set(native))}


def sign_apk(tc, unsigned, out_path, keystore):
    keystore = Path(keystore).expanduser()
    if not keystore.exists():
        keystore.parent.mkdir(parents=True, exist_ok=True)
        run([str(tc.keytool), "-genkeypair", "-v", "-keystore", str(keystore),
             "-storepass", "android", "-keypass", "android",
             "-alias", "androiddebugkey", "-keyalg", "RSA", "-keysize", "2048",
             "-validity", "10000", "-dname", "CN=Android Debug,O=Android,C=US"],
            capture=True)
        print(f"  generated debug keystore {keystore}", flush=True)
    aligned = Path(str(unsigned) + ".aligned")
    run([str(tc.tool("zipalign")), "-f", "-p", "4", str(unsigned), str(aligned)],
        capture=True)
    Path(out_path).parent.mkdir(parents=True, exist_ok=True)
    env = {"PATH": f"{tc.jdk}/bin:{os.environ.get('PATH', '')}"}
    run([str(tc.tool("apksigner")), "sign", "--ks", str(keystore),
         "--ks-pass", "pass:android", "--key-pass", "pass:android",
         "--ks-key-alias", "androiddebugkey", "--out", str(out_path), str(aligned)],
        capture=True, env_extra=env)
    verify = run([str(tc.tool("apksigner")), "verify", "--verbose", "--print-certs",
                  str(out_path)], capture=True, env_extra=env)
    badging = run([str(tc.tool("aapt2")), "dump", "badging", str(out_path)],
                  capture=True, env_extra=env)
    return verify.stdout + verify.stderr, badging.stdout


# --------------------------------------------------------------------------
# Resources (aapt2)
# --------------------------------------------------------------------------
def build_resources(tc, work, app_res, libraries, merged_manifest, namespace,
                    min_sdk, target_sdk, version_code, version_name):
    work = Path(work)
    flat_dir = work / "res-flat"
    if flat_dir.exists():
        shutil.rmtree(flat_dir)
    flat_dir.mkdir(parents=True)
    flats = []  # (path, is_app)
    jobs = [(lib.res_dir, lib.coord, False) for lib in libraries if lib.res_dir]
    if app_res and Path(app_res).exists():
        jobs.append((Path(app_res), "app", True))

    def compile_one(job):
        res_dir, label, is_app = job
        out = flat_dir / (("app" if is_app else re.sub(r"[^A-Za-z0-9_.-]", "_", str(label)))
                          + ".zip")
        r = run([str(tc.tool("aapt2")), "compile", "--dir", str(res_dir), "-o", str(out)],
                check=False, capture=True, quiet=True)
        return label, is_app, out, r

    with ThreadPoolExecutor(max_workers=8) as ex:
        for label, is_app, out, r in ex.map(compile_one, jobs):
            if r.returncode != 0:
                print((r.stdout or "") + (r.stderr or ""), flush=True)
                raise SystemExit(f"aapt2 compile failed for {label}")
            flats.append((out, is_app))
    # Library flats first, app last: with -R overlay semantics the last
    # conflicting resource wins, so app resources override library ones.
    flats.sort(key=lambda t: t[1])
    gen_r = work / "gen-r"
    if gen_r.exists():
        shutil.rmtree(gen_r)
    gen_r.mkdir(parents=True)
    extra_packages = sorted({lib.package for lib in libraries
                             if lib.package and lib.package != namespace
                             and not lib.package.endswith(".anchor")
                             and re.match(r"^[a-zA-Z_][\w]*(\.[a-zA-Z_][\w]*)*$", lib.package)})
    resources_apk = work / "resources.apk"
    cmd = [str(tc.tool("aapt2")), "link",
           "-I", str(tc.android_jar),
           "--manifest", str(merged_manifest),
           "--java", str(gen_r),
           "--custom-package", namespace,
           "--non-final-ids",
           "--min-sdk-version", str(min_sdk),
           "--target-sdk-version", str(target_sdk),
           "--version-code", str(version_code),
           "--version-name", str(version_name),
           "--compile-sdk-version-code", "37",
           "--compile-sdk-version-name", "37",
           "--auto-add-overlay",
           "-o", str(resources_apk)]
    if extra_packages:
        cmd += ["--extra-packages", ":".join(extra_packages)]
    for flat, _ in flats:
        cmd += ["-R", str(flat)]
    r = run(cmd, check=False, capture=True)
    log = (r.stdout or "") + (r.stderr or "")
    (work / "aapt2-link.log").write_text(log)
    if r.returncode != 0:
        print(log[-8000:], flush=True)
        raise SystemExit(f"aapt2 link failed ({r.returncode}); see {work}/aapt2-link.log")
    warn_lines = [ln for ln in log.splitlines() if "warn" in ln.lower()]
    r_files = sorted(gen_r.rglob("R.java"))
    print(f"  aapt2 link OK: {len(flats)} res packages, {len(r_files)} R.java files, "
          f"{len(warn_lines)} warnings", flush=True)
    return resources_apk, r_files, {"res_packages": len(flats),
                                    "extra_packages": extra_packages,
                                    "link_warnings": warn_lines[:30]}


# --------------------------------------------------------------------------
# Main pipeline
# --------------------------------------------------------------------------
def build(args):
    started = time.time()
    project = Path(args.project).expanduser().resolve()
    work = Path(args.work).expanduser()
    work.mkdir(parents=True, exist_ok=True)
    tc = Toolchain(args.toolchain)
    resolver = Resolver(args.cache)
    versions = read_versions(project)
    REPORT.data["config"] = {
        "project": str(project), "application_id": args.application_id,
        "namespace": args.namespace, "version_code": args.version_code,
        "version_name": args.version_name, "min_sdk": args.min_sdk,
        "target_sdk": args.target_sdk, "cache": str(resolver.cache),
    }
    print(f"Infinity ICS manual build: {args.application_id} "
          f"{args.version_name} ({args.version_code}) from {project}", flush=True)

    # 1. Resolve + download -------------------------------------------------
    managed = resolver.bom_managed(boms(versions))
    direct = direct_runtime_deps(versions)
    direct.append(("org.jetbrains.kotlin",
                   "kotlin-compose-compiler-plugin-embeddable",
                   versions.get("kotlin", "2.4.21")))
    chosen = resolver.resolve(direct, managed)
    downloaded = resolver.download_all(chosen)
    REPORT.step("resolve", artifacts=len(chosen), downloaded=len(downloaded))

    libraries, plain_jars = [], []
    compose_plugin = None
    desugar_jar = desugar_config = None
    for (g, art), (v, p) in sorted(downloaded.items()):
        if (g, art) == ("org.jetbrains.kotlin",
                        "kotlin-compose-compiler-plugin-embeddable"):
            compose_plugin = p
            continue
        if (g, art) == ("com.android.tools", "desugar_jdk_libs"):
            desugar_jar = p
            continue
        if (g, art) == ("com.android.tools", "desugar_jdk_libs_configuration"):
            with zipfile.ZipFile(p) as z:
                jsons = [n for n in z.namelist() if n.endswith(".json")]
                if jsons:
                    desugar_config = work / "desugar_jdk_libs.json"
                    desugar_config.write_bytes(z.read(jsons[0]))
            continue
        if p.suffix == ".aar":
            libraries.append(Library((g, art), v, p, work / "libs"))
        else:
            plain_jars.append(p)
    REPORT.step("extract", aars=len(libraries), jars=len(plain_jars),
                with_res=sum(1 for l in libraries if l.res_dir),
                with_manifest=sum(1 for l in libraries if l.manifest),
                with_jni=sum(1 for l in libraries if l.jni_dir),
                desugar_config=bool(desugar_config))

    runtime_jars = []
    for lib in libraries:
        runtime_jars.extend(lib.jars)
    runtime_jars.extend(plain_jars)
    runtime_jars = [p for p in runtime_jars
                    if not any(f in Path(p).name for f in DEX_EXCLUDE_FRAGMENTS)]
    compile_jars, dup_info = dedupe_jars(runtime_jars, work / "compile-jars")
    REPORT.step("dedupe-compile", jars=len(compile_jars), **{
        k: v for k, v in dup_info.items() if k != "examples"})

    # 2. Manifest merge -------------------------------------------------------
    merger = ManifestMerger(
        project / "app/src/main/AndroidManifest.xml",
        args.application_id, args.namespace, args.version_code, args.version_name,
        args.min_sdk, args.target_sdk)
    for lib in libraries:
        merger.merge_library(lib)
    merged_manifest = merger.finish(work / "AndroidManifest.xml")
    if merger.dropped:
        for d in merger.dropped:
            REPORT.warn(f"manifest dropped: {d}")
    REPORT.step("manifest", dropped=len(merger.dropped))

    # 3. Resources ------------------------------------------------------------
    resources_apk, r_files, res_info = build_resources(
        tc, work, project / "app/src/main/res", libraries, merged_manifest,
        args.namespace, args.min_sdk, args.target_sdk,
        args.version_code, args.version_name)
    REPORT.step("resources", **{k: v for k, v in res_info.items()
                                if k != "link_warnings"})

    # 4. BuildConfig + KSP ------------------------------------------------------
    gen_dir = work / "gen"
    if gen_dir.exists():
        shutil.rmtree(gen_dir)
    gen_dir.mkdir(parents=True)
    build_config = generate_build_config(project, gen_dir, args.namespace,
                                         args.application_id, args.version_code,
                                         args.version_name)
    _, stdlib = tc.kotlin_compiler_cp()
    compile_cp = [stdlib, tc.android_jar] + compile_jars
    ksp_sources, ksp_info = ([], {"skipped": True}) if args.skip_ksp else run_ksp(
        tc, resolver, versions, project, work, compile_cp, gen_dir)
    REPORT.step("ksp", generated=len(ksp_sources),
                impls=ksp_info.get("impl_classes", []),
                error=bool(ksp_info.get("error")))
    REPORT.data["ksp"] = ksp_info

    # 5. Compile ----------------------------------------------------------------
    src_root = project / "app/src/main/java"
    sources = sorted([p for p in src_root.rglob("*.kt")] +
                     [p for p in src_root.rglob("*.java")])
    sources += r_files + [build_config] + list(ksp_sources)
    classes_dir = work / "classes"
    compile_info = compile_sources(tc, sources, compile_cp, classes_dir, work,
                                   compose_plugin)
    REPORT.step("compile", **compile_info)
    REPORT.data["classes_dir"] = str(classes_dir)
    REPORT.data["compile_jars"] = [str(p) for p in compile_jars]
    if args.compile_only:
        REPORT.data["elapsed_s"] = round(time.time() - started, 1)
        (work / "report.json").write_text(json.dumps(REPORT.data, indent=2, default=str))
        print(f"compile-only done in {REPORT.data['elapsed_s']}s; classes at {classes_dir}")
        return REPORT.data

    # 6. Dex ----------------------------------------------------------------------
    dexes, dex_info = dex(tc, work, classes_dir, compile_jars, args.min_sdk,
                          desugar_jar, desugar_config)
    REPORT.step("dex", files=len(dexes), min_api=dex_info["min_api"],
                desugaring=dex_info["core_library_desugaring"])

    # 7. Package + sign -------------------------------------------------------------
    java_resources, services = collect_java_resources(compile_jars)
    for f in Path(classes_dir).rglob("*"):
        if f.is_file() and f.suffix != ".class":
            java_resources[str(f.relative_to(classes_dir))] = f.read_bytes()
    jni_dirs = [(lib.jni_dir, False) for lib in libraries if lib.jni_dir]
    jni_dirs.append((project / "app/src/main/jniLibs", True))
    jni_dirs.append((project / "app/src/debug/jniLibs", True))
    unsigned = work / "unsigned.apk"
    pkg_info = package_apk(
        work, resources_apk, dexes,
        project / "app/src/main/assets",
        [lib.assets_dir for lib in libraries if lib.assets_dir],
        jni_dirs, java_resources, unsigned)
    out_path = Path(args.out).expanduser()
    verify_out, badging = sign_apk(tc, unsigned, out_path, args.keystore)
    (work / "apksigner-verify.txt").write_text(verify_out)
    (work / "badging.txt").write_text(badging)
    REPORT.step("package", entries=pkg_info["entries"],
                native_libs=len(pkg_info["native_libs"]),
                services=len(services), apk=str(out_path),
                apk_bytes=out_path.stat().st_size)
    REPORT.data.update({"apk": str(out_path), "apk_bytes": out_path.stat().st_size,
                        "dex": dex_info, "native_libs": pkg_info["native_libs"],
                        "meta_inf_services": services,
                        "badging_head": badging.splitlines()[:12],
                        "elapsed_s": round(time.time() - started, 1)})
    (work / "report.json").write_text(json.dumps(REPORT.data, indent=2, default=str))
    print("\n=== APK ===")
    print(f"{out_path}  ({out_path.stat().st_size / 1e6:.1f} MB, "
          f"{len(dexes)} dex, {REPORT.data['elapsed_s']}s)")
    print("\n".join(badging.splitlines()[:8]))
    print(verify_out.strip().splitlines()[0] if verify_out.strip() else "")
    if REPORT.data["warnings"]:
        print(f"\n{len(REPORT.data['warnings'])} warnings (see {work}/report.json)")
    return REPORT.data


def main(argv=None):
    home = Path.home()
    p = argparse.ArgumentParser(description="Gradle-free debug APK build for Infinity ICS")
    p.add_argument("--project", default=str(home / "workspace/infinity-ics-app"))
    p.add_argument("--out", default=None,
                   help="output APK (default <project>/build/manual/app-debug.apk)")
    p.add_argument("--work", default=str(home / "workspace/toolchain/ics-manual-build"))
    p.add_argument("--toolchain", default=os.environ.get(
        "ICS_TOOLCHAIN", str(home / "workspace/toolchain")))
    p.add_argument("--cache", default=str(home / "workspace/toolchain/aars"),
                   help="artifact cache (outside the project; no binaries committed)")
    p.add_argument("--keystore", default=str(home / "workspace/toolchain/ics-debug.keystore"))
    p.add_argument("--application-id", default="com.infinityics.app")
    p.add_argument("--namespace", default="com.infinitycode")
    p.add_argument("--version-code", type=int, default=1)
    p.add_argument("--version-name", default="1.0.0")
    p.add_argument("--min-sdk", type=int, default=24)
    p.add_argument("--target-sdk", type=int, default=36)
    p.add_argument("--skip-ksp", action="store_true",
                   help="skip Room KSP codegen (Room will crash at runtime)")
    p.add_argument("--compile-only", action="store_true",
                   help="stop after kotlinc (for run_unit_tests.py)")
    args = p.parse_args(argv)
    if args.out is None:
        args.out = str(Path(args.project).expanduser() /
                       "build/manual/app-debug.apk")
    build(args)


if __name__ == "__main__":
    main()
