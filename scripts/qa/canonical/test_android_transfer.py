import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from measurements import GateError
from native import android_volume


class Transfer(unittest.TestCase):
    @patch("native.measure_pages", return_value={})
    @patch("native.subprocess.check_output", side_effect=[b"{}", b"72"])
    @patch("native.subprocess.run")
    def test_empty_successful_adb_copy_cannot_publish_or_delete(self, run, output, measure):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaisesRegex(GateError, "incomplete Android stream"):
                android_volume("emulator-5554", 12345, root)
            self.assertEqual(list(root.iterdir()), [])
            self.assertEqual(run.call_count, 1)
            self.assertEqual(run.call_args.args[0][-2:], ["cat", "files/android_store.body.gz"])
