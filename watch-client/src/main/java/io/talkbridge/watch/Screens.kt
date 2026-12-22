package io.talkbridge.watch

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import io.talkbridge.core.BridgeClient
import io.talkbridge.core.Slot
import java.util.Date

/** 원형 화면에서 글이 잘리지 않도록 스크롤 영역에 안쪽 여백을 준다. */
object RoundInsets {
    fun isRound(a: Activity) = when (Hub.prefs.shape) {
        Shape.ROUND -> true
        Shape.SQUARE -> false
        Shape.AUTO -> Build.VERSION.SDK_INT >= 23 && a.resources.configuration.isScreenRound
    }
    fun apply(a: Activity, v: ViewGroup) {
        val m = a.resources.displayMetrics
        val base = (6 * m.density).toInt()
        val round = isRound(a)
        val side = if (round) m.widthPixels * 11 / 100 else base
        val top = if (round) m.heightPixels * 13 / 100 else base
        v.setPadding(side, top, side, if (round) m.heightPixels * 22 / 100 else base * 2)
        v.clipToPadding = false
    }
}

abstract class WatchActivity : Activity() {
    override fun onResume() { super.onResume(); Hub.onChange = ::refresh; refresh() }
    override fun onPause() { Hub.onChange = null; super.onPause() }
    protected abstract fun refresh()
    /** DB 를 백그라운드에서 읽고 결과만 UI 스레드로 넘긴다. */
    protected fun <T> load(query: () -> T, show: (T) -> Unit) = Hub.io.execute {
        val r = query()
        Hub.ui.post { if (!isFinishing) show(r) }
    }
}

/** 최근 대화 목록. */
class MainActivity : WatchActivity() {
    private lateinit var status: TextView
    private lateinit var empty: TextView
    private lateinit var slots: LinearLayout
    private var shownSlots: List<Slot>? = null
    private lateinit var list: ListView
    private var items = emptyList<Conversation>()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val v = old ?: layoutInflater.inflate(R.layout.row_conversation, parent, false).apply {
                tag = arrayOf<TextView>(findViewById(R.id.name), findViewById(R.id.last), findViewById(R.id.time), findViewById(R.id.unread))
            }
            @Suppress("UNCHECKED_CAST") val t = v.tag as Array<TextView>
            val c = items[i]
            t[0].text = c.name; t[1].text = c.lastText; t[2].text = shortTime(this@MainActivity, c.lastTs)
            t[3].visibility = if (c.unread > 0) View.VISIBLE else View.GONE
            t[3].text = if (c.unread > 99) "99+" else c.unread.toString()
            return v
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.screen_list)
        list = findViewById(R.id.list)
        val head = layoutInflater.inflate(R.layout.head_main, list, false)
        status = head.findViewById(R.id.status)
        empty = head.findViewById(R.id.empty)
        slots = head.findViewById(R.id.slots)
        list.addHeaderView(head, null, false)
        val foot = layoutInflater.inflate(R.layout.foot_button, list, false)
        foot.findViewById<TextView>(R.id.button).run { setText(R.string.settings); setOnClickListener { startActivity(Intent(context, SetupActivity::class.java)) } }
        list.addFooterView(foot, null, false)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            items.getOrNull(pos - list.headerViewsCount)?.let {
                startActivity(Intent(this, ChatActivity::class.java).putExtra(ChatActivity.ROOM, it.room).putExtra(ChatActivity.NAME, it.name))
            }
        }
        status.setOnClickListener { if (Hub.prefs.key == null) startActivity(Intent(this, SetupActivity::class.java)) else Hub.poke() }
        LinkService.start(this)
    }

    override fun onResume() { super.onResume(); RoundInsets.apply(this, list) }

    /** 휴대폰에서 켠 고정 방(최대 3개)을 목록 위에 가로로 놓는다. 누르면 빠른 답장과 키패드로 먼저 말을 건다. */
    private fun showSlots() {
        val list = Hub.prefs.slots
        if (list == shownSlots) return
        shownSlots = list
        slots.removeAllViews()
        slots.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        for (s in list) slots.addView((layoutInflater.inflate(R.layout.slot_button, slots, false) as TextView).apply {
            text = s.name
            contentDescription = getString(R.string.slot_to, s.name)
            setOnClickListener { startActivity(replyIntent(context, "", s.name, s.number)) }
        })
    }

    override fun refresh() {
        status.text = Hub.statusText(this)
        status.setTextColor(resources.getColor(when (Hub.status) {
            BridgeClient.Status.CONNECTED -> R.color.accent
            BridgeClient.Status.CONNECTING -> R.color.muted
            else -> R.color.warn
        }))
        showSlots()
        load({ Hub.db.conversations() }) {
            items = it
            empty.visibility = if (it.isEmpty()) View.VISIBLE else View.GONE
            empty.setText(if (Hub.prefs.key == null) R.string.empty_unpaired else R.string.empty)
            adapter.notifyDataSetChanged()
        }
    }
}

