package io.talkbridge.watch

/**
 * 천지인 한글 조합 엔진. Android 에 의존하지 않는 순수 Kotlin 이라 JVM 에서 그대로 테스트한다.
 *
 * - 모음은 ㅣ ㆍ ㅡ 획을 이어 만든다: ㅣㆍ=ㅏ, ㆍㅡㅣㆍ=ㅘ, ㅡㆍㆍㅣ=ㅝ
 * - 자음 키를 [cycleMs] 안에 다시 누르면 글자가 순환한다: ㄱ→ㅋ→ㄲ→ㄱ
 *   같은 키의 자음을 이어 쓰려면(예: "학교"의 ㄱㄱ) 그 시간이 지난 뒤 누른다.
 * - 받침 뒤에 모음이 오면 마지막 받침이 다음 글자의 초성이 된다(연음).
 * - 지우기는 조합 중인 글자에서는 획/낱자 단위, 끝난 글자에서는 글자 단위다.
 *
 * 입력 위치는 항상 글 끝이다.
 */
class Cheonjiin(initial: String = "", private val maxLength: Int = Int.MAX_VALUE, private val cycleMs: Long = CYCLE_MS) {

    /** 조합 중인 글자. vowel 은 획의 나열, tail 은 받침 낱자 0~2개. */
    private data class Syllable(val lead: Char? = null, val vowel: String = "", val tail: String = "") {
        val isEmpty get() = lead == null && vowel.isEmpty()

        override fun toString(): String {
            val v = VOWELS[vowel]
            if (lead == null) return v?.toString() ?: vowel.toDots()
            if (vowel.isEmpty()) return lead.toString()
            if (v == null) return lead + vowel.toDots()             // 아직 모음이 안 된 ㆍ, ㆍㆍ
            val t = if (tail.length == 2) CLUSTERS.getValue(tail) else tail.firstOrNull()
            return (0xAC00 + (LEADS.indexOf(lead) * 21 + (v - 'ㅏ')) * 28 + if (t == null) 0 else TAILS.indexOf(t) + 1).toChar().toString()
        }

        private fun String.toDots() = map { DOT }.joinToString("")
    }

    /**
     * [split]: 연음으로 [current] 에 받침을 넘겨주기 전의 글자.
     * 모음을 다 지우면 이 글자로 되돌린다: 간 → 가나 → (지우기) → 간
     */
    private data class State(val done: String, val current: Syllable = Syllable(), val split: Syllable? = null) {
        val text get() = done + if (current.isEmpty) "" else current.toString()
        fun commit() = State(text)
    }

    private var state = State(initial.take(maxLength))
    private var cycleKey: String? = null
    private var cycleIndex = 0
    private var cycleAt = 0L
    private var cycleBase = state

    val text: String get() = state.text

    /** 같은 키를 다시 누르면 글자가 바뀌는 상태인지. 화면에서 밑줄로 보여 준다. */
    fun isCycling(now: Long) = cycleKey != null && now - cycleAt <= cycleMs

    /** 자음 키. [letters] 는 순환 순서이며 키를 구분하는 값이기도 하다. 예: "ㄱㅋㄲ" */
    fun consonant(letters: String, now: Long) = cycle(letters, now) { base, c -> addConsonant(base, c) }

    /** 여러 문장부호가 순환하는 키. 예: ".?!," */
    fun symbols(letters: String, now: Long) = cycle(letters, now) { base, c -> State(base.text + c) }

    /** 모음 획: [I](ㅣ), [DOT](ㆍ), [EU](ㅡ) */
    fun stroke(s: Char) {
        require(s == I || s == DOT || s == EU) { "not a stroke: $s" }
        endCycle()
        update(addStroke(state, s))
    }

    /** 조합을 끝내고 글자를 그대로 붙인다. (띄어쓰기, 숫자, 기호) */
    fun type(s: String) {
        endCycle()
        update(State(state.text + s))
    }

    fun backspace() {
        endCycle()
        val (done, cur, split) = state
        state = when {
            cur.tail.isNotEmpty() -> state.copy(current = cur.copy(tail = cur.tail.dropLast(1)))
            cur.vowel.length == 1 && split != null -> State(done.dropLast(1), split)
            cur.vowel.isNotEmpty() -> state.copy(current = cur.copy(vowel = cur.vowel.dropLast(1)))
            cur.lead != null -> State(done)
            done.length >= 2 && done[done.length - 1].isLowSurrogate() && done[done.length - 2].isHighSurrogate() -> State(done.dropLast(2))
            else -> State(done.dropLast(1))
        }
    }

