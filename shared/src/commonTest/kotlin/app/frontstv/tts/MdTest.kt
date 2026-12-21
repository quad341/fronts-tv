package app.frontstv.tts

import kotlin.test.assertEquals
import kotlin.test.Test

class MdTest {
    private fun sents(t: String) = Md.sentences(t).map { t.substring(it.first, it.last + 1) }

    @Test fun trailingEllipsisBecomesFullStop() {
        assertEquals("And then the line broke.", Md.speakable("And then the line broke..."))
        assertEquals("And then the line broke.", Md.speakable("And then the line broke…"))
        assertEquals("He paused.”", Md.speakable("He paused…”"))
    }

    @Test fun midEllipsisIsAPause() {
        assertEquals("It was, complicated.", Md.speakable("It was… complicated."))
        assertEquals("It was, complicated.", Md.speakable("It was . . . complicated."))
    }

    @Test fun leadingEllipsisAndOmissionsAreSilent() {
        assertEquals("and the war went on.", Md.speakable("...and the war went on."))
        assertEquals("We will fight on the beaches we shall never surrender.",
            Md.speakable("We will fight on the beaches [...] we shall never surrender."))
    }

    @Test fun dashes() {
        assertEquals("From 1990 to 2000 the border held.", Md.speakable("From 1990–2000 the border held."))
        assertEquals("The army, exhausted, withdrew.", Md.speakable("The army – exhausted – withdrew."))
    }

    @Test fun ellipsisEndsASentenceButAbbreviationsDoNot() {
        assertEquals(listOf("The talks stalled...", "Then Russia moved."), sents("The talks stalled... Then Russia moved."))
        assertEquals(1, sents("Gen. Smith met U.S. officials in Kyiv today.").size)
        assertEquals(listOf("It was a long night.", "Nobody slept."), sents("It was a long night. Nobody slept."))
    }

    @Test fun numbersAreSpokenNaturally() {
        assertEquals("about twenty-two thousand troops", Numbers.normalize("about 22,000 troops"))
        assertEquals("one million two hundred thirty-four thousand five hundred sixty-seven", Numbers.normalize("1,234,567"))
        assertEquals("1.5 billion dollars in aid", Numbers.normalize("$1.5 billion in aid"))
        assertEquals("twenty thousand dollars", Numbers.normalize("$20,000"))
        assertEquals("40 million euros", Numbers.normalize("€40m"))
        assertEquals("rose 12 percent", Numbers.normalize("rose 12%"))
        assertEquals("In 1984 and 2026, 3.5 tonnes", Numbers.normalize("In 1984 and 2026, 3.5 tonnes"))
        assertEquals("twelve thousand three hundred forty-five point six", Numbers.normalize("12,345.6"))
        assertEquals("lists 1, 2, 3", Numbers.normalize("lists 1, 2, 3"))
    }
}
