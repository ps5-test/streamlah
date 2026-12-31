package com.moviesstreaming

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One DLNA/UPnP MediaRenderer found on this Wi-Fi: where its AVTransport and RenderingControl services are. */
internal data class DlnaDevice(
    val id: String, val name: String, val base: String,
    val avControl: String, val avType: String,
    val rcControl: String?, val rcType: String?,
)

/** Finds DLNA/UPnP MediaRenderers (most smart TVs, LG webOS included) with an SSDP M-SEARCH and reads their service list. */
internal object DlnaFinder {
    private const val GROUP = "239.255.255.250"
    private const val PORT = 1900
    private const val ST = "urn:schemas-upnp-org:device:MediaRenderer:1"
    private val serviceRe = Regex("<service>(.*?)</service>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private fun tag(xml: String, name: String): String? =
        Regex("<(?:[A-Za-z0-9]+:)?${Regex.escape(name)}(?:\\s[^>]*)?>(.*?)</(?:[A-Za-z0-9]+:)?${Regex.escape(name)}>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(xml)?.groupValues?.getOrNull(1)?.let { unescape(it.trim()) }?.takeIf { it.isNotEmpty() }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")

    /** SSDP addresses answered within [waitMs]; the LOCATION addresses of renderers. */
    private fun search(waitMs: Int = 2600): List<String> {
        val out = LinkedHashSet<String>()
        val socket = DatagramSocket(InetSocketAddress(0)).apply { soTimeout = 700; broadcast = true }
        try {
            val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: $GROUP:$PORT\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $ST\r\n\r\n").toByteArray()
            val group = InetAddress.getByName(GROUP)
            repeat(2) { runCatching { socket.send(DatagramPacket(msg, msg.size, group, PORT)) } }
            val deadline = System.currentTimeMillis() + waitMs
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                val p = DatagramPacket(buf, buf.size)
                val got = runCatching { socket.receive(p); true }.getOrDefault(false)
                if (!got) continue
                val text = String(p.data, p.offset, p.length, Charsets.ISO_8859_1)
                val headers = text.lineSequence().drop(1).mapNotNull { l -> l.substringBefore(':').trim().lowercase().takeIf { it.isNotEmpty() } to l.substringAfter(':').trim() }.toMap()
                val location = headers["location"]
                val st = headers["st"].orEmpty()
                val usn = headers["usn"].orEmpty()
                if (!location.isNullOrBlank() && (st.contains("MediaRenderer", true) || usn.contains("MediaRenderer", true) || st.contains("dial", true) || st == "ssdp:all")) out.add(location)
            }
        } catch (_: Throwable) {} finally { runCatching { socket.close() } }
        return out.toList()
    }

    /** Reads a renderer's description and its service list; null where it isn't a renderer with AVTransport. */
    private fun describe(location: String): DlnaDevice? = runCatching {
        val conn = (URL(location).openConnection() as HttpURLConnection).apply { connectTimeout = 2500; readTimeout = 3500; instanceFollowRedirects = true; setRequestProperty("Connection", "close") }
        val xml = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        conn.disconnect()
        var av: String? = null; var avType = "urn:schemas-upnp-org:service:AVTransport:1"
        var rc: String? = null; var rcType: String? = null
        for (m in serviceRe.findAll(xml)) {
            val b = m.groupValues[1]
            val type = tag(b, "serviceType") ?: continue
            val control = tag(b, "controlURL") ?: continue
            if (type.contains("AVTransport", true) && av == null) { av = control; avType = type }
            if (type.contains("RenderingControl", true) && rc == null) { rc = control; rcType = type }
        }
        if (av == null) return null
        val baseUrl = URL(location)
        val origin = "${baseUrl.protocol}://${baseUrl.authority}"
        fun resolve(c: String): String = runCatching { URL(baseUrl, c).toString() }.getOrElse { if (c.startsWith("http")) c else origin + (if (c.startsWith("/")) c else "/$c") }
        val udn = tag(xml, "UDN") ?: location
        val name = tag(xml, "friendlyName") ?: tag(xml, "modelName") ?: "DLNA TV"
        DlnaDevice(udn, name, origin, resolve(av), avType, rc?.let { resolve(it) }, rcType)
    }.getOrNull()

