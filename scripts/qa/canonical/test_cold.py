import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from cold import verify_series
from measurements import GateError


class Cold(unittest.TestCase):
    @patch("subprocess.check_output", return_value=b"20")
    def test_ten_independent_processes(self, _):
        with tempfile.TemporaryDirectory() as root:
            out = Path(root)
            stages = ("app-init", "before-open", "restored", "init-complete",
                      "build-tab=journal", "Journal appeared revision=12 workouts=1")
            console = "".join(f"Replica {k} process_ms={n}\n" for k, n in zip(stages, (1, 2, 3, 4, 5, 999)))
            for i in range(1, 11):
                (out / f"{i:02}.log").write_text(console)
            (out / "launches.mp4").write_bytes(b"video")
            data = dict(video="launches.mp4", video_sha256=hashlib.sha256(b"video").hexdigest(),
                        p95_ms=999, process_ms=[999] * 10, logical_cpus=15, load_1_5_15=[[1, 2, 3]] * 10)
            series = out / "series.json"
            series.write_text(json.dumps(data))
            self.assertEqual(verify_series(out), data)
            for k, value in dict(process_ms=[999] * 9, p95_ms=998, video_sha256="",
                                 load_1_5_15=[]).items():
                series.write_text(json.dumps({**data, k: value}))
                with self.assertRaises(GateError):
                    verify_series(out)
            series.write_text(json.dumps(data))
            for invalid in (console * 2, console.replace("999", "1000"),
                            console.replace("workouts=1", "workouts=0"),
                            console.replace("journal", "today")):
                (out / "10.log").write_text(invalid)
                with self.assertRaises(ValueError):
                    verify_series(out)
