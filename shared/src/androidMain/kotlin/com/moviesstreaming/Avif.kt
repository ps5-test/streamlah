package com.moviesstreaming

import android.graphics.Bitmap

/**
 * JNI bridge for libslavif.so, whose native symbols are named for this package
 * (tools/avif-android/avif_jni.c: Java_com_moviesstreaming_Avif_*). The rest of the app lives in com.moviesstreaming.
 */
internal object Avif {
    init { System.loadLibrary("slavif") }
    /** The picture or sequence in [bytes], opened; 0 where it can't be read. */
    @JvmStatic external fun open(bytes: ByteArray): Long
    /** Its width, height and how many pictures it has. */
    @JvmStatic external fun info(h: Long): IntArray
    /** How long each picture shows, in ms. */
    @JvmStatic external fun durations(h: Long): IntArray
    /** Picture [i] made as large as [bitmap] (ARGB_8888), into it. */
    @JvmStatic external fun frame(h: Long, i: Int, bitmap: Bitmap): Boolean
    @JvmStatic external fun close(h: Long)
}
