package app.frontstv.pair

import app.frontstv.auth.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * A tiny HTTP server on the LAN so a phone can sign the TV in.
 *
 * The phone opens http://<tv-ip>:<port>/?k=<key> (from the QR code on screen), enters the
 * account email, then pastes the sign-in link Fronts emails. The key in the URL keeps other
 * devices on the network from driving the flow. The server runs only while the pairing screen
 * is visible.
 */
class PairServer(private val session: Session) {

    enum class Step { EMAIL, LINK_SENT, WORKING, DONE }

    data class Status(val step: Step, val email: String? = null, val message: String? = null, val phoneSeen: Boolean = false)

    private val _status = MutableStateFlow(Status(Step.EMAIL))
    val status: StateFlow<Status> = _status

    val key: String = (1..8).map { ALPHABET[rng.nextInt(ALPHABET.length)] }.joinToString("")
    private var server: ServerSocket? = null
    var url: String? = null
        private set

    fun start(): String? {
        if (server != null) return url
        val ip = lanAddress() ?: return null
        val s = ServerSocket()
        s.reuseAddress = true
        val port = listOf(8765, 8766, 8767, 0).firstNotNullOfOrNull { p ->
            runCatching { s.bind(InetSocketAddress(p)); s.localPort }.getOrNull()
        } ?: return null
        server = s
        url = "http://$ip:$port/?k=$key"
        thread(name = "pair-server", isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { handle(c) }; runCatching { c.close() } }
            }
        }
        return url
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    // ------------------------------------------------------------------ http

    private fun handle(c: Socket) {
        c.soTimeout = 15_000
        val inp = BufferedInputStream(c.getInputStream())
        val requestLine = readLine(inp) ?: return
        val headers = HashMap<String, String>()
        while (true) {
            val l = readLine(inp) ?: return
            if (l.isEmpty()) break
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val (method, target) = requestLine.split(" ").let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "/") }
        val path = target.substringBefore('?')
        val query = parseForm(target.substringAfter('?', ""))
        val len = headers["content-length"]?.toIntOrNull()?.coerceAtMost(64 * 1024) ?: 0
        val body = if (len > 0) {
            val buf = ByteArray(len)
            var n = 0
            while (n < len) { val r = inp.read(buf, n, len - n); if (r < 0) break; n += r }
            String(buf, 0, n, Charsets.UTF_8)
        } else ""
        val form = if (method == "POST") parseForm(body) else emptyMap()
        val out = c.getOutputStream()

        if (path == "/favicon.ico") return respond(out, 404, "text/plain", "")
        val k = form["k"] ?: query["k"]
        if (k != key) return respond(out, 403, "text/html", page(null, "This pairing link has expired. Scan the code on the TV again."))
        if (!_status.value.phoneSeen) _status.value = _status.value.copy(phoneSeen = true)

        when {
            method == "POST" && path == "/email" -> {
                val email = form["email"].orEmpty().trim()
                if (!email.contains('@')) {
                    _status.value = _status.value.copy(message = "Enter the email you use for Fronts.")
                } else {
                    _status.value = Status(Step.WORKING, email, phoneSeen = true)
                    _status.value = runCatching { runBlocking { session.requestLink(email) } }.fold(
                        { Status(Step.LINK_SENT, email, phoneSeen = true) },
                        { Status(Step.EMAIL, email, "Couldn't send the link: ${it.message}", true) },
                    )
                }
                redirect(out)
            }
            method == "POST" && path == "/link" -> {
                val cur = _status.value
                val email = cur.email
                if (email == null) { redirect(out); return }
                _status.value = cur.copy(step = Step.WORKING, message = null)
                _status.value = runCatching { runBlocking { session.completeLink(email, form["link"].orEmpty()) } }.fold(
                    { Status(Step.DONE, email, phoneSeen = true) },
                    { Status(Step.LINK_SENT, email, it.message ?: "Sign-in failed.", true) },
                )
                redirect(out)
            }
            method == "POST" && path == "/restart" -> {
                _status.value = Status(Step.EMAIL, phoneSeen = true)
                redirect(out)
            }
            else -> respond(out, 200, "text/html", page(_status.value, null))
        }
    }

    private fun redirect(out: OutputStream) {
        val msg = "HTTP/1.1 303 See Other\r\nLocation: /?k=$key\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(msg.toByteArray()); out.flush()
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        val reason = mapOf(200 to "OK", 403 to "Forbidden", 404 to "Not Found")[code] ?: "OK"
        out.write(
            ("HTTP/1.1 $code $reason\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${b.size}\r\n" +
                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray()
        )
        out.write(b); out.flush()
    }

    private fun readLine(inp: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = inp.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) return buf.toString("UTF-8").trimEnd('\r')
            if (buf.size() > 8192) return null
            buf.write(b)
        }
    }

    private fun parseForm(s: String): Map<String, String> =
        s.split('&').filter { it.isNotEmpty() }.associate {
            val k = it.substringBefore('=')
            val v = it.substringAfter('=', "")
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

    // ------------------------------------------------------------------ page

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(st: Status?, fatal: String?): String {
        val inner = when {
            fatal != null -> "<p>${esc(fatal)}</p>"
            st == null -> ""
            st.step == Step.DONE -> """
                <div class="done">✓</div>
                <h2>Your TV is signed in</h2>
                <p>You can close this page. Enjoy Fronts on the big screen.</p>"""
            st.step == Step.WORKING -> """
                <h2>Working…</h2><p>One moment.</p>
                <script>setTimeout(()=>location.reload(),1500)</script>"""
            st.step == Step.LINK_SENT -> """
                <div class="steps"><span class="on">1</span><span class="on">2</span></div>
                <h2>Check your email</h2>
                <p>Fronts sent a sign-in link to <b>${esc(st.email ?: "")}</b>.</p>
                <ol>
                  <li>Open the email from Fronts.</li>
                  <li><b>Press and hold</b> the sign-in link and choose <b>Copy Link</b>. Don't tap it — that would sign in this phone instead.</li>
                  <li>Come back here and paste it below.</li>
                </ol>
                ${st.message?.let { "<p class=err>${esc(it)}</p>" } ?: ""}
                <form method="post" action="/link">
                  <input type="hidden" name="k" value="$key">
                  <textarea name="link" rows="4" placeholder="https://fronts.co/login/?mode=signIn&amp;oobCode=…"
                    autocapitalize="off" autocorrect="off" spellcheck="false" required></textarea>
                  <button>Sign in the TV</button>
                </form>
                <form method="post" action="/restart"><input type="hidden" name="k" value="$key">
                  <button class="link">Use a different email / send again</button></form>"""
            else -> """
                <div class="steps"><span class="on">1</span><span>2</span></div>
                <h2>Sign in your TV</h2>
                <p>Enter the email you use for Fronts. We'll ask Fronts to email you a sign-in link.</p>
                ${st.message?.let { "<p class=err>${esc(it)}</p>" } ?: ""}
                <form method="post" action="/email">
                  <input type="hidden" name="k" value="$key">
                  <input type="email" name="email" value="${esc(st.email ?: "")}" placeholder="you@example.com"
                    autocomplete="email" autocapitalize="off" required>
                  <button>Email me a link</button>
                </form>"""
        }
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Fronts.co TV · Sign in</title>
<style>
:root{color-scheme:dark}
body{margin:0;font:17px/1.5 -apple-system,system-ui,sans-serif;background:#0d1117;color:#e8e6e3}
main{max-width:460px;margin:0 auto;padding:28px 22px 48px}
.brand{font:700 15px/1 Georgia,serif;letter-spacing:.18em;color:#d9b36c;margin-bottom:26px}
h2{font:600 26px/1.2 Georgia,serif;margin:0 0 10px}
p,li{color:#b9b6b0} b{color:#fff}
ol{padding-left:22px} li{margin:6px 0}
input,textarea{box-sizing:border-box;width:100%;font:inherit;color:#fff;background:#161b22;border:1px solid #30363d;border-radius:10px;padding:14px;margin:8px 0 14px}
textarea{font-size:14px}
button{width:100%;font:600 17px/1 inherit;padding:16px;border:0;border-radius:10px;background:#d9b36c;color:#111;cursor:pointer}
button.link{background:none;color:#8b949e;font-weight:400;font-size:15px;margin-top:14px}
.err{color:#ff8a80}
.steps{display:flex;gap:8px;margin-bottom:18px}
.steps span{width:28px;height:28px;border-radius:50%;display:grid;place-items:center;background:#21262d;color:#8b949e;font-size:14px}
.steps span.on{background:#d9b36c;color:#111}
.done{font-size:56px;color:#7ee787}
</style></head><body><main><div class="brand">FRONTS.CO&nbsp;TV</div>$inner</main></body></html>"""
    }

    companion object {
        private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
        private val rng = SecureRandom()

        fun lanAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else if (it.name.startsWith("eth")) 1 else 2 }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
                ?.hostAddress
        }.getOrNull()
    }
}
