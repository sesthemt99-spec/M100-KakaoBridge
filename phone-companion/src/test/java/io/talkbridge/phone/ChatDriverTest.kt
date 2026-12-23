package io.talkbridge.phone

import io.talkbridge.core.ReplyResult
import io.talkbridge.core.SendGuard
import io.talkbridge.core.Slot
import io.talkbridge.core.Slots
import org.junit.Assert.*
import org.junit.Test

/**
 * 카카오톡과 비슷하게 움직이는 가짜 화면. 실제 카톡과 같다는 보장은 없고, 어긋날 때 멈추는지를 본다.
 * [Look.LABELED]: 아래 탭에 이름이 있는 화면. [Look.MODERN]: 아래 탭에 이름이 없고 위에 "채팅" 제목과 필터 칩이 있는 화면.
 */
private class FakeKakao(val rooms: List<Room>, val look: Look = Look.LABELED) : UiDevice {
    enum class Look { LABELED, MODERN }
    class Room(val name: String, val members: String = "", var last: String = "안녕", val title: String = name, var draft: String = "", var time: String = "오전 6:11", var badge: String = "", val headCount: String = members)
    class N(override val text: String = "", override val desc: String = "", override val top: Int = 0, override val bottom: Int = 0,
            override val clickable: Boolean = false, override val editable: Boolean = false, override val scrollable: Boolean = false, override val selected: Boolean = false,
            override val showingHint: Boolean = false, override val left: Int = 0, override val right: Int = 1000, val kids: List<N> = emptyList(),
            val onClick: () -> Unit = {}, val onText: (String) -> Unit = {}, val onScroll: (Int) -> Boolean = { false }) : UiNode {
        override var parent: UiNode? = null
        override val children get() = kids
        override fun click() = clickable.also { if (it) onClick() }
        override fun setText(s: String): Boolean { if (editable) onText(s); return editable }
        override fun scrollForward() = onScroll(1)
        override fun scrollBackward() = onScroll(-1)
        // 매번 새로 그려도 같은 요소는 같다고 본다 (실제 AccessibilityNodeInfo 처럼)
        override fun equals(other: Any?) = other is N && listOf(text, desc, top, bottom, left, clickable) == listOf(other.text, other.desc, other.top, other.bottom, other.left, other.clickable)
        override fun hashCode() = text.hashCode() + top + left
        init { kids.forEach { it.parent = this } }
    }

    var isLocked = false; var time = 0L; var page = 0; var screen = "closed"; var open: Room? = null
    val sent = ArrayList<Pair<String, String>>(); val opened = ArrayList<String>(); val tabs = ArrayList<String>()
    var start = "friends"; var hasTab = true; var hasSend = true; var sendWorks = true; var inputs = 1; var homes = 0; var wakes = 0; var released = 0
    var pageSize = 5; var filter = "전체"; var chips = look == Look.MODERN; var tabLabel = "채팅 탭"; var pagerSwipes = 0
    var front: String? = "com.kakao.talk"
    var onType: (FakeKakao) -> Unit = {}
    var opensWrong: Room? = null
    /** 목록을 읽을 때마다 불린다. 배지, 광고, 새 메시지로 목록이 바뀌는 상황을 만든다. */
    var reads = 0; var onListRead: (FakeKakao) -> Unit = {}
    var ad = false; var sendLabel = "전송"; var mic = false

    override fun locked() = isLocked
    override fun wake() { wakes++ }
    override fun open(): Boolean { screen = start; page = 0; return true }
    override fun back() { if (screen == "room") screen = "chats" }
    override fun home() { homes++; screen = "home" }
    override fun release() { released++ }
    override fun now() = time
    override fun sleep(ms: Long) { time += ms }
    override fun foreground() = front

