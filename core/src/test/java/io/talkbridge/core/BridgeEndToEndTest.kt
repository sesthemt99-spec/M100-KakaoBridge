package io.talkbridge.core

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

/** 실제 소켓(loopback) 위에서 휴대폰 엔진과 워치 엔진을 붙여 검증한다. */
class BridgeEndToEndTest {
    private class MemStore : DeviceStore {
        val keys: MutableMap<String, ByteArray> = Collections.synchronizedMap(HashMap())
        override fun key(deviceId: String) = keys[deviceId]
        override fun save(deviceId: String, name: String, key: ByteArray) { keys[deviceId] = key }
    }

    private class Watch(val port: () -> Int, id: String = "watch-0001") : BridgeClient.State, BridgeClient.Listener {
        @Volatile override var key: ByteArray? = null
        @Volatile override var cursor = ""
        val messages = CopyOnWriteArrayList<ChatMessage>()
        val results = CopyOnWriteArrayList<Pair<String, ReplyResult>>()
        @Volatile var status = BridgeClient.Status.STOPPED
        @Volatile var detail = ""
        var client = make(id)
        private fun make(id: String) = BridgeClient(id, "M100", this, { listOf(TcpClientTransport { listOf("127.0.0.1" to port()) }) }, this)
        override fun onStatus(status: BridgeClient.Status, detail: String) { this.status = status; this.detail = detail }
        override fun onMessage(msg: ChatMessage) { messages += msg }
        override fun onReplyResult(rid: String, result: ReplyResult) { results += rid to result }
        val avatars = CopyOnWriteArrayList<Pair<String, ByteArray>>()
        @Volatile var slots: List<Slot>? = null
        override fun onSlots(slots: List<Slot>) { this.slots = slots }
        override fun onAvatar(id: String, jpeg: ByteArray) { avatars += id to jpeg }
    }

    private val store = MemStore()
    private var time = 0L
    private val pairing = PairingManager { time }
    private val replies = CopyOnWriteArrayList<Pair<String, String>>()
    private lateinit var tcp: TcpServerTransport
    private lateinit var server: BridgeServer
    private val watch = Watch({ tcp.boundPort })

    @Volatile private var slots = Slots().with(Slot(1, "가족방", enabled = true)).with(Slot(2, "꺼진 방"))
    private val slotCalls = CopyOnWriteArrayList<String>()
    @Volatile private var finish: ((ReplyResult) -> Unit)? = null
    private val photo = Crypto.random(5000)
    private fun newServer(port: Int = 0, handshakeMs: Long = 15_000, pairingMs: Long = 40_000) {
        tcp = TcpServerTransport(port)
        server = BridgeServer("phone-0001", "폰", store, pairing, listOf(tcp), object : BridgeServer.Listener {
            override fun onReply(room: String, text: String): ReplyResult {
                replies += room to text
                return if (room == "gone") ReplyResult("답장 창 없음") else ReplyResult.OK
            }
            override fun slots() = this@BridgeEndToEndTest.slots.enabled
            override fun onSlotSend(slot: Int, name: String, text: String, done: (ReplyResult) -> Unit) { slotCalls += "$slot|$name|$text"; finish = done }
            override fun avatar(id: String) = photo.takeIf { Avatar.id(it) == id }
            override fun onSessionsChanged(connected: List<BridgeServer.Peer>) {}
            override fun onTransportError(transport: String, message: String) = fail("$transport $message")
        }, handshakeMs, pairingMs)
        server.start()
    }

    @Before fun up() = newServer()
    @After fun down() { watch.client.stop(); server.stop() }

    private fun await(what: String, sec: Int = 10, cond: () -> Boolean) {
        val end = System.nanoTime() + sec * 1_000_000_000L
        while (!cond()) { if (System.nanoTime() > end) fail("시간 초과: $what (${watch.status} ${watch.detail})"); Thread.sleep(10) }
    }
    private fun msg(i: Int) = ChatMessage.of("room", "가족방", true, "엄마", "메시지 $i 😀", 1000L + i, true)
    private fun connect() {
        watch.client.pair(pairing.newCode())
        watch.client.start()
        await("연결") { watch.status == BridgeClient.Status.CONNECTED }
    }
    private fun rejectOf(block: () -> Unit): Reject =
        try { block(); throw AssertionError("거부되지 않았다") } catch (e: HandshakeException) { e.reason }

    @Test fun pairDeliverAndReply() {
        connect()
        server.publish(msg(1))
        await("수신") { watch.messages.size == 1 }
        assertEquals(msg(1), watch.messages[0])
        assertEquals(msg(1).id, watch.messages[0].id)
        watch.client.reply("r1", "room", "도착했어요")
        await("답장 결과") { watch.results.size == 1 }
        assertTrue(watch.results[0].second.ok)
        assertEquals(listOf("room" to "도착했어요"), replies.toList())
    }

