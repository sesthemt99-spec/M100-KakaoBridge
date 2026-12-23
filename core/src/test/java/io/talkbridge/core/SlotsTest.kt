package io.talkbridge.core

import org.junit.Assert.*
import org.junit.Test

class SlotsTest {
    private fun reject(why: String, f: () -> Unit) = assertTrue(why in assertThrows(IllegalArgumentException::class.java) { f() }.message!!)

    @Test fun neverMoreThanThree() {
        var s = Slots()
        assertEquals(3, s.all.size); assertTrue("처음에는 모두 꺼져 있다", s.enabled.isEmpty())
        for (i in 1..3) s = s.with(Slot(i, "방$i", enabled = true))
        reject("최대 3개") { s.with(Slot(4, "방4", enabled = true)) }; reject("최대 3개") { s.with(Slot(0, "방0")) }
        assertEquals(3, s.enabled.size)
        val forged = """[{"n":1,"name":"a","on":true},{"n":2,"name":"b","on":true},{"n":3,"name":"c","on":true},{"n":4,"name":"d","on":true},{"n":99,"name":"e","on":true}]"""
        assertEquals("저장값을 고쳐도 세 개까지", listOf("a", "b", "c"), Slots.fromJson(forged).enabled.map { it.name })
    }
    @Test fun onlyEnabledSlotsAreActive() {
        val s = Slots().with(Slot(1, "가족방", enabled = true)).with(Slot(2, "회사"))
        assertEquals("가족방", s.active(1)!!.name); assertNull(s.active(2)); assertNull(s.active(3)); assertNull(s.active(4))
    }
    @Test fun rejectsEmptyAndDuplicateRooms() {
        reject("방 이름") { Slots().with(Slot(1, "  ", enabled = true)) }
        val s = Slots().with(Slot(1, "민수", enabled = true))
        reject("같은 방") { s.with(Slot(2, " 민수 ", enabled = true)) }
        assertEquals("힌트로 구분하면 가능", 2, s.with(Slot(2, "민수", "5", true)).enabled.size)
        assertEquals("꺼 두면 가능", 1, s.with(Slot(2, "민수")).enabled.size)
    }
    @Test fun survivesSavingAndBrokenData() {
        val s = Slots().with(Slot(2, "가족방", "5", true))
        assertEquals(s.all, Slots.fromJson(s.toJson()).all)
        for (b in listOf(null, "", "{", "[1,null]", "[{}]")) assertEquals(Slots().all, Slots.fromJson(b).all)
    }
    @Test fun namesMustMatchExactly() {
        assertTrue(RoomName.same("가족방 ", "가족방")); assertTrue(RoomName.same("우리  가족", "우리\u00A0가족"))
        assertTrue("맥에서 붙여 넣은 자모 분리형", RoomName.same("가족", java.text.Normalizer.normalize("가족", java.text.Normalizer.Form.NFD)))
        for ((a, b) in listOf("가족방" to "가족방2", "민수" to "김민수", "Team" to "team", "" to "", "가족 방" to "가족방")) assertFalse("$a/$b", RoomName.same(a, b))
    }
}

class RoomNameMatchTest {
    private val none = RoomName.Grade.NONE; private val norm = RoomName.Grade.NORMALIZED; private val name = RoomName.Grade.NAME; private val full = RoomName.Grade.FULL

