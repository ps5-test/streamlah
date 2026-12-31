package com.moviesstreaming.cast

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/** One downloaded subtitle track to put into the Matroska file served to a DLNA TV. */
internal data class SubPayload(val lang: String, val name: String?, val cues: List<SubCue>)

internal data class SubCue(val startMs: Long, val endMs: Long, val text: String)

private val TS = Regex("(?:(\\d+):)?(\\d{1,2}):(\\d{1,2})[.,](\\d{1,3})")

private fun tsMs(s: String): Long? {
    val m = TS.find(s) ?: return null
    val h = m.groupValues[1].toLongOrNull() ?: 0L
    val mi = m.groupValues[2].toLong()
    val se = m.groupValues[3].toLong()
    val ms = m.groupValues[4].padEnd(3, '0').toLong()
    return ((h * 60 + mi) * 60 + se) * 1000 + ms
}

/** Reads SubRip or WebVTT text into timed cues; timestamps are milliseconds. */
internal fun parseSubtitleCues(raw: String): List<SubCue> {
    val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val out = ArrayList<SubCue>()
    for (block in text.split(Regex("\\n[ \\t]*\\n+"))) {
        val lines = block.lines().map { it.trimEnd() }.dropWhile { it.isBlank() }
        val at = lines.indexOfFirst { it.contains("-->") }
        if (at < 0) continue
        val parts = lines[at].split("-->")
        if (parts.size < 2) continue
        val start = tsMs(parts[0]) ?: continue
        val end = tsMs(parts[1].trim().substringBefore(' ')) ?: continue
        val body = lines.drop(at + 1).joinToString("\n").trim()
        if (body.isEmpty()) continue
        out += SubCue(start, maxOf(end, start + 1), cleanCue(body))
    }
    return out.sortedBy { it.startMs }
}

private fun cleanCue(s: String): String = s
    .replace(Regex("\\{\\\\[^}]*\\}"), "")
    .replace(Regex("<[^>]+>"), "")
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")

private fun iso639(lang: String?): String {
    val l = (lang ?: "").trim().lowercase().substringBefore('-').substringBefore('_')
    val map = mapOf(
        "en" to "eng", "ar" to "ara", "fr" to "fra", "es" to "spa", "de" to "deu", "it" to "ita", "pt" to "por",
        "ru" to "rus", "hi" to "hin", "ur" to "urd", "tr" to "tur", "ja" to "jpn", "ko" to "kor", "zh" to "zho",
        "nl" to "nld", "pl" to "pol", "sv" to "swe", "fa" to "fas", "he" to "heb", "id" to "ind", "ms" to "msa",
        "th" to "tha", "vi" to "vie", "uk" to "ukr", "el" to "ell", "cs" to "ces", "ro" to "ron", "hu" to "hun",
        "da" to "dan", "fi" to "fin", "no" to "nor", "sr" to "srp", "hr" to "hrv", "bg" to "bul", "sk" to "slk",
        "ta" to "tam", "te" to "tel", "bn" to "ben", "ml" to "mal", "mr" to "mar", "gu" to "guj", "kn" to "kan",
        "pa" to "pan", "sw" to "swa", "fil" to "fil",
    )
    return map[l] ?: l.take(3).ifEmpty { "und" }
}

private fun idBytes(id: Long): ByteArray {
    val n = when { id <= 0xFF -> 1; id <= 0xFFFF -> 2; id <= 0xFFFFFF -> 3; else -> 4 }
    return ByteArray(n) { i -> (id ushr (8 * (n - 1 - i))).toByte() }
}

private fun sizeBytes(v: Long): ByteArray {
    var len = 1
    while (len < 8 && v >= (1L shl (7 * len)) - 1) len++
    val out = ByteArray(len)
    var x = v
    for (i in len - 1 downTo 0) { out[i] = (x and 0xFF).toByte(); x = x ushr 8 }
    out[0] = (out[0].toInt() or (1 shl (8 - len))).toByte()
    return out
}

private fun vintNum(v: Long): ByteArray {
    var len = 1
    while (len < 8 && v >= (1L shl (7 * len)) - 1) len++
    val out = ByteArray(len)
    var x = v
    for (i in len - 1 downTo 0) { out[i] = (x and 0xFF).toByte(); x = x ushr 8 }
    out[0] = (out[0].toInt() or (1 shl (8 - len))).toByte()
    return out
}

private fun uintBytes(v: Long): ByteArray {
    if (v == 0L) return byteArrayOf(0)
    var n = 0
    var x = v
    while (x > 0) { n++; x = x ushr 8 }
    return ByteArray(n) { i -> (v ushr (8 * (n - 1 - i))).toByte() }
}

