package io.talkbridge.phone

import io.talkbridge.core.ReplyResult
import io.talkbridge.core.RoomName
import io.talkbridge.core.Slot

/** 화면 요소 하나. 실제로는 AccessibilityNodeInfo, 테스트에서는 가짜 화면. 같은 요소는 equals 가 같아야 한다. */
interface UiNode {
    val text: String
    val desc: String
    val clickable: Boolean
    val editable: Boolean
    val scrollable: Boolean
    /** 입력칸의 안내 문구가 text 로 보이는 상태. */
    val showingHint: Boolean
    val top: Int
    val bottom: Int
    val parent: UiNode?
    val children: List<UiNode>
    fun click(): Boolean
    fun setText(s: String): Boolean
    fun scrollForward(): Boolean
}

interface UiDevice {
    val height: Int
    fun locked(): Boolean
    /** 꺼진 화면을 켠다. 잠금은 풀지 않는다. */
    fun wake()
    /** 카카오톡을 첫 화면으로 연다. */
    fun open(): Boolean
    /** 지금 맨 앞이 카카오톡일 때만 그 화면. 아니면 null. */
    fun root(): UiNode?
    fun home()
    fun release()
    fun now(): Long
    fun sleep(ms: Long)
}

/**
 * 카카오톡 화면을 조작해 정해진 방 하나에 글을 보낸다. 카톡 내부 ID 는 버전마다 바뀌므로 쓰지 않고,
 * 화면에 보이는 이름과 역할로만 찾는다. 조금이라도 예상과 다르면 보내지 않고 즉시 멈춘다.
 *
 * 채팅 탭 → 목록에서 이름이 정확히 같은 방 하나 → 열린 방의 제목 확인 → 빈 입력칸에 글 → 제목과 글 재확인 → 전송
 */
class ChatDriver(private val ui: UiDevice) {
    private class Stop(val result: ReplyResult) : Exception()

    /** [maybeSent]: 전송 버튼을 눌렀는지. 눌렀으면 결과를 모르더라도 다시 보내면 안 된다. */
    class Outcome(val result: ReplyResult, val maybeSent: Boolean)

    private var deadline = 0L

    /** [dryRun] 이면 방을 열어 제목, 입력칸, 전송 조건만 확인하고 아무것도 쓰지 않는다. */
    fun send(slot: Slot, text: String, dryRun: Boolean = false): Outcome {
        if (ui.locked()) return Outcome(LOCKED, false)
        deadline = ui.now() + TOTAL_MS
        var pressed = false
        try {
            ui.wake()
            if (!ui.open()) stop("카카오톡을 열 수 없습니다", "openFailed")
            openChatTab()
            openRoom(slot)
            val input = waitFor("입력창을 찾지 못했습니다", "noInput") { root -> inputIn(root) }
            checkTitle(slot)
            if (input.text.isNotBlank() && !input.showingHint) stop("입력창에 쓰던 글이 있어 멈췄습니다", "draftExists")
            if (dryRun) return Outcome(ReplyResult.OK, false)

            if (!input.setText(text)) stop("입력창에 쓸 수 없습니다", "noInput")
            try {
                waitFor("입력한 글을 확인하지 못했습니다", "noInput") { root -> inputIn(root)?.takeIf { it.text == text } }
                val button = waitFor("전송 버튼을 찾지 못했습니다", "noSendButton") { root -> sendButtonIn(root) }
                checkTitle(slot)                          // 누르기 직전에 한 번 더
                if (root()?.let(::inputIn)?.text != text) stop("입력창 내용이 바뀌어 멈췄습니다", "noInput")
                pressed = true
                if (!button.click()) { pressed = false; stop("전송 버튼을 누를 수 없습니다", "noSendButton") }
            } catch (e: Stop) {
                if (!pressed) root()?.let(::inputIn)?.takeIf { it.text == text }?.setText("")     // 쓴 글을 남기지 않는다
                throw e
            }
            waitFor("전송 확인 안 됨 — 카톡에서 확인하세요", "unconfirmed") { root ->
                inputIn(root)?.takeIf { it.showingHint || it.text.isBlank() }
            }
            return Outcome(ReplyResult.OK, true)
        } catch (e: Stop) {
            return Outcome(e.result, pressed)
        } finally {
            ui.home()
            ui.release()
        }
    }

    private fun openChatTab() {
        val tab = waitFor("카카오톡 채팅 탭을 찾지 못했습니다", "noChatTab", 8_000) { root ->
            root.walk().filter { it.top > ui.height * 3 / 4 && (isChatTab(it.text) || isChatTab(it.desc)) }.mapNotNull(::clickTarget).firstOrNull()
        }
        if (!tab.click()) stop("카카오톡 채팅 탭을 열 수 없습니다", "noChatTab")
        ui.sleep(500)
    }

