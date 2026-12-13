package org.pyin.keyboard

import android.content.res.AssetManager
import java.util.Locale

internal class KeyboardCatalog(assets: AssetManager) {
    private val burmese = assets.open("BurmeseWords.txt").bufferedReader().use { reader ->
        reader.lineSequence().filter(String::isNotBlank).sorted().toList()
    }
    private val english = assets.open("EnglishNextWords.tsv").bufferedReader().use { reader ->
        reader.lineSequence().associate { line ->
            val columns = line.split('\t')
            columns.first() to columns.drop(1)
        }
    }
    private val vocabulary = english.values.flatten().groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.map { it.key }

    data class Emoji(val glyph: String, val label: String, val search: String)
    data class Suggestion(val value: String, val replaces: String)

    private val emojis = assets.open("Emoji.tsv").bufferedReader().use { reader ->
        reader.lineSequence().mapNotNull { row ->
            val cols = row.split('\t', limit = 5)
            if (cols.size < 4) null else Emoji(cols[1], cols[2], "${cols[2]}|${cols[3]}".lowercase(Locale.ROOT))
        }.toList()
    }

    fun emoji(query: String): List<Emoji> {
        val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotEmpty)
        return emojis.asSequence().filter { entry -> terms.all { it in entry.search } }.take(64).toList()
    }

    fun suggestions(before: String, myanmar: Boolean): List<Suggestion> =
        if (myanmar) suggestBurmese(before) else suggestEnglish(before)

    private fun suggestBurmese(before: String): List<Suggestion> {
        val run = before.takeLastWhile { it in '\u1000'..'\u103F' || it in '\u1050'..'\u1059' }.takeLast(24)
        for (offset in run.indices) {
            if (run[offset] !in '\u1000'..'\u102A' && run[offset] != 'ဿ') continue
            val prefix = run.substring(offset)
            val start = burmese.binarySearch(prefix).let { if (it < 0) -it - 1 else it }
            val matches = burmese.subList(start, burmese.size).asSequence()
                .takeWhile { it.startsWith(prefix) }.filter { it != prefix }.take(3)
                .map { Suggestion(it, prefix) }.toList()
            if (matches.isNotEmpty()) return matches
        }
        return emptyList()
    }

    private fun suggestEnglish(before: String): List<Suggestion> {
        val prefix = before.takeLastWhile { it.isLetter() && it.code < 128 }
        val normalized = prefix.lowercase(Locale.ROOT)
        val preceding = before.dropLast(prefix.length).lowercase(Locale.ROOT)
        val tokens = Regex("[a-z]+").findAll(preceding).map { it.value }.toList()
        val contextual = english[tokens.takeLast(2).joinToString(" ")] ?: english[tokens.lastOrNull()]
        val candidates = if (prefix.isEmpty()) {
            contextual.orEmpty().asSequence()
        } else {
            (contextual.orEmpty().asSequence() + vocabulary.asSequence())
                .filter { it.startsWith(normalized) && it != normalized }
        }
        return candidates.distinct().take(3).map {
            Suggestion(if (prefix.firstOrNull()?.isUpperCase() == true) it.replaceFirstChar(Char::uppercaseChar) else it, prefix)
        }.toList()
    }
}
