package io.talkbridge.core

import org.json.JSONException
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException

enum class Reject { VERSION, PAIRING_CLOSED, BAD_CODE, UNKNOWN_DEVICE, BAD_KEY, PROTOCOL }

class HandshakeException(val reason: Reject) : IOException("handshake: $reason")

/** 인증이 끝난 암호화 채널. 프레임 = [seq 8][AES-CTR 암호문][HMAC 32], seq 는 정확히 1씩 증가해야 한다. */
class SecureChannel internal constructor(
    private val link: FrameLink,
    private val txEnc: ByteArray, private val txMac: ByteArray,
    private val rxEnc: ByteArray, private val rxMac: ByteArray,
    val peerId: String, val peerName: String
) : Closeable {
    val remote get() = link.remote
    private var txSeq = 0L
    private var rxSeq = 0L
    private val txLock = Any()

    fun send(msg: JSONObject) = synchronized(txLock) {
        val plain = msg.toString().toByteArray(Charsets.UTF_8)
        val ct = Crypto.aesCtr(txEnc, txSeq, plain, 0, plain.size, true)
        val frame = ByteArray(8 + ct.size + 32)
        frame.putLong(0, txSeq)
        System.arraycopy(ct, 0, frame, 8, ct.size)
        val tag = Crypto.hmac(txMac, frame.copyOf(8 + ct.size))
        System.arraycopy(tag, 0, frame, 8 + ct.size, 32)
        txSeq++
        link.send(frame)
    }

    fun receive(): JSONObject {
        val f = link.receive()
        if (f.size < 40) throw IOException("short frame")
        val bodyEnd = f.size - 32
        val tag = Crypto.hmac(rxMac, f.copyOf(bodyEnd))
        if (!Crypto.constantTimeEquals(tag, f.copyOfRange(bodyEnd, f.size))) throw IOException("bad mac")
        val expect = ByteArray(8).also { it.putLong(0, rxSeq) }
        if (!f.copyOf(8).contentEquals(expect)) throw IOException("replayed or missing frame")
        val plain = Crypto.aesCtr(rxEnc, rxSeq++, f, 8, bodyEnd - 8, false)
        try { return JSONObject(String(plain, Charsets.UTF_8)) } catch (e: JSONException) { throw IOException("bad json") }
    }

    override fun close() = link.close()

    companion object
}

/**
 * 핸드셰이크 (평문 JSON 4개):
 *   워치→폰  hello   { v, mode: pair|resume, id, name, n(난수), pk(ECDH 공개키) }
 *   폰→워치  hello   { n, pk, salt?, name, id }
 *   워치→폰  proof   HMAC(kC, transcript)
 *   폰→워치  proof   HMAC(kS, transcript)      ← 서로가 서로를 인증
 * 세션 키 = HKDF(PSK ‖ ECDH, 양쪽 난수, SHA-256(두 hello)).
 * PSK 는 첫 페어링 때는 PBKDF2(토큰), 이후에는 페어링 때 받은 256비트 기기 키.
 */
object Handshake {
    const val VERSION = 1

    private class Keys(val c: ByteArray, val s: ByteArray, val rest: List<ByteArray>)

    private fun derive(psk: ByteArray, ecdh: ByteArray, cn: ByteArray, sn: ByteArray, transcript: ByteArray): Keys {
        val k = Crypto.hkdf(psk + ecdh, cn + sn, transcript, 32 * 6)
        fun part(i: Int) = k.copyOfRange(i * 32, i * 32 + 32)
        return Keys(part(0), part(1), (2..5).map(::part))
    }

    private fun parse(b: ByteArray): JSONObject {
        if (b.size > 2048) throw HandshakeException(Reject.PROTOCOL)
        val o = JSONObject(String(b, Charsets.UTF_8))
        if (o.has("err")) throw HandshakeException(
            Reject.values().firstOrNull { it.name == o.getString("err") } ?: Reject.PROTOCOL
        )
        return o
    }

    private inline fun <T> guarded(block: () -> T): T = try { block() } catch (e: IOException) { throw e }
        catch (e: Exception) { throw HandshakeException(Reject.PROTOCOL) } // 잘못된 JSON/hex/키 등

