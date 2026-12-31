package com.moviesstreaming

import com.moviesstreaming.cast.MkvAudioOption

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Chromecast's own way of being spoken to (CASTV2): one TLS connection on its port 8009, messages of a few fields (protobuf), each
 * carrying JSON. Its standard player (the Default Media Receiver, CC1AD845) is started on the TV and given the video's address.
 * Google's Cast library isn't used: it isn't free software.
 */
internal object CastV2 {
    const val receiver = "receiver-0"
    const val app = "CC1AD845"
    const val connection = "urn:x-cast:com.google.cast.tp.connection"
    const val heartbeat = "urn:x-cast:com.google.cast.tp.heartbeat"
    const val receiverNs = "urn:x-cast:com.google.cast.receiver"
    const val media = "urn:x-cast:com.google.cast.media"

    class Message(val source: String, val destination: String, val namespace: String, val payload: String)

    private fun varint(out: ByteArrayOutputStream, v: Long) { var x = v; while (true) { if (x and 0x7FL.inv() == 0L) { out.write(x.toInt()); return }; out.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 } }
    private fun text(out: ByteArrayOutputStream, field: Int, s: String) { val b = s.toByteArray(); varint(out, (field shl 3 or 2).toLong()); varint(out, b.size.toLong()); out.write(b) }

    fun encode(m: Message): ByteArray = ByteArrayOutputStream().also { o ->
        varint(o, (1 shl 3).toLong()); varint(o, 0)  // protocol_version CASTV2_1_0
        text(o, 2, m.source); text(o, 3, m.destination); text(o, 4, m.namespace)
        varint(o, (5 shl 3).toLong()); varint(o, 0)  // payload_type STRING
        text(o, 6, m.payload)
    }.toByteArray()

    fun decode(b: ByteArray): Message {
        var at = 0
        fun varint(): Long { var r = 0L; var shift = 0; while (true) { val c = b[at++].toInt() and 0xFF; r = r or ((c and 0x7F).toLong() shl shift); if (c and 0x80 == 0) return r; shift += 7 } }
        val got = HashMap<Int, String>()
        while (at < b.size) {
            val key = varint(); val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> varint()
                2 -> { val n = varint().toInt(); got[field] = String(b, at, n); at += n }
                5 -> at += 4
                1 -> at += 8
                else -> break
            }
        }
        return Message(got[2].orEmpty(), got[3].orEmpty(), got[4].orEmpty(), got[6].orEmpty())
    }

    /** The video's kind, as the TV's player is told it. */
    fun contentType(stream: Stream, address: String): String {
        val addrExt = address.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val name = if (addrExt in setOf("mp4", "mkv", "webm", "m3u8", "mpd", "m4v", "mov")) addrExt else stream.url.substringBefore('?').substringAfterLast('.').lowercase()
        return when {
            stream.type.equals("M3U8", true) || name == "m3u8" || address.substringBefore('?').endsWith(".m3u8") -> "application/x-mpegURL"
            stream.type.equals("DASH", true) || name == "mpd" -> "application/dash+xml"
            name == "mkv" -> "video/x-matroska"
            name == "webm" -> "video/webm"
            else -> "video/mp4"
        }
    }

    /** The LOAD that sets the video going on the TV. */
    fun load(id: Int, address: String, type: String, about: CastAbout?, startMs: Long, subtitles: List<Pair<Subtitle, String>>, on: Int?): JsonObject = buildJsonObject {
        put("type", "LOAD"); put("requestId", id); put("autoplay", true); put("currentTime", startMs / 1000.0)
        putJsonObject("media") {
            put("contentId", address); put("contentUrl", address); put("contentType", type); put("streamType", "BUFFERED")
            putJsonObject("metadata") {
                put("metadataType", 0)
                about?.let { a ->
                    put("title", a.title); a.subtitle?.let { put("subtitle", it) }
                    a.image?.let { i -> putJsonArray("images") { add(buildJsonObject { put("url", i) }) } }
                }
            }
            if (subtitles.isNotEmpty()) {
                putJsonArray("tracks") {
                    subtitles.forEachIndexed { i, (s, url) -> add(buildJsonObject {
                        put("trackId", i + 1); put("type", "TEXT"); put("subtype", "SUBTITLES"); put("trackContentId", url); put("trackContentType", "text/vtt")
                        put("name", s.lang); put("language", s.lang)
                    }) }
                }
                putJsonObject("textTrackStyle") { put("backgroundColor", "#00000000"); put("edgeType", "OUTLINE"); put("edgeColor", "#000000FF"); put("fontScale", 1.0) }
            }
        }
        if (on != null) putJsonArray("activeTrackIds") { add(kotlinx.serialization.json.JsonPrimitive(on)) }
    }
}

