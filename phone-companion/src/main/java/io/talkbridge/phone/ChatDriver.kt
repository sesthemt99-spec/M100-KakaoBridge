package io.talkbridge.phone

import io.talkbridge.core.ReplyResult
import io.talkbridge.core.RoomName
import io.talkbridge.core.RoomName.Grade
import io.talkbridge.core.Slot

/** 화면 요소 하나. 실제로는 AccessibilityNodeInfo, 테스트에서는 가짜 화면. 같은 요소는 equals 가 같아야 한다. */
interface UiNode {
    val text: String
    val desc: String
    val clickable: Boolean
    val editable: Boolean
    val scrollable: Boolean
    val selected: Boolean
    /** 입력칸의 안내 문구가 text 로 보이는 상태. */
    val showingHint: Boolean
    val left: Int
    val top: Int
    val right: Int
    val bottom: Int
    val parent: UiNode?
    val children: List<UiNode>
    fun click(): Boolean
    fun setText(s: String): Boolean
    fun scrollForward(): Boolean
    fun scrollBackward(): Boolean
}

interface UiDevice {
    fun locked(): Boolean
    /** 꺼진 화면을 켠다. 잠금은 풀지 않는다. */
    fun wake()
    /** 카카오톡을 첫 화면으로 연다. */
    fun open(): Boolean
    /** 카카오톡 화면. 화면을 읽을 수 없거나 다른 앱이면 null. */
    fun root(): UiNode?
    /** 지금 맨 앞 화면의 패키지. 읽을 수 없으면 null. */
    fun foreground(): String?
    fun back()
    fun home()
    fun release()
    fun now(): Long
    fun sleep(ms: Long)
}

/**
 * 카카오톡 화면을 조작해 정해진 방 하나에 글을 보낸다. 카톡 내부 ID 는 버전마다 바뀌므로 쓰지 않고,
 * 화면에 보이는 이름과 역할, 위치로만 찾는다. 조금이라도 예상과 다르면 보내지 않고 즉시 멈춘다.
 *
 * 단계마다 근거를 남긴다([Outcome.report]). 대화 내용이나 이름이 새지 않도록 카톡의 메뉴 이름만 그대로 적는다.
 */
class ChatDriver(private val ui: UiDevice) {
    private class Stop(val result: ReplyResult) : Exception()

    /** [maybeSent]: 전송 버튼을 눌렀는지. 눌렀으면 결과를 모르더라도 다시 보내면 안 된다. */
    class Outcome(val result: ReplyResult, val maybeSent: Boolean, val report: String = "")

    private enum class Step(val title: String) { OPEN("카카오톡 열기"), LIST("채팅 목록"), FIND("방 찾기"), ROOM("방 확인"), TYPE("글 입력"), SEND("전송") }

    private var deadline = 0L
    private var started = 0L
    private var step = Step.OPEN
    private val log = ArrayList<String>()

    private fun note(s: String) { log += "[${step.ordinal + 1}/${Step.values().size} ${step.title}] ${(ui.now() - started) / 100 / 10.0}초 · $s" }

