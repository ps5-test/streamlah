package com.moviesstreaming

import com.moviesstreaming.cast.HttpCastSource
import com.moviesstreaming.cast.MkvRemuxer
import com.moviesstreaming.cast.MkvSubsCache
import com.moviesstreaming.cast.MkvAudioOption
import com.moviesstreaming.cast.newMkvRemuxer
import com.moviesstreaming.cast.probeMkvAudios
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * A video and its subtitles, given to a TV on this Wi-Fi from this device: what a TV can't ask for itself (a site's headers, this device's
 * torrent server or files) it is passed through here, with the leave a TV's player wants (CORS). Each address has a secret word;
 * an HLS list's own addresses are made this relay's too, and a DASH list's pieces come through it by a BaseURL of its own. It listens while something is cast, on this network's address.
 * [local]: for another app on this device instead (a player handed a download, a file Android won't let it be given), on 127.0.0.1 alone.
 */
class CastRelay(private val local: Boolean = false, private val cacheDir: File? = null, private val from: (String) -> OkHttpClient) {
    private val cookies = StreamCookies()
    private fun client(url: String) = from(url).newBuilder().addNetworkInterceptor(cookies).build()
    private val word = java.util.UUID.randomUUID().toString().replace("-", "")
    private class Item(
        val url: String, val headers: Map<String, String>, val text: Boolean = false, val remuxMkv: Boolean = false,
        val withSubs: Boolean = false, val subs: List<Subtitle> = emptyList(), val audioTrack: Int? = null,
    )
    private class RemuxBox(val remuxer: MkvRemuxer?)
    private val items = ConcurrentHashMap<String, Item>()
    private val remuxers = ConcurrentHashMap<String, RemuxBox>()
    private val remuxLock = Any()
    private val subsCaches = HashMap<String, MkvSubsCache>()
    private val subsLock = Any()
    private var server: ServerSocket? = null

    /** This device's address on its Wi-Fi (or wired network): the first private IPv4 of a working interface. */
    fun here(): String? = if (local) "127.0.0.1" else runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isVirtual && !it.name.startsWith("rmnet") && !it.name.startsWith("tun") && !it.name.startsWith("utun") }
            .sortedBy { n -> listOf("wlan", "en", "eth").indexOfFirst { n.name.startsWith(it) }.let { if (it < 0) 9 else it } }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    @Synchronized private fun port(): Int = (server ?: ServerSocket(0, 32, InetAddress.getByName(if (local) "127.0.0.1" else "0.0.0.0")).also { s ->
        server = s
        Thread({
            while (!s.isClosed) {
                try {
                    val c = s.accept()
                    Thread({ runCatching { serve(c) } }, "cast-relay").apply { isDaemon = true; start() }
                } catch (e: Throwable) {
                    if (s.isClosed) break
                    // A transient accept error (file descriptors exhausted, interface flap): back off instead of spinning.
                    runCatching { Thread.sleep(250) }
                }
            }
        }, "cast-relay").apply { isDaemon = true; start() }
    }).localPort

    /** Stops listening, and forgets what it gave. */
    @Synchronized fun close() {
        runCatching { server?.close() }; server = null; items.clear(); remuxers.clear(); cookies.clear()
        synchronized(subsLock) { subsCaches.values.forEach { runCatching { it.close() } }; subsCaches.clear() }
    }

    private fun keep(item: Item): String {
        val id = java.util.UUID.nameUUIDFromBytes((item.url + item.headers + item.text + item.remuxMkv + item.withSubs + item.subs.map { it.url + it.lang } + item.audioTrack).toByteArray()).toString().replace("-", "")
        items[id] = item
        return id
    }

    /**
     * [url] (with its [headers]) at an address the TV reaches; null where this device has no address on a network.
     * [remuxMkv] (Chromecast): a Matroska file is rewrapped as fragmented MP4 on the way, as the receiver can't open
     * the Matroska container; [startMs] begins the rewrap at the cue at or before that time.
     */
    fun video(url: String, headers: Map<String, String>, startMs: Long = 0, remuxMkv: Boolean = false, audioTrack: Int? = null): String? {
        val host = here() ?: return null
        val ext = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) }
        val name = if (remuxMkv) "mp4" else ext
        val at = "http://$host:${port()}/$word/v/${keep(Item(url, headers, remuxMkv = remuxMkv, audioTrack = audioTrack))}" + (name?.let { ".$it" } ?: "")
        return if (startMs > 0) "$at?t=$startMs" else at
    }

    /** The soundtracks inside a Matroska [url], so the cast screen can let the person choose the one the TV plays. */
    internal fun audioTracks(url: String, headers: Map<String, String>): List<MkvAudioOption> =
        runCatching { probeMkvAudios(HttpCastSource(client(url), url, headers)) }.getOrNull().orEmpty()

    /** Whether [address] (from [video] with remuxMkv) is served rewrapped as fragmented MP4. */
    fun isRemuxed(address: String): Boolean {
        val id = address.substringAfter("/$word/v/").substringBefore('?').substringBefore('.')
        return items[id]?.remuxMkv == true
    }

    /**
     * [url] as a Matroska file the TV opens with [subtitles] downloaded and embedded as selectable subtitle tracks (for a
     * DLNA TV, which only offers the subtitle menu of the file it is given); null where this device has no address.
     */
    fun mkvWithSubs(url: String, headers: Map<String, String>, subtitles: List<Subtitle>): String? {
        val host = here() ?: return null
        val id = keep(Item(url, headers, withSubs = true, subs = subtitles))
        synchronized(subsLock) {
            val stale = subsCaches.keys.filter { it != id }
            for (k in stale) subsCaches.remove(k)?.let { runCatching { it.close() } }
        }
        return "http://$host:${port()}/$word/v/$id.mkv"
    }

    private fun subsCache(id: String, item: Item): MkvSubsCache {
        synchronized(subsLock) {
            val old = subsCaches[id]
            if (old != null && (!old.isDone() || old.size() > 0)) return old
            old?.let { runCatching { it.close() } }
            val dir = cacheDir ?: File(System.getProperty("java.io.tmpdir") ?: ".")
            runCatching { dir.mkdirs() }
            val file = File.createTempFile("moviesstreaming-subs-", ".mkv", dir)
            val source = HttpCastSource(client(item.url), item.url, item.headers)
            val made = MkvSubsCache(source, item.subs, { sub -> read(Item(sub.url, sub.headers, text = true)) }, file)
            subsCaches[id] = made
            made.start()
            return made
        }
    }

    /**
     * Where a rewrap of [url] asked to start at [startMs] really begins: the cue at or before it. Null when [url] is
     * not actually a Matroska file (so the caller can send it as it is); 0 when it starts from the beginning.
     */
    fun remuxStart(url: String, headers: Map<String, String>, startMs: Long, audioTrack: Int? = null): Long? {
        val r = remuxerFor(Item(url, headers, remuxMkv = true, audioTrack = audioTrack)) ?: return null
        return if (startMs <= 0) 0L else runCatching { r.actualStartMs(startMs) }.getOrDefault(startMs)
    }

    /** The rewrap of [item], made once and kept so a seek does not read the Matroska head again; null when it isn't Matroska. */
    private fun remuxerFor(item: Item): MkvRemuxer? {
        val key = item.url + "\n" + item.headers + "\n" + item.audioTrack
        remuxers[key]?.let { return it.remuxer }
        synchronized(remuxLock) {
            remuxers[key]?.let { return it.remuxer }
            val remuxer = runCatching { newMkvRemuxer(HttpCastSource(client(item.url), item.url, item.headers), item.audioTrack) }.getOrNull()
            remuxers[key] = RemuxBox(remuxer)
            return remuxer
        }
    }

    /** [dir] (an address ending in /), at an address under which each of its files is asked for with [headers]: a DASH list's pieces. */
    private fun under(dir: String, headers: Map<String, String>): String? {
        val host = here() ?: return null
        return "http://$host:${port()}/$word/b/${keep(Item(dir, headers))}/"
    }

    /** A subtitle as WebVTT, at an address the TV reaches. */
    fun subtitle(url: String, headers: Map<String, String>): String? {
        val host = here() ?: return null
        return "http://$host:${port()}/$word/t/${keep(Item(url, headers, true))}.vtt"
    }

    private fun serve(c: Socket): Unit = c.use { k ->
        k.soTimeout = 60_000
        val input = k.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val line = input.readLine() ?: return
        val asked = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val (method, target) = line.split(' ').let { it.getOrNull(0).orEmpty() to it.getOrNull(1).orEmpty() }
        val bits = target.substringBefore('?').trimStart('/').split('/')
        val out = java.io.BufferedOutputStream(k.getOutputStream(), 256 * 1024)
        fun answer(code: String, head: List<String>, body: ByteArray? = null) {
            val all = head + listOf("Access-Control-Allow-Origin: *", "Access-Control-Allow-Headers: *", "Access-Control-Expose-Headers: *", "Connection: close") +
                (if (body != null) listOf("Content-Length: ${body.size}") else emptyList())
            out.write(("HTTP/1.1 $code\r\n" + all.joinToString("") { "$it\r\n" } + "\r\n").toByteArray()); if (body != null && method != "HEAD") out.write(body); out.flush()
        }
        if (method == "OPTIONS") return answer("204 No Content", listOf("Access-Control-Allow-Methods: GET, HEAD, OPTIONS"), ByteArray(0))
        val itemId = bits.getOrNull(2)?.substringBefore('.')
        val found = if (bits.getOrNull(0) == word) items[itemId] else null
        // A file under a DASH list's folder: its own path (and query) after the folder's word.
        val item = if (found != null && bits.getOrNull(1) == "b") Item(found.url + target.substringAfter("/$word/b/${bits[2]}/"), found.headers) else found
        if (item == null || (method != "GET" && method != "HEAD")) return answer("404 Not Found", emptyList(), ByteArray(0))
        try {
            if (item.withSubs) {
                if (method == "HEAD") return answer("200 OK", listOf("Content-Type: video/x-matroska", "Accept-Ranges: none"))
                return serveSubs(itemId!!, item, asked["range"], out, ::answer)
            }
            if (item.remuxMkv) {
                if (method == "HEAD") return answer("200 OK", listOf("Content-Type: video/mp4", "Accept-Ranges: none"))
                val remuxer = remuxerFor(item)
                if (remuxer != null) {
                    val query = target.substringAfter('?', "")
                    val from = Regex("(?:^|&)t=(\\d+)").find(query)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nTransfer-Encoding: chunked\r\n" +
                        "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\nAccess-Control-Expose-Headers: *\r\n" +
                        "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
                    val chunked = ChunkedOut(out)
                    runCatching { remuxer.write(from, chunked) }
                    runCatching { chunked.finish() }
                    out.flush()
                    return
                }
            }
            if (item.text) {
                val text = read(item) ?: return answer("502 Bad Gateway", emptyList(), ByteArray(0))
                val vtt = asVtt(text) ?: return answer("415 Unsupported Media Type", emptyList(), ByteArray(0))
                return answer("200 OK", listOf("Content-Type: text/vtt; charset=utf-8"), vtt.toByteArray())
            }
            if (item.url.startsWith("file://")) return file(File(item.url.removePrefix("file://")), asked["range"], method, out, ::answer)
            val req = Request.Builder().url(item.url).apply { item.headers.forEach { (k, v) -> header(k, v) }; asked["range"]?.let { header("Range", it) } }.build()
            client(item.url).newCall(req).execute().use { r ->
                val type = r.header("Content-Type").orEmpty()
                val list = type.contains("mpegurl", true) || r.request.url.encodedPath.endsWith(".m3u8") || item.url.substringBefore('?').endsWith(".m3u8")
                if (list) {
                    val text = r.body.string()
                    if (text.trimStart().startsWith("#EXTM3U")) return answer("${r.code} ${r.message.ifEmpty { "OK" }}", listOf("Content-Type: application/vnd.apple.mpegurl"), hls(text, r.request.url.toString(), item.headers).toByteArray())
                    return answer("${r.code} OK", listOf("Content-Type: ${type.ifEmpty { "application/octet-stream" }}"), text.toByteArray())
                }
                if (r.isSuccessful && (type.contains("dash+xml", true) || r.request.url.encodedPath.endsWith(".mpd"))) {
                    val text = r.body.string()
                    return answer("${r.code} ${r.message.ifEmpty { "OK" }}", listOf("Content-Type: application/dash+xml"), dash(text, r.request.url.toString(), item.headers).toByteArray())
                }
                val head = listOfNotNull(
                    "Content-Type: ${videoType(type, item.url)}",
                    r.header("Content-Length")?.let { "Content-Length: $it" },
                    r.header("Content-Range")?.let { "Content-Range: $it" },
                    "Accept-Ranges: bytes",
                )
                answer("${r.code} ${r.message.ifEmpty { if (r.code == 206) "Partial Content" else "OK" }}", head)
                if (method == "GET") r.body.byteStream().copyTo(out, 256 * 1024)
                out.flush()
            }
        } catch (_: Throwable) { runCatching { answer("502 Bad Gateway", emptyList(), ByteArray(0)) } }
    }

    /** Serves the Matroska file made with embedded subtitles: on the first request it is made as it is sent; later ranges read what is made. */
    private fun serveSubs(id: String, item: Item, rangeHeader: String?, out: OutputStream, answer: (String, List<String>, ByteArray?) -> Unit) {
        val cache = subsCache(id, item)
        val m = rangeHeader?.trim()?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
        val from = m?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val to = m?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toLongOrNull()
        val partial = from > 0 || to != null
        if (!partial) {
            // Headers go out at once; the file is made as its bytes are sent, so the TV starts as soon as the first cluster is ready.
            answer("200 OK", listOf("Content-Type: video/x-matroska", "Accept-Ranges: bytes", "transferMode.dlna.org: Streaming"), null)
            if (!cache.awaitPast(0)) return
            var at = 0L
            while (true) {
                if (!cache.awaitMore(at)) break
                val chunk = cache.read(at, 64 * 1024) ?: break
                out.write(chunk); at += chunk.size; out.flush()
            }
            return
        }
        val deadline = System.currentTimeMillis() + 600_000
        while (true) {
            val have = cache.size()
            if (cache.hasFailed() && have <= from) break
            if (have > from && (to == null || have > to || cache.isDone())) break
            if (cache.isDone() || System.currentTimeMillis() > deadline) break
            cache.awaitMore(from, 120_000)
        }
        val have = cache.size()
        if (have <= from) { answer("416 Range Not Satisfiable", listOf("Content-Range: bytes */$have"), ByteArray(0)); return }
        val last = minOf(to ?: Long.MAX_VALUE, have - 1)
        val len = last - from + 1
        answer("206 Partial Content", listOf("Content-Type: video/x-matroska", "Content-Range: bytes $from-$last/*", "Content-Length: $len", "Accept-Ranges: bytes"), null)
        var at = from; var left = len
        while (left > 0) {
            val chunk = cache.read(at, minOf(64L * 1024L, left).toInt()) ?: break
            out.write(chunk); at += chunk.size; left -= chunk.size
        }
        out.flush()
    }

    private fun read(item: Item): String? =
        if (item.url.startsWith("file://")) runCatching { File(item.url.removePrefix("file://")).readText() }.getOrNull()
        else runCatching { client(item.url).newCall(Request.Builder().url(item.url).apply { item.headers.forEach { (k, v) -> header(k, v) } }.build()).execute().use { if (it.isSuccessful) it.body.string() else null } }.getOrNull()

    /** An HLS list with each address it names made this relay's, as the TV can't ask its server itself. */
    internal fun hls(text: String, base: String, headers: Map<String, String>): String {
        val from = base.toHttpUrlOrNull()
        fun mine(u: String): String { val whole = from?.resolve(u)?.toString() ?: u; return video(whole, headers) ?: whole }
        return text.lines().joinToString("\n") { l ->
            val t = l.trim()
            when {
                t.isEmpty() -> l
                t.startsWith("#") -> Regex("URI=\"([^\"]+)\"").replace(l) { m -> "URI=\"${mine(m.groupValues[1])}\"" }
                else -> mine(t)
            }
        }
    }

    /**
     * A DASH list whose pieces come through this relay too: each BaseURL with an address of its own made this relay's, and the
     * list's own folder given as the first, as its pieces' addresses are mostly beside it (SkTech's live DASH, Android's mpv: it can't
     * ask a site itself). A list that names no BaseURL at its top gets one; its relative ones go on from it.
     */
    internal fun dash(text: String, base: String, headers: Map<String, String>): String {
        val from = base.toHttpUrlOrNull() ?: return text
        fun dir(u: String) = u.substringBefore('?').substringBeforeLast('/') + "/"
        // An address as the relay's: its folder kept, its file (and query) after it, as a file there is asked for.
        fun mine(u: String) = under(dir(u), headers)?.let { (it + u.removePrefix(dir(u))).replace("&", "&amp;") }
        val made = Regex("<BaseURL([^>]*)>\\s*(https?://[^<\\s]+)\\s*</BaseURL>").replace(text) { m ->
            val u = m.groupValues[2].replace("&amp;", "&")
            "<BaseURL${m.groupValues[1]}>${mine(u) ?: return@replace m.value}</BaseURL>"
        }
        val open = Regex("<MPD\\b[^>]*>").find(made) ?: return made
        // A BaseURL right under the MPD (before its first Period) is its own: none there, the list's folder is.
        val head = made.substring(open.range.last + 1, Regex("<Period\\b").find(made, open.range.last)?.range?.first ?: made.length)
        // Its own, written relative to the list: from the list's address, as the relay's address isn't where it is.
        Regex("<BaseURL([^>]*)>\\s*([^<\\s]+)\\s*</BaseURL>").find(head)?.let { m ->
            if (m.groupValues[2].startsWith("http")) return made
            val u = from.resolve(m.groupValues[2].replace("&amp;", "&"))?.toString() ?: return made
            val at = open.range.last + 1 + m.range.first
            return made.substring(0, at) + "<BaseURL${m.groupValues[1]}>${mine(u) ?: return made}</BaseURL>" + made.substring(at + m.value.length)
        }
        val folder = under(dir(from.toString()), headers) ?: return made
        return made.substring(0, open.range.last + 1) + "<BaseURL>$folder</BaseURL>" + made.substring(open.range.last + 1)
    }

    private fun file(f: File, range: String?, method: String, out: OutputStream, answer: (String, List<String>, ByteArray?) -> Unit) {
        if (!f.isFile) return answer("404 Not Found", emptyList(), ByteArray(0))
        if (f.name.endsWith(".m3u8")) return answer("200 OK", listOf("Content-Type: application/vnd.apple.mpegurl"), hlsFile(f).toByteArray())
        val size = f.length()
        val r = range?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
        val from = r?.groupValues?.get(1)?.toLongOrNull() ?: r?.groupValues?.get(2)?.toLongOrNull()?.let { size - it } ?: 0L
        val to = (r?.groupValues?.get(2)?.takeIf { r.groupValues[1].isNotEmpty() }?.toLongOrNull() ?: (size - 1)).coerceAtMost(size - 1)
        if (from >= size && size > 0) return answer("416 Range Not Satisfiable", listOf("Content-Range: bytes */$size"), ByteArray(0))
        answer(if (r != null) "206 Partial Content" else "200 OK", listOfNotNull("Content-Type: ${videoType("", f.name)}", "Accept-Ranges: bytes", "Content-Length: ${to - from + 1}", r?.let { "Content-Range: bytes $from-$to/$size" }), null)
        if (method != "GET") return
        f.inputStream().use { s -> s.skip(from); var left = to - from + 1; val buf = ByteArray(256 * 1024); while (left > 0) { val n = s.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n <= 0) break; out.write(buf, 0, n); left -= n } }
        out.flush()
    }

    /** A downloaded HLS list: its pieces are files beside it. */
    private fun hlsFile(f: File): String = f.readText().lines().joinToString("\n") { l ->
        val t = l.trim()
        fun mine(u: String) = if (u.startsWith("http")) video(u, emptyMap()) ?: u else video("file://" + File(f.parentFile, u).path, emptyMap()) ?: u
        when { t.isEmpty() -> l; t.startsWith("#") -> Regex("URI=\"([^\"]+)\"").replace(l) { m -> "URI=\"${mine(m.groupValues[1])}\"" }; else -> mine(t) }
    }

    private fun videoType(said: String, name: String): String = said.takeIf { it.startsWith("video/") || it.startsWith("audio/") } ?: when (name.substringBefore('?').substringAfterLast('.').lowercase()) {
        "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; "ts" -> "video/mp2t"; "m4s" -> "video/iso.segment"; "aac" -> "audio/aac"; "mov" -> "video/quicktime"
        else -> said.ifEmpty { "video/mp4" }
    }
}


/** HTTP/1.1 chunked body: writes are buffered and framed as chunks; [finish] writes the last chunk. */
private class ChunkedOut(private val raw: OutputStream, private val cap: Int = 64 * 1024) : OutputStream() {
    private val buf = ByteArray(cap)
    private var n = 0
    private var done = false
    private fun flushChunk() {
        if (n == 0) return
        raw.write((n.toString(16) + "\r\n").toByteArray())
        raw.write(buf, 0, n)
        raw.write("\r\n".toByteArray())
        n = 0
    }
    override fun write(b: Int) {
        if (n == cap) flushChunk()
        buf[n++] = b.toByte()
    }
    override fun write(b: ByteArray, off: Int, len: Int) {
        var o = off; var left = len
        while (left > 0) {
            if (n == cap) flushChunk()
            val take = minOf(left, cap - n)
            System.arraycopy(b, o, buf, n, take)
            n += take; o += take; left -= take
            if (n == cap) flushChunk()
        }
    }
    override fun flush() { flushChunk(); raw.flush() }
    fun finish() {
        if (done) return
        done = true
        flushChunk()
        raw.write("0\r\n\r\n".toByteArray())
        raw.flush()
    }
    override fun close() { finish() }
}
