package app.frontstv.auth

import android.content.Context
import android.util.Base64
import app.frontstv.net.HttpException
import app.frontstv.net.SITE
import app.frontstv.net.call
import app.frontstv.net.json
import app.frontstv.net.jsonBody
import app.frontstv.net.jstr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Sign-in state for the TV.
 *
 * Fronts accounts sign in with Firebase. The TV signs in with an emailed sign-in link
 * (the user pastes the link from their phone), keeps the Firebase refresh token, and from it:
 *  - short-lived Firebase ID tokens for video/podcast playback (/api/media/playback), and
 *  - a ~90-day Fronts app token (the official mobile PKCE flow) for /api/mobile/v1/content.
 */
class Session(context: Context) {
    private val prefs = context.getSharedPreferences("auth", Context.MODE_PRIVATE)
    private val lock = Mutex()

    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<State> = _state

    data class State(val signedIn: Boolean, val email: String?, val entitled: Boolean?)

    val signedIn get() = prefs.getString(K_REFRESH, null) != null

    private fun snapshot() = State(
        signedIn = prefs.getString(K_REFRESH, null) != null,
        email = prefs.getString(K_EMAIL, null),
        entitled = if (prefs.contains(K_ENTITLED)) prefs.getBoolean(K_ENTITLED, false) else null,
    )

    private fun publish() { _state.value = snapshot() }

    // ------------------------------------------------------------------ sign-in

    /** Ask Fronts to email a sign-in link (same as "Email me a sign-in link" on the website). */
    suspend fun requestLink(email: String) {
        val (code, body) = call(
            Request.Builder().url("$SITE/api/auth/link")
                .post(jsonBody("""{"email":${jstr(email.trim())}}""")).build()
        )
        if (code != 202) throw HttpException(code, errorText(body))
    }

    /** Finish sign-in from the pasted link (or bare oobCode). */
    suspend fun completeLink(email: String, linkOrCode: String) = lock.withLock {
        val oob = extractOobCode(linkOrCode) ?: throw IllegalArgumentException(
            "That doesn't look like a Fronts sign-in link."
        )
        val key = apiKey()
        val (code, body) = call(
            Request.Builder()
                .url("https://identitytoolkit.googleapis.com/v1/accounts:signInWithEmailLink?key=$key")
                .post(jsonBody("""{"email":${jstr(email.trim())},"oobCode":${jstr(oob)}}"""))
                .build()
        )
        if (code != 200) throw HttpException(code, firebaseError(body))
        val o = json.parseToJsonElement(body).jsonObject
        prefs.edit()
            .putString(K_REFRESH, o.str("refreshToken"))
            .putString(K_ID, o.str("idToken"))
            .putLong(K_ID_EXP, now() + (o.str("expiresIn")?.toLongOrNull() ?: 3600L))
            .putString(K_EMAIL, email.trim())
            .remove(K_APP).remove(K_APP_EXP)
            .apply()
    }.also {
        syncAccess()
        appToken(force = true)
        publish()
    }

    fun signOut() {
        prefs.edit().clear().apply()
        publish()
    }

    // ------------------------------------------------------------------ tokens

