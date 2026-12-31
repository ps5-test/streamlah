package com.moviesstreaming.app

import com.moviesstreaming.AndroidCrashes

/**
 * The app's Application: with an error nothing caught kept from the very start of the
 * process, before the app's screen or anything of CloudStream's has run (see AndroidCrashes, StartTrouble).
 */
class MoviesStreamingApp : android.app.Application() {
    override fun onCreate() {
        AndroidCrashes.watch(this, runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty())
        // Movies Streaming Test watches the whole time it is shown (AndroidCrashes.watchOpen): a TV box that restarted while it was used.
        AndroidCrashes.watchOpen = packageName.endsWith(".test")
        AndroidCrashes.where = { com.moviesstreaming.NavHolder.nav?.let { n -> n.tab.name + n.stack.lastOrNull()?.let { " > " + ((it as? com.moviesstreaming.Screen.Setting)?.page?.name ?: it.javaClass.name.removePrefix("com.moviesstreaming.")) }.orEmpty() } }
        // The home screen's widgets drawn again as what they show changes (Widgets.kt).
        com.moviesstreaming.HomeWidgets.changed = { ContinueWidget.all(it) }
        com.moviesstreaming.HomeWidgets.musicChanged = { MusicWidget.all(it) }
        super.onCreate()
    }
    override fun onTrimMemory(level: Int) { AndroidCrashes.trimmed(level); super.onTrimMemory(level) }
}
