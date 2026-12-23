package io.talkbridge.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.Normalizer

object RoomName {
    /** 보이는 글자가 같으면 같은 이름. 앞뒤와 연속된 공백, 자모 분리형(NFD) 차이만 무시한다. */
    fun normalize(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).replace(Regex("""[\s\u00A0]+"""), " ").trim()
    fun same(a: String, b: String) = normalize(a).let { it.isNotEmpty() && it == normalize(b) }

    enum class Match { NONE, LOOSE, EXACT }

    private val COUNT = Regex("""^(.+?)(?:\s+(\d{1,4})|\s*[(\[](\d{1,4})[)\]])\s*명?$""")
    private val INVISIBLE = Regex("""[\s\u200B-\u200F\u2060\uFEFF]+""")
    private fun key(s: String) = normalize(s).replace(INVISIBLE, "")

    /** "어벤져스 3", "어벤져스 (3)", "어벤져스 3명" → 이름과 인원수. 붙여 쓴 "가족방2"는 이름의 일부로 본다. */
    fun split(s: String): Pair<String, Int?> {
        val n = normalize(s)
        val (base, a, b) = COUNT.matchEntire(n)?.destructured ?: return n to null
        return base to (a + b).toInt()
    }

    /**
     * 설정한 이름 [wanted] 와 화면의 이름 [shown] 을 비교한다.
     * LOOSE 는 띄어쓰기만 다르거나, 화면 쪽에 인원수가 붙은 경우뿐이다. "가족"으로 "가족 모임"을 고르지 않는다.
     * [wanted] 에 인원수를 적었는데 화면이 따로 보여 주면, 같은 숫자가 [around] 에 있어야 한다.
     */
    fun match(wanted: String, shown: String, around: List<String> = emptyList()): Match {
        if (key(wanted).isEmpty() || key(shown).isEmpty()) return Match.NONE
        if (same(wanted, shown)) return Match.EXACT
        val (wb, wc) = split(wanted); val (sb, sc) = split(shown)
        val loose = key(wanted) == key(shown) ||
            sc != null && key(sb) == key(wanted) ||
            wc != null && sc == wc && key(sb) == key(wb) ||
            wc != null && key(shown) == key(wb) && around.any { normalize(it).trim('(', ')', '[', ']', '명', ' ').toIntOrNull() == wc }
        return if (loose) Match.LOOSE else Match.NONE
    }

    /**
     * 쉼표로 나눈 힌트 중 [texts] 에 있는 것의 수. 글 전체, 또는 쉼표·쌍점으로 나눈 한 토막("현인형: 안녕"의 현인형)과 같아야 센다.
     * 후보가 여러 개일 때 고르는 데만 쓰며, 전부 맞을 필요는 없다.
     */
    fun hintScore(hint: String, texts: List<String>): Int {
        val parts = texts.flatMap { t -> listOf(t) + t.split(',', '，', '、', ':', '·') }.map(::key).toSet()
        return hint.split(',', '，', '、').map(::key).filter { it.isNotEmpty() }.distinct().count { it in parts }
    }
}

/** 고정 선톡 방 하나. [hint] 는 같은 이름의 방이 여러 개일 때만 쓰는 단서. 쉼표로 여러 개(예: "현인형,빛나누나" 또는 인원수 "5"). */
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
