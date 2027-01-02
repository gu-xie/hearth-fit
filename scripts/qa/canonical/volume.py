"""Verify unbounded sorted model streams without materializing millions of rows in RAM."""

import gzip
import hashlib
from concurrent.futures import ProcessPoolExecutor
from datetime import date

from measurements import require
from parity import RENDERED, ROLES, contract, live, load

SCREENS = ("snapshot", "today", "week", "journal_30d", "journal_12m", "journal_all",
           "muscles", "health", "workout_details")


class Digest:
    def __init__(self):
        self.hash = hashlib.sha256(b'{"records":[')
        self.count = 0
        self.dates = set()
        self.active = 0

    def add(self, encoded, data):
        if self.count:
            self.hash.update(b",")
        self.hash.update(encoded)
        self.count += 1
        if "active_ms" in data:
            self.active += data["active_ms"]
            self.dates.add(data["date"])

    def finish(self, zone):
        self.hash.update(b'],"reporting_time_zone":' + contract.encode(zone) + b',"version":1}')
        return self.hash.hexdigest()

    def totals(self):
        return dict(workouts=self.count, active_days=len(self.dates), active_ms=self.active)


def stream(lines, role, reference):
    header = load(next(lines, "{}"))
    for k in ("revision", "reporting_date", "reporting_time_zone"):
        require(header[k] == reference[k], role + " wrong volume context")
    require(type(header["version"]) is int and header["version"] == 1 and header["role"] == role, "invalid volume header")
    today = date.fromisoformat(header["reporting_date"])
    anniversary = contract.anniversary_of(today)
    previous = None
    hashes = {k: Digest() for k in SCREENS}
    for line in lines:
        item = load(line)
        row = item["record"]
        key = next(iter(live([row])))
        require(previous is None or previous < key, role + " duplicate or unordered volume row")
        previous = key
        normalized = contract.semantic_row(*key, row)
        encoded = contract.encode(normalized)
        selected = {name for name in SCREENS if contract.includes(name, normalized, today, anniversary)}
        if row["kind"] == "workout":
            selected.add("workout_details")
        if role in RENDERED:
            # Stream is the outer join by key of the actual screen selections.
            # Extra rows, missing rows and detail-only changes must all fail.
            require(set(item["screens"]) == selected - {"snapshot"}, role + " wrong volume selection")
            for name, actual in item["screens"].items():
                require((actual["kind"], actual["id"]) == key, role + " mismatched screen identity")
                # The common case already has contract byte order. Comparing
                # bytes also distinguishes JSON false/true from integers.
                if contract.encode(actual) != encoded:
                    require(contract.encode(contract.semantic_row(*key, actual)) == encoded,
                            role + " volume drift on " + name)
        for name in selected:
            hashes[name].add(encoded, normalized["data"])
    require(hashes["snapshot"].count == reference["records"], role + " incomplete volume")
    if role in RENDERED:
        totals = {k: h.totals() for k, h in hashes.items() if k.startswith("journal_")}
        require(contract.encode(header["totals"]) == contract.encode(totals), role + " volume totals")
    result = {k: h.finish(header["reporting_time_zone"]) for k, h in hashes.items()}
    require(result["snapshot"] == reference["snapshot"], role + " differs from Vault SQLCipher")
    return result


def read_stream(path, role, reference):
    with gzip.open(path, "rt", encoding="utf-8") as source:
        return stream(source, role, reference)


def check_volume(directory, reference):
    # Each process owns one gzip stream. Only the final nine digests cross
    # process boundaries. All six inputs must pass independent validation.
    paths = {role: directory / (role + ".jsonl.gz") for role in ROLES}
    for role, path in paths.items():
        require(path.is_file(), "missing scale capture for " + role)
    with ProcessPoolExecutor(max_workers=len(paths)) as pool:
        checks = {role: pool.submit(read_stream, path, role, reference) for role, path in paths.items()}
        expected = checks["vault"].result()
        for role, check in checks.items():
            require(check.result() == expected, role + " volume screen mismatch")
    return expected