    private fun bar(): List<N> {
        if (!hasTab) return emptyList()
        val names = listOf("friends" to "친구 탭", "chats" to tabLabel, "now" to "지금 탭", "shop" to "쇼핑 탭", "more" to "더보기 탭")
        return listOf(N(top = 1850, bottom = 2000, kids = names.mapIndexed { i, (to, name) ->
            N(desc = if (look == Look.LABELED) name else "", top = 1860, bottom = 1990, left = i * 200, right = i * 200 + 200, clickable = true, onClick = { tabs += to; screen = to; page = 0 })
        }))
    }
    private fun page(title: String, list: N, extra: List<N> = emptyList()) = N(bottom = 2000, kids = listOf(
        N(top = 0, bottom = 1850, scrollable = true, onScroll = { pagerSwipes++; true }, kids = listOf(N(title, top = 60, bottom = 120)) + extra + list)) + bar())

    override fun root(): UiNode? {
        if (front != "com.kakao.talk") return null
        return when (screen) {
            "friends" -> page("친구", N(scrollable = true, top = 300, bottom = 1840, kids = rooms.map { N(it.name, top = 300, bottom = 340, clickable = true, onClick = { screen = "profile" }) }))
            "chats" -> { reads++; onListRead(this); page("채팅", N(scrollable = true, top = 300, bottom = 1840,
                onScroll = { d -> if (page + d >= 0 && (page + d) * pageSize < rooms.size) { page += d; true } else false },
                kids = (if (filter == "전체") rooms else emptyList()).drop(page * pageSize).take(pageSize).mapIndexed { i, r ->
                    val y = 300 + i * 200
                    N(top = y, bottom = y + 200, clickable = true, onClick = { open = opensWrong ?: r; opened += "${open!!.name}|${open!!.members}"; screen = "room" }, kids = listOf(
                        N(r.name, top = y + 20, bottom = y + 70, left = 200), N(r.members, top = y + 22, bottom = y + 68, left = 400), N(desc = "상단 고정", top = y + 22, bottom = y + 68, left = 450), N(r.time, top = y + 25, bottom = y + 60, left = 800),
                        N(r.last, top = y + 90, bottom = y + 140, left = 200), N(r.badge, top = y + 90, bottom = y + 140, left = 900)))
                } + if (ad) listOf(N(top = 300, bottom = 300, kids = listOf(N("광고", top = 300, bottom = 300)))) else emptyList()), if (chips) listOf("전체", "안읽음", "ChatGPT", "통화").mapIndexed { i, c -> N(c, top = 160, bottom = 220, left = i * 200, right = i * 200 + 180, clickable = true, selected = c == filter, onClick = { filter = c }) } else emptyList()) }
            "room" -> { val r = open!!; N(bottom = 2000, kids = listOf(
                N(kids = listOf(N("12", top = 60, bottom = 120, left = 50), N(r.title, top = 60, bottom = 120, left = 200), N(r.headCount, top = 60, bottom = 120, left = 500))),
                N(scrollable = true, top = 180, bottom = 1700, kids = listOf(N("다른 사람", top = 200, bottom = 240), N("전송", top = 900, bottom = 950, clickable = true, onClick = { fail("본문의 글을 눌렀다") })))) +
                (0 until inputs).map { N(r.draft.ifEmpty { "메시지 입력" }, top = 1750, bottom = 1850, left = it, editable = true, showingHint = r.draft.isEmpty(), onText = { t -> r.draft = t; onType(this) }) } +
                (if (mic) listOf(N(desc = if (r.draft.isEmpty()) "음성메시지" else "", top = 1750, bottom = 1850, left = 700, right = 800, clickable = true, onClick = { fail("다른 버튼을 눌렀다") })) else emptyList()) +
                if (hasSend && r.draft.isNotEmpty()) listOf(N(top = 1750, bottom = 1850, clickable = true, onClick = { if (sendWorks) { sent += r.name to r.draft; r.draft = "" } }, left = 850, right = 1000, kids = listOf(N(desc = sendLabel, top = 1760, bottom = 1840, left = 860, right = 990)))) else emptyList())
            }
            else -> N(bottom = 2000, kids = bar())
        }
    }
}