    private inline fun cycle(letters: String, now: Long, apply: (State, Char) -> State) {
        if (cycleKey == letters && isCycling(now)) {
            cycleIndex = (cycleIndex + 1) % letters.length
        } else {
            cycleBase = state; cycleIndex = 0
        }
        // 매번 누르기 전 상태에서 다시 계산하므로 받침 ↔ 새 글자 전환(갇 → 같 → 가ㄸ → 갇)도 저절로 맞는다.
        val ok = update(apply(cycleBase, letters[cycleIndex]))
        cycleKey = if (ok) letters else null
        cycleAt = now
    }

    private fun endCycle() { cycleKey = null }

    private fun update(next: State): Boolean {
        if (next.text.length > maxLength) return false
        state = next
        return true
    }

    private fun addConsonant(s: State, c: Char): State {
        val cur = s.current
        if (cur.lead != null && cur.vowel in VOWELS) {
            if (cur.tail.isEmpty() && c in TAILS) return s.copy(current = cur.copy(tail = c.toString()))
            if (cur.tail + c in CLUSTERS) return s.copy(current = cur.copy(tail = cur.tail + c))
        }
        return State(s.text, Syllable(lead = c))
    }

    private fun addStroke(s: State, stroke: Char): State {
        val cur = s.current
        if (cur.tail.isNotEmpty()) {
            val rest = cur.copy(tail = cur.tail.dropLast(1))
            return State(s.done + rest, Syllable(cur.tail.last(), stroke.toString()), split = cur)
        }
        val v = cur.vowel + stroke
        // ㆍ를 세 번 누르면 처음으로: ㅏ → ㅑ → ㅏ, ㅜ → ㅠ → ㅜ
        val joined = if (v.endsWith("$DOT$DOT$DOT")) v.dropLast(2) else v
        if (joined in VOWELS || joined == "$DOT" || joined == "$DOT$DOT") return s.copy(current = cur.copy(vowel = joined))
        return State(s.text, Syllable(vowel = stroke.toString()))
    }

    companion object {
        const val I = 'ㅣ'
        const val DOT = 'ㆍ'
        const val EU = 'ㅡ'
        const val CYCLE_MS = 900L

        private const val LEADS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
        private const val TAILS = "ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ"

        internal val VOWELS: Map<String, Char> = mapOf(
            "ㅣ" to 'ㅣ', "ㅡ" to 'ㅡ', "ㅡㅣ" to 'ㅢ',
            "ㅣㆍ" to 'ㅏ', "ㅣㆍㆍ" to 'ㅑ', "ㅣㆍㅣ" to 'ㅐ', "ㅣㆍㆍㅣ" to 'ㅒ',
            "ㆍㅣ" to 'ㅓ', "ㆍㆍㅣ" to 'ㅕ', "ㆍㅣㅣ" to 'ㅔ', "ㆍㆍㅣㅣ" to 'ㅖ',
            "ㆍㅡ" to 'ㅗ', "ㆍㆍㅡ" to 'ㅛ', "ㆍㅡㅣ" to 'ㅚ', "ㆍㅡㅣㆍ" to 'ㅘ', "ㆍㅡㅣㆍㅣ" to 'ㅙ',
            "ㅡㆍ" to 'ㅜ', "ㅡㆍㆍ" to 'ㅠ', "ㅡㆍㅣ" to 'ㅟ', "ㅡㆍㆍㅣ" to 'ㅝ', "ㅡㆍㆍㅣㅣ" to 'ㅞ'
        )
        internal val CLUSTERS: Map<String, Char> = mapOf(
            "ㄱㅅ" to 'ㄳ', "ㄴㅈ" to 'ㄵ', "ㄴㅎ" to 'ㄶ', "ㄹㄱ" to 'ㄺ', "ㄹㅁ" to 'ㄻ', "ㄹㅂ" to 'ㄼ',
            "ㄹㅅ" to 'ㄽ', "ㄹㅌ" to 'ㄾ', "ㄹㅍ" to 'ㄿ', "ㄹㅎ" to 'ㅀ', "ㅂㅅ" to 'ㅄ'
        )
    }
}
