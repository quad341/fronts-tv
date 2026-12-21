package app.frontstv.auth

import app.frontstv.KeyValueStore
import app.frontstv.net.Http
import app.frontstv.net.HttpException
import app.frontstv.net.SITE
import app.frontstv.net.jstr
import app.frontstv.net.json
import app.frontstv.nowSeconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.random.Random

/**
 * Sign-in state for a TV.
 *
 * Fronts accounts sign in with Firebase. The TV signs in with an emailed sign-in link (pasted from
 * a phone), keeps the Firebase refresh token, and from it gets:
 *  - short-lived Firebase ID tokens, for video/podcast playback (/api/media/playback), and
 *  - a ~90-day Fronts app token via the official mobile PKCE flow, for /api/mobile/v1/content.
 */
class Session(private val store: KeyValueStore, private val http: Http) {
    private val lock = Mutex()

    data class State(val signedIn: Boolean, val email: String?, val entitled: Boolean?)

    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<State> = _state

    val signedIn get() = store.getString(K_REFRESH) != null

    private fun snapshot() = State(store.getString(K_REFRESH) != null, store.getString(K_EMAIL), store.getBoolean(K_ENTITLED))
    private fun publish() { _state.value = snapshot() }

    class NotSignedIn : Exception("Not signed in")

    // ------------------------------------------------------------------ sign-in

    /** Ask Fronts to email a sign-in link (same as "Email me a sign-in link" on the website). */
    @Throws(Exception::class)
    suspend fun requestLink(email: String) {
        val r = http.postJson("$SITE/api/auth/link", """{"email":${jstr(email.trim())}}""")
        if (r.code != 202) throw HttpException(r.code, errorText(r.body))
    }

    /** Finish sign-in from the pasted link (or bare oobCode). */
    @Throws(Exception::class)
    suspend fun completeLink(email: String, linkOrCode: String) {
        val oob = extractOobCode(linkOrCode) ?: throw IllegalArgumentException("That doesn't look like a Fronts sign-in link.")
        lock.withLock {
            val r = http.postJson(
                "https://identitytoolkit.googleapis.com/v1/accounts:signInWithEmailLink?key=${apiKey()}",
                """{"email":${jstr(email.trim())},"oobCode":${jstr(oob)}}""",
            )
            if (r.code != 200) throw HttpException(r.code, firebaseError(r.body))
            val o = json.parseToJsonElement(r.body).jsonObject
            store.putString(K_REFRESH, o.str("refreshToken"))
            store.putString(K_ID, o.str("idToken"))
            store.putLong(K_ID_EXP, nowSeconds() + (o.str("expiresIn")?.toLongOrNull() ?: 3600L))
            store.putString(K_EMAIL, email.trim())
            store.putString(K_APP, null); store.putString(K_APP_EXP, null)
        }
        syncAccess()
        appToken(force = true)
        publish()
    }

    fun signOut() {
        val key = store.getString(K_API_KEY)
        store.clear()
        key?.let { store.putString(K_API_KEY, it) }
        publish()
    }

    // ------------------------------------------------------------------ tokens

    @Throws(Exception::class)

    suspend fun idToken(force: Boolean = false): String = lock.withLock {
        val cur = store.getString(K_ID)
        if (!force && cur != null && store.getLong(K_ID_EXP) - nowSeconds() > 300) return cur
        val refresh = store.getString(K_REFRESH) ?: throw NotSignedIn()
        val r = http.postForm(
            "https://securetoken.googleapis.com/v1/token?key=${apiKey()}",
            mapOf("grant_type" to "refresh_token", "refresh_token" to refresh),
        )
        if (r.code == 400 || r.code == 401 || r.code == 403) {
            // Refresh token revoked (signed out everywhere, password change, ...).
            signOut(); throw NotSignedIn()
        }
        if (r.code != 200) throw HttpException(r.code, firebaseError(r.body))
        val o = json.parseToJsonElement(r.body).jsonObject
        val id = o.str("id_token")!!
        store.putString(K_ID, id)
        store.putString(K_REFRESH, o.str("refresh_token") ?: refresh)
        store.putLong(K_ID_EXP, nowSeconds() + (o.str("expires_in")?.toLongOrNull() ?: 3600L))
        id
    }

    @Throws(Exception::class)

