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

        override val height get() = resources.displayMetrics.heightPixels
        override fun locked() = guard.isKeyguardLocked
        override fun wake() {
            @Suppress("DEPRECATION")
            lock = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "talkbridge:slot").apply { acquire(30_000) }
        }
        override fun release() { lock?.let { if (it.isHeld) it.release() }; lock = null }
        override fun open(): Boolean {
            val i = packageManager.getLaunchIntentForPackage(NotificationParser.KAKAO) ?: return false
            return try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); true } catch (e: RuntimeException) { false }
        }
        override fun root(): UiNode? = rootInActiveWindow?.takeIf { it.packageName == NotificationParser.KAKAO }?.let(::Node)
        override fun home() { performGlobalAction(GLOBAL_ACTION_HOME) }
        override fun now() = SystemClock.uptimeMillis()
        override fun sleep(ms: Long) = Thread.sleep(ms)
    }

    private class Node(private val n: AccessibilityNodeInfo) : UiNode {
        private val box = Rect().also(n::getBoundsInScreen)
        override val text get() = n.text?.toString().orEmpty()
        override val desc get() = n.contentDescription?.toString().orEmpty()
        override val clickable get() = n.isClickable && n.isEnabled
        override val editable get() = n.isEditable
        override val scrollable get() = n.isScrollable
        override val showingHint get() = Build.VERSION.SDK_INT >= 26 && n.isShowingHintText
        override val top get() = box.top
        override val bottom get() = box.bottom
        override val parent: UiNode? get() = n.parent?.let(::Node)
        override val children get() = (0 until n.childCount).mapNotNull { n.getChild(it) }.filter { it.isVisibleToUser }.map(::Node)
        override fun click() = n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        override fun setText(s: String) = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s) })
        override fun scrollForward() = n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        override fun equals(other: Any?) = other is Node && other.n == n
        override fun hashCode() = n.hashCode()
    }

    companion object { @Volatile var instance: SlotService? = null; private set }
}
