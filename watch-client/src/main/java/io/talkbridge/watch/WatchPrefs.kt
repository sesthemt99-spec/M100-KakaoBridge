package io.talkbridge.watch

import android.content.Context
import io.talkbridge.core.BridgeClient
import io.talkbridge.core.Crypto
import io.talkbridge.core.Slot
import io.talkbridge.core.Slots

enum class LinkMode { WIFI, BLUETOOTH, AUTO }
enum class Shape { AUTO, ROUND, SQUARE }

class WatchPrefs(private val context: Context) : BridgeClient.State {
    private val p = context.getSharedPreferences("watch", Context.MODE_PRIVATE)
    private fun put(k: String, v: String?) = p.edit().putString(k, v).apply()

    val deviceId: String = p.getString("id", null) ?: Crypto.hex(Crypto.random(16)).also { put("id", it) }

    override var key: ByteArray?
        get() = p.getString("key", null)?.let(Crypto::unhex)
        set(v) { p.edit().putString("key", v?.let(Crypto::hex)).commit() }
    override var cursor: String
        get() = p.getString("cursor", "")!!
        set(v) = put("cursor", v)

    /** 휴대폰에서 켜 둔 선톡 방. 연결이 끊겨도 버튼이 남아 있도록 저장한다. */
    var slots: List<Slot>
        get() = Slots.fromJson(p.getString("slots", null)).enabled
        set(v) = put("slots", v.fold(Slots()) { a, s -> try { a.with(s.copy(hint = "${s.number}")) } catch (_: IllegalArgumentException) { a } }.toJson())

    var mode: LinkMode
        get() = LinkMode.values()[p.getInt("mode", 0)]
        set(v) = p.edit().putInt("mode", v.ordinal).apply()
    var shape: Shape
        get() = Shape.values()[p.getInt("shape", 0)]
        set(v) = p.edit().putInt("shape", v.ordinal).apply()
    /** 수동 입력 주소 "ip" 또는 "ip:port". 비어 있으면 자동 탐색. */
    var host: String
        get() = p.getString("host", "")!!
        set(v) = put("host", v)
    var lastHost: String
        get() = p.getString("lastHost", "")!!
        set(v) = put("lastHost", v)
    var btAddress: String
        get() = p.getString("bt", "")!!
        set(v) = put("bt", v)
    var btName: String
        get() = p.getString("btName", "")!!
        set(v) = put("btName", v)
    var vibrate: Boolean
        get() = p.getBoolean("vibrate", true)
        set(v) = p.edit().putBoolean("vibrate", v).apply()
    /** 새 메시지가 오면 화면을 켜고 대화를 바로 띄운다. 알림창이 없는 펌웨어용. */
    var popup: Boolean
        get() = p.getBoolean("popup", false)
        set(v) = p.edit().putBoolean("popup", v).apply()
    /** CPU 를 계속 깨워 둔다. 화면이 꺼지면 연결이 끊기는 펌웨어용. 배터리를 많이 쓴다. */
    var stayAwake: Boolean
        get() = p.getBoolean("awake", false)
        set(v) = p.edit().putBoolean("awake", v).apply()
    var presets: List<String>
        get() = p.getString("presets", null)?.split('\n')?.filter { it.isNotBlank() }
            ?: context.resources.getStringArray(R.array.default_presets).toList()
        set(v) = put("presets", v.map { it.replace('\n', ' ').trim() }.filter { it.isNotEmpty() }.joinToString("\n"))
}