    private fun isChatTab(s: String) = s.trim().let { t -> TAB.any { t == it || t.startsWith("$it 탭") || t.startsWith("$it,") || t.startsWith("$it tab", true) } }

    private fun openRoom(slot: Slot) {
        for (page in 0..MAX_SCROLL) {
            // 첫 화면은 그려지는 동안 기다리고, 넘긴 화면은 바로 본다
            var rows = emptyList<UiNode>()
            val until = ui.now() + if (page == 0) 3_000 else 400
            while (true) {
                rows = root()?.let { rowsNamed(it, slot) }.orEmpty()
                if (rows.isNotEmpty() || ui.now() >= until) break
                pause()
            }
            if (rows.size > 1) stop("같은 이름의 방이 여러 개라 멈췄습니다. 힌트를 설정하세요", "ambiguous")
            if (rows.size == 1) {
                if (!rows[0].click()) stop("방을 열 수 없습니다", "roomNotFound")
                return
            }
            val list = root()?.walk()?.firstOrNull { it.scrollable && it.bottom - it.top > ui.height / 3 } ?: break
            if (!list.scrollForward()) break
            pause()
        }
        stop("목록에서 '${slot.name}' 방을 찾지 못했습니다. 카톡에서 상단에 고정해 두세요", "roomNotFound")
    }

    /** 방 이름은 그 줄의 맨 위 글이어야 한다. 마지막 메시지가 우연히 방 이름과 같은 줄을 고르지 않기 위해서다. */
    private fun rowsNamed(root: UiNode, slot: Slot): List<UiNode> = root.walk()
        .filter { RoomName.same(it.text, slot.name) && it.ancestors().any { a -> a.scrollable } }
        .mapNotNull { name ->
            val row = clickTarget(name)?.takeIf { !it.scrollable } ?: return@mapNotNull null
            val others = row.walk().filter { it != name && it.text.isNotBlank() }.toList()
            row.takeIf {
                others.none { o -> o.bottom <= name.top } && (slot.hint.isEmpty() || others.any { o -> RoomName.same(o.text, slot.hint) })
            }
        }.distinct().toList()

    /** 열린 방의 위쪽 제목이 정확히 같은지. 목록 화면이면(채팅 탭이 보이면) 통과하지 않는다. */
    private fun checkTitle(slot: Slot) {
        waitFor("열린 방의 제목이 '${slot.name}'과 달라 멈췄습니다", "titleMismatch", 3_000) { root ->
            val all = root.walk().toList()
            val inList = all.any { it.top > ui.height * 3 / 4 && (isChatTab(it.text) || isChatTab(it.desc)) && clickTarget(it) != null }
            all.firstOrNull { !inList && it.bottom < ui.height / 5 && !it.editable && it.ancestors().none { a -> a.scrollable } &&
                (RoomName.same(it.text, slot.name) || RoomName.same(it.desc, slot.name)) }
        }
    }

    private fun inputIn(root: UiNode) = root.walk().filter { it.editable && it.top > ui.height / 5 }.singleOrNull()

    private fun sendButtonIn(root: UiNode): UiNode? {
        val input = inputIn(root) ?: return null
        return root.walk().filter { n -> SEND.any { n.text.trim().equals(it, true) || n.desc.trim().equals(it, true) } }
            .filter { it.bottom > input.top - ui.height / 10 }        // 메시지 본문의 "전송"이라는 글이 아니라 입력칸 옆의 버튼
            .mapNotNull(::clickTarget).distinct().singleOrNull()
    }

    private fun clickTarget(n: UiNode): UiNode? = (sequenceOf(n) + n.ancestors()).take(5).firstOrNull { it.clickable }
    private fun UiNode.ancestors() = generateSequence(parent) { it.parent }
    private fun UiNode.walk(): Sequence<UiNode> = sequence { yield(this@walk); for (c in children) yieldAll(c.walk()) }

    private fun root(): UiNode? {
        if (ui.locked()) throw Stop(LOCKED)
        return ui.root()
    }

    private fun <T : Any> waitFor(reason: String, code: String, ms: Long = 4_000, find: (UiNode) -> T?): T {
        val until = minOf(ui.now() + ms, deadline)
        while (true) {
            root()?.let(find)?.let { return it }
            if (ui.now() >= until) stop(reason, code)
            pause()
        }
    }

    private fun pause() {
        if (ui.now() >= deadline) stop("시간이 너무 오래 걸려 멈췄습니다", "timeout")
        ui.sleep(200)
    }

    private fun stop(reason: String, code: String): Nothing = throw Stop(ReplyResult(reason, code))

    companion object {
        private const val TOTAL_MS = 25_000L
        private const val MAX_SCROLL = 4
        private val TAB = listOf("채팅", "Chats", "Chat")
        private val SEND = listOf("전송", "보내기", "Send")
        val LOCKED = ReplyResult("휴대폰이 잠겨 있어 선톡을 보낼 수 없습니다", "phoneLocked")
    }
}