    @Test fun onlyEnabledSlotsReachTheWatchAndChangesArePushed() {
        connect(); await("슬롯") { watch.slots != null }
        assertEquals(listOf(1 to "가족방"), watch.slots!!.map { it.number to it.name })
        slots = slots.with(Slot(2, "켠 방", enabled = true)); server.slotsChanged()
        await("변경") { watch.slots!!.size == 2 }
    }

    @Test fun slotSendRunsOnceEvenAcrossReconnect() {
        connect()
        watch.client.slotSend("s1", 1, "가족방", " 출발했어 "); await("요청") { slotCalls.size == 1 }
        server.disconnect("watch-0001")                       // 진행 중에 끊겨도
        await("재접속", 15) { watch.status == BridgeClient.Status.CONNECTED && server.connected().isNotEmpty() }
        Thread.sleep(300)
        assertEquals("다시 요청돼도 한 번만 실행", listOf("1|가족방|출발했어"), slotCalls.toList())
        finish!!(ReplyResult("방 제목이 다릅니다", "titleMismatch"))
        await("결과") { watch.results.size == 1 }
        assertEquals("titleMismatch", watch.results[0].second.code)
    }

    @Test fun avatarIsFetchedById() {
        connect()
        val m = ChatMessage.of("room", "방", false, "a", "x", 1, true, Avatar.id(photo))
        assertEquals("사진은 메시지 ID에 영향이 없다", ChatMessage.of("room", "방", false, "a", "x", 1, true).id, m.id)
        server.publish(m); await("수신") { watch.messages.size == 1 }
        assertEquals(Avatar.id(photo), watch.messages[0].avatar)
        watch.client.send(org.json.JSONObject().put("t", "avatar_get").put("id", "0".repeat(24)))
        watch.client.send(org.json.JSONObject().put("t", "avatar_get").put("id", m.avatar))
        await("사진") { watch.avatars.size == 1 }
        assertArrayEquals(photo, watch.avatars[0].second)
        assertEquals("잘못된 ID는 버린다", "", ChatMessage.fromJson(m.toJson(1).put("av", "../x")).avatar)
    }

    @Test fun badAddressDoesNotKillTheClient() {
        watch.key = Crypto.random(32)
        val c = BridgeClient("watch-0001", "M100", watch, { listOf(TcpClientTransport { listOf("127.0.0.1" to 99999) }) }, watch)
        c.start()
        await("오류 표시") { watch.status == BridgeClient.Status.OFFLINE }
        assertTrue(watch.detail, watch.detail.contains("올바르지"))
        c.stop()
    }

    @Test fun failedReplyIsReported() {
        connect()
        watch.client.reply("r1", "gone", "네")
        await("결과") { watch.results.size == 1 }
        assertEquals("답장 창 없음", watch.results[0].second.error)
    }

    @Test fun sameReplyIdIsSentOnlyOnce() {
        connect()
        watch.client.reply("same", "room", "네"); watch.client.reply("same", "room", "네")
        watch.client.reply("next", "room", "끝")
        await("결과") { watch.results.any { it.first == "next" } }
        assertEquals(2, replies.size)
    }

    @Test fun messagesMissedWhileOfflineArriveOnceInOrder() {
        connect()
        server.publish(msg(1)); await("1") { watch.messages.size == 1 }
        watch.client.stop()
        (2..5).forEach { server.publish(msg(it)) }
        val again = Watch({ tcp.boundPort }).also { it.key = watch.key; it.cursor = watch.cursor }
        again.client.start()
        await("밀린 메시지") { again.messages.size == 4 }
        assertEquals((2..5).map { msg(it).text }, again.messages.map { it.text })
        again.client.stop()
    }

    @Test fun reconnectsAfterPhoneRestartAndSendsQueuedReply() {
        connect()
        val port = tcp.boundPort
        server.stop()
        await("끊김 감지") { watch.status != BridgeClient.Status.CONNECTED }
        watch.client.reply("q", "room", "잠시만요")
        newServer(port)
        await("재접속 후 답장", 8) { watch.results.isNotEmpty() }
        assertTrue(watch.results[0].second.ok)
        server.publish(msg(9)); await("새 epoch 수신") { watch.messages.size == 1 }
    }

    @Test fun wrongCodeIsRejectedAndLocksAfterFiveTries() {
        val code = pairing.newCode()
        val wrong = code.map { if (it == '9') '0' else it + 1 }.joinToString("")
        repeat(5) { assertEquals(Reject.BAD_CODE, rejectOf { watch.client.pair(wrong) }) }
        assertEquals("5회 실패 후에는 맞는 토큰도 거부", Reject.PAIRING_CLOSED, rejectOf { watch.client.pair(code) })
        assertNull(watch.key); assertTrue(store.keys.isEmpty())
    }

