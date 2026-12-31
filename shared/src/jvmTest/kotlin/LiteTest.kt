package com.moviesstreaming

import kotlin.test.*

/** Movies Streaming TV ([Lite]): only films, anime and shorts shown, the person's choices untouched, its own APK. */
class LiteTest {
    @AfterTest fun off() { Lite.on = false }

    @Test fun showsOnlyVideosLeavingChoicesAsTheyAre() {
        val p = Prefs(media = Media.Manga, hiddenMedia = setOf(Media.Shorts))
        Lite.on = true
        assertEquals(listOf(Media.Films, Media.Anime), p.mediaShown())
        assertEquals(Media.Films, p.mediaNow)
        assertTrue(mediaChoices().none { it == Media.Manga || it == Media.Novels || it == Media.Music })
        // Nothing the person chose is changed, so nothing is synced away from the phones.
        assertEquals(Media.Manga, p.media); assertEquals(setOf(Media.Shorts), p.hiddenMedia)
        Lite.on = false
        assertTrue(Media.Manga in p.mediaShown())
    }

    @Test fun noMusicOrBrowserTab() {
        val p = Prefs(categories = false)
        assertTrue(Tab.Music in p.tabs(false))
        Lite.on = true
        assertTrue(Tab.Music !in p.tabs(false)); assertTrue(Tab.Browser !in p.tabs(false))
    }

    @Test fun eachAppTakesItsOwnApk() {
        val names = listOf("moviesstreaming-android-arm64-v8a-v1.5.0.apk", "moviesstreaming-android-armeabi-v7a-v1.5.0.apk",
            "moviesstreaming-android-tv-64bit-v1.5.0.apk", "moviesstreaming-android-tv-32bit-v1.5.0.apk", "Movies Streaming-1.5.0-mac.dmg")
        assertEquals("moviesstreaming-android-tv-32bit-v1.5.0.apk", updateApk(names, wide = false, tv = true))
        assertEquals("moviesstreaming-android-tv-64bit-v1.5.0.apk", updateApk(names, wide = true, tv = true))
        assertEquals("moviesstreaming-android-armeabi-v7a-v1.5.0.apk", updateApk(names, wide = false, tv = false))
        assertEquals("moviesstreaming-android-arm64-v8a-v1.5.0.apk", updateApk(names, wide = true, tv = false))
        // Apps up to 1.4.1 take the first APK with their chip's word in it, whatever the order: never Movies Streaming TV's.
        for (chip in listOf("arm64-v8a", "armeabi-v7a")) assertEquals(listOf("moviesstreaming-android-$chip-v1.5.0.apk"), names.filter { chip in it })
        // A release from before Movies Streaming TV: the phones' app, as before.
        assertEquals("moviesstreaming-android-armeabi-v7a-v1.5.0.apk", updateApk(names.filter { "-tv-" !in it }, wide = false, tv = true))
    }
}
