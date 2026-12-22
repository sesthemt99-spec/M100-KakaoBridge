package io.talkbridge.phone

import android.app.Notification
import android.app.RemoteInput
import android.graphics.drawable.Icon
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import io.talkbridge.core.Crypto

/** 알림 하나에서 뽑아낸 메시지. */
data class ParsedMessage(
    val room: String, val roomName: String, val group: Boolean,
    val sender: String, val text: String, val ts: Long, val exactTime: Boolean,
    val icon: Icon? = null
)

class ParsedNotification(val messages: List<ParsedMessage>, val room: String, val roomName: String, val reply: Notification.Action?)

/**
 * 카카오톡 알림 형식은 공개된 규격이 아니고 버전마다 바뀐다. 그래서 두 단계로 읽는다.
 *  1) MessagingStyle 이 있으면 발신자/본문/시각을 구조 그대로 읽는다.
 *  2) 없으면 title=발신자, text=본문, subText/summaryText=단톡방 이름으로 해석한다.
 */
object NotificationParser {
    const val KAKAO = "com.kakao.talk"

    fun parse(sbn: StatusBarNotification): ParsedNotification? {
        val n = sbn.notification
        val skip = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
        if (n.flags and skip != 0) return null
        val x = n.extras
        val title = x.getCharSequence(Notification.EXTRA_TITLE).clean()
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)

        val roomTitle = style?.conversationTitle.clean()
            ?: x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE).clean()
            ?: x.getCharSequence(Notification.EXTRA_SUB_TEXT).clean()
            ?: x.getCharSequence(Notification.EXTRA_SUMMARY_TEXT).clean()
        val roomName = roomTitle ?: title ?: return null
        val group = roomTitle != null || style?.isGroupConversation == true
        val room = roomKey(sbn, roomName)

        val all = style?.messages.orEmpty()
        // person == null 은 "내가 보낸 것"이라는 뜻이다. 전부 null 이면 앱이 발신자를 안 채운 것으로 본다.
        val senderless = all.all { it.person == null }
        val fromStyle = all.filter { senderless || it.person != null }.mapNotNull { m ->
            val text = m.text.clean() ?: return@mapNotNull null
            val exact = m.timestamp > 0
            ParsedMessage(room, roomName, group, m.person?.name.clean() ?: title ?: roomName, text,
                if (exact) m.timestamp else sbn.postTime, exact, personIcon(m) ?: n.getLargeIcon())
        }
        val messages = if (all.isNotEmpty()) fromStyle else {
            val text = (x.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: x.getCharSequence(Notification.EXTRA_TEXT)).clean()
                ?: return null
            val exact = n.`when` > 0
            listOf(ParsedMessage(room, roomName, group, title ?: roomName, text, if (exact) n.`when` else sbn.postTime, exact, n.getLargeIcon()))
        }
        return ParsedNotification(messages, room, roomName, findReply(n))
    }

    private fun personIcon(m: NotificationCompat.MessagingStyle.Message): Icon? =
        try { m.person?.icon?.toIcon(null) } catch (e: RuntimeException) { null }

    /** 대화방을 구분하는 안정적인 키. 원본 식별자는 기기 밖으로 내보내지 않도록 해시한다. */
    private fun roomKey(sbn: StatusBarNotification, roomName: String): String {
        val shortcut = if (Build.VERSION.SDK_INT >= 26) sbn.notification.shortcutId else null
        val raw = if (!shortcut.isNullOrEmpty()) "s|$shortcut" else "n|${sbn.tag}|${sbn.id}|$roomName"
        return Crypto.hex(Crypto.sha256("${sbn.packageName}|$raw".toByteArray())).take(20)
    }

    /** 자유 입력 RemoteInput 이 달린 액션. 일반 액션에 없으면 웨어러블 확장 액션에서도 찾는다. */
    fun findReply(n: Notification): Notification.Action? {
        val actions = n.actions.orEmpty().toList() + Notification.WearableExtender(n).actions
        val candidates = actions.filter { a -> a.actionIntent != null && a.remoteInputs.orEmpty().any(RemoteInput::getAllowFreeFormInput) }
        return candidates.firstOrNull { Build.VERSION.SDK_INT >= 28 && it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
            ?: candidates.firstOrNull { val t = it.title?.toString().orEmpty(); "답장" in t || t.contains("reply", true) }
            ?: candidates.firstOrNull()
    }

    private fun CharSequence?.clean(): String? = this?.toString()?.trim()?.takeIf { it.isNotEmpty() }
}
