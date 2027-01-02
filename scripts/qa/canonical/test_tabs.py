import unittest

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
