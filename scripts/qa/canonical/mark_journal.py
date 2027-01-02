"""Instrument only a disposable Android replicaGate build, after the first real row draws."""
from pathlib import Path


def instrument(project):
    path = project / "app/src/main/java/app/hearthfit/android/ui/journal/JournalView.kt"
    source = path.read_text()
    before, row = source.split("private fun JournalRow(")
    before = before.replace("import ", "import androidx.compose.ui.draw.drawWithContent\nimport ", 1)
    start = "Column(modifier = Modifier.fillMaxWidth()) {"
    if start not in row.split("val currentLocalDate")[0]:
        raise ValueError("Journal row changed")
    row = row.replace(start, """val firstDraw = remember { java.util.concurrent.atomic.AtomicBoolean() }
    Column(modifier = Modifier.fillMaxWidth().drawWithContent {
        drawContent()
        if (canonical && index == 0 && firstDraw.compareAndSet(false, true)) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
            android.util.Log.i("CanonicalJournal", "drawn_ms=$elapsed")
        }
    }) {""", 1)
    path.write_text(before + "private fun JournalRow(" + row)