    /** [dryRun] 이면 같은 단계로 방을 열어 제목과 입력칸까지 확인하고, 아무것도 쓰지 않는다. */
    fun send(slot: Slot, text: String, dryRun: Boolean = false): Outcome {
        if (ui.locked()) return Outcome(LOCKED, false, "휴대폰이 잠겨 있어 시작하지 않음")
        started = ui.now(); deadline = started + TOTAL_MS
        var pressed = false
        fun outcome(r: ReplyResult) = Outcome(r, pressed, log.joinToString("\n"))
        try {
            ui.wake()
            if (!ui.open()) stop("카카오톡을 열 수 없습니다", "openFailed")
            waitFor("카카오톡 화면이 뜨지 않았습니다", "openFailed", 10_000) { it }
            note("카카오톡 화면을 읽음")

            step = Step.LIST; openList()
            step = Step.FIND; val room = openRoom(slot)

            step = Step.ROOM
            val input = waitFor("입력창을 찾지 못했습니다", "noInput") { inputIn(it) }
            checkTitle(slot, room)
            if (input.text.isNotBlank() && !input.showingHint) stop("입력창에 쓰던 글이 있어 멈췄습니다", "draftExists")
            note("제목과 빈 입력창을 확인함")
            if (dryRun) { note("입력창 오른쪽 버튼: ${look()?.let(::besideInput).orEmpty().map { b -> b.walk().map(::label).firstOrNull { it.isNotEmpty() } ?: "이름없음" }}"); note("시험이라 여기서 끝냄. 아무것도 쓰지 않음"); return outcome(ReplyResult.OK) }

            step = Step.TYPE
            val before = look()?.let(::besideInput).orEmpty().toSet()
            if (!input.setText(text)) stop("입력창에 쓸 수 없습니다", "noInput")
            try {
                waitFor("입력한 글을 확인하지 못했습니다", "noInput") { root -> inputIn(root)?.takeIf { it.text == text } }
                note("글을 입력하고 확인함")
                step = Step.SEND
                val button = waitFor("전송 버튼을 찾지 못했습니다", "noSendButton") { sendButtonIn(it) ?: sendNearInput(it) ?: newButtonIn(it, before) }
                checkTitle(slot, room)                   // 누르기 직전에 한 번 더
                if (look()?.let(::inputIn)?.text != text) stop("입력창 내용이 바뀌어 멈췄습니다", "noInput")
                pressed = true
                if (!button.click()) { pressed = false; stop("전송 버튼을 누를 수 없습니다", "noSendButton") }
            } catch (e: Stop) {
                if (e.result.code == "noSendButton" && !ui.locked()) note("글이 있는 상태의 " + describe(ui.root()))
                if (!pressed && !ui.locked()) ui.root()?.let(::inputIn)?.takeIf { it.text == text }?.setText("")     // 쓴 글을 남기지 않는다
                throw e
            }
            waitFor("전송 확인 안 됨 — 카톡에서 확인하세요", "unconfirmed") { root ->
                inputIn(root)?.takeIf { it.showingHint || it.text.isBlank() }
            }
            note("입력창이 비워져 전송된 것으로 봄")
            return outcome(ReplyResult.OK)
        } catch (e: Stop) {
            note("멈춤: ${e.result.code}")
            if (!ui.locked()) note(describe(ui.root()))
            return outcome(e.result)
        } finally {
            ui.home()
            ui.release()
        }
    }

    // ── 2. 채팅 목록 ─────────────────────────────────────────────

    /**
     * 채팅 목록이 보이게 한다. 이미 목록이면 탭을 누르지 않는다.
     * 탭은 라벨(위/아래 어디든) → 아래쪽 탭 줄의 두 번째 순서로 찾는다.
     */
    private fun openList() {
        val begin = ui.now()
        var clickedAt = -1L; var byLabel = false; var backs = 0; var resetFilter = false
        while (true) {
            val root = look()
            if (root != null) {
                val list = isList(root, clickedAt >= 0)
                val all = if (list && !resetFilter) filterToReset(root) else null
                when {
                    all != null -> { resetFilter = true; note("다른 필터가 켜져 있어 '전체'를 누름"); all.click() }
                    list -> { note(if (clickedAt < 0) "이미 채팅 목록이라 탭 전환을 생략함" else "채팅 목록을 확인함"); return }
                    inputIn(root) != null && tabByLabel(root) == null && backs < 2 -> { backs++; note("대화방이 열려 있어 뒤로 감"); ui.back() }
                    clickedAt >= 0 && byLabel && ui.now() - clickedAt > 2_000 && bigList(root) != null -> {
                        note("채팅 탭을 눌렀고 목록이 보임(목록 표시는 확인 못 함)"); return
                    }
                    clickedAt < 0 || ui.now() - clickedAt > 3_000 -> {
                        val label = tabByLabel(root)
                        val tab = label ?: if (ui.now() - begin > 2_500) tabByOrder(root) else null
                        if (tab != null && tab.click()) {
                            byLabel = label != null; clickedAt = ui.now()
                            note(if (byLabel) "채팅 탭을 이름으로 찾아 누름" else "이름이 없어 아래쪽 두 번째 탭을 누름")
                        }
                    }
                }
            }
            if (ui.now() - begin >= 12_000) {
                if (root == null) noWindow()
                stop(if (clickedAt < 0) "카카오톡 채팅 탭을 찾지 못했습니다" else "탭을 눌렀지만 채팅 목록이 나오지 않았습니다", if (clickedAt < 0) "noChatTab" else "noChatList")
            }
            pause()
        }
    }

