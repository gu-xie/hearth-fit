#!/usr/bin/env python3
"""Canonical v1 QA. Run fast on Linux, capture on a Mac, verify before signing."""

import argparse
import gzip
import hashlib
import shutil
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

from measurements import GateError, performance, require, storage
from native import OPERATIONS, android_volume, collect, measure_pages, run
from parity import ROOT, compare, contract, load, model_hashes
from scenario import CLOCKS, check_history

CARGO = ["cargo", "test", "--locked", "--manifest-path", "vault/Cargo.toml"]
DEVICES = ("android", "pro", "duo")
VERSION = "0.2.7"
SCALE = 4_800_002


def read(path):
    require(path.is_file(), "missing " + path.name)
    return load(path.read_text(encoding="utf-8"))


def publish(work):
    expected = read(contract.ROOT / "expected.json")
    require(contract.replay() == expected, "invalid contract vectors")
    run(ROOT, CARGO + ["-p", "pulsebridge-core", "--features", "analytics-v2", "--lib",
                       "web_analytics::tests::"], CANONICAL_QA_EXPORT=str(work))
    run(ROOT / "cloud", ["npm", "test", "--", "canonicalWeb.test.ts"],
        CANONICAL_QA_EXPORT=str(work), WEB_CANONICAL_CAPTURE_DIR=str(work), DASHBOARD_VIDEO="")
    result = {}
    for op in OPERATIONS:
        vault = read(work / ("vault-" + op + ".json"))
        web = read(work / (("" if op in expected else "web-") + op + ".json"))
        if op in CLOCKS:
            check_history(vault, CLOCKS[op])
        else:
            pages = read(contract.ROOT / (op + ".json"))
            require(vault["revision"] == pages[-1]["response"]["revision"], "wrong vector revision")
        context = ("revision", "reporting_date", "reporting_time_zone")
        require(all(web[k] == vault[k] for k in context), "web context mismatch")
        hashes = model_hashes(vault, "vault")
        require(hashes == model_hashes(web, "web"), "web diverged on " + op)
        if op in expected:
            for name, screen in expected[op]["screens"].items():
                require(hashes[name] == screen["sha256"], "wrong vector on " + name)
        result[op] = {"vault": vault, "web": web}
    require(result["midnight"]["vault"]["revision"] > result["new_year"]["vault"]["revision"],
            "midnight did not advance revision")
    return result


def capture(work, args):
    observations = publish(work)
    if args.command == "fast":
        return {op: model_hashes(o["web"], "web") for op, o in observations.items()}
    require(args.pro != args.duo, "two distinct simulators required")
    run(ROOT, CARGO + ["-p", "pulsebridge-server", "--test", "canonical_feed_tests",
                       "new_year_health_connect_nights_survive_interleaved_imports_and_vault_restart", "--", "--exact"])
    run(ROOT, CARGO + ["-p", "pulsebridge-server", "--test", "canonical_feed_tests",
                       "health_connect_provider_to_vault", "--", "--ignored", "--exact"])
    run(ROOT, ["swift", "test", "--filter", "canonicalReplica"])
    android = collect("android", args.android, work)
    result = {}
    raw = {}
    for name in ("pro", "duo"):
        ios = collect("ios", getattr(args, name), work)
        raw[name] = {op: {**models, **ios[op], **android[op]} for op, models in observations.items()}
        result[name] = verify_cases(raw[name])
    require(result["pro"] == result["duo"], "simulator disagreement")
    if args.evidence:
        args.evidence.mkdir(mode=0o700, parents=True, exist_ok=True)
        with (args.evidence / "captures.json").open("xb") as output:
            output.write(contract.encode(raw))
    return result


def verify_cases(cases):
    require(set(cases) == set(OPERATIONS), "incomplete capture set")
    expected = contract.replay()
    for op, clock in CLOCKS.items():
        check_history(cases[op]["vault"], clock)
    require(cases["midnight"]["vault"]["revision"] > cases["new_year"]["vault"]["revision"],
            "no midnight transition")
    return {op: compare(value, expected.get(op)) for op, value in cases.items()}


def volume(evidence=None, device=None, full=False, seed=False):
    env = os.environ.copy()
    if evidence and not device:
        evidence.mkdir(mode=0o700, parents=True, exist_ok=True)
        path = evidence / "vault.jsonl"
        env["CANONICAL_VOLUME_ROWS"] = str(path.resolve())
    command = ["cargo", "run", "--release", "--locked", "--manifest-path",
               "vault/Cargo.toml", "-p", "pulsebridge-core", "--example", "canonical_release"]
    env.pop("CANONICAL_PHONE_PAGES", None)
    env.pop("CANONICAL_ANDROID_ENCODING", None)
    if device and device.startswith("emulator-"):
        env["CANONICAL_ANDROID_ENCODING"] = "1"
    if device:
        env["CANONICAL_PHONE_PAGES"] = "1"
    with subprocess.Popen(command, cwd=ROOT, env=env, stdout=subprocess.PIPE,
                          stdin=subprocess.DEVNULL) as host:
        try:
            if device:
                port = int(host.stdout.readline())
                if seed:
                    samples = measure_pages(device, port, full=True, extra=["-e", "seedJournal", "true"])
                elif full and evidence and device.startswith("emulator-"):
                    samples = android_volume(device, port, evidence)
                else:
                    samples = measure_pages(device, port, full, evidence=evidence)
            data = host.stdout.read()
            require(host.wait() == 0, "Vault volume probe failed")
        finally:
            if host.poll() is None:
                host.terminate()
    if evidence and not device:
        with path.open("rb") as rows, gzip.open(str(path) + ".gz", "xb", compresslevel=1) as out:
            shutil.copyfileobj(rows, out)
        path.unlink()
    result = load(data.decode())
    require(result["records"] == SCALE, "wrong pinned row count")
    result["storage"] = storage(result["storage"])
    if device:
        result.update(samples)
    if device:
        require(result["concurrent_imports"] == (1 if full else 20), "missing concurrent import")
    if full:
        pull = result["full"]
        pull["writes"] = result["concurrent_imports"]
        delta = result["unchanged"]
        print(json.dumps(result, sort_keys=True), flush=True)
        from measurements import full_pull, unchanged
        full_pull(pull, SCALE)
        unchanged(delta, pull)
        return result
    times = result["durable_ns" if device else "pages_ns"]
    require(len(times) == 20 and all(type(n) is int and n > 0 for n in times), "missing 90-day reads")
    result["p95_ns"] = sorted(times)[18]
    print(json.dumps(result, sort_keys=True), flush=True)
    require(result["p95_ns"] < 500_000_000, "90-day p95 reached 500 ms")
    return result