/** Whether [stream] is a Matroska (.mkv) file by its address, name or type: Chromecast's own player can't open that container. */
internal fun looksLikeMkv(stream: Stream): Boolean {
    val url = stream.url.lowercase()
    val ext = stream.file?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.length in 2..4 }
        ?: url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "")
    if (ext == "mkv") return true
    if (stream.type.equals("MKV", true) || stream.type.contains("matroska", true)) return true
    return Regex("(?i)(\\bmkv\\b|matroska)").containsMatchIn(stream.name)
}

/** Names that are certainly not Matroska, so a stream with one is passed through without probing its head. */
private val NOT_MKV = setOf("mp4", "m4v", "mov", "webm", "ts", "m3u8", "mpd", "mp3", "aac", "m4a")

/**
 * Whether [stream] should be probed as Matroska: its name says so, or its address has no known other extension (many
 * add-ons give a CDN link with no file name, and the file itself is only known once its head is read).
 */
internal fun mightBeMkv(stream: Stream): Boolean {
    if (looksLikeMkv(stream)) return true
    val ext = stream.file?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.length in 2..4 }
        ?: stream.url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it.length in 2..4 }
    return ext == null || ext !in NOT_MKV
}

private fun log(msg: String) { println("MoviesStreamingCast: $msg") }

/** A video on a Chromecast or Google TV at [host]:[port], driven from here. */
class ChromecastPlayer(override val target: CastTarget, private val host: String, private val port: Int, private val relay: CastRelay) : CastPlayer {
    private val json = Json { ignoreUnknownKeys = true }
    private val work = (Executors.newSingleThreadScheduledExecutor { Thread(it, "chromecast").apply { isDaemon = true } } as java.util.concurrent.ScheduledThreadPoolExecutor).apply {
        executeExistingDelayedTasksAfterShutdownPolicy = false
        continueExistingPeriodicTasksAfterShutdownPolicy = false
    }
    private var socket: SSLSocket? = null
    private var out: DataOutputStream? = null
    private var transport: String? = null
    private var session: String? = null
    private var mediaSession: Int? = null
    private var next = 1
    private var closed = false
    private var released = false
    private var waitingApp: ((String) -> Unit)? = null
    private var subtitleIds: List<Pair<String, Subtitle>> = emptyList()

    override var lost by mutableStateOf(false); private set
    override var failure by mutableStateOf<Failure?>(null); private set
    private var state by mutableStateOf("IDLE")
    private var atMs by mutableLongStateOf(0L)
    private var atTime = 0L
    private var rate by mutableFloatStateOf(1f)
    override var durationMs by mutableLongStateOf(0L); private set
    override var showing by mutableStateOf(false); private set
    override var ended by mutableStateOf(false); private set
    private var loading by mutableStateOf(false)
    private var activeTrack by mutableStateOf<Int?>(null)
    private var tvLevel by mutableFloatStateOf(0.5f)
    private var tvMuted by mutableStateOf(false)
    private var beats = false
    private var misses = 0
    private var recovering = false
    private var lastStream: Stream? = null
    private var lastSubtitles: List<Subtitle> = emptyList()
    private var lastPairs: List<Pair<Subtitle, String>> = emptyList()
    private var lastStart = 0L
    /** The sound tracks inside the Matroska file the TV is playing, and the one chosen. */
    private var mkvAudio by mutableStateOf<List<MkvAudioOption>>(emptyList())
    private var chosenAudio by mutableIntStateOf(0)
    private var audioProbedFor: String? = null
    /** Soundtrack picked on the phone's test player before casting: language, label and index. */
    private var wantedAudioLang: String? = null
    private var wantedAudioLabel: String? = null
    private var wantedAudioIndex = -1
    override fun preferAudio(lang: String?, label: String?, index: Int) {
        wantedAudioLang = lang; wantedAudioLabel = label; wantedAudioIndex = index
    }
    /** True while playing a Matroska file rewrapped as fragmented MP4 by the relay; the receiver's clock starts at [offsetMs]. */
    @Volatile private var remuxed = false
    @Volatile private var offsetMs = 0L
    override var about: CastAbout? = null
    override val volume get() = tvLevel
    override val muted get() = tvMuted

