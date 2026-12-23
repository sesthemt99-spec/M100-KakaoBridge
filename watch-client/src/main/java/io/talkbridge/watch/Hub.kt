package io.talkbridge.watch

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.talkbridge.core.BluetoothClientTransport
import io.talkbridge.core.BridgeClient
import io.talkbridge.core.ChatMessage
import io.talkbridge.core.ClientTransport
import io.talkbridge.core.Crypto
import io.talkbridge.core.DEFAULT_PORT
import io.talkbridge.core.ReplyResult
import io.talkbridge.core.RoomName
import io.talkbridge.core.Slot
import io.talkbridge.core.TcpClientTransport
import org.json.JSONObject
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() { super.onCreate(); Hub.init(this); WatchUpdates.init(this) }
}

/** 화면과 서비스가 함께 쓰는 상태. DB 작업은 전부 [io] 한 스레드에서 한다. */
object Hub : BridgeClient.Listener {
    private lateinit var app: Context
    lateinit var prefs: WatchPrefs; private set
    lateinit var db: MessageDb; private set
    lateinit var avatars: AvatarStore; private set
    private lateinit var finder: PhoneFinder
    val io = Executors.newSingleThreadExecutor()!!
    val ui = Handler(Looper.getMainLooper())
    @Volatile private var client: BridgeClient? = null
    @Volatile var status = BridgeClient.Status.STOPPED; private set
    @Volatile var detail = ""; private set
    /** 지금 화면에 떠 있는 대화방. 이 방의 메시지는 읽은 것으로 처리한다. */
    @Volatile var visibleRoom: String? = null
    /** 화면 하나만 등록한다(onResume/onPause). */
    var onChange: (() -> Unit)? = null

    fun init(context: Context) {
        app = context.applicationContext
        prefs = WatchPrefs(app)
        db = MessageDb(app)
        avatars = AvatarStore(app)
        finder = PhoneFinder(app)
        io.execute { db.failStale(app.getString(R.string.err_interrupted)) }
    }

    fun changed() { ui.post { onChange?.invoke() } }

    @Synchronized private fun client(): BridgeClient = client ?: BridgeClient(
        prefs.deviceId, Build.MODEL ?: "M100", prefs, ::transports, this, WatchUpdates.installed
    ).also { client = it }

    @Synchronized fun startLink() { client().start() }
    @Synchronized fun stopLink() { client?.stop(); client = null; finder.stop() }
    fun poke() { client?.poke() }
    fun reconnect() { client?.reconnect() }

    /** 블로킹. UI 스레드에서 부르지 않는다. */
    fun pair(code: String) = client().pair(code)

    override fun onAvatar(id: String, jpeg: ByteArray) = io.execute { avatars.save(id, jpeg); changed() }
    fun sendToPhone(o: JSONObject) = client?.send(o) ?: false
    override fun onUpdateMessage(msg: JSONObject) { LinkService.instance?.holdCpu(); WatchUpdates.onMessage(msg) }

    fun unpair() { prefs.key = null; prefs.cursor = ""; reconnect() }

    private fun transports(): List<ClientTransport> {
        val wifi = TcpClientTransport(::hosts)
        @Suppress("DEPRECATION")
        val bt = prefs.btAddress.takeIf { it.isNotEmpty() }?.let { BluetoothClientTransport(BluetoothAdapter.getDefaultAdapter(), it) }
        return when (prefs.mode) {
            LinkMode.WIFI -> listOf(wifi)
            LinkMode.BLUETOOTH -> listOfNotNull(bt)
            LinkMode.AUTO -> listOfNotNull(wifi, bt)
        }
    }

    /** 시도 순서: 직접 입력한 주소 → (없으면) mDNS 로 찾은 주소 → 핫스팟 게이트웨이(=휴대폰). */
    private fun hosts(): List<Pair<String, Int>> {
        val manual = prefs.host.trim()
        if (manual.isNotEmpty()) return listOf(parseHost(manual))
        val found = finder.find(3_000)
        val gateway = try {
            @Suppress("DEPRECATION")
            (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).dhcpInfo?.gateway ?: 0
        } catch (e: RuntimeException) { 0 }
        val last = prefs.lastHost.takeIf { it.isNotEmpty() }?.let(::parseHost)
        if (found != null) prefs.lastHost = "${found.first}:${found.second}"
        return listOfNotNull(found, last, if (gateway != 0) ipv4(gateway) to DEFAULT_PORT else null)
    }