    /** 필터 칩(전체+안읽음)이나 "채팅" 제목이 위에 있고 큰 목록이 보이면 채팅 목록이다. */
    private fun isList(root: UiNode, clicked: Boolean): Boolean {
        val h = root.bottom
        if (bigList(root) == null || inputIn(root)?.let { it.top > h / 2 } == true) return false
        val labels = root.walk().filter { label(it).isNotEmpty() && it.top < h / 2 || it.selected || it.parent?.selected == true }.toList()
        if (labels.any { label(it) in OTHER_TABS && isSelected(it) }) return false
        val top = labels.filter { it.top < h / 2 }
        if (top.any { label(it) in UNREAD } && top.any { label(it) in ALL }) return true
        val header = top.firstOrNull { it.bottom < h / 4 && CHAT.matches(label(it)) } ?: return false
        // "친구 | 채팅"처럼 위쪽이 탭인데 무엇이 선택됐는지 알 수 없으면 한 번은 눌러 본다
        val unsure = clickTarget(header) != null && !isSelected(header) && top.any { it.bottom < h / 4 && label(it) in OTHER_TABS }
        return !unsure || clicked
    }

    private fun filterToReset(root: UiNode): UiNode? {
        val chips = root.walk().filter { it.top < root.bottom / 2 && label(it) in ALL + UNREAD + OTHER_CHIPS }.toList()
        if (chips.none { label(it) !in ALL && isSelected(it) }) return null
        return chips.firstOrNull { label(it) in ALL }?.let(::clickTarget)
    }

    private fun tabByLabel(root: UiNode): UiNode? {
        val h = root.bottom
        return root.walk().filter { (it.top > h * 3 / 4 || it.bottom < h / 4) && (CHAT.matches(it.text.trim()) || CHAT.matches(it.desc.trim())) && !inBigList(it, h) }
            .sortedByDescending { it.top }.mapNotNull(::clickTarget).firstOrNull()
    }

    /** 라벨이 전혀 없을 때: 아래쪽에 같은 높이로 늘어선 4~6개의 비슷한 버튼 중 두 번째(친구, 채팅, …). */
    private fun tabByOrder(root: UiNode): UiNode? {
        val h = root.bottom
        val bar = root.walk().filter { it.clickable && it.top > h * 4 / 5 && it.right > it.left && !inBigList(it, h) }.toList()
            .groupBy { it.parent }.values.map { g -> g.distinctBy { it.left }.sortedBy { it.left } }
            .firstOrNull { g -> g.size in 4..6 && g.maxOf { it.right - it.left } <= g.minOf { it.right - it.left } * 3 / 2 && g.all { Math.abs(it.top - g[0].top) < h / 50 } }
        return bar?.get(1)
    }

    // ── 3. 방 찾기 ───────────────────────────────────────────────

    /** [count] 는 이름과 같은 높이에 따로 표시된 인원수, 없으면 이름 끝에서 읽은 것. */
    private class Row(val node: UiNode, val label: String, val grade: Grade, val count: Int?, val others: List<String>) {
        /** 같은 줄인지 볼 때는 이름과 인원수만 쓴다. 시각, 마지막 메시지, 배지, 핀은 언제든 바뀐다. */
        val id = "${RoomName.key(label)}|$count"
        /** 다른 화면에서 본 같은 이름의 줄이 같은 방인지 가릴 때만 쓴다. */
        val content = others.filter { t -> t.any(Char::isLetter) }.toSet()
    }

    /** 고른 방. [rivals] 는 이름이 겹치는 후보가 더 있었는지. */
    private class Room(val label: String, val count: Int?, val rivals: Boolean)

    private class Changed : Exception()

    /** 찾는 동안 목록이 바뀌면 맨 위에서 다시 찾는다. [RETRIES] 번까지만 하고, 그래도 확정되지 않으면 들어가지 않는다. */
    private fun openRoom(slot: Slot): Room {
        for (attempt in 0..RETRIES) {
            if (attempt > 0) {
                note("목록이 바뀌어 다시 찾음 ($attempt/$RETRIES)")
                pause(600)
                for (i in 0..MAX_SCROLL + 1) { if (look()?.let(::bigList)?.scrollBackward() != true) break; pause(300) }
            }
            try { return findRoom(slot, last = attempt == RETRIES) } catch (_: Changed) {}
        }
        stop("채팅 목록이 계속 바뀌어 멈췄습니다. 잠시 뒤 다시 시도하세요", "listChanged")
    }

