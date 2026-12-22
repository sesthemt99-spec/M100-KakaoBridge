package io.talkbridge.phone

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import io.talkbridge.core.ReplyResult

/** 방마다 가장 최근의 답장 액션을 기억한다. 메모리에만 두며, 앱이 재시작되면 떠 있는 알림에서 다시 채운다. */
class ReplyRegistry(private val context: Context) {
    private val actions = object : LinkedHashMap<String, Notification.Action>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Notification.Action>) = size > 100
    }

    @Synchronized fun remember(room: String, action: Notification.Action) { actions[room] = action }
    @Synchronized fun has(room: String) = actions.containsKey(room)
    @Synchronized private fun get(room: String) = actions[room]
    @Synchronized private fun forget(room: String) { actions.remove(room) }

    fun send(room: String, text: String): ReplyResult {
        val action = get(room) ?: return ReplyResult("답장 창 만료 — 새 메시지가 오면 가능")
        val inputs = action.remoteInputs
        val results = Bundle()
        inputs.filter { it.allowFreeFormInput }.forEach { results.putCharSequence(it.resultKey, text) }
        val fill = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs, fill, results)
        if (Build.VERSION.SDK_INT >= 28) RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT)
        return try {
            action.actionIntent.send(context, 0, fill)
            ReplyResult.OK
        } catch (e: PendingIntent.CanceledException) {
            forget(room)
            ReplyResult("답장 창 만료 — 새 메시지가 오면 가능")
        } catch (e: RuntimeException) {
            ReplyResult("발송 실패: ${e.javaClass.simpleName}")
        }
    }
}