    /** Searches for [waitMs] and returns every renderer found, already described. */
    fun find(waitMs: Int = 2600): List<DlnaDevice> {
        val out = LinkedHashMap<String, DlnaDevice>()
        for (loc in search(waitMs)) {
            val d = describe(loc) ?: continue
            val prev = out[d.id]
            if (prev == null) out[d.id] = d else if (prev.rcControl == null && d.rcControl != null) out[d.id] = d
        }
        return out.values.toList()
    }
}

/** A video on a DLNA/UPnP renderer, driven with its AVTransport and RenderingControl SOAP calls. */
internal class DlnaPlayer(override val target: CastTarget, private val device: DlnaDevice, private val relay: CastRelay) : CastPlayer {
    private val work = Executors.newSingleThreadScheduledExecutor { Thread(it, "dlna-player").apply { isDaemon = true } }
    override var about: CastAbout? = null
    override var lost by mutableStateOf(false); private set
    override var dismissed by mutableStateOf(false); private set
    override var failure by mutableStateOf<Failure?>(null); private set
    private var state by mutableStateOf("IDLE")
    private var atMs by mutableLongStateOf(0L)
    private var atTime = 0L
    private var rate by mutableFloatStateOf(1f)
    override var durationMs by mutableLongStateOf(0L); private set
    override var showing by mutableStateOf(false); private set
    override var ended by mutableStateOf(false); private set
    private var loading by mutableStateOf(false)
    private var tvLevel by mutableFloatStateOf(0.5f)
    private var tvMuted by mutableStateOf(false)
    override val volume get() = tvLevel
    override val muted get() = tvMuted
    private var closed = false
    private var started = false
    private var beats = false
    private var fails = 0
    private var ticks = 0

