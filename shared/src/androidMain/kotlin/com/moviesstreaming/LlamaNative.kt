package com.moviesstreaming

/**
 * JNI bridge for the downloaded llama pack, whose native symbols are named for this package
 * (tools/llama/slllama.cpp: Java_com_moviesstreaming_LlamaNative_*). The rest of the app lives in com.moviesstreaming.
 */
internal object LlamaNative {
    @JvmStatic external fun run(dir: String, args: Array<String>): Int
    @JvmStatic external fun stop()
}
