package app.frontstv

import app.frontstv.auth.Sha256
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

class Sha256JvmTest {
    @Test fun matchesJdkForManyLengths() {
        val r = Random(42)
        for (n in 0..300) {
            val b = r.nextBytes(n)
            assertContentEquals(MessageDigest.getInstance("SHA-256").digest(b), Sha256.digest(b), "length $n")
        }
    }
}