    /**
     * 첫 화면에서 이름(또는 인원수까지)이 그대로 맞는 줄이 하나뿐이면 바로 연다.
     * 정규화해야 맞거나 후보가 여럿이면 목록을 더 내려 다른 후보를 모두 모은 뒤, 하나로 좁혀질 때만 연다.
     */
    private fun findRoom(slot: Slot, last: Boolean): Room {
        val seen = ArrayList<Row>()
        var scrolled = 0; var moved = false
        while (true) {
            val rows = settledRows(slot, wait = scrolled == 0)
            if (scrolled == 0 && rows.size == 1 && rows[0].grade >= Grade.NAME) {
                note("이름이 맞는 방 1개 (${rows[0].grade}, 인원수 ${if (rows[0].count == null) "표시 없음" else "표시 있음"})")
                return click(rows[0], false)
            }
            val before = seen.toList()
            for (r in rows) {
                val twin = before.filter { it.id == r.id }
                if (twin.any { it.content == r.content }) continue       // 화면이 겹쳐 다시 보인 같은 줄
                if (twin.isNotEmpty()) moved = true                      // 그 사이 새 메시지가 왔거나, 정말 다른 방이거나
                seen += r
            }
            val list = look()?.let(::bigList)
            if (scrolled == MAX_SCROLL || list == null || !list.scrollForward()) break
            scrolled++
            pause(400)
        }
        note("후보 ${seen.size}개: ${seen.groupingBy { it.grade }.eachCount().entries.joinToString { "${it.key} ${it.value}" }.ifEmpty { "없음" }} (목록 ${scrolled}번 내림)")
        if (moved && !last) throw Changed()
        if (seen.isEmpty()) stop("목록에서 '${slot.name}' 방을 찾지 못했습니다. 카톡에서 상단에 고정해 두세요", "roomNotFound")
        val pick = seen.singleOrNull() ?: narrow(slot, seen)
        val rivals = seen.size > 1

        for (i in 0..scrolled) {                                          // 다시 올려 가며 같은 줄을 찾는다
            val same = settledRows(slot, wait = false).filter { it.id == pick.id }
            val hit = same.singleOrNull() ?: same.singleOrNull { it.content == pick.content }
            if (hit != null) return click(hit, rivals)
            if (look()?.let(::bigList)?.scrollBackward() != true) break
            pause(400)
        }
        throw Changed()
    }

    /** 두 번 이어 읽은 결과가 같을 때만 믿는다. 스크롤 중이거나 목록이 다시 그려지는 순간을 피한다. */
    private fun settledRows(slot: Slot, wait: Boolean): List<Row> {
        val begin = ui.now()
        var before: List<String>? = null
        while (true) {
            val root = look()
            val rows = root?.let { rowsNamed(it, slot) }
            val ids = rows?.map { it.id }
            // 첫 화면은 그려질 때까지 기다린다. 넘긴 화면에 후보가 없는 것은 정상이다.
            if (rows != null && ids == before && (rows.isNotEmpty() || !wait || ui.now() - begin >= 3_000)) return rows
            if (ui.now() - begin >= 4_000) { if (root == null) noWindow(); throw Changed() }
            before = ids
            pause()
        }
    }

    /** 후보가 여럿일 때: 인원수까지 적었으면 그것이 맞는 하나, 아니면 힌트가 가장 많이 맞는 하나. 그 밖에는 고르지 않는다. */
    private fun narrow(slot: Slot, rows: List<Row>): Row {
        rows.filter { it.grade == Grade.FULL }.let { if (it.size == 1) { note("적은 인원수까지 맞는 방 하나로 좁힘"); return it[0] } }
        val scores = rows.map { it to RoomName.hintScore(slot.hint, it.others) }
        val best = scores.maxOf { it.second }
        val top = scores.filter { it.second == best }
        if (best > 0 && top.size == 1) { note("힌트 ${best}개가 맞는 방 하나로 좁힘"); return top[0].first }
        stop("이름이 같거나 비슷한 방이 ${rows.size}개라 멈췄습니다. " +
            if (slot.hint.isEmpty()) "인원수까지 적거나 힌트를 적으세요" else "인원수나 힌트로도 하나로 좁혀지지 않습니다", "ambiguous")
    }

    private fun click(r: Row, rivals: Boolean): Room {
        if (!r.node.click()) stop("방을 누를 수 없습니다", "roomNotFound")
        return Room(r.label, r.count, rivals)
    }

