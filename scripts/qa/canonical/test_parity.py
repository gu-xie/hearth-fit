import copy
import unittest

from parity import RENDERED, ROLES, GateError, compare, contract, load


def captures_for(state, revision):
    rows = state["records"]
    day = next(r["data"]["date"] for r in rows if r["kind"] == "today")
    captures = {}
    for role in ROLES:
        capture = dict(version=1, revision=revision, reporting_date=day, records=rows,
                       reporting_time_zone=state["reporting_time_zone"])
        if role in RENDERED:
            capture["screens"] = {
                name: dict(records=[rows[i] for i in s["indexes"]], totals=s.get("totals"))
                for name, s in state["screens"].items() if name != "snapshot"
            }
            capture["screens"]["workout_details"] = dict(
                records=[r for r in rows if r["kind"] == "workout"])
        captures[role] = load(contract.encode(capture))
    return captures


class Parity(unittest.TestCase):
    def setUp(self):
        self.expected = load((contract.ROOT / "expected.json").read_text())
        self.captures = captures_for(self.expected["snapshot"], 10)

    def test_contract_golden_and_replay(self):
        self.assertEqual(contract.replay(), self.expected)
        for op, state in self.expected.items():
            page = load((contract.ROOT / (op + ".json")).read_text())[-1]["response"]
            captures = captures_for(state, page["revision"])
            captures["ios_store"]["records"].reverse()
            for row in captures["android_model"]["screens"]["workout_details"]["records"]:
                row["data"]["sources"].reverse()
                row["revision"] = 55
            self.assertEqual(compare(captures, state)["snapshot"], state["screens"]["snapshot"]["sha256"])

    def test_no_missing_capture_or_context_skew(self):
        for key, value in [("revision", 11), ("reporting_time_zone", "UTC"),
                           ("reporting_date", "2026-11-02")]:
            captures = copy.deepcopy(self.captures)
            captures["ios_store"][key] = value
            with self.assertRaises(GateError):
                compare(captures)
        del self.captures["web"]
        with self.assertRaises(GateError):
            compare(self.captures)

    def test_persisted_drift_and_duplicate_records(self):
        for role in ROLES:
            captures = copy.deepcopy(self.captures)
            rows = captures[role]["records"]
            rows[0]["data"]["steps"] += 1
            with self.assertRaises(GateError):
                compare(captures)
            rows.append(rows[0])
            with self.assertRaises(GateError):
                compare(captures)

    def test_each_rendered_surface_is_independent(self):
        for role in RENDERED:
            for name in self.captures[role]["screens"]:
                captures = copy.deepcopy(self.captures)
                screen = captures[role]["screens"][name]
                screen["records"].pop()
                with self.subTest(role=role, screen=name), self.assertRaises(GateError):
                    compare(captures)

    def test_totals_and_detail_only_drift(self):
        for name in ("journal_all", "journal_12m", "journal_30d"):
            captures = copy.deepcopy(self.captures)
            captures["web"]["screens"][name]["totals"]["active_ms"] += 1
            with self.assertRaises(GateError):
                compare(captures)
        self.captures["ios_model"]["screens"]["workout_details"]["records"][0]["data"]["hr"]["sample_count"] += 1
        with self.assertRaises(GateError):
            compare(self.captures)

    def test_strict_wire(self):
        for raw in ['{"a":{"x":1,"x":1}}', '1.0', 'NaN', '-Infinity', '9007199254740992']:
            with self.assertRaises(GateError):
                load(raw)