    internal fun parseHost(s: String): Pair<String, Int> {
        val i = s.lastIndexOf(':')
        return if (i > 0) s.substring(0, i) to (s.substring(i + 1).toIntOrNull() ?: -1) else s to DEFAULT_PORT
    }
    internal fun ipv4(le: Int) = "${le and 255}.${le shr 8 and 255}.${le shr 16 and 255}.${le ushr 24}"

    fun sendReply(room: String, text: String) {
        val rid = Crypto.hex(Crypto.random(12))
        io.execute {
            db.insertOutgoing(rid, room, text, System.currentTimeMillis())
            changed()
            val c = client
            if (c == null) onReplyResult(rid, ReplyResult(app.getString(R.string.err_stopped))) else c.reply(rid, room, text)
        }
    }

    /**
     * 고정 방 선톡. 어느 대화에 보여 줄지 정해 [opened] 로 알려 준다.
     * 이름이 같은 대화가 하나면 거기에, 없거나 여러 개면 선톡 전용 대화("slot:이름")에 남긴다.
     */
    fun sendSlot(slot: Int, name: String, text: String, opened: (String) -> Unit = {}) {
        val rid = Crypto.hex(Crypto.random(12))
        io.execute {
            val room = db.roomNamed(name) ?: "slot:$name".also { db.ensureConversation(it, name) }
            db.insertOutgoing(rid, room, text, System.currentTimeMillis(), slot)
            ui.post { opened(room) }
            changed()
            val c = client
            if (c == null) onReplyResult(rid, ReplyResult(app.getString(R.string.err_stopped))) else c.slotSend(rid, slot, name, text)
        }
    }

    /** 대화방이 선톡 전용 대화면 그 슬롯. 알림에서 온 방이면 null 이고, 평소처럼 알림 답장을 쓴다. */
    fun slotOf(room: String): Slot? =
        if (room.startsWith("slot:")) prefs.slots.firstOrNull { it.name == room.removePrefix("slot:") } else null

    override fun onSlots(slots: List<Slot>) { prefs.slots = slots; changed() }

    override fun onStatus(status: BridgeClient.Status, detail: String) {
        this.status = status; this.detail = detail
        changed()
        LinkService.instance?.updateNotification()
    }

    override fun onMessage(msg: ChatMessage) {
        LinkService.instance?.holdCpu()
        // 저장이 끝나야 받은 위치가 전진하므로 기다린다. (수신 스레드에서 불린다)
        val isNew = io.submit<Boolean> { db.insertIncoming(msg, read = visibleRoom == msg.room) }.get()
        if (!isNew) return
        if (msg.avatar.isNotEmpty() && !avatars.has(msg.avatar)) sendToPhone(JSONObject().put("t", "avatar_get").put("id", msg.avatar))
        changed()
        val recent = System.currentTimeMillis() - msg.ts < 10 * 60_000L   // 오래 끊겼다 붙었을 때 한꺼번에 울리지 않게
        if (recent) Notifier.show(app, msg, silent = visibleRoom == msg.room)
    }

    override fun onReplyResult(rid: String, result: ReplyResult) {
        io.execute { if (!retryAsSlot(rid, result)) db.setResult(rid, result.error); changed() }
    }

    /**
     * 알림 답장 세션이 없어 확실히 보내지 못한 답장은, 같은 이름의 고정 방이 켜져 있으면 선톡으로 한 번 더 보낸다.
     * 이름이 같은 대화나 슬롯이 둘 이상이면 어느 방인지 알 수 없으므로 하지 않는다.
     */
    private fun retryAsSlot(rid: String, result: ReplyResult): Boolean {
        if (result.code !in setOf("noSession", "sessionExpired", "sessionClosed")) return false
        val m = db.sent(rid) ?: return false
        if (m.slot != 0 || db.roomNamed(m.name) != m.room) return false
        fun key(s: String) = RoomName.key(RoomName.normalizeRoomTitle(s))
        val slot = prefs.slots.filter { key(it.name) == key(m.name) }.singleOrNull() ?: return false
        val c = client ?: return false
        val next = Crypto.hex(Crypto.random(12))
        db.retryAsSlot(rid, next, slot.number)
        c.slotSend(next, slot.number, slot.name, m.text)
        return true
    }

    fun statusText(c: Context): String = when (status) {
        BridgeClient.Status.CONNECTED -> c.getString(R.string.st_connected)
        BridgeClient.Status.CONNECTING -> c.getString(R.string.st_connecting)
        BridgeClient.Status.OFFLINE -> c.getString(R.string.st_offline)
        BridgeClient.Status.NOT_PAIRED -> c.getString(R.string.st_not_paired)
        BridgeClient.Status.REJECTED -> c.getString(R.string.st_rejected)
        BridgeClient.Status.STOPPED -> c.getString(R.string.st_stopped)
    }
}
