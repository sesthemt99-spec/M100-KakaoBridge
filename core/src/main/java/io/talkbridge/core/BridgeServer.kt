package io.talkbridge.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 휴대폰 쪽 엔진. Android 에 의존하지 않아서 JVM 에서 그대로 테스트한다. */
class BridgeServer(
    private val serverId: String,
    private val serverName: String,
    private val store: DeviceStore,
    private val pairing: PairingManager,
    private val transports: List<ServerTransport>,
    private val listener: Listener,
    private val handshakeMs: Long = HANDSHAKE_MS,
    private val pairingMs: Long = PairingManager.HANDSHAKE_SEC * 1000
) {
    interface Listener {
        /** 실제 답장 발송. 같은 rid 로 두 번 불리지 않는다. */
        fun onReply(room: String, text: String): ReplyResult
        fun onSessionsChanged(connected: List<Peer>)
        /** 워치에 보여 줄, 켜져 있는 선톡 방. */
        fun slots(): List<Slot> = emptyList()
        /** 선톡 발송. 오래 걸리므로 다른 스레드에서 하고 [done] 을 한 번 부른다. 같은 rid 로 두 번 불리지 않는다. */
        fun onSlotSend(slot: Int, name: String, text: String, done: (ReplyResult) -> Unit) = done(ReplyResult("휴대폰 앱이 선톡을 지원하지 않습니다", "unsupported"))
        /** 프로필 사진 JPEG. 이제 없으면 null. */
        fun avatar(id: String): ByteArray? = null
        /** 워치의 update_* 요청. 오래 걸리는 일은 다른 스레드에서 하고 [respond] 로 답한다. */
        fun onUpdateRequest(request: JSONObject, respond: (JSONObject) -> Unit) {}
        fun onTransportError(transport: String, message: String)
    }

    /** version 은 워치 앱 버전. 알려 주지 않는 v1.1.0 이하는 null. */
    data class Peer(val name: String, val version: String?)

    private class Buffered(val seq: Long, val msg: ChatMessage)

    private inner class Session(val channel: SecureChannel) {
        val queue = LinkedBlockingQueue<JSONObject>(MAX_QUEUE)
        @Volatile var synced = false
        @Volatile var version: String? = null
        @Volatile var lastRx = System.nanoTime()
        @Volatile var closed = false

        fun offer(o: JSONObject) { if (!queue.offer(o)) close() }  // 못 따라오면 끊고, 재접속 때 다시 동기화한다

        fun startWriter() = thread(isDaemon = true, name = "bridge-tx") {
            try {
                while (!closed) channel.send(queue.take())
            } catch (_: IOException) { close() } catch (_: InterruptedException) { }
        }.also { writer = it }

        private var writer: Thread? = null
        fun close() {
            closed = true
            writer?.interrupt()
            try { channel.close() } catch (_: IOException) {}
        }
    }

    private val epoch = Crypto.hex(Crypto.random(8))   // 프로세스가 바뀌면 seq 도 새로 시작한다
    private val lock = Any()
    private var seq = 0L
    private val buffer = ArrayDeque<Buffered>()
    private val sessions = LinkedHashMap<String, Session>()
    private var stopped = false
    private val handshakes = Semaphore(4)
    private val replies = object : LinkedHashMap<String, ReplyResult>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ReplyResult>) = size > 200
    }
    private val running = HashSet<String>()        // replies 로 잠근다
    private var timer: ScheduledExecutorService? = null

    fun start() {
        val t = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "bridge-timer").apply { isDaemon = true } }
        timer = t
        t.scheduleWithFixedDelay({ dropIdle() }, 60, 60, TimeUnit.SECONDS)
        transports.forEach { tr ->
            tr.start({ link -> thread(isDaemon = true, name = "bridge-rx") { serve(link, t) } },
                { listener.onTransportError(tr.name, it) })
        }
    }

    fun stop() {
        transports.forEach { it.stop() }
        timer?.shutdownNow()
        synchronized(lock) { stopped = true; sessions.values.toList() }.forEach { it.close() }
    }

    fun publish(msg: ChatMessage) = synchronized(lock) {
        val b = Buffered(++seq, msg)
        buffer.addLast(b)
        while (buffer.size > BUFFER) buffer.removeFirst()
        sessions.values.forEach { if (it.synced) it.offer(msg.toJson(b.seq)) }
    }

    fun connected(): List<Peer> = synchronized(lock) { sessions.values.map { Peer(it.channel.peerName, it.version) } }

    fun disconnect(deviceId: String) { synchronized(lock) { sessions[deviceId] }?.close() }

    private fun dropIdle() {
        val now = System.nanoTime()
        synchronized(lock) { sessions.values.filter { now - it.lastRx > IDLE_NS } }.forEach { it.close() }
    }

    private fun serve(link: FrameLink, timer: ScheduledExecutorService) {
        if (!handshakes.tryAcquire()) { closeQuietly(link); return }
        val r = try {
            fun closeAfter(ms: Long) = timer.schedule({ closeQuietly(link) }, ms, TimeUnit.MILLISECONDS)
            var guard = closeAfter(handshakeMs)
            Handshake.server(link, serverId, serverName, store, pairing) {
                guard.cancel(false)
                guard = closeAfter(pairingMs)
            }.also { guard.cancel(false) }
        } catch (_: Exception) {      // 인증 실패, 연결 끊김, 종료 중인 타이머
            closeQuietly(link); return
        } finally { handshakes.release() }

        val s = Session(r.channel)
        val id = r.channel.peerId
        s.startWriter()
        r.newKey?.let { s.offer(JSONObject().put("t", "paired").put("key", Crypto.hex(it))) }
        synchronized(lock) {
            if (stopped) { s.close(); return }                // 종료하는 사이에 끝난 핸드셰이크
            sessions.put(id, s)
        }?.close()                                            // 같은 워치의 이전 연결은 새 연결로 대체
        listener.onSessionsChanged(connected())
        try {
            while (true) {
                val o = r.channel.receive()
                s.lastRx = System.nanoTime()
                handle(s, o)
            }
        } catch (_: IOException) {
        } catch (_: JSONException) {
        } finally {
            s.close()
            synchronized(lock) { if (sessions[id] === s) sessions.remove(id) }
            listener.onSessionsChanged(connected())
        }
    }

    private fun handle(s: Session, o: JSONObject) {
        when (o.getString("t")) {
            "ping" -> s.offer(JSONObject().put("t", "pong"))
            "sync" -> {
                s.version = o.optString("vn").take(20).ifEmpty { null }
                resend(s, o)
                s.offer(slotList())
                listener.onSessionsChanged(connected())
            }
            "avatar_get" -> o.optString("id").let { id ->
                listener.avatar(id)?.let { s.offer(JSONObject().put("t", "avatar").put("id", id).put("d", Crypto.hex(it))) }
            }
            "update_check", "update_get" -> listener.onUpdateRequest(o) { s.offer(it) }
            "reply" -> {
                val rid = o.getString("rid")
                val text = o.getString("x").trim()
                val res = synchronized(replies) {
                    replies[rid] ?: when {
                        text.isEmpty() -> ReplyResult("빈 메시지입니다", "empty")
                        text.length > MAX_REPLY -> ReplyResult("메시지가 너무 깁니다", "tooLong")
                        else -> listener.onReply(o.getString("room"), text)
                    }.also { replies[rid] = it }
                }
                s.offer(result(rid, res))
            }
            "slot_send" -> {
                val rid = o.getString("rid")
                val text = o.getString("x").trim()
                val known = synchronized(replies) {
                    replies[rid] ?: if (!running.add(rid)) return else null     // 진행 중이면 끝날 때 결과가 간다
                }
                if (known != null) { s.offer(result(rid, known)); return }
                val id = s.channel.peerId
                val done = { r: ReplyResult ->
                    synchronized(replies) { replies[rid] = r; running.remove(rid) }
                    synchronized(lock) { sessions[id] }?.offer(result(rid, r))  // 그 사이 다시 접속했으면 새 연결로
                    Unit
                }
                when {
                    text.isEmpty() -> done(ReplyResult("빈 메시지입니다", "empty"))
                    text.length > MAX_REPLY -> done(ReplyResult("메시지가 너무 깁니다", "tooLong"))
                    else -> listener.onSlotSend(o.getInt("slot"), o.optString("name"), text, done)
                }
            }
        }
    }

    /** 선톡 방 설정이 바뀌었을 때 연결된 워치에 알린다. */
    fun slotsChanged() = synchronized(lock) { sessions.values.filter { it.synced } }.forEach { it.offer(slotList()) }

    private fun slotList(): JSONObject {
        val a = JSONArray()
        listener.slots().take(Slots.MAX).forEach { a.put(JSONObject().put("n", it.number).put("name", it.name)) }
        return JSONObject().put("t", "slots").put("list", a)
    }

    private fun result(rid: String, r: ReplyResult) =
        JSONObject().put("t", "rr").put("rid", rid).put("ok", r.ok).put("err", r.error ?: "").put("code", r.code)

    private fun resend(s: Session, o: JSONObject) = synchronized(lock) {
        val from = if (o.optString("epoch") == epoch) o.optLong("seq") else 0L
        s.offer(JSONObject().put("t", "epoch").put("epoch", epoch))
        buffer.forEach { if (it.seq > from) s.offer(it.msg.toJson(it.seq)) }
        s.synced = true
    }

    private fun closeQuietly(l: FrameLink) { try { l.close() } catch (_: IOException) {} }

    companion object {
        const val BUFFER = 100
        private const val MAX_QUEUE = BUFFER * 3
        private const val HANDSHAKE_MS = 15_000L
        private const val IDLE_NS = 12 * 60 * 1_000_000_000L
    }
}
