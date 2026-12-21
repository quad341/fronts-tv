package app.frontstv

import android.content.Context

/**
 * SharedPreferences-backed [KeyValueStore]. Reads any stored type as a string, so values written
 * by earlier versions (longs, booleans) still load.
 */
class PrefsStore(ctx: Context, name: String) : KeyValueStore {
    private val p = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun getString(key: String): String? = p.all[key]?.toString()
    override fun putString(key: String, value: String?) {
        p.edit().apply { if (value == null) remove(key) else { remove(key); putString(key, value) } }.apply()
    }
    override fun clear() = p.edit().clear().apply()
}
