package io.talkbridge.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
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

    fun show(c: Context, m: ChatMessage, silent: Boolean) {
        if (Hub.prefs.vibrate) vibrate(c)
        if (silent) return
        val open = Intent(c, ChatActivity::class.java).putExtra(ChatActivity.ROOM, m.room).putExtra(ChatActivity.NAME, m.roomName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val popup = Hub.prefs.popup
        val pi = PendingIntent.getActivity(c, m.room.hashCode(), Intent(open).putExtra(ChatActivity.POPUP, popup), PendingIntent.FLAG_UPDATE_CURRENT or IMMUTABLE)
        val n = builder(c, MESSAGE).setContentTitle(if (m.group) "${m.roomName} · ${m.sender}" else m.sender).setContentText(m.text)
            .setStyle(Notification.BigTextStyle().bigText(m.text)).setWhen(m.ts).setContentIntent(pi).setAutoCancel(true)
        if (popup) n.setFullScreenIntent(pi, true)
        manager(c).notify(m.room.hashCode(), n.build())
        // Android 9 이하는 서비스에서 화면을 바로 띄울 수 있다. 다른 화면을 쓰는 중이면 끼어들지 않는다.
        if (popup && Build.VERSION.SDK_INT < 29 && Hub.onChange == null) c.startActivity(open.putExtra(ChatActivity.POPUP, true))
    }

    fun cancel(c: Context, room: String) = manager(c).cancel(room.hashCode())

    private fun vibrate(c: Context) {
        val v = c.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        val pattern = longArrayOf(0, 120, 90, 160)
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        else @Suppress("DEPRECATION") v.vibrate(pattern, -1)
    }
}
