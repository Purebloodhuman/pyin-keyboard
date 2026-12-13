package org.pyin.keyboard

import org.junit.Assert.assertTrue
import org.junit.Test

class BurmeseCompositionTest {
    @Test fun upstreamTapSequences() {
        val cases = checkNotNull(javaClass.getResourceAsStream("/GboardBurmese.tsv"))
            .bufferedReader().use { it.readLines() }
        val failures = mutableListOf<String>()
        for (line in cases.filter { it.isNotBlank() && !it.startsWith("#") }) {
            val (taps, output) = line.split('\t', limit = 2)
            val expected = output.replace("{ZWNJ}", "\u200C").replace("{empty}", "")
            val segment = BurmeseComposition()
            var committed = ""
            for (tap in taps.split(' ')) {
                if (tap == "⌫") {
                    if (segment.text.isEmpty()) committed = committed.dropLast(1)
                    else segment.backspace()
                } else {
                    if (segment.startsNewSegment(tap)) {
                        committed += segment.text
                        segment.clear()
                    }
                    segment.append(tap)
                }
            }
            val actual = committed + segment.text
            if (actual != expected) failures += "$taps → $actual (expected $expected)"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
