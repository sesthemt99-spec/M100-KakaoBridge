package io.talkbridge.phone

import io.talkbridge.core.ReplyResult
import io.talkbridge.core.SendGuard
import io.talkbridge.core.Slot
import io.talkbridge.core.Slots
import io.talkbridge.core.RoomName

/**
 * 선톡 한 건의 경로를 정한다.
 *  1. 켜진 슬롯이고 워치에 보인 이름과 설정된 이름이 같아야 한다.
 *  2. 그 방의 알림 답장 세션이 살아 있으면 그것으로 보낸다(화면을 건드리지 않고, 잠겨 있어도 된다).
 *  3. 없으면 접근성 서비스가 켜져 있을 때만 카카오톡 화면으로 보낸다.
 */
class SlotSender(
    private val slots: () -> Slots,
    private val guard: SendGuard,
    /** 이름이 같은 방이 하나뿐이고 세션이 살아 있으면 보내고 결과를, 아니면 null. */
    private val viaNotification: (name: String, text: String) -> ReplyResult?,
    /** 접근성 서비스가 꺼져 있으면 null. */
    private val screen: () -> UiDevice?,
    /** 화면으로 보냈거나 시험했을 때의 단계별 기록. */
    private val onReport: (String) -> Unit = {}
) {
    fun send(number: Int, shownName: String, text: String): ReplyResult {
        val slot = slots().active(number) ?: return ReplyResult("휴대폰에서 꺼진 슬롯입니다", "slotOff")
        if (!RoomName.same(slot.name, shownName)) return ReplyResult("휴대폰에서 방이 바뀌었습니다. 다시 선택하세요", "slotChanged")
        when (guard.begin(slot, text)) {
            SendGuard.Verdict.BUSY -> return ReplyResult("다른 선톡을 보내는 중입니다", "busy")
            SendGuard.Verdict.DUPLICATE -> return ReplyResult("같은 글을 방금 보냈습니다", "duplicate")
            SendGuard.Verdict.OK -> Unit
        }
        var maybeSent = true                       // 예외로 끝나면 보냈을 수도 있다고 본다
        try {
            // 힌트는 같은 이름의 방이 있을 때 적는다. 알림만으로는 어느 방인지 구분할 수 없어 화면으로만 보낸다.
            if (slot.hint.isEmpty()) viaNotification(slot.name, text)?.let { if (it.ok) return it }
            val device = screen()
            if (device == null) { maybeSent = false; return NO_SERVICE }
            val r = ChatDriver(device).send(slot, text)
            maybeSent = r.maybeSent
            onReport("선톡 · ${r.result.code.ifEmpty { "성공" }}\n${r.report}")
            return r.result
        } catch (e: RuntimeException) {            // 화면이 바뀌는 순간의 접근성 오류
            return ReplyResult("선톡 처리 중 오류 — 카톡에서 확인하세요", "unconfirmed")
        } finally { guard.end(slot, text, maybeSent) }
    }

    /** 휴대폰 화면의 "전송 없이 시험". */
    fun test(number: Int): ReplyResult {
        val slot = slots().active(number) ?: return ReplyResult("슬롯을 켜고 저장하세요", "slotOff")
        val probe = "\u0000test"
        if (guard.begin(slot, probe) != SendGuard.Verdict.OK) return ReplyResult("다른 선톡을 보내는 중입니다", "busy")
        try {
            val r = ChatDriver(screen() ?: return NO_SERVICE).send(slot, "", dryRun = true)
            onReport("시험 · ${r.result.code.ifEmpty { "성공" }}\n${r.report}")
            return r.result
        }
        catch (e: RuntimeException) { return ReplyResult("시험 중 오류: ${e.javaClass.simpleName}", "error") } finally { guard.end(slot, probe, false) }
    }

    companion object {
        val NO_SERVICE = ReplyResult("답장 세션이 없고 휴대폰의 접근성 서비스도 꺼져 있습니다", "accessibilityOff")
    }
}