    @Test fun normalizeRoomTitleRemovesOnlyTheMemberCount() {
        for ((a, b) in listOf("어벤져스 3" to "어벤져스", "가족 4" to "가족", "  가족   4 " to "가족", "어벤져스 (3)" to "어벤져스", "어벤져스(3)" to "어벤져스", "가족 4명" to "가족", "1004 5" to "1004",
            "가족" to "가족", "가족방2" to "가족방2", "1004" to "1004", "3" to "3", "(3)" to "(3)", "" to "", "3 반 모임" to "3 반 모임")) assertEquals(a, b, RoomName.normalizeRoomTitle(a))
    }
    @Test fun gradesHowWellARowMatches() {
        assertEquals("실제 화면: 이름 옆에 따로 보이는 인원수", full, RoomName.grade("어벤져스 3", "어벤져스", 3)); assertEquals(name, RoomName.grade("어벤져스", "어벤져스", 3))
        assertEquals(full, RoomName.grade("가족 4", "가족 4", null)); assertEquals(norm, RoomName.grade("가족", "가족 4", null)); assertEquals(norm, RoomName.grade("우리 가족", "우리가족", 4))
        assertEquals("인원이 바뀐 방", norm, RoomName.grade("어벤져스 3", "어벤져스", 5)); assertEquals("인원수를 읽지 못한 방", norm, RoomName.grade("어벤져스 3", "어벤져스", null))
        assertEquals("인원수가 따로 있으면 끝의 숫자는 이름", none, RoomName.grade("1학년 3", "1학년 4", 25)); assertEquals(full, RoomName.grade("1학년 3", "1학년 3", 25))
        for ((w, l) in listOf("가족" to "가족 모임", "가족" to "가족4", "가족" to "우리 가족", "3" to "4", "" to "3")) assertEquals("$w/$l", none, RoomName.grade(w, l, null))
    }
    @Test fun headerIgnoresTheCount() {
        for (t in listOf("어벤져스", "어벤져스 3", "어벤져스 (4)", "어벤져스, 3명 참여 중", " 어벤져스 ")) assertTrue(t, RoomName.titleMatches("어벤져스 3", "어벤져스", t))
        for (t in listOf("어벤져스 모임", "가족", "3", "", "어벤져스2")) assertFalse(t, RoomName.titleMatches("어벤져스 3", "어벤져스", t))
    }
    /** 실기기 진단: 제목 자리의 글이 이름보다 두 글자 길었다. */
    @Test fun hiddenCharactersAroundTheTitleAreIgnored() {
        for (t in listOf("\u2068어벤져스\u2069", "\u202A어벤져스\u202C", "어벤져스 \uFFFC", "\uFFFC\uFFFC어벤져스", "어벤져스\u3164\u3164", "어벤져스 \uE001", "\u200E어벤져스\u200E", "어벤져스 ·", "\u2068어벤져스\u2069 3", "어벤져스 3\uFFFC")) {
            assertEquals("${t.length}", true, RoomName.titleMatches("어벤져스", "어벤져스", t)); assertTrue(RoomName.titleMatches("어벤져스 3", "어벤져스", t))
        }
        for (t in listOf("어벤져스모임", "어벤져스 팀", "새어벤져스", "어벤져스😀", "어벤져스22", "어벤져스 A")) assertFalse(t, RoomName.titleMatches("어벤져스", "어벤져스", t))
        assertEquals("이모지는 깨지 않는다", "👨\u200D👩\u200D👧 가족", RoomName.normalize("👨\u200D👩\u200D👧  가족"))
    }
    /** 실기기 1.4.3 진단으로 확인된 형식: "어벤져스3명"과 "3명"이 나란히 있다. */
    @Test fun attachedMemberCountInTheTitle() {
        for (w in listOf("어벤져스", "어벤져스 3")) { assertTrue(RoomName.titleMatches(w, "어벤져스", "어벤져스3명", 3)); assertTrue(RoomName.titleMatches(w, "어벤져스", "어벤져스3명")) }
        assertTrue("1004방 5명", RoomName.titleMatches("1004방", "1004방", "1004방5명", 5))
        assertTrue("가족4 방의 3명", RoomName.titleMatches("가족4", "가족4", "가족43명", 3)); assertFalse("가족이 아니다", RoomName.titleMatches("가족", "가족", "가족43명", 3)); assertTrue("43명인 가족", RoomName.titleMatches("가족", "가족", "가족43명", 43))
        for (t in listOf("어벤져스모임3명", "어벤져스3", "어벤져스3명모임", "3명")) assertFalse(t, RoomName.titleMatches("어벤져스", "어벤져스", t, 3))
    }
    @Test fun shapeHidesTheText() {
        assertEquals("[2068]한4[2069]", RoomName.shape("\u2068어벤져스\u2069")); assertEquals("한2_숫1", RoomName.shape("가족 4")); assertEquals("글2[1F600][FFFC]", RoomName.shape("ab😀\uFFFC")); assertEquals("", RoomName.shape(""))
    }
    @Test fun hintsAreCountedPerToken() {
        val row = listOf("5", "현인형: 내일 봐", "오전 6:11")
        assertEquals(1, RoomName.hintScore("현인형,빛나누나", row)); assertEquals(2, RoomName.hintScore("현인형, 5", row)); assertEquals(0, RoomName.hintScore("내일", row)); assertEquals(0, RoomName.hintScore("", row))
        assertEquals("같은 힌트를 두 번 세지 않는다", 1, RoomName.hintScore("5,5,,", row))
    }
}

