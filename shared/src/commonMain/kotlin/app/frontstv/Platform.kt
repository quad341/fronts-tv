package app.frontstv

import io.ktor.client.engine.HttpClientEngine
import kotlinx.datetime.Clock

/** Tiny persistent key-value store (SharedPreferences on Android, NSUserDefaults on Apple). */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun getLong(key: String, default: Long = 0L): Long = getString(key)?.toLongOrNull() ?: default
    fun putLong(key: String, value: Long) = putString(key, value.toString())
    fun getBoolean(key: String): Boolean? = getString(key)?.toBooleanStrictOrNull()
    fun putBoolean(key: String, value: Boolean) = putString(key, value.toString())
    fun contains(key: String) = getString(key) != null
    fun clear()
}

/** In-memory store, for tests and as a fallback. */
class MemoryStore : KeyValueStore {
    private val m = HashMap<String, String>()
    override fun getString(key: String) = m[key]
    override fun putString(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
    override fun clear() = m.clear()
}

/** The platform's HTTP engine (OkHttp on Android/JVM, NSURLSession on Apple). */
expect fun httpEngine(): HttpClientEngine

fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()
fun nowSeconds(): Long = nowMillis() / 1000
