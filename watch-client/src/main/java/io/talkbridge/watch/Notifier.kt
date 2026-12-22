package io.talkbridge.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import io.talkbridge.core.ChatMessage

object Notifier {
    const val SERVICE = "service"
    private const val MESSAGE = "message"
    val IMMUTABLE = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0

    fun manager(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun builder(c: Context, channel: String): Notification.Builder {
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) {
            val service = channel == SERVICE
            manager(c).createNotificationChannel(NotificationChannel(
                channel, c.getString(if (service) R.string.channel_service else R.string.channel_message),
                if (service) NotificationManager.IMPORTANCE_MIN else NotificationManager.IMPORTANCE_HIGH
            ).apply { enableVibration(false); setSound(null, null) })     // 진동은 아래에서 직접 울린다
            Notification.Builder(c, channel)
        } else Notification.Builder(c).setPriority(if (channel == SERVICE) Notification.PRIORITY_MIN else Notification.PRIORITY_HIGH)
        return b.setSmallIcon(R.drawable.ic_stat)
    }

    val policy = AlertPolicy()
    private var screen: PowerManager.WakeLock? = null

    fun show(c: Context, m: ChatMessage, silent: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val popup = Hub.prefs.popup && !silent
        if (Hub.prefs.vibrate && policy.vibrate(now)) vibrate(c, strong = popup)
        if (silent) return
        val open = PendingIntent.getActivity(c, m.room.hashCode(),
            Intent(c, ChatActivity::class.java).putExtra(ChatActivity.ROOM, m.room).putExtra(ChatActivity.NAME, m.roomName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_UPDATE_CURRENT or IMMUTABLE)
        val n = builder(c, MESSAGE).setContentTitle(if (m.group) "${m.roomName} · ${m.sender}" else m.sender).setContentText(m.text)
            .setStyle(Notification.BigTextStyle().bigText(m.text)).setWhen(m.ts).setContentIntent(open).setAutoCancel(true)
        val show = Intent(c, PopupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        // 앱의 다른 화면을 쓰는 중이면 끼어들지 않는다. 팝업이 이미 떠 있으면 그 화면을 갱신한다.
        val raise = popup && (Hub.onChange == null || PopupActivity.current != null) && policy.wake(now)
        val direct = raise && canStartFromBackground(c)
        if (raise && !direct) n.setFullScreenIntent(PendingIntent.getActivity(c, 0, show, PendingIntent.FLAG_UPDATE_CURRENT or IMMUTABLE), true)
        manager(c).notify(m.room.hashCode(), n.build())
        if (raise) {
            wakeScreen(c)
            if (direct) try { c.startActivity(show) } catch (_: RuntimeException) {}      // 일부 펌웨어의 자체 차단. 알림은 남는다
        }
    }

    /** Android 10 부터는 "다른 앱 위에 표시" 권한이 있어야 서비스에서 화면을 바로 띄울 수 있다. */
    fun canStartFromBackground(c: Context) = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(c)

    /** 꺼진 화면을 켠다. 시간이 지나면 저절로 풀리고, 팝업이 닫히면 바로 푼다. */
    @Synchronized private fun wakeScreen(c: Context) {
        val lock = screen ?: (c.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager).run {
            @Suppress("DEPRECATION")
            newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "talkbridge:popup")
        }.apply { setReferenceCounted(false) }.also { screen = it }
        lock.acquire(AlertPolicy.SCREEN_MS)
    }

    @Synchronized fun releaseScreen() { screen?.let { if (it.isHeld) it.release() } }

    fun cancel(c: Context, room: String) = manager(c).cancel(room.hashCode())

    private fun vibrate(c: Context, strong: Boolean) {
        val v = c.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        val pattern = if (strong) longArrayOf(0, 300, 120, 300, 120, 500) else longArrayOf(0, 120, 90, 160)
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        else @Suppress("DEPRECATION") v.vibrate(pattern, -1)
    }
}
