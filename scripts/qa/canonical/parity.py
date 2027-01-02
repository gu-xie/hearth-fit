"""Canonical v1 release oracle. Always hash model data, never a client's digest."""

import hashlib
import json
import sys
from pathlib import Path
from zoneinfo import ZoneInfo

from measurements import GateError, require

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "docs/sync"))
import check_canonical as contract

ROLES = ("vault", "ios_store", "android_store", "ios_model", "android_model", "web")
RENDERED = ("ios_model", "android_model", "web")


def load(text):
    def integer(raw):
        n = int(raw)
        require(abs(n) < 2**53, "unsafe number")
        return n

    def reject(_):
        raise GateError("non-integer number")

    def unique(pairs):
        obj = dict(pairs)
        require(len(obj) == len(pairs), "duplicate JSON key")
        return obj

    return json.loads(text, object_pairs_hook=unique, parse_int=integer, parse_float=reject,
                      parse_constant=reject)


def live(records):
    require(type(records) is list, "missing row list")
    result = {}
    for row in records:
        key = row["kind"], row["id"]
        require(key[0] in ("day", "sources", "today", "workout") and type(key[1]) is str
                and key[1] and type(row["data"]) is dict, "invalid live record")
        require(key not in result, "duplicate live record")
        result[key] = row
    return result


def digest(records, zone):
    obj = dict(version=1, reporting_time_zone=zone, records=records)
    return hashlib.sha256(contract.encode(obj)).hexdigest()


def model_hashes(capture, role):
    require(capture["version"] == 1 and type(capture["version"]) is int, "wrong version")
    rows = live(capture["records"])
    zone = capture["reporting_time_zone"]
    ZoneInfo(zone)
    today = rows["today", "today"]
    require(capture["reporting_date"] == today["data"]["date"] and ("sources", "all") in rows,
            role + " missing source counts or wrong Today date")
    state = contract.normalize(rows, zone)
    hashes = {name: value["sha256"] for name, value in state["screens"].items()}
    workouts = [r for r in state["records"] if r["kind"] == "workout"]
    hashes["workout_details"] = digest(workouts, zone)
    if role in RENDERED:
        screens = capture["screens"]
        require(set(screens) == set(hashes) - {"snapshot"}, role + " missing rendered screen")
        for name, screen in screens.items():
            selected = live(screen["records"])
            # Normalize the actual selection without re-filtering it. A stale extra
            # row must fail even when it is outside the correct reporting window.
            injected = ("today", "today") not in selected
            selected.setdefault(("today", "today"), today)
            normalized = contract.normalize(selected, zone)["records"]
            if injected:
                normalized = [r for r in normalized if r["kind"] != "today"]
            require(digest(normalized, zone) == hashes[name], role + " disagrees on " + name)
            if name.startswith("journal_"):
                require(contract.encode(screen["totals"]) ==
                        contract.encode(state["screens"][name]["totals"]),
                        role + " wrong totals on " + name)
    return hashes


def compare(captures, expected=None):
    require(set(captures) == set(ROLES), "need all six independent captures")
    vault = captures["vault"]
    revision = vault["revision"]
    require(type(revision) is int and revision > 0, "invalid revision")
    context = ("revision", "reporting_date", "reporting_time_zone")
    reference = model_hashes(vault, "vault")
    if expected is not None:
        for name, screen in expected["screens"].items():
            require(reference[name] == screen["sha256"], "vault differs from contract on " + name)
    for role in ROLES[1:]:
        capture = captures[role]
        require(type(capture["revision"]) is int and all(capture[k] == vault[k] for k in context),
                role + " revision, date or zone mismatch")
        actual = model_hashes(capture, role)
        for name in reference:
            require(reference[name] == actual[name], role + " differs from vault on " + name)
    return reference
