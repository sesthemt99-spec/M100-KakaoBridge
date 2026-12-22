package io.talkbridge.core

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** 순서가 보장되는 바이너리 프레임 통로. Wi-Fi/블루투스 차이는 여기서 끝난다. */
interface FrameLink : Closeable {
    val remote: String
    /** 여러 스레드에서 호출해도 프레임이 섞이지 않아야 한다. */
    @Throws(IOException::class) fun send(frame: ByteArray)
    /** 한 스레드에서만 호출한다. 연결이 끊기면 IOException. */
    @Throws(IOException::class) fun receive(): ByteArray

    companion object { const val MAX_FRAME = 64 * 1024 }
}

/** 휴대폰 쪽: 연결을 기다린다. */
interface ServerTransport {
    val name: String
    fun start(onLink: (FrameLink) -> Unit, onError: (String) -> Unit)
    fun stop()
}

/** 워치 쪽: 연결을 건다. 실패하면 IOException. */
interface ClientTransport {
    val name: String
    @Throws(IOException::class) fun connect(): FrameLink
}

/** 스트림 소켓(블루투스 RFCOMM)용: [길이 4바이트][본문]. */
class StreamFrameLink(
    override val remote: String,
    input: InputStream,
    private val output: OutputStream,
    private val closer: Closeable
) : FrameLink {
    private val input = DataInputStream(input)
    private val writeLock = Any()

    override fun send(frame: ByteArray) {
        if (frame.size > FrameLink.MAX_FRAME) throw IOException("frame too large")
        val buf = ByteArray(4 + frame.size)
        buf.putInt(0, frame.size)
        System.arraycopy(frame, 0, buf, 4, frame.size)
        synchronized(writeLock) { output.write(buf); output.flush() }
    }

    override fun receive(): ByteArray {
        val n = input.readInt()
        if (n < 0 || n > FrameLink.MAX_FRAME) throw IOException("bad frame length $n")
        return ByteArray(n).also { input.readFully(it) }
    }

    override fun close() = closer.close()
}

internal fun ByteArray.putInt(at: Int, v: Int) {
    this[at] = (v ushr 24).toByte(); this[at + 1] = (v ushr 16).toByte()
    this[at + 2] = (v ushr 8).toByte(); this[at + 3] = v.toByte()
}

internal fun ByteArray.putLong(at: Int, v: Long) {
    putInt(at, (v ushr 32).toInt()); putInt(at + 4, v.toInt())
}
