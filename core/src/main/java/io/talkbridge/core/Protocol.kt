package io.talkbridge.core

import org.json.JSONObject

/** 휴대폰 → 워치로 가는 대화 메시지. id 는 내용에서 계산되므로 재전송돼도 같다. */
data class ChatMessage(
    val room: String,
    val roomName: String,
    val group: Boolean,
    val sender: String,
    val text: String,
    val ts: Long,
    val canReply: Boolean
) {
    val id: String = Crypto.hex(Crypto.sha256("$room\u0000$sender\u0000$text\u0000$ts".toByteArray(Charsets.UTF_8))).take(24)

    fun toJson(seq: Long): JSONObject = JSONObject().put("t", "msg").put("seq", seq).put("room", room).put("rn", roomName)
        .put("g", group).put("s", sender).put("x", text).put("ts", ts).put("cr", canReply)

    companion object {
        const val MAX_NAME = 80
        const val MAX_TEXT = 2000
        fun of(room: String, roomName: String, group: Boolean, sender: String, text: String, ts: Long, canReply: Boolean) =
            ChatMessage(room, roomName.clip(MAX_NAME), group, sender.clip(MAX_NAME), text.clip(MAX_TEXT), ts, canReply)

        fun fromJson(o: JSONObject) = ChatMessage(
            o.getString("room"), o.optString("rn"), o.optBoolean("g"), o.optString("s"),
            o.optString("x"), o.getLong("ts"), o.optBoolean("cr")
        )

        /** 이모지(서로게이트 쌍) 중간에서 자르지 않는다. */
        private fun String.clip(max: Int): String {
            if (length <= max) return this
            val end = if (this[max - 1].isHighSurrogate()) max - 1 else max
            return substring(0, end) + "…"
        }
    }
}

const val MAX_REPLY = 1000

/** 답장 결과. error 가 null 이면 성공. */
data class ReplyResult(val error: String?) {
    val ok get() = error == null
    companion object { val OK = ReplyResult(null) }
}
