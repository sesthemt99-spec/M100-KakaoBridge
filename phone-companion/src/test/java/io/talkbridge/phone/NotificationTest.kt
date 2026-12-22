package io.talkbridge.phone

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.os.Process
import android.service.notification.StatusBarNotification
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** 카톡 알림에서 관찰되는 형태를 흉내 낸 알림으로 추출과 답장 발송을 확인한다. */
@RunWith(RobolectricTestRunner::class)
class NotificationTest {
    private val c: Context = RuntimeEnvironment.getApplication()

    private fun sbn(n: Notification, tag: String? = "chat-1", id: Int = 2) =
        StatusBarNotification(NotificationParser.KAKAO, NotificationParser.KAKAO, id, tag, 10_000, 0, 0, n, Process.myUserHandle(), 5_000L)

    private fun pending(action: String) = PendingIntent.getBroadcast(c, 0, Intent(action), 0)
    private fun action(title: String, act: String, input: Boolean) = Notification.Action.Builder(null, title, pending(act))
        .apply { if (input) addRemoteInput(RemoteInput.Builder("reply_message").build()) }.build()
    private fun base() = Notification.Builder(c, "x").setSmallIcon(android.R.drawable.ic_dialog_info)
        .addAction(action("읽음", "read", false)).addAction(action("답장", "reply", true))

    @Test fun oneToOneWithoutMessagingStyle() {
        val p = NotificationParser.parse(sbn(base().setContentTitle("민수").setContentText("어디야?").setWhen(1234).build()))!!
        val m = p.messages.single()
        assertEquals(listOf("민수", "민수", "어디야?", 1234L, false), listOf(m.roomName, m.sender, m.text, m.ts, m.group))
        assertEquals("답장", p.reply!!.title)
    }

    @Test fun groupRoomNameComesFromSubText() {
        val m = NotificationParser.parse(sbn(base().setContentTitle("엄마").setContentText("밥 먹자").setSubText("가족방").setWhen(1).build()))!!.messages.single()
        assertEquals(listOf("가족방", "엄마", true), listOf(m.roomName, m.sender, m.group))
    }

    @Test fun messagingStyleSkipsMyOwnMessages() {
        val mom = Person.Builder().setName("엄마").build()
        val st = Notification.MessagingStyle(Person.Builder().setName("나").build()).setConversationTitle("가족방").setGroupConversation(true)
            .addMessage("첫째", 100, mom).addMessage("내 답장", 200, null as Person?).addMessage("둘째", 300, mom)
        val p = NotificationParser.parse(sbn(base().setStyle(st).build()))!!
        assertEquals(listOf("첫째" to 100L, "둘째" to 300L), p.messages.map { it.text to it.ts })
        assertTrue(p.messages.all { it.sender == "엄마" && it.roomName == "가족방" && it.exactTime })
    }

    @Test fun summariesAndOngoingAreIgnored() {
        assertNull(NotificationParser.parse(sbn(base().setContentTitle("a").setContentText("b").setGroup("g").setGroupSummary(true).build())))
        assertNull(NotificationParser.parse(sbn(base().setContentTitle("통화 중").setContentText("b").setOngoing(true).build())))
        assertNull(NotificationParser.parse(sbn(base().setContentTitle("a").build())))
    }

    @Test fun roomKeyIsStablePerRoom() {
        fun key(title: String, tag: String) = NotificationParser.parse(sbn(base().setContentTitle(title).setContentText("x").build(), tag))!!.room
        assertEquals(key("민수", "chat-1"), key("민수", "chat-1"))
        assertNotEquals(key("민수", "chat-1"), key("민수", "chat-2"))
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Test fun replyTextReachesTheAppThroughRemoteInput() {
        var got: CharSequence? = null
        c.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { got = RemoteInput.getResultsFromIntent(i)?.getCharSequence("reply_message") }
        }, IntentFilter("reply"))
        val p = NotificationParser.parse(sbn(base().setContentTitle("민수").setContentText("x").build()))!!
        val reg = ReplyRegistry(c)
        assertFalse("액션을 모르면 실패를 알린다", reg.send(p.room, "네").ok)
        reg.remember(p.room, p.roomName, p.reply!!)
        assertTrue(reg.send(p.room, "도착했어요").ok)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("도착했어요", got.toString())
        assertTrue("보낸 뒤에도 세션이 남아 연속 답장이 된다", reg.send(p.room, "문 열어줘").ok)
        shadowOf(Looper.getMainLooper()).idle(); assertEquals("문 열어줘", got.toString())
        assertTrue(reg.sendByName("민수", "네")!!.ok); assertNull(reg.sendByName("민수2", "네"))
        assertEquals("noSession", reg.send("다른 방", "네").code)
        p.reply!!.actionIntent.cancel()
        assertEquals("취소된 답장 창은 실패로 알린다", "sessionClosed", reg.send(p.room, "네").code)
        assertEquals("다음 알림 전까지 계속", "sessionClosed", reg.send(p.room, "네").code); assertNull(reg.sendByName("민수", "네"))
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun profilePhotoIsShrunkForTheWatch() {
        val big = android.graphics.Bitmap.createBitmap(640, 480, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }
        val m = NotificationParser.parse(sbn(base().setContentTitle("민수").setContentText("x").setLargeIcon(big).build()))!!.messages.single()
        val store = Avatars(c); val id = store.remember(m.icon)
        val jpeg = store.get(id)!!
        assertTrue("${jpeg.size}", jpeg.size in 1..io.talkbridge.core.Avatar.MAX_BYTES)
        val b = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(112 to 112, b.width to b.height); assertEquals(204f, (b.getPixel(0, 56) and 255).toFloat(), 6f)
        assertEquals("사진이 없으면 빈 ID", "", store.remember(null)); assertNull(store.get("0"))
    }

    @Test fun selfTestNotificationHasTheSameShape() {
        val p = NotificationParser.parse(sbn(SelfTest.build(c, "안녕", 42)))!!
        assertEquals("안녕" to 42L, p.messages.single().let { it.text to it.ts })
        assertNotNull(p.reply)
    }
}
