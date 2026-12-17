"""Build the arm64 Android SDK, consume its AAR in a separate app, then package the handoff."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from xml.etree import ElementTree as ET
from zipfile import ZipFile, ZIP_DEFLATED, ZIP_STORED

from verify_artifact_paths import check_archive, verify_paths
from verify_database_apk import verify

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "sdk/build"
DEMO = ROOT / "sdk-demo"
OUT = ROOT / "sdk-release"
AAR = "minicpm-faster-arm64-v8a.aar"
PACKAGE = "com.example.minicpm_v_demo"
ANDROID = "{http://schemas.android.com/apk/res/android}"
LIBS = {"lib" + name + ".so" for name in (
    "ggml", "ggml-base", "ggml-cpu", "llama", "llama-common", "omp",
    "minicpm_attribution", "minicpm_v_demo",
)}


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check_manifest(xml, host):
    root = ET.fromstring(xml)
    app = root.find("application")
    require(app is not None and ANDROID + "name" not in app.attrib, "Unexpected Application")
    require(root.find("uses-sdk").get(ANDROID + "minSdkVersion") == "24", "Unexpected minSdk")
    launchers = [activity.get(ANDROID + "name") for activity in app.findall("activity")
                 if any(c.get(ANDROID + "name") == "android.intent.category.LAUNCHER"
                        for c in activity.findall("intent-filter/category"))]
    require(launchers == (["com.example.fasterhost.HostActivity"] if host else []), "Launcher conflict")
    for tag, name in [("activity", "MainActivity"), ("activity", "ModelManagerActivity"),
                      ("service", "ModelDownloadService")]:
        require(any(c.get(ANDROID + "name") == PACKAGE + "." + name and
                    c.get(ANDROID + "exported") == "false" for c in app.findall(tag)), name)
    if not host:
        require(not app.attrib, "SDK sets application-level attributes")


def check_aar(aar):
    report = BUILD / "reports/sdk-inventory.json"
    result = verify(aar, ROOT / "database", ROOT / "app/src/main/assets", report)
    result["aar_sha256"] = result.pop("apk_sha256")
    with ZipFile(aar) as z:
        require(z.testzip() is None, "AAR CRC error")
        check_manifest(z.read("AndroidManifest.xml"), False)
        libs = {p for p in z.namelist() if p.endswith(".so")}
        require(libs == {"jni/arm64-v8a/" + name for name in LIBS}, f"Check ABI and libraries: {libs}")
        for path in libs:
            with z.open(path) as binary:
                header = binary.read(20)
                require(header[:5] == b"\x7fELF\x02" and header[18:20] == b"\xb7\x00", path)
        require("assets/database_startup_v1.bin" in result["assets"], "Missing faster startup index")
        require("assets/prompts/compact_roleplay_system.prompt" in result["assets"], "Missing compact prompt")
        require(not any(n.endswith(".gguf") or n.startswith("res/mipmap") for n in z.namelist()),
                "Unexpected GGUF or launcher resources")
        with ZipFile(io.BytesIO(z.read("classes.jar"))) as jar:
            for name in ("MiniCPMSdk", "harness/HarnessFacade", "LlamaEngine", "AttributionLlamaEngine",
                         "harness/rag/AndroidRagOrchestrator", "MainActivity", "ModelManagerActivity"):
                require(PACKAGE.replace(".", "/") + "/" + name + ".class" in jar.namelist(), name)
        for bridge in ("LlamaEngine", "AttributionLlamaEngine"):
            require((PACKAGE + "." + bridge).encode() in z.read("proguard.txt"), bridge)
        result["native_libraries"] = sorted(libs)
    return result


def check_demo(aar, result):
    apk_dir = DEMO / "build/outputs/apk/debug"
    metadata = json.loads((apk_dir / "output-metadata.json").read_text(encoding="utf-8"))
    apk = apk_dir / metadata["elements"][0]["outputFile"]
    manifest = DEMO / "build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml"
    verify_paths(apk)
    check_manifest(manifest.read_bytes(), True)
    with ZipFile(apk) as host, ZipFile(aar) as sdk:
        require(host.testzip() is None, "Demo CRC error")
        libs = {n for n in host.namelist() if n.startswith("lib/") and n.endswith(".so")}
        expected = LIBS | {"libonnxruntime.so", "libonnxruntime4j_jni.so"}
        require(libs == {"lib/arm64-v8a/" + name for name in expected}, f"Unexpected demo libraries: {libs}")
        for name in result["assets"]:
            require(host.read(name) == sdk.read(name), f"Demo asset mismatch: {name}")
            if name.endswith((".bin", ".onnx", ".sqlite3")):
                require(host.getinfo(name).compress_type == ZIP_STORED, f"Compressed in host: {name}")
    result.update(demo_apk=apk.name, demo_sha256=digest(apk), demo_libraries=sorted(libs),
                  device_inference_tested=False)


def source_files():
    # Only Android build inputs. No Gradle caches, application signing files or raw_data.
    files = ["gradlew", "gradlew.bat", "gradle.properties", "settings.gradle.kts", "build.gradle.kts",
             ".gitignore", "SDK_HANDOFF.md", "app/build.gradle.kts", "app/proguard-rules.pro",
             "sdk/build.gradle.kts", "sdk/consumer-rules.pro", "sdk/third_party/kleidiai-v1.24.0-src.tar.gz",
             "sdk-demo/settings.gradle.kts", "sdk-demo/build.gradle.kts", "sdk-demo/gradle.properties",
             "llama.cpp-omni/CMakeLists.txt", "llama.cpp-omni/LICENSE", "llama.cpp-omni/AGENTS.md",
             "llama.cpp-omni/CONTRIBUTING.md"]
    files += ["scripts/" + name + ".py" for name in (
        "prepare_database_bundle", "prepare_database_v22", "prepare_v22_migration",
        "audit_semantic_database", "v22_evidence_projection", "verify_database_apk",
        "verify_artifact_paths", "package_faster_sdk")]
    for name in files:
        yield ROOT / name
    folders = ["gradle", "app/src/main", "sdk/src/main", "sdk-demo/src/main", "database"]
    folders += ["llama.cpp-omni/" + d for d in ("cmake", "common", "ggml", "include", "src", "vendor", "licenses")]
    for folder in folders:
        for path in sorted((ROOT / folder).rglob("*")):
            relative = path.relative_to(ROOT)
            if not path.is_file() or path.is_symlink():
                continue
            if any(part in {".git", ".gradle", ".cxx", "__pycache__", "jniLibs", "build-llama", "build-mtmd"}
                   for part in relative.parts):
                continue
            if path.name in {"local.properties", ".env", ".DS_Store"} or path.suffix.lower() in {
                ".gguf", ".jks", ".keystore", ".key", ".pem", ".pyc", ".log", ".apk", ".aar"
            }:
                continue
            yield path


def package(aar, result):
    OUT.mkdir(exist_ok=True)
    shutil.copyfile(aar, OUT / AAR)
    shutil.copyfile(ROOT / "SDK_HANDOFF.md", OUT / "SDK_HANDOFF.md")
    inventory = OUT / "verification.json"
    inventory.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    bundle = OUT / "MiniCPM-faster-handoff.zip"
    with ZipFile(bundle, "w", ZIP_DEFLATED, compresslevel=3) as z:
        for path in source_files():
            z.write(path, path.relative_to(ROOT).as_posix())
        z.write(aar, "sdk-demo/libs/" + AAR, compress_type=ZIP_STORED)
        z.write(inventory, "verification.json")
        z.writestr("SHA256SUMS.txt", result["aar_sha256"] + "  sdk-demo/libs/" + AAR + "\n")
    with ZipFile(bundle) as z:
        check_archive(z)  # Reads every entry and verifies its CRC, including nested packages.
        require(hashlib.sha256(z.read("sdk-demo/libs/" + AAR)).hexdigest() == result["aar_sha256"],
                "Handoff AAR mismatch")
    checks = "".join(f"{digest(p)}  {p.name}\n" for p in (OUT / AAR, bundle, inventory, OUT / "SDK_HANDOFF.md"))
    (OUT / "SHA256SUMS.txt").write_text(checks, encoding="utf-8")
    print("SDK_VERIFIED", OUT, checks, sep="\n")


def main():
    import tarfile
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true", help="Use Gradle's local dependency cache")
    args = parser.parse_args()
    gradle = [str(ROOT / "gradlew.bat")] if os.name == "nt" else ["sh", str(ROOT / "gradlew")]
    options = ["--console=plain", "--max-workers=5"] + (["--offline"] if args.offline else [])
    archive = ROOT / "sdk/third_party/kleidiai-v1.24.0-src.tar.gz"
    require(digest(archive) == "9348b969e042d8890a54b01a463dbe71f5a4c074b5329e9c26a85ef3b68aa19b",
            "KleidiAI source checksum mismatch")
    cache = ROOT / ".gradle/kleidi-v1.24"
    source = cache / "kleidiai-v1.24.0"
    if not (cache / "extracted.ok").exists() or not (source / "CMakeLists.txt").is_file():
        cache.mkdir(parents=True, exist_ok=True)
        with tarfile.open(archive) as t:
            t.extractall(cache, filter="data")
        (cache / "extracted.ok").write_text(digest(archive), encoding="ascii")
    subprocess.run(gradle + [":sdk:assembleRelease", ":app:compileDebugKotlin",
                   "-PdatabasePython=" + sys.executable, "-PtargetAbi=arm64-v8a",
                   "-PkleidiSource=" + source.relative_to(ROOT).as_posix()] + options, cwd=ROOT, check=True)
    aar = BUILD / "outputs/aar/minicpm-faster-release.aar"
    result = check_aar(aar)
    (DEMO / "libs").mkdir(exist_ok=True)
    shutil.copyfile(aar, DEMO / "libs" / AAR)
    subprocess.run(gradle + ["-p", "sdk-demo", "assembleDebug"] + options, cwd=ROOT, check=True)
    check_demo(aar, result)
    package(aar, result)


if __name__ == "__main__":
    main()
