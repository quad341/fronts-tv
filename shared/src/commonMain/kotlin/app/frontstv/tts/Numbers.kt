package app.frontstv.tts

/**
 * Makes numbers speakable the same way for every voice. Engines disagree on separators
 * ("22,000" -> "twenty-two, zero zero zero"), so grouped numbers, money and percentages are
 * written out; plain numbers such as years are left to the engine, which reads them well.
 */
object Numbers {
    private val ONES = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val SCALES = listOf(1_000_000_000_000L to "trillion", 1_000_000_000L to "billion", 1_000_000L to "million", 1_000L to "thousand")

    fun words(n: Long): String {
        if (n < 0) return "minus " + words(-n)
        if (n < 20) return ONES[n.toInt()]
        if (n < 100) return TENS[(n / 10).toInt()] + if (n % 10 != 0L) "-" + ONES[(n % 10).toInt()] else ""
        if (n < 1000) return ONES[(n / 100).toInt()] + " hundred" + if (n % 100 != 0L) " " + words(n % 100) else ""
        for ((v, name) in SCALES) if (n >= v) {
            val rest = n % v
            return words(n / v) + " " + name + if (rest != 0L) " " + words(rest) else ""
        }
        return n.toString()
    }

    /** "22,000" / "1,234.5" -> words; decimals are read digit by digit after "point". */
    private fun spell(num: String): String {
        val clean = num.replace(",", "")
        val intPart = clean.substringBefore('.')
        val frac = clean.substringAfter('.', "")
        val whole = intPart.toLongOrNull()?.let { words(it) } ?: return num
        return if (frac.isEmpty()) whole else whole + " point " + frac.map { ONES[it - '0'] }.joinToString(" ")
    }

    private val CURRENCY = mapOf('$' to "dollars", '£' to "pounds", '€' to "euros")
    private const val NUM = """\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+(?:\.\d+)?"""

    fun normalize(s: String): String {
        var t = s
        // $1.5 billion -> 1.5 billion dollars; $20,000 -> twenty thousand dollars
        t = Regex("""([$£€])\s?($NUM)(?:\s?(million|billion|trillion|thousand|m|bn|k)\b)?""").replace(t) { m ->
            val scale = when (val sc = m.groupValues[3].lowercase()) { "m" -> "million"; "bn" -> "billion"; "k" -> "thousand"; else -> sc }
            val n = m.groupValues[2]
            val amount = if (n.contains(',')) spell(n) else n
            listOf(amount, scale, CURRENCY[m.groupValues[1][0]]!!).filter { it.isNotEmpty() }.joinToString(" ")
        }
        // 12% / 12 percent
        t = Regex("""($NUM)\s?%""").replace(t) { m ->
            val n = m.groupValues[1]
            (if (n.contains(',')) spell(n) else n) + " percent"
        }
        // grouped numbers anywhere else
        t = Regex("""(?<![\d.,])(\d{1,3}(?:,\d{3})+(?:\.\d+)?)(?![\d,])""").replace(t) { m -> spell(m.groupValues[1]) }
        return t
    }
}
