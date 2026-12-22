package io.talkbridge.phone

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import io.talkbridge.core.ReplyCache
import io.talkbridge.core.ReplyResult

/**
 * 방마다 가장 최근의 알림 답장 세션(RemoteInput + PendingIntent)으로 답장한다.
 * 보낸 뒤에도 세션을 유지하므로 새 알림이 없어도 이어서 보낼 수 있다.
 */
class ReplyRegistry(private val context: Context, now: () -> Long = SystemClock::elapsedRealtime) {
    private val cache = ReplyCache<Notification.Action>(now)

    fun remember(room: String, name: String, action: Notification.Action) = cache.put(room, name, action)
    fun has(room: String) = cache.find(room) is ReplyCache.Lookup.Found

    fun send(room: String, text: String): ReplyResult = when (val l = cache.find(room)) {
        is ReplyCache.Lookup.Found -> fire(room, l.session, text)
        ReplyCache.Lookup.Missing -> ReplyResult("답장 세션 없음 — 이 방에 새 메시지가 오면 가능", "noSession")
        ReplyCache.Lookup.Expired -> ReplyResult("답장 세션 만료(24시간 지남) — 새 메시지가 오면 가능", "sessionExpired")
        ReplyCache.Lookup.Closed -> CLOSED
    }

    /** 이름이 같은 방이 정확히 하나이고 세션이 살아 있을 때만 보낸다. 아니면 null. */
    fun sendByName(name: String, text: String): ReplyResult? = cache.roomNamed(name)?.takeIf(::has)?.let { send(it, text) }

    private fun fire(room: String, action: Notification.Action, text: String): ReplyResult {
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
            cache.close(room, action)
            CLOSED
        } catch (e: RuntimeException) {
            ReplyResult("발송 실패: ${e.javaClass.simpleName}", "sendFailed")
        }
    }

    private companion object { val CLOSED = ReplyResult("카톡이 답장 세션을 닫음 — 새 메시지가 오면 가능", "sessionClosed") }
}
