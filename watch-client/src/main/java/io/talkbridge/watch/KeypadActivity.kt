package io.talkbridge.watch

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import io.talkbridge.core.MAX_REPLY

/**
 * 미니 천지인 키패드. 글은 [ReplyActivity] 와 주고받는다.
 * - 전송: RESULT_OK + [TEXT]
 * - 뒤로: [RESULT_DRAFT] + [TEXT] (쓰던 글을 잃지 않게)
 * "자판" 키는 이 화면 위에 시스템 키보드 창을 띄우고, 확인하면 고친 글로 돌아온다.
 */
class KeypadActivity : WatchActivity() {
    private enum class Page { HANGUL, NUMBER, SYMBOL }

    private lateinit var pad: KeypadLayout
    private lateinit var preview: TextView
    private lateinit var engine: Cheonjiin
    private var page = Page.HANGUL
    private val redraw = Runnable { showText() }
    private val repeat = object : Runnable {
        override fun run() {
            if (!pad.getChildAt(BACKSPACE).isPressed) return
            engine.backspace(); showText()
            Hub.ui.postDelayed(this, 90)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        engine = Cheonjiin(state?.getString(TEXT) ?: intent.getStringExtra(TEXT).orEmpty(), MAX_REPLY)
        setContentView(R.layout.screen_keypad)
        pad = findViewById(R.id.pad)
        preview = findViewById(R.id.preview)
        val inflater = LayoutInflater.from(this)
        repeat(KeypadLayout.ROWS * KeypadLayout.COLS) { i ->
            val key = inflater.inflate(R.layout.key, pad, false) as TextView
            key.setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); press(i) }
            pad.addView(key)
        }
        pad.getChildAt(BACKSPACE).setOnLongClickListener { Hub.ui.post(repeat); true }
        showPage(); showText()
    }

    override fun onResume() { super.onResume(); pad.round = RoundInsets.isRound(this) }
    override fun onPause() { Hub.ui.removeCallbacks(repeat); super.onPause() }
    override fun onDestroy() { Hub.ui.removeCallbacks(redraw); super.onDestroy() }
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString(TEXT, engine.text) }
    override fun refresh() {}

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = finishWith(RESULT_DRAFT)

    /** 키는 줄마다 [글자 3개][기능 1개]. 기능 열(지움, 띄움, 자판, 전송)은 페이지가 바뀌어도 그대로다. */
    private fun labels(): List<String> = when (page) {
        Page.HANGUL -> listOf("ㅣ", "ㆍ", "ㅡ", "ㄱㅋ", "ㄴㄹ", "ㄷㅌ", "ㅂㅍ", "ㅅㅎ", "ㅈㅊ", ".?!", "ㅇㅁ", "123")
        Page.NUMBER -> listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", getString(R.string.key_symbols), "0", getString(R.string.key_hangul))
        Page.SYMBOL -> listOf("?", "!", "~", ".", ",", "^", "/", ":", "-", "123", "@", getString(R.string.key_hangul))
    }

    private fun showPage() {
        val names = labels()
        val functions = listOf(R.string.key_delete, R.string.key_space, R.string.key_ime, R.string.send_short)
        for (row in 0 until KeypadLayout.ROWS) for (col in 0 until KeypadLayout.COLS) {
            val key = pad.getChildAt(1 + row * KeypadLayout.COLS + col) as TextView
            val function = col == 3 || row == 3 && (col == 2 || col == 0 && page != Page.HANGUL)
            key.text = if (col == 3) getString(functions[row]) else names[row * 3 + col]
            val send = row == 3 && col == 3
            key.setBackgroundResource(if (send) R.drawable.key_send else if (function) R.drawable.key_function else R.drawable.key)
            @Suppress("DEPRECATION")
            key.setTextColor(resources.getColor(if (send) R.color.on_accent else if (function) R.color.accent else R.color.text))
        }
        pad.getChildAt(IME).contentDescription = getString(R.string.key_ime_desc)
        pad.requestLayout()
    }

    private fun press(i: Int) {
        val row = i / KeypadLayout.COLS; val col = i % KeypadLayout.COLS
        val now = SystemClock.uptimeMillis()
        if (col == 3) when (row) {
            0 -> engine.backspace()
            1 -> engine.type(" ")
            2 -> { openSystemKeyboard(); return }
            else -> { if (engine.text.isNotBlank()) finishWith(RESULT_OK); return }
        } else {
            val n = row * 3 + col
            when {
                n == 11 -> { page = if (page == Page.HANGUL) Page.NUMBER else Page.HANGUL; showPage() }
                n == 9 && page != Page.HANGUL -> { page = if (page == Page.NUMBER) Page.SYMBOL else Page.NUMBER; showPage() }
                page != Page.HANGUL -> engine.type(labels()[n])
                n < 3 -> engine.stroke(STROKES[n])
                n == 9 -> engine.symbols(".?!,", now)
                else -> engine.consonant(CONSONANTS.getValue(n), now)
            }
        }
        showText()
    }

    private fun showText() {
        val now = SystemClock.uptimeMillis()
        val t = engine.text
        Hub.ui.removeCallbacks(redraw)
        // 순환 중인 글자에 밑줄. 사라지면 같은 키로 새 글자를 쓸 수 있다는 뜻이다.
        val shown = SpannableString("$t|")
        if (engine.isCycling(now) && t.isNotEmpty()) {
            shown.setSpan(UnderlineSpan(), t.length - 1, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            Hub.ui.postDelayed(redraw, Cheonjiin.CYCLE_MS + 10)
        }
        preview.text = if (t.isEmpty()) "" else shown
    }

    private fun openSystemKeyboard() {
        val e = EditText(this).apply {
            setText(engine.text); setSelection(length())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(InputFilter.LengthFilter(MAX_REPLY))
        }
        AlertDialog.Builder(this).setView(e)
            .setPositiveButton(android.R.string.ok) { _, _ -> engine = Cheonjiin(e.text.toString().replace('\n', ' '), MAX_REPLY); showText() }
            .setNegativeButton(android.R.string.cancel, null).show()
            .window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun finishWith(code: Int) {
        setResult(code, Intent().putExtra(TEXT, engine.text))
        finish()
    }

    companion object {
        const val TEXT = "text"
        const val RESULT_DRAFT = RESULT_FIRST_USER
        private const val BACKSPACE = 1 + 3                       // pad 안의 자식 번호 (0 은 미리보기)
        private const val IME = 1 + 2 * KeypadLayout.COLS + 3
        private val STROKES = charArrayOf(Cheonjiin.I, Cheonjiin.DOT, Cheonjiin.EU)
        private val CONSONANTS = mapOf(3 to "ㄱㅋㄲ", 4 to "ㄴㄹ", 5 to "ㄷㅌㄸ", 6 to "ㅂㅍㅃ", 7 to "ㅅㅎㅆ", 8 to "ㅈㅊㅉ", 10 to "ㅇㅁ")
    }
}
