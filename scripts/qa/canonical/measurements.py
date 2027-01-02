"""Release budgets. Inputs are integer counters and monotonic nanoseconds only."""

from math import ceil


class GateError(Exception):
    """Only static labels and aggregate counters may appear in diagnostics."""


def require(condition, message):
    if not condition:
        raise GateError(message)


def counters(row, keys):
    require(type(row) is dict and set(row) == set(keys.split()), "missing or extra measurement")
    require(all(type(n) is int and n >= 0 for n in row.values()), "invalid counter or clock")


def duration(row, start, end):
    elapsed = row[end] - row[start]
    require(elapsed > 0, "missing or reversed clock interval")
    return elapsed


def full_pull(full, expected):
    counters(full, "start_ns durable_ns before after expected records bytes writes")
    elapsed = duration(full, "start_ns", "durable_ns")
    records = full["records"]
    require(full["before"] == 0 and records == full["expected"] == full["after"] == expected > 0,
            "cold pull must match the entire pinned snapshot after reopen")
    require(full["writes"] > 0 and full["bytes"] > 0, "missing concurrent ingestion or traffic")
    require(records * 1_000_000_000 >= 5000 * elapsed, "cold durable pull below 5000 records/s")

    return elapsed


def unchanged(delta, full):
    records = full["records"]
    counters(delta, "requests bytes changed records")
    require(delta["requests"] > 0 and delta["bytes"] > 0, "unchanged relaunch did not sync")
    require(delta["changed"] == 0 and delta["records"] == records, "unchanged pull changed data")
    require(100 * delta["bytes"] <= full["bytes"], "unchanged traffic exceeds 1 percent")


def performance(run):
    full = run["full"]
    elapsed = full_pull(full, full["expected"])
    records = full["records"]
    samples = run["pages"]
    require(type(samples) is list and len(samples) >= 20, "need at least 20 page samples for p95")
    latencies = []
    for page in samples:
        counters(page, "start_ns durable_ns days records writes")
        require(page["days"] == 90 and page["records"] and page["writes"],
                "expected populated 90-day page during ingestion")
        latencies.append(duration(page, "start_ns", "durable_ns"))
    p95 = sorted(latencies)[ceil(0.95 * len(latencies)) - 1]
    require(p95 < 500_000_000, "90-day p95 reached 500 ms")

    offline = run["offline"]
    counters(offline, "launch_ns rendered_ns records requests")
    launch = duration(offline, "launch_ns", "rendered_ns")
    require(offline["requests"] == 0 and offline["records"] == records, "offline history incomplete")
    require(launch < 1_000_000_000, "offline launch reached 1 second")

    delta = run["unchanged"]
    unchanged(delta, full)
    return dict(records=records, pull_ns=elapsed, full_bytes=full["bytes"], pages=len(samples),
                p95_ns=p95, offline_ns=launch, changed=delta["changed"], delta_bytes=delta["bytes"])


# #252 at a029e2c, decimal bytes at the starting population. The annual
# growth scenarios and the pre-checkpoint WAL are not additional headroom.
PROJECTED_BYTES = 3_392_880_640


def storage(files):
    counters(files, "db_bytes wal_bytes shm_bytes total_bytes")
    measured = files["db_bytes"] + files["wal_bytes"] + files["shm_bytes"]
    require(files["db_bytes"] > 0 and files["wal_bytes"] == 0 and files["shm_bytes"] > 0
            and files["total_bytes"] == measured, "incomplete TRUNCATE measurement")
    require(10 * measured <= 11 * PROJECTED_BYTES, "checkpoint footprint exceeds projection by over 10%")
    return dict(**files, projected_bytes=PROJECTED_BYTES, maximum_bytes=11 * PROJECTED_BYTES // 10)
