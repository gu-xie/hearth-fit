import unittest
import hashlib
import json
import tempfile
from pathlib import Path
from unittest.mock import patch
from android_tabs import verify_tabs

from mark_tabs import timings
from measurements import GateError


class Draws(unittest.TestCase):
    def test_nearest_rank_and_full_cycles(self):
        lines = [f"CanonicalTab: {name} ns={i * 1000000}" for i in range(20, 0, -1)
                 for name in ("Week", "Muscles", "Journal", "Health", "Today")]
        result = timings("\n".join(lines))
        self.assertEqual(result["Journal"]["p50_ms"], 10)
        self.assertEqual(result["Health"]["p95_ms"], 19)
        for bad in [lines[:-1], lines + lines[:1], lines[1:] + lines[:1]]:
            with self.assertRaises(GateError):
                timings("\n".join(bad))

    @patch("subprocess.check_output", return_value=b"80")
    def test_tabs_reject_drift_and_budget_boundary(self, _):
        with tempfile.TemporaryDirectory() as root:
            q = Path(root)
            movie = q / "tabs.mp4"
            movie.write_bytes(b"video")
            for ns in (499_999_999, 500_000_000):
                lines = "".join(f"CanonicalTab: {name} ns={ns}\n" for _ in range(20)
                                for name in ("Week", "Muscles", "Journal", "Health", "Today"))
                (q / "tabs.log").write_text(lines)
                report = dict(screens=timings(lines), video=movie.name,
                              video_sha256=hashlib.sha256(movie.read_bytes()).hexdigest())
                (q / "tabs.json").write_text(json.dumps(report))
                if ns == 500_000_000:
                    with self.assertRaises(GateError):
                        verify_tabs(q)
                else:
                    self.assertEqual(verify_tabs(q), report)
                    (q / "tabs.log").write_text(lines.replace("499999999", "100000000"))
                    with self.assertRaises(GateError):
                        verify_tabs(q)