private fun ByteArrayOutputStream.el(id: Long, payload: ByteArray) {
    write(idBytes(id)); write(sizeBytes(payload.size.toLong())); write(payload)
}
private fun ByteArrayOutputStream.elu(id: Long, v: Long) = el(id, uintBytes(v))
private fun ByteArrayOutputStream.els(id: Long, s: String) = el(id, s.toByteArray(Charsets.UTF_8))
private fun ByteArrayOutputStream.elf(id: Long, v: Double) = el(id, ByteBuffer.allocate(8).putDouble(v).array())
private fun master(id: Long, body: ByteArray): ByteArray = ByteArrayOutputStream().also { it.el(id, body) }.toByteArray()

private fun trackEntry(num: Int, old: MkvTrack?, sub: SubPayload?, firstSub: Boolean): ByteArray {
    val o = ByteArrayOutputStream()
    o.elu(0xD7, num.toLong())
    o.elu(0x73C5, num.toLong())
    if (old != null) {
        o.elu(0x83, old.type.toLong())
        o.elu(0x88, if (old.isDefault) 1 else 0)
        if (old.forced) o.elu(0x55AA, 1)
        o.els(0x86, old.codecId)
        old.codecPrivate?.takeIf { it.isNotEmpty() }?.let { o.el(0x63A2, it) }
        old.language?.takeIf { it.isNotBlank() }?.let {
            o.els(0x22B59C, iso639(it))
            o.els(0x22B59D, it)
        }
        old.name?.takeIf { it.isNotBlank() }?.let { o.els(0x536E, it) }
        if (old.codecDelayNs > 0) o.elu(0x56AA, old.codecDelayNs)
        if (old.defaultDurationNs > 0) o.elu(0x23E383, old.defaultDurationNs)
        if (old.type == 1) {
            val v = ByteArrayOutputStream()
            v.elu(0xB0, old.width.toLong())
            v.elu(0xBA, old.height.toLong())
            o.el(0xE0, v.toByteArray())
        } else if (old.type == 2) {
            val a = ByteArrayOutputStream()
            a.elf(0xB5, old.sampleRate.toDouble().takeIf { it > 0 } ?: 48000.0)
            a.elu(0x9F, old.channels.coerceAtLeast(1).toLong())
            if (old.bitDepth > 0) a.elu(0x6264, old.bitDepth.toLong())
            o.el(0xE1, a.toByteArray())
        }
    } else if (sub != null) {
        o.elu(0x83, 17)
        o.elu(0x88, if (firstSub) 1 else 0)
        o.elu(0x55AA, 0)
        o.els(0x86, "S_TEXT/UTF8")
        o.els(0x22B59C, iso639(sub.lang))
        sub.lang.takeIf { it.isNotBlank() }?.let { o.els(0x22B59D, it) }
        o.els(0x536E, sub.name?.takeIf { it.isNotBlank() } ?: sub.lang.ifBlank { "Subtitle" })
    }
    return o.toByteArray()
}

private object MkvOut {
    const val EBML = 0x1A45DFA3L
    const val SEGMENT = 0x18538067L
    const val INFO = 0x1549A966L
    const val TRACKS = 0x1654AE6BL
    const val CLUSTER = 0x1F43B675L
}

/**
 * Rewrites [source] (an .mkv on the web or disk) as a Matroska file whose tracks are the source's video and audio tracks
 * plus [subtitles] as embedded S_TEXT/UTF8 tracks, so a DLNA TV lists the downloaded subtitles in its own subtitle menu.
 * Written sequentially (unknown Segment size, no Cues) so the TV can start playing as the bytes are made.
 */
