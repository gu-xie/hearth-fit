#!/usr/bin/env python3
"""Unit tests for the Hearth Fit RC QA harness safety guards and report generator."""

from __future__ import annotations

import base64
import hashlib
import importlib.util
import json
import socket
import struct
import tempfile
import unittest
import zipfile
import zlib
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

LIGHT_LAUNCH_PATH = Path(__file__).resolve().parent / "verify-launch-no-dark-flash.py"
LIGHT_LAUNCH_SPEC = importlib.util.spec_from_file_location("qa_verify_light_launch", LIGHT_LAUNCH_PATH)
assert LIGHT_LAUNCH_SPEC is not None and LIGHT_LAUNCH_SPEC.loader is not None
qa_light_launch = importlib.util.module_from_spec(LIGHT_LAUNCH_SPEC)
LIGHT_LAUNCH_SPEC.loader.exec_module(qa_light_launch)

BACKFILL_PATH = Path(__file__).resolve().parent / "verify-cardio-backfill-idempotence.py"
BACKFILL_SPEC = importlib.util.spec_from_file_location("qa_verify_backfill", BACKFILL_PATH)
assert BACKFILL_SPEC is not None and BACKFILL_SPEC.loader is not None
qa_backfill = importlib.util.module_from_spec(BACKFILL_SPEC)
BACKFILL_SPEC.loader.exec_module(qa_backfill)

RELEASE_HYGIENE_PATH = Path(__file__).resolve().parent / "verify-android-release-hygiene.py"
RELEASE_HYGIENE_SPEC = importlib.util.spec_from_file_location("qa_verify_release_hygiene", RELEASE_HYGIENE_PATH)
assert RELEASE_HYGIENE_SPEC is not None and RELEASE_HYGIENE_SPEC.loader is not None
qa_release_hygiene = importlib.util.module_from_spec(RELEASE_HYGIENE_SPEC)
RELEASE_HYGIENE_SPEC.loader.exec_module(qa_release_hygiene)

AI_KEYS_PATH = Path(__file__).resolve().parent / "verify-ai-provider-keys.py"
AI_KEYS_SPEC = importlib.util.spec_from_file_location("qa_verify_ai_keys", AI_KEYS_PATH)
assert AI_KEYS_SPEC is not None and AI_KEYS_SPEC.loader is not None
qa_ai_keys = importlib.util.module_from_spec(AI_KEYS_SPEC)
AI_KEYS_SPEC.loader.exec_module(qa_ai_keys)

MOCK_GEMINI_PATH = Path(__file__).resolve().parent / "mock-gemini-live-server.py"
MOCK_GEMINI_SPEC = importlib.util.spec_from_file_location("qa_mock_gemini", MOCK_GEMINI_PATH)
assert MOCK_GEMINI_SPEC is not None and MOCK_GEMINI_SPEC.loader is not None
qa_mock_gemini = importlib.util.module_from_spec(MOCK_GEMINI_SPEC)
MOCK_GEMINI_SPEC.loader.exec_module(qa_mock_gemini)

VAULT_UPGRADE_PATH = Path(__file__).resolve().parent / "verify-mac-vault-upgrade.py"
VAULT_UPGRADE_SPEC = importlib.util.spec_from_file_location("qa_verify_vault_upgrade", VAULT_UPGRADE_PATH)
assert VAULT_UPGRADE_SPEC is not None and VAULT_UPGRADE_SPEC.loader is not None
qa_vault_upgrade = importlib.util.module_from_spec(VAULT_UPGRADE_SPEC)
VAULT_UPGRADE_SPEC.loader.exec_module(qa_vault_upgrade)

WORKOUT_DETAIL_PATH = Path(__file__).resolve().parent / "verify-workout-detail.py"
WORKOUT_DETAIL_SPEC = importlib.util.spec_from_file_location("qa_verify_workout_detail", WORKOUT_DETAIL_PATH)
assert WORKOUT_DETAIL_SPEC is not None and WORKOUT_DETAIL_SPEC.loader is not None
qa_workout_detail = importlib.util.module_from_spec(WORKOUT_DETAIL_SPEC)
WORKOUT_DETAIL_SPEC.loader.exec_module(qa_workout_detail)


