package io.talkbridge.watch

import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock

/** 휴대폰과의 연결을 유지하는 포그라운드 서비스. 5분마다 알람으로 깨어 연결을 점검한다. */
class LinkService : Service() {
    private lateinit var brief: PowerManager.WakeLock
    private lateinit var always: PowerManager.WakeLock
    private var wifiLock: WifiManager.WifiLock? = null
    private val nudge = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = Hub.poke()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(1, notification())
        instance = this
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        brief = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "talkbridge:rx").apply { setReferenceCounted(false) }
        always = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "talkbridge:always").apply { setReferenceCounted(false) }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL, "talkbridge")?.apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        registerReceiver(nudge, IntentFilter().apply {
            addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            addAction(Intent.ACTION_SCREEN_ON)
        })
        applyPrefs()
        Hub.startLink()
        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + CHECK_MS, CHECK_MS, alarmIntent())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CHECK) { holdCpu(); Hub.poke() }
        applyPrefs()
        return START_STICKY
    }

    private fun applyPrefs() {
        if (Hub.prefs.stayAwake) { if (!always.isHeld) @Suppress("WakelockTimeout") always.acquire() }
        else if (always.isHeld) always.release()
        wifiLock?.let {
            val want = Hub.prefs.mode != LinkMode.BLUETOOTH
            if (want && !it.isHeld) it.acquire() else if (!want && it.isHeld) it.release()
        }
    }

    fun holdCpu() = brief.acquire(8_000)

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), Notifier.IMMUTABLE)
        return Notifier.builder(this, Notifier.SERVICE).setContentTitle(getString(R.string.app_name))
            .setContentText(Hub.statusText(this)).setContentIntent(open).setOngoing(true).build()
    }
    fun updateNotification() { Notifier.manager(this).notify(1, notification()) }

    private fun alarmIntent() = PendingIntent.getBroadcast(this, 0, Intent(this, WakeReceiver::class.java).setAction(ACTION_CHECK), Notifier.IMMUTABLE)

    override fun onDestroy() {
        instance = null
        (getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(alarmIntent())
        unregisterReceiver(nudge)
        Hub.stopLink()
        if (always.isHeld) always.release()
        if (brief.isHeld) brief.release()
        wifiLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_CHECK = "io.talkbridge.watch.CHECK"
        private const val CHECK_MS = 5 * 60_000L
        @Volatile var instance: LinkService? = null; private set

        fun start(c: Context, action: String? = null) {
            val i = Intent(c, LinkService::class.java).setAction(action)
            try { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) }
            catch (_: IllegalStateException) {}     // Android 12+ 백그라운드 시작 제한: 다음에 앱을 열 때 시작된다
        }
    }
}

/** 부팅, 앱 업데이트, 주기 점검 알람. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> LinkService.start(context)
            LinkService.ACTION_CHECK -> LinkService.start(context, LinkService.ACTION_CHECK)
        }
    }
}
