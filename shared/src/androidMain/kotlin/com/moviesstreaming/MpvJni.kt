package com.moviesstreaming

import android.view.Surface

/**
 * JNI bridge for the downloaded mpv pack, whose native symbols are named for this package
 * (tools/mpv-android/slmpv.c: Java_com_moviesstreaming_MpvJni_*). The rest of the app lives in com.moviesstreaming.
 */
internal object MpvJni {
    @JvmStatic external fun create(): Long
    @JvmStatic external fun initialize(h: Long): Int
    @JvmStatic external fun destroy(h: Long)
    @JvmStatic external fun option(h: Long, name: String, value: String): Int
    @JvmStatic external fun set(h: Long, name: String, value: String): Int
    @JvmStatic external fun get(h: Long, name: String): String?
    @JvmStatic external fun command(h: Long, args: Array<String>): Int
    @JvmStatic external fun observe(h: Long, name: String): Int
    @JvmStatic external fun wakeup(h: Long)
    @JvmStatic external fun hookAdd(h: Long, name: String, priority: Int): Int
    @JvmStatic external fun hookContinue(h: Long, id: Long): Int
    @JvmStatic external fun waitEvent(h: Long, timeout: Double, nums: LongArray, text: Array<String?>): Int
    @JvmStatic external fun ref(surface: Surface): Long
    @JvmStatic external fun wid(h: Long, ref: Long): Int
    @JvmStatic external fun forget(ref: Long)
    @JvmStatic external fun setAsync(h: Long, name: String, value: String): Int
}
