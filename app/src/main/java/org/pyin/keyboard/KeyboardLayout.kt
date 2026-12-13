package org.pyin.keyboard

internal object KeyboardLayout {
    val burmese = listOf(
        "ဈ ဝ ဋ ုံ ော ဪ ရ ဂ ဟ ၏",
        "ဆ တ န မ အ ပ က င သ စ",
        "ေ ျ ိ ် ါ ့ ြ ု ူ း",
        "ဖ ထ ခ လ ဘ ည ာ ယ"
    ).map { it.split(' ') }
    val burmeseShift = listOf(
        "၁ ၂ ၃ ၄ ၅ ၆ ၇ ၈ ၉ ၀",
        "ဍ ဏ္ဍ ဣ ၎င်း ဤ ၌ ဥ ၍ ဿ ဏ",
        "ဗ ှ ီ ္ ွ ံ ဲ ဒ ဓ ဏ္ဌ",
        "ဇ ဌ ဃ ဠ ဎ ဉ ဦ ဧ"
    ).map { it.split(' ') }
    val english = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").map { row ->
        row.map(Char::toString)
    }
    private val topHolds = listOf("ဍ္ဎ", "ကျပ်", "ဋ္ဌ", "င်္", "ေါ", "ဩ", "ၒ", "ၔ", "ၐ", "")
    private val stacks = mapOf(
        "ဈ" to "ဍ္ဍ", "ဋ" to "ဋ္ဋ", "ဂ" to "ဂ္ဂ ဂ္ဃ", "ဆ" to "ဍ္ဍ ဍ္ဎ", "တ" to "တ္တ တ္ထ",
        "န" to "န္တ န္ထ န္ဒ န္ဓ န္န", "မ" to "မ္ပ မ္ဗ မ္ဘ မ္မ", "ပ" to "ပ္ပ ပ္ဖ",
        "က" to "က္က က္ခ", "င" to "င်္", "စ" to "စ္စ စ္ဆ ဏ္ဋ ဏ္ဍ ဏ္ဌ ဏ္ဎ ဏ္ဏ",
        "ေ" to "ဗ္ဗ ဗ္ဘ", "ု" to "ဒ္ဒ ဒ္ဓ", "ဖ" to "ဇ္ဇ ဇ္ဈ", "လ" to "လ္လ", "ည" to "ဉ္စ ဉ္ဆ ဉ္ဇ ဉ္ဈ"
    )
    private val accents = mapOf(
        'a' to "æãåāàáâäǎăą", 'c' to "çćčċ", 'd' to "ďð", 'e' to "ēêëèéěẽėę",
        'g' to "ğġ", 'h' to "ħ", 'i' to "ìíîïǐĩīıį", 'k' to "ķ", 'l' to "łļľ",
        'n' to "ñńņň", 'o' to "òóôöǒœøõōő", 'r' to "ř", 's' to "ßşșśš", 't' to "țťþ",
        'u' to "ùúûüǔũűůų", 'w' to "ŵ", 'y' to "ýŷÿ", 'z' to "źžż"
    )
    val asciiDigits = "1234567890".map(Char::toString)
    val burmeseDigits = burmeseShift[0]

    fun letters(myanmar: Boolean, shifted: Boolean, numberRow: Boolean): List<List<String>> = when {
        !myanmar -> english
        !shifted -> burmese
        !numberRow -> burmeseShift
        else -> listOf(topHolds.mapIndexed { index, key -> key.ifEmpty { burmese[0][index] } }) +
            burmeseShift.drop(1)
    }

    fun alternatives(myanmar: Boolean, shifted: Boolean, row: Int, column: Int): List<String> {
        if (!myanmar) {
            return accents[english[row][column][0]].orEmpty().map { accent ->
                when {
                    !shifted -> accent.toString()
                    accent == 'ß' -> "ẞ"
                    else -> accent.uppercase()
                }
            }
        }
        if (shifted) return emptyList()
        val primary = if (row == 0) topHolds[column].ifEmpty { asciiDigits[column] }
            else burmeseShift[row][column]
        return (listOf(primary) + stacks[burmese[row][column]].orEmpty().split(' '))
            .filter(String::isNotEmpty).distinct()
    }

    fun symbols(myanmar: Boolean, second: Boolean): List<List<String>> {
        val rows = if (second) listOf("~`±•√π÷×§∆", "£¢€¥^°=≠…—", "%©®™✓[]")
        else listOf(if (myanmar) "၁၂၃၄၅၆၇၈၉၀" else "1234567890", "@#\$_&-+()/",
            "=%<>[]{}\\|", "*\"':;!?")
        return rows.map { it.map(Char::toString) }
    }

    fun periodChoices(myanmar: Boolean) =
        if (myanmar) listOf(";", ":", "!", "?", ",", ".")
        else listOf("&", "%", "+", "\"", "-", ":", "'", "@", ";", "/", "(", ")", "#", "!", ",", "?")

    fun defaultAlternateIndex(key: String, choices: List<String>): Int {
        val preferred = when (key) {
            "a" -> "à"
            "A" -> "À"
            "e" -> "é"
            "E" -> "É"
            "." -> ","
            "။" -> "."
            else -> return 0
        }
        return choices.indexOf(preferred).coerceAtLeast(0)
    }
}
