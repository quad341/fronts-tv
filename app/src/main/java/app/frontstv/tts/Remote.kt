package app.frontstv.tts

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import app.frontstv.net.jstr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Optional voice servers on the local network (server/fronts_tts_server.py), found via mDNS
 * (_fronts-tts._tcp). Their voices show up alongside the built-in ones; if a server goes away
 * mid-article the reader falls back to the on-device voice.
 */
object Remote {
    private const val TAG = "RemoteTts"
    private const val SERVICE = "_fronts-tts._tcp."
    private const val PORT = 8790
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable data class RVoice(val id: String, val label: String)
    @Serializable data class VoiceList(val voices: List<RVoice> = emptyList(), val default: String? = null)
    @Serializable data class Server(val name: String, val url: String, val voices: List<RVoice>)

    private val _servers = MutableStateFlow<List<Server>>(emptyList())
    val servers: StateFlow<List<Server>> = _servers

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private var nsd: NsdManager? = null

    /** Restore servers seen last time (so voices are listed instantly), then browse the LAN. */
    fun start(ctx: Context) {
        val prefs = ctx.getSharedPreferences("remote_tts", Context.MODE_PRIVATE)
        prefs.getString("servers", null)?.let { s ->
            runCatching { _servers.value = json.decodeFromString<List<Server>>(s) }
        }
        // Re-validate remembered servers in the background.
        thread(name = "tts-probe", isDaemon = true) {
            _servers.value.forEach { srv -> if (fetchVoices(srv.url) == null) Log.i(TAG, "${srv.url} not answering") }
        }
        // mDNS is unreliable on some TVs; if it hasn't found anything shortly, scan the subnet.
        thread(name = "tts-scan", isDaemon = true) {
            Thread.sleep(5000)
            if (_servers.value.none { fetchVoices(it.url) != null }) scanSubnet(ctx)
        }
        val m = ctx.getSystemService(NsdManager::class.java) ?: return
        nsd = m
        runCatching {
            m.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.DiscoveryListener {
                override fun onServiceFound(info: NsdServiceInfo) { Log.i(TAG, "mdns found ${info.serviceName}"); resolve(ctx, m, info) }
                override fun onServiceLost(info: NsdServiceInfo) {}
                override fun onDiscoveryStarted(serviceType: String) { Log.i(TAG, "mdns discovery started") }
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { Log.w(TAG, "discovery failed $errorCode") }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            })
        }
    }

    @Suppress("DEPRECATION")
    private fun resolve(ctx: Context, m: NsdManager, info: NsdServiceInfo) {
        m.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "resolve failed $errorCode for ${serviceInfo.serviceName}")
            }
            override fun onServiceResolved(si: NsdServiceInfo) {
                val host = si.host?.hostAddress ?: return
                if (host.contains(':')) return // prefer IPv4 URLs
                val url = "http://$host:${si.port}"
                thread(isDaemon = true) {
                    val vl = fetchVoices(url) ?: return@thread
                    add(ctx, Server(si.serviceName, url, vl.voices))
                }
            }
        })
    }

    /** Look for the voice server's port on every address of the TV's /24 network. */
    private fun scanSubnet(ctx: Context) {
        val ip = app.frontstv.pair.PairServer.lanAddress() ?: return
        val base = ip.substringBeforeLast('.')
        val pool = java.util.concurrent.Executors.newFixedThreadPool(48)
        val t0 = System.currentTimeMillis()
        val hits = java.util.Collections.synchronizedList(mutableListOf<String>())
        for (i in 1..254) {
            val host = "$base.$i"
            if (host == ip) continue
            pool.execute {
                runCatching {
                    java.net.Socket().use { s -> s.connect(java.net.InetSocketAddress(host, PORT), 350) }
                    hits += host
                }
            }
        }
        pool.shutdown(); pool.awaitTermination(10, TimeUnit.SECONDS)
        Log.i(TAG, "subnet scan ${System.currentTimeMillis() - t0}ms, open: $hits")
        for (h in hits) {
            val url = "http://$h:$PORT"
            val health = runCatching {
                http.newCall(Request.Builder().url("$url/health").build()).execute().use { r -> if (r.isSuccessful) r.body!!.string() else null }
            }.getOrNull() ?: continue
            val name = Regex("\"name\":\\s*\"([^\"]+)\"").find(health)?.groupValues?.get(1) ?: "Voice server"
            val vl = fetchVoices(url) ?: continue
            add(ctx, Server(name, url, vl.voices))
        }
    }

    private fun add(ctx: Context, srv: Server) {
        _servers.value = _servers.value.filter { it.name != srv.name && it.url != srv.url } + srv
        ctx.getSharedPreferences("remote_tts", Context.MODE_PRIVATE).edit()
            .putString("servers", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Server.serializer()), _servers.value))
            .apply()
        Log.i(TAG, "found ${srv.name} at ${srv.url} with ${srv.voices.size} voices")
    }

    private fun fetchVoices(url: String): VoiceList? = runCatching {
        http.newCall(Request.Builder().url("$url/voices").build()).execute().use { r ->
            if (!r.isSuccessful) null else json.decodeFromString<VoiceList>(r.body!!.string())
        }
    }.getOrNull()

    private fun jsonBody(s: String) = s.toRequestBody("application/json".toMediaType())

    /** Voice ids look like "remote|<server url>|<voice id>". */
    fun voices(): List<Voice> = _servers.value.flatMap { s ->
        s.voices.map { v -> Voice("remote|${s.url}|${v.id}", "${v.label} · ${s.name}", java.io.File(""), Voice.Kind.REMOTE) }
    }

    fun engine(v: Voice): TtsEngine {
        val (_, url, voice) = v.id.split('|', limit = 3)
        return object : TtsEngine {
            override val sampleRate = 24000
            override fun synth(text: String, speed: Float): FloatArray {
                val req = Request.Builder().url("$url/synth")
                    .post(jsonBody("""{"text":${jstr(text)},"voice":${jstr(voice)},"speed":$speed}"""))
                    .build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("voice server ${r.code}")
                    return wavToFloat(r.body!!.bytes())
                }
            }
        }
    }

    /** 16-bit mono PCM WAV -> floats (finds the data chunk rather than assuming a 44-byte header). */
    private fun wavToFloat(b: ByteArray): FloatArray {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        var p = 12
        while (p + 8 <= b.size) {
            val id = String(b, p, 4, Charsets.US_ASCII)
            val len = bb.getInt(p + 4)
            if (id == "data") {
                val n = minOf(len, b.size - p - 8) / 2
                val out = FloatArray(n)
                for (i in 0 until n) out[i] = bb.getShort(p + 8 + i * 2) / 32768f
                return out
            }
            p += 8 + len + (len and 1)
        }
        throw java.io.IOException("bad wav")
    }
}
