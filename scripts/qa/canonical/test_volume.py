import copy
import unittest
import gzip
import tempfile
from pathlib import Path

from parity import GateError, ROLES, contract, model_hashes
from test_parity import captures_for
from volume import check_volume, stream


def lines(role, capture):
    screens = capture.get("screens", {})
    header = {key: value for key, value in capture.items() if key not in ("screens", "records")}
    header["role"] = role
    header["totals"] = {key: value["totals"] for key, value in screens.items() if key.startswith("journal")}
    yield contract.encode(header)
    for record in capture["records"]:
        actual = {name: row for name, value in screens.items() for row in value["records"]
                  if row["id"] == record["id"] and row["kind"] == record["kind"]}
        yield contract.encode(dict(record=record, screens=actual))


class Volume(unittest.TestCase):
    def setUp(self):
        self.captures = captures_for(contract.replay()["changes"], 12)
        vault = self.captures["vault"]
        self.hashes = model_hashes(vault, "vault")
        self.reference = dict(vault, records=len(vault["records"]), snapshot=self.hashes["snapshot"])

    def test_streaming_matches_contract(self):
        for role in ROLES:
            actual = stream(lines(role, self.captures[role]), role, self.reference)
            self.assertEqual(actual, self.hashes)

    def test_all_compressed_streams_are_required(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for role in ROLES:
                with self.assertRaises(GateError):
                    check_volume(root, self.reference)
                with gzip.open(root / (role + ".jsonl.gz"), "wb") as out:
                    for row in lines(role, self.captures[role]):
                        out.write(row + b"\n")
            self.assertEqual(check_volume(root, self.reference), self.hashes)
            with gzip.open(root / "web.jsonl.gz", "ab") as out:
                out.write(list(lines("web", self.captures["web"]))[-1] + b"\n")
            with self.assertRaises(GateError):
                check_volume(root, self.reference)

    def test_volume_rejects_incomplete_or_divergent_models(self):
        for fault in ("count", "order", "duplicate", "totals", "details", "membership", "revision"):
            capture = copy.deepcopy(self.captures["ios_model"])
            records = capture["records"]
            screens = capture["screens"]
            if fault == "count":
                records.pop()
            elif fault == "order":
                records.reverse()
            elif fault == "duplicate":
                records.append(records[-1])
            elif fault == "totals":
                screens["journal_12m"]["totals"]["active_ms"] += 1
            elif fault == "details":
                screens["workout_details"]["records"][0]["data"]["hr"]["mean_bpm"] += 1
            elif fault == "membership":
                screens["week"]["records"].pop()
            else:
                capture["revision"] += 1
            with self.subTest(fault=fault), self.assertRaises(GateError):
                stream(lines("ios_model", capture), "ios_model", self.reference)
