package io.talkbridge.watch

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import io.talkbridge.core.HandshakeException
import io.talkbridge.core.PairingManager
import io.talkbridge.core.Reject
import io.talkbridge.core.update.UpdateStatus
import java.io.IOException
import kotlin.concurrent.thread

// targetSdk 28 이라 설치 시 받은 BLUETOOTH 권한으로 충분하다. 새 OS 가 막으면 SecurityException 으로 처리한다.
@SuppressLint("MissingPermission")
class SetupActivity : WatchActivity() {
    private lateinit var status: TextView
    private lateinit var code: EditText
    private lateinit var host: EditText
    private lateinit var pair: TextView
    private lateinit var update: TextView
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.screen_setup)
        val p = Hub.prefs
        status = findViewById(R.id.status)
        code = findViewById(R.id.code)
        host = findViewById<EditText>(R.id.host).apply { setText(p.host) }
        pair = findViewById(R.id.pair)
        pair.setOnClickListener { startPairing() }

        val link = findViewById<LinearLayout>(R.id.link_options)
        layoutInflater.button(link, modeText()) { b ->
            p.mode = LinkMode.values().let { it[(p.mode.ordinal + 1) % it.size] }
            b.text = modeText(); applyLink()
        }
        layoutInflater.button(link, btText()) { b -> pickBluetooth(b) }

        val more = findViewById<LinearLayout>(R.id.more_options)
        flag(more, R.string.opt_vibrate, { p.vibrate }) { p.vibrate = it }
        flag(more, R.string.opt_popup, { p.popup }) { p.popup = it; if (it) askOverlay() }
        flag(more, R.string.opt_awake, { p.stayAwake }) { p.stayAwake = it; LinkService.start(this) }
        layoutInflater.button(more, shapeText()) { b ->
            p.shape = Shape.values().let { it[(p.shape.ordinal + 1) % it.size] }
            b.text = shapeText(); RoundInsets.apply(this, findViewById(R.id.scroll))
        }
        layoutInflater.button(more, getString(R.string.opt_presets)) { editPresets() }
        update = layoutInflater.button(more, "") { WatchUpdates.next(this) }
        layoutInflater.button(more, getString(R.string.opt_clear)) {
            confirm(R.string.clear_ask) { Hub.io.execute { Hub.db.clear(); Hub.avatars.clear(); Hub.changed() } }
        }
        layoutInflater.button(more, getString(R.string.opt_unpair)) { confirm(R.string.unpair_ask) { Hub.unpair() } }
        // 워치의 물리/제스처 뒤로가기와 같은 콜백
        findViewById<View>(R.id.back).setOnClickListener { @Suppress("DEPRECATION") onBackPressed() }
    }

    override fun onResume() { super.onResume(); RoundInsets.apply(this, findViewById<ViewGroup>(R.id.scroll)) }

    override fun onPause() {
        saveHost()
        super.onPause()
    }

    private fun saveHost() {
        val h = host.text.toString().trim()
        if (h != Hub.prefs.host) { Hub.prefs.host = h; Hub.reconnect() }
    }

    override fun refresh() {
        update.text = updateText()
        if (!busy) status.text = listOf(Hub.statusText(this), Hub.detail).filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun updateText(): String {
        val s = WatchUpdates.state
        return when (s.status) {
            UpdateStatus.IDLE -> getString(R.string.up_check, WatchUpdates.installed)
            UpdateStatus.CHECKING -> getString(R.string.up_checking)
            UpdateStatus.AVAILABLE -> getString(R.string.up_available, s.version, WatchUpdates.sizeKb)
            UpdateStatus.DOWNLOADING -> getString(R.string.up_downloading, s.percent)
            UpdateStatus.VERIFYING -> getString(R.string.up_verifying)
            UpdateStatus.READY_TO_INSTALL -> getString(R.string.up_install, s.version) + if (s.error != null) "\n${s.message}" else ""
            UpdateStatus.UP_TO_DATE -> getString(R.string.up_latest, s.version)
            UpdateStatus.FAILED -> getString(R.string.up_failed, s.message)
        }
    }

    private fun startPairing() {
        val digits = code.text.filter { it.isDigit() }.toString()
        if (busy) return
        if (digits.length != PairingManager.CODE_LENGTH) { status.text = getString(R.string.code_length); return }
        saveHost()
        busy = true
        status.setText(R.string.pairing)
        thread {
            val msg = try { Hub.pair(digits); R.string.paired } catch (e: HandshakeException) {
                when (e.reason) {
                    Reject.BAD_CODE, Reject.BAD_KEY -> R.string.pair_bad_code
                    Reject.PAIRING_CLOSED -> R.string.pair_closed
                    else -> R.string.pair_mismatch
                }
            } catch (e: IOException) { R.string.pair_unreachable }
            runOnUiThread {
                busy = false
                status.setText(msg)
                if (msg == R.string.paired) code.setText("")
            }
        }
    }

    private fun applyLink() { LinkService.start(this); Hub.reconnect() }
    private fun modeText() = getString(R.string.opt_mode, getString(when (Hub.prefs.mode) {
        LinkMode.WIFI -> R.string.mode_wifi; LinkMode.BLUETOOTH -> R.string.mode_bt; LinkMode.AUTO -> R.string.mode_auto }))
    private fun shapeText() = getString(R.string.opt_shape, getString(when (Hub.prefs.shape) {
        Shape.AUTO -> R.string.shape_auto; Shape.ROUND -> R.string.shape_round; Shape.SQUARE -> R.string.shape_square }))
    private fun btText() = getString(R.string.opt_bt, Hub.prefs.btName.ifEmpty { getString(R.string.none) })

    private fun pickBluetooth(b: TextView) {
        val devices = try {
            @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()?.bondedDevices?.toList().orEmpty()
        } catch (e: SecurityException) { emptyList() }
        if (devices.isEmpty()) { status.setText(R.string.bt_none); return }
        val names = devices.map { try { it.name } catch (e: SecurityException) { null } ?: it.address }
        AlertDialog.Builder(this).setItems(names.toTypedArray()) { _, i ->
            Hub.prefs.btAddress = devices[i].address; Hub.prefs.btName = names[i]
            b.text = btText(); applyLink()
        }.show()
    }

    /** Android 10 이상에서만: 화면이 켜져 있을 때도 팝업을 띄우려면 필요하다. 화면이 꺼져 있을 때는 없어도 뜬다. */
    private fun askOverlay() {
        if (Notifier.canStartFromBackground(this)) return
        try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        catch (e: RuntimeException) { status.setText(R.string.overlay_missing) }
    }

    private fun editPresets() {
        val e = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(Hub.prefs.presets.joinToString("\n"))
        }
        AlertDialog.Builder(this).setTitle(R.string.presets_hint).setView(e)
            .setPositiveButton(R.string.save) { _, _ -> Hub.prefs.presets = e.text.lines() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun flag(box: LinearLayout, label: Int, get: () -> Boolean, set: (Boolean) -> Unit) {
        fun text() = "${getString(label)}: ${getString(if (get()) R.string.on else R.string.off)}"
        layoutInflater.button(box, text()) { b -> set(!get()); b.text = text() }
    }

    private fun confirm(msg: Int, f: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton(android.R.string.ok) { _, _ -> f() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
}
