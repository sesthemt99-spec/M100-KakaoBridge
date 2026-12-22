package io.talkbridge.phone

import android.content.Context
import io.talkbridge.core.Crypto
import io.talkbridge.core.DeviceStore
import io.talkbridge.core.Slots

class PhoneStore(context: Context) : DeviceStore {
    private val p = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
    private val devices = context.getSharedPreferences("devices", Context.MODE_PRIVATE)

    val serverId: String = p.getString("id", null) ?: Crypto.hex(Crypto.random(16)).also { p.edit().putString("id", it).apply() }
    var enabled: Boolean
        get() = p.getBoolean("enabled", true)
        set(v) = p.edit().putBoolean("enabled", v).apply()
    var wifi: Boolean
        get() = p.getBoolean("wifi", true)
        set(v) = p.edit().putBoolean("wifi", v).apply()
    var bluetooth: Boolean
        get() = p.getBoolean("bt", false)
        set(v) = p.edit().putBoolean("bt", v).apply()

    var slots: Slots
        get() = Slots.fromJson(p.getString("slots", null))
        set(v) = p.edit().putString("slots", v.toJson()).apply()

    // 값 형식: "<키 hex>|<이름>"
    override fun key(deviceId: String) = devices.getString(deviceId, null)?.let { Crypto.unhex(it.substringBefore('|')) }
    override fun save(deviceId: String, name: String, key: ByteArray) {
        devices.edit().putString(deviceId, "${Crypto.hex(key)}|$name").commit()
    }
    fun list(): Map<String, String> = devices.all.mapValues { (it.value as String).substringAfter('|') }
    fun remove(deviceId: String) { devices.edit().remove(deviceId).commit() }
}
