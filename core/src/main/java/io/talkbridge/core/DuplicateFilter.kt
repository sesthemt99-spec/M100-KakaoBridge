package io.talkbridge.core

/**
 * 카카오톡은 같은 메시지로 알림을 여러 번 갱신한다(요약 갱신, 답장 버튼 추가 등).
 * - exactTime: 메시지 자체의 시각을 알면 (방,발신자,본문,시각)이 같을 때만 중복이다.
 *   그래서 "ㅋㅋ"를 연달아 보내도 각각 전달된다.
 * - 시각을 모르면 [windowMs] 안에 같은 내용이 다시 올 때 중복으로 본다.
 */
class DuplicateFilter(private val capacity: Int = 500, private val windowMs: Long = 2000) {
    private val seen = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Long>) = size > capacity
    }

    @Synchronized fun isNew(room: String, sender: String, text: String, ts: Long, exactTime: Boolean): Boolean {
        val base = "$room\u0000$sender\u0000$text"
        if (exactTime) return seen.put("$base\u0000$ts", ts) == null
        val prev = seen.put(base, ts)
        return prev == null || Math.abs(ts - prev) > windowMs
    }
}
