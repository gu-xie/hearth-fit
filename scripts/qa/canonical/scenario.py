"""Deterministic synthetic provider inputs and independent New Year assertions."""

from datetime import datetime
from zoneinfo import ZoneInfo

from measurements import require
from parity import live

ZONE = "America/Chicago"
LOCAL = ZoneInfo(ZONE)
HC, HK, NATIVE = "health_connect", "apple_health", "hearth_fit"
NIGHTS = ("2026-12-29", "2026-12-30", "2026-12-31", "2027-01-01")
TRACE = "night-2027-01-01"
HOUR = 3_600_000
MISSING = "No sleep recorded last night"


def ms(iso):
    return int(datetime.fromisoformat(iso).replace(tzinfo=LOCAL).timestamp() * 1000)


def night(day, staged):
    end = ms(day + "T06:00:00")
    start = end - (8 if staged else 7) * HOUR
    stages = [dict(start_ms=start, end_ms=start + 2 * HOUR, stage="deep"),
              dict(start_ms=start + 2 * HOUR, end_ms=end, stage="core")] if staged else []
    return dict(origin_record_id="night-" + day, start_ms=start, end_ms=end,
                asleep_duration_ms=end - start, stages=stages, source_revision=1)


def workout(origin, date, hour):
    start = ms(date) + hour * HOUR
    return dict(origin_record_id=origin, start_ms=start, end_ms=start + HOUR,
                subtype="running", source_revision=1)


def imports():
    # The same native IDs intentionally occur in both ecosystems.
    apple = [night(day, False) for day in NIGHTS]
    for i, day in enumerate(NIGHTS):
        sample = night(day, True)
        yield HC, dict(sleep_sessions=[sample],
                       hrv_samples=[dict(origin_record_id="hrv-" + day, recorded_date=day,
                                         recorded_at_ms=sample["end_ms"], method="rmssd", value_ms=48)],
                       rhr_samples=[dict(origin_record_id="rhr-" + day, recorded_date=day,
                                         recorded_at_ms=sample["end_ms"], bpm=58)])
        yield HK, dict(sleep_sessions=[apple[i]])
    yield HK, dict(sleep_sessions=[dict(apple[0], source_revision=2, asleep_duration_ms=24_600_000),
                                   dict(apple[1], source_revision=2, is_deleted=True)])
    yield HK, dict(sleep_sessions=apple)
    yield HC, dict(sleep_sessions=[night(day, True) for day in NIGHTS])
    for source, steps in [(HK, 750), (HC, 950)]:
        start = ms("2027-01-01T08:00")
        yield source, dict(activity_samples=[
            dict(origin_record_id="steps", metric_type="steps", start_ms=start,
                 end_ms=start + HOUR, int_value=steps)],
            workouts=[workout(source, NIGHTS[0 if source == HC else 1], 9),
                      workout("shared", NIGHTS[2], 10)])
    # These older rows distinguish the three Journal windows.
    yield HK, dict(workouts=[workout("old", "2025-12-01", 10),
                             workout("year", "2026-06-01", 10)])
    yield NATIVE, dict(workouts=[dict(workout("lift", NIGHTS[3], 10), subtype="traditional_strength",
                                     sets=[dict(id="set", exercise="Row", reps=8, weight_g=30000)])])
    for source, minute, bpm in [(HC, "15", 110), (HK, "45", 130)]:
        yield source, dict(heart_rate_samples=[dict(origin_record_id="hr", bpm=bpm,
                                                   sample_time_ms=ms("2027-01-01T10:" + minute))])


CLOCKS = {
    "new_year": ms("2027-01-01T23:59:59"),
    "midnight": ms("2027-01-02T00:00:00"),
    "stale": ms("2027-01-02T18:00:01"),
}


def check_history(capture, clock):
    day = datetime.fromtimestamp(clock / 1000, LOCAL).date().isoformat()
    require(capture["reporting_date"] == day and capture["reporting_time_zone"] == ZONE,
            "wrong reporting context")
    rows = live(capture["records"])
    today = rows["today", "today"]["data"]
    for date in NIGHTS:
        data = rows["day", date]["data"]
        selected = data["sleep"]
        sample = night(date, True)
        require(selected["ecosystem"] == HC and selected["end_ms"] == sample["end_ms"] and
                selected["start_ms"] == sample["start_ms"] and
                selected["asleep_ms"] == sample["asleep_duration_ms"] and
                sorted(selected["stages"], key=lambda s: s["start_ms"]) == sample["stages"],
                "wrong canonical night or stages")
        require(data["hrv_milli_ms"] == 48000 and data["hrv_method"] == "rmssd" and
                data["rhr_milli_bpm"] == 58000, "missing overnight signals")
    jan = rows["day", NIGHTS[-1]]["data"]
    require(jan["steps"] == 950, "overlapping steps counted incorrectly")
    if day == NIGHTS[-1]:
        require(today["sleep"] == jan["sleep"] and today["message"] is None and
                today["steps"] == jan["steps"] and today["strain_milli"] == jan["strain_milli"],
                "Today diverged from wake day")
    else:
        require(today["sleep"] is None and today["readiness"] is None and today["message"] == MISSING,
                "stale rings after midnight or 36 hours")
    counts = rows["sources", "all"]["data"]["source_counts"]
    require(counts == {HK: 4, HC: 2, NATIVE: 1}, "source counts after duplicate import")
    workouts = [r["data"] for (kind, _), r in rows.items() if kind == "workout"]
    groups = [sorted((s["ecosystem"], s["origin_record_id"]) for s in w["sources"]) for w in workouts]
    expected = [[(HK, HK)], [(HC, HC)], [(HK, "shared"), (HC, "shared")],
                [(HK, "old")], [(HK, "year")], [(NATIVE, "lift")]]
    require(sorted(groups) == sorted(expected), "wrong workout identity or contributors")
    lift = workouts[groups.index([(NATIVE, "lift")])]
    hr = lift["hr"]
    require(lift["sets"] and hr["sample_count"] == 2 and hr["mean_bpm"] == 120 and
            hr["peak_bpm"] == 130 and sorted(hr["ecosystems"]) == [HK, HC], "lost cross-source HR")
    require(jan["strain_milli"] == 950 + 12_000 * lift["effort"], "wrong combined strain")
