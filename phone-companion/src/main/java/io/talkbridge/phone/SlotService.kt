package io.talkbridge.phone

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * 고정 방 선톡 전용 접근성 서비스. 설정에서 직접 켜야만 동작한다.
 * 선톡을 보내는 몇 초 동안만 카카오톡 화면을 읽고, 평소에는 이벤트를 받아도 아무것도 하지 않는다.
 * (accessibility_service.xml 에서 카카오톡 밖의 이벤트는 받지 않도록 제한한다)
 */
class SlotService : AccessibilityService() {
    override fun onServiceConnected() { instance = this; Bridge.accessibilityChanged() }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; Bridge.accessibilityChanged(); return super.onUnbind(intent) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    fun device(): UiDevice = Device()

    private inner class Device : UiDevice {
        private val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        private val guard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        private var lock: PowerManager.WakeLock? = null

        override fun locked() = guard.isKeyguardLocked
        override fun wake() {
            @Suppress("DEPRECATION")
            lock = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "talkbridge:slot").apply { acquire(50_000) }
        }
        override fun release() { lock?.let { if (it.isHeld) it.release() }; lock = null }
        override fun open(): Boolean {
            val i = packageManager.getLaunchIntentForPackage(NotificationParser.KAKAO) ?: return false
            return try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); true } catch (e: RuntimeException) { false }
        }
        override fun root(): UiNode? {
            if (Build.VERSION.SDK_INT >= 33) clearCache()          // 화면이 바뀐 직후 예전 내용을 읽지 않게
            val active = rootInActiveWindow
            if (active?.packageName?.toString() == NotificationParser.KAKAO) return Node(active, null)
            // 활성 창 정보가 비어 있는 기기: 맨 위 앱 창이 카톡일 때만 쓴다. 다른 앱이 위에 있으면 건드리지 않는다.
            if (active != null) return null
            return topApp()?.takeIf { it.packageName?.toString() == NotificationParser.KAKAO }?.let { Node(it, null) }
        }
        override fun foreground(): String? = (rootInActiveWindow ?: topApp())?.packageName?.toString()
        private fun topApp(): AccessibilityNodeInfo? =
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }?.root
        override fun back() { performGlobalAction(GLOBAL_ACTION_BACK) }
        override fun home() { performGlobalAction(GLOBAL_ACTION_HOME) }
        override fun now() = SystemClock.uptimeMillis()
        override fun sleep(ms: Long) = Thread.sleep(ms)
    }

    /** 한 번 읽은 화면의 사본. 부모와 자식을 기억해 같은 화면을 여러 번 훑어도 다시 묻지 않는다. */
    private class Node(private val n: AccessibilityNodeInfo, override val parent: UiNode?) : UiNode {
        private val box = Rect().also(n::getBoundsInScreen)
        override val text = n.text?.toString().orEmpty()
        override val desc = n.contentDescription?.toString().orEmpty()
        override val clickable = n.isClickable && n.isEnabled
        override val editable = n.isEditable
        override val scrollable = n.isScrollable
        override val selected = n.isSelected || n.isChecked
        override val showingHint = Build.VERSION.SDK_INT >= 26 &&
            (n.isShowingHintText || !n.hintText.isNullOrEmpty() && n.hintText.toString() == text)
        override val left get() = box.left
        override val top get() = box.top
        override val right get() = box.right
        override val bottom get() = box.bottom
        override val children: List<UiNode> by lazy(LazyThreadSafetyMode.NONE) {
            (0 until n.childCount).mapNotNull { n.getChild(it) }.filter { it.isVisibleToUser }.map { Node(it, this) }
        }
        override fun click() = n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        override fun setText(s: String) = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s) })
        override fun scrollForward() = n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        override fun scrollBackward() = n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        override fun equals(other: Any?) = other is Node && other.n == n
        override fun hashCode() = n.hashCode()
    }

    companion object { @Volatile var instance: SlotService? = null; private set }
}
