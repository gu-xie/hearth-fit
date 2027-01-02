"""Drive the same deterministic failure schedule on each replica implementation."""

import random
import signal

from measurements import require
from parity import contract, load, model_hashes


def faults(probe, seed=242):
    expected = load((contract.ROOT / "expected.json").read_text())
    rng = random.Random(seed)
    probe("reset")
    visible = None
    cursor = None
    requests = []
    pending = []
    committed = 0

    def reopen():
        state = probe("reopen_offline")
        require(state["cursor"] == cursor, "resume did not use the first uncommitted page")
        require(state["requests"] == requests, "committed page replay or unexpected request")
        require(state["commits"] == committed, "non-atomic commit or page replay")
        require(state["pending"] == pending and state["overlay"] == pending,
                "offline workout lost, duplicated or hidden")
        if visible is None:
            require(state["published"] is None, "published a partial initial snapshot")
        else:
            published = state["published"]
            require(published["revision"] == visible[0], "partial revision visible after restart")
            hashes = model_hashes(published, "offline")
            require(hashes["snapshot"] == visible[1], "published history changed across restart")

    for operation in ("snapshot", "changes"):
        exchanges = load((contract.ROOT / (operation + ".json")).read_text())
        for exchange in exchanges:
            page = exchange["response"]
            require(exchange["cursor"] == cursor, "broken fixture cursor chain")
            # An interrupted read and an interrupted transaction are both uncommitted.
            # The transport records every request outside the killed process.
            failures = ["disconnect", "before_commit"]
            rng.shuffle(failures)
            for fault in failures + ["after_commit"]:
                requests.append(cursor)
                result = probe("pull", operation=operation, response=page, fault=fault)
                if fault == "disconnect":
                    require(result == {"disconnected": True}, "dropped connection not observed")
                else:
                    require(result == {"signal": int(signal.SIGKILL)}, "missing process death")
                if fault == "after_commit":
                    committed += 1
                    cursor = page["next_cursor"] or page["changes_cursor"]
                    if page["changes_cursor"]:
                        visible = (page["revision"], expected[operation]["screens"]["snapshot"]["sha256"])
                reopen()
        if operation == "snapshot":
            for local_id in ("offline-1", "offline-2"):
                probe("add_offline", id=local_id)
                pending.append(local_id)
                reopen()

    outcome = probe("reconnect")
    require(outcome["uploaded"] == pending and not outcome["pending"],
            "offline workouts not acknowledged exactly once")
    vault = outcome["vault"]
    require(vault["revision"] > visible[0], "missing post-upload revision")
    ids = [s["origin_record_id"] for row in vault["records"] if row["kind"] == "workout"
           for s in row["data"]["sources"] if s["ecosystem"] == "hearth_fit"]
    require(all(ids.count(key) == 1 for key in pending), "missing or duplicate local workout")
    actual = outcome["published"]
    require(actual["revision"] == vault["revision"] and
            model_hashes(actual, "offline") == model_hashes(vault, "vault"),
            "did not converge after reconnect")
    require(outcome["requests"] == requests + [cursor], "unexpected replay on reconnect")
    return committed
