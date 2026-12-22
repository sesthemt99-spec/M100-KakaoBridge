package io.talkbridge.core

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 워치 쪽 엔진. 연결 유지, 재접속, 동기화, 답장 재전송을 맡는다. */
class BridgeClient(
    private val deviceId: String,
    private val deviceName: String,
    private val state: State,
    /** 재접속할 때마다 다시 불러 최신 주소/설정을 반영한다. */
    private val transports: () -> List<ClientTransport>,
    private val listener: Listener,
    /** 휴대폰에 알려 줄 이 앱의 버전. */
    private val appVersion: String = ""
) {
    interface State {
        var key: ByteArray?
        /** 마지막으로 받은 위치 "epoch:seq". */
        var cursor: String
    }

    enum class Status { STOPPED, NOT_PAIRED, CONNECTING, CONNECTED, OFFLINE, REJECTED }

    interface Listener {
        fun onStatus(status: Status, detail: String)
        /** 저장이 끝난 뒤 반환해야 한다. 반환하면 받은 위치가 전진한다. */
        fun onMessage(msg: ChatMessage)
        fun onReplyResult(rid: String, result: ReplyResult)
        fun onUpdateMessage(msg: JSONObject) {}
        /** 휴대폰에서 켜 둔 선톡 방 전체. 바뀔 때마다 온다. */
        fun onSlots(slots: List<Slot>) {}
        fun onAvatar(id: String, jpeg: ByteArray) {}
    }

    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "bridge-timer").apply { isDaemon = true } }
    private val wake = Object()
    private var kicked = false
    @Volatile private var running = false
    @Volatile private var channel: SecureChannel? = null
    @Volatile private var opening: FrameLink? = null
    @Volatile private var lastRx = 0L
    @Volatile private var outbox: LinkedBlockingQueue<JSONObject>? = null
    private val pending = LinkedHashMap<String, JSONObject>()
    var status = Status.STOPPED; private set
    var detail = ""; private set

    fun start() {
        if (running) return
        running = true
        thread(name = "bridge-client", isDaemon = true) { loop() }
        timer.scheduleWithFixedDelay({ if (channel != null) poke() }, PING_SEC, PING_SEC, TimeUnit.SECONDS)
    }

    fun stop() {
        running = false
        timer.shutdownNow()
        dropLink()
        kick()
        set(Status.STOPPED, "")
    }

    /** 연결 중이면 살아 있는지 확인하고, 아니면 지금 바로 재접속한다. (알람, 화면 켜짐, 네트워크 변경 때) */
    fun poke() {
        val ch = channel
        if (ch == null) { kick(); return }
        val sent = System.nanoTime()
        outbox?.offer(JSONObject().put("t", "ping"))
        schedule(PONG_SEC) { if (channel === ch && lastRx < sent) close(ch) }
    }

    /** 설정이 바뀌었을 때 연결을 다시 맺는다. */
    fun reconnect() { dropLink(); kick() }

    /** 토큰으로 한 번 연결해 기기 키를 받아 저장한다. 블로킹. 실패하면 IOException. */
    fun pair(code: String) {
        dropLink()
        var last: IOException = IOException("연결할 방법이 설정되지 않았습니다")
        for (t in transports()) {
            try {
                val link = t.connect()
                try {
                    withDeadline(link, PairingManager.HANDSHAKE_SEC) {
                        val ch = Handshake.client(link, deviceId, deviceName, code, null)
                        val o = ch.receive()
                        if (o.optString("t") != "paired") throw IOException("unexpected message")
                        state.key = Crypto.unhex(o.getString("key"))
                        state.cursor = ""
                    }
                } finally { closeLink(link) }
                kick()
                return
            } catch (e: HandshakeException) { throw e
            } catch (e: IOException) { last = e }
        }
        throw last
    }

    /** 연결이 끊겨 있으면 [REPLY_TIMEOUT_SEC] 안에 다시 붙을 때 보낸다. 결과는 onReplyResult 로 한 번 온다. */
    fun reply(rid: String, room: String, text: String) =
        request(rid, JSONObject().put("t", "reply").put("rid", rid).put("room", room).put("x", text))

    /** 고정 방 선톡. [name] 은 워치에 보인 이름이며, 휴대폰의 설정과 다르면 거절된다. */
    fun slotSend(rid: String, slot: Int, name: String, text: String) =
        request(rid, JSONObject().put("t", "slot_send").put("rid", rid).put("slot", slot).put("name", name).put("x", text))

    private fun request(rid: String, o: JSONObject) {
        synchronized(pending) { pending[rid] = o; outbox?.offer(o) }
        if (!schedule(REPLY_TIMEOUT_SEC) {
                if (synchronized(pending) { pending.remove(rid) } != null)
                    listener.onReplyResult(rid, ReplyResult("응답 없음 — 카톡에서 확인하세요", "timeout"))
            }) listener.onReplyResult(rid, ReplyResult("연결 서비스가 꺼져 있습니다"))
        if (channel == null) kick()
    }

    /** 연결돼 있을 때만 보낸다. */
    fun send(o: JSONObject): Boolean = outbox?.offer(o) ?: false

    private fun loop() {
        var failures = 0
        while (running) {
            val key = state.key
            if (key == null) {
                set(Status.NOT_PAIRED, ""); waitFor(Long.MAX_VALUE / 4); continue
            }
            var rejected: Reject? = null
            var error = ""
            for (t in transports()) {
                if (!running) return
                set(Status.CONNECTING, t.name)
                try {
                    val link = t.connect()
                    opening = link
                    session(link, t.name, key) { failures = 0 }
                } catch (e: HandshakeException) {
                    rejected = e.reason
                    error = e.reason.name
                } catch (e: IOException) {
                    error = "${t.name}: ${e.message ?: "연결 실패"}"
                } catch (e: JSONException) {
                    error = "${t.name}: 잘못된 응답"
                } catch (e: RuntimeException) {           // 펌웨어별 예외로 연결 스레드가 죽지 않게 한다
                    error = "${t.name}: ${e.javaClass.simpleName}"
                } finally { opening = null }
                if (failures == 0 && error.isEmpty()) break
            }
            if (!running) return
            // 거부 응답은 인증되지 않은 평문이므로 저장된 키는 지우지 않고 천천히 재시도만 한다.
            if (rejected != null) set(Status.REJECTED, rejected.name) else set(Status.OFFLINE, error)
            val kicked = waitFor(if (rejected != null) 60_000L else BACKOFF[minOf(failures, BACKOFF.size - 1)] * 1000L)
            failures = if (kicked) 0 else failures + 1   // 외부에서 깨우면 대기 간격도 처음부터
        }
    }

    /** 끊길 때까지 돌아오지 않는다. 끊기면 IOException. */
    private fun session(link: FrameLink, via: String, key: ByteArray, onUp: () -> Unit) {
        var writer: Thread? = null
        try {
            val ch = withDeadline(link, HANDSHAKE_SEC) { Handshake.client(link, deviceId, deviceName, null, key) }
            val q = LinkedBlockingQueue<JSONObject>()
            q.offer(JSONObject().put("t", "sync").put("epoch", state.cursor.substringBefore(':', ""))
                .put("seq", state.cursor.substringAfter(':', "0").toLongOrNull() ?: 0L)
                .put("vn", appVersion))
            writer = thread(name = "bridge-tx", isDaemon = true) {
                try { while (true) ch.send(q.take()) } catch (_: InterruptedException) {} catch (_: IOException) { close(ch) }
            }
            synchronized(pending) { pending.values.forEach { q.offer(it) }; outbox = q }
            channel = ch
            if (!running) return
            onUp()
            set(Status.CONNECTED, "$via · ${ch.peerName}")
            var epoch = state.cursor.substringBefore(':', "")
            while (true) {
                val o = ch.receive()
                lastRx = System.nanoTime()
                when (o.getString("t")) {
                    "epoch" -> epoch = o.getString("epoch")
                    "slots" -> o.optJSONArray("list")?.let { a ->
                        listener.onSlots((0 until a.length()).mapNotNull { a.optJSONObject(it) }
                            .map { Slot(it.optInt("n"), it.optString("name"), enabled = true) }
                            .filter { it.number in 1..Slots.MAX && it.name.isNotEmpty() }.distinctBy { it.number })
                    }
                    "avatar" -> try { listener.onAvatar(o.getString("id"), Crypto.unhex(o.getString("d"))) } catch (_: IllegalArgumentException) {}
                    "update_info", "update_data" -> listener.onUpdateMessage(o)
                    "msg" -> {
                        listener.onMessage(ChatMessage.fromJson(o))
                        state.cursor = "$epoch:${o.getLong("seq")}"
                    }
                    "rr" -> {
                        val rid = o.getString("rid")
                        if (synchronized(pending) { pending.remove(rid) } != null)
                            listener.onReplyResult(rid, if (o.getBoolean("ok")) ReplyResult.OK else ReplyResult(o.optString("err"), o.optString("code")))
                    }
                }
            }
        } finally {
            channel = null
            synchronized(pending) { outbox = null }
            writer?.interrupt()
            closeLink(link)
        }
    }

    private inline fun <T> withDeadline(link: FrameLink, sec: Long, block: () -> T): T {
        var f: ScheduledFuture<*>? = null
        try {
            f = timer.schedule({ closeLink(link) }, sec, TimeUnit.SECONDS)
            return block()
        } catch (e: java.util.concurrent.RejectedExecutionException) { throw IOException("stopped")
        } finally { f?.cancel(false) }
    }

    private fun schedule(sec: Long, task: () -> Unit): Boolean = try {
        timer.schedule(task, sec, TimeUnit.SECONDS); true
    } catch (_: java.util.concurrent.RejectedExecutionException) { false }

    private fun set(s: Status, d: String) {
        if (s == status && d == detail) return
        status = s; detail = d
        listener.onStatus(s, d)
    }

    private fun kick() = synchronized(wake) { kicked = true; wake.notifyAll() }
    private fun waitFor(ms: Long): Boolean = synchronized(wake) {
        if (!kicked && running) wake.wait(ms)
        kicked.also { kicked = false }
    }

    private fun dropLink() { channel?.let { close(it) }; opening?.let { closeLink(it) } }
    private fun close(c: SecureChannel) { try { c.close() } catch (_: IOException) {} }
    private fun closeLink(l: FrameLink) { try { l.close() } catch (_: IOException) {} }

    companion object {
        private val BACKOFF = longArrayOf(2, 5, 10, 20, 40, 60)
        private const val PING_SEC = 45L
        private const val PONG_SEC = 15L
        private const val HANDSHAKE_SEC = 15L
        const val REPLY_TIMEOUT_SEC = 60L
    }
}
