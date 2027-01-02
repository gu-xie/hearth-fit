"""Draw probes applied only to a disposable Android replicaGate build."""
from pathlib import Path
from mark_journal import instrument


def probes(project):
    instrument(project)
    folder = project / "app/src/main/java/app/hearthfit/android/ui"
    root = folder / "RootView.kt"
    text = root.read_text().replace("import ", "import androidx.compose.ui.draw.drawWithContent\nimport ", 1)
    before = "onSelectTab = { selectedTab = it }"
    modifier = ".consumeWindowInsets(innerPadding),\n                        ) {\n                            // Inline detail"
    assert text.count(before) == text.count(modifier) == 1
    text = text.replace(before, "onSelectTab = { TabDraw.start(it.name); selectedTab = it }")
    text = text.replace(modifier, """.consumeWindowInsets(innerPadding)
                                .drawWithContent {
                                    drawContent()
                                    when (selectedTab) {
                                        AppTab.Today -> if (home?.today?.today != null) TabDraw.finish("Today")
                                        AppTab.Week -> if (home?.week?.days?.size == 7) TabDraw.finish("Week")
                                        AppTab.Health -> if (home?.calendar?.days?.size == 1825) TabDraw.finish("Health")
                                        else -> Unit
                                    }
                                },
                        ) {
                            // Inline detail""")
    root.write_text(text + """
internal object TabDraw {
    private var pending: String? = null
    private var since = 0L
    fun start(name: String) {
        check(pending == null)
        since = android.os.SystemClock.elapsedRealtimeNanos()
        pending = name
    }
    fun finish(name: String) {
        if (pending != name) return
        val ns = android.os.SystemClock.elapsedRealtimeNanos() - since
        pending = null
        android.util.Log.i("CanonicalTab", "$name ns=$ns")
    }
}
""")
    journal = folder / "journal/JournalView.kt"
    journal.write_text(journal.read_text().replace('val elapsed = android.os.SystemClock.elapsedRealtime()',
        'app.hearthfit.android.ui.TabDraw.finish("Journal")\n            val elapsed = android.os.SystemClock.elapsedRealtime()'))
    muscles = folder / "muscles/MusclesView.kt"
    text = muscles.read_text().replace("import ", "import androidx.compose.ui.draw.drawWithContent\nimport ", 1)
    needle = "{ MuscleContent(startButton) }"
    assert text.count(needle) == 1
    muscles.write_text(text.replace(needle, """{
        androidx.compose.foundation.layout.Box(Modifier.drawWithContent {
            drawContent()
            if (replica?.workouts?.size == 1825) app.hearthfit.android.ui.TabDraw.finish("Muscles")
        }) { MuscleContent(startButton) }
    }"""))


if __name__ == "__main__":
    import sys
    probes(Path(sys.argv[1]))


def timings(log):
    """Nearest-rank p50 and p95 across twenty complete navigation cycles."""
    import re
    from measurements import require
    order = ("Week", "Muscles", "Journal", "Health", "Today")
    samples = {name: [] for name in order}
    lines = log.splitlines()
    require(len(lines) == len(order) * 20, "incomplete Android screen timing run")
    for i, line in enumerate(lines):
        name = order[i % len(order)]
        match = re.search(r"CanonicalTab: " + name + r" ns=([0-9]+)$", line)
        require(match and int(match[1]) > 0, "missing or unordered Android screen draw")
        samples[name].append(int(match[1]))
    return {name: dict(p50_ms=sorted(values)[9] / 1e6, p95_ms=sorted(values)[18] / 1e6,
                       samples_ns=values) for name, values in samples.items()}
