package io.talkbridge.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.widget.Toast

/**
 * 카카오톡 없이 전체 경로를 확인하는 자체 시험.
 * 카톡과 같은 구조(MessagingStyle + RemoteInput)의 알림을 실제로 띄워 리스너가 줍게 한다.
 */
object SelfTest {
    private const val CHANNEL = "selftest"
    private const val KEY = "reply_message"

    fun build(c: Context, text: String, ts: Long): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(c, 7, Intent(c, ReplyReceiver::class.java), flags)
        val action = Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_stat), c.getString(R.string.reply), pi)
            .addRemoteInput(RemoteInput.Builder(KEY).setLabel(c.getString(R.string.reply)).build()).build()
        val sender = c.getString(R.string.selftest_sender)
        val style = if (Build.VERSION.SDK_INT >= 28)
            Notification.MessagingStyle(Person.Builder().setName("나").build()).addMessage(text, ts, Person.Builder().setName(sender).build())
        else @Suppress("DEPRECATION") Notification.MessagingStyle("나").addMessage(text, ts, sender)
        return Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_stat).setStyle(style).setContentTitle(sender)
            .setContentText(text).setLargeIcon(Icon.createWithResource(c, R.mipmap.ic_launcher)).setWhen(ts).addAction(action).build()
    }

    fun post(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.channel_selftest), NotificationManager.IMPORTANCE_LOW))
        val now = System.currentTimeMillis()
        nm.notify(77, build(c, c.getString(R.string.selftest_text, now / 1000 % 1000), now))
    }

    class ReplyReceiver : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val t = RemoteInput.getResultsFromIntent(i)?.getCharSequence(KEY) ?: return
            lastReply = t.toString()
            Toast.makeText(c, c.getString(R.string.selftest_reply, t), Toast.LENGTH_LONG).show()
            c.getSystemService(NotificationManager::class.java).cancel(77)
        }
    }
    @Volatile var lastReply: String? = null; private set
}
