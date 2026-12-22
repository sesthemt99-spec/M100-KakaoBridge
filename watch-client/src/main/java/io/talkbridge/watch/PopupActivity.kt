package io.talkbridge.watch

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 새 메시지를 크게 띄우는 화면. 화면이 꺼져 있으면 켜고, 부드럽게 세 번 깜빡인다.
 * 펌웨어마다 화면 밀도 설정이 제각각이라 크기를 dp 가 아니라 화면 폭의 비율로 정한다.
 * [AlertPolicy.SCREEN_MS] 동안 만지지 않으면 스스로 닫혀 화면이 꺼지게 한다.
 */
class PopupActivity : WatchActivity() {
    private lateinit var cards: LinearLayout
    private lateinit var avatar: AvatarView
    private lateinit var scroll: ScrollView
    private lateinit var glow: ColorDrawable
    private var pulseStart = 0L
    /**
     * 0.5초에 한 번씩 세 번. 초당 두 번을 넘기지 않고 서서히 밝아졌다 어두워진다.
     * 애니메이션을 꺼 둔 펌웨어에서도 보이도록 ValueAnimator 대신 직접 그린다.
     */
    private val pulse = object : Runnable {
        override fun run() {
            val t = SystemClock.uptimeMillis() - pulseStart
            val on = t < PULSES * PULSE_MS
            glow.alpha = if (on) (Math.abs(Math.sin(t * Math.PI / PULSE_MS)) * 200).toInt() else 0
            if (on) Hub.ui.postDelayed(this, 33)
        }
    }
    private var touched = false
    private val unit get() = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) / 100f
    private val timeout = Runnable { finish() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }

        val u = unit
        avatar = AvatarView(this)
        cards = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((6 * u).toInt(), (5 * u).toInt(), (6 * u).toInt(), (22 * u).toInt())
            addView(avatar, LinearLayout.LayoutParams((24 * u).toInt(), (18 * u).toInt()))
            addView(cards, LinearLayout.LayoutParams(-1, -2))
            addView(text(5.5f, false).apply {
                setText(R.string.close)
                background = pill(resources.getColor(R.color.card), 8 * u)
                setPadding(0, (3.5f * u).toInt(), 0, (3.5f * u).toInt())
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams((44 * u).toInt(), -2).apply { topMargin = (4 * u).toInt() })
        }
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(column) }
        glow = ColorDrawable(resources.getColor(R.color.popup_glow)).apply { alpha = 0 }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            addView(View(context).apply { @Suppress("DEPRECATION") setBackgroundDrawable(glow) }, FrameLayout.LayoutParams(-1, -1))
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
        })
        current = this
        alert()
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); alert() }

    /** 새 메시지마다: 깜빡이고 닫힐 시간을 다시 센다. 읽고 있는 중이면 내용만 바뀐다. */
    fun alert() {
        if (touched) return
        Hub.ui.removeCallbacks(timeout)
        Hub.ui.postDelayed(timeout, AlertPolicy.SCREEN_MS)
        scroll.scrollTo(0, 0)
        pulseStart = SystemClock.uptimeMillis()
        Hub.ui.removeCallbacks(pulse)
        Hub.ui.post(pulse)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (!touched) {              // 사용자가 보기 시작했으면 자동으로 닫지 않고, 화면 유지도 시스템 설정에 맡긴다
            touched = true
            Hub.ui.removeCallbacks(timeout)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            Notifier.policy.userTouched()
        }
        return super.dispatchTouchEvent(e)
    }

    override fun refresh() = load({
        Hub.db.conversations().filter { it.unread > 0 }.take(MAX_CARDS).let { l -> l to l.firstOrNull()?.let { Hub.avatars.load(it.avatar) } }
    }) { (list, photo) ->
        if (list.isEmpty()) { finish(); return@load }        // 다른 화면에서 이미 읽었다
        avatar.show(list[0].name, photo)
        cards.removeAllViews()
        list.forEach { cards.addView(card(it)) }
    }

    private fun card(c: Conversation): View {
        val u = unit
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = pill(resources.getColor(R.color.popup_card), 14 * u)
            minimumHeight = (36 * u).toInt()
            setPadding((8 * u).toInt(), (4 * u).toInt(), (8 * u).toInt(), (5 * u).toInt())
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = (2.5f * u).toInt() }
            addView(text(7.5f, true).apply { text = if (c.unread > 1) "${c.name} (${c.unread})" else c.name; maxLines = 1 })
            addView(text(5f, false).apply { text = shortTime(context, c.lastTs); setTextColor(resources.getColor(R.color.popup_time)) })
            addView(text(7f, false).apply { text = c.lastText; maxLines = 4; setPadding(0, (1.2f * u).toInt(), 0, 0) })
            setOnClickListener {
                startActivity(Intent(context, ChatActivity::class.java).putExtra(ChatActivity.ROOM, c.room).putExtra(ChatActivity.NAME, c.name)
                    .putExtra(ChatActivity.POPUP, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
        }
    }

    private fun text(size: Float, bold: Boolean) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * unit)
        setTextColor(resources.getColor(R.color.text))
        gravity = Gravity.CENTER
        ellipsize = TextUtils.TruncateAt.END
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun pill(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

    /** 보다가 화면이 꺼졌으면, 다음 메시지는 처음 뜬 것처럼 알린다. */
    override fun onStop() {
        touched = false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }

    override fun onDestroy() {
        Hub.ui.removeCallbacks(timeout)
        Hub.ui.removeCallbacks(pulse)
        if (current === this) current = null
        Notifier.releaseScreen()
        super.onDestroy()
    }

    companion object {
        private const val PULSES = 3
        private const val PULSE_MS = 500L
        private const val MAX_CARDS = 5
        /** 떠 있는 팝업. UI 스레드에서만 쓴다. */
        @SuppressLint("StaticFieldLeak") var current: PopupActivity? = null; private set
    }
}

