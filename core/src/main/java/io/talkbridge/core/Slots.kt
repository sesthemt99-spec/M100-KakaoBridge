package io.talkbridge.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.Normalizer

object RoomName {
    /** 보이는 글자가 같으면 같은 이름. 앞뒤와 연속된 공백, 자모 분리형(NFD) 차이만 무시한다. */
    fun normalize(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).replace(Regex("""[\s\u00A0]+"""), " ").trim()
    fun same(a: String, b: String) = normalize(a).let { it.isNotEmpty() && it == normalize(b) }
}

/** 고정 선톡 방 하나. [hint] 는 같은 이름의 방을 가려낼 때 목록에서 함께 보여야 하는 글(예: 인원수 "5"). */
data class Slot(val number: Int, val name: String = "", val hint: String = "", val enabled: Boolean = false)

/** 선톡 방 목록. 번호는 1~3 고정이라 네 번째는 만들 수 없다. */
class Slots private constructor(private val list: List<Slot>) {
    constructor() : this((1..MAX).map { Slot(it) })

    val all: List<Slot> get() = list
    val enabled: List<Slot> get() = list.filter { it.enabled }

    /** 켜져 있는 슬롯만. 번호가 범위를 벗어나거나 꺼져 있으면 null. */
    fun active(number: Int): Slot? = list.firstOrNull { it.number == number && it.enabled }

    /** 바꾼 목록을 돌려준다. 규칙에 맞지 않으면 IllegalArgumentException(메시지는 화면에 보일 이유). */
    fun with(slot: Slot): Slots {
        require(slot.number in 1..MAX) { "고정 방은 최대 ${MAX}개입니다" }
        val s = slot.copy(name = RoomName.normalize(slot.name), hint = RoomName.normalize(slot.hint))
        require(!s.enabled || s.name.isNotEmpty()) { "방 이름을 입력하세요" }
        require(s.name.length <= ChatMessage.MAX_NAME && s.hint.length <= 40) { "이름이나 힌트가 너무 깁니다" }
        require(!s.enabled || list.none { it.number != s.number && it.enabled && it.name == s.name && it.hint == s.hint }) { "다른 슬롯과 같은 방입니다" }
        return Slots(list.map { if (it.number == s.number) s else it })
    }

    fun toJson(): String = JSONArray().also { a ->
        list.forEach { a.put(JSONObject().put("n", it.number).put("name", it.name).put("hint", it.hint).put("on", it.enabled)) }
    }.toString()

    companion object {
        const val MAX = 3

        /** 저장된 값이 깨졌거나 규칙에 맞지 않는 항목은 버린다. */
        fun fromJson(s: String?): Slots {
            var r = Slots()
            try {
                val a = JSONArray(s ?: return r)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    try { r = r.with(Slot(o.optInt("n"), o.optString("name"), o.optString("hint"), o.optBoolean("on"))) } catch (_: IllegalArgumentException) {}
                }
            } catch (_: JSONException) {}
            return r
        }
    }
}

/**
 * 선톡 중복 발송 잠금.
 * - 한 번에 하나만 진행한다.
 * - 같은 방에 같은 글은 [windowMs] 안에 다시 보내지 않는다. 보내기 전에 실패한 것은 바로 다시 할 수 있다.
 */
class SendGuard(private val now: () -> Long, private val windowMs: Long = WINDOW_MS) {
    enum class Verdict { OK, BUSY, DUPLICATE }

    private var running: String? = null
    private val sent = HashMap<String, Long>()
    private fun key(slot: Slot, text: String) = "${slot.name}\u0000${slot.hint}\u0000${text.trim()}"

    @Synchronized fun begin(slot: Slot, text: String): Verdict {
        val t = now()
        sent.values.removeAll { t - it !in 0 until windowMs }
        val k = key(slot, text)
        return when {
            k == running || k in sent -> Verdict.DUPLICATE
            running != null -> Verdict.BUSY
            else -> { running = k; Verdict.OK }
        }
    }

    /** [maybeSent]: 보냈거나, 전송을 누른 뒤 결과를 확인하지 못했을 때 true. */
    @Synchronized fun end(slot: Slot, text: String, maybeSent: Boolean) {
        running = null
        if (maybeSent) sent[key(slot, text)] = now()
    }

    companion object { const val WINDOW_MS = 30_000L }
}