    override val positionMs: Long
        get() = if (state == "PLAYING") (atMs + ((System.currentTimeMillis() - atTime) * rate).toLong()).coerceAtMost(durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE) else atMs
    override val bufferedMs get() = positionMs
    override val playing get() = state == "PLAYING"
    override val going get() = state == "PLAYING" || state == "TRANSITIONING" || loading
    override val buffering get() = state == "TRANSITIONING" || loading
    override val height get() = 0
    override val subtitleTracks get() = emptyList<Track>()
    override val deadSubtitles get() = emptySet<String>()
    override val audioTracks get() = emptyList<Track>()
    override val heights get() = emptyList<Int>()
    override val chosenHeight get() = 0
    override val speed get() = rate

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    private fun soap(url: String, type: String, action: String, args: Map<String, String>): String? {
        val body = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:").append(action).append(" xmlns:u=\"").append(esc(type)).append("\">")
            for ((k, v) in args) append('<').append(k).append('>').append(esc(v)).append("</").append(k).append('>')
            append("</u:").append(action).append("></s:Body></s:Envelope>")
        }
        val conn = runCatching { (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 3500; readTimeout = 6000; doOutput = true; useCaches = false
            requestMethod = "POST"
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPACTION", "\"${esc(type)}#$action\"")
            setRequestProperty("Connection", "close")
        } }.getOrNull() ?: return null
        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code in 200..299) text else null
        } catch (_: Throwable) { null } finally { runCatching { conn.disconnect() } }
    }

    private fun tag(xml: String, name: String): String? =
        Regex("<(?:[A-Za-z0-9]+:)?${Regex.escape(name)}(?:\\s[^>]*)?>(.*?)</(?:[A-Za-z0-9]+:)?${Regex.escape(name)}>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(xml)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

    private fun av(action: String, vararg args: Pair<String, String>): String? =
        runCatching { soap(device.avControl, device.avType, action, mapOf("InstanceID" to "0") + args.toList()) }.getOrNull()

    private fun rc(action: String, vararg args: Pair<String, String>): String? =
        device.rcControl?.let { u -> runCatching { soap(u, device.rcType ?: "urn:schemas-upnp-org:service:RenderingControl:1", action, mapOf("InstanceID" to "0", "Channel" to "Master") + args.toList()) }.getOrNull() }

    private fun time(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0); val h = s / 3600
        return "%02d:%02d:%02d".format(h, s / 60 % 60, s % 60)
    }

    private fun parseTime(v: String?): Long {
        val t = v?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("-") } ?: return 0
        val bits = t.split(':')
        val secs = bits.lastOrNull()?.toDoubleOrNull() ?: return 0
        val mins = bits.getOrNull(bits.size - 2)?.toLongOrNull() ?: 0
        val hours = if (bits.size >= 3) bits[bits.size - 3].toLongOrNull() ?: 0 else 0
        return ((hours * 3600 + mins * 60) + secs).toLong() * 1000
    }

    private fun mimeOf(stream: Stream, address: String): String {
        val name = address.substringBefore('?').substringAfterLast('.').lowercase().ifEmpty { stream.url.substringBefore('?').substringAfterLast('.').lowercase() }
        return when {
            stream.type.equals("M3U8", true) || name == "m3u8" -> "application/x-mpegURL"
            name == "mkv" -> "video/x-matroska"
            name == "webm" -> "video/webm"
            name == "ts" -> "video/mp2t"
            else -> "video/mp4"
        }
    }

    private fun didl(title: String, address: String, mime: String): String =
        "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>${esc(title)}</dc:title><upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$mime:*\">${esc(address)}</res></item></DIDL-Lite>"

    private fun poll() {
        if (closed || !started) return
        val info = av("GetPositionInfo")
        val transport = av("GetTransportInfo")
        if (info == null || transport == null) {
            if (++fails >= 5 && !closed) lost = true
            return
        }
        fails = 0
        val now = System.currentTimeMillis()
        val prev = state
        val next = tag(transport, "CurrentTransportState")?.uppercase() ?: prev
        parseTime(tag(info, "TrackDuration") ?: tag(info, "CurrentMediaDuration")).takeIf { it > 0 }?.let { durationMs = it }
        parseTime(tag(info, "RelTime") ?: tag(info, "AbsTime")).let { if (it > 0 || next == "STOPPED") { atMs = it; atTime = now } }
        when (next) {
            "PLAYING" -> { state = "PLAYING"; showing = true; loading = false; ended = false; atTime = now }
            "PAUSED_PLAYBACK", "PAUSED" -> { state = "PAUSED_PLAYBACK"; showing = true; loading = false }
            "TRANSITIONING" -> { state = "TRANSITIONING"; loading = true }
            "STOPPED" -> {
                state = "STOPPED"; loading = false
                if (prev == "PLAYING" || prev == "PAUSED_PLAYBACK" || prev == "TRANSITIONING") {
                    if (durationMs > 0 && atMs >= durationMs - 5000) ended = true
                    else if (!ended) dismissed = true
                }
            }
            "NO_MEDIA_PRESENT" -> { state = "IDLE" }
            else -> state = next
        }
        if (++ticks % 5 == 0) {
            rc("GetVolume")?.let { tag(it, "CurrentVolume")?.toFloatOrNull()?.let { v -> tvLevel = (v / 100f).coerceIn(0f, 1f) } }
            rc("GetMute")?.let { tag(it, "CurrentMute")?.let { v -> if (v == "1" || v.equals("true", true)) tvMuted = true else if (v == "0" || v.equals("false", true)) tvMuted = false } }
        }
    }

    override fun open(stream: Stream, subtitles: List<Subtitle>, startMs: Long, software: Boolean, maxHeight: Int, others: List<Stream>) {
        failure = null; ended = false; dismissed = false; showing = false; loading = true; lost = false; started = false; fails = 0
        atMs = startMs; atTime = System.currentTimeMillis(); state = "IDLE"
        work.execute {
            if (closed) return@execute
            if (stream.drm) { failure = Failure.Other; loading = false; return@execute }
            // A DLNA TV picks subtitles from the file it is given: a Matroska stream gets the found subtitles embedded so the TV's own menu lists them.
            // Streams whose address has no file name are probed as Matroska, as many add-ons give bare CDN links.
            val matroska = looksLikeMkv(stream) || (mightBeMkv(stream) && runCatching { relay.remuxStart(stream.url, stream.headers, 0) }.getOrNull() != null)
            val address = if (matroska && subtitles.isNotEmpty()) relay.mkvWithSubs(stream.url, stream.headers, subtitles) else relay.video(stream.url, stream.headers)
            if (address == null) { lost = true; loading = false; return@execute }
            val title = about?.title ?: stream.name.ifBlank { "Video" }
            val didl = didl(title, address, mimeOf(stream, address))
            val set = av("SetAVTransportURI", "CurrentURI" to address, "CurrentURIMetaData" to didl)
            if (set == null) { failure = Failure.Other; loading = false; return@execute }
            if (startMs > 2000) av("Seek", "Unit" to "REL_TIME", "Target" to time(startMs))
            val played = av("Play", "Speed" to "1")
            if (played == null) { failure = Failure.Other; loading = false; return@execute }
            started = true; showing = true; loading = false; state = "PLAYING"; atMs = startMs; atTime = System.currentTimeMillis(); ended = false
            rc("GetVolume")?.let { tag(it, "CurrentVolume")?.toFloatOrNull()?.let { v -> tvLevel = (v / 100f).coerceIn(0f, 1f) } }
            rc("GetMute")?.let { tag(it, "CurrentMute")?.let { v -> tvMuted = v == "1" || v.equals("true", true) } }
            if (!beats) { beats = true; work.scheduleWithFixedDelay({ runCatching { poll() } }, 2, 2, TimeUnit.SECONDS) }
        }
    }

    override fun selectSubtitle(id: String?) {}
    override fun selectAudio(id: String) {}
    override fun selectHeight(height: Int) {}
    override fun changeSpeed(to: Float) { rate = to }
    override fun delaySubtitles(ms: Long) {}
    override fun look(prefs: Prefs) {}
    override fun toggle() { if (playing || state == "TRANSITIONING") pause() else play() }
    override fun play() {
        if (!started) return
        ended = false; state = "PLAYING"; atTime = System.currentTimeMillis()
        work.execute { runCatching { av("Play", "Speed" to "1") } }
    }
    override fun pause() {
        if (!started) return
        atMs = positionMs; atTime = System.currentTimeMillis(); state = "PAUSED_PLAYBACK"
        work.execute { runCatching { av("Pause") } }
    }
    override fun seekTo(ms: Long) {
        if (!started) return
        atMs = ms.coerceAtLeast(0); atTime = System.currentTimeMillis(); ended = false
        work.execute { runCatching { av("Seek", "Unit" to "REL_TIME", "Target" to time(ms)) } }
    }
    override fun mute(on: Boolean) = setMuted(on)
    override fun setMuted(on: Boolean) {
        tvMuted = on
        work.execute { runCatching { rc("SetMute", "DesiredMute" to if (on) "1" else "0") } }
    }
    override fun setVolume(level: Float) {
        val v = level.coerceIn(0f, 1f); tvLevel = v; if (tvMuted && v > 0f) tvMuted = false
        work.execute {
            runCatching { rc("SetVolume", "DesiredVolume" to kotlin.math.round(v * 100f).toInt().toString()) }
            if (v > 0f) runCatching { rc("SetMute", "DesiredMute" to "0") }
        }
    }
    override fun release() {
        if (closed) return
        closed = true
        work.execute {
            runCatching { av("Stop") }
            work.shutdown()
        }
    }
}
