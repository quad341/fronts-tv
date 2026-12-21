package app.frontstv.tts

/** An article prepared for reading aloud: paragraphs, each split into sentences (utterances). */
data class Doc(
    val id: String,
    val title: String,
    val byline: String?,
    val imageUrl: String?,
    val paras: List<Para>,
    /** The feed item this came from (for history and "what's next"). */
    val source: app.frontstv.net.FeedItem? = null,
) {
    /** Flat list of everything that gets spoken, in order. */
    val utterances: List<Utterance> = paras.flatMapIndexed { p, para ->
        para.sentences.mapIndexed { s, r -> Utterance(p, s, r, para.text.substring(r.first, r.last + 1), s == para.sentences.lastIndex) }
    }

    fun firstUtteranceOf(para: Int) = utterances.indexOfFirst { it.para == para }.coerceAtLeast(0)
}

data class Para(val text: String, val kind: Kind, val sentences: List<IntRange>) {
    enum class Kind { TITLE, HEADING, TEXT, QUOTE, LIST }
}

data class Utterance(val para: Int, val sentence: Int, val range: IntRange, val text: String, val endsPara: Boolean) {
    /** Character offsets in the paragraph text, [start, end) — handy where IntRange isn't (Swift). */
    val start get() = range.first
    val end get() = range.last + 1
}

object Md {
    /** Markdown (as served by /api/mobile/v1/content) to readable paragraphs. */
    fun toDoc(id: String, title: String, byline: String?, imageUrl: String?, markdown: String, source: app.frontstv.net.FeedItem? = null): Doc {
        val paras = mutableListOf<Para>()
        paras += para(title, Para.Kind.TITLE)
        val blocks = markdown.replace("\r", "").split(Regex("""\n\s*\n"""))
        for (raw in blocks) {
            val b = raw.trim()
            if (b.isEmpty()) continue
            if (Regex("""^(-{3,}|\*{3,}|_{3,})$""").matches(b)) continue
            if (Regex("""^!\[[^\]]*]\([^)]*\)$""").matches(b)) continue // image-only block
            when {
                b.startsWith("#") -> paras += para(inline(b.trimStart('#').trim()), Para.Kind.HEADING)
                b.startsWith(">") -> paras += para(inline(b.lines().joinToString(" ") { it.trimStart('>', ' ') }), Para.Kind.QUOTE)
                b.lines().all { Regex("""^\s*([-*+]|\d+[.)])\s+""").containsMatchIn(it) || it.isBlank() } ->
                    b.lines().filter { it.isNotBlank() }.forEach {
                        paras += para(inline(it.replace(Regex("""^\s*([-*+]|\d+[.)])\s+"""), "")), Para.Kind.LIST)
                    }
                else -> paras += para(inline(b.lines().joinToString(" ") { it.trim() }), Para.Kind.TEXT)
            }
        }
        return Doc(id, title, byline, imageUrl, paras.filter { it.text.isNotBlank() }, source)
    }

    private fun inline(s: String) = s
        .replace(Regex("""!\[[^\]]*]\([^)]*\)"""), "")              // images
        .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")            // links
        .replace(Regex("""<[^>]+>"""), "")                           // stray html
        .replace(Regex("""(\*\*|__)(.+?)\1"""), "$2")                // bold
        .replace(Regex("""(?<![\w*])[*_](?!\s)(.+?)(?<!\s)[*_](?![\w*])"""), "$1") // italics
        .replace(Regex("""`([^`]+)`"""), "$1")
        .replace(Regex("""\\([\\`*_{}\[\]()#+\-.!>])"""), "$1")      // escapes
        .replace(Regex("""\s+"""), " ")
        .trim()

    private fun para(text: String, kind: Para.Kind) = Para(text, kind, sentences(text))

    private val ABBREV = setOf("mr", "mrs", "ms", "dr", "st", "vs", "etc", "gen", "lt", "col", "sgt", "capt", "adm",
        "u.s", "u.k", "u.n", "e.g", "i.e", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec", "no", "approx")

    /**
     * Sentence ranges. Short sentences are merged so each utterance is a natural phrase,
     * and very long ones are split at commas/semicolons to keep synthesis latency low.
     */
    fun sentences(text: String): List<IntRange> {
        val cuts = mutableListOf<Int>()
        val re = Regex("""[.!?…]+["'”’)\]]*\s+(?=["“‘(\[]?[A-Z0-9])""")
        for (m in re.findAll(text)) {
            val before = text.substring(0, m.range.first + 1)
            val word = Regex("""([A-Za-z.]+)\.$""").find(before)?.groupValues?.get(1)?.lowercase()?.trimEnd('.')
            val ellipsis = before.endsWith("..") || before.endsWith("…")
            if (!ellipsis && word != null && (word in ABBREV || (word.length == 1 && word[0].isLetter()))) continue
            cuts += m.range.last + 1
        }
        val raw = mutableListOf<IntRange>()
        var start = 0
        for (c in cuts + text.length) { if (c > start) raw += start until c; start = c }
        // split overly long sentences at clause boundaries
        val split = raw.flatMap { r -> splitLong(text, r, 260) }
        // merge tiny fragments into the previous one
        val out = mutableListOf<IntRange>()
        for (r in split) {
            val len = r.last - r.first + 1
            if (out.isNotEmpty() && len < 8) out[out.lastIndex] = out.last().first..r.last else out += r
        }
        return out.map { r ->
            var a = r.first; var b = r.last
            while (a < b && text[a].isWhitespace()) a++
            while (b > a && text[b].isWhitespace()) b--
            a..b
        }
    }

    private fun splitLong(text: String, r: IntRange, max: Int): List<IntRange> {
        if (r.last - r.first + 1 <= max) return listOf(r)
        val s = text.substring(r.first, r.last + 1)
        val mid = s.length / 2
        val cands = Regex("""([;,:—–]|…|\.{3})\s""").findAll(s).map { it.range.last + 1 }.toList()
        val cut = cands.minByOrNull { kotlin.math.abs(it - mid) } ?: return listOf(r)
        if (cut < 40 || s.length - cut < 40) return listOf(r)
        return splitLong(text, r.first until r.first + cut, max) + splitLong(text, r.first + cut..r.last, max)
    }

    /** Text as it should be spoken (not displayed). */
    fun speakable(s: String) = Numbers.normalize(s)
        // ellipses: drop editorial omissions "[…]", normalise "..." / ". . .", then
        // leading -> nothing, trailing -> full stop (the reader adds a longer pause), mid -> comma pause
        .replace(Regex("""\.\s?\.\s?\."""), "…")
        // Normalise first, then match "[…]" simply: Kotlin/Native's regex engine mis-handles an
        // alternation followed by optional parts like (?:…|\.\s?\.\s?\.) (see RegexProbeTest).
        .replace(Regex("""(?:\[|\()\s*…\s*(?:\]|\))"""), " ")
        .replace(Regex("""^[\s"“‘']*…\s*"""), "")
        .replace(Regex("""…(?=[\s"”’')\]]*$)"""), ".")
        .replace(Regex("""…\s+(?=["“‘(\[]?[A-Z])"""), ". ")
        .replace(Regex("""\s*…\s*"""), ", ")
        // dashes: ranges read "to", parenthetical dashes become pauses
        .replace(Regex("""(\d)\s*[–—-]\s*(\d)"""), "$1 to $2")
        .replace(Regex("""\s*[—–]\s*"""), ", ")
        .replace(Regex("""\[\d+]"""), "")
        .replace("&", " and ")
        .replace(Regex("""\s+"""), " ")
        .trim()
}
