"""Reference replay and screen normalization for synthetic canonical v1 vectors."""
import hashlib
import json
from datetime import date, timedelta
from pathlib import Path

ROOT = Path(__file__).parent / "fixtures" / "canonical-v1"


def encode(value):
    def validate(v):
        if isinstance(v, dict):
            for item in v.values():
                validate(item)
        elif isinstance(v, list):
            for item in v:
                validate(item)
        elif isinstance(v, (float, int)):
            assert isinstance(v, int) and abs(v) < 2**53
    validate(value)
    return json.dumps(value, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode()


def semantic_row(kind, key, row):
    data = json.loads(encode(row["data"]))
    if kind == "workout":
        data["sources"].sort(key=lambda s: (s["ecosystem"], s["origin_record_id"], s["device_id"]))
        data["sets"].sort(key=lambda s: s["id"])
        data["review_ids"].sort()
        data["hr"]["ecosystems"].sort()
    if kind == "day":
        data["workout_efforts"].sort(key=lambda w: w["id"])
    if data.get("sleep"):
        data["sleep"]["stages"].sort(key=lambda s: (s["start_ms"], s["end_ms"], s["stage"]))
    return dict(kind=kind, id=key, data=data)


def anniversary_of(today):
    try:
        anniversary = today.replace(year=today.year - 1)
    except ValueError:
        anniversary = today.replace(year=today.year - 1, day=28)
    return anniversary


def includes(screen, row, today, anniversary):
    k, d = row["kind"], row["data"]
    when = date.fromisoformat(d["date"]) if "date" in d else None
    return (screen == "snapshot"
            or screen == "today" and k in ("today", "sources")
            or screen == "health" and k in ("day", "sources")
            or screen == "week" and k in ("day", "workout") and today - timedelta(days=7) < when <= today
            or screen == "muscles" and k == "workout" and d["sets"]
            or screen.startswith("journal") and k == "workout" and when <= today and (
                screen == "journal_all" or screen == "journal_12m" and when > anniversary
                or screen == "journal_30d" and when > today - timedelta(days=30)))


def normalize(rows, zone):
    records = []
    for (kind, key), row in sorted(rows.items()):
        if row["data"] is None:
            continue
        records.append(semantic_row(kind, key, row))

    today = date.fromisoformat(rows["today", "today"]["data"]["date"])
    anniversary = anniversary_of(today)
    screens = {}
    for screen in ("snapshot", "today", "week", "journal_30d", "journal_12m",
                   "journal_all", "health", "muscles"):
        indexes = []
        for i, row in enumerate(records):
            if includes(screen, row, today, anniversary):
                indexes.append(i)
        selected = [records[i] for i in indexes]
        obj = dict(version=1, reporting_time_zone=zone, records=selected)
        screens[screen] = dict(indexes=indexes, sha256=hashlib.sha256(encode(obj)).hexdigest())
        if screen.startswith("journal"):
            screens[screen]["totals"] = dict(
                workouts=len(selected), active_days=len({r["data"]["date"] for r in selected}),
                active_ms=sum(r["data"]["active_ms"] for r in selected))
    return dict(version=1, reporting_time_zone=zone, records=records, screens=screens)


def replay():
    rows, result, cursor, lower = {}, {}, None, 0
    for operation in ("snapshot", "changes"):
        pages = json.loads((ROOT / (operation + ".json")).read_text())
        last = None
        for i, exchange in enumerate(pages):
            assert exchange["cursor"] == cursor
            page = exchange["response"]
            assert page["version"] == 1
            if i == 0:
                high, zone = page["revision"], page["reporting_time_zone"]
            assert (high, zone) == (page["revision"], page["reporting_time_zone"])
            for r in page["records"]:
                assert lower < r["revision"] <= high
                assert operation == "changes" or r["data"] is not None
                key = (r["kind"], r["id"])
                order = (r["revision"], *key) if operation == "changes" else key
                assert last is None or last < order
                last = order
            for _ in range(2):
                for r in page["records"]:
                    key = (r["kind"], r["id"])
                    old = rows.get(key)
                    if not old or old["revision"] < r["revision"]:
                        rows[key] = r
                    elif old["revision"] == r["revision"]:
                        assert old == r
            cursor = page["next_cursor"]
            assert bool(cursor) == (i + 1 < len(pages))
            assert bool(page["changes_cursor"]) != bool(cursor)
        cursor, lower = page["changes_cursor"], high
        result[operation] = normalize(rows, zone)
    return result


if __name__ == "__main__":
    expected = json.loads((ROOT / "expected.json").read_text())
    assert replay() == expected
    for name, state in expected.items():
        print(name, state["screens"]["snapshot"]["sha256"])
