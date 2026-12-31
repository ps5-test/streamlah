package com.moviesstreaming.cast

import com.moviesstreaming.Subtitle
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Makes one Matroska file with the downloaded subtitles embedded, streaming it into [file] on a worker thread as a DLNA
 * TV reads it: the first request starts the making and reads bytes as they appear, and later range requests read what
 * has been made so far. [close] stops the maker and removes the file.
 */
internal class MkvSubsCache(
    private val source: HttpCastSource,
    private val subtitles: List<Subtitle>,
    private val fetch: (Subtitle) -> String?,
    val file: File,
) : AutoCloseable {
    private val lock = Object()
    private var written = 0L
    @Volatile private var done = false
    @Volatile private var failed = false
    @Volatile private var closed = false
    private var raf: RandomAccessFile? = null
    private val worker = Thread({ produce() }, "mkv-subs").apply { isDaemon = true }

    fun start() {
        runCatching { file.parentFile?.mkdirs(); file.createNewFile() }
        worker.start()
    }

    private fun produce() {
        try {
            val payloads = subtitles.mapNotNull { s ->
                val text = runCatching { fetch(s) }.getOrNull() ?: return@mapNotNull null
                val cues = runCatching { parseSubtitleCues(text) }.getOrNull() ?: return@mapNotNull null
                if (cues.isEmpty()) null else SubPayload(s.lang, s.note, cues)
            }
            if (payloads.isEmpty()) { finish(failed = true); return }
            FileOutputStream(file).use { fos ->
                val count = object : OutputStream() {
                    override fun write(b: Int) { if (closed) throw java.io.IOException("closed"); fos.write(b); add(1) }
                    override fun write(b: ByteArray, off: Int, len: Int) { if (closed) throw java.io.IOException("closed"); fos.write(b, off, len); add(len.toLong()) }
                    override fun flush() { fos.flush() }
                }
                writeMkvWithSubtitles(source, count, payloads)
                fos.flush()
            }
            finish(failed = false)
        } catch (_: Throwable) {
            finish(failed = true)
        }
    }

    private fun add(n: Long) {
        synchronized(lock) { if (closed) return; written += n; lock.notifyAll() }
    }

    private fun finish(failed: Boolean) {
        synchronized(lock) { this.failed = failed; done = true; lock.notifyAll() }
    }

    fun isDone() = done
    fun hasFailed() = failed
    fun size(): Long = synchronized(lock) { written }

    /** Waits until there is something past [at] or the maker ended; false when nothing more will come. */
    fun awaitPast(at: Long, timeoutMs: Long = 120_000): Boolean {
        synchronized(lock) {
            val until = System.currentTimeMillis() + timeoutMs
            while (!closed && written <= at && !done) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) return false
                lock.wait(left)
            }
            return !closed && written > at
        }
    }

    /** Waits until the maker has written past [at] (or ended); returns whether there is a byte at [at]. */
    fun awaitMore(at: Long, timeoutMs: Long = 20_000): Boolean {
        synchronized(lock) {
            val until = System.currentTimeMillis() + timeoutMs
            while (!closed && written <= at && !done) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) break
                lock.wait(left)
            }
            return !closed && written > at
        }
    }

    /** Up to [n] bytes of the already made part, from [offset]; null when not made yet or closed. */
    @Synchronized
    fun read(offset: Long, n: Int): ByteArray? {
        if (closed || offset >= size() || n <= 0) return null
        return runCatching {
            val r = raf ?: RandomAccessFile(file, "r").also { raf = it }
            r.seek(offset)
            val available = (size() - offset).coerceAtMost(n.toLong()).toInt()
            val out = ByteArray(available)
            val got = r.read(out)
            if (got <= 0) null else if (got == available) out else out.copyOf(got)
        }.getOrNull()
    }

    override fun close() {
        synchronized(lock) { if (closed) return; closed = true; lock.notifyAll() }
        runCatching { worker.interrupt() }
        runCatching { raf?.close() }; raf = null
        runCatching { file.delete() }
    }
}
