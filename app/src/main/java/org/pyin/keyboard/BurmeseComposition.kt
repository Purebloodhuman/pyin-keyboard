package org.pyin.keyboard

// Adapted from MBoard's BurmeseComposition.swift under the bundled MIT license.
// The Burmese and join-control characters used here are all in the BMP.
internal class BurmeseComposition {
    var text = ""
        private set

    fun clear() { text = "" }
    fun backspace() { text = text.dropLast(1) }

    fun startsNewSegment(key: String): Boolean = text.isNotEmpty() &&
        (key == "ေ" || (isBase(key.first()) && text != unboundE &&
            !text.endsWith("္") && !text.endsWith("င်္ေ")))

    fun append(key: String) {
        when {
            key == "ေ" -> text += unboundE
            key.length > 1 && text == unboundE && isBase(key.first()) -> text = key + "ေ"
            key.length > 1 && pendingStackBase() != null -> text += key
            else -> key.forEach(::appendMarkOrBase)
        }
    }

    private fun pendingStackBase(): Char? {
        val tail = text.takeLast(4)
        return tail.getOrNull(2)?.takeIf { tail.startsWith(unboundE) && tail.endsWith("္") && isBase(it) }
    }

    private fun appendMarkOrBase(char: Char) {
        val base = isBase(char)
        val stackBase = pendingStackBase()
        val beforeE = text.dropLast(1).lastOrNull()
        when {
            base && text == unboundE -> { text = (if (char == 'ဥ') 'ဉ' else char) + "ေ"; return }
            base && text.endsWith("င်္ေ") -> { text = text.dropLast(1) + char + "ေ"; return }
            char == '္' && text.endsWith("ေ") && beforeE != null && isBase(beforeE) -> {
                text = text.dropLast(2) + unboundE + beforeE + char
                return
            }
            base && stackBase != null -> {
                text = text.dropLast(4) + stackBase + '္' + char + "ေ"
                return
            }
        }
        if (text == "ဥ") {
            if (char in "ိီ") { text = "ဦ"; return }
            if (char in "ျြွှဲါာ္်") text = "ဉ"
        }

        val startsWithBase = text.firstOrNull()?.let(::isBase) == true
        val closed = 'ါ' in text || 'ာ' in text || "့်" in text || "့့" in text
        if (!startsWithBase || (closed && char !in '\u103B'..'\u103E') ||
            text.endsWith("့်") || text.endsWith("့့")) {
            text += char
        } else {
            val conflicts = when (char) {
                'ျ', 'ြ', 'ွ', 'ှ' -> char.toString()
                'ိ', 'ီ' -> "ိီဲ်"
                'ု', 'ူ' -> "ုူ"
                'ဲ', '်' -> "ိီဲံ်"
                'ံ' -> "ဲံ်"
                else -> ""
            }
            val editable = "ျြွှိီုူဲံ့ေ်"
            if (conflicts.isNotEmpty()) {
                val tail = text.takeLastWhile { it in editable }
                text = text.dropLast(tail.length) + tail.filterNot { it in conflicts }
            }
            val followingMarks = when (char) {
                'ျ' -> "ြွှေိီုူဲံ့ါာ"
                'ြ' -> "ွှေိီုူဲံ့ါာ"
                'ွ' -> "ှေိီုူဲံ့ါာ"
                'ှ' -> "ေိီုူဲံ့ါာ်"
                'ိ', 'ီ' -> "ုူံ့"
                'ု', 'ူ' -> "ဲံ့"
                'ဲ', 'ံ' -> "့"
                '့' -> "်"
                '်' -> "ျြွေုူ"
                else -> ""
            }
            val index = text.length - text.takeLastWhile { it in followingMarks }.length
            text = text.substring(0, index) + char + text.substring(index)
        }

        when (char) {
            'ျ', 'ြ' -> {
                val index = text.lastIndexOf(char)
                val pair = if (char == 'ျ') "စျ" else "သြ"
                if (index > 0 && text.startsWith(pair, index - 1)) {
                    text = text.replaceRange(index - 1, index + 1, if (char == 'ျ') "ဈ" else "ဩ")
                }
            }
            '်' -> if (text.endsWith("ဩော်")) text = text.dropLast(4) + "ဪ"
        }
    }

    companion object {
        private const val unboundE = "\u200Cေ"
        private fun isBase(char: Char) = char in '\u1000'..'\u102A' || char == 'ဿ'
        fun accepts(key: String) = key.firstOrNull()?.let {
            it in '\u1000'..'\u103F' || it in '\u1050'..'\u1059'
        } == true
    }
}