class ChatDriverTest {
    private val family = FakeKakao.Room("가족방", "5")
    private fun kakao(vararg r: FakeKakao.Room) = FakeKakao(r.toList())
    private val slot = Slot(1, "가족방", enabled = true)
    private fun FakeKakao.expectStop(code: String, s: Slot = slot) {
        val o = ChatDriver(this).send(s, "출발했어")
        assertEquals(o.result.error, code, o.result.code)
        assertTrue("아무것도 보내지 않는다", sent.isEmpty()); assertFalse(o.maybeSent)
        assertTrue("쓴 글을 남기지 않는다", rooms.none { it.draft == "출발했어" })
        assertEquals(released, wakes)
    }

    @Test fun sendsToTheExactRoomOnly() {
        val k = kakao(FakeKakao.Room("가족방2"), FakeKakao.Room("우리 가족방"), family, FakeKakao.Room("회사"))
        val o = ChatDriver(k).send(slot, "출발했어")
        assertTrue(o.result.error, o.result.ok); assertTrue(o.maybeSent)
        assertEquals(listOf("가족방" to "출발했어"), k.sent); assertEquals("끝나면 홈으로", 1, k.homes); assertEquals(1, k.released)
    }

    @Test fun lastMessageEqualToTheNameIsNotARoom() {
        val k = kakao(FakeKakao.Room("민수", last = "가족방"), family)
        assertTrue(ChatDriver(k).send(slot, "출발했어").result.ok); assertEquals(listOf("가족방|5"), k.opened)
        kakao(FakeKakao.Room("민수", last = "가족방")).expectStop("roomNotFound")
    }

    @Test fun sameNamesNeedAHint() {
        val rooms = arrayOf(FakeKakao.Room("가족방", "5"), FakeKakao.Room("가족방", "12"))
        kakao(*rooms).expectStop("ambiguous")
        val k = kakao(*rooms); assertTrue(ChatDriver(k).send(slot.copy(hint = "12"), "출발했어").result.ok); assertEquals("12", k.open!!.members)
        kakao(*rooms).expectStop("ambiguous", slot.copy(hint = "7"))
    }

    @Test fun wrongRoomIsCaughtByTheTitle() {
        kakao(family).apply { opensWrong = FakeKakao.Room("회사") }.expectStop("titleMismatch")
        kakao(family).apply { opensWrong = FakeKakao.Room("회사", title = "가족방 모임") }.expectStop("titleMismatch")
        // 글을 쓴 뒤에 다른 방으로 바뀌어도 누르지 않는다
        val other = FakeKakao.Room("회사")
        val k = kakao(family).apply { onType = { f -> if (f.open === family && family.draft.isNotEmpty()) { other.draft = family.draft; family.draft = ""; f.open = other } } }
        val o = ChatDriver(k).send(slot, "출발했어")
        assertEquals("titleMismatch", o.result.code); assertTrue(k.sent.isEmpty())
    }

    @Test fun stopsWhenAnythingIsMissing() {
        kakao(family).apply { hasTab = false }.expectStop("noChatTab")
        kakao(FakeKakao.Room("회사")).expectStop("roomNotFound")
        kakao(family).apply { inputs = 0 }.expectStop("noInput")
        kakao(family).apply { inputs = 2 }.expectStop("noInput")
        kakao(family).apply { hasSend = false }.expectStop("noSendButton")
        kakao().expectStop("roomNotFound")
    }

    @Test fun lockedPhoneIsNeverTouched() {
        val k = kakao(family).apply { isLocked = true }; k.expectStop("phoneLocked")
        assertEquals("closed", k.screen); assertEquals(0, k.wakes); assertEquals(0, k.homes)
        val mid = kakao(family).apply { onType = { it.isLocked = true } }
        assertEquals("phoneLocked", ChatDriver(mid).send(slot, "출발했어").result.code); assertTrue(mid.sent.isEmpty())
    }

    @Test fun existingDraftIsKept() {
        val r = FakeKakao.Room("가족방", draft = "쓰던 글"); kakao(r).expectStop("draftExists"); assertEquals("쓰던 글", r.draft)
    }