class ReplyCacheTest {
    private var t = 1000L
    private val c = ReplyCache<Any>({ t }, ttlMs = 100, capacity = 3)
    private fun found(room: String) = (c.find(room) as? ReplyCache.Lookup.Found)?.session

    @Test fun keepsSessionForRepeatedReplies() {
        val s = Any(); c.put("r", "민수", s)
        repeat(5) { assertSame(s, found("r")); t += 10 }
        assertTrue(c.find("x") is ReplyCache.Lookup.Missing)
    }
    @Test fun expiresAndIsRenewedByANewNotification() {
        c.put("r", "민수", "old"); t += 100; assertEquals("old", found("r"))
        t += 1; assertTrue(c.find("r") is ReplyCache.Lookup.Expired)
        c.put("r", "민수", "new"); assertEquals("new", found("r"))
        t -= 5000; assertTrue("시계가 뒤로 가면 믿지 않는다", c.find("r") is ReplyCache.Lookup.Expired)
    }
    @Test fun closedSessionIsReportedUntilReplaced() {
        val a = Any(); val b = Any()
        c.put("r", "민수", a); c.close("r", a); assertTrue(c.find("r") is ReplyCache.Lookup.Closed)
        c.put("r", "민수", b); c.close("r", a); assertSame("늦게 도착한 실패가 새 세션을 닫지 않는다", b, found("r"))
    }
    @Test fun oldestRoomIsForgottenFirst() {
        for (i in 1..3) c.put("r$i", "방$i", i); found("r1"); c.put("r4", "방4", 4)
        assertNotNull("최근에 쓴 방은 남는다", found("r1")); assertNull(found("r2"))
    }
    @Test fun nameLookupRefusesToGuess() {
        c.put("a", "민수", 1); assertEquals("a", c.roomNamed(" 민수")); assertNull(c.roomNamed("김민수"))
        c.put("b", "민수", 2); assertNull("같은 이름이 둘이면 고르지 않는다", c.roomNamed("민수"))
    }
}

class SendGuardTest {
    private var t = 0L
    private val g = SendGuard({ t }, 1000)
    private val a = Slot(1, "가족방", enabled = true); private val b = Slot(2, "회사", enabled = true)
    private val ok = SendGuard.Verdict.OK; private val dup = SendGuard.Verdict.DUPLICATE; private val busy = SendGuard.Verdict.BUSY

    @Test fun oneAtATime() {
        assertEquals(ok, g.begin(a, "네")); assertEquals(dup, g.begin(a, "네 ")); assertEquals(busy, g.begin(a, "아니")); assertEquals(busy, g.begin(b, "네"))
        g.end(a, "네", true); assertEquals("다른 방은 바로 가능", ok, g.begin(b, "네"))
    }
    @Test fun sameTextIsBlockedForAWhileAfterSending() {
        g.begin(a, "네"); g.end(a, "네", true)
        t = 999; assertEquals(dup, g.begin(a, "네")); assertEquals("다른 글은 가능", ok, g.begin(a, "응")); g.end(a, "응", true)
        t = 1000; assertEquals(ok, g.begin(a, "네"))
    }
    @Test fun failureBeforeSendingCanBeRetriedAtOnce() { g.begin(a, "네"); g.end(a, "네", false); assertEquals(ok, g.begin(a, "네")) }
}
