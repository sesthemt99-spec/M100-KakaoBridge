package io.talkbridge.core

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread

const val DEFAULT_PORT = 47100

/** Wi-Fi: WebSocket 서버. 사설망 주소에서 온 연결만 받는다. */
class TcpServerTransport(private val port: Int = DEFAULT_PORT) : ServerTransport {
    override val name = "Wi-Fi"
    @Volatile private var server: ServerSocket? = null
    val boundPort get() = server?.localPort ?: -1

    @Volatile private var stopped = false

    private fun bind(): ServerSocket = ServerSocket().apply {
        try { reuseAddress = true; bind(InetSocketAddress(port)) } catch (e: IOException) { close(); throw e }
    }

    override fun start(onLink: (FrameLink) -> Unit, onError: (String) -> Unit) {
        // 재시작 직후에는 이전 소켓이 아직 포트를 쥐고 있을 수 있어 잠시 다시 시도한다.
        val first = try { bind() } catch (_: IOException) { null }
        server = first
        val upgrades = Semaphore(8)
        thread(name = "tcp-accept", isDaemon = true) {
            var bound = first
            var tries = 0
            while (bound == null) {
                if (stopped) return@thread
                Thread.sleep(500)
                bound = try { bind() } catch (e: IOException) {
                    if (++tries == 10) { onError(e.message ?: "bind failed"); return@thread }
                    null
                }
            }
            val s: ServerSocket = bound
            server = s
            if (stopped) quiet(s)
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: IOException) {
                    if (!s.isClosed) { onError(e.message ?: "accept failed"); Thread.sleep(500) }   // fd 부족 등에서 폭주 방지
                    continue
                }
                if (!isLocal(c.inetAddress) || !upgrades.tryAcquire()) { quiet(c); continue }
                thread(name = "ws-upgrade", isDaemon = true) {
                    try {
                        c.soTimeout = 5000
                        val link = WebSocketLink.accept(c)
                        c.soTimeout = 0
                        c.keepAlive = true
                        onLink(link)
                    } catch (_: IOException) { quiet(c) } finally { upgrades.release() }
                }
            }
        }
    }

    override fun stop() { stopped = true; server?.let { quiet(it) } }

    companion object {
        fun isLocal(a: InetAddress) = a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
            (a.address.size == 16 && a.address[0].toInt() and 0xfe == 0xfc)     // IPv6 ULA
        private fun quiet(c: java.io.Closeable) { try { c.close() } catch (_: IOException) {} }
    }
}

/** Wi-Fi: 후보 주소(수동 입력, mDNS, 핫스팟 게이트웨이)를 차례로 시도한다. */
class TcpClientTransport(private val candidates: () -> List<Pair<String, Int>>) : ClientTransport {
    override val name = "Wi-Fi"
    override fun connect(): FrameLink {
        var last = IOException("휴대폰을 찾지 못했습니다")
        for ((host, port) in candidates().distinct()) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(host, port), 4000)
                s.soTimeout = 5000
                val link = WebSocketLink.connect(s, host, port)
                s.soTimeout = 0
                s.keepAlive = true
                return link
            } catch (e: IOException) {
                last = IOException("$host: ${e.message}")
                try { s.close() } catch (_: IOException) {}
            } catch (e: IllegalArgumentException) {       // 잘못 입력된 주소나 포트
                last = IOException("$host:$port 주소가 올바르지 않습니다")
                try { s.close() } catch (_: IOException) {}
            }
        }
        throw last
    }
}
