package com.streamlah

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import androidx.compose.runtime.mutableStateListOf

/** Chromecasts/Google TVs (mDNS "_googlecast._tcp") and DLNA/UPnP renderers (SSDP) on this Wi-Fi. */
internal class AndroidCaster(context: Context, private val relay: CastRelay) : Caster {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val saved = app.getSharedPreferences("streamlah-cast", Context.MODE_PRIVATE)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val found = mutableStateListOf<CastTarget>()
    private val where = HashMap<String, Pair<String, Int>>()
    private val dlna = HashMap<String, DlnaDevice>()
    override val targets: List<CastTarget> get() = found
    private var listener: NsdManager.DiscoveryListener? = null
    private var lock: WifiManager.MulticastLock? = null
    private var preferredNow: CastTarget? = null
    override val preferred: CastTarget? get() = preferredNow
    @Volatile private var looking = false
    private var ssdpThread: Thread? = null
    /** One is asked about at a time: Android refuses a second while one is being answered. */
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    init {
        // The TV sent to last: usable at once, before mDNS/SSDP answers (they answer slowly, or not at all on some phones).
        val id = saved.getString("id", null)
        val host = saved.getString("host", null)
        val kind = saved.getString("kind", null)?.let { runCatching { CastKind.valueOf(it) }.getOrNull() } ?: CastKind.Chromecast
        if (!id.isNullOrBlank() && !host.isNullOrBlank()) {
            val name = saved.getString("name", null)?.takeIf { it.isNotBlank() } ?: "TV"
            if (kind == CastKind.Dlna) {
                val base = saved.getString("base", null)
                val av = saved.getString("av", null)
                if (!base.isNullOrBlank() && !av.isNullOrBlank()) {
                    val d = DlnaDevice(id, name.removeSuffix(" (DLNA)"), base, av, saved.getString("avType", null) ?: "urn:schemas-upnp-org:service:AVTransport:1", saved.getString("rc", null), saved.getString("rcType", null))
                    dlna[id] = d
                    val t = CastTarget(id, name, CastKind.Dlna)
                    preferredNow = t; found.add(t)
                }
            } else {
                val t = CastTarget(id, name, CastKind.Chromecast)
                preferredNow = t; where[id] = host to saved.getInt("port", 8009); found.add(t)
            }
        }
    }

    private fun keepCast(t: CastTarget, host: String, port: Int) {
        saved.edit().putString("kind", t.kind.name).putString("id", t.id).putString("name", t.name).putString("host", host).putInt("port", port).remove("base").remove("av").remove("rc").apply()
    }
    private fun keepDlna(t: CastTarget, d: DlnaDevice) {
        saved.edit().putString("kind", t.kind.name).putString("id", t.id).putString("name", t.name).putString("host", d.base).putString("base", d.base)
            .putString("av", d.avControl).putString("avType", d.avType).putString("rc", d.rcControl).putString("rcType", d.rcType).apply()
    }

    override fun remember(target: CastTarget) {
        preferredNow = target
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
            if (wifi != null && lock == null) lock = wifi.createMulticastLock("streamlah-cast").apply { setReferenceCounted(false); acquire() }
        }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { listener = null }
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
                        if (preferredNow?.let { it.id == d.id || it.name == t.name || it.name == d.name } == true) { preferredNow = t; keepDlna(t, d) }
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
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) { done() }
                override fun onServiceResolved(i: NsdServiceInfo) {
                    val host = i.host?.hostAddress
                    if (host != null) {
                        val name = i.attributes["fn"]?.let { String(it) }?.takeIf { it.isNotBlank() } ?: i.serviceName.substringBeforeLast('-').replace('-', ' ')
                        val id = i.serviceName
                        val t = CastTarget(id, name, CastKind.Chromecast)
                        synchronized(where) { where[id] = host to i.port }
                        main.post {
                            found.removeAll { it.id == id || (it.name == name && it.kind == CastKind.Chromecast && it != preferredNow) }
                            found.add(t)
                            if (preferredNow?.kind == CastKind.Chromecast && (preferredNow?.id == id || preferredNow?.name == name)) { preferredNow = t; keepCast(t, host, i.port) }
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
        return ChromecastPlayer(target, host, port, relay)
    }
}