internal fun writeMkvWithSubtitles(source: CastSource, out: OutputStream, subtitles: List<SubPayload>) {
    val header = CastCursor(source).use { Matroska.header(it) }
    val keep = header.tracks.filter { it.type == 1 || it.type == 2 }.sortedBy { if (it.type == 1) 0 else 1 }
    require(keep.isNotEmpty()) { "No audio or video tracks" }
    val subs = subtitles.filter { it.cues.isNotEmpty() }
    val map = HashMap<Int, Int>()
    keep.forEachIndexed { i, t -> map[t.number] = i + 1 }

    // EBML head
    val ebml = ByteArrayOutputStream().apply {
        elu(0x4286, 1); elu(0x42F7, 1); elu(0x42F2, 4); elu(0x42F3, 8)
        els(0x4282, "matroska"); elu(0x4287, 4); elu(0x4285, 2)
    }.toByteArray()
    out.write(master(MkvOut.EBML, ebml))

    // Segment, unknown size (streaming)
    out.write(idBytes(MkvOut.SEGMENT))
    out.write(byteArrayOf(0x01, -1, -1, -1, -1, -1, -1, -1))

    // Info
    val info = ByteArrayOutputStream().apply {
        elu(0x2AD7B1, 1_000_000)
        if (header.durationNs > 0) elf(0x4489, header.durationNs / 1_000_000.0)
        els(0x4D80, "Movies Streaming"); els(0x5741, "Movies Streaming")
    }.toByteArray()
    out.write(master(MkvOut.INFO, info))

    // Tracks
    val tracks = ByteArrayOutputStream()
    keep.forEachIndexed { i, t -> tracks.el(0xAE, trackEntry(i + 1, t, null, false)) }
    subs.forEachIndexed { i, s -> tracks.el(0xAE, trackEntry(keep.size + i + 1, null, s, i == 0)) }
    out.write(master(MkvOut.TRACKS, tracks.toByteArray()))
    out.flush()

    // Frames: source video/audio and subtitle blocks merged by start time.
    val wanted = keep.map { it.number }.toSet()
    val passed = IntArray(subs.size)
    val cursor = CastCursor(source)
    try {
        val frames = Matroska.Frames(cursor, header, header.firstCluster, wanted)
        var nextSource: MkvFrame? = frames.next()

        fun nextSub(): Pair<Int, SubCue>? {
            var best: Pair<Int, SubCue>? = null
            for (i in subs.indices) {
                val p = passed[i]
                if (p >= subs[i].cues.size) continue
                val c = subs[i].cues[p]
                if (best == null || c.startMs < best.second.startMs) best = i to c
            }
            return best
        }

        var clusterStart = -1L
        var body = ByteArrayOutputStream()
        fun flushCluster() {
            if (clusterStart < 0 || body.size() == 0) return
            val c = ByteArrayOutputStream()
            c.elu(0xE7, clusterStart)
            c.write(body.toByteArray())
            out.write(master(MkvOut.CLUSTER, c.toByteArray()))
            body.reset()
            clusterStart = -1L
            out.flush()
        }
        fun put(timeMs: Long, track: Int, keyframe: Boolean, data: ByteArray, durationMs: Long?, blockGroup: Boolean) {
            val at = timeMs.coerceAtLeast(0)
            if (clusterStart < 0) clusterStart = at
            if (at - clusterStart > 5000 || body.size() > 4 * 1024 * 1024 || at - clusterStart < -30000) {
                flushCluster(); clusterStart = at
            }
            val rel = (at - clusterStart).toInt().coerceIn(-32768, 32767)
            if (blockGroup) {
                val block = ByteArrayOutputStream()
                block.write(vintNum(track.toLong()))
                block.write((rel shr 8) and 0xFF); block.write(rel and 0xFF)
                block.write(0)
                block.write(data)
                val bg = ByteArrayOutputStream()
                bg.el(0xA1, block.toByteArray())
                bg.elu(0x9B, (durationMs ?: 0L).coerceAtLeast(1))
                body.el(0xA0, bg.toByteArray())
            } else {
                val b = ByteArrayOutputStream(data.size + 8)
                b.write(vintNum(track.toLong()))
                b.write((rel shr 8) and 0xFF); b.write(rel and 0xFF)
                b.write(if (keyframe) 0x80 else 0)
                b.write(data)
                body.el(0xA3, b.toByteArray())
            }
        }

        while (true) {
            val src = nextSource
            val sub = nextSub()
            if (src == null && sub == null) break
            val srcMs = src?.let { Math.floorDiv(it.timeNs, 1_000_000L) }
            if (sub != null && (srcMs == null || sub.second.startMs <= srcMs)) {
                val (idx, c) = sub
                val track = keep.size + idx + 1
                put(c.startMs, track, true, c.text.toByteArray(Charsets.UTF_8), c.endMs - c.startMs, true)
                passed[idx]++
            } else if (src != null) {
                val newTrack = map[src.track]
                if (newTrack != null) {
                    val dur = if (src.durationNs > 0) Math.max(1L, src.durationNs / 1_000_000L) else null
                    put(srcMs!!, newTrack, src.keyframe, src.data, dur, false)
                }
                nextSource = frames.next()
            }
        }
        flushCluster()
    } finally {
        runCatching { cursor.close() }
    }
}