    /** 방 이름은 그 줄의 맨 위 글이어야 한다. 마지막 메시지가 우연히 방 이름과 같은 줄을 고르지 않기 위해서다. */
    private fun rowsNamed(root: UiNode, slot: Slot): List<Row> {
        val found = LinkedHashMap<UiNode, Row>()
        var countsShown = false
        for (n in root.walk()) {
            if (label(n).isEmpty() || n.scrollable || !inBigList(n, root.bottom)) continue
            val row = clickTarget(n)?.takeIf { !it.scrollable } ?: continue
            val others = row.walk().filter { it != n && it.text.isNotBlank() }.toList()
            if (n.text.isBlank() && others.isNotEmpty()) continue            // 설명(desc)은 글이 하나도 없는 줄에서만 이름으로 본다
            if (others.any { it.bottom <= n.top }) continue
            val beside = if (NUMBER.matches(label(n))) null else countBeside(n, row)
            if (beside != null) countsShown = true
            val g = RoomName.grade(slot.name, label(n), beside)
            if (g == Grade.NONE || (found[row]?.grade ?: Grade.NONE) >= g) continue
            found[row] = Row(row, label(n), g, beside ?: RoomName.split(label(n)).second, others.map { it.text })
        }
        // 인원수를 적었는데, 다른 단톡방에는 보이는 인원수가 이 줄에만 없으면 이름이 같은 1:1 방이다
        val group = RoomName.split(slot.name).second != null && countsShown
        return found.values.filter { !(group && it.count == null) }
    }

    /** 이름과 같은 높이, 오른쪽에 있는 숫자. 아랫줄의 안 읽은 메시지 배지와 구분한다. */
    private fun countBeside(name: UiNode, row: UiNode): Int? = row.walk()
        .filter { it != name && it.left > name.left && (it.top + it.bottom) / 2 in name.top..name.bottom }
        .mapNotNull { NUMBER.matchEntire(label(it))?.groupValues?.get(1)?.toInt() }.firstOrNull()

    // ── 4~6. 방 확인, 입력, 전송 ─────────────────────────────────

    /**
     * 열린 방의 위쪽 제목이 고른 방의 것인지. 인원수를 뺀 이름으로 비교한다.
     * 이름이 겹치는 후보 중에서 고른 방이면 인원수도 어긋나지 않아야 한다.
     * 제목 대신 참여자 이름이 보이는 방은, 힌트의 이름 두 개 이상이 모두 보일 때 인정한다.
     */
    private fun checkTitle(slot: Slot, room: Room) {
        var heads = emptyList<String>()
        val people = slot.hint.split(',', '，', '、').map(String::trim).filter { t -> t.any(Char::isLetter) }.distinct()
        try {
            waitFor("열린 방의 제목이 '${RoomName.normalizeRoomTitle(slot.name)}'과 달라 멈췄습니다", "titleMismatch", 3_000) { root ->
                val h = root.bottom
                if (isList(root, true)) return@waitFor null
                val head = root.walk().filter { it.bottom < h / 4 && !it.editable && !inBigList(it, h) }.toList()
                heads = head.flatMap { listOf(it.text, it.desc) }.filter { it.isNotBlank() }.distinct()
                // 제목과 같은 높이, 오른쪽에 따로 있는 "3" 또는 "3명"
                fun countNextTo(n: UiNode) = head.filter { it != n && it.left > n.left && (it.top + it.bottom) / 2 in n.top..n.bottom }
                    .firstNotNullOfOrNull { NUMBER.matchEntire(label(it))?.groupValues?.get(1)?.toInt() }
                val title = head.firstOrNull { n ->
                    val count = countNextTo(n) ?: room.count
                    listOf(n.text, n.desc).any { RoomName.titleMatches(slot.name, room.label, it, count) }
                }
                when {
                    title != null -> {
                        val count = countNextTo(title) ?: RoomName.split(label(title)).second
                        true.takeIf { !(room.rivals && count != null && room.count != null && count != room.count) }
                    }
                    people.size >= 2 && RoomName.hintScore(people.joinToString(","), heads) == people.size -> true
                    else -> null
                }
            }
        } catch (e: Stop) {
            if (e.result.code == "titleMismatch") note("위쪽 글 ${heads.map(RoomName::shape)}, 설정한 이름 ${RoomName.shape(slot.name)}, 이름을 포함한 글 ${heads.count { RoomName.key(it).contains(RoomName.key(RoomName.normalizeRoomTitle(slot.name))) }}개, 같은 글 ${heads.count { RoomName.titleMatches(slot.name, room.label, it, room.count) }}개" +
                if (people.isEmpty()) "" else ", 힌트 ${RoomName.hintScore(people.joinToString(","), heads)}/${people.size}개 보임")
            throw e
        }
    }