    @Test fun unconfirmedSendIsNotReportedAsSafeToRetry() {
        val o = ChatDriver(kakao(family).apply { sendWorks = false }).send(slot, "출발했어")
        assertEquals("unconfirmed", o.result.code); assertTrue(o.maybeSent)
    }

    @Test fun scrollsALittleButNotForever() {
        val many = (1..60).map { FakeKakao.Room("방$it") }
        val k = kakao(*(many.take(12) + family + many.drop(12)).toTypedArray()); assertTrue(ChatDriver(k).send(slot, "출발했어").result.ok)
        val far = kakao(*(many + family).toTypedArray()); far.expectStop("roomNotFound"); assertTrue("${far.time}ms", far.time < 45_000)
    }

    @Test fun dryRunWritesNothing() {
        val k = kakao(family); var typed = 0; k.onType = { typed++ }
        val o = ChatDriver(k).send(slot, "", dryRun = true)
        assertTrue(o.result.ok); assertFalse(o.maybeSent); assertEquals(0, typed); assertTrue(k.sent.isEmpty()); assertEquals(listOf("가족방|5"), k.opened)
        assertTrue(o.report, "[4/6 방 확인]" in o.report && "시험이라" in o.report)
    }

    // ── 최신 화면: 이름 없는 탭, 필터 칩, 인원수 ──
    private fun modern(vararg r: FakeKakao.Room) = FakeKakao(r.toList(), FakeKakao.Look.MODERN)
    private fun FakeKakao.expectSent(s: Slot, room: String): ChatDriver.Outcome {
        val o = ChatDriver(this).send(s, "출발했어")
        assertTrue("${o.result.error}\n${o.report}", o.result.ok); assertEquals(listOf(room to "출발했어"), sent); assertEquals("탭 화면을 좌우로 넘기지 않는다", 0, pagerSwipes)
        return o
    }
    private fun named(name: String, hint: String = "") = Slot(1, name, hint, true)

    @Test fun alreadyOnTheListSkipsTheTab() {
        val o = modern(family).apply { start = "chats"; hasTab = false }.expectSent(slot, "가족방")
        assertTrue(o.report, "탭 전환을 생략" in o.report)
        kakao(family).apply { start = "chats"; hasTab = false; chips = false }.expectSent(slot, "가족방")   // 제목만 있고 칩은 없는 화면
    }

    @Test fun unlabeledTabIsFoundByOrder() {
        val k = modern(family); val o = k.expectSent(slot, "가족방")
        assertEquals(listOf("chats"), k.tabs); assertTrue(o.report, "두 번째 탭" in o.report)
    }

    @Test fun labelVariants() {
        for (l in listOf("채팅", "채팅 탭", "채팅, 새 메시지 3개", "채팅 12", "채팅 탭, 선택됨", "Chats", "chat tab", "채팅방"))
            kakao(family).apply { tabLabel = l }.expectSent(slot, "가족방")
        // 비슷하지만 탭이 아닌 이름은 누르지 않고, 순서로 찾는다
        val k = kakao(family).apply { tabLabel = "채팅 설정" }
        assertTrue("두 번째 탭" in k.expectSent(slot, "가족방").report)
    }

    @Test fun openRoomIsLeftFirst() {
        val k = modern(family, FakeKakao.Room("회사")).apply { start = "room"; open = rooms[1] }
        assertTrue("뒤로 감" in k.expectSent(slot, "가족방").report)
    }

    @Test fun otherFilterIsReset() {
        val k = modern(family).apply { start = "chats"; filter = "안읽음" }
        assertTrue("'전체'를 누름" in k.expectSent(slot, "가족방").report)
    }

