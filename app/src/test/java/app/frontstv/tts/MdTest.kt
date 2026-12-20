package app.frontstv.tts

import org.junit.Assert.assertEquals
import org.junit.Test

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
}
