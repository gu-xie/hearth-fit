"""An independent synthetic run through the release controller, with negative controls."""

import copy
import unittest
from datetime import datetime

from parity import GateError, contract, load
from scenario import CLOCKS, HC, HK, LOCAL, MISSING, NATIVE, NIGHTS, ZONE, ms, night
from test_parity import captures_for


def new_year(now):
    # Build expected model observations independently of the verifier.
    today = datetime.fromtimestamp(now / 1000, LOCAL).date().isoformat()
    workouts = []
    template = next(r for r in contract.replay()["snapshot"]["records"] if r["kind"] == "workout")
    for day, sources in [
        ("2025-12-01", [(HK, "old")]), ("2026-06-01", [(HK, "year")]),
        (NIGHTS[0], [(HC, HC)]), (NIGHTS[1], [(HK, HK)]),
        (NIGHTS[2], [(HK, "shared"), (HC, "shared")]), (NIGHTS[3], [(NATIVE, "lift")]),
    ]:
        row = copy.deepcopy(template)
        row["id"] = sources[0][1]
        data = row["data"]
        data.update(date=day, sources=[dict(ecosystem=eco, origin_record_id=key, device_id=eco,
                                            revision=1) for eco, key in sources],
                    start_ms=ms(day + "T10:00"), end_ms=ms(day + "T11:00"), active_ms=3600000)
        if day == NIGHTS[3]:
            data["hr"] = dict(sample_count=2, mean_bpm=120, peak_bpm=130, ecosystems=[HC, HK])
        else:
            data["sets"] = []
        workouts.append(row)
    rows = workouts + [dict(kind="sources", id="all", data=dict(source_counts={HK: 4, HC: 2, NATIVE: 1}))]
    for day in NIGHTS:
        sample_night = night(day, True)
        selected = dict(ecosystem=HC, start_ms=sample_night["start_ms"], end_ms=sample_night["end_ms"],
                        asleep_ms=28800000, stages=sample_night["stages"])
        rows.append(dict(kind="day", id=day, data=dict(date=day, steps=950, sleep=selected,
                         hrv_milli_ms=48000, hrv_method="rmssd", rhr_milli_bpm=58000,
                         strain_milli=84950, workout_efforts=[])))
    missing = today != NIGHTS[3]
    rows.append(dict(kind="today", id="today", data=dict(date=today, sleep=None if missing else selected,
                     readiness=None, message=MISSING if missing else None,
                     steps=None if missing else 950, strain_milli=None if missing else 84950)))
    return contract.normalize({(r["kind"], r["id"]): r for r in rows}, ZONE)


class Release(unittest.TestCase):
    def test_unanimously_wrong_does_not_pass(self):
        from scenario import check_history
        for name, now in CLOCKS.items():
            capture = captures_for(new_year(now), 1)["vault"]
            rows = {(r["kind"], r["id"]): r["data"] for r in capture["records"]}
            for row, key, replacement in [
                (rows["day", NIGHTS[-1]], "steps", 1700),
                (rows["day", NIGHTS[0]], "sleep", dict(rows["day", NIGHTS[0]]["sleep"], ecosystem=HK)),
                (rows["today", "today"], "sleep", None if name == "new_year" else rows["day", NIGHTS[-1]]["sleep"]),
                (rows["workout", "lift"]["hr"], "ecosystems", [HK]),
                (rows["sources", "all"]["source_counts"], HK, 1),
            ]:
                with self.subTest(case=name, field=key), self.assertRaises(GateError):
                    previous, row[key] = row[key], replacement
                    check_history(capture, now)
                row[key] = previous

    def test_both_dst_transitions(self):
        for day, after, hours in [("2026-03-08", "2026-03-09", 23),
                                  ("2026-11-01", "2026-11-02", 25)]:
            self.assertEqual(ms(after) - ms(day), hours * 3600000)
        state = load((contract.ROOT / "expected.json").read_text())["snapshot"]
        sleep = next(r["data"]["sleep"] for r in state["records"] if r["kind"] == "today")
        self.assertEqual(sleep["end_ms"] - sleep["start_ms"], 8 * 3600000)
        self.assertEqual(datetime.fromtimestamp(sleep["start_ms"] / 1000, LOCAL).hour, 23)
        self.assertEqual(datetime.fromtimestamp(sleep["end_ms"] / 1000, LOCAL).hour, 6)