    @Test fun failureReasonsAreDistinguished() {
        fun code(k: FakeKakao) = ChatDriver(k).send(slot, "", dryRun = true)
        code(modern(family).apply { front = null }).let { assertEquals("noWindow", it.result.code); assertTrue(it.report, "읽을 수 없음" in it.report) }
        code(modern(family).apply { front = "com.example.other" }).let { assertEquals("otherApp", it.result.code); assertTrue("com.example.other" in it.result.error!!) }
        code(modern(family).apply { hasTab = false }).let { assertEquals("noChatTab", it.result.code); assertTrue(it.result.error!!, it.result.error!!.startsWith("[2/6 채팅 목록]")) }
        code(kakao(family).apply { start = "room"; open = family; inputs = 1; hasTab = false; chips = false }).let { assertTrue(it.result.error, it.result.ok) }
    }

    @Test fun reportHasNoNamesOrMessages() {
        val k = modern(FakeKakao.Room("비밀모임", last = "계좌번호 1234")).apply { start = "chats" }
        val o = ChatDriver(k).send(slot, "출발했어"); assertEquals("roomNotFound", o.result.code)
        for (w in listOf("비밀모임", "계좌", "1234", "출발했어")) assertFalse(o.report, w in o.report)
        assertTrue(o.report, "안읽음" in o.report && "후보 0개" in o.report)
    }

    @Test fun memberCountSuffixIsAccepted() {
        for ((shown, title) in listOf("어벤져스 3" to "어벤져스 3", "어벤져스 3" to "어벤져스", "어벤져스 (3)" to "어벤져스 3", "어벤져스 3명" to "어벤져스 3"))
            modern(FakeKakao.Room("회사"), FakeKakao.Room(shown, title = title)).expectSent(named("어벤져스"), shown)
        modern(FakeKakao.Room("가족 4")).expectSent(named("가족"), "가족 4")
        modern(FakeKakao.Room("우리 가족")).expectSent(named("우리가족"), "우리 가족")
        modern(FakeKakao.Room("어벤져스", "3")).expectSent(named("어벤져스 3"), "어벤져스")
    }

    @Test fun otherNamesAreStillRefused() {
        for (n in listOf("가족 모임", "가족4", "우리 가족", "가족 4 모임", "가족방")) modern(FakeKakao.Room(n)).expectStop("roomNotFound", named("가족"))
        modern(FakeKakao.Room("1학년 4", "25")).expectStop("roomNotFound", named("1학년 3"))
        modern(FakeKakao.Room("가족", "4", title = "회사")).expectStop("titleMismatch", named("가족 4"))
    }

    /** 사용자가 보내 준 실제 화면: 이름과 인원수가 따로 있고, 슬롯에는 "어벤져스 3"으로 적혀 있다. */
    private fun real(vararg extra: FakeKakao.Room) = modern(FakeKakao.Room("어벤져스", "3", "톡연동되는게 신기하네", time = "오전 7:41", headCount = ""), FakeKakao.Room("가족", "4", "내꺼 신발 가져다 줄까?"),
        FakeKakao.Room("전영화, 김수현", "14"), FakeKakao.Room("짐 레이너 형", last = "오///"), FakeKakao.Room("빛나누나", last = "ㅇㅋ"), *extra).apply { start = "chats"; ad = true }

    @Test fun realLayoutWithEitherSpelling() {
        for (n in listOf("어벤져스 3", "어벤져스", "어벤져스(3)")) {
            val k = real(); val o = k.expectSent(named(n, "현인형,빛나누나"), "어벤져스"); assertFalse("목록을 내리지 않는다", "내림" in o.report)
        }
        for (n in listOf("가족 4", "가족")) real().expectSent(named(n), "가족")
        real().expectSent(named("빛나누나"), "빛나누나")
    }

    @Test fun changedMemberCountStillWorksWhenUnique() {
        real().expectSent(named("어벤져스 5"), "어벤져스")                                       // 나간 사람이 있어도
        modern(FakeKakao.Room("가족", "4", headCount = "5")).expectSent(named("가족 4"), "가족")      // 방 안의 숫자가 달라도
        modern(FakeKakao.Room("가족 4", title = "가족 5")).expectSent(named("가족"), "가족 4")
    }