    /** 증명을 보내기 전에 [delayMs] 만큼 계산하는 느린 워치. */
    private fun slowLink(delayMs: Long): FrameLink {
        val link = TcpClientTransport { listOf("127.0.0.1" to tcp.boundPort) }.connect()
        var sent = 0
        return object : FrameLink by link {
            override fun send(frame: ByteArray) { if (++sent == 2) Thread.sleep(delayMs); link.send(frame) }
        }
    }

    @Test fun slowWatchCanPairButSlowResumeIsDropped() {
        server.stop(); newServer(handshakeMs = 500, pairingMs = 20_000)
        val ch = Handshake.client(slowLink(1500), "watch-slow", "M100", pairing.newCode(), null)
        val key = Crypto.unhex(ch.receive().getString("key"))
        ch.close()
        assertThrows(IOException::class.java) { Handshake.client(slowLink(1500), "watch-slow", "M100", null, key) }
    }

    @Test fun pairingAlsoHasALimit() {
        server.stop(); newServer(handshakeMs = 500, pairingMs = 700)
        assertThrows(IOException::class.java) { Handshake.client(slowLink(3000), "watch-slow", "M100", pairing.newCode(), null) }
        assertTrue(store.keys.isEmpty())
    }

    @Test fun codeIsSingleUseAndExpires() {
        val code = pairing.newCode()
        watch.client.pair(code)
        assertEquals(Reject.PAIRING_CLOSED, rejectOf { Watch({ tcp.boundPort }, "watch-0002").client.pair(code) })
        val old = pairing.newCode()
        time += PairingManager.TTL_MS + 1
        assertEquals(Reject.PAIRING_CLOSED, rejectOf { watch.client.pair(old) })
    }

    @Test fun unknownDeviceAndWrongKeyAreRejected() {
        watch.key = Crypto.random(32); watch.client.start()
        await("거부") { watch.status == BridgeClient.Status.REJECTED }
        assertEquals("UNKNOWN_DEVICE", watch.detail)
        store.keys["watch-0001"] = Crypto.random(32)
        watch.client.poke()
        await("키 불일치") { watch.detail == "BAD_KEY" }
        assertNotNull("거부돼도 키는 지우지 않는다", watch.key)
    }

    @Test fun plainHttpAndBrowserOriginsAreRefused() {
        fun ask(extra: String, path: String = "/bridge/v1") = Socket("127.0.0.1", tcp.boundPort).use {
            it.getOutputStream().write(("GET $path HTTP/1.1\r\nHost: x\r\n$extra\r\n").toByteArray())
            it.getInputStream().bufferedReader().readLine()
        }
        val up = "Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
        assertTrue(ask("").contains("400"))
        assertTrue(ask(up + "Origin: http://evil.example\r\n").contains("400"))
        assertTrue(ask(up).contains("101"))
    }

    /** 링크 위의 바이트를 기록/변조할 수 있는 메모리 링크. */
    private class Pipe(val rx: java.util.concurrent.BlockingQueue<ByteArray>, val tx: java.util.concurrent.BlockingQueue<ByteArray>) : FrameLink {
        override val remote = "mem"
        val sent = CopyOnWriteArrayList<ByteArray>()
        override fun send(frame: ByteArray) { sent += frame; tx.put(frame) }
        override fun receive() = rx.poll(5, java.util.concurrent.TimeUnit.SECONDS) ?: throw IOException("timeout")
        override fun close() {}
    }

    @Test fun trafficIsEncryptedAndTamperOrReplayIsDetected() {
        val a = java.util.concurrent.LinkedBlockingQueue<ByteArray>(); val b = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val cl = Pipe(a, b); val sl = Pipe(b, a)
        val key = Crypto.random(32); store.keys["watch-0001"] = key
        var sc: SecureChannel? = null
        val t = kotlin.concurrent.thread { sc = Handshake.server(sl, "phone-0001", "폰", store, pairing).channel }
        val cc = Handshake.client(cl, "watch-0001", "M100", null, key); t.join()
        cc.send(org.json.JSONObject().put("x", "비밀이야기"))
        val frame = cl.sent.last()
        assertFalse(String(frame, Charsets.UTF_8).contains("비밀이야기"))
        assertEquals("비밀이야기", sc!!.receive().getString("x"))
        b.put(frame)
        assertThrows(IOException::class.java) { sc!!.receive() }                       // 재전송 공격
        cc.send(org.json.JSONObject().put("x", "2"))
        b.poll()!!.also { it[9] = (it[9].toInt() xor 1).toByte(); b.put(it) }
        assertThrows(IOException::class.java) { sc!!.receive() }                       // 변조
    }
}
