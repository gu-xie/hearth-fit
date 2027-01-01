#!/usr/bin/env python3
"""Unit tests for the Hearth Fit RC QA harness safety guards and report generator."""

from __future__ import annotations

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

MODULE_PATH = Path(__file__).resolve().parent / "generate-report.py"
SPEC = importlib.util.spec_from_file_location("qa_generate_report", MODULE_PATH)
assert SPEC is not None and SPEC.loader is not None
qa_report = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(qa_report)

READSET_PATH = Path(__file__).resolve().parent / "verify-health-read-set.py"
READSET_SPEC = importlib.util.spec_from_file_location("qa_verify_readset", READSET_PATH)
assert READSET_SPEC is not None and READSET_SPEC.loader is not None
qa_readset = importlib.util.module_from_spec(READSET_SPEC)
READSET_SPEC.loader.exec_module(qa_readset)

PREAPPROVAL_PATH = Path(__file__).resolve().parent / "verify-preapproval-populated-vault.py"
PREAPPROVAL_SPEC = importlib.util.spec_from_file_location("qa_verify_preapproval", PREAPPROVAL_PATH)
assert PREAPPROVAL_SPEC is not None and PREAPPROVAL_SPEC.loader is not None
qa_preapproval = importlib.util.module_from_spec(PREAPPROVAL_SPEC)
PREAPPROVAL_SPEC.loader.exec_module(qa_preapproval)