    @Test fun countDecidesBetweenRoomsWithTheSameName() {
        val a = FakeKakao.Room("가족", "4"); val b = FakeKakao.Room("가족", "7"); val friend = FakeKakao.Room("가족")
        assertEquals("가족|7", modern(a, b, friend).also { it.expectSent(named("가족 7"), "가족") }.opened.single())
        modern(a, b).expectStop("ambiguous", named("가족")); modern(a, friend).expectStop("ambiguous", named("가족")); modern(a, b).expectStop("ambiguous", named("가족 9"))
        modern(friend, FakeKakao.Room("회사", "9")).expectStop("roomNotFound", named("가족 4"))         // 단톡을 적었는데 1:1 방만 있으면
        // 겹치는 이름에서 고른 방은 방 안의 인원수도 맞아야 한다
        modern(FakeKakao.Room("가족", "4", headCount = "7"), b).expectStop("titleMismatch", named("가족 4"))
    }

    @Test fun membersInTheHeaderCanStandInForTheTitle() {
        val r = { FakeKakao.Room("어벤져스", "3", title = "현인형, 빛나누나, 나") }
        modern(r()).expectSent(named("어벤져스", "현인형,빛나누나"), "어벤져스")
        modern(r()).expectStop("titleMismatch", named("어벤져스", "현인형,없는사람")); modern(r()).expectStop("titleMismatch", named("어벤져스", "현인형")); modern(r()).expectStop("titleMismatch", named("어벤져스"))
    }

    /** 실기기 1.4.2 진단: 방은 맞게 열렸는데 제목 글이 6자(이름 4자 + 보이지 않는 글자 2개)였다. */
    @Test fun titleWithHiddenCharactersIsAccepted() {
        for (t in listOf("\u2068어벤져스\u2069", "어벤져스 \uFFFC", "어벤져스 ·"))
            for (n in listOf("어벤져스", "어벤져스 3")) modern(FakeKakao.Room("어벤져스", "3", title = t)).apply { start = "chats" }.expectSent(named(n), "어벤져스")
        modern(FakeKakao.Room("어벤져스", "3", title = "어벤져스 모임")).expectStop("titleMismatch", named("어벤져스"))
    }

    /** 실기기(카카오톡 26.11.0)에서 확인된 방 제목 형식. */
    @Test fun titleWithAttachedMemberCount() {
        for (n in listOf("어벤져스", "어벤져스 3")) {
            modern(FakeKakao.Room("어벤져스", "3", title = "어벤져스3명", headCount = "3명"), FakeKakao.Room("가족", "4")).apply { start = "chats" }.expectSent(named(n), "어벤져스")
            modern(FakeKakao.Room("어벤져스", "3", title = "어벤져스3명", headCount = "")).expectSent(named(n), "어벤져스")
        }
        modern(FakeKakao.Room("어벤져스", "3", title = "어벤져스5명", headCount = "5명")).expectSent(named("어벤져스"), "어벤져스")       // 그 사이 인원이 바뀌어도
        val b = FakeKakao.Room("가족", "7")
        modern(FakeKakao.Room("가족", "4", title = "가족4명", headCount = "4명"), b).expectSent(named("가족 4"), "가족")
        modern(FakeKakao.Room("가족", "4", title = "가족7명", headCount = "7명"), b).expectStop("titleMismatch", named("가족 4"))
        modern(FakeKakao.Room("가족", "4", title = "가족43명", headCount = "3명")).expectStop("titleMismatch", named("가족"))
    }

    @Test fun titleMismatchReportShowsOnlyCharacterKinds() {
        val o = ChatDriver(modern(FakeKakao.Room("어벤져스", "3", title = "\u2068비밀모임\u2069"))).send(named("어벤져스"), "x")
        assertEquals("titleMismatch", o.result.code); assertTrue(o.report, "[2068]한4[2069]" in o.report && "설정한 이름 한4" in o.report); assertFalse("비밀" in o.report)
    }

