package io.talkbridge.core

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.security.MessageDigest

/**
 * RFC 6455 WebSocket 의 필요한 부분만 구현한 링크 (외부 라이브러리 없이 구형 기기에서 동작).
 * 바이너리 프레임, ping/pong, close 를 지원한다. 조각난(fragmented) 메시지는 쓰지 않으므로 거부한다.
 */
class WebSocketLink private constructor(
    private val socket: Socket,
    private val input: DataInputStream,
    private val isClient: Boolean
) : FrameLink {
    override val remote: String = socket.inetAddress?.hostAddress ?: "?"
    private val out = socket.getOutputStream()
    private val writeLock = Any()

    override fun send(frame: ByteArray) {
        if (frame.size > FrameLink.MAX_FRAME) throw IOException("frame too large")
        writeFrame(OP_BINARY, frame)
    }

    override fun receive(): ByteArray {
        while (true) {
            val b0 = input.readUnsignedByte()
            val b1 = input.readUnsignedByte()
            if (b0 and 0x80 == 0 || b0 and 0x70 != 0) throw IOException("unsupported websocket frame")
            val masked = b1 and 0x80 != 0
            if (masked == isClient) throw IOException("bad websocket masking")
            val len: Long = when (val l = b1 and 0x7f) {
                126 -> input.readUnsignedShort().toLong()
                127 -> input.readLong()
                else -> l.toLong()
            }
            if (len < 0 || len > FrameLink.MAX_FRAME) throw IOException("bad frame length $len")
            val mask = if (masked) ByteArray(4).also { input.readFully(it) } else null
            val body = ByteArray(len.toInt()).also { input.readFully(it) }
            if (mask != null) applyMask(body, 0, body.size, mask)
            when (b0 and 0x0f) {
                OP_BINARY -> return body
                OP_PING -> writeFrame(OP_PONG, body)
                OP_PONG -> Unit
                OP_CLOSE -> throw IOException("websocket closed by peer")
                else -> throw IOException("unsupported websocket opcode")
            }
        }
    }

    private fun writeFrame(op: Int, body: ByteArray) {
        val ext = if (body.size < 126) 0 else if (body.size < 65536) 2 else 8
        val head = 2 + ext + if (isClient) 4 else 0
        val buf = ByteArray(head + body.size)
        buf[0] = (0x80 or op).toByte()
        val maskBit = if (isClient) 0x80 else 0
        when (ext) {
            0 -> buf[1] = (maskBit or body.size).toByte()
            2 -> {
                buf[1] = (maskBit or 126).toByte()
                buf[2] = (body.size ushr 8).toByte(); buf[3] = body.size.toByte()
            }
            else -> { buf[1] = (maskBit or 127).toByte(); buf.putLong(2, body.size.toLong()) }
        }
        System.arraycopy(body, 0, buf, head, body.size)
        if (isClient) {
            val mask = Crypto.random(4)
            System.arraycopy(mask, 0, buf, head - 4, 4)
            applyMask(buf, head, body.size, mask)
        }
        synchronized(writeLock) { out.write(buf); out.flush() }
    }

    override fun close() = socket.close()

    companion object {
        const val PATH = "/bridge/v1"
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val MAX_HEADER = 4096
        private const val OP_BINARY = 2
        private const val OP_CLOSE = 8
        private const val OP_PING = 9
        private const val OP_PONG = 10

        private fun applyMask(b: ByteArray, off: Int, len: Int, mask: ByteArray) {
            for (i in 0 until len) b[off + i] = (b[off + i].toInt() xor mask[i and 3].toInt()).toByte()
        }

        internal fun acceptKey(key: String): String = Base64.encode(
            MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray(Charsets.US_ASCII))
        )

        /** 서버 측 업그레이드. */
        fun accept(socket: Socket): WebSocketLink {
            socket.tcpNoDelay = true
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val (first, headers) = readHead(input)
            val key = headers["sec-websocket-key"]
            val ok = first.startsWith("GET $PATH ") && key != null &&
                headers["upgrade"].equals("websocket", ignoreCase = true) &&
                headers["sec-websocket-version"] == "13" &&
                "origin" !in headers                       // 웹페이지가 브라우저로 접속하는 것을 막는다
            val out = socket.getOutputStream()
            if (!ok) {
                out.write("HTTP/1.1 400 Bad Request\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
                throw IOException("not a bridge websocket request")
            }
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: ${acceptKey(key!!)}\r\n\r\n").toByteArray(Charsets.US_ASCII))
            out.flush()
            return WebSocketLink(socket, input, isClient = false)
        }

        /** 클라이언트 측 업그레이드. */
        fun connect(socket: Socket, host: String, port: Int): WebSocketLink {
            socket.tcpNoDelay = true
            val key = Base64.encode(Crypto.random(16))
            val out = socket.getOutputStream()
            out.write(("GET $PATH HTTP/1.1\r\nHost: $host:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray(Charsets.US_ASCII))
            out.flush()
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val (first, headers) = readHead(input)
            if (!first.startsWith("HTTP/1.1 101") || headers["sec-websocket-accept"] != acceptKey(key))
                throw IOException("websocket upgrade refused")
            return WebSocketLink(socket, input, isClient = true)
        }

        private fun readHead(input: DataInputStream): Pair<String, Map<String, String>> {
            val sb = StringBuilder()
            while (!sb.endsWith("\r\n\r\n")) {
                if (sb.length > MAX_HEADER) throw IOException("http header too large")
                sb.append(input.readUnsignedByte().toChar())
            }
            val lines = sb.split("\r\n").filter { it.isNotEmpty() }
            if (lines.isEmpty()) throw IOException("empty http header")
            val headers = HashMap<String, String>()
            for (l in lines.drop(1)) {
                val i = l.indexOf(':')
                if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
            }
            return lines[0] to headers
        }
    }
}

/** java.util.Base64 는 API 26+, android.util.Base64 는 JVM 테스트에서 못 써서 직접 둔다. */
internal object Base64 {
    private const val T = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    fun encode(b: ByteArray): String {
        val sb = StringBuilder((b.size + 2) / 3 * 4)
        var i = 0
        while (i < b.size) {
            val n = (b[i].toInt() and 255 shl 16) or
                ((if (i + 1 < b.size) b[i + 1].toInt() and 255 else 0) shl 8) or
                (if (i + 2 < b.size) b[i + 2].toInt() and 255 else 0)
            sb.append(T[n ushr 18 and 63]).append(T[n ushr 12 and 63])
                .append(if (i + 1 < b.size) T[n ushr 6 and 63] else '=')
                .append(if (i + 2 < b.size) T[n and 63] else '=')
            i += 3
        }
        return sb.toString()
    }
}
