package com.moviesstreaming

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import androidx.compose.runtime.mutableStateListOf

/** Chromecasts/Google TVs (mDNS "_googlecast._tcp") and DLNA/UPnP renderers (SSDP) on this Wi-Fi. */
internal class AndroidCaster(context: Context, private val relay: CastRelay) : Caster {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val saved = app.getSharedPreferences("moviesstreaming-cast", Context.MODE_PRIVATE)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val found = mutableStateListOf<CastTarget>()
    private val where = HashMap<String, Pair<String, Int>>()
    private val dlna = HashMap<String, DlnaDevice>()
    override val targets: List<CastTarget> get() = found
    private var listener: NsdManager.DiscoveryListener? = null
    private var lock: WifiManager.MulticastLock? = null
    private var preferredNow: CastTarget? = null // set only after an explicit pick; never loaded from storage
    override val preferred: CastTarget? get() = null
    @Volatile private var looking = false
    private var ssdpThread: Thread? = null
    /** One is asked about at a time: Android refuses a second while one is being answered. */
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    // No saved TV is loaded at start: TVs are only found when the cast screen asks (look(true)).
    // Addresses saved by remember() are kept only as a history for players, never pre-selected.

    private fun keepCast(t: CastTarget, host: String, port: Int) {
        saved.edit().putString("kind", t.kind.name).putString("id", t.id).putString("name", t.name).putString("host", host).putInt("port", port).remove("base").remove("av").remove("rc").apply()
    }
    private fun keepDlna(t: CastTarget, d: DlnaDevice) {
        saved.edit().putString("kind", t.kind.name).putString("id", t.id).putString("name", t.name).putString("host", d.base).putString("base", d.base)
            .putString("av", d.avControl).putString("avType", d.avType).putString("rc", d.rcControl).putString("rcType", d.rcType).apply()
    }

    override fun remember(target: CastTarget) {
        // Never auto-pick this TV: only remember it to keep its address (never loaded as selected).
        if (target.kind == CastKind.Dlna) {
            synchronized(dlna) { dlna[target.id] }?.let { keepDlna(target, it) }
        } else {
            val pair = synchronized(where) { where[target.id] }
            if (pair != null) keepCast(target, pair.first, pair.second)
        }
    }

    override fun look(on: Boolean) {
        if (on == looking) return
        if (!on) {
            looking = false
            listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }; listener = null
            ssdpThread?.interrupt(); ssdpThread = null
            lock?.let { runCatching { it.release() } }; lock = null
            return
        }
        looking = true
        runCatching {
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wifi != null && lock == null) lock = wifi.createMulticastLock("moviesstreaming-cast").apply { setReferenceCounted(false); acquire() }
        }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { android.util.Log.w("Movies Streaming", "cast discovery failed code=$code"); listener = null }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) { synchronized(queue) { queue.addLast(info) }; resolveNext() }
            override fun onServiceLost(info: NsdServiceInfo) {
                val id = info.serviceName
                main.post { if (preferredNow?.id != id) found.removeAll { it.id == id } }
            }
        }
        listener = l
        runCatching { nsd.discoverServices("_googlecast._tcp", NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { listener = null }
        // DLNA renderers answer SSDP; search again every few seconds while the TV list is open.
        val th = Thread({
            while (looking) {
                val devices = runCatching { DlnaFinder.find(2600) }.getOrDefault(emptyList())
                if (devices.isNotEmpty()) main.post {
                    for (d in devices) {
                        val t = CastTarget(d.id, d.name + " (DLNA)", CastKind.Dlna)
                        synchronized(dlna) { dlna[d.id] = d }
                        found.removeAll { it.id == d.id || (it.kind == CastKind.Dlna && it.name == t.name) }
                        found.add(t)
                        if (preferredNow?.let { it.id == d.id || it.name == t.name || it.name == d.name } == true) { preferredNow = t }
                    }
                }
                var waited = 0
                while (looking && waited < 4000) { runCatching { Thread.sleep(500) }; waited += 500 }
            }
        }, "dlna-find").apply { isDaemon = true }
        ssdpThread = th; th.start()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        val info = synchronized(queue) { if (resolving) return; queue.removeFirstOrNull()?.also { resolving = true } } ?: return
        runCatching {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) { android.util.Log.w("Movies Streaming", "cast resolve failed ${i.serviceName} code=$code"); done() }
                override fun onServiceResolved(i: NsdServiceInfo) {
                    val host = i.host?.hostAddress
                    android.util.Log.w("Movies Streaming", "cast found ${i.serviceName} at $host:${i.port}")
                    if (host != null) {
                        val name = i.attributes["fn"]?.let { String(it) }?.takeIf { it.isNotBlank() } ?: i.serviceName.substringBeforeLast('-').replace('-', ' ')
                        val id = i.serviceName
                        val t = CastTarget(id, name, CastKind.Chromecast)
                        synchronized(where) { where[id] = host to i.port }
                        main.post {
                            found.removeAll { it.id == id || (it.name == name && it.kind == CastKind.Chromecast && it != preferredNow) }
                            found.add(t)
                            if (preferredNow?.kind == CastKind.Chromecast && (preferredNow?.id == id || preferredNow?.name == name)) { preferredNow = t }
                        }
                    }
                    done()
                }
            })
        }.onFailure { done() }
    }
    private fun done() { synchronized(queue) { resolving = false }; resolveNext() }

    override fun player(target: CastTarget): CastPlayer {
        if (target.kind == CastKind.Dlna) {
            val d = synchronized(dlna) { dlna[target.id] } ?: DlnaDevice(target.id, target.name, "", "", "", null, null)
            return DlnaPlayer(target, d, relay)
        }
        val (host, port) = synchronized(where) { where[target.id] } ?: ("" to 8009)
        android.util.Log.w("Movies Streaming", "cast player ${target.name} -> $host:$port")
        return ChromecastPlayer(target, host, port, relay)
    }
}