    @Test fun sendButtonVariants() {
        for (l in listOf("전송", "보내기", "메시지 전송", "전송 버튼", "Send", "메시지 전송하기")) modern(family).apply { sendLabel = l }.expectSent(slot, "가족방")
        modern(family).apply { sendLabel = "" }.expectSent(slot, "가족방")                       // 이름이 없어도 새로 생긴 버튼이 하나면
        for (l in listOf("이모티콘", "예약 전송", "송금 보내기")) modern(family).apply { sendLabel = l }.expectStop("noSendButton")
        assertTrue("다음에 고칠 수 있게 버튼 이름을 남긴다", "이모티콘" in ChatDriver(modern(family).apply { sendLabel = "이모티콘" }).send(slot, "출발했어").report)
        modern(family).apply { sendLabel = ""; mic = true }.expectStop("noSendButton")            // 새 후보가 둘이면 고르지 않는다
    }

    // ── 목록이 바뀔 때 ──
    @Test fun badgesTimesAndAdsDoNotDisturbTheSearch() {
        val far = (1..12).map { FakeKakao.Room("방$it") }.toTypedArray()
        val k = modern(FakeKakao.Room("어벤져스", "4"), *far).apply { onListRead = { f -> f.ad = f.reads % 2 == 0; f.rooms[0].badge = "${f.reads}"; f.rooms[0].time = "오전 7:${10 + f.reads}" } }
        val o = k.expectSent(named("어벤져스 3"), "어벤져스"); assertFalse(o.report, "다시 찾음" in o.report)
    }

    @Test fun newMessageWhileScanningIsRetried() {
        val far = (1..12).map { FakeKakao.Room("방$it") }.toTypedArray(); val a = FakeKakao.Room("어벤져스", "4")
        val k = modern(a, *far).apply { onListRead = { f -> if (f.page == 1) a.last = "새 메시지" } }
        k.expectSent(named("어벤져스 3"), "어벤져스")                                     // 마지막 메시지가 바뀌어도 같은 줄로 본다
        // 찾는 중에 한 번 사라졌다가 돌아오면 다시 찾는다
        val list = ArrayList(listOf(a) + far); var hidden = false
        val m = FakeKakao(list, FakeKakao.Look.MODERN).apply { onListRead = { f ->
            if (!hidden && f.page > 0) { hidden = true; list.remove(a) } else if (hidden && f.time > 9_000 && a !in list) list.add(0, a) } }
        val o = m.expectSent(named("어벤져스 3"), "어벤져스"); assertTrue(o.report, "다시 찾음 (1/2)" in o.report)
    }

    @Test fun listThatNeverSettlesIsNotEntered() {
        val a = FakeKakao.Room("어벤져스", "3"); val list = arrayListOf(a, FakeKakao.Room("회사"))
        val k = FakeKakao(list, FakeKakao.Look.MODERN).apply { onListRead = { f -> if (f.reads % 2 == 0) list.remove(a) else if (a !in list) list.add(a) } }
        val o = ChatDriver(k).send(named("어벤져스 3"), "출발했어")
        assertEquals("listChanged", o.result.code); assertTrue(k.opened.isEmpty()); assertTrue(o.report, "다시 찾음 (2/2)" in o.report); assertTrue("${k.time}", k.time < 45_000)
    }

    @Test fun severalLooseCandidatesAreBlocked() {
        modern(FakeKakao.Room("가족 4"), FakeKakao.Room("가족 7")).expectStop("ambiguous", named("가족"))
        modern(FakeKakao.Room("가족"), FakeKakao.Room("가족 4")).expectStop("ambiguous", named("가족"))
        val far = (1..8).map { FakeKakao.Room("방$it") }
        modern(*(listOf(FakeKakao.Room("가족 4")) + far + FakeKakao.Room("가족 7")).toTypedArray()).expectStop("ambiguous", named("가족"))     // 다음 화면에 있어도
        modern(FakeKakao.Room("가족 4"), FakeKakao.Room("가족 4")).expectStop("ambiguous", named("가족"))                                    // 내용까지 똑같아도
    }

    @Test fun looseMatchReturnsToTheFoundRow() {
        val far = (1..14).map { FakeKakao.Room("방$it") }
        val k = modern(*(listOf(FakeKakao.Room("가족 4")) + far).toTypedArray()); k.expectSent(named("가족"), "가족 4"); assertEquals(0, k.page)
    }

