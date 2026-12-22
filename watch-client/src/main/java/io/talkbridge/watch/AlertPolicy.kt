package io.talkbridge.watch

/**
 * 알림으로 화면을 켜거나 진동할지 정한다. 단톡방에 메시지가 쏟아져도 배터리를 쓰지 않도록
 * 5분에 [MAX_WAKES] 번까지만 화면을 켠다(최대 [SCREEN_MS] × 6 = 48초). 사용자가 팝업을 만지면 다시 센다.
 */
class AlertPolicy {
    private val wakes = ArrayDeque<Long>()
    private var vibratedAt = Long.MIN_VALUE / 2

    @Synchronized fun wake(now: Long): Boolean {
        while (wakes.isNotEmpty() && now - wakes.first() !in 0 until WINDOW_MS) wakes.removeFirst()
        if (wakes.size >= MAX_WAKES) return false
        wakes.addLast(now)
        return true
    }

    /** 진동 무늬 하나가 끝나기 전에 겹쳐 울리지 않게 한다. */
    @Synchronized fun vibrate(now: Long): Boolean {
        if (now - vibratedAt in 0 until VIBRATE_GAP_MS) return false
        vibratedAt = now
        return true
    }

    @Synchronized fun userTouched() = wakes.clear()

    companion object {
        /** 만지지 않으면 이 시간 뒤에 팝업을 닫고 화면을 놓아준다. */
        const val SCREEN_MS = 8_000L
        const val WINDOW_MS = 5 * 60_000L
        const val MAX_WAKES = 6
        const val VIBRATE_GAP_MS = 2_500L
    }
}
