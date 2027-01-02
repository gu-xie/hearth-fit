#!/usr/bin/env python3
"""Run the v1 release gate against an isolated candidate and serial native probes."""

import argparse
import json
import os
import subprocess
import sys
import tempfile
from contextlib import contextmanager
from pathlib import Path

from faults import faults
from measurements import GateError, performance, require
from native import collect
from parity import compare, contract, load
from scenario import CLOCKS, HC, NIGHTS, TRACE, ZONE, check_history, imports, night

PHONES = ("android", "ios")


class Driver:
    """Private request/response pipes. No payload, cursor or device output goes to logs."""

    def __init__(self, executable, workspace):
        self.executable = executable
        self.workspace = workspace

    def __call__(self, role, action, **args):
        request = dict(role=role, action=action, **args)
        child = subprocess.run([self.executable], cwd=self.workspace, input=contract.encode(request),
                               stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                               env={**os.environ, "PULSEBRIDGE_NO_KEYCHAIN": "1"})
        require(child.returncode == 0, role + " " + action + " failed")
        return load(child.stdout.decode("utf-8"))


@contextmanager
def device(driver, phone):
    try:
        status = driver(phone, "boot")
        require(status["virtual_devices"] == 1 and status["platform"] == phone,
                "need one isolated virtual device")
        yield status["device_id"]
    finally:
        require(driver(phone, "shutdown") == {"virtual_devices": 0}, "device still running")


def capture(driver, roles, case, **params):
    return {role: driver(role, "capture", case=case, **params) for role in roles}


def run(driver, binary, fixtures=collect):
    # Explicit clock, disposable vault, no account discovery and no live device reads.
    expected = load((contract.ROOT / "expected.json").read_text())
    require(contract.replay() == expected, "invalid canonical fixtures")
    metrics = {}
    try:
        ready = driver("vault", "start", binary=str(binary), zone=ZONE, now_ms=CLOCKS["new_year"])
        require(ready == {"records": 0, "version": "0.2.6"}, "expected an empty candidate vault")
        # The Android provider reads a synthetic SDK session. Preserve its identity
        # through pending persistence and the actual upload, including the ack.
        with device(driver, "android"):
            for index, (source, batch) in enumerate(imports()):
                role = "android" if source == HC else "vault"
                result = driver(role, "import", source=source, batch=batch, sequence=index)
                require(result["acknowledged"] is True, "unacknowledged import")
                traced = [s for s in batch.get("sleep_sessions", []) if s["origin_record_id"] == TRACE]
                if role == "android" and traced:
                    for stage in ("provider", "persisted", "uploaded"):
                        require(result[stage] == traced[0], "session changed at " + stage)
        require(driver("vault", "raw", source=HC, id=TRACE) == night(NIGHTS[-1], True),
                "provider session missing after Apple backfill")
        cases = {}
        previous = 0
        for name, clock in CLOCKS.items():
            revision = driver("vault", "freeze", now_ms=clock)["revision"]
            require(revision >= previous and (name != "midnight" or revision > previous),
                    "rollover did not advance the revision")
            previous = revision
            cases[name] = dict(revision=revision, now_ms=clock)
        captures = {name: capture(driver, ("vault", "web"), name, **params)
                    for name, params in cases.items()}
        vectors = fixtures("web")
        for op in ("snapshot", "changes"):
            pages = load((contract.ROOT / (op + ".json")).read_text())
            revision = pages[-1]["response"]["revision"]
            vectors[op].update(capture(driver, ("vault",), op, revision=revision, pages=pages))
        for phone in PHONES:
            with device(driver, phone) as device_id:
                native = fixtures(phone, device_id)
                for op, observations in vectors.items():
                    observations.update(native[op])
                for name, params in cases.items():
                    captures[name].update(capture(driver, (phone + "_store", phone + "_model"),
                                                  name, **params))
                metrics[phone] = {"committed_pages": faults(
                    lambda action, **args: driver(phone, action, **args))}
                # Separate cold namespace. Pin the snapshot, ingest against the
                # following revision and quiesce before the unchanged relaunch.
                measurement = driver(phone, "benchmark", days=90, samples=20)
                metrics[phone].update(performance(measurement))
        for name, observations in captures.items():
            vault = observations["vault"]
            require(vault["revision"] == cases[name]["revision"], "unrequested revision")
            check_history(vault, CLOCKS[name])
            compare(observations)
        for name, observations in vectors.items():
            pages = load((contract.ROOT / (name + ".json")).read_text())
            require(observations["vault"]["revision"] == pages[-1]["response"]["revision"],
                    "wrong fixture revision")
            compare(observations, expected[name])
        return metrics
    finally:
        require(driver("vault", "stop") == {"running": False}, "candidate vault still running")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--vault", type=Path, required=True, help="unpacked candidate executable")
    parser.add_argument("--driver", type=Path, default=os.getenv("HEARTH_CANONICAL_DRIVER"),
                        help="native release test driver (or HEARTH_CANONICAL_DRIVER)")
    args = parser.parse_args()
    if not args.driver or not args.driver.is_file() or not os.access(args.driver, os.X_OK):
        parser.error("an executable native release driver is required")
    if not args.vault.is_file() or not os.access(args.vault, os.X_OK):
        parser.error("an executable candidate vault is required")
    with tempfile.TemporaryDirectory(prefix="canonical-qa-") as workspace:
        metrics = run(Driver(args.driver.resolve(), workspace), args.vault.resolve())
    print(json.dumps(metrics, sort_keys=True))


if __name__ == "__main__":
    try:
        main()
    except GateError as exc:
        sys.exit("Canonical release blocked: " + str(exc))
    except (AssertionError, KeyError, IndexError, OSError, TypeError, ValueError, OverflowError, subprocess.SubprocessError):
        sys.exit("Canonical release blocked: invalid or incomplete observations")
