package io.talkbridge.watch

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import io.talkbridge.core.BridgeClient
import io.talkbridge.core.BridgeServer
import io.talkbridge.core.ChatMessage
import io.talkbridge.core.DeviceStore
import io.talkbridge.core.PairingManager
import io.talkbridge.core.ReplyResult
import io.talkbridge.core.TcpServerTransport
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchTest {
    private val c: Context = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private fun msg(room: String, name: String, who: String, text: String, ago: Long, group: Boolean = false) =
        ChatMessage.of(room, name, group, who, text, now - ago * 1000, true)

    private fun settle() { repeat(3) { Hub.io.submit {}.get(); shadowOf(Looper.getMainLooper()).idle() } }
    private fun await(what: String, cond: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000L
        while (!cond()) { if (System.nanoTime() > end) fail("시간 초과: $what / ${Hub.status} ${Hub.detail}"); Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
    }
    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun dbIgnoresDuplicatesAndStaysBounded() {
        settle(); val db = Hub.db
        val m = msg("r", "민수", "민수", "안녕", 5)
        assertTrue(db.insertIncoming(m, false)); assertFalse(db.insertIncoming(m, false))
        assertEquals(1, db.conversations().single().unread)
        repeat(100) { db.insertIncoming(msg("r", "민수", "민수", "m$it", -it.toLong()), false) }
        repeat(40) { db.insertIncoming(msg("x$it", "방$it", "a", "t", it.toLong()), false) }
        assertEquals(MessageDb.PER_ROOM, db.messages("r").size)
        assertEquals("m99", db.messages("r").last().text)
        assertEquals(MessageDb.ROOMS, db.conversations().size)
    }

    @Test fun addressParsing() {
        assertEquals("10.0.0.2" to 47100, Hub.parseHost("10.0.0.2"))
        assertEquals("10.0.0.2" to 5000, Hub.parseHost("10.0.0.2:5000"))
        assertEquals("192.168.43.1", Hub.ipv4(1 shl 24 or (43 shl 16) or (168 shl 8) or 192))
    }

    /** 화면을 실제로 눌러서: 페어링 → 수신 → 대화 열기 → 프리셋 답장 → "보냄" 표시. */
    @Test fun fullFlowThroughTheUi() {
        val replies = CopyOnWriteArrayList<Pair<String, String>>()
        val keys = HashMap<String, ByteArray>()
        val pairing = PairingManager()
        val tcp = TcpServerTransport(0)
        val server = BridgeServer("phone-0001", "Galaxy", object : DeviceStore {
            override fun key(deviceId: String) = keys[deviceId]
            override fun save(deviceId: String, name: String, key: ByteArray) { keys[deviceId] = key }
        }, pairing, listOf(tcp), object : BridgeServer.Listener {
            override fun onReply(room: String, text: String): ReplyResult { replies += room to text; return ReplyResult.OK }
            override fun onSessionsChanged(connected: List<String>) {}
            override fun onTransportError(transport: String, message: String) {}
        })
        server.start()
        Robolectric.buildService(LinkService::class.java).create()

        val setup = Robolectric.buildActivity(SetupActivity::class.java).setup()
        setup.get().findViewById<TextView>(R.id.host).text = "127.0.0.1:${tcp.boundPort}"
        setup.get().findViewById<TextView>(R.id.code).text = pairing.newCode()
        setup.get().findViewById<View>(R.id.pair).performClick()
        await("연결") { Hub.status == BridgeClient.Status.CONNECTED }
        setup.pause().stop().destroy()

        server.publish(msg("r1", "민수", "민수", "어디쯤이야?", 3))
        await("수신") { Hub.db.conversations().size == 1 }
        val main = Robolectric.buildActivity(MainActivity::class.java).setup(); settle()
        assertTrue(texts(main.get().findViewById(R.id.list)).toString(), "어디쯤이야?" in texts(main.get().findViewById(R.id.list)))
        val list = main.get().findViewById<ListView>(R.id.list)
        list.performItemClick(list.getChildAt(1), 1, 0)
        val open = shadowOf(main.get()).nextStartedActivity
        assertEquals("r1", open.getStringExtra(ChatActivity.ROOM))
        main.pause()

        val reply = Robolectric.buildActivity(ReplyActivity::class.java, Intent(open).setClass(c, ReplyActivity::class.java)).setup()
        val preset = reply.get().findViewById<ViewGroup>(R.id.presets).getChildAt(2).findViewById<TextView>(R.id.button)
        assertEquals("도착했어요", preset.text.toString())
        preset.performClick(); preset.performClick()
        await("보냄 표시") { Hub.db.messages("r1").lastOrNull()?.status == 2 }
        assertEquals("두 번 눌러도 한 번만", listOf("r1" to "도착했어요"), replies.toList())
        assertTrue(reply.get().isFinishing)
        Hub.stopLink(); server.stop()
    }

    private fun shot(a: Activity, name: String, round: Boolean) {
        val v = a.window.decorView
        val m = c.resources.displayMetrics
        v.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, m.widthPixels, m.heightPixels)
        shadowOf(Looper.getMainLooper()).idle()
        val b = Bitmap.createBitmap(m.widthPixels, m.heightPixels, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        if (round) cv.clipPath(android.graphics.Path().apply { addOval(0f, 0f, b.width.toFloat(), b.height.toFloat(), android.graphics.Path.Direction.CW) })
        v.draw(cv)
        File("build/shots").mkdirs()
        File("build/shots/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun rendersOnEachScreenShape() {
        for ((tag, q, round) in listOf(
            Triple("rect480x640", "w240dp-h320dp-notround-xhdpi", false),
            Triple("round466", "w233dp-h233dp-round-xhdpi", true),
            Triple("square240", "w192dp-h192dp-notround-hdpi", false))) {
            RuntimeEnvironment.setQualifiers(q)
            Hub.db.clear()
            listOf(
                msg("a", "가족방", "엄마", "저녁에 몇 시쯤 들어오니? 찌개 끓여 놓을게", 300, true),
                msg("a", "가족방", "엄마", "올 때 두부 한 모만 사다 줘 🙂", 200, true),
                msg("a", "가족방", "아빠", "나도 7시쯤 도착", 100, true),
                msg("b", "김민수", "김민수", "회의실 앞이에요", 900),
                msg("d", "아주 긴 이름의 프로젝트 단체 대화방입니다", "이서연", "파일 확인 부탁드려요", 9000, true)
            ).forEach { Hub.db.insertIncoming(it, it.room == "d") }
            Hub.db.insertOutgoing("o1", "a", "잠시만요", now - 60_000); Hub.db.setResult("o1", null)
            Hub.db.insertOutgoing("o2", "a", "도착했어요", now - 1_000); Hub.db.setResult("o2", "답장 창 만료")
            val chat = Intent(c, ChatActivity::class.java).putExtra(ChatActivity.ROOM, "a").putExtra(ChatActivity.NAME, "가족방")
            Robolectric.buildActivity(MainActivity::class.java).setup().let { settle(); shot(it.get(), "$tag-1list", round); it.pause() }
            Robolectric.buildActivity(ChatActivity::class.java, chat).setup().let { settle(); shot(it.get(), "$tag-2chat", round); it.pause() }
            Robolectric.buildActivity(ReplyActivity::class.java, Intent(chat).setClass(c, ReplyActivity::class.java)).setup().let { settle(); shot(it.get(), "$tag-3reply", round); it.pause() }
            Robolectric.buildActivity(SetupActivity::class.java).setup().let { settle(); shot(it.get(), "$tag-4setup", round); it.pause() }
        }
    }
}