internal fun replyIntent(c: Context, room: String, name: String, slot: Int = 0): Intent = Intent(c, ReplyActivity::class.java)
    .putExtra(ChatActivity.ROOM, room).putExtra(ChatActivity.NAME, name).putExtra(ReplyActivity.SLOT, slot)

/** 메시지 보기. */
class ChatActivity : WatchActivity() {
    private lateinit var list: ListView
    private lateinit var title: TextView
    private lateinit var foot: View
    private lateinit var room: String
    private var items = emptyList<Bubble>()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val v = old ?: layoutInflater.inflate(R.layout.row_message, parent, false).apply {
                tag = arrayOf<TextView>(findViewById(R.id.sender), findViewById(R.id.body), findViewById(R.id.meta))
            }
            @Suppress("UNCHECKED_CAST") val t = v.tag as Array<TextView>
            val b = items[i]
            val mine = b.status != 0
            (v as LinearLayout).gravity = if (mine) Gravity.END else Gravity.START
            val sameSender = i > 0 && items[i - 1].status == 0 && items[i - 1].sender == b.sender
            t[0].visibility = if (mine || sameSender) View.GONE else View.VISIBLE
            t[0].text = b.sender
            t[1].text = b.text
            t[1].setBackgroundResource(if (mine) R.drawable.bubble_mine else R.drawable.bubble_other)
            t[2].text = when (b.status) {
                1 -> getString(R.string.sending)
                3 -> getString(R.string.failed, b.error)
                else -> shortTime(this@ChatActivity, b.ts)
            }
            t[2].setTextColor(resources.getColor(if (b.status == 3) R.color.warn else R.color.muted))
            return v
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(POPUP, false)) {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        setContentView(R.layout.screen_list)
        list = findViewById(R.id.list)
        val head = layoutInflater.inflate(R.layout.head_title, list, false)
        title = head.findViewById(R.id.title)
        list.addHeaderView(head, null, false)
        foot = layoutInflater.inflate(R.layout.foot_chat, list, false)
        foot.findViewById<View>(R.id.back).setOnClickListener { @Suppress("DEPRECATION") onBackPressed() }
        foot.findViewById<View>(R.id.reply).setOnClickListener {
            startActivity(replyIntent(this, room, title.text.toString(), Hub.slotOf(room)?.number ?: 0))
        }
        list.addFooterView(foot, null, false)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val b = items.getOrNull(pos - list.headerViewsCount) ?: return@setOnItemClickListener
            if (b.status == 3) android.app.AlertDialog.Builder(this).setMessage(getString(R.string.resend_ask, b.text))
                .setPositiveButton(R.string.resend) { _, _ ->
                    Hub.io.execute { Hub.db.delete(b.id) }
                    if (b.slot == 0) Hub.sendReply(room, b.text) else Hub.sendSlot(b.slot, title.text.toString(), b.text)
                }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        open(intent)
    }

    private fun open(i: Intent) { room = i.getStringExtra(ROOM).orEmpty(); title.text = i.getStringExtra(NAME) }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); items = emptyList(); open(i) }
    override fun onResume() {
        Hub.visibleRoom = room
        super.onResume()
        RoundInsets.apply(this, list)
        // 화면 아래쪽은 원의 폭이 좁아 목록 여백에 조금 더 들인다.
        val side = if (RoundInsets.isRound(this)) resources.displayMetrics.widthPixels * 3 / 100 else 0
        foot.setPadding(side, foot.paddingTop, side, 0)
    }

    /** 화면의 "뒤로"와 워치의 물리/제스처 뒤로가기가 함께 탄다. 알림에서 바로 열렸으면 돌아갈 목록을 새로 연다. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isTaskRoot) startActivity(Intent(this, MainActivity::class.java))
        @Suppress("DEPRECATION") super.onBackPressed()
    }
    override fun onPause() { Hub.visibleRoom = null; super.onPause() }

    override fun refresh() {
        val r = room
        load({ Hub.db.markRead(r); Hub.db.messages(r) }) {
            if (r != room) return@load
            Notifier.cancel(this, r)
            val atEnd = items.isEmpty() || list.lastVisiblePosition >= list.count - 2
            val grew = it.size != items.size || it.lastOrNull()?.id != items.lastOrNull()?.id
            items = it
            adapter.notifyDataSetChanged()
            if (atEnd && grew) list.setSelection(list.count - 1)      // 위로 올려 읽는 중이면 끌어내리지 않는다
        }
    }

    companion object { const val ROOM = "room"; const val NAME = "name"; const val POPUP = "popup" }
}

internal fun shortTime(c: Context, ts: Long): String {
    val today = System.currentTimeMillis() - ts < 20 * 3_600_000L
    return if (today) DateFormat.getTimeFormat(c).format(Date(ts)) else DateFormat.format("M/d", ts).toString()
}

internal fun LayoutInflater.button(parent: ViewGroup, text: CharSequence, onClick: (TextView) -> Unit): TextView {
    val row = inflate(R.layout.foot_button, parent, false)
    parent.addView(row)
    return row.findViewById<TextView>(R.id.button).also { b -> b.text = text; b.setOnClickListener { onClick(b) } }
}
