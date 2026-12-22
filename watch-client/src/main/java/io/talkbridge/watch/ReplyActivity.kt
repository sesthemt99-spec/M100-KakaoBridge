package io.talkbridge.watch

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.talkbridge.core.MAX_REPLY

/** 답장: 프리셋은 누르면 바로 전송. 음성과 천지인 키패드로 쓴 글은 여기서 확인하고 "보내기"로 보낸다. */
class ReplyActivity : WatchActivity() {
    private lateinit var room: String
    private lateinit var name: String
    private var slot = 0                     // 0 이면 알림 답장, 1~3 이면 고정 방 선톡
    private lateinit var draft: TextView
    private lateinit var sendButton: View
    private var sent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.screen_reply)
        room = intent.getStringExtra(ChatActivity.ROOM).orEmpty()
        name = intent.getStringExtra(ChatActivity.NAME).orEmpty()
        slot = intent.getIntExtra(SLOT, 0)
        findViewById<TextView>(R.id.title).text = getString(if (slot == 0) R.string.reply_to else R.string.slot_to, name)
        draft = findViewById(R.id.draft)
        sendButton = findViewById(R.id.send)
        sendButton.setOnClickListener { send(draft.text.toString()) }
        findViewById<View>(R.id.voice).setOnClickListener { listen() }
        findViewById<View>(R.id.keyboard).setOnClickListener {
            startActivityForResult(Intent(this, KeypadActivity::class.java).putExtra(KeypadActivity.TEXT, draft.text.toString()), KEYPAD)
        }
        val box = findViewById<LinearLayout>(R.id.presets)
        Hub.prefs.presets.forEach { p -> layoutInflater.button(box, p) { send(p) } }
        setDraft(savedInstanceState?.getString(DRAFT).orEmpty())
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString(DRAFT, draft.text.toString()) }
    override fun onResume() { super.onResume(); RoundInsets.apply(this, findViewById<ViewGroup>(R.id.scroll)) }
    override fun refresh() {}

    private fun setDraft(text: String) {
        draft.text = text
        draft.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
        sendButton.isEnabled = text.isNotBlank()
        sendButton.alpha = if (text.isNotBlank()) 1f else 0.4f
        if (text.isNotBlank()) findViewById<ScrollView>(R.id.scroll).run { post { fullScroll(View.FOCUS_DOWN) } }
    }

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
            setDraft(text)
            if (result == RESULT_OK) send(text)
        } else if (code == VOICE && result == RESULT_OK) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
            val old = draft.text.toString().trim()
            setDraft((if (old.isEmpty()) text else "$old $text").take(MAX_REPLY))
        }
    }

    private fun send(raw: String) {
        val text = raw.trim().take(MAX_REPLY)
        if (text.isEmpty() || sent) return
        if (slot != 0) { confirmSlot(text); return }
        sent = true                          // 작은 화면에서 두 번 눌러 같은 답장이 두 번 가지 않게
        Hub.sendReply(room, text)
        finish()
    }

    /** 선톡은 받는 방과 글을 한 번 더 보여 주고 보낸다. */
    private fun confirmSlot(text: String) {
        setDraft(text)
        AlertDialog.Builder(this).setTitle(getString(R.string.slot_to, name)).setMessage(text)
            .setPositiveButton(R.string.send) { _, _ ->
                if (sent) return@setPositiveButton
                sent = true
                val app = applicationContext
                Hub.sendSlot(slot, name, text) { room ->        // 결과가 보이는 대화를 연다
                    if (intent.getStringExtra(ChatActivity.ROOM).isNullOrEmpty())
                        startActivity(Intent(app, ChatActivity::class.java).putExtra(ChatActivity.ROOM, room).putExtra(ChatActivity.NAME, name))
                    finish()
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    companion object { const val SLOT = "slot"; private const val VOICE = 1; private const val KEYPAD = 2; private const val DRAFT = "draft" }
}