/** 둥근 프로필 사진과 오른쪽 아래의 말풍선 배지. 사진이 없으면 이름 첫 글자. */
class AvatarView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var initial = ""
    private var photo: Bitmap? = null

    fun show(name: String, bitmap: Bitmap?) {
        initial = if (name.isEmpty()) "?" else name.substring(0, name.offsetByCodePoints(0, 1))
        photo = bitmap
        contentDescription = name
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val r = height / 2f; val cx = width / 2f
        val b = photo
        if (b != null) {
            paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { val s = 2 * r / minOf(b.width, b.height); setScale(s, s); postTranslate(cx - r, 0f) })
            }
            c.drawCircle(cx, r, r, paint)
            paint.shader = null
        } else {
            paint.color = resources.getColor(R.color.mine)
            c.drawCircle(cx, r, r, paint)
            paint.color = resources.getColor(R.color.text)
            paint.textAlign = Paint.Align.CENTER; paint.textSize = r
            c.drawText(initial, cx, r - (paint.ascent() + paint.descent()) / 2, paint)
        }
        val br = r * 0.36f; val bx = cx + r * 0.78f; val by = height - br * 1.1f
        paint.color = 0xFF000000.toInt(); c.drawCircle(bx, by, br * 1.15f, paint)
        paint.color = resources.getColor(R.color.popup_badge); c.drawCircle(bx, by, br, paint)
        paint.color = 0xFF2B2108.toInt()
        c.drawRoundRect(RectF(bx - br * .55f, by - br * .45f, bx + br * .55f, by + br * .3f), br * .25f, br * .25f, paint)
        c.drawPath(Path().apply { moveTo(bx - br * .3f, by + br * .25f); lineTo(bx + br * .1f, by + br * .25f); lineTo(bx - br * .25f, by + br * .62f); close() }, paint)
    }
}
