package com.moviesstreaming.cast

/** The container a file is in, as far as casting cares. */
enum class Container { Mp4, Matroska, WebM, MpegTs, Avi, Other }

/** One video track: its codec in [Codecs]' words and what the remuxer needs to rewrap it. */
class VideoTrack(
    val number: Int,
    val codec: String,
    val width: Int = 0,
    val height: Int = 0,
    val codecPrivate: ByteArray? = null,
    val defaultDurationNs: Long = 0,
    val tenBit: Boolean = false,
) {
    override fun toString() = "VideoTrack($number, $codec, ${width}x$height)"
}

class AudioTrack(
    val number: Int,
    val codec: String,
    val language: String? = null,
    val name: String? = null,
    val channels: Int = 0,
    val sampleRate: Int = 0,
    val codecPrivate: ByteArray? = null,
    val isDefault: Boolean = false,
    val bitDepth: Int = 0,
    val codecDelayNs: Long = 0,
) {
    override fun toString() = "AudioTrack($number, $codec, ${channels}ch, $language)"
}

class TextTrack(
    val number: Int,
    val codec: String,
    val language: String? = null,
    val name: String? = null,
    val isDefault: Boolean = false,
    val forced: Boolean = false,
) {
    val isText: Boolean get() = codec in Codecs.TEXT_SUBTITLES

    override fun toString() = "TextTrack($number, $codec, $language)"
}

/** What a file is, read from its head. */
class MediaProbe internal constructor(
    val container: Container,
    val durationMs: Long = 0,
    val video: VideoTrack? = null,
    val audio: List<AudioTrack> = emptyList(),
    val text: List<TextTrack> = emptyList(),
    internal val matroska: MkvHeader? = null,
) {
    override fun toString() = "MediaProbe($container, ${durationMs}ms, $video, $audio, $text)"
}

object Codecs {
    const val H264 = "h264"
    const val HEVC = "hevc"
    const val AV1 = "av1"
    const val VP8 = "vp8"
    const val VP9 = "vp9"
    const val MPEG4 = "mpeg4"
    const val MPEG2 = "mpeg2"
    const val VC1 = "vc1"

    const val AAC = "aac"
    const val MP3 = "mp3"
    const val MP2 = "mp2"
    const val OPUS = "opus"
    const val VORBIS = "vorbis"
    const val FLAC = "flac"
    const val AC3 = "ac3"
    const val EAC3 = "eac3"
    const val DTS = "dts"
    const val TRUEHD = "truehd"
    const val PCM = "pcm"
    const val ALAC = "alac"

    const val SRT = "srt"
    const val ASS = "ass"
    const val SSA = "ssa"
    const val VTT = "vtt"
    const val PGS = "pgs"
    const val VOBSUB = "vobsub"

    val TEXT_SUBTITLES = setOf(SRT, ASS, SSA, VTT)

    /** A Matroska CodecID as one of the names above, or "other:<id>". */
    fun fromMatroska(id: String): String = when {
        id == "V_MPEG4/ISO/AVC" -> H264
        id == "V_MPEGH/ISO/HEVC" -> HEVC
        id == "V_AV1" -> AV1
        id == "V_VP8" -> VP8
        id == "V_VP9" -> VP9
        id.startsWith("V_MPEG4/ISO/") || id == "V_MS/VFW/FOURCC" -> MPEG4
        id == "V_MPEG2" || id == "V_MPEG1" -> MPEG2
        id.startsWith("A_AAC") -> AAC
        id == "A_MPEG/L3" -> MP3
        id == "A_MPEG/L2" || id == "A_MPEG/L1" -> MP2
        id == "A_OPUS" -> OPUS
        id == "A_VORBIS" -> VORBIS
        id == "A_FLAC" -> FLAC
        id == "A_AC3" || id.startsWith("A_AC3/") -> AC3
        id == "A_EAC3" -> EAC3
        id.startsWith("A_DTS") -> DTS
        id == "A_TRUEHD" || id == "A_MLP" -> TRUEHD
        id.startsWith("A_PCM") -> PCM
        id == "A_ALAC" -> ALAC
        id == "S_TEXT/UTF8" || id == "S_TEXT/ASCII" -> SRT
        id == "S_TEXT/ASS" || id == "S_ASS" -> ASS
        id == "S_TEXT/SSA" || id == "S_SSA" -> SSA
        id == "S_TEXT/WEBVTT" || id == "D_WEBVTT/SUBTITLES" -> VTT
        id == "S_HDMV/PGS" -> PGS
        id == "S_VOBSUB" -> VOBSUB
        else -> "other:$id"
    }
}

/** The container and codec decisions for rewrapping Matroska into fragmented MP4. */
object CastFormats {
    val MP4_AUDIO = setOf(Codecs.AAC, Codecs.MP3, Codecs.OPUS, Codecs.FLAC, Codecs.AC3, Codecs.EAC3)
    val MP4_VIDEO = setOf(Codecs.H264, Codecs.HEVC, Codecs.AV1)
}
