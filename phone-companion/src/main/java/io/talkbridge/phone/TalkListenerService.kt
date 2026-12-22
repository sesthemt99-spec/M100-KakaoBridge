package io.talkbridge.phone

import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class TalkListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        instance = this
        Bridge.listenerConnected = true
        if (Bridge.store.enabled) BridgeService.start(this)
        rescan()
    }

    override fun onListenerDisconnected() {
        instance = null
        Bridge.listenerConnected = false
        // 시스템이 연결을 끊었으면(메모리 부족 등) 다시 묶어 달라고 요청한다.
        requestRebind(ComponentName(this, TalkListenerService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = Bridge.onNotification(sbn)

    /** 이미 떠 있는 알림에서 메시지와 답장 액션을 복구한다. 중복은 필터와 워치 DB 가 걸러 낸다. */
    fun rescan() {
        val list = try { activeNotifications } catch (e: RuntimeException) { null } ?: return
        list.sortedBy { it.postTime }.forEach(Bridge::onNotification)
    }

    companion object {
        @Volatile var instance: TalkListenerService? = null; private set
    }
}
