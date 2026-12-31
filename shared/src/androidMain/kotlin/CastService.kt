package com.moviesstreaming

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/** Keeps the app alive, connected to Wi-Fi and able to reach the TV while a cast is on, even in the background or with the screen off. */
class CastService : Service() {
    companion object {
        @Volatile private var wanted = false
        fun keep(context: Context, on: Boolean) {
            if (on == wanted) return
            wanted = on
            val i = Intent(context, CastService::class.java)
            if (on) runCatching { if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i) }.onFailure { wanted = false }
            else runCatching { context.stopService(i) }
        }
    }
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var multi: WifiManager.MulticastLock? = null

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent?.action == "stop") { wanted = false; end(); return START_NOT_STICKY }
        if (!wanted) { end(); return START_NOT_STICKY }
        val n = note()
        val shown = runCatching { if (Build.VERSION.SDK_INT >= 29) startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(8, n) }
        if (shown.isFailure) { end(); return START_NOT_STICKY }
        if (wake == null) wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "moviesstreaming:cast").apply { setReferenceCounted(false); acquire() }
        val wm = getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wm != null) {
            if (wifi == null) wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "moviesstreaming:cast").apply { setReferenceCounted(false) }
            if (wifi?.isHeld == false) runCatching { wifi?.acquire() }
            if (multi == null) multi = wm.createMulticastLock("moviesstreaming:cast-look").apply { setReferenceCounted(false) }
            if (multi?.isHeld == false) runCatching { multi?.acquire() }
        }
        return START_STICKY
    }
    private fun note(): Notification {
        val m = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) m.createNotificationChannel(NotificationChannel("cast", tr("Casting"), NotificationManager.IMPORTANCE_LOW))
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        @Suppress("DEPRECATION") val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "cast") else Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle(tr("Casting to your TV")).setContentText(tr("Movies Streaming is keeping the connection to your TV")).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).build()
    }
    private fun end() {
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }
    override fun onTimeout(startId: Int, fgsType: Int) = end()
    override fun onDestroy() {
        runCatching { wake?.release() }; wake = null
        runCatching { wifi?.release() }; wifi = null
        runCatching { multi?.release() }; multi = null
        super.onDestroy()
    }
}
