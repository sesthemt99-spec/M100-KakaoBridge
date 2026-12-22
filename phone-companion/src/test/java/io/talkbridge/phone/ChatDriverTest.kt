package io.talkbridge.phone

import io.talkbridge.core.ReplyResult
import io.talkbridge.core.SendGuard
import io.talkbridge.core.Slot
import io.talkbridge.core.Slots
import org.junit.Assert.*
import org.junit.Test

/** 카카오톡과 비슷하게 움직이는 가짜 화면. 실제 카톡 화면과 같다는 보장은 없고, 어긋날 때 멈추는지를 본다. */
private class FakeKakao(val rooms: List<Room>) : UiDevice {
    class Room(val name: String, val members: String = "", val last: String = "안녕", val title: String = name, var draft: String = "")
    class N(override val text: String = "", override val desc: String = "", override val top: Int = 0, override val bottom: Int = 0,
            override val clickable: Boolean = false, override val editable: Boolean = false, override val scrollable: Boolean = false,
            override val showingHint: Boolean = false, val kids: List<N> = emptyList(), val onClick: () -> Unit = {}, val onText: (String) -> Unit = {}, val onScroll: () -> Boolean = { false }) : UiNode {
        override var parent: UiNode? = null
        override val children get() = kids
        override fun click() = clickable.also { if (it) onClick() }
        override fun setText(s: String): Boolean { if (editable) onText(s); return editable }
        override fun scrollForward() = onScroll()
        // 매번 새로 그려도 같은 요소는 같다고 본다 (실제 AccessibilityNodeInfo 처럼)
        override fun equals(other: Any?) = other is N && listOf(text, desc, top, bottom, clickable) == listOf(other.text, other.desc, other.top, other.bottom, other.clickable)
        override fun hashCode() = text.hashCode() + top
        init { kids.forEach { it.parent = this } }
    }

    override val height = 2000
    var isLocked = false; var time = 0L; var page = 0; var screen = "closed"; var open: Room? = null
    val sent = ArrayList<Pair<String, String>>(); val opened = ArrayList<String>()
    var hasTab = true; var hasSend = true; var sendWorks = true; var inputs = 1; var homes = 0; var wakes = 0; var released = 0
    var pageSize = 5
    var onType: (FakeKakao) -> Unit = {}
    var opensWrong: Room? = null

    override fun locked() = isLocked
    override fun wake() { wakes++ }
    override fun open(): Boolean { screen = "friends"; page = 0; return true }
    override fun home() { homes++; screen = "home" }
    override fun release() { released++ }
    override fun now() = time
    override fun sleep(ms: Long) { time += ms }

    override fun root(): UiNode? {
        fun tab(name: String, to: String) = N(desc = "$name 탭", top = 1900, bottom = 1980, clickable = true, onClick = { screen = to })
        val tabs = if (hasTab) listOf(tab("친구", "friends"), tab("채팅", "chats")) else emptyList()
        return when (screen) {
            "friends" -> N(kids = listOf(N(scrollable = true, top = 200, bottom = 1880, kids = rooms.map { N(it.name, top = 300, bottom = 340, clickable = true) })) + tabs)
            "chats" -> N(kids = listOf(N("채팅", top = 60, bottom = 120), N(scrollable = true, top = 200, bottom = 1880,
                onScroll = { if ((page + 1) * pageSize < rooms.size) { page++; true } else false },
                kids = rooms.drop(page * pageSize).take(pageSize).mapIndexed { i, r ->
                    val y = 200 + i * 200
                    N(top = y, bottom = y + 200, clickable = true, onClick = { open = opensWrong ?: r; opened += open!!.name; screen = "room" }, kids = listOf(
                        N(r.name, top = y + 20, bottom = y + 70), N(r.members, top = y + 20, bottom = y + 70), N("오전 6:11", top = y + 25, bottom = y + 60), N(r.last, top = y + 90, bottom = y + 140)))
                })) + tabs)
            "room" -> { val r = open!!; N(kids = listOf(
                N(kids = listOf(N(r.title, top = 60, bottom = 120), N(r.members, top = 60, bottom = 120))),
                N(scrollable = true, top = 180, bottom = 1700, kids = listOf(N("다른 사람", top = 200, bottom = 240), N("전송", top = 900, bottom = 950, clickable = true, onClick = { fail("본문의 글을 눌렀다") })))) +
                (0 until inputs).map { N(r.draft.ifEmpty { "메시지 입력" }, top = 1750, bottom = 1850, editable = true, showingHint = r.draft.isEmpty(), onText = { r.draft = it; onType(this) }) } +
                if (hasSend && r.draft.isNotEmpty()) listOf(N(top = 1750, bottom = 1850, clickable = true, onClick = { if (sendWorks) { sent += r.name to r.draft; r.draft = "" } }, kids = listOf(N(desc = "전송", top = 1760, bottom = 1840)))) else emptyList())
            }
            else -> null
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
        assertTrue(ChatDriver(k).send(slot, "출발했어").result.ok); assertEquals(listOf("가족방"), k.opened)
        kakao(FakeKakao.Room("민수", last = "가족방")).expectStop("roomNotFound")
    }

    @Test fun sameNamesNeedAHint() {
        val rooms = arrayOf(FakeKakao.Room("가족방", "5"), FakeKakao.Room("가족방", "12"))
        kakao(*rooms).expectStop("ambiguous")
        val k = kakao(*rooms); assertTrue(ChatDriver(k).send(slot.copy(hint = "12"), "출발했어").result.ok); assertEquals("12", k.open!!.members)
        kakao(*rooms).expectStop("roomNotFound", slot.copy(hint = "7"))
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
        val far = kakao(*(many + family).toTypedArray()); far.expectStop("roomNotFound"); assertTrue("${far.time}ms", far.time < 25_000)
    }

    @Test fun dryRunWritesNothing() {
        val k = kakao(family); var typed = 0; k.onType = { typed++ }
        val o = ChatDriver(k).send(slot, "", dryRun = true)
        assertTrue(o.result.ok); assertFalse(o.maybeSent); assertEquals(0, typed); assertTrue(k.sent.isEmpty()); assertEquals(listOf("가족방"), k.opened)
    }

    // ── 경로 선택 ──
    private var slots = Slots().with(slot).with(Slot(2, "회사"))
    private var viaNotification: ReplyResult? = null
    private val notified = ArrayList<String>()
    private var device: FakeKakao? = null
    private val sender = SlotSender({ slots }, SendGuard({ 0L }), { n, t -> viaNotification?.also { notified += "$n|$t" } }) { device }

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
    @Test fun closedSessionFallsBackToTheScreen() {
        viaNotification = ReplyResult("닫힘", "sessionClosed"); device = kakao(family)
        assertTrue(sender.send(1, "가족방", "네").ok); assertEquals(1, device!!.sent.size)
    }
    @Test fun hintedSlotSkipsAmbiguousNotification() {
        slots = Slots().with(slot.copy(hint = "5")); viaNotification = ReplyResult.OK; device = kakao(family)
        assertTrue(sender.send(1, "가족방", "네").ok); assertTrue(notified.isEmpty()); assertEquals(1, device!!.sent.size)
    }
}
