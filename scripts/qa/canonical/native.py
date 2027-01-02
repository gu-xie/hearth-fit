"""Build and collect independent SQLCipher and browser fixture captures on an integrated checkout."""

import gzip
import json
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

from measurements import require
from parity import ROOT, load
from scenario import CLOCKS
from mark_journal import instrument

HERE = Path(__file__).resolve().parent
OPERATIONS = ("snapshot", "changes", *CLOCKS)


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
                "build", ".build", ".cxx", ".swiftpm", ".gradle", ".kotlin", ".idea", "local.properties",
                "*.jks", "*.keystore", "*.properties.local", "keystore.properties", ".env*"))
        else:
            shutil.copyfile(src, dest)


def inputs(work, exports):
    for case in CLOCKS:
        name = case + ".json"
        shutil.copyfile(exports / name, work / "docs/sync/fixtures/canonical-v1" / name)


def ios(work, device, exports=None, port=None, full=False):
    require(re.fullmatch(r"[A-Fa-f0-9-]{36}", device), "expected simulator UDID")
    stage(work, "HearthFit", "Package.swift", "Package.resolved", "vault/bridges/ios/PulseBridgeKit",
          "docs/sync/fixtures")
    # The simulator-only account fixture references this UI launcher, excluded by SwiftPM.
    shutil.copyfile(work / "HearthFit/UI/AccountWebAuthSession.swift",
                    work / "HearthFit/Core/AccountWebAuthSession.swift")
    tests = work / "Tests/HearthFitCoreTests"
    tests.mkdir(parents=True)
    if port is None:
        inputs(work, exports)
        name = "CanonicalCapture.swift"
    else:
        (work / "qa-port").write_text(str(port))
        if full:
            (work / "qa-full").touch()
        name = "CanonicalPages.swift"
        shutil.copyfile(HERE / "native/CanonicalVolume.swift", tests / "CanonicalVolume.swift")
    shutil.copyfile(HERE / "native" / name, tests / name)
    run(work, ["xcodebuild", "test", "-scheme", "HearthFitCore-Package",
               "-destination", "platform=iOS Simulator,id=" + device,
               "-derivedDataPath", str(work / "DerivedData"), "-parallel-testing-enabled", "NO",
               "-jobs", "2", "COMPILER_INDEX_STORE_ENABLE=NO", "DEBUG_INFORMATION_FORMAT=dwarf"])


def android(work, device, exports):
    require(re.fullmatch(r"emulator-[0-9]+", device), "expected Android emulator")
    stage(work, "android", "vault/contracts", "vault/bridges/ios/PulseBridgeKit/Sources/CanonicalWire", "docs/sync/fixtures", "HearthFit/CardioReport.bundle")
    project = work / "android"
    inputs(work, exports)
    instrument(project)
    tests = project / "app/src/androidTest/java/app/hearthfit/android/ui/health"
    tests.mkdir(parents=True, exist_ok=True)
    for file in (HERE / "native").glob("*.kt"):
        shutil.copyfile(file, tests / file.name)
    run(project, ["./gradlew", "--no-daemon", "--max-workers=2", "-Phearth.replicaGate",
                  ":app:assembleDebug", ":app:assembleDebugAndroidTest"])
    adb = ["adb", "-s", device]
    apks = project / "app/build/outputs/apk"
    for apk in ("debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"):
        run(apks, adb + ["install", "-r", "-t", apk])
    def test(name, *args):
        return subprocess.check_output(adb + [
            "shell", "am", "instrument", "-w", "-e", "class",
            "app.hearthfit.android.ui.health." + name, *args,
            "app.hearthfit.android.replicatest.test/androidx.test.runner.AndroidJUnitRunner",
        ], stderr=subprocess.DEVNULL)

    require(b"OK (1 test)" in test("CanonicalCapture"), "Android capture failed")
    for index in range(4):
        for fault in ("before", "after"):
            phase = f"{index}-{fault}"
            result = test("CanonicalFaults", "-e", "boundary", phase)
            marker = read_android(device, "boundary")
            require(b"Process crashed" in result and marker == phase.encode(), "wrong process death")
    result = test("CanonicalFaults", "-e", "boundary", "4-verify")
    require(b"OK (1 test)" in result, "Android did not converge")