class QaHarnessSafetyAndReportTests(unittest.TestCase):
    def test_blocks_production_vault_directory_and_children(self) -> None:
        fake_home = Path("/tmp/fake-qa-home")
        prod = fake_home / "Library" / "Application Support" / "PulseBridgeVault"
        self.assertTrue(qa_report.is_forbidden_vault_data_dir(prod, home=fake_home))
        self.assertTrue(qa_report.is_forbidden_vault_data_dir(prod / "sub", home=fake_home))
        self.assertFalse(
            qa_report.is_forbidden_vault_data_dir(
                fake_home / "Library" / "Caches" / "HearthFitQA" / "test-vault",
                home=fake_home,
            )
        )

    def test_enforces_ios_simulator_allowlist(self) -> None:
        self.assertTrue(qa_report.is_allowed_ios_simulator("iPhone 18 Pro"))
        self.assertTrue(qa_report.is_allowed_ios_simulator("iPhone Duo"))
        self.assertFalse(qa_report.is_allowed_ios_simulator("iPhone 17"))
        self.assertFalse(qa_report.is_allowed_ios_simulator("iPhone 17e"))
        self.assertFalse(qa_report.is_allowed_ios_simulator("iPad mini (A20 Pro)"))

    def test_detects_raw_tokens_in_report_output(self) -> None:
        clean = "Status: PASS\nVault fingerprint: 0230-5F7B\n"
        self.assertEqual(qa_report.scan_text_for_secret_leaks(clean), [])

        leaked = "Session: hfs_0123456789abcdef0123456789abcdef\n"
        findings = qa_report.scan_text_for_secret_leaks(leaked)
        self.assertEqual(len(findings), 1)
        self.assertIn("account session token", findings[0])

    def test_render_report_counts_and_tables(self) -> None:
        payload = {
            "candidate": "abc1234",
            "commit_sha": "abc1234deadbeef",
            "branch": "main",
            "started_at": "2026-12-31T00:00:00Z",
            "duration_seconds": 42,
            "account_url": "https://staging-app.hearthfit.app",
            "staging_decision": "Staging Worker used to avoid replacing production primary vault.",
            "devices": [
                {"platform": "iOS", "device": "iPhone 18 Pro", "os_version": "iOS 27.2", "notes": "ok"}
            ],
            "gates": [
                {"name": "SwiftPM tests", "status": "PASS", "duration_seconds": 12, "note": "All green"}
            ],
            "regressions": [
                {"name": "Today", "platforms": "iOS, Android", "status": "PASS", "note": "Verified"}
            ],
            "issue_checks": [
                {"issue": 86, "criterion": "Light mode", "status": "FAIL", "note": "Not landed on baseline"}
            ],
            "recordings": [
                {"flow": "Today", "platform": "iOS", "path": "recordings/ios-iphone-18-pro.mp4"}
            ],
            "issues_filed": [],
            "pending_sign_in": ["Google OAuth waiting on device screen"],
            "rerun_command": "./scripts/qa/run-rc.sh --candidate abc1234",
        }
        with tempfile.TemporaryDirectory() as tmp:
            in_file = Path(tmp) / "in.json"
            out_file = Path(tmp) / "REPORT.md"
            in_file.write_text(json.dumps(payload), encoding="utf-8")
            rc = qa_report.main(["render", "--input", str(in_file), "--output", str(out_file)])
            self.assertEqual(rc, 0)
            content = out_file.read_text(encoding="utf-8")
            self.assertIn("**2 PASS** / **1 FAIL** / **0 BLOCKED** / **0 SKIP**", content)
            self.assertIn("iPhone 18 Pro", content)
            self.assertIn("recordings/ios-iphone-18-pro.mp4", content)
            self.assertIn("#86", content)

    def test_health_read_set_parsers_and_checklist_schema(self) -> None:
        manifest = """
        <uses-permission android:name="android.permission.health.READ_EXERCISE" />
        <uses-permission android:name="android.permission.health.WRITE_STEPS" />
        """
        reads, writes = qa_readset.parse_android_manifest_health_permissions(manifest)
        self.assertEqual(reads, {"android.permission.health.READ_EXERCISE"})
        self.assertEqual(writes, {"android.permission.health.WRITE_STEPS"})

        swift_sample = """
        enum AppleReadType: String, Codable, CaseIterable, Sendable {
            case workout = "HKWorkoutType"
            case heartRate, activeEnergyBurned
            case route = "HKSeriesType.workoutRoute()"

            static var standard: [Self] { [] }
        }
        """
        parsed_ios = qa_readset.parse_ios_apple_read_types(swift_sample)
        self.assertEqual(
            parsed_ios,
            {"HKWorkoutType", "heartRate", "activeEnergyBurned", "HKSeriesType.workoutRoute()"},
        )

        checklist_path = Path(__file__).resolve().parent / "checklist.json"
        checklist = json.loads(checklist_path.read_text(encoding="utf-8"))
        perm_ids = {item["id"] for item in checklist["permanent_checks"]}
        self.assertIn("rc-perm-pr94-recompute", perm_ids)
        self.assertIn("rc-perm-pr94-readset", perm_ids)
        self.assertIn("rc-perm-91-strain-sum", perm_ids)
        self.assertIn("rc-perm-91-ring-drilldown", perm_ids)
        self.assertIn("rc-perm-91-header-collapse", perm_ids)
        self.assertIn("rc-perm-91-verdict-fold", perm_ids)
        self.assertIn("rc-perm-84-preapproval-populated-vault", perm_ids)
        self.assertIn("rc-perm-92-week-grayscale-distinct", perm_ids)
        self.assertIn("rc-perm-92-week-duo-today-preselected", perm_ids)

    def test_preapproval_populated_vault_comparator(self) -> None:
        base_export = {
            "training_gyms": [{"id": "g1", "name": "QA Populated Garage Gym", "unit": "kg", "is_deleted": False}],
            "training_preferences": [{"scope": "setting", "pref_key": "minutes", "value": 45}],
            "training_workouts": [{"id": "w1", "is_deleted": False}],
            "training_sets": [{"id": "s1", "workout_id": "w1", "is_deleted": False}],
            "training_conflicts": [],
        }
        before = qa_preapproval.extract_training_snapshot(base_export)

        # Pass case: byte-identical gyms & preferences, new set uploaded, no phantom gyms.
        after_pass = qa_preapproval.extract_training_snapshot(
            {
                **base_export,
                "training_workouts": [*base_export["training_workouts"], {"id": "w2", "is_deleted": False}],
                "training_sets": [*base_export["training_sets"], {"id": "s2", "workout_id": "w2", "is_deleted": False}],
            }
        )
        res_pass = qa_preapproval.compare_snapshots(before, after_pass)
        self.assertTrue(res_pass["passed"])
        self.assertEqual(res_pass["new_set_ids"], ["s2"])

        # Fail case: phantom "Full gym" inserted & preferences changed.
        after_fail = qa_preapproval.extract_training_snapshot(
            {
                **base_export,
                "training_gyms": [
                    *base_export["training_gyms"],
                    {"id": "g-phantom", "name": "Full gym", "unit": "lb", "is_deleted": False},
                ],
                "training_preferences": [{"scope": "setting", "pref_key": "minutes", "value": 30}],
                "training_sets": [*base_export["training_sets"], {"id": "s2", "workout_id": "w2", "is_deleted": False}],
            }
        )
        res_fail = qa_preapproval.compare_snapshots(before, after_fail)
        self.assertFalse(res_fail["passed"])
        self.assertFalse(res_fail["gyms_byte_identical"])
        self.assertFalse(res_fail["preferences_byte_identical"])
        self.assertEqual(res_fail["phantom_gyms"], ["Full gym"])


if __name__ == "__main__":
    unittest.main()
