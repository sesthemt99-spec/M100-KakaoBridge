package io.talkbridge.core.update

import io.talkbridge.core.Crypto
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/*
 * 워치 앱 업데이트 전달. 구형 Android 는 최신 TLS 와 인증서를 지원하지 않는 경우가 많아
 * 휴대폰이 GitHub 에서 받아 검증한 APK 를 이미 인증된 암호화 채널로 넘긴다.
 *
 *   워치 → 폰  update_check { vn }
 *   폰 → 워치  update_info  { st: checking | latest | available | error, ver, size, sha, err, msg }
 *   워치 → 폰  update_get   { ver, off }                 조각 하나씩 요청한다(흐름 제어, 재시도)
 *   폰 → 워치  update_data  { ver, off, d(hex) } 또는 { ver, off, err }
 */

/** 휴대폰 쪽. [handle] 은 오래 걸릴 수 있으므로 수신 스레드가 아닌 곳에서 부른다. */
class WatchUpdateRelay(private val client: UpdateClient, private val dir: File) {
    fun handle(o: JSONObject, send: (JSONObject) -> Unit) {
        when (o.optString("t")) {
            "update_check" -> check(o.optString("vn"), send)
            "update_get" -> send(chunk(o))
        }
    }

    private fun check(current: String, send: (JSONObject) -> Unit) {
        fun info(st: String) = JSONObject().put("t", "update_info").put("st", st)
        send(info("checking"))
        try {
            val r = client.latest()
            val have = SemVer.parse(current)
            if (have != null && r.version <= have) { send(info("latest").put("ver", r.version.toString())); return }
            val f = client.download(r, "watch")
            send(info("available").put("ver", r.version.toString()).put("size", f.length()).put("sha", Checksum.of(f)))
        } catch (e: UpdateException) { send(info("error").put("err", e.error.code).put("msg", e.detail))
        } catch (e: IOException) { send(info("error").put("err", UpdateError.STORAGE.code)) }
    }

    private fun chunk(o: JSONObject): JSONObject {
        val ver = o.optString("ver"); val off = o.optLong("off", -1)
        val res = JSONObject().put("t", "update_data").put("ver", ver).put("off", off)
        val v = SemVer.parse(ver) ?: return res.put("err", UpdateError.INVALID_RESPONSE.code)     // 파일 이름에 쓰이므로 먼저 검사
        val f = File(dir, Release.apkName("watch", v))
        return try {
            RandomAccessFile(f, "r").use {
                if (off !in 0 until it.length()) return res.put("err", UpdateError.INVALID_RESPONSE.code)
                it.seek(off)
                val b = ByteArray(minOf(CHUNK.toLong(), it.length() - off).toInt())
                it.readFully(b)
                res.put("d", Crypto.hex(b))
            }
        } catch (e: IOException) { res.put("err", UpdateError.STORAGE.code) }
    }

    companion object { const val CHUNK = 16 * 1024 }      // hex 로 32KB, 프레임 한도 64KB 안
}

/** 워치 쪽. 블로킹이므로 작업 스레드에서 부른다. [send] 는 연결돼 있지 않으면 false. */
class WatchUpdateReceiver(
    private val dir: File,
    private val ackMs: Long = 12_000,
    private val replyMs: Long = 120_000,
    private val chunkMs: Long = 15_000,
    private val send: (JSONObject) -> Boolean
) {
    class Offer(val version: SemVer, val size: Long, val sha: String)

    private val inbox = LinkedBlockingQueue<JSONObject>()
    fun onMessage(o: JSONObject) { inbox.offer(o) }

    /** 새 버전이 없으면 null. */
    fun check(current: String): Offer? {
        inbox.clear()
        ask(JSONObject().put("t", "update_check").put("vn", current))
        var o = await(ackMs) { it.optString("t") == "update_info" }
            ?: throw UpdateException(UpdateError.TIMEOUT, "휴대폰 앱이 v1.2.0 이상인지 확인")
        if (o.optString("st") == "checking") o = await(replyMs) { it.optString("t") == "update_info" && it.optString("st") != "checking" }
            ?: throw UpdateException(UpdateError.TIMEOUT)
        return when (o.optString("st")) {
            "latest" -> null
            "available" -> try {
                val v = SemVer.parse(o.getString("ver")) ?: throw UpdateException(UpdateError.INVALID_RESPONSE)
                val sha = o.getString("sha"); val size = o.getLong("size")
                if (!sha.matches(Regex("[0-9a-f]{64}")) || size !in 1..Release.MAX_APK) throw UpdateException(UpdateError.INVALID_RESPONSE)
                Offer(v, size, sha)
            } catch (e: JSONException) { throw UpdateException(UpdateError.INVALID_RESPONSE) }
            "error" -> throw UpdateException(UpdateError.of(o.optString("err")), o.optString("msg"))
            else -> throw UpdateException(UpdateError.INVALID_RESPONSE)
        }
    }

    fun download(offer: Offer, onProgress: (Int) -> Unit = {}, onVerify: () -> Unit = {}): File {
        // 이전에 받다 만 것과 예전 버전을 먼저 비운다.
        dir.listFiles()?.forEach { it.delete() }
        if (!dir.isDirectory && !dir.mkdirs()) throw UpdateException(UpdateError.STORAGE)
        val target = File(dir, Release.apkName("watch", offer.version))
        val part = File(dir, target.name + ".part")
        try {
            FileOutputStream(part).use { out ->
                var off = 0L
                while (off < offer.size) {
                    val b = fetch(offer.version.toString(), off)
                    if (b.isEmpty() || off + b.size > offer.size) throw UpdateException(UpdateError.SIZE_MISMATCH)
                    out.write(b); off += b.size
                    onProgress((off * 100 / offer.size).toInt())
                }
            }
            onVerify()
            if (Checksum.of(part) != offer.sha) throw UpdateException(UpdateError.CHECKSUM_MISMATCH)
            if (!part.renameTo(target)) throw UpdateException(UpdateError.STORAGE)
            return target
        } catch (e: IOException) { throw UpdateException(UpdateError.STORAGE)
        } finally { part.delete() }
    }

    private fun fetch(ver: String, off: Long): ByteArray {
        var sent = false
        repeat(3) {
            if (send(JSONObject().put("t", "update_get").put("ver", ver).put("off", off))) sent = true
            val o = await(chunkMs) { it.optString("t") == "update_data" && it.optString("ver") == ver && it.optLong("off", -1) == off }
            if (o != null) {
                if (o.has("err")) throw UpdateException(UpdateError.of(o.optString("err")), "휴대폰")
                return try { Crypto.unhex(o.getString("d")) } catch (e: Exception) { throw UpdateException(UpdateError.INVALID_RESPONSE) }
            }
        }
        throw UpdateException(if (sent) UpdateError.TIMEOUT else UpdateError.NETWORK, "휴대폰과 연결 끊김")
    }

    private fun ask(o: JSONObject) { if (!send(o)) throw UpdateException(UpdateError.NETWORK, "휴대폰과 연결되어 있지 않음") }

    private fun await(ms: Long, match: (JSONObject) -> Boolean): JSONObject? {
        val end = System.nanoTime() + ms * 1_000_000
        while (true) {
            val o = inbox.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS) ?: return null
            if (match(o)) return o
        }
    }
}
