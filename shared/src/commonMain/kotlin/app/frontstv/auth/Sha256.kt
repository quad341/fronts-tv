package app.frontstv.auth

/** Plain SHA-256 (FIPS 180-4), so PKCE needs no platform crypto. */
internal object Sha256 {
    private val primes = generateSequence(2) { it + 1 }.filter { n -> (2 until n).none { n % it == 0 } }.take(64).toList()
    private fun frac32(x: Double): Int = ((x - kotlin.math.floor(x)) * 4294967296.0).toLong().toInt()
    // Round constants and initial hash: fractional bits of cube/square roots of the first primes.
    private val K = IntArray(64) { frac32(kotlin.math.cbrt(primes[it].toDouble())) }
    private val H0 = IntArray(8) { frac32(kotlin.math.sqrt(primes[it].toDouble())) }

    fun digest(input: ByteArray): ByteArray {
        val h = H0.copyOf()
        val bitLen = input.size.toLong() * 8
        val padLen = ((input.size + 8) / 64 + 1) * 64
        val msg = ByteArray(padLen)
        input.copyInto(msg)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) msg[padLen - 1 - i] = (bitLen ushr (8 * i)).toByte()
        val w = IntArray(64)
        for (block in 0 until padLen / 64) {
            for (t in 0 until 16) {
                val o = block * 64 + t * 4
                w[t] = (msg[o].toInt() and 0xff shl 24) or (msg[o + 1].toInt() and 0xff shl 16) or
                    (msg[o + 2].toInt() and 0xff shl 8) or (msg[o + 3].toInt() and 0xff)
            }
            for (t in 16 until 64) {
                val s0 = w[t - 15].rotateRight(7) xor w[t - 15].rotateRight(18) xor (w[t - 15] ushr 3)
                val s1 = w[t - 2].rotateRight(17) xor w[t - 2].rotateRight(19) xor (w[t - 2] ushr 10)
                w[t] = w[t - 16] + s0 + w[t - 7] + s1
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (t in 0 until 64) {
                val t1 = hh + (e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)) + ((e and f) xor (e.inv() and g)) + K[t] + w[t]
                val t2 = (a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)) + ((a and b) xor (a and c) xor (b and c))
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        return ByteArray(32) { i -> (h[i / 4] ushr (24 - 8 * (i % 4))).toByte() }
    }
}
