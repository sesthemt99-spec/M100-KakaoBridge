package io.talkbridge.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import io.talkbridge.core.DEFAULT_PORT

/** 서버 소켓과 Wi-Fi 무선을 유지하는 포그라운드 서비스 (유형: connectedDevice — Android 15 의 시간 제한이 없다). */
class BridgeService : Service() {
    private var wifiLock: WifiManager.WifiLock? = null
    private var nsd: NsdManager.RegistrationListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_service), NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(getString(R.string.service_running)).setContentIntent(open).setOngoing(true).build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(1, n)
        } catch (e: RuntimeException) {       // Android 12+ 백그라운드 시작 제한
            Log.w("TalkBridge", "foreground denied", e)
            stopSelf(); return
        }
        Bridge.startServer()
        if (Bridge.store.wifi) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "talkbridge").apply { setReferenceCounted(false); acquire() }
            advertise()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    private fun advertise() {
        val info = NsdServiceInfo().apply { serviceName = "TalkBridge"; serviceType = "_talkbridge._tcp"; port = DEFAULT_PORT }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { nsd = null }
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        try {
            getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, l); nsd = l
        } catch (e: RuntimeException) { Log.w("TalkBridge", "mDNS unavailable", e) }   // 워치에서 IP 를 직접 입력하면 된다
    }

    override fun onDestroy() {
        nsd?.let { try { getSystemService(NsdManager::class.java).unregisterService(it) } catch (_: RuntimeException) {} }
        wifiLock?.let { if (it.isHeld) it.release() }
        Bridge.stopServer()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "service"

        fun start(c: Context) {
            try { c.startForegroundService(Intent(c, BridgeService::class.java)) }
            catch (e: IllegalStateException) {
                // 배터리 최적화에서 제외하면 백그라운드에서도 시작할 수 있다. 그 전에는 앱을 한 번 열어야 한다.
                Log.w("TalkBridge", "cannot start from background", e)
            }
        }
        fun stop(c: Context) { c.stopService(Intent(c, BridgeService::class.java)) }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Bridge.store.enabled) BridgeService.start(context)
    }
}
