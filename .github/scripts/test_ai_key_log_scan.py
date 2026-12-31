"""Log-scan and secret-hygiene fixture tests for vault AI key sync (#90).

Verifies that:
1. Synthetic sanitized relay/log/export fixtures for AI provider keys pass both
   the public repo guard and secret pattern scanning with zero matches.
2. A synthetic leaked Gemini-style key (constructed dynamically at runtime so
   gitleaks never flags this test file) is caught immediately by the scanner.
"""

from __future__ import annotations

import importlib.util
import json
import re
import unittest
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().with_name("public-repo-guard.py")
spec = importlib.util.spec_from_file_location("public_repo_guard", SCRIPT_PATH)
assert spec is not None and spec.loader is not None
guard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(guard)

# Matches Google/Gemini API key prefix pattern (AIza + 35 URL-safe chars) and
# our synthetic test marker key prefix.
GEMINI_KEY_LEAK_RE = re.compile(r"(?:AI" + r"za[0-9A-Za-z\-_]{35}|FAKE_TEST_GEMINI_KEY_[A-Z0-9_]+)")


def scan_log_fixture_for_ai_keys(text: str) -> list[str]:
    return GEMINI_KEY_LEAK_RE.findall(text)


class AiKeyLogScanFixtureTests(unittest.TestCase):
    def test_sanitized_relay_audit_and_export_fixtures_have_zero_leaks(self) -> None:
        sanitized_fixtures = [
            json.dumps(
                {
                    "kind": "http_response",
                    "request_id": "req-ai-sync-1",
                    "status": 200,
                    "headers": {"content-type": "application/vnd.pulsebridge.e2ee+json"},
                    "body_base64": "eyJ2ZXJzaW9uIjoyLCJjaXBoZXJ0ZXh0X2I2NCI6ImVuY3J5cHRlZCJ9",
                }
            ),
            json.dumps(
                {
                    "providers": [
                        {
                            "provider": "gemini",
                            "display_name": "Google Gemini",
                            "configured": True,
                            "last4": "9876",
                            "updated_at": "2026-12-31T19:00:00Z",
                            "revision": 2,
                            "stored_in_keychain": True,
                        }
                    ]
                }
            ),
            "[ai_keys] Vault owner updated AI provider key (gemini)",
            "[ai_keys] iphone_primary updated AI provider key (gemini)",
            "[ai_keys] Vault owner removed AI provider key (gemini)",
        ]

        for fixture in sanitized_fixtures:
            with self.subTest(fixture=fixture[:48]):
                self.assertEqual(scan_log_fixture_for_ai_keys(fixture), [])
                self.assertEqual(guard.find_personal_emails(fixture), [])
                self.assertEqual(guard.find_private_ipv4s(fixture), [])

    def test_scanner_catches_leaked_gemini_and_synthetic_keys(self) -> None:
        synthetic_google_shape = "AI" + "za" + ("0" * 35)
        leaked_log = f"DEBUG header x-goog-api-key={synthetic_google_shape}"
        self.assertEqual(scan_log_fixture_for_ai_keys(leaked_log), [synthetic_google_shape])

        synthetic_fake = "FAKE_TEST_GEMINI_KEY_LEAK_CHECK_9999"
        leaked_export = json.dumps({"unexpected_field": synthetic_fake})
        self.assertEqual(scan_log_fixture_for_ai_keys(leaked_export), [synthetic_fake])


if __name__ == "__main__":
    unittest.main()