    override val positionMs: Long get() = if (state == "PLAYING") (atMs + ((System.currentTimeMillis() - atTime) * rate).toLong()).coerceAtMost(durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE) else atMs
    override val bufferedMs get() = positionMs
    override val playing get() = state == "PLAYING"
    override val going get() = state == "PLAYING" || state == "BUFFERING" || loading
    override val buffering get() = state == "BUFFERING" || loading
    override val height get() = 0
    override val subtitleTracks get() = named(subtitleIds.map { it.second.lang }, tr("Other")).let { names -> subtitleIds.mapIndexed { i, (_, s) -> Track((i + 1).toString(), names[i], s.lang, activeTrack == i + 1) } }
    override val deadSubtitles get() = emptySet<String>()
    override val audioTracks get() = mkvAudio.map { a ->
        val lang = a.language?.let { languageNamed(it) ?: it }
        val title = listOfNotNull(a.label.takeIf { it.isNotBlank() }, if (a.compatible) null else tr("Not playable on TV")).joinToString(" · ")
        Track(a.number.toString(), title, lang, a.number == chosenAudio)
    }
    override val heights get() = emptyList<Int>()
    override val chosenHeight get() = 0
    override val speed get() = rate

    private fun send(destination: String, namespace: String, payload: JsonObject) {
        val o = out ?: return
        val b = CastV2.encode(CastV2.Message("sender-0", destination, namespace, payload.toString()))
        synchronized(o) { o.writeInt(b.size); o.write(b); o.flush() }
    }
    private fun ask(type: String, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): Int = next++.also { id ->
        val t = transport ?: return@also
        send(t, CastV2.media, buildJsonObject { put("type", type); put("requestId", id); mediaSession?.let { put("mediaSessionId", it) }; extra() })
    }

