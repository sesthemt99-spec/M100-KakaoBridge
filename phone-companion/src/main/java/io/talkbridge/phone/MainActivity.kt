package io.talkbridge.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import io.talkbridge.core.DEFAULT_PORT
import io.talkbridge.core.PairingManager
import io.talkbridge.core.TcpServerTransport
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        click(R.id.grant_listener) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        click(R.id.grant_battery) { requestBatteryExemption() }
        click(R.id.pair) { newCode() }
        click(R.id.self_test) { SelfTest.post(this) }
        toggle(R.id.sw_enabled, Bridge.store.enabled) { on ->
            Bridge.store.enabled = on
            if (on) BridgeService.start(this) else BridgeService.stop(this)
        }
        toggle(R.id.sw_wifi, Bridge.store.wifi) { on -> Bridge.store.wifi = on; restart() }
        toggle(R.id.sw_bt, Bridge.store.bluetooth) { on ->
            Bridge.store.bluetooth = on
            if (on && needs(Manifest.permission.BLUETOOTH_CONNECT, 31)) requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 2)
            else restart()
        }
        if (needs(Manifest.permission.POST_NOTIFICATIONS, 33)) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        if (Bridge.store.enabled) BridgeService.start(this)
    }

    override fun onResume() { super.onResume(); Bridge.onChange = ::refresh; refresh() }
    override fun onPause() { Bridge.onChange = null; super.onPause() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { if (code == 2) restart(); refresh() }

    private fun needs(perm: String, sdk: Int) =
        Build.VERSION.SDK_INT >= sdk && checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED

    private fun restart() {
        if (!Bridge.store.enabled) return
        BridgeService.stop(this)
        window.decorView.postDelayed({ BridgeService.start(this) }, 600)
    }

    @SuppressLint("BatteryLife")   // 개인 설치용. 상시 연결이 이 앱의 핵심 기능이다.
    private fun requestBatteryExemption() {
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        catch (e: RuntimeException) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    private fun newCode() {
        val view = findViewById<TextView>(R.id.code)
        view.setText(R.string.code_making)
        thread {
            val code = Bridge.pairing.newCode().chunked(4).joinToString(" ")
            runOnUiThread { view.text = getString(R.string.code_ready, code, PairingManager.TTL_MS / 60_000) }
        }
    }

    private fun refresh() {
        val listener = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
            .split(':').any { ComponentName.unflattenFromString(it)?.packageName == packageName }
        val exempt = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        findViewById<View>(R.id.grant_listener).visibility = if (listener) View.GONE else View.VISIBLE
        findViewById<View>(R.id.grant_battery).visibility = if (exempt) View.GONE else View.VISIBLE
        val lines = mutableListOf<String>()
        lines += getString(if (!listener) R.string.st_no_listener else if (Bridge.listenerConnected) R.string.st_listener_ok else R.string.st_listener_wait)
        if (!exempt) lines += getString(R.string.st_battery)
        lines += if (Bridge.connected.isEmpty()) getString(R.string.st_no_watch) else getString(R.string.st_watch, Bridge.connected.joinToString())
        if (Bridge.store.wifi) lines += getString(R.string.st_address, addresses().ifEmpty { listOf("-") }.joinToString { "$it:$DEFAULT_PORT" })
        lines += getString(R.string.st_forwarded, Bridge.forwarded)
        Bridge.errors.forEach { (k, v) -> lines += "⚠ $k: $v" }
        findViewById<TextView>(R.id.status).text = lines.joinToString("\n")

        val box = findViewById<LinearLayout>(R.id.devices)
        box.removeAllViews()
        Bridge.store.list().forEach { (id, name) ->
            box.addView(Button(this).apply {
                text = getString(R.string.device_remove, name)
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity).setMessage(getString(R.string.device_remove_ask, name))
                        .setPositiveButton(R.string.remove) { _, _ -> Bridge.removeDevice(id); refresh() }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }
            })
        }
        if (box.childCount == 0) box.addView(TextView(this).apply { setText(R.string.no_devices) })
    }

    private fun addresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("ap") || it.name.startsWith("swlan") || it.name.startsWith("bt-pan")) }
            .flatMap { it.inetAddresses.toList() }.filter { it is Inet4Address && TcpServerTransport.isLocal(it) }.mapNotNull { it.hostAddress }
    } catch (e: Exception) { emptyList() }

    private fun click(id: Int, f: () -> Unit) = findViewById<View>(id).setOnClickListener { f() }
    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private fun toggle(id: Int, initial: Boolean, f: (Boolean) -> Unit) = findViewById<Switch>(id).run {
        isChecked = initial
        setOnCheckedChangeListener { _: CompoundButton, on: Boolean -> f(on) }
    }
}
