package com.moviesstreaming.cast

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * A remote video read by byte ranges over HTTP, for the Matroska-to-MP4 rewrap. Reads stream from the asked byte on;
 * the length comes from the first byte-range answer and is only needed where the file's own head points at it.
 */
internal class HttpCastSource(private val client: OkHttpClient, private val url: String, private val headers: Map<String, String>) : CastSource {
    private val rangeClient by lazy { client.newBuilder().readTimeout(30, TimeUnit.SECONDS).build() }

    override val length: Long by lazy {
        runCatching {
            val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) }; header("Range", "bytes=0-0") }.build()
            rangeClient.newCall(req).execute().use { r ->
                val cr = r.header("Content-Range").orEmpty()
                val total = cr.substringAfter('/', "").toLongOrNull()
                when {
                    total != null && total > 0 -> total
                    r.code == 200 -> r.header("Content-Length")?.toLongOrNull() ?: Long.MAX_VALUE
                    else -> Long.MAX_VALUE
                }
            }
        }.getOrElse { Long.MAX_VALUE }
    }

    override fun open(position: Long): CastReader {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            if (position > 0) header("Range", "bytes=$position-")
        }.build()
        val resp: Response = rangeClient.newCall(req).execute()
        if (!resp.isSuccessful) { val c = resp.code; resp.close(); throw IOException("HTTP $c at $position") }
        val body = resp.body ?: run { resp.close(); throw IOException("No body") }
        val stream = body.byteStream()
        if (position > 0 && resp.code != 206) skipFully(stream, position)
        return object : CastReader {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = stream.read(buffer, offset, length)
            override fun close() { runCatching { resp.close() } }
        }
    }

    private fun skipFully(input: InputStream, n: Long) {
        var left = n
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val got = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (got < 0) throw IOException("Short skip")
            left -= got
        }
    }
}

/** One soundtrack a Matroska file carries, as the TV's sound menu names it. */
internal data class MkvAudioOption(
    val number: Int,
    val label: String,
    val language: String?,
    val codec: String,
    val channels: Int,
    val isDefault: Boolean,
    val compatible: Boolean,
)

/** The soundtracks inside a Matroska file; empty for WebM or anything else. Null when the head couldn't be read. */
internal fun probeMkvAudios(source: CastSource): List<MkvAudioOption>? = runCatching {
    val header = CastCursor(source).use { Matroska.header(it) }
    if (header.docType == "webm") return emptyList()
    header.tracks.filter { it.type == 2 }.map { t ->
        val codec = Codecs.fromMatroska(t.codecId)
        val lang = t.language?.takeIf { it.isNotBlank() && !it.equals("und", true) }
        val name = t.name?.takeIf { it.isNotBlank() }
        val label = listOfNotNull(name, lang, codec.takeIf { it != "other:${t.codecId}" }, if (t.channels > 0) "${t.channels}ch" else null).joinToString(" · ").ifBlank { "Track ${t.number}" }
        MkvAudioOption(t.number, label, lang, codec, t.channels, t.isDefault, codec in CastFormats.MP4_AUDIO)
    }
}.getOrNull()

/**
 * Probes [source] and builds a Matroska-to-fragmented-MP4 rewrap when it is a Matroska (.mkv) file; null for a WebM or
 * anything that is not Matroska. [audioNumber] picks the soundtrack; null keeps the default (or first) the MP4 form can carry.
 */
internal fun newMkvRemuxer(source: CastSource, audioNumber: Int? = null): MkvRemuxer? {
    val header = CastCursor(source).use { Matroska.header(it) }
    if (header.docType == "webm") return null
    val audios = header.tracks.filter { it.type == 2 && Codecs.fromMatroska(it.codecId) in CastFormats.MP4_AUDIO }
    val audio = (audioNumber?.let { n -> audios.firstOrNull { it.number == n } } ?: audios.firstOrNull { it.isDefault } ?: audios.firstOrNull())?.number
    val probe = MediaProbe(Container.Matroska, header.durationNs / 1_000_000, matroska = header)
    return MkvRemuxer(source, probe, audio)
}

/** Software length of a remuxer's output is unknown; this is the cue time where a write from [startMs] really begins. */
internal fun MkvRemuxer.cueStart(startMs: Long): Long = actualStartMs(startMs)

