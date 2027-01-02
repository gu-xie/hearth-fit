"""Build and collect independent SQLCipher and browser fixture captures on an integrated checkout."""

import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

from measurements import require
from parity import ROOT, load

HERE = Path(__file__).resolve().parent
OPERATIONS = ("snapshot", "changes")


def run(work, command, **env):
    result = subprocess.run(command, cwd=work, env={**os.environ, **env},
                            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL)
    require(result.returncode == 0, command[0] + " failed during native canonical capture")


def stage(work, *paths):
    # Never copy app caches, signing credentials, local configuration or user data.
    for name in paths:
        src, dest = ROOT / name, work / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        if src.is_dir():
            shutil.copytree(src, dest, ignore=shutil.ignore_patterns(
                "build", ".build", ".swiftpm", ".gradle", ".kotlin", ".idea", "local.properties",
                "*.jks", "*.keystore", "*.properties.local", "keystore.properties", ".env*"))
        else:
            shutil.copyfile(src, dest)


def ios(work, device):
    require(re.fullmatch(r"[A-Fa-f0-9-]{36}", device), "expected simulator UDID")
    stage(work, "HearthFit", "Package.swift", "Package.resolved", "vault/bridges/ios/PulseBridgeKit",
          "docs/sync/fixtures")
    tests = work / "Tests/HearthFitCoreTests"
    tests.mkdir(parents=True)
    shutil.copyfile(HERE / "native/CanonicalCapture.swift", tests / "CanonicalCapture.swift")
    run(work, ["xcodebuild", "test", "-scheme", "HearthFitCore",
               "-destination", "platform=iOS Simulator,id=" + device,
               "-derivedDataPath", str(work / "DerivedData"), "-parallel-testing-enabled", "NO",
               "-jobs", "2", "COMPILER_INDEX_STORE_ENABLE=NO", "DEBUG_INFORMATION_FORMAT=dwarf"])


def android(work, device):
    require(re.fullmatch(r"emulator-[0-9]+", device), "expected Android emulator")
    stage(work, "android", "vault/contracts", "docs/sync/fixtures", "HearthFit/CardioReport.bundle")
    project = work / "android"
    tests = project / "app/src/androidTest/java/app/hearthfit/android/ui/health"
    tests.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(HERE / "native/CanonicalCapture.kt", tests / "CanonicalCapture.kt")
    run(project, ["./gradlew", "--no-daemon", "--max-workers=2", "-Phearth.replicaGate",
                  ":app:assembleDebug", ":app:assembleDebugAndroidTest"])
    adb = ["adb", "-s", device]
    apks = project / "app/build/outputs/apk"
    for apk in ("debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"):
        run(apks, adb + ["install", "-r", "-t", apk])
    result = subprocess.check_output(adb + [
        "shell", "am", "instrument", "-w", "-e", "class",
        "app.hearthfit.android.ui.health.CanonicalCapture",
        "app.hearthfit.android.replicatest.test/androidx.test.runner.AndroidJUnitRunner",
    ], stderr=subprocess.DEVNULL)
    require(b"OK (1 test)" in result, "Android instrumentation did not complete")


def collect(platform, device=""):
    """Call inside a single owned virtual device session. Never reuse old output."""
    with tempfile.TemporaryDirectory(dir=Path.home() / "src", prefix="canonical-capture-") as directory:
        work = Path(directory)
        if platform == "web":
            run(ROOT / "cloud", ["npm", "test", "--", "canonicalWeb.test.ts"],
                WEB_CANONICAL_CAPTURE_DIR=str(work), DASHBOARD_VIDEO="")
            return {op: {"web": load((work / (op + ".json")).read_text())} for op in OPERATIONS}
        if platform == "ios":
            ios(work, device)
        else:
            android(work, device)
        result = {}
        for op in OPERATIONS:
            result[op] = {}
            for role in (platform + "_store", platform + "_model"):
                file = role + "-" + op + ".json"
                if platform == "ios":
                    raw = (work / file).read_bytes()
                else:
                    raw = subprocess.check_output(["adb", "-s", device, "exec-out", "run-as",
                        "app.hearthfit.android.replicatest", "cat", "cache/" + file], stderr=subprocess.DEVNULL)
                result[op][role] = load(raw.decode("utf-8"))
        return result
