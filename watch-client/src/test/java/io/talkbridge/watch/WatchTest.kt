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
            override fun onSessionsChanged(connected: List<BridgeServer.Peer>) {}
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

    private fun key(a: Activity, label: String): TextView {
        val pad = a.findViewById<ViewGroup>(R.id.pad)
        return (1 until pad.childCount).map { pad.getChildAt(it) as TextView }.first { it.text.toString() == label }
    }
    private fun type(a: Activity, labels: String) = labels.split(' ').forEach { key(a, it).performClick() }
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
    private fun preview(a: Activity) = a.findViewById<TextView>(R.id.preview).text.toString().removeSuffix("|")

    /** 키가 겹치거나 틈이 없는지, 원 밖으로 글자가 나가지 않는지, 누를 만큼 큰지 확인한다. */
    private fun checkKeys(a: Activity, round: Boolean, tag: String) {
        val m = c.resources.displayMetrics
        shot(a, "$tag-5keypad", round)
        val pad = a.findViewById<ViewGroup>(R.id.pad)
        val keys = (1 until pad.childCount).map { pad.getChildAt(it) as TextView }
        assertEquals(16, keys.size)
        for ((i, k) in keys.withIndex()) {
            if (i % 4 != 3) assertEquals("가로 틈 없음", k.right, keys[i + 1].left)
            if (i < 12) assertEquals("세로 틈 없음", k.bottom, keys[i + 4].top)
            assertTrue("${k.text} 너비 ${k.width / m.density}dp", k.width / m.density >= 40)
            assertTrue("${k.text} 높이 ${k.height / m.density}dp", k.height / m.density >= 38)
            val tw = k.paint.measureText(k.text.toString()); val th = k.textSize
            assertTrue("${k.text} 글자가 키 안에", tw < k.width * 0.95f)
            if (round) for (sx in listOf(-1, 1)) for (sy in listOf(-1, 1)) {
                val x = (k.left + k.right) / 2f + sx * tw / 2 - m.widthPixels / 2f
                val y = (k.top + k.bottom) / 2f + sy * th / 2 - m.heightPixels / 2f
                assertTrue("${k.text} 글자가 원 안에", Math.hypot(x.toDouble(), y.toDouble()) <= m.widthPixels / 2.0)
            }
        }
        println("KEYS $tag 너비 ${keys.minOf { it.width } / m.density}~${keys.maxOf { it.width } / m.density}dp 높이 ${keys.minOf { it.height } / m.density}dp")
    }

    @Test fun keypadTypesSwitchesPagesAndReturnsText() {
        val k = Robolectric.buildActivity(KeypadActivity::class.java, Intent().putExtra(KeypadActivity.TEXT, "네 ")).setup()
        val a = k.get()
        type(a, "ㄱㅋ ㄱㅋ"); assertEquals("네 ㅋ", preview(a))
        type(a, "지움 ㅇㅁ ㅣ ㆍ ㄴㄹ"); idle(1000); type(a, "ㄴㄹ ㆍ ㆍ ㅣ ㅇㅁ")
        assertEquals("네 안녕", preview(a))
        type(a, "띄움 123 7 기호 ~ 한글 .?! .?!")
        assertEquals("네 안녕 7~?", preview(a))
        type(a, "전송")
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode)
        assertEquals("네 안녕 7~?", shadowOf(a).resultIntent.getStringExtra(KeypadActivity.TEXT))
        assertTrue(a.isFinishing)
    }

    @Test fun keypadKeepsDraftAndOffersSystemKeyboard() {
        fun run(act: (KeypadActivity) -> Unit) = Robolectric.buildActivity(KeypadActivity::class.java).setup().get().also(act).let { shadowOf(it) }
        run { type(it, "전송") }.let { assertFalse("빈 글은 보내지 않는다", it.resultIntent != null) }
        @Suppress("DEPRECATION")
        run { type(it, "ㅇㅁ ㅡ ㅇㅁ"); it.onBackPressed() }.let {
            assertEquals(KeypadActivity.RESULT_DRAFT, it.resultCode); assertEquals("응", it.resultIntent.getStringExtra(KeypadActivity.TEXT))
        }
        run { type(it, "ㅇㅁ 자판") }.let { assertEquals(KeypadActivity.RESULT_IME, it.resultCode) }
    }

    private fun chat() = Robolectric.buildActivity(ChatActivity::class.java, Intent().putExtra(ChatActivity.ROOM, "z").putExtra(ChatActivity.NAME, "민수"))

    /** 하단 두 버튼: 비율, 간격, 그리고 원형 화면에서 둥근 모서리까지 원 안에 들어오는지. */
    @Test fun chatButtonsFitEveryScreen() {
        for ((q, round) in listOf("w233dp-h233dp-round-xhdpi" to true, "w180dp-h180dp-round-hdpi" to true, "w240dp-h320dp-notround-xhdpi" to false, "w192dp-h192dp-notround-hdpi" to false)) {
            RuntimeEnvironment.setQualifiers(q)
            Hub.db.clear(); repeat(8) { Hub.db.insertIncoming(msg("z", "민수", "민수", "메시지 $it", 100L - it), true) }
            val ctl = chat().setup(); settle(); val a = ctl.get()
            shot(a, "footer-$q", round)
            val m = c.resources.displayMetrics
            val back = a.findViewById<View>(R.id.back); val reply = a.findViewById<View>(R.id.reply)
            fun at(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { (a.window.decorView as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
            val b = at(back); val r = at(reply)
            assertEquals("비율 4:6", 0.4, b.width().toDouble() / (b.width() + r.width()), 0.02)
            assertEquals("간격 6dp", 6f * m.density, (r.left - b.right).toFloat(), 1.5f)
            assertTrue("높이", b.height() >= 44 * m.density - 1); assertTrue("뒤로 너비 ${b.width() / m.density}dp", b.width() >= 48 * m.density)
            assertTrue("화면 안", b.left >= 0 && r.right <= m.widthPixels && b.bottom <= m.heightPixels)
            if (round) for ((x, inner) in listOf(b.left to 1, r.right to -1)) {
                // 알약 모양 버튼의 아래쪽 둥근 모서리에서 가장 바깥 점을 원과 비교한다.
                val rad = minOf(22 * m.density, b.height() / 2f); val c0 = m.widthPixels / 2.0
                val d = Math.hypot(x + inner * rad - c0, b.bottom - rad - c0) + rad
                assertTrue("$q 모서리가 원 안에 ($d <= $c0)", d <= c0)
            }
            ctl.pause()
        }
    }

    @Test fun backButtonAndHardwareBackDoTheSame() {
        fun run(back: (ChatActivity) -> Unit): Pair<Boolean, String?> {
            val a = chat().setup().get(); shadowOf(a).setIsTaskRoot(true); back(a)
            return a.isFinishing to shadowOf(a).nextStartedActivity?.component?.className
        }
        val button = run { it.findViewById<View>(R.id.back).performClick() }
        @Suppress("DEPRECATION") val hardware = run { it.onBackPressed() }
        assertEquals("알림에서 바로 열렸으면 목록을 연다", true to MainActivity::class.java.name, button)
        assertEquals(hardware, button)
        val a = chat().setup().get(); shadowOf(a).setIsTaskRoot(false); a.findViewById<View>(R.id.back).performClick()
        assertTrue(a.isFinishing); assertNull("목록이 뒤에 있으면 새로 열지 않는다", shadowOf(a).nextStartedActivity)
    }

    @Test fun updateButtonExplainsWhenPhoneIsAway() {
        val a = Robolectric.buildActivity(SetupActivity::class.java).setup().get(); settle()
        val b = { a.findViewById<ViewGroup>(R.id.more_options).let(::texts).first { "업데이트" in it || "휴대폰과 연결" in it } }
        assertTrue(b(), WatchUpdates.installed in b())
        WatchUpdates.next(a)
        await("실패 안내") { WatchUpdates.state.status == io.talkbridge.core.update.UpdateStatus.FAILED }
        settle(); assertTrue(b(), "연결되어 있지 않음" in b())
    }

    @Test fun apkProviderServesOnlyUpdateFiles() {
        val apk = File(ApkProvider.dir(c).apply { mkdirs() }, "m100-kakaobridge-watch-v9.0.0.apk").apply { writeText("apk") }
        val i = ApkProvider.installIntent(c, apk)
        assertEquals("content", i.data!!.scheme)
        assertEquals("apk", c.contentResolver.openInputStream(i.data!!)!!.reader().readText())
        for (p in listOf("..%2F..%2Fdatabases%2Ftalk.db", "missing.apk", "a/b.apk", "x.txt"))
            assertThrows(p, java.io.FileNotFoundException::class.java) { c.contentResolver.openInputStream(android.net.Uri.parse("content://${c.packageName}.update_files/$p")) }
    }

    /** Android 6 이하의 설치 관리자는 file:// 만 받고, 앱 전용 파일은 읽기를 열어 줘야 한다. */
    @org.robolectric.annotation.Config(sdk = [23]) @GraphicsMode(GraphicsMode.Mode.LEGACY)
    @Test fun oldAndroidGetsAReadableFile() {
        val apk = File(ApkProvider.dir(c).apply { mkdirs() }, "m100-kakaobridge-watch-v9.0.0.apk").apply { writeText("apk") }
        val i = ApkProvider.installIntent(c, apk)
        assertEquals("file", i.data!!.scheme)
        val perms = java.nio.file.Files.getPosixFilePermissions(apk.toPath())
        assertTrue(java.nio.file.attribute.PosixFilePermission.OTHERS_READ in perms)
    }

    @Test fun replyScreenOpensKeypadAndSendsItsText() {
        Hub.db.insertIncoming(msg("k", "민수", "민수", "어디야?", 5), true)
        val r = Robolectric.buildActivity(ReplyActivity::class.java, Intent().putExtra(ChatActivity.ROOM, "k").putExtra(ChatActivity.NAME, "민수")).setup().get()
        val open = { r.findViewById<View>(R.id.keyboard).performClick(); shadowOf(r).nextStartedActivityForResult.intent }
        val first = open()
        assertEquals(KeypadActivity::class.java.name, first.component!!.className)
        shadowOf(r).receiveResult(first, KeypadActivity.RESULT_DRAFT, Intent().putExtra(KeypadActivity.TEXT, "가는"))
        assertEquals("가는", r.findViewById<TextView>(R.id.input).text.toString()); assertFalse(r.isFinishing)
        val again = open()
        assertEquals("쓰던 글을 이어 쓴다", "가는", again.getStringExtra(KeypadActivity.TEXT))
        shadowOf(r).receiveResult(again, Activity.RESULT_OK, Intent().putExtra(KeypadActivity.TEXT, "가는 중"))
        settle()
        assertTrue(r.isFinishing)
        assertEquals("가는 중", Hub.db.messages("k").last().text)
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
            Robolectric.buildActivity(KeypadActivity::class.java).setup().let {
                val a = it.get(); checkKeys(a, round, tag)
                type(a, "ㅇㅁ ㅣ ㆍ ㄴㄹ"); idle(1000); type(a, "ㄴㄹ ㆍ ㆍ ㅣ ㅇㅁ")
                shot(a, "$tag-5keypad", round); type(a, "123"); shot(a, "$tag-6number", round); type(a, "기호"); shot(a, "$tag-7symbol", round); it.pause()
            }
            Robolectric.buildActivity(SetupActivity::class.java).setup().let { settle(); shot(it.get(), "$tag-4setup", round); it.pause() }
        }
    }
}
