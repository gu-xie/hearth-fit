import unittest

from measurements import GateError, performance, PROJECTED_BYTES, storage


def sample():
    return dict(
        full=dict(start_ns=10, durable_ns=2_000_000_010, before=0, after=10000,
                  expected=10000, records=10000, bytes=123400, writes=1),
        pages=[dict(start_ns=1, durable_ns=500_000_000, days=90, records=400, writes=1)
               for _ in range(19)] +
              [dict(start_ns=1, durable_ns=600_000_000, days=90, records=400, writes=1)],
        offline=dict(launch_ns=1, rendered_ns=1_000_000_000, records=10000, requests=0),
        unchanged=dict(requests=1, bytes=1234, changed=0, records=10000),
    )


class Budgets(unittest.TestCase):
    def test_inclusive_and_exclusive_limits(self):
        metrics = performance(sample())
        self.assertEqual(metrics["p95_ns"], 499_999_999)
        self.assertEqual(metrics["offline_ns"], 999_999_999)
        self.assertTrue(all(type(n) is int for n in metrics.values()))

    def test_each_failure_blocks_on_its_own(self):
        for name, changes in [
            ("full", dict(durable_ns=2_000_000_011, before=1, after=9999, records=10001,
                          expected=9999, writes=0, start_ns=-1, bytes=True)),
            ("pages", dict(durable_ns=500_000_001, days=89, writes=0, records=0)),
            ("offline", dict(rendered_ns=1_000_000_001, requests=1, records=9999)),
            ("unchanged", dict(bytes=1235, changed=1, requests=0, records=0, extra=1)),
        ]:
            for key, value in changes.items():
                run = sample()
                row = run[name][0] if name == "pages" else run[name]
                row[key] = value
                with self.subTest(section=name, counter=key), self.assertRaises(GateError):
                    performance(run)
        run = sample()
        run["pages"].pop()
        with self.assertRaises(GateError):
            performance(run)

    def test_checkpoint_counts_sidecars_and_rejects_one_byte_over(self):
        total = PROJECTED_BYTES * 11 // 10
        files = dict(db_bytes=total - 32768, shm_bytes=32768, wal_bytes=0, total_bytes=total)
        self.assertEqual(storage(files)["maximum_bytes"], total)
        for bad in (dict(shm_bytes=32769, total_bytes=total + 1), dict(total_bytes=total - 1),
                    dict(wal_bytes=1, db_bytes=total - 32769), dict(shm_bytes=0, db_bytes=total)):
            with self.assertRaises(GateError):
                storage({**files, **bad})