    suspend fun idToken(force: Boolean = false): String = lock.withLock {
        val cur = prefs.getString(K_ID, null)
        if (!force && cur != null && prefs.getLong(K_ID_EXP, 0) - now() > 300) return cur
        val refresh = prefs.getString(K_REFRESH, null) ?: throw NotSignedIn()
        val (code, body) = call(
            Request.Builder()
                .url("https://securetoken.googleapis.com/v1/token?key=${apiKey()}")
                .post(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh).build())
                .build()
        )
        if (code == 400 || code == 401 || code == 403) {
            // Refresh token revoked (signed out everywhere, password change, ...).
            signOut(); throw NotSignedIn()
        }
        if (code != 200) throw HttpException(code, firebaseError(body))
        val o = json.parseToJsonElement(body).jsonObject
        val id = o.str("id_token")!!
        prefs.edit()
            .putString(K_ID, id)
            .putString(K_REFRESH, o.str("refresh_token") ?: refresh)
            .putLong(K_ID_EXP, now() + (o.str("expires_in")?.toLongOrNull() ?: 3600L))
            .apply()
        id
    }

    suspend fun appToken(force: Boolean = false): String {
        lock.withLock {
            val cur = prefs.getString(K_APP, null)
            if (!force && cur != null && prefs.getLong(K_APP_EXP, 0) - now() > 86_400) return cur
        }
        val id = idToken()
        // PKCE exactly like fronts.co/mobile/auth: code_challenge -> code -> exchange.
        val verifier = b64u(ByteArray(48).also { SecureRandom().nextBytes(it) })
        val challenge = b64u(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val (c1, b1) = call(
            Request.Builder().url("$SITE/api/mobile/v1/auth/code")
                .header("Authorization", "Bearer $id")
                .post(jsonBody("""{"redirectUri":"fronts://auth","codeChallenge":"$challenge","state":"tv"}"""))
                .build()
        )
        if (c1 != 200) throw HttpException(c1, errorText(b1))
        val callback = json.parseToJsonElement(b1).jsonObject.str("callback")
            ?: throw HttpException(502, "no callback")
        val authCode = callback.replace("fronts://auth", "https://x/").toHttpUrl().queryParameter("code")
            ?: throw HttpException(502, "no code")
        val (c2, b2) = call(
            Request.Builder().url("$SITE/api/mobile/v1/auth/exchange")
                .post(jsonBody("""{"code":${jstr(authCode)},"codeVerifier":"$verifier","redirectUri":"fronts://auth"}"""))
                .build()
        )
        if (c2 != 200) throw HttpException(c2, errorText(b2))
        val o = json.parseToJsonElement(b2).jsonObject
        val token = o.str("token")!!
        val exp = o.str("expiresAt")?.let { runCatching { java.time.Instant.parse(it).epochSecond }.getOrNull() }
            ?: (now() + 30L * 86_400)
        val entitled = (o["entitlement"] as? JsonObject)?.get("isEntitled")?.jsonPrimitive?.content == "true"
        lock.withLock {
            prefs.edit().putString(K_APP, token).putLong(K_APP_EXP, exp).putBoolean(K_ENTITLED, entitled).apply()
        }
        publish()
        return token
    }

    /** The website calls /api/access right after sign-in to sync Insider status; do the same. */
    private suspend fun syncAccess() {
        runCatching {
            call(
                Request.Builder().url("$SITE/api/access")
                    .header("Authorization", "Bearer ${idToken()}")
                    .post(jsonBody("{}")).build()
            )
        }
    }

    // ------------------------------------------------------------------ helpers

    private suspend fun apiKey(): String {
        prefs.getString(K_API_KEY, null)?.let { return it }
        val (code, body) = call(Request.Builder().url("$SITE/auth-config.json").build())
        if (code != 200) throw HttpException(code, "auth-config")
        val key = json.parseToJsonElement(body).jsonObject["default"]!!.jsonObject.str("apiKey")!!
        prefs.edit().putString(K_API_KEY, key).apply()
        return key
    }

    class NotSignedIn : Exception("Not signed in")

    companion object {
        private const val K_REFRESH = "refresh"
        private const val K_ID = "id"
        private const val K_ID_EXP = "id_exp"
        private const val K_APP = "app"
        private const val K_APP_EXP = "app_exp"
        private const val K_EMAIL = "email"
        private const val K_ENTITLED = "entitled"
        private const val K_API_KEY = "api_key"

        private fun now() = System.currentTimeMillis() / 1000

        private fun b64u(b: ByteArray) =
            Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        private fun JsonObject.str(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.content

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
                m.startsWith("INVALID_OOB_CODE") || m.startsWith("EXPIRED_OOB_CODE") ->
                    "That link was already used or has expired. Send a new one."
                m.startsWith("INVALID_EMAIL") -> "That email doesn't match the link. Check the address."
                else -> m
            }
        }.getOrNull() ?: body.take(160)
    }
}

@Suppress("unused")
private fun JsonObject.long(k: String) = this[k]?.jsonPrimitive?.long
