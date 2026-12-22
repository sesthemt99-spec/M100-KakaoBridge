package io.talkbridge.watch

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class CheonjiinTest {
    private val keys = listOf("ㄱㅋㄲ", "ㄴㄹ", "ㄷㅌㄸ", "ㅂㅍㅃ", "ㅅㅎㅆ", "ㅈㅊㅉ", "ㅇㅁ")
    private val leads = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
    private val tails = " ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ"
    private val strokesOf = Cheonjiin.VOWELS.entries.associate { it.value to it.key }
    private val partsOf = Cheonjiin.CLUSTERS.entries.associate { it.value to it.key }

    /** 사람이 누르는 것을 흉내 낸다. 같은 키의 자음이 이어질 때만 순환 시간이 지나기를 기다린다. */
    private inner class Typist(val e: Cheonjiin = Cheonjiin()) {
        var now = 0L
        private var last: String? = null
        fun c(ch: Char) = apply {
            val k = keys.first { ch in it }
            now += if (k == last) Cheonjiin.CYCLE_MS + 1 else 50
            repeat(k.indexOf(ch) + 1) { e.consonant(k, now); now += 50 }
            last = k
        }
        fun v(strokes: String) = apply { strokes.forEach { e.stroke(it) }; last = null }
        fun type(text: String) = apply {
            for (ch in text) if (ch in '가'..'힣') {
                val i = ch - '가'
                c(leads[i / 588]); v(strokesOf.getValue('ㅏ' + i % 588 / 28))
                val t = tails[i % 28]
                if (t != ' ') (partsOf[t] ?: "$t").forEach { c(it) }
            } else { e.type("$ch"); last = null }
        }
        fun back(n: Int = 1) = apply { repeat(n) { e.backspace() }; last = null }
        val text get() = e.text
    }
    private fun typed(s: String) = Typist().type(s).text

    @Test fun strokesMakeEveryVowel() {
        val expected = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"
        assertEquals("모음 21개 전부", expected.toSet(), Cheonjiin.VOWELS.values.toSet())
        for ((strokes, vowel) in Cheonjiin.VOWELS) {
            assertEquals("$vowel", Typist().v(strokes).text)
            assertEquals(('아' + (vowel - 'ㅏ') * 28).toString(), Typist().c('ㅇ').v(strokes).text)
        }
    }

    @Test fun diphthongsBuildUpStepByStep() {
        fun steps(s: String) = Typist().c('ㄱ').let { t -> s.map { t.v("$it").text } }
        assertEquals(listOf("ㄱㆍ", "고", "괴", "과", "괘"), steps("ㆍㅡㅣㆍㅣ"))
        assertEquals(listOf("그", "구", "규", "궈", "궤"), steps("ㅡㆍㆍㅣㅣ"))
        assertEquals(listOf("그", "구", "귀"), steps("ㅡㆍㅣ"))
        assertEquals(listOf("그", "긔"), steps("ㅡㅣ"))
        assertEquals(listOf("ㄱㆍ", "ㄱㆍㆍ", "겨", "계"), steps("ㆍㆍㅣㅣ"))
        assertEquals("세 번째 ㆍ는 처음으로", listOf("기", "가", "갸", "가"), steps("ㅣㆍㆍㆍ"))
    }

    @Test fun strokeThatDoesNotFitStartsANewVowel() = assertEquals("가ㅡ", Typist().c('ㄱ').v("ㅣㆍㅡ").text)

    @Test fun consonantsCycleWithinTheTimeLimit() {
        for (k in keys) {
            val e = Cheonjiin()
            for (i in 0..k.length) { e.consonant(k, i * 100L); assertEquals("${k[i % k.length]}", e.text) }
        }
    }

    @Test fun sameKeyAfterThePauseIsANewConsonant() {
        val e = Cheonjiin()
        e.consonant("ㄱㅋㄲ", 0); assertTrue(e.isCycling(900)); assertFalse(e.isCycling(901))
        e.consonant("ㄱㅋㄲ", 901)
        assertEquals("ㄱㄱ", e.text)
        assertEquals("학교", typed("학교")); assertEquals("안녕", typed("안녕"))
    }

    @Test fun otherKeysEndTheCycle() {
        val e = Cheonjiin()
        e.consonant("ㄱㅋㄲ", 0); e.stroke('ㅣ'); e.consonant("ㄱㅋㄲ", 10)
        assertEquals("긱", e.text)
        e.backspace(); e.consonant("ㄱㅋㄲ", 20)
        assertEquals("지운 뒤에는 처음 글자부터", "긱", e.text)
    }

    @Test fun cyclingMovesBetweenFinalAndNextSyllable() {
        val e = Typist().c('ㄱ').v("ㅣㆍ").e
        fun press(k: String, n: Int) = (1..n).map { e.consonant(k, 5000L + it); e.text }
        assertEquals("ㄸ은 받침이 될 수 없다", listOf("갇", "같", "가ㄸ", "갇"), press("ㄷㅌㄸ", 4))
        val f = Typist().type("갑").e
        assertEquals(listOf("값", "갑ㅎ", "갑ㅆ", "값"), (1..4).map { f.consonant("ㅅㅎㅆ", 5000L + it); f.text })
    }

    @Test fun everyClusterFinal() {
        val words = mapOf('ㄳ' to "넋", 'ㄵ' to "앉", 'ㄶ' to "많", 'ㄺ' to "닭", 'ㄻ' to "삶", 'ㄼ' to "넓",
            'ㄽ' to "곬", 'ㄾ' to "핥", 'ㄿ' to "읊", 'ㅀ' to "잃", 'ㅄ' to "값")
        assertEquals(Cheonjiin.CLUSTERS.values.toSet(), words.keys)
        words.values.forEach { assertEquals(it, typed(it)) }
        assertEquals("겹받침이 안 되면 다음 글자로", "각ㄴ", Typist().type("각").c('ㄴ').text)
    }

    @Test fun finalMovesToNextSyllableBeforeAVowel() {
        assertEquals("가나", Typist().type("간").v("ㅣㆍ").text)
        assertEquals("겹받침은 뒤엣것만", "달가", Typist().type("닭").v("ㅣㆍ").text)
        assertEquals("쌍자음은 통째로", "이써", Typist().type("있").v("ㆍㅣ").text)
        assertEquals("ㆍ부터 넘어간다", "가ㄴㆍ", Typist().type("간").v("ㆍ").text)
        assertEquals("앉아", typed("앉아")); assertEquals("없어요", typed("없어요"))
    }

    @Test fun backspaceRemovesOnePartAtATime() {
        val t = Typist().type("닭")
        assertEquals(listOf("달", "다", "디", "ㄷ", "", ""), (1..6).map { t.back().text })
        val v = Typist().type("왜")
        assertEquals(listOf("와", "외", "오", "ㅇㆍ", "ㅇ", ""), (1..6).map { v.back().text })
    }

    @Test fun backspaceUndoesTheMovedFinal() {
        val t = Typist().type("간").v("ㅣㆍ")
        assertEquals(listOf("가니", "간", "가"), (1..3).map { t.back().text })
        assertEquals("닭", Typist().type("닭").v("ㅣ").back().text)
        assertEquals("되돌린 뒤 이어 쓰기", "갅", Typist().type("간").v("ㅣ").back().c('ㅈ').text)
    }

    @Test fun backspaceOnFinishedTextRemovesWholeCharacters() {
        val t = Typist().type("값 네")
        t.back(4); assertEquals("값 ", t.text)
        t.back(); assertEquals("값", t.text)
        t.back(); assertEquals("", t.text)
        assertEquals("이모지는 통째로", "a", Cheonjiin("a😀").apply { backspace() }.text)
        assertEquals("", Cheonjiin().apply { backspace() }.text)
    }

    @Test fun spaceDigitsAndSymbolsFinishComposition() {
        val e = Typist().type("간").e
        e.type(" "); e.stroke('ㅣ')
        assertEquals("간 ㅣ", e.text)
        val s = Cheonjiin("네")
        assertEquals(listOf("네.", "네?", "네!", "네,", "네."), (1..5).map { s.symbols(".?!,", it * 10L); s.text })
    }

    @Test fun existingTextIsKeptAndLengthIsLimited() {
        assertEquals("네 가", Typist(Cheonjiin("네 ")).type("가").text)
        val e = Cheonjiin("가나", maxLength = 3)
        e.consonant("ㄷㅌㄸ", 0); e.stroke('ㅣ'); e.consonant("ㅂㅍㅃ", 0)
        assertEquals("조합은 길이가 늘지 않으면 계속된다", "가나딥", e.text)
        e.type("!"); e.consonant("ㄱㅋㄲ", 0)
        assertEquals("가나딥", e.text)
    }

    @Test fun everyHangulSyllableCanBeTyped() {
        for (c in '가'..'힣') assertEquals("$c", typed("$c"))
    }

    @Test fun randomSentencesRoundTrip() {
        val r = Random(20261223)
        repeat(3000) {
            val s = buildString { repeat(r.nextInt(1, 12)) { append(if (r.nextInt(6) == 0) ' ' else '가' + r.nextInt(11172)) } }
            val t = Typist().type(s)
            assertEquals(s, t.text)
            var guard = 0
            while (t.text.isNotEmpty()) { t.back(); assertTrue(guard++ < 200) }
        }
    }

    @Test fun everydayReplies() = listOf("지금 가는 중이에요", "괜찮아요", "뭐 해?", "웬일이야!", "읽었어", "까똑", "의자 옆에 뒀어", "얘기했어", "꽃밭")
        .forEach { assertEquals(it, typed(it)) }
}