def verify(candidate, evidence):
    # Never use a successful fast run or a small capture as release evidence.
    from volume import check_volume
    manifest = read(evidence / "manifest.json")
    require(manifest["version"] == VERSION and
            manifest["vault_sha256"] == hashlib.sha256(candidate.read_bytes()).hexdigest(),
            "wrong candidate binary")
    report = read(evidence / "captures.json")
    require(set(report) == {"pro", "duo"} and verify_cases(report["pro"]) == verify_cases(report["duo"]),
            "incomplete device matrix or simulator disagreement")
    from android_tabs import verify_tabs
    from cold import verify_series
    tabs = verify_tabs(evidence / "tabs")
    cold = {name: verify_series(evidence / "cold" / name) for name in ("pro", "duo")}
    require(cold["pro"]["video_sha256"] != cold["duo"]["video_sha256"], "reused simulator video")
    reference = volume()
    hashes = check_volume(evidence, reference)
    result = {"android_tabs": tabs, "ios_launches": cold, "storage": reference["storage"], "volume_hashes": hashes}
    for phone in DEVICES:
        run_data = read(evidence / (phone + ".json"))
        require(run_data["full"]["records"] == SCALE, "fixture-sized performance run")
        movie = evidence / (phone + ".mp4")
        require(movie.is_file(), "missing cold launch video")
        seconds = subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0",
            "-show_entries", "stream=duration", "-of", "csv=p=0", str(movie)])
        result[phone] = performance(run_data)
        require(float(seconds) * 1e9 >= result[phone]["offline_ns"], "incomplete cold launch video")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["fast", "capture", "volume", "pull", "web", "compare", "verify"])
    parser.add_argument("--vault", type=Path)
    parser.add_argument("--seed-journal", action="store_true",
                        help="retain the full pull for offline launch on an isolated Android test package")
    parser.add_argument("--evidence", type=Path, default=os.getenv("HEARTH_CANONICAL_EVIDENCE"))
    for device in DEVICES:
        parser.add_argument("--" + device)
    args = parser.parse_args()
    os.environ["PULSEBRIDGE_NO_KEYCHAIN"] = "1"
    if args.seed_journal and (args.command != "pull" or not args.android or args.evidence):
        parser.error("--seed-journal requires pull --android without an evidence directory")
    if args.command == "compare":
        if not args.evidence:
            parser.error("compare needs --evidence or HEARTH_CANONICAL_EVIDENCE")
        from volume import check_volume
        reference = volume()
        hashes = check_volume(args.evidence, reference)
        print(json.dumps(dict(storage=reference["storage"], volume_hashes=hashes), sort_keys=True))
        return
    if args.command == "web":
        if not args.evidence:
            parser.error("web needs --evidence or HEARTH_CANONICAL_EVIDENCE")
        directory = args.evidence.resolve()
        require((directory / "vault.jsonl.gz").is_file(), "run volume before web")
        run(ROOT, CARGO + ["--release", "-p", "pulsebridge-core", "--features", "analytics-v2",
                           "--lib", "canonical_web_volume", "--", "--ignored"],
            CANONICAL_WEB_VOLUME=str(directory))
        run(ROOT, ["node", "scripts/qa/canonical/web-volume.mjs", str(directory)])
        require((directory / "web.jsonl.gz").is_file(), "missing web capture")
        return
    if args.command in ("volume", "pull"):
        devices = [getattr(args, k) for k in DEVICES if getattr(args, k)]
        if len(devices) > 1:
            parser.error("measure one phone at a time")
        if args.command == "pull" and not devices:
            parser.error("pull needs one device")
        volume(args.evidence, devices[0] if devices else None, args.command == "pull", args.seed_journal)
        return
    if args.command == "verify":
        if not args.vault or not args.evidence:
            parser.error("verify needs --vault and --evidence or HEARTH_CANONICAL_EVIDENCE")
        result = verify(args.vault, args.evidence)
    else:
        if args.command == "capture" and not all(getattr(args, k) for k in DEVICES):
            parser.error("capture needs --android emulator-PORT --pro UDID --duo UDID")
        with tempfile.TemporaryDirectory(prefix="canonical-qa-") as directory:
            result = capture(Path(directory), args)
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    try:
        main()
    except GateError as exc:
        sys.exit("Canonical release blocked: " + str(exc))
    except (AssertionError, KeyError, IndexError, OSError, TypeError, ValueError, OverflowError, subprocess.SubprocessError):
        sys.exit("Canonical release blocked: invalid or incomplete observations")