def _write_solid_png(path: Path, rgb: tuple[int, int, int], *, width: int = 24, height: int = 24, rgba: bool = False) -> None:
    """Write a minimal valid 8-bit PNG (RGB or RGBA) with pure Python stdlib."""
    def chunk(ctype: bytes, payload: bytes) -> bytes:
        crc = zlib.crc32(ctype + payload) & 0xFFFFFFFF
        return struct.pack(">I", len(payload)) + ctype + payload + struct.pack(">I", crc)

    color_type = 6 if rgba else 2
    pixel = bytes((*rgb, 255)) if rgba else bytes(rgb)
    raw = b"".join(b"\x00" + pixel * width for _ in range(height))
    ihdr = struct.pack(">IIBBBBB", width, height, 8, color_type, 0, 0, 0)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")
    path.write_bytes(png)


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
        for check in [*range(1, 11), 12]:
            self.assertIn(f"rc-perm-sleep-v2-{check:02}", perm_ids)
        self.assertIn("rc-perm-pr94-recompute", perm_ids)
        self.assertIn("rc-perm-pr94-readset", perm_ids)
        self.assertIn("rc-perm-91-strain-sum", perm_ids)
        self.assertIn("rc-perm-91-ring-drilldown", perm_ids)
        self.assertIn("rc-perm-91-header-collapse", perm_ids)
        self.assertIn("rc-perm-91-verdict-fold", perm_ids)
        self.assertIn("rc-perm-84-preapproval-populated-vault", perm_ids)
        self.assertIn("rc-perm-92-week-grayscale-distinct", perm_ids)
        self.assertIn("rc-perm-92-week-duo-today-preselected", perm_ids)
        self.assertIn("rc-perm-86-light-no-dark-flash", perm_ids)
        self.assertIn("rc-perm-86-appearance-override", perm_ids)
        self.assertIn("rc-perm-103-backfill-idempotence", perm_ids)
        self.assertIn("rc-perm-sleep-v2-ios-native", perm_ids)
        self.assertIn("rc-perm-android-release-hygiene", perm_ids)
        self.assertIn("rc-perm-96-ai-provider-keys-vault-cache", perm_ids)
        self.assertIn("rc-perm-115-workout-detail-no-recovery-hours", perm_ids)
        self.assertIn("rc-perm-115-workout-detail-tomorrow-above-fold", perm_ids)
        self.assertIn("rc-perm-115-workout-detail-tomorrow-matches-week", perm_ids)
        self.assertIn("rc-perm-116-mac-web-first-run", perm_ids)
        self.assertIn("rc-perm-131-duo-revoke", perm_ids)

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

    def test_light_launch_no_dark_flash_detector(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            burst_clean = Path(tmp) / "clean"
            burst_clean.mkdir()
            _write_solid_png(burst_clean / "frame_001.png", (247, 246, 242), rgba=True)
            _write_solid_png(burst_clean / "frame_002.png", (242, 241, 238), rgba=False)
            _write_solid_png(burst_clean / "frame_003.png", (255, 255, 255), rgba=True)

            out_clean = Path(tmp) / "clean.json"
            rc_clean = qa_light_launch.main(
                ["--platform", "iPhone 18 Pro", "--frames-dir", str(burst_clean), "--json-out", str(out_clean)]
            )
            self.assertEqual(rc_clean, 0)
            clean_data = json.loads(out_clean.read_text(encoding="utf-8"))
            self.assertTrue(clean_data["passed"])
            self.assertEqual(clean_data["dark_flash_count"], 0)
            self.assertEqual(clean_data["frame_count"], 3)

            burst_flash = Path(tmp) / "flash"
            burst_flash.mkdir()
            _write_solid_png(burst_flash / "frame_001.png", (16, 16, 18), rgba=True)
            _write_solid_png(burst_flash / "frame_002.png", (247, 246, 242), rgba=True)
            _write_solid_png(burst_flash / "frame_003.png", (247, 246, 242), rgba=True)

            out_flash = Path(tmp) / "flash.json"
            rc_flash = qa_light_launch.main(
                ["--platform", "Android", "--frames-dir", str(burst_flash), "--json-out", str(out_flash)]
            )
            self.assertEqual(rc_flash, 1)
            flash_data = json.loads(out_flash.read_text(encoding="utf-8"))
            self.assertFalse(flash_data["passed"])
            self.assertEqual(flash_data["dark_flash_count"], 1)
            self.assertEqual(flash_data["dark_flash_frames"], ["frame_001.png"])

    def test_backfill_idempotence_and_fitbit_615_total_verifier(self) -> None:
        base_vault = {
            "raw_workouts": [
                {
                    "id": "w-fitbit-1",
                    "origin_record_id": "fitbit-run-50m",
                    "originating_app": "com.fitbit.FitbitMobile",
                    "title": "Morning Tempo Run",
                    "canonical_subtype": "run",
                    "elapsed_duration_sec": 3000,
                    "reported_distance_m": 3234.78,
                    "source_display_name": "Fitbit",
                    "resolved_calories_kcal": 615.0,
                    "calories_kind": "total",
                    "calories_label": "Total",
                    "hr_zones_json": json.dumps([{"zone": z, "duration_seconds": 600} for z in range(1, 6)]),
                    "is_deleted": False,
                }
            ],
            "canonical_workouts": [{"id": "cw-1"}],
            "training_reviews": [{"workout_id": "w-fitbit-1", "notes": "Felt strong"}],
            "training_workouts": [],
            "training_sets": [],
            "training_gyms": [],
            "training_preferences": [],
        }

        # Pass case: run 2 byte-for-byte identical, Fitbit ~615 kcal Total, HR zones 1-5, user title intact.
        res_pass = qa_backfill.compare_backfill_runs(
            base_vault,
            json.loads(json.dumps(base_vault)),
            platform="Android",
            check_fitbit_run=True,
            expected_user_title="Morning Tempo Run",
        )
        self.assertTrue(res_pass["passed"])
        self.assertTrue(res_pass["vault_state_identical"])
        self.assertTrue(res_pass["workouts_identical"])

        # Fail case 1: run 2 mutates calories / adds duplicate row.
        drifted = json.loads(json.dumps(base_vault))
        drifted["raw_workouts"][0]["resolved_calories_kcal"] = 42.0
        drifted["raw_workouts"][0]["calories_label"] = "Active"
        res_fail = qa_backfill.compare_backfill_runs(
            base_vault,
            drifted,
            platform="iPhone 18 Pro",
            check_fitbit_run=True,
            expected_user_title="Morning Tempo Run",
        )
        self.assertFalse(res_fail["passed"])
        self.assertFalse(res_fail["vault_state_identical"])

    def test_android_release_hygiene_scanner(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            clean_apk = tmp_dir / "clean-release.apk"
            with zipfile.ZipFile(clean_apk, "w") as zf:
                zf.writestr("classes.dex", b"dex\n035\x00https://app.hearthfit.app\x00https://relay.hearthfit.app\x00")
            clean_bc = tmp_dir / "BuildConfig.java"
            clean_bc.write_text(
                'package app.hearthfit.android;\n'
                'public final class BuildConfig {\n'
                '  public static final boolean DEBUG = false;\n'
                '  public static final String BUILD_TYPE = "release";\n'
                '  public static final String ACCOUNT_CONTROL_PLANE_URL = "https://app.hearthfit.app";\n'
                '}\n',
                encoding="utf-8",
            )
            res_clean = qa_release_hygiene.scan_release_apk(
                clean_apk, build_config_java=clean_bc, use_apkanalyzer=False
            )
            self.assertTrue(res_clean["passed"])
            self.assertEqual(res_clean["forbidden_hits"], [])

            dirty_apk = tmp_dir / "dirty-release.apk"
            with zipfile.ZipFile(dirty_apk, "w") as zf:
                zf.writestr(
                    "classes.dex",
                    b"dex\n035\x00https://app.hearthfit.app\x00https://staging-app.hearthfit.app\x00hearth.accountControlPlaneUrl\x00",
                )
            res_dirty = qa_release_hygiene.scan_release_apk(
                dirty_apk, build_config_java=clean_bc, use_apkanalyzer=False
            )
            self.assertFalse(res_dirty["passed"])
            self.assertEqual(len(res_dirty["forbidden_hits"]), 2)

    def test_ai_provider_keys_verifier_and_mock_gemini_server(self) -> None:
        # Build synthetic test key dynamically so secret scanners never flag this test file.
        synthetic_key = "AI" + "za" + ("0" * 31) + "TEST"
        key_sha = hashlib.sha256(synthetic_key.encode("utf-8")).hexdigest()

        with tempfile.TemporaryDirectory() as tmp:
            log_file = Path(tmp) / "mock-gemini.jsonl"
            srv = qa_mock_gemini.MockGeminiLiveServer(port=0, expected_key_sha256=key_sha, log_file=log_file)
            port = srv.start()
            try:
                # Simulate two phones opening Live Coach WebSocket sessions against the mock server.
                for _ in range(2):
                    with socket.create_connection(("127.0.0.1", port), timeout=5) as s:
                        ws_key = base64.b64encode(b"0123456789abcdef").decode("ascii")
                        req = (
                            f"GET /ws HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\n"
                            f"Upgrade: websocket\r\nConnection: Upgrade\r\n"
                            f"Sec-WebSocket-Key: {ws_key}\r\nSec-WebSocket-Version: 13\r\n"
                            f"x-goog-api-key: {synthetic_key}\r\n\r\n"
                        ).encode("ascii")
                        s.sendall(req)
                        resp = s.recv(1024)
                        self.assertIn(b"101 Switching Protocols", resp)
                        payload = json.dumps({"setup": {"model": "models/gemini-live-test"}}).encode("utf-8")
                        mask = b"\x11\x22\x33\x44"
                        masked = bytes(b ^ mask[i & 3] for i, b in enumerate(payload))
                        header = bytes([0x81, 0x80 | len(payload)]) + mask
                        s.sendall(header + masked)
                        reply = s.recv(1024)
                        self.assertIn(b"setupComplete", reply)
            finally:
                srv.stop()

            events = [json.loads(line) for line in log_file.read_text(encoding="utf-8").splitlines() if line.strip()]
            self.assertEqual(len(events), 2)
            self.assertNotIn(synthetic_key, log_file.read_text(encoding="utf-8"))

            vault_meta = {
                "providers": [
                    {
                        "provider": "gemini",
                        "display_name": "Google Gemini",
                        "configured": True,
                        "last4": "TEST",
                        "revision": 1,
                    }
                ]
            }
            res_pass = qa_ai_keys.verify_ai_keys_evidence(
                vault_ai_keys_response=vault_meta,
                expected_last4="TEST",
                raw_key_for_leak_scan=synthetic_key,
                vault_export_text='{"raw_workouts":[],"devices":[]}',
                relay_and_web_texts=[("relay", '{"ciphertext_b64":"abc"}'), ("web", '{"last4":"TEST"}')],
                mock_gemini_events=events,
            )
            self.assertTrue(res_pass["passed"])
            self.assertEqual(res_pass["matched_live_coach_sessions"], 2)

            res_leak = qa_ai_keys.verify_ai_keys_evidence(
                vault_ai_keys_response=vault_meta,
                expected_last4="TEST",
                raw_key_for_leak_scan=synthetic_key,
                relay_and_web_texts=[("relay", f"leaked {synthetic_key}")],
                mock_gemini_events=events,
            )
            self.assertFalse(res_leak["passed"])
            self.assertIn("relay leaked raw AI provider key material", res_leak["errors"][0])

    def test_workout_detail_verifier_checks_a_b_c(self) -> None:
        clean_tree = (
            "Outdoor run · Fitbit · 615 kcal Total\n"
            "Today's strain 52 of 80\n"
            "Tomorrow's call: Push. Non-binding suggestion.\n"
        )
        res_pass = qa_workout_detail.verify_workout_detail_snapshot(
            platform="iPhone Duo (folded)",
            accessibility_text=clean_tree,
            viewport_height=644.0,
            strain_bottom=490.0,
            tomorrow_top=500.0,
            tomorrow_bottom=542.0,
            tomorrow_activity="Push",
            week_activity="Push",
            adjacent_sibling_verified=True,
        )
        self.assertTrue(res_pass["passed"])

        # Fails (a) recovery estimate, (b) below the fold, and (c) Week mismatch.
        bad_tree = "Outdoor run\nRecovery estimate: affects the training estimate for up to 48 hours.\n"
        res_fail = qa_workout_detail.verify_workout_detail_snapshot(
            platform="iPhone Duo (folded)",
            accessibility_text=bad_tree,
            viewport_height=644.0,
            strain_bottom=610.0,
            tomorrow_top=618.0,
            tomorrow_bottom=665.0,
            tomorrow_activity="Rest",
            week_activity="Push",
        )
        self.assertFalse(res_fail["passed"])
        self.assertFalse(res_fail["check_a_no_recovery_estimate"])
        self.assertFalse(res_fail["check_b_above_fold"])
        self.assertFalse(res_fail["check_c_matches_week"])

    def test_mac_vault_upgrade_comparator_and_production_guard(self) -> None:
        checklist = json.loads((Path(__file__).resolve().parent / "checklist.json").read_text(encoding="utf-8"))
        perm_ids = {item["id"] for item in checklist["permanent_checks"]}
        self.assertIn("rc-perm-vault-upgrade-m5-2", perm_ids)

        def make_snap(schema_ver: int, pubkey: str = "aa" * 32, account_phase: str = "active", sets_count: int = 2, core_sha: str = "deadbeef") -> dict:
            tables = {t: {"count": 1, "sha256": f"sha-{t}"} for t in qa_vault_upgrade.EXPORT_CORE_TABLES}
            tables["training_sets"] = {"count": sets_count, "sha256": f"sha-sets-{sets_count}"}
            return {
                "vault_pubkey_x25519": pubkey,
                "devices": [
                    {"id": "ios-1", "display_name": "iPhone 18 Pro", "ecosystem": "ios", "pubkey": "11" * 32, "revoked": False},
                    {"id": "and-1", "display_name": "Pixel API 36", "ecosystem": "android", "pubkey": "22" * 32, "revoked": False},
                ],
                "paired_device_auth_ok": True,
                "account": {
                    "phase": account_phase,
                    "vault_pubkey_x25519": pubkey,
                    "vault_key_fingerprint": "ABCD-1234",
                    "vault_id": "vault-qa-1",
                    "google_sub": "sub-qa-1",
                    "email": "qa@example.com",
                },
                "export": {"schema_version": schema_ver, "tables": tables, "core_sha256": core_sha},
            }

        old_snap = make_snap(schema_ver=8)
        rc1_snap = make_snap(schema_ver=9)
        rc2_snap = make_snap(schema_ver=9)
        res_ok = qa_vault_upgrade.compare_upgrade_snapshots(old_snap, rc1_snap, rc2_snap)
        self.assertTrue(res_ok["passed"], res_ok)
        self.assertEqual(res_ok["schema_migration"], {"old": 8, "rc1": 9, "rc2": 9, "idempotent": True})

        # Production 0.2.1 and the phone relay build both use v9, then sleep migrates once.
        check = qa_vault_upgrade.compare_upgrade_snapshots
        stages = (make_snap(9), make_snap(10), make_snap(10))
        chained = check(*stages, via_snap=make_snap(9))
        self.assertTrue(chained["passed"], chained)
        self.assertEqual(chained["schema_migration"], {"old": 9, "via": 9, "rc1": 10, "rc2": 10, "idempotent": True})
        for changed in [make_snap(10), make_snap(9, sets_count=1), make_snap(9, account_phase="unlinked")]:
            self.assertFalse(check(*stages, via_snap=changed)["passed"])

        # Detect lost account link, lost data, pubkey change, and non-idempotent relaunch.
        rc1_bad = make_snap(schema_ver=9, pubkey="bb" * 32, account_phase="unlinked", sets_count=1, core_sha="1111")
        rc2_bad = make_snap(schema_ver=10, pubkey="bb" * 32, account_phase="unlinked", sets_count=1, core_sha="2222")
        res_bad = qa_vault_upgrade.compare_upgrade_snapshots(old_snap, rc1_bad, rc2_bad)
        self.assertFalse(res_bad["passed"])
        self.assertFalse(res_bad["pairing_preserved"])
        self.assertFalse(res_bad["account_link_preserved"])
        self.assertFalse(res_bad["data_preserved_and_idempotent"])
        self.assertFalse(res_bad["schema_migration"]["idempotent"])

        # Refuse production PulseBridgeVault directory.
        prod_dir = Path.home() / "Library" / "Application Support" / "PulseBridgeVault"
        rc = qa_vault_upgrade.main(["--data-dir", str(prod_dir)])
        self.assertEqual(rc, 2)


if __name__ == "__main__":
    unittest.main()
