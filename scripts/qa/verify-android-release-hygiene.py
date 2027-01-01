#!/usr/bin/env python3
"""Permanent RC check: Android release APK hygiene (no staging URL or debug override).

Builds (optional --build) and inspects the Android RELEASE APK using apkanalyzer +
full APK/DEX binary string scanning to prove:
  1. Neither 'staging-app.hearthfit.app' nor 'hearth.accountControlPlaneUrl' appears
     anywhere in the release APK (DEX, resources, manifest, assets).
  2. Release BuildConfig points strictly at 'https://app.hearthfit.app' (DEBUG=false,
     BUILD_TYPE="release") and the release DEX contains 'https://app.hearthfit.app'
     with no staging account URLs.
  3. AndroidManifest debuggable flag is false (via apkanalyzer when installed).
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path
from typing import Any

FORBIDDEN_STRINGS = (
    "staging-app.hearthfit.app",
    "hearth.accountControlPlaneUrl",
    "hearth.debugGeminiEndpoint",
    "ws://127.0.0.1",
)
EXPECTED_PROD_URL = "https://app.hearthfit.app"
ALLOWED_RELEASE_HEARTHFIT_URLS = {
    "https://app.hearthfit.app",
    "https://relay.hearthfit.app",
    "https://hearthfit.app",
    "https://www.hearthfit.app",
}


def find_apkanalyzer() -> str | None:
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(env_key)
        if root:
            candidate = Path(root) / "cmdline-tools" / "latest" / "bin" / "apkanalyzer"
            if candidate.is_file() and os.access(candidate, os.X_OK):
                return str(candidate)
    default_mac = Path.home() / "Library" / "Android" / "sdk" / "cmdline-tools" / "latest" / "bin" / "apkanalyzer"
    if default_mac.is_file() and os.access(default_mac, os.X_OK):
        return str(default_mac)
    return shutil.which("apkanalyzer")


def _run_apkanalyzer(apkanalyzer: str, args: list[str]) -> tuple[int, str, str]:
    env = dict(os.environ)
    if not env.get("JAVA_HOME"):
        brew_jdk = Path("/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home")
        if brew_jdk.is_dir():
            env["JAVA_HOME"] = str(brew_jdk)
    if not env.get("ANDROID_HOME"):
        default_sdk = Path.home() / "Library" / "Android" / "sdk"
        if default_sdk.is_dir():
            env["ANDROID_HOME"] = str(default_sdk)
            env["ANDROID_SDK_ROOT"] = str(default_sdk)
    proc = subprocess.run(
        [apkanalyzer, *args],
        capture_output=True,
        text=True,
        env=env,
        check=False,
    )
    return proc.returncode, proc.stdout.strip(), proc.stderr.strip()


def inspect_build_config_java(path: Path) -> dict[str, Any]:
    """Verify generated release BuildConfig.java points strictly at production."""
    text = path.read_text(encoding="utf-8")
    errors: list[str] = []

    url_match = re.search(
        r'public\s+static\s+final\s+String\s+ACCOUNT_CONTROL_PLANE_URL\s*=\s*"([^"]+)"\s*;',
        text,
    )
    url_val = url_match.group(1) if url_match else None
    if url_val != EXPECTED_PROD_URL:
        errors.append(
            f"BuildConfig.java ACCOUNT_CONTROL_PLANE_URL is {url_val!r}, expected {EXPECTED_PROD_URL!r}"
        )

    debug_match = re.search(r"public\s+static\s+final\s+boolean\s+DEBUG\s*=\s*(true|false)\s*;", text)
    debug_val = debug_match.group(1) if debug_match else None
    if debug_val != "false":
        errors.append(f"BuildConfig.java DEBUG is {debug_val!r}, expected 'false'")

    bt_match = re.search(r'public\s+static\s+final\s+String\s+BUILD_TYPE\s*=\s*"([^"]+)"\s*;', text)
    bt_val = bt_match.group(1) if bt_match else None
    if bt_val != "release":
        errors.append(f"BuildConfig.java BUILD_TYPE is {bt_val!r}, expected 'release'")

    gemini_match = re.search(
        r'public\s+static\s+final\s+String\s+DEBUG_GEMINI_LIVE_ENDPOINT\s*=\s*"([^"]*)"\s*;',
        text,
    )
    if gemini_match is not None and gemini_match.group(1) != "":
        errors.append(
            f"BuildConfig.java DEBUG_GEMINI_LIVE_ENDPOINT is {gemini_match.group(1)!r}, expected empty string"
        )

    for forbidden in FORBIDDEN_STRINGS:
        if forbidden in text:
            errors.append(f"Forbidden string {forbidden!r} found in {path}")

    return {
        "path": str(path),
        "account_control_plane_url": url_val,
        "debug": debug_val,
        "build_type": bt_val,
        "passed": len(errors) == 0,
        "errors": errors,
    }


def scan_release_apk(
    apk_path: Path,
    *,
    build_config_java: Path | None = None,
    use_apkanalyzer: bool = True,
) -> dict[str, Any]:
    """Scan a release APK (ZIP + DEX strings + apkanalyzer) for staging leaks."""
    if not apk_path.is_file():
        raise FileNotFoundError(f"Release APK not found: {apk_path}")

    errors: list[str] = []
    forbidden_hits: list[dict[str, str]] = []
    dex_hearthfit_urls: set[str] = set()
    dex_entries: list[str] = []

    with zipfile.ZipFile(apk_path, "r") as zf:
        for info in zf.infolist():
            raw = zf.read(info.filename)
            is_dex = info.filename.endswith(".dex")
            if is_dex:
                dex_entries.append(info.filename)

            for needle in FORBIDDEN_STRINGS:
                utf8_hit = needle.encode("utf-8") in raw
                utf16_hit = needle.encode("utf-16le") in raw
                if utf8_hit or utf16_hit:
                    hit = {"entry": info.filename, "string": needle}
                    forbidden_hits.append(hit)
                    errors.append(f"Forbidden string {needle!r} found in APK entry {info.filename}")

            if is_dex:
                for match in re.findall(rb"https?://[A-Za-z0-9._-]*hearthfit\.app(?:/[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]*)?", raw):
                    url = match.decode("ascii", "ignore").rstrip("/")
                    dex_hearthfit_urls.add(url)

    if not dex_entries:
        errors.append("No classes*.dex entries found inside APK")

    if EXPECTED_PROD_URL not in dex_hearthfit_urls:
        errors.append(f"Expected production URL {EXPECTED_PROD_URL!r} not found in release DEX strings")

    for url in sorted(dex_hearthfit_urls):
        origin = "/".join(url.split("/")[:3])
        if "staging" in origin.lower() or origin not in ALLOWED_RELEASE_HEARTHFIT_URLS:
            errors.append(f"Unexpected non-production hearthfit.app URL in release DEX: {url!r}")

    apkanalyzer_info: dict[str, Any] = {"available": False}
    if use_apkanalyzer:
        tool = find_apkanalyzer()
        if tool:
            apkanalyzer_info["available"] = True
            apkanalyzer_info["binary"] = tool

            rc_list, out_list, err_list = _run_apkanalyzer(tool, ["dex", "list", str(apk_path)])
            apkanalyzer_info["dex_list"] = out_list.splitlines() if out_list else []
            if rc_list != 0:
                errors.append(f"apkanalyzer dex list failed (rc={rc_list}): {err_list}")

            rc_dbg, out_dbg, err_dbg = _run_apkanalyzer(tool, ["manifest", "debuggable", str(apk_path)])
            apkanalyzer_info["manifest_debuggable"] = out_dbg
            if rc_dbg == 0 and out_dbg.lower() != "false":
                errors.append(f"Release APK manifest debuggable={out_dbg!r} (expected 'false')")

            # When R8 does not inline BuildConfig away, inspect its DEX bytecode too.
            rc_bc, out_bc, _ = _run_apkanalyzer(
                tool, ["dex", "code", "--class", "app.hearthfit.android.BuildConfig", str(apk_path)]
            )
            if rc_bc == 0 and out_bc:
                apkanalyzer_info["build_config_in_dex"] = True
                for needle in FORBIDDEN_STRINGS:
                    if needle in out_bc:
                        errors.append(f"Forbidden string {needle!r} found in BuildConfig DEX bytecode")
            else:
                apkanalyzer_info["build_config_in_dex"] = False

    build_config_info: dict[str, Any] | None = None
    if build_config_java is not None and build_config_java.is_file():
        build_config_info = inspect_build_config_java(build_config_java)
        if not build_config_info["passed"]:
            errors.extend(build_config_info["errors"])

    return {
        "check_id": "rc-perm-android-release-hygiene",
        "apk": str(apk_path),
        "passed": len(errors) == 0,
        "dex_entries": sorted(dex_entries),
        "dex_hearthfit_urls": sorted(dex_hearthfit_urls),
        "forbidden_hits": forbidden_hits,
        "build_config_java": build_config_info,
        "apkanalyzer": apkanalyzer_info,
        "errors": errors,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Build (optional) and verify the Android RELEASE APK contains no staging URL "
            "or hearth.accountControlPlaneUrl override, and points only at https://app.hearthfit.app."
        )
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory",
    )
    parser.add_argument(
        "--apk",
        type=Path,
        default=None,
        help="Path to release APK (default: auto-discover under android/app/build/outputs/apk/release/)",
    )
    parser.add_argument(
        "--build-config",
        type=Path,
        default=None,
        help="Optional path to generated release BuildConfig.java",
    )
    parser.add_argument(
        "--build",
        action="store_true",
        help="Run ./gradlew :app:assembleRelease with -Phearth.accountControlPlaneUrl=https://staging-app.hearthfit.app first",
    )
    parser.add_argument(
        "--no-apkanalyzer",
        action="store_true",
        help="Skip invoking apkanalyzer (useful for unit tests on synthetic APKs)",
    )
    parser.add_argument("--json-out", type=Path, help="Optional JSON output path")
    args = parser.parse_args(argv)

    repo_root = args.repo_root.expanduser().resolve()
    android_dir = repo_root / "android"

    if args.build:
        env = dict(os.environ)
        if not env.get("JAVA_HOME"):
            brew_jdk = Path("/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home")
            if brew_jdk.is_dir():
                env["JAVA_HOME"] = str(brew_jdk)
        if not env.get("ANDROID_HOME"):
            default_sdk = Path.home() / "Library" / "Android" / "sdk"
            if default_sdk.is_dir():
                env["ANDROID_HOME"] = str(default_sdk)
                env["ANDROID_SDK_ROOT"] = str(default_sdk)
        subprocess.run(
            [
                "./gradlew",
                ":app:assembleRelease",
                "-Phearth.accountControlPlaneUrl=https://staging-app.hearthfit.app",
                "-Phearth.debugGeminiEndpoint=ws://127.0.0.1:18999/ws",
                "--no-daemon",
            ],
            cwd=str(android_dir),
            env=env,
            check=True,
        )

    apk_path = args.apk
    if apk_path is None:
        release_dir = android_dir / "app" / "build" / "outputs" / "apk" / "release"
        candidates = [
            release_dir / "app-release.apk",
            release_dir / "app-release-unsigned.apk",
        ]
        apk_path = next((p for p in candidates if p.is_file()), None)
        if apk_path is None:
            print(f"ERROR: No release APK found under {release_dir}. Pass --build or --apk.", file=sys.stderr)
            return 2

    build_config_java = args.build_config
    if build_config_java is None:
        default_bc = (
            android_dir
            / "app"
            / "build"
            / "generated"
            / "source"
            / "buildConfig"
            / "release"
            / "app"
            / "hearthfit"
            / "android"
            / "BuildConfig.java"
        )
        if default_bc.is_file():
            build_config_java = default_bc

    result = scan_release_apk(
        apk_path.expanduser().resolve(),
        build_config_java=build_config_java.expanduser().resolve() if build_config_java else None,
        use_apkanalyzer=not args.no_apkanalyzer,
    )
    payload = json.dumps(result, indent=2)
    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(payload + "\n", encoding="utf-8")
    print(payload)
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