    fun client(link: FrameLink, id: String, name: String, code: String?, key: ByteArray?): SecureChannel = guarded {
        val kp = Crypto.newEcKeyPair()
        val cn = Crypto.random(16)
        val helloC = JSONObject().put("v", VERSION).put("mode", if (code != null) "pair" else "resume")
            .put("id", id).put("name", name.take(40))
            .put("n", Crypto.hex(cn)).put("pk", Crypto.hex(kp.public.encoded))
            .toString().toByteArray(Charsets.UTF_8)
        link.send(helloC)
        val helloS = link.receive()
        val s = parse(helloS)
        val psk = if (code != null) Crypto.pbkdf2(code, Crypto.unhex(s.getString("salt")), PairingManager.ITERATIONS)
            else key ?: throw HandshakeException(Reject.UNKNOWN_DEVICE)
        val transcript = Crypto.sha256(Crypto.sha256(helloC), Crypto.sha256(helloS))
        val k = derive(psk, Crypto.ecdh(kp, Crypto.unhex(s.getString("pk"))), cn, Crypto.unhex(s.getString("n")), transcript)
        link.send(JSONObject().put("mac", Crypto.hex(Crypto.hmac(k.c, transcript))).toString().toByteArray(Charsets.UTF_8))
        val proof = Crypto.unhex(parse(link.receive()).getString("mac"))
        if (!Crypto.constantTimeEquals(proof, Crypto.hmac(k.s, transcript))) throw HandshakeException(Reject.BAD_KEY)
        SecureChannel(link, k.rest[0], k.rest[1], k.rest[2], k.rest[3], s.getString("id"), s.optString("name"))
    }

    class ServerResult(val channel: SecureChannel, val newKey: ByteArray?)

    /** [onPairing] 은 유효한 토큰이 있는 페어링 요청일 때, 워치의 긴 계산을 기다리기 직전에 불린다. */
    fun server(
        link: FrameLink, serverId: String, serverName: String, store: DeviceStore, pairing: PairingManager,
        onPairing: () -> Unit = {}
    ): ServerResult {
        fun reject(r: Reject): Nothing {
            try { link.send(JSONObject().put("err", r.name).toString().toByteArray(Charsets.UTF_8)) } catch (_: IOException) {}
            throw HandshakeException(r)
        }
        return guarded {
            val helloC = link.receive()
            val c = parse(helloC)
            if (c.getInt("v") != VERSION) reject(Reject.VERSION)
            val id = c.getString("id")
            if (id.length !in 8..64) reject(Reject.PROTOCOL)
            val pair = c.getString("mode") == "pair"
            val offer = if (pair) pairing.current() ?: reject(Reject.PAIRING_CLOSED) else null
            if (offer != null) onPairing()
            val psk = offer?.second ?: store.key(id) ?: reject(Reject.UNKNOWN_DEVICE)
            val kp = Crypto.newEcKeyPair()
            val sn = Crypto.random(16)
            val hello = JSONObject().put("n", Crypto.hex(sn)).put("pk", Crypto.hex(kp.public.encoded))
                .put("id", serverId).put("name", serverName.take(40))
            if (offer != null) hello.put("salt", Crypto.hex(offer.first))
            val helloS = hello.toString().toByteArray(Charsets.UTF_8)
            link.send(helloS)
            val transcript = Crypto.sha256(Crypto.sha256(helloC), Crypto.sha256(helloS))
            val k = derive(psk, Crypto.ecdh(kp, Crypto.unhex(c.getString("pk"))), Crypto.unhex(c.getString("n")), sn, transcript)
            val proof = Crypto.unhex(parse(link.receive()).getString("mac"))
            val check = { Crypto.constantTimeEquals(proof, Crypto.hmac(k.c, transcript)) }
            if (offer != null) { if (!pairing.redeem(offer.first, check)) reject(Reject.BAD_CODE) }
            else if (!check()) reject(Reject.BAD_KEY)
            val newKey = if (pair) Crypto.random(32).also { store.save(id, c.optString("name", "watch").take(40), it) } else null
            link.send(JSONObject().put("mac", Crypto.hex(Crypto.hmac(k.s, transcript))).toString().toByteArray(Charsets.UTF_8))
            ServerResult(
                SecureChannel(link, k.rest[2], k.rest[3], k.rest[0], k.rest[1], id, c.optString("name")), newKey
            )
        }
    }
}
