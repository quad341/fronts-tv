package app.frontstv.net

import app.frontstv.httpEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

const val SITE = "https://fronts.co"

val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

class HttpException(val code: Int, message: String) : Exception("HTTP $code: $message")

/** JSON string literal for hand-built request bodies. */
fun jstr(s: String) = JsonPrimitive(s).toString()

/**
 * Minimal HTTP wrapper over Ktor. Requests to fronts.co and Google's identity endpoints carry a
 * fronts.co Referer/Origin, as the website's own requests do.
 */
class Http(engine: HttpClientEngine = httpEngine(), private val userAgent: String = "FrontsTV/0.1 (unofficial)") {
    private val client = HttpClient(engine) {
        expectSuccess = false
        install(HttpTimeout) { connectTimeoutMillis = 15_000; requestTimeoutMillis = 30_000 }
    }

    data class Resp(val code: Int, val body: String)

    suspend fun get(url: String, headers: Map<String, String> = emptyMap()) = send(HttpMethod.Get, url, headers, null)

    suspend fun postJson(url: String, body: String, headers: Map<String, String> = emptyMap()) =
        send(HttpMethod.Post, url, headers, TextContent(body, ContentType.Application.Json))

    suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String> = emptyMap()) =
        send(HttpMethod.Post, url, headers, FormDataContent(Parameters.build { form.forEach { (k, v) -> append(k, v) } }))

    suspend fun delete(url: String, headers: Map<String, String> = emptyMap()) = send(HttpMethod.Delete, url, headers, null)

    private suspend fun send(m: HttpMethod, url: String, headers: Map<String, String>, body: Any?): Resp {
        val r = client.request(url) {
            method = m
            header("User-Agent", userAgent)
            if (headers.keys.none { it.equals("Accept", true) }) header("Accept", "application/json")
            val host = url.substringAfter("://").substringBefore('/')
            if (host == "fronts.co" || host.endsWith("googleapis.com")) {
                header("Referer", "$SITE/"); header("Origin", SITE)
            }
            headers.forEach { (k, v) -> header(k, v) }
            if (body != null) setBody(body)
        }
        return Resp(r.status.value, r.bodyAsText())
    }
}
