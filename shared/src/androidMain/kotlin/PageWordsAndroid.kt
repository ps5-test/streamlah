package com.moviesstreaming

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Page pictures and their colours, without on-device OCR (ML Kit's models are not in this cast-focused build).
 * [words] always returns null, so text recognition is skipped.
 */
internal object PageWordsAndroid {
    fun reads(lang: String?) = false

    /** Rows [top] to [bottom] of a page as a JPEG, [most] across at most: a slice sent to Google Lens. */
    @Suppress("DEPRECATION")
    fun jpeg(path: String, top: Int, bottom: Int, most: Int): ByteArray? = runCatching {
        val d = BitmapRegionDecoder.newInstance(path, false) ?: return@runCatching null
        try {
            val b = d.decodeRegion(Rect(0, top, d.width, min(bottom, d.height)), BitmapFactory.Options()) ?: return@runCatching null
            val s = if (b.width <= most) b else Bitmap.createScaledBitmap(b, most, max(1, (b.height.toLong() * most / b.width).toInt()), true).also { if (it !== b) b.recycle() }
            java.io.ByteArrayOutputStream().also { s.compress(Bitmap.CompressFormat.JPEG, 85, it); s.recycle() }.toByteArray()
        } finally { d.recycle() }
    }.getOrNull()

    @Suppress("DEPRECATION")
    suspend fun words(path: String, lang: String?, rows: IntRange? = null): List<PageWords>? = null

    /** The colour around the words: the commonest of the pixels just outside them (a balloon's white, a box's colour). */
    private fun groundAround(b: Bitmap, r: Rect): Int {
        val pad = max(3, r.height() / 12)
        val o = Rect(max(0, r.left - pad), max(0, r.top - pad), min(b.width - 1, r.right + pad), min(b.height - 1, r.bottom + pad))
        val counts = HashMap<Int, Int>()
        fun take(x: Int, y: Int) { val c = b.getPixel(x, y); val k = ((Color.red(c) shr 4) shl 8) or ((Color.green(c) shr 4) shl 4) or (Color.blue(c) shr 4); counts[k] = (counts[k] ?: 0) + 1 }
        val sx = max(1, o.width() / 40); val sy = max(1, o.height() / 40)
        for (x in o.left..o.right step sx) { take(x, o.top); take(x, o.bottom) }
        for (y in o.top..o.bottom step sy) { take(o.left, y); take(o.right, y) }
        val k = counts.maxByOrNull { it.value }?.key ?: return Color.WHITE
        return Color.rgb(((k shr 8) and 15) * 17, ((k shr 4) and 15) * 17, (k and 15) * 17)
    }

    /** The page in grey (vertical writing found on it), read a row at a time; null where it can't be, or is very large (a long webtoon strip, never written down). */
    fun grey(path: String): Grey? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        if (o.outWidth.toLong() * o.outHeight > 30_000_000L) return null
        val b = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) ?: return null
        try {
            val w = b.width; val h = b.height
            val px = ByteArray(w * h); val row = IntArray(w)
            for (y in 0 until h) {
                b.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) { val c = row[x]; px[y * w + x] = ((Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100).toByte() }
            }
            Grey(w, h, px)
        } finally { b.recycle() }
    }.getOrNull()

    /**
     * The colour around each of [words] ([groundAround]): what the translation is drawn over in. Only the rows they are in
     * are read, at half size, so a long page's band doesn't hold the whole page.
     */
    @Suppress("DEPRECATION")
    fun grounds(path: String, words: List<PageWords>): List<Int>? = runCatching {
        if (words.isEmpty()) return emptyList()
        val d = BitmapRegionDecoder.newInstance(path, false) ?: return null
        try {
            val pad = 64
            val top = max(0, words.minOf { it.y } - pad); val bottom = min(d.height, words.maxOf { it.y + it.h } + pad)
            val b = d.decodeRegion(Rect(0, top, d.width, bottom), BitmapFactory.Options().apply { inSampleSize = 2; inPreferredConfig = Bitmap.Config.RGB_565 }) ?: return null
            try {
                words.map { w -> groundAround(b, Rect(w.x / 2, (w.y - top) / 2, (w.x + w.w) / 2, (w.y + w.h - top) / 2)) }
            } finally { b.recycle() }
        } finally { d.recycle() }
    }.getOrElse { AndroidCrashes.note("translate: the page's colours couldn't be read: $it"); null }
}
