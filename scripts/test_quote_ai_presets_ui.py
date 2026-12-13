"""Execute additional production whole-page presets/watermark/cache UI callbacks.

Reuses the original complete UI harness; all production sources are unchanged.
Offline when JSON_JAR points to an existing jar. No Gradle or device execution.
"""
from pathlib import Path
import hashlib
import runpy

ROOT = Path(__file__).resolve().parents[1]

def main():
    harness = runpy.run_path(str(ROOT / "scripts/test_quote_ai_ui.py"))
    files = [ROOT / "app/src/main/java/t/mma" / path for path in (
        "ui/miuix/QuoteAiMiuixPage.kt", "hooks/items/quoteai/QuoteAiModels.kt",
        "hooks/items/quoteai/QuoteAiCache.kt", "hooks/items/quoteai/QuoteAiRuntime.kt",
        "preferences/HchatStorage.kt", "ui/miuix/HchatConfigBackup.kt")]
    before = {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest() for path in files}
    harness["main"].__globals__["MAIN"] = (ROOT / "scripts/quote_ai_presets_ui_fixture.kt").read_text(encoding="utf-8")
    harness["main"]()
    after = {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest() for path in files}
    assert before == after, "Production sources changed during whole-page UI regression; rerun"
    print("PASS additional UI production SHA256 unchanged", before)

if __name__ == "__main__":
    main()
