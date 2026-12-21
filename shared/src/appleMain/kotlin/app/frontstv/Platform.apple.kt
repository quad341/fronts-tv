package app.frontstv

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.darwin.Darwin
import platform.Foundation.NSUserDefaults

actual fun httpEngine(): HttpClientEngine = Darwin.create()

/** NSUserDefaults-backed store; [prefix] namespaces keys (e.g. "auth.", "history."). */
class UserDefaultsStore(private val prefix: String) : KeyValueStore {
    private val d = NSUserDefaults.standardUserDefaults
    override fun getString(key: String): String? = d.stringForKey(prefix + key)
    override fun putString(key: String, value: String?) {
        if (value == null) d.removeObjectForKey(prefix + key) else d.setObject(value, prefix + key)
    }
    override fun clear() {
        d.dictionaryRepresentation().keys.filterIsInstance<String>().filter { it.startsWith(prefix) }
            .forEach { d.removeObjectForKey(it) }
    }
}