    /** Connects, starts the TV's player, and gives back its transport; null where it couldn't. */
    private fun ready(): String? {
        if (closed) return null
        transport?.let { return it }
        if (socket == null) {
            log("connecting to $host:$port")
            val trust = object : X509TrustManager {
                // A Chromecast's certificate is its own, signed by no one a device knows; it is on this network, asked by its address.
                override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
                override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            val tv = InetSocketAddress(host, port)
            val s = (ctx.socketFactory.createSocket() as SSLSocket).apply { connect(tv, 8000); soTimeout = 0; startHandshake() }
            socket = s; out = DataOutputStream(s.outputStream)
            log("connected to $host:$port")
            Thread({ listen(DataInputStream(s.inputStream)) }, "chromecast-in").apply { isDaemon = true; start() }
            send(CastV2.receiver, CastV2.connection, buildJsonObject { put("type", "CONNECT") })
            if (!beats) {
                beats = true
                work.scheduleWithFixedDelay({ runCatching { send(CastV2.receiver, CastV2.heartbeat, buildJsonObject { put("type", "PING") }) } }, 5, 5, TimeUnit.SECONDS)
                work.scheduleWithFixedDelay({ runCatching { if (!recovering && mediaSession != null && state != "IDLE") ask("GET_STATUS") } }, 3, 3, TimeUnit.SECONDS)
            }
        }
        if (closed) return null
        val got = java.util.concurrent.CompletableFuture<String>()
        waitingApp = { got.complete(it) }
        log("LAUNCH ${CastV2.app} on $host:$port")
        send(CastV2.receiver, CastV2.receiverNs, buildJsonObject { put("type", "LAUNCH"); put("appId", CastV2.app); put("requestId", next++) })
        val t = runCatching { got.get(20, TimeUnit.SECONDS) }.getOrNull() ?: run { log("LAUNCH timed out"); return null }
        if (closed) return null
        transport = t
        send(t, CastV2.connection, buildJsonObject { put("type", "CONNECT") })
        return t
    }

    private fun listen(input: DataInputStream) {
        try {
            while (!closed) {
                val n = input.readInt(); if (n <= 0 || n > 1 shl 20) break
                val b = ByteArray(n); input.readFully(b)
                val m = CastV2.decode(b)
                val o = runCatching { json.parseToJsonElement(m.payload).jsonObject }.getOrNull() ?: continue
                heard(m, o)
            }
        } catch (t: Throwable) { log("listen error: $t") }
        if (!closed) { log("connection closed; stopping without reopening"); lost = true }
    }

    /** The TV's connection dropped while a video was on it: reconnect once and carry the same video on from where it was, unless the person stopped casting. */
    private fun recover() {
        if (closed || recovering) return
        val st = lastStream ?: run { lost = true; return }
        if (st.url.isBlank()) { lost = true; return }
        recovering = true
        val at = positionMs
        val audio = chosenAudio.takeIf { it > 0 }
        work.execute {
            for (attempt in 1..1) {
                if (closed) { recovering = false; return@execute }
                try { Thread.sleep(if (attempt == 1) 800L else 2000L) } catch (_: InterruptedException) { break }
                runCatching { socket?.close() }; socket = null; out = null; transport = null; waitingApp = null; session = null; misses = 0
                val t = runCatching { ready() }.getOrNull()
                if (t != null && !closed) {
                    val started = if (at > 0) at else lastStart
                    val remuxStart = if (mightBeMkv(st)) runCatching { relay.remuxStart(st.url, st.headers, started, audio) }.getOrNull() else null
                    val remux = remuxStart != null
                    val off = remuxStart ?: 0L
                    val arrived = runCatching { relay.video(st.url, st.headers, startMs = off, remuxMkv = remux, audioTrack = audio) }.getOrNull()
                    if (arrived == null) continue
                    remuxed = remux; offsetMs = off
                    atMs = if (remux) off else started; atTime = System.currentTimeMillis(); state = "BUFFERING"; loading = true
                    val subList = lastSubtitles
                    val subs = subList.mapNotNull { s -> relay.subtitle(s.url, s.headers)?.let { s to it } }
                    lastPairs = subs
                    subtitleIds = subs.map { it.second to it.first }
                    val want = about?.language?.takeIf { it.isNotBlank() }
                    val pick = subs.indexOfFirst { s -> want != null && (s.first.lang.equals(want, true) || (languageNamed(s.first.lang).let { it != null && it == languageNamed(want) })) }.takeIf { it >= 0 }?.plus(1)
                    activeTrack = pick
                    log("relaunching stream after reconnect (audio=$audio remux=$remux)")
                    runCatching { send(t, CastV2.media, CastV2.load(next++, arrived, if (remux) "video/mp4" else CastV2.contentType(st, arrived), about, if (remux) 0L else started, subs, pick)) }
                    recovering = false
                    return@execute
                }
            }
            recovering = false
            if (!closed) lost = true
        }
    }

    private fun JsonElement?.str() = runCatching { this?.jsonPrimitive?.contentOrNull }.getOrNull()

    private fun heard(m: CastV2.Message, o: JsonObject) {
        when (o["type"].str()) {
            "PING" -> send(m.source, CastV2.heartbeat, buildJsonObject { put("type", "PONG") })
            "CLOSE" -> if (m.source == CastV2.receiver || m.source == transport) {
                log("receiver CLOSE from ${m.source}")
                if (!closed) { closed = true; lost = true }
            }
            "RECEIVER_STATUS" -> {
                runCatching { o["status"]!!.jsonObject["volume"]?.jsonObject }.getOrNull()?.let { v ->
                    v["level"]?.jsonPrimitive?.doubleOrNull?.let { tvLevel = it.toFloat().coerceIn(0f, 1f) }
                    (v["muted"] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull?.let { tvMuted = it }
                }
                val apps = runCatching { o["status"]!!.jsonObject["applications"]?.jsonArray }.getOrNull()
                val ours = apps?.firstOrNull { it.jsonObject["appId"].str() == CastV2.app }?.jsonObject
                if (ours != null) { misses = 0; session = ours["sessionId"].str(); ours["transportId"].str()?.let { t -> waitingApp?.invoke(t); waitingApp = null } }
                else if (transport != null && apps != null && !recovering) {
                    // Another app took the TV, or ours was closed on the TV: stop, never relaunch Chromecast by ourselves.
                    if (++misses >= 3) { misses = 0; log("receiver app gone; stopping"); closed = true; lost = true }
                }
            }
            "MEDIA_STATUS" -> runCatching { o["status"]?.jsonArray?.firstOrNull()?.jsonObject }.getOrNull()?.let { status(it) }
            "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" -> { loading = false; if (o["type"].str() == "LOAD_FAILED") failure = Failure.Other }
        }
    }

    private fun status(s: JsonObject) {
        s["mediaSessionId"]?.jsonPrimitive?.intOrNull?.let { mediaSession = it }
        val now = s["playerState"].str() ?: state
        val off = offsetMs
        s["currentTime"]?.jsonPrimitive?.doubleOrNull?.let { atMs = (it * 1000).toLong() + off; atTime = System.currentTimeMillis() }
        s["playbackRate"]?.jsonPrimitive?.doubleOrNull?.let { rate = it.toFloat() }
        runCatching { s["media"]?.jsonObject?.get("duration")?.jsonPrimitive?.doubleOrNull }.getOrNull()?.let { durationMs = (it * 1000).toLong() + off }
        activeTrack = runCatching { (s["activeTrackIds"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.intOrNull }.getOrNull() ?: activeTrack.takeIf { s["activeTrackIds"] == null }
        if (now == "IDLE") when (s["idleReason"].str()) {
            "FINISHED" -> ended = true
            "ERROR" -> failure = Failure.Other
        }
        if (now != "IDLE") { loading = false; showing = true }
        state = now
    }

    override fun open(stream: Stream, subtitles: List<Subtitle>, startMs: Long, software: Boolean, maxHeight: Int, others: List<Stream>) {
        closed = false; recovering = false
        failure = null; ended = false; showing = false; loading = true; mediaSession = null; atMs = startMs; atTime = System.currentTimeMillis(); state = "IDLE"; lost = false
        lastStream = stream; lastSubtitles = subtitles; lastStart = startMs; misses = 0
        val nextAudio = if (audioProbedFor == stream.url) chosenAudio else 0
        log("open ${stream.name.take(80)} url=${stream.url.take(120)} start=$startMs")
        work.execute {
            try {
                if (closed) return@execute
                val t = ready() ?: run { log("ready failed"); if (!closed) lost = true; return@execute }
                if (closed) return@execute
                if (stream.drm) { failure = Failure.Other; loading = false; return@execute }
                val remuxStart = if (mightBeMkv(stream)) runCatching { relay.remuxStart(stream.url, stream.headers, startMs, nextAudio.takeIf { it > 0 }) }.getOrNull() else null
                val remux = remuxStart != null
                val off = remuxStart ?: 0L
                if (remux && audioProbedFor != stream.url) {
                    val options = runCatching { relay.audioTracks(stream.url, stream.headers) }.getOrDefault(emptyList())
                    mkvAudio = options
                    audioProbedFor = stream.url
                    val wantLang = wantedAudioLang?.let { languageNamed(it) ?: it }?.lowercase()?.takeIf { it.isNotBlank() }
                    val wantLabel = wantedAudioLabel?.lowercase()?.takeIf { it.isNotBlank() }
                    fun picked(a: MkvAudioOption): Boolean {
                        if (!a.compatible) return false
                        val al = a.language?.let { languageNamed(it) ?: it }?.lowercase()
                        if (wantLang != null && al != null && al == wantLang) return true
                        return wantLabel != null && a.label.lowercase().contains(wantLabel)
                    }
                    // A chosen track is found by its number, then by its language, then by its name where the TV's file lists them differently.
                    val default = options.firstOrNull { it.number == nextAudio && nextAudio > 0 }?.takeIf { it.compatible }
                        ?: options.firstOrNull(::picked)
                        ?: options.firstOrNull { it.number == wantedAudioIndex + 1 && it.compatible }
                        ?: options.firstOrNull { wantedAudioIndex >= 0 && it.number == wantedAudioIndex && it.compatible }
                        ?: options.firstOrNull { it.isDefault && it.compatible } ?: options.firstOrNull { it.compatible }
                    chosenAudio = default?.number ?: 0
                }
                val address = relay.video(stream.url, stream.headers, startMs = off, remuxMkv = remux, audioTrack = chosenAudio.takeIf { it > 0 }) ?: run { lost = true; return@execute }
                remuxed = remux; offsetMs = off
                if (remux) { atMs = off; atTime = System.currentTimeMillis() }
                val subs = subtitles.mapNotNull { s -> relay.subtitle(s.url, s.headers)?.let { s to it } }
                lastPairs = subs
                subtitleIds = subs.map { it.second to it.first }
                val want = about?.language?.takeIf { it.isNotBlank() }
                val pick = subs.indexOfFirst { s ->
                    want != null && (s.first.lang.equals(want, true) || (languageNamed(s.first.lang).let { it != null && it == languageNamed(want) }))
                }.takeIf { it >= 0 }?.plus(1)
                activeTrack = pick
                if (closed) return@execute
                log("LOAD $address remux=$remux audio=${chosenAudio} subs=${subs.size}")
                send(t, CastV2.media, CastV2.load(next++, address, if (remux) "video/mp4" else CastV2.contentType(stream, address), about, if (remux) 0L else startMs, subs, pick))
            } catch (t: Throwable) { log("open failed: $t"); if (!closed) lost = true }
        }
    }

    override fun selectSubtitle(id: String?) {
        val n = id?.toIntOrNull(); activeTrack = n
        work.execute { runCatching { ask("EDIT_TRACKS_INFO") { putJsonArray("activeTrackIds") { if (n != null) add(kotlinx.serialization.json.JsonPrimitive(n)) } } } }
    }
    override fun selectAudio(id: String) {
        val n = id.toIntOrNull() ?: return
        val i = mkvAudio.indexOfFirst { it.number == n }
        if (i < 0) return
        val a = mkvAudio[i]
        preferAudio(a.language, a.label, i)
        if (n == chosenAudio) return
        chosenAudio = n
        if (!remuxed) return
        // A rewrapped file has one soundtrack: reload the same stream from here with the one chosen.
        work.execute { if (!closed) reloadAt(positionMs) }
    }
    override fun selectHeight(height: Int) {}
    override fun changeSpeed(to: Float) { rate = to; work.execute { runCatching { ask("SET_PLAYBACK_RATE") { put("playbackRate", to.toDouble()) } } } }
    override fun delaySubtitles(ms: Long) {}
    override fun look(prefs: Prefs) {}
    override fun toggle() { if (playing || state == "BUFFERING") pause() else play() }
    override fun play() { atTime = System.currentTimeMillis(); state = "PLAYING"; work.execute { runCatching { ask("PLAY") } } }
    override fun pause() { atMs = positionMs; atTime = System.currentTimeMillis(); state = "PAUSED"; work.execute { runCatching { ask("PAUSE") } } }
    override fun seekTo(ms: Long) {
        atMs = ms; atTime = System.currentTimeMillis(); ended = false
        if (remuxed) { work.execute { reloadAt(ms) }; return }
        work.execute { runCatching { ask("SEEK") { put("currentTime", ms / 1000.0); put("resumeState", if (state == "PAUSED") "PLAYBACK_PAUSE" else "PLAYBACK_START") } } }
    }

    /** A seek in a rewrapped Matroska file: a new LOAD from the cue at or before [ms] (the stream has no index to seek in). */
    private fun reloadAt(ms: Long) {
        if (closed) return
        val st = lastStream ?: return
        val t = transport ?: return
        val audio = chosenAudio.takeIf { it > 0 }
        val remuxStart = runCatching { relay.remuxStart(st.url, st.headers, ms, audio) }.getOrNull() ?: ms
        val address = runCatching { relay.video(st.url, st.headers, startMs = remuxStart, remuxMkv = true, audioTrack = audio) }.getOrNull() ?: return
        offsetMs = remuxStart; atMs = remuxStart; atTime = System.currentTimeMillis(); ended = false
        val pick = activeTrack?.takeIf { id -> id in 1..lastPairs.size }
        state = "BUFFERING"; loading = true; showing = true; mediaSession = null
        runCatching { send(t, CastV2.media, CastV2.load(next++, address, "video/mp4", about, 0L, lastPairs, pick)) }
    }
    override fun mute(on: Boolean) = setMuted(on)
    override fun setMuted(on: Boolean) { tvMuted = on; work.execute { runCatching { send(CastV2.receiver, CastV2.receiverNs, buildJsonObject { put("type", "SET_VOLUME"); put("requestId", next++); putJsonObject("volume") { put("muted", on) } }) } } }
    /** The TV's own loudness, 0 to 1. */
    override fun setVolume(level: Float) {
        val v = level.coerceIn(0f, 1f); tvLevel = v; if (tvMuted && v > 0f) tvMuted = false
        work.execute { runCatching { send(CastV2.receiver, CastV2.receiverNs, buildJsonObject { put("type", "SET_VOLUME"); put("requestId", next++); putJsonObject("volume") { put("level", v.toDouble()); if (v > 0f) put("muted", false) } }) } }
    }
    override fun release() {
        if (released) return
        released = true
        closed = true
        recovering = false
        lastStream = null
        lost = false
        log("release: stop session and close connection")
        runCatching {
            work.execute {
                runCatching { session?.let { send(CastV2.receiver, CastV2.receiverNs, buildJsonObject { put("type", "STOP"); put("requestId", next++); put("sessionId", it) }) } }
                runCatching { transport?.let { send(it, CastV2.connection, buildJsonObject { put("type", "CLOSE") }) } }
                runCatching { send(CastV2.receiver, CastV2.connection, buildJsonObject { put("type", "CLOSE") }) }
                runCatching { socket?.close() }
                socket = null; out = null
                runCatching { work.shutdown() }
            }
        }
    }
}
