"""Real production Client/Models HTTP coverage for documented Ark watermark opt-out.

Reuses the existing unmodified OkHttp/org.json/Android-codec test harness; adds one
fixture and a call in its generated (temporary) main, never edits old test assertions.
No Gradle, live inference or external API key. Maven JSON JAR can be supplied via JSON_JAR.
"""
from __future__ import annotations

import test_quote_ai_client as client


def main() -> None:
    fixture = client.ROOT / "scripts/quote_ai_watermark_fixture.kt"
    entry = client.FIXTURES["QuoteAiClientRegression.kt"]
    anchor = "    runEmojiCases(filter)"
    assert entry.count(anchor) == 1
    client.FIXTURES["QuoteAiClientRegression.kt"] = entry.replace(anchor, anchor + "\n    runWatermarkCases(filter)") + "\n" + fixture.read_text(encoding="utf-8").split("\n", 1)[1]
    client.main()


if __name__ == "__main__":
    main()
