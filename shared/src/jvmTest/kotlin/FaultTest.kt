package com.moviesstreaming

import kotlin.test.*

/** What stopped a computer's window: which page says so, and what its report holds. */
class FaultTest {
    /** A class of Movies Streaming's own gone (its files changed under it) is Updated, as Java names it either way; any other is Wrong. */
    @Test fun kinds() {
        assertEquals(FaultKind.Updated, faultKind(NoClassDefFoundError("com/moviesstreaming/ChristmasKt\$FairyLights\$1\$1")))
        assertEquals(FaultKind.Updated, faultKind(RuntimeException("drawing", ClassNotFoundException("com.moviesstreaming.ChristmasKt\$FairyLights\$1\$1"))))
        assertEquals(FaultKind.Wrong, faultKind(NoClassDefFoundError("org/jetbrains/skia/Image")))
        assertEquals(FaultKind.Wrong, faultKind(IllegalStateException("com.moviesstreaming. nothing missing")))
    }

    /** The version first, each error and its cause, the app's own lines only: none of Java's, Compose's or coroutines' notes. */
    @Test fun report() {
        val inner = IllegalArgumentException("bad").apply { stackTrace = arrayOf(StackTraceElement("com.moviesstreaming.Store", "rows", "Store.kt", 12), StackTraceElement("java.lang.Thread", "run", "Thread.java", 1)) }
        val e = IllegalStateException("Expected a list here", inner).apply {
            stackTrace = arrayOf(StackTraceElement("com.moviesstreaming.LibraryPage", "shelf", "LibraryPage.kt", 412), StackTraceElement("androidx.compose.runtime.Composer", "go", "Composer.kt", 9))
            addSuppressed(RuntimeException("DiagnosticCoroutineContextException"))
        }
        val r = faultReport(e, "Movies Streaming 1.3.0 · Mac OS X · aarch64").lines()
        assertEquals("Movies Streaming 1.3.0 · Mac OS X · aarch64", r[0])
        assertTrue(r[1].startsWith("java.lang.IllegalStateException: Expected a list here"), r[1])
        assertTrue(r.any { "LibraryPage.shelf(LibraryPage.kt:412)" in it })
        assertTrue(r.any { it.startsWith("Caused by: java.lang.IllegalArgumentException: bad") })
        assertTrue(r.any { "Store.rows(Store.kt:12)" in it })
        assertFalse(r.any { "androidx.compose" in it || "java.lang.Thread" in it || "Suppressed" in it || "Diagnostic" in it }, r.joinToString("\n"))
    }
}