    private fun inputIn(root: UiNode) = root.walk().filter { it.editable && it.top > root.bottom / 5 }.singleOrNull()

    private fun sendButtonIn(root: UiNode): UiNode? {
        val input = inputIn(root) ?: return null
        return root.walk().filter { n -> SEND.matches(n.text.trim()) || SEND.matches(n.desc.trim()) }
            .filter { it.bottom > input.top - root.bottom / 10 }      // 메시지 본문의 "전송"이라는 글이 아니라 입력칸 옆의 버튼
            .mapNotNull(::clickTarget).distinct().singleOrNull()
    }

    /** 입력칸과 같은 높이에서 오른쪽에 있는 버튼들. */
    private fun besideInput(root: UiNode): List<UiNode> {
        val input = inputIn(root) ?: return emptyList()
        val y = (input.top + input.bottom) / 2
        return root.walk().filter { it.clickable && !it.editable && y in it.top..it.bottom && it.left >= root.right * 7 / 10 && it.right - it.left < root.right / 3 }.toList()
    }

    /** "메시지 전송하기"처럼 이름에 전송이 들어간, 입력칸 오른쪽의 버튼이 하나뿐일 때. 예약, 송금 같은 다른 기능은 뺀다. */
    private fun sendNearInput(root: UiNode): UiNode? =
        besideInput(root).filter { b -> b.walk().any { SEND_WORD.containsMatchIn(label(it)) } && b.walk().none { NOT_SEND.containsMatchIn(label(it)) } }.distinct().singleOrNull()

    /** 이름 없는 전송 버튼: 글을 쓴 뒤에 입력칸 오른쪽에 새로 생긴, 이름 없는 버튼이 하나뿐일 때만. */
    private fun newButtonIn(root: UiNode, before: Set<UiNode>): UiNode? =
        besideInput(root).filter { b -> b !in before && b.walk().all { label(it).isEmpty() } }.distinct().singleOrNull()

    // ── 공통 ─────────────────────────────────────────────────────

    private fun label(n: UiNode) = n.text.trim().ifEmpty { n.desc.trim() }
    private fun isSelected(n: UiNode) = n.selected || n.parent?.selected == true || n.children.any { it.selected }
    private fun bigList(root: UiNode) = root.walk().firstOrNull { isBig(it, root.bottom) }
    /** 화면의 1/3 이 넘는 스크롤 영역 중 가장 안쪽 것. 탭을 좌우로 넘기는 바깥 틀을 목록으로 착각하지 않는다. */
    private fun isBig(n: UiNode, h: Int): Boolean = tall(n, h) && n.walk().drop(1).none { tall(it, h) }
    private fun tall(n: UiNode, h: Int) = n.scrollable && !n.editable && n.bottom - n.top > h / 3
    private fun inBigList(n: UiNode, h: Int) = n.ancestors().any { isBig(it, h) }
    private fun clickTarget(n: UiNode): UiNode? = (sequenceOf(n) + n.ancestors()).take(5).firstOrNull { it.clickable }
    private fun UiNode.ancestors() = generateSequence(parent) { it.parent }
    private fun UiNode.walk(): Sequence<UiNode> = sequence { yield(this@walk); for (c in children) yieldAll(c.walk()) }

    private fun look(): UiNode? {
        if (ui.locked()) throw Stop(LOCKED)
        return ui.root()
    }

    private fun <T : Any> waitFor(reason: String, code: String, ms: Long = 4_000, find: (UiNode) -> T?): T {
        val until = minOf(ui.now() + ms, deadline)
        while (true) {
            val root = look()
            root?.let(find)?.let { return it }
            if (ui.now() >= until) { if (root == null) noWindow(); stop(reason, code) }
            pause()
        }
    }

    private fun pause(ms: Long = 200) {
        if (ui.now() >= deadline) stop("시간이 너무 오래 걸려 멈췄습니다", "timeout")
        ui.sleep(ms)
    }