def read_android(device, file, directory="cache"):
    return subprocess.check_output(["adb", "-s", device, "exec-out", "run-as",
        "app.hearthfit.android.replicatest", "cat", directory + "/" + file], stderr=subprocess.DEVNULL)


def collect(platform, device, exports):
    # The simulator test bundle reads the staged inputs via #filePath. Keep
    # them under the developer home, outside the host-only temporary sandbox.
    with tempfile.TemporaryDirectory(dir=Path.home(), prefix="canonical-capture-") as directory:
        work = Path(directory)
        if platform == "ios":
            ios(work, device, exports)
        else:
            android(work, device, exports)
        result = {}
        for op in OPERATIONS:
            result[op] = {}
            for role in (platform + "_store", platform + "_model"):
                file = role + "-" + op + ".json"
                raw = (work / file).read_bytes() if platform == "ios" else read_android(device, file)
                result[op][role] = load(raw.decode("utf-8"))
        return result


def join_volume(evidence, role, path, header):
    evidence.mkdir(parents=True, exist_ok=True)
    with (evidence / (role + ".jsonl.gz")).open("xb") as out, path.open("rb") as source:
        out.write(gzip.compress((json.dumps(dict(header, role=role)) + "\n").encode()))
        shutil.copyfileobj(source, out)


def measure_pages(device, port, full=False, extra=(), evidence=None):
    def results(read):
        result = dict(durable_ns=load(read("durable.json")), phases=load(read("phases.json")))
        if full:
            result.update(full=load(read("pull.json")), unchanged=load(read("unchanged.json")))
        return result

    if not device.startswith("emulator-"):
        with tempfile.TemporaryDirectory(dir=Path.home(), prefix="canonical-pages-") as directory:
            work = Path(directory)
            if full and evidence:
                (work / "qa-export").touch()
            ios(work, device, port=port, full=full)
            if full and evidence:
                header = load((work / "volume.json").read_text())
                for role in ("ios_store", "ios_model"):
                    join_volume(evidence, role, work / (role + ".body.gz"), header)
            return results(lambda file: (work / file).read_text())
    require(re.fullmatch(r"emulator-[0-9]+", device), "expected emulator serial")
    adb = ["adb", "-s", device]
    local = subprocess.check_output(adb + ["reverse", "tcp:0", f"tcp:{port}"]).decode().strip()
    require(local.isdecimal(), "could not allocate loopback bridge")
    try:
        result = subprocess.check_output(adb + [
            "shell", "am", "instrument", "-w", "-e", "class",
            "app.hearthfit.android.ui.health.CanonicalPages", "-e", "port", local,
            "-e", "full", str(full).lower(), *extra,
            "app.hearthfit.android.replicatest.test/androidx.test.runner.AndroidJUnitRunner",
        ], stderr=subprocess.DEVNULL)
        require(b"OK (1 test)" in result, "Android 90-day transport or publication failed")
        return results(lambda file: read_android(device, file, "files").decode())
    finally:
        subprocess.check_call(adb + ["reverse", "--remove", "tcp:" + local])


def android_volume(device, port, evidence):
    """Collect closed gzip files after the encrypted database has been released."""
    result = measure_pages(device, port, full=True, extra=["-e", "export", "true"])
    adb = ["adb", "-s", device, "exec-out", "run-as", "app.hearthfit.android.replicatest"]
    header = load(subprocess.check_output(adb + ["cat", "files/volume.json"]).decode())
    evidence.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=evidence) as tmp:
        for role in ("android_store", "android_model"):
            path = Path(tmp) / (role + ".body.gz")
            size = int(subprocess.check_output(adb + ["stat", "-c", "%s", "files/" + path.name]))
            with path.open("xb") as out:
                subprocess.run(adb + ["cat", "files/" + path.name], stdout=out, check=True)
            # A disconnected adb exec-out can return success with no bytes.
            # Check the device body itself before adding a valid gzip header.
            require(path.stat().st_size == size > 0, "incomplete Android stream")
            subprocess.run(["gzip", "-t", path], check=True)
            join_volume(evidence, role, path, header)
            subprocess.run(adb + ["rm", "files/" + path.name], check=True)
    return result
