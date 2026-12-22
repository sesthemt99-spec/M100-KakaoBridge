package io.talkbridge.core

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

/** RFCOMM(클래식 블루투스). 두 기기가 시스템 설정에서 먼저 페어링돼 있어야 한다. */
val BRIDGE_UUID: UUID = UUID.fromString("6a1d3c52-7b0e-4f6b-9c1e-4d3130307462")

private fun BluetoothSocket.toLink() =
    StreamFrameLink(remoteDevice.address, inputStream, outputStream, this)

@SuppressLint("MissingPermission")   // 권한은 각 앱이 켜기 전에 확인하고, 없으면 SecurityException 을 오류로 알린다
class BluetoothServerTransport(private val adapter: BluetoothAdapter?) : ServerTransport {
    override val name = "Bluetooth"
    @Volatile private var running = false
    @Volatile private var server: BluetoothServerSocket? = null
    private var worker: Thread? = null

    override fun start(onLink: (FrameLink) -> Unit, onError: (String) -> Unit) {
        if (adapter == null) { onError("블루투스가 없습니다"); return }
        running = true
        worker = thread(name = "bt-accept", isDaemon = true) {
            var reported = ""
            fun report(m: String) { if (m != reported) { reported = m; onError(m) } }
            while (running) {
                try {
                    if (!adapter.isEnabled) throw IOException("블루투스가 꺼져 있습니다")
                    val s = adapter.listenUsingRfcommWithServiceRecord("TalkBridge", BRIDGE_UUID)
                    server = s
                    s.use {
                        reported = ""
                        while (running) {
                            val c = it.accept()
                            try { onLink(c.toLink()) } catch (_: IOException) { c.close() }
                        }
                    }
                } catch (e: IOException) { if (running) report(e.message ?: "accept failed")
                } catch (e: SecurityException) { report("블루투스 권한이 없습니다") }
                // 블루투스를 껐다 켜는 경우를 위해 다시 시도한다.
                try { if (running) Thread.sleep(15_000) } catch (_: InterruptedException) { return@thread }
            }
        }
    }

    override fun stop() {
        running = false
        try { server?.close() } catch (_: IOException) {}
        worker?.interrupt()
    }
}

@SuppressLint("MissingPermission")
class BluetoothClientTransport(private val adapter: BluetoothAdapter?, private val address: String) : ClientTransport {
    override val name = "Bluetooth"
    override fun connect(): FrameLink {
        val a = adapter ?: throw IOException("블루투스가 없습니다")
        if (!a.isEnabled) throw IOException("블루투스가 꺼져 있습니다")
        try {
            val s = a.getRemoteDevice(address).createRfcommSocketToServiceRecord(BRIDGE_UUID)
            try { a.cancelDiscovery() } catch (_: SecurityException) {}
            try { s.connect() } catch (e: IOException) { s.close(); throw e }
            return s.toLink()
        } catch (e: SecurityException) { throw IOException("블루투스 권한이 없습니다")
        } catch (e: IllegalArgumentException) { throw IOException("잘못된 블루투스 주소") }
    }
}
