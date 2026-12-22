package io.talkbridge.watch

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.talkbridge.core.MAX_REPLY

/** 답장: 프리셋은 누르면 바로 전송, 음성은 입력칸에 채워 확인 후 전송, 키보드는 천지인 키패드.
 * 입력칸을 직접 누르면 시스템 키보드가 뜬다. */
class ReplyActivity : WatchActivity() {
    private lateinit var room: String
    private lateinit var input: EditText
    private var sent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.screen_reply)
        room = intent.getStringExtra(ChatActivity.ROOM).orEmpty()
        findViewById<TextView>(R.id.title).text = getString(R.string.reply_to, intent.getStringExtra(ChatActivity.NAME))
        input = findViewById(R.id.input)
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { send(input.text.toString()); true } else false }
        findViewById<View>(R.id.send).setOnClickListener { send(input.text.toString()) }
        findViewById<View>(R.id.voice).setOnClickListener { listen() }
        findViewById<View>(R.id.keyboard).setOnClickListener {
            startActivityForResult(Intent(this, KeypadActivity::class.java).putExtra(KeypadActivity.TEXT, input.text.toString()), KEYPAD)
        }
        val box = findViewById<LinearLayout>(R.id.presets)
        Hub.prefs.presets.forEach { p -> layoutInflater.button(box, p) { send(p) } }
    }

    override fun onResume() { super.onResume(); RoundInsets.apply(this, findViewById<ViewGroup>(R.id.scroll)) }
    override fun refresh() {}

    private fun listen() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_prompt))
        try { startActivityForResult(i, VOICE) }
        catch (e: ActivityNotFoundException) { Toast.makeText(this, R.string.voice_missing, Toast.LENGTH_LONG).show() }
        catch (e: SecurityException) { Toast.makeText(this, R.string.voice_missing, Toast.LENGTH_LONG).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == KEYPAD) {
            val text = data?.getStringExtra(KeypadActivity.TEXT) ?: return
            input.setText(text)
            input.setSelection(input.length())
            if (result == RESULT_OK) send(text) else if (result == KeypadActivity.RESULT_IME) showIme()
            return
        }
        if (code != VOICE || result != RESULT_OK) return
        val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        val old = input.text.toString().trim()
        input.setText(if (old.isEmpty()) text else "$old $text")
        input.setSelection(input.length())
    }

    /** 시스템 키보드. 키패드 화면이 닫히고 창이 포커스를 되찾은 뒤에 불러야 뜬다. */
    private fun showIme() {
        input.requestFocus()
        input.postDelayed({
            @Suppress("DEPRECATION")
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, InputMethodManager.SHOW_FORCED)
        }, 250)
    }

    private fun send(raw: String) {
        val text = raw.trim().take(MAX_REPLY)
        if (text.isEmpty() || sent) return
        sent = true                          // 작은 화면에서 두 번 눌러 같은 답장이 두 번 가지 않게
        Hub.sendReply(room, text)
        finish()
    }

    companion object { private const val VOICE = 1; private const val KEYPAD = 2 }
}
