package io.talkbridge.phone

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Log
import io.talkbridge.core.BluetoothServerTransport
import io.talkbridge.core.BridgeServer
import io.talkbridge.core.ChatMessage
import io.talkbridge.core.DuplicateFilter
import io.talkbridge.core.PairingManager
import io.talkbridge.core.ReplyResult
import io.talkbridge.core.SendGuard
import io.talkbridge.core.Slot
import io.talkbridge.core.TcpServerTransport
import org.json.JSONObject
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() { super.onCreate(); Bridge.init(this); Updates.init(this) }
}

/** 알림 리스너, 포그라운드 서비스, 화면이 함께 쓰는 프로세스 단위 상태. */
object Bridge : BridgeServer.Listener {
    private lateinit var app: Context
    lateinit var store: PhoneStore; private set
    lateinit var replies: ReplyRegistry; private set
    private lateinit var avatars: Avatars
    private lateinit var slotSender: SlotSender
    /** 화면 조작은 몇 초가 걸리므로 알림 처리와 다른 스레드에서 한다. */
    private val slotWorker = Executors.newSingleThreadExecutor()
    val pairing = PairingManager()
    private val filter = DuplicateFilter()
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var server: BridgeServer? = null
    private lateinit var wake: PowerManager.WakeLock

    @Volatile var listenerConnected = false
        set(v) { field = v; changed() }
    @Volatile var connected: List<BridgeServer.Peer> = emptyList(); private set
    @Volatile var errors: Map<String, String> = emptyMap(); private set
    @Volatile var forwarded = 0; private set
    var onChange: (() -> Unit)? = null

    fun init(context: Context) {
        app = context.applicationContext
        store = PhoneStore(app)
        replies = ReplyRegistry(app)
        avatars = Avatars(app)
        slotSender = SlotSender({ store.slots }, SendGuard(SystemClock::elapsedRealtime), replies::sendByName, { SlotService.instance?.device() }, ::saveSlotReport)
        wake = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "talkbridge:relay").apply { setReferenceCounted(false) }
    }

    private fun changed() { ui.post { onChange?.invoke() } }
    /** 화면이 꺼진 상태에서 한 건을 내보내는 동안만 CPU 를 붙든다. */
    private fun holdCpu() = wake.acquire(5_000)

    @Synchronized fun startServer() {
        if (server != null) return
        errors = emptyMap()
        val bt = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val transports = listOfNotNull(
            if (store.wifi) TcpServerTransport() else null,
            if (store.bluetooth) BluetoothServerTransport(bt) else null
        )
        server = BridgeServer(store.serverId, Build.MODEL ?: "Phone", store, pairing, transports, this).also { it.start() }
        worker.execute { TalkListenerService.instance?.rescan() }
        changed()
    }

    @Synchronized fun stopServer() {
        server?.stop(); server = null
        connected = emptyList()
        changed()
    }

    fun removeDevice(id: String) {
        store.remove(id)
        worker.execute { synchronized(this) { server }?.disconnect(id) }
        changed()
    }

    fun onNotification(sbn: StatusBarNotification) {
        if (sbn.packageName != NotificationParser.KAKAO && sbn.packageName != app.packageName) return
        holdCpu()
        worker.execute {
            val srv = synchronized(this) { server } ?: return@execute   // 꺼져 있는 동안의 알림은 켤 때 rescan 으로 읽는다
            val p = try { NotificationParser.parse(sbn) } catch (e: RuntimeException) { null } ?: return@execute
            p.reply?.let { replies.remember(p.room, p.roomName, it) }
            val canReply = replies.has(p.room)
            for (m in p.messages.sortedBy { it.ts }) {
                if (!filter.isNew(m.room, m.sender, m.text, m.ts, m.exactTime)) continue
                srv.publish(ChatMessage.of(m.room, m.roomName, m.group, m.sender, m.text, m.ts, canReply, avatars.remember(m.icon)))
                forwarded++
            }
            changed()
        }
    }

    override fun onReply(room: String, text: String): ReplyResult { holdCpu(); return replies.send(room, text) }
    override fun onSessionsChanged(connected: List<BridgeServer.Peer>) { holdCpu(); this.connected = connected; changed() }
    override fun slots(): List<Slot> = store.slots.enabled
    override fun onSlotSend(slot: Int, name: String, text: String, done: (ReplyResult) -> Unit) {
        holdCpu()
        slotWorker.execute { done(slotSender.send(slot, name, text)) }
    }

    /** 규칙에 맞지 않으면 IllegalArgumentException. */
    fun saveSlot(slot: Slot) {
        store.slots = store.slots.with(slot)
        val s = synchronized(this) { server }
        worker.execute { s?.slotsChanged() }
    }
    fun testSlot(number: Int, done: (ReplyResult) -> Unit) = slotWorker.execute { slotSender.test(number).let { r -> ui.post { done(r) } } }
    fun accessibilityChanged() = changed()

    /** 마지막 선톡/시험의 단계별 기록. 대화 내용과 이름은 들어 있지 않다. 메모리에만 둔다. */
    @Volatile var slotReport = ""; private set
    private fun saveSlotReport(r: String) {
        val kakao = try { app.packageManager.getPackageInfo(NotificationParser.KAKAO, 0).versionName } catch (e: PackageManager.NameNotFoundException) { "없음" }
        slotReport = "톡브리지 ${Updates.installed} · 카카오톡 $kakao · Android ${Build.VERSION.RELEASE} · ${Build.MODEL}\n$r"
        slotReport.lines().forEach { Log.i("TalkBridgeSlot", it) }
        changed()
    }

    override fun avatar(id: String) = avatars.get(id)
    override fun onUpdateRequest(request: JSONObject, respond: (JSONObject) -> Unit) { holdCpu(); Updates.onWatchRequest(request, respond) }
    override fun onTransportError(transport: String, message: String) { errors = errors + (transport to message); changed() }
}
