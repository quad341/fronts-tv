package app.frontstv

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Regex shapes the text code relies on, checked on every target. Kotlin/Native's engine differs
 * from Java's; e.g. `(?:\[|\()\s*(?:…|\.\s?\.\s?\.)\s*(?:\]|\))` fails to match "[...]" there.
 */
class RegexProbeTest {
    @Test fun shapesWeUse() {
        val s = "beaches [...] we"
        assertTrue(Regex("""\.\s?\.\s?\.""").containsMatchIn(s))
        assertTrue(Regex("""(?:\[|\()\s*…\s*(?:\]|\))""").containsMatchIn("beaches […] we"))
        assertTrue(Regex("""[.!?…]+["'”’)\]]*\s+(?=["“‘(\[]?[A-Z0-9])""").containsMatchIn("stalled... Then"))
    }
}
