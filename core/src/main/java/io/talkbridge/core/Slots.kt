package io.talkbridge.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.text.Normalizer

object RoomName {
    /** 보이는 글자가 같으면 같은 이름. 앞뒤와 연속된 공백, 자모 분리형(NFD) 차이만 무시한다. */
    /**
     * 화면에 보이지 않는 글자: 글 방향 제어(U+2066~2069 등), 폭 없는 공백, 글 속 아이콘 자리(U+FFFC), 아이콘 글꼴, 한글 채움 문자.
     * 앱이 제목 앞뒤에 넣는 경우가 있어 뺀다. 이모지를 잇는 글자(U+200D)는 남긴다.
     */
    private val HIDDEN = Regex("[\u00AD\u061C\u115F\u1160\u180E\u200B\u200E\u200F\u202A-\u202E\u2060-\u2069\u3164\uE000-\uF8FF\uFEFF\uFFA0\uFFF9-\uFFFC]")
    private val SPACES = Regex("""[\s\p{Z}]+""")
    fun normalize(s: String) = Normalizer.normalize(s.replace(HIDDEN, ""), Normalizer.Form.NFC).replace(SPACES, " ").trim()
    fun same(a: String, b: String) = normalize(a).let { it.isNotEmpty() && it == normalize(b) }

    private val COUNT = Regex("""^(.+?)(?:\s+(\d{1,4})|\s*[(\[](\d{1,4})[)\]])\s*명?$""")
    private val INVISIBLE = Regex("""[\s\p{Z}\p{Cf}\x{FE00}-\x{FE0F}]+""")
    private val DECORATION = Regex("""[\p{P}\p{C}\p{Z}|]*""")
    /** 비교용: 띄어쓰기와 보이지 않는 글자를 모두 뺀다. */
    fun key(s: String) = normalize(s).replace(INVISIBLE, "")

    /** "어벤져스 3", "어벤져스 (3)", "어벤져스 3명" → 이름과 인원수. 붙여 쓴 "가족방2"와 숫자뿐인 "1004"는 이름으로 본다. */
    fun split(s: String): Pair<String, Int?> {
        val n = normalize(s)
        val (base, a, b) = COUNT.matchEntire(n)?.destructured ?: return n to null
        return base to (a + b).toInt()
    }

    /** 비교와 검증에 쓰는 방 제목: 공백을 정리하고 끝의 인원수를 뺀다. "어벤져스 3" → "어벤져스" */
    fun normalizeRoomTitle(title: String): String = split(title).first

    /** 목록의 한 줄이 설정한 이름과 얼마나 맞는지. 뒤로 갈수록 확실하다. */
    enum class Grade {
        NONE,
        /** 인원수나 띄어쓰기를 정리하면 같다. */
        NORMALIZED,
        /** 인원수 없이 적은 이름이 그대로 보인다. */
        NAME,
        /** 적은 인원수까지 같다. */
        FULL
    }

    /** [count] 는 이름 옆에 따로 표시된 인원수. 있으면 [label] 끝의 숫자는 이름의 일부다("1학년 3" + 25명). */
    fun grade(wanted: String, label: String, count: Int?): Grade {
        if (key(wanted).isEmpty() || key(label).isEmpty()) return Grade.NONE
        val (wb, wc) = split(wanted)
        if (wc != null && (same(label, wanted) || count == wc && same(label, wb))) return Grade.FULL
        if (wc == null && same(label, wanted)) return Grade.NAME
        val base = key(if (count != null) label else normalizeRoomTitle(label))
        return if (base == key(wanted) || base == key(wb) || key(label) == key(wanted)) Grade.NORMALIZED else Grade.NONE
    }

    /**
     * 열린 방의 제목 글 하나가 그 방의 것인지. 인원수는 보지 않는다. [row] 는 목록에서 고른 줄의 이름.
     * 카톡은 제목에 인원수를 붙여 "어벤져스3명"으로 준다. 따로 알고 있는 인원수 [count] 가 있으면 그 숫자일 때만 뺀다.
     * 그래야 43명인 "가족"과 3명인 "가족4"(둘 다 "가족43명")를 헷갈리지 않는다.
     */
    fun titleMatches(wanted: String, row: String, title: String, count: Int? = null): Boolean {
        val t = title.replace(Regex(""",\s*(참여자\s*)?\d{1,4}\s*명.*$"""), "")          // 화면 낭독용 "어벤져스, 3명 참여 중"
        val names = setOf(key(wanted), key(normalizeRoomTitle(wanted)), key(row)) - ""
        val attached = if (count != null) key(t).removeSuffix("${count}명") else key(t).replace(Regex("""(?<=\D)\d{1,4}명$"""), "")
        return listOf(key(t), key(normalizeRoomTitle(t)), attached).any { k ->
            // 이름 앞뒤에 구분점 같은 기호만 붙은 것은 같은 제목이다. 글자, 숫자, 이모지가 더 있으면 다른 방이다.
            names.any { n -> k == n || k.contains(n) && DECORATION.matches(k.replaceFirst(n, "")) }
        }
    }

    /** 진단용: 글의 내용은 숨기고 글자 종류만 보여 준다. 보이지 않는 글자는 코드로 적는다. "\u2068가족 4" → "[2068]한2_숫1" */
    fun shape(s: String): String {
        val kinds = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            val c = s.codePointAt(i); i += Character.charCount(c)
            kinds += when {
                c in 0xAC00..0xD7A3 || c in 0x3131..0x318E && c != 0x3164 -> "한"
                Character.isDigit(c) -> "숫"
                Character.isLetter(c) && c != 0x3164 && c != 0x115F && c != 0x1160 && c != 0xFFA0 -> "글"
                c == 0x20 -> "_"
                else -> "[%X]".format(c)
            }
        }
        val out = StringBuilder(); var j = 0
        while (j < kinds.size) {
            var n = 1
            while (j + n < kinds.size && kinds[j + n] == kinds[j]) n++
            out.append(kinds[j]); if (n > 1 || kinds[j] in setOf("한", "숫", "글")) out.append(n)
            j += n
        }
        return out.toString()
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