    suspend fun appToken(force: Boolean = false): String {
        lock.withLock {
            val cur = store.getString(K_APP)
            if (!force && cur != null && store.getLong(K_APP_EXP) - nowSeconds() > 86_400) return cur
        }
        val id = idToken()
        // PKCE exactly like fronts.co/mobile/auth: code_challenge -> code -> exchange.
        val verifier = b64u(Random.Default.nextBytes(48))
        val challenge = b64u(Sha256.digest(verifier.encodeToByteArray()))
        val r1 = http.postJson(
            "$SITE/api/mobile/v1/auth/code",
            """{"redirectUri":"fronts://auth","codeChallenge":"$challenge","state":"tv"}""",
            mapOf("Authorization" to "Bearer $id"),
        )
        if (r1.code != 200) throw HttpException(r1.code, errorText(r1.body))
        val callback = json.parseToJsonElement(r1.body).jsonObject.str("callback") ?: throw HttpException(502, "no callback")
        val code = Regex("""[?&]code=([^&]+)""").find(callback)?.groupValues?.get(1) ?: throw HttpException(502, "no code")
        val r2 = http.postJson(
            "$SITE/api/mobile/v1/auth/exchange",
            """{"code":${jstr(decodeQuery(code))},"codeVerifier":"$verifier","redirectUri":"fronts://auth"}""",
        )
        if (r2.code != 200) throw HttpException(r2.code, errorText(r2.body))
        val o = json.parseToJsonElement(r2.body).jsonObject
        val token = o.str("token")!!
        val exp = o.str("expiresAt")?.let { runCatching { Instant.parse(it).epochSeconds }.getOrNull() } ?: (nowSeconds() + 30L * 86_400)
        val entitled = (o["entitlement"] as? JsonObject)?.get("isEntitled")?.jsonPrimitive?.content == "true"
        lock.withLock {
            store.putString(K_APP, token); store.putLong(K_APP_EXP, exp); store.putBoolean(K_ENTITLED, entitled)
        }
        publish()
        return token
    }

    /** The website calls /api/access right after sign-in to sync Insider status; do the same. */
    private suspend fun syncAccess() {
        runCatching { http.postJson("$SITE/api/access", "{}", mapOf("Authorization" to "Bearer ${idToken()}")) }
    }

    private suspend fun apiKey(): String {
        store.getString(K_API_KEY)?.let { return it }
        val r = http.get("$SITE/auth-config.json")
        if (r.code != 200) throw HttpException(r.code, "auth-config")
        val key = json.parseToJsonElement(r.body).jsonObject["default"]!!.jsonObject.str("apiKey")!!
        store.putString(K_API_KEY, key)
        return key
    }

    companion object {
        private const val K_REFRESH = "refresh"
        private const val K_ID = "id"
        private const val K_ID_EXP = "id_exp"
        private const val K_APP = "app"
        private const val K_APP_EXP = "app_exp"
        private const val K_EMAIL = "email"
        private const val K_ENTITLED = "entitled"
        private const val K_API_KEY = "api_key"

        @OptIn(ExperimentalEncodingApi::class)
        internal fun b64u(b: ByteArray) = Base64.UrlSafe.encode(b).trimEnd('=')

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.content

        private fun decodeQuery(s: String) = s.replace(Regex("%([0-9A-Fa-f]{2})")) { it.groupValues[1].toInt(16).toChar().toString() }

        /** Accepts the full emailed URL, a URL wrapped by a mail tracker, or the bare code. */
        fun extractOobCode(input: String): String? {
            val s = input.trim()
            Regex("""oobCode(?:=|%3D)([A-Za-z0-9_-]{20,})""").find(s)?.let { return it.groupValues[1] }
            if (Regex("""^[A-Za-z0-9_-]{30,}$""").matches(s)) return s
            return null
        }

        private fun errorText(body: String) = runCatching {
            json.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.content
        }.getOrNull() ?: body.take(160)

        private fun firebaseError(body: String) = runCatching {
            val m = json.parseToJsonElement(body).jsonObject["error"]!!.jsonObject["message"]!!.jsonPrimitive.content
            when {
                m.startsWith("INVALID_OOB_CODE") || m.startsWith("EXPIRED_OOB_CODE") -> "That link was already used or has expired. Send a new one."
                m.startsWith("INVALID_EMAIL") -> "That email doesn't match the link. Check the address."
                else -> m
            }
        }.getOrNull() ?: body.take(160)
    }
}