    @Test fun commaHintsOnlyBreakTies() {
        val a = FakeKakao.Room("모임", "3", last = "현인형: 내일 봐"); val b = FakeKakao.Room("모임", "5", last = "민수: 네")
        fun open(hint: String, vararg r: FakeKakao.Room) = modern(*r).also { it.expectSent(named("모임", hint), "모임") }.opened.single()
        assertEquals("일부만 맞아도 된다", "모임|3", open("현인형,빛나누나", a, b)); assertEquals("모임|5", open("민수, 5", a, b))
        assertEquals("하나뿐이면 틀린 힌트도 무시한다", "모임|5", open("현인형,빛나누나", b))
        modern(a, b).expectStop("ambiguous", named("모임", "없는사람")); modern(a, b).expectStop("ambiguous", named("모임", "현인형,민수"))
    }

    // ── 경로 선택 ──
    private var slots = Slots().with(slot).with(Slot(2, "회사"))
    private var viaNotification: ReplyResult? = null
    private val notified = ArrayList<String>()
    private var device: FakeKakao? = null
    private val reports = ArrayList<String>()
    private val sender = SlotSender({ slots }, SendGuard({ 0L }), { n, t -> viaNotification?.also { notified += "$n|$t" } }, { device }, { reports += it })

    @Test fun notificationReplyComesFirst() {
        viaNotification = ReplyResult.OK; device = kakao(family)
        assertTrue(sender.send(1, "가족방", "네").ok); assertEquals(listOf("가족방|네"), notified); assertEquals("화면을 건드리지 않는다", "closed", device!!.screen)
    }
    @Test fun disabledSlotsAndServiceOffNeverTouchTheScreen() {
        device = kakao(family, FakeKakao.Room("회사"))
        assertEquals("slotOff", sender.send(2, "회사", "네").code); assertEquals("slotOff", sender.send(4, "가족방", "네").code)
        assertEquals("slotChanged", sender.send(1, "예전 이름", "네").code); assertEquals("closed", device!!.screen)
        device = null; assertEquals("accessibilityOff", sender.send(1, "가족방", "네").code)
        viaNotification = ReplyResult.OK; assertTrue("서비스가 꺼져도 알림 답장은 된다", sender.send(1, "가족방", "네").ok)
    }
    @Test fun duplicatesAreBlockedButFailuresCanRetry() {
        device = kakao(FakeKakao.Room("회사")); assertEquals("roomNotFound", sender.send(1, "가족방", "네").code)
        device = kakao(family); assertTrue(sender.send(1, "가족방", "네").ok); assertEquals("duplicate", sender.send(1, "가족방", "네").code)
        assertTrue(sender.send(1, "가족방", "응").ok); assertEquals(2, device!!.sent.size)
    }
    @Test fun testButtonUsesTheSameStepsAndLeavesAReport() {
        device = kakao(FakeKakao.Room("회사")); val r = sender.test(1)
        assertEquals("roomNotFound", r.code); assertTrue(r.error!!, r.error!!.startsWith("[3/6 방 찾기]"))
        assertTrue(reports.single(), reports.single().startsWith("시험 · roomNotFound") && "[2/6 채팅 목록]" in reports.single())
        device = kakao(family); assertTrue(sender.test(1).ok); assertTrue(device!!.sent.isEmpty())
    }
    @Test fun closedSessionFallsBackToTheScreen() {
        viaNotification = ReplyResult("닫힘", "sessionClosed"); device = kakao(family)
        assertTrue(sender.send(1, "가족방", "네").ok); assertEquals(1, device!!.sent.size)
    }
    @Test fun hintedSlotSkipsAmbiguousNotification() {
        slots = Slots().with(slot.copy(hint = "5")); viaNotification = ReplyResult.OK; device = kakao(family)
        assertTrue(sender.send(1, "가족방", "네").ok); assertTrue(notified.isEmpty()); assertEquals(1, device!!.sent.size)
    }
}