    /** 카톡 화면이 없을 때, 읽지 못한 것인지 다른 앱이 앞에 있는 것인지 구분한다. */
    private fun noWindow(): Nothing {
        val p = ui.foreground() ?: stop("화면 정보를 읽지 못했습니다. 접근성 서비스를 껐다 켜 보세요", "noWindow")
        stop("카카오톡이 아닌 화면이 앞에 있습니다 ($p)", "otherApp")
    }

    private fun stop(reason: String, code: String): Nothing =
        throw Stop(ReplyResult("[${step.ordinal + 1}/${Step.values().size} ${step.title}] $reason", code))

    /** 진단용 화면 요약. 카톡 메뉴 이름만 적고 나머지 글은 길이만 남긴다. */
    private fun describe(root: UiNode?): String {
        if (root == null) return "화면: 카카오톡 아님, 앞에 있는 앱 ${ui.foreground() ?: "읽을 수 없음"}"
        val h = root.bottom.coerceAtLeast(1); val w = root.right.coerceAtLeast(1)
        val all = root.walk().take(2000).toList()
        val tools = besideInput(root).toSet()                 // 입력칸 옆 버튼의 이름은 앱의 메뉴라 그대로 적는다
        fun show(n: UiNode) = label(n).let { l ->
            val name = if (l.isEmpty()) "이름없음" else if (SEND.matches(l) || clickTarget(n) in tools) l.take(20) else if (l in KNOWN || CHAT.matches(l) && l.length < 20) l else "글${l.length}자"
            "$name(${n.left * 100 / w},${n.top * 100 / h}${if (clickTarget(n) != null) " 버튼" else ""}${if (isSelected(n)) " 선택" else ""})"
        }
        val top = all.filter { it.bottom < h * 3 / 10 && !inBigList(it, h) && label(it).isNotEmpty() }.take(12)
        val low = all.filter { it.top > h * 4 / 5 && !inBigList(it, h) && (it.clickable || label(it).isNotEmpty()) }.take(12)
        return "화면: 요소 ${all.size}, 큰 목록 ${if (bigList(root) != null) "있음" else "없음"}, 입력창 ${all.count { it.editable }}\n" +
            "  위: ${top.joinToString(" ", transform = ::show).ifEmpty { "없음" }}\n  아래: ${low.joinToString(" ", transform = ::show).ifEmpty { "없음" }}"
    }

    companion object {
        private const val TOTAL_MS = 45_000L
        private const val MAX_SCROLL = 4
        private const val RETRIES = 2
        private val NUMBER = Regex("""^\(?(\d{1,4})\)?\s*(명.*)?$""")
        /** "채팅", "채팅 탭", "채팅, 새 메시지 3개", "채팅 12", "Chats" … "채팅 설정"이나 "채팅방 만들기"는 아니다. */
        private val CHAT = Regex("""^(채팅|채팅방|채팅 목록|chats?|トーク|チャット|聊天)(\s*(탭|tab))?(\s*[,·(].*|\s+\d+.*|\s+(새|안|읽지|선택|new|unread|selected).*)?$""", RegexOption.IGNORE_CASE)
        private val OTHER_TABS = setOf("친구", "친구 탭", "오픈채팅", "오픈채팅 탭", "지금", "지금 탭", "쇼핑", "쇼핑 탭", "더보기", "더보기 탭", "Friends", "Open Chat", "Now", "Shopping", "More")
        private val ALL = setOf("전체", "All")
        private val UNREAD = setOf("안읽음", "안 읽음", "읽지 않음", "Unread")
        private val OTHER_CHIPS = setOf("ChatGPT", "통화", "Calls")
        private val KNOWN = OTHER_TABS + ALL + UNREAD + OTHER_CHIPS + setOf("검색", "Search", "전송", "메시지 입력", "닫기", "확인", "취소")
        private val SEND = Regex("""^((메시지\s*)?(전송|보내기)(\s*버튼)?|send(\s*message)?)$""", RegexOption.IGNORE_CASE)
        private val SEND_WORD = Regex("전송|보내기|send", RegexOption.IGNORE_CASE)
        private val NOT_SEND = Regex("예약|송금|선물|음성|파일|사진|위치|연락처|voice|file|gift", RegexOption.IGNORE_CASE)
        val LOCKED = ReplyResult("휴대폰이 잠겨 있어 선톡을 보낼 수 없습니다", "phoneLocked")
    }
}
