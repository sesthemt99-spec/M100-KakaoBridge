package io.talkbridge.core

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** API 19 에서도 있는 알고리즘만 쓴다 (AES-CTR + HMAC-SHA256, ECDH P-256). */
object Crypto {
    private val rng = SecureRandom()

    fun random(n: Int) = ByteArray(n).also { rng.nextBytes(it) }
    fun randomDigits(n: Int) = buildString { repeat(n) { append(rng.nextInt(10)) } }

    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach { update(it) }; doFinal() }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var d = 0
        for (i in a.indices) d = d or (a[i].toInt() xor b[i].toInt())
        return d == 0
    }

    /** PBKDF2-HMAC-SHA256, 출력 32바이트. (플랫폼 구현은 API 26+ 라 직접 계산) */
    fun pbkdf2(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        mac.update(salt)
        var u = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        for (i in 1 until iterations) {
            u = mac.doFinal(u)
            for (j in out.indices) out[j] = (out[j].toInt() xor u[j].toInt()).toByte()
        }
        return out
    }

    /** RFC 5869 HKDF-SHA256. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmac(salt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var i = 1
        while (pos < length) {
            t = hmac(prk, t, info, byteArrayOf(i++.toByte()))
            val n = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
        }
        return out
    }

    fun newEcKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").run { initialize(256); generateKeyPair() }

    fun ecdh(own: KeyPair, peerX509: ByteArray): ByteArray {
        val peer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerX509)) as ECPublicKey
        val mine = (own.public as ECPublicKey).params
        val p = peer.params
        // 다른 곡선이나 곡선 밖의 점으로 키를 약하게 만드는 공격을 막는다.
        require(p.order == mine.order && p.curve.a == mine.curve.a && p.curve.b == mine.curve.b) { "wrong curve" }
        val q = (mine.curve.field as java.security.spec.ECFieldFp).p
        val x = peer.w.affineX; val y = peer.w.affineY
        require(y.multiply(y).mod(q) == x.multiply(x).add(mine.curve.a).multiply(x).add(mine.curve.b).mod(q)) { "point not on curve" }
        return KeyAgreement.getInstance("ECDH").run { init(own.private); doPhase(peer, true); generateSecret() }
    }

    fun aesCtr(key: ByteArray, seq: Long, data: ByteArray, off: Int, len: Int, encrypt: Boolean): ByteArray {
        val iv = ByteArray(16).also { it.putLong(0, seq) }
        return Cipher.getInstance("AES/CTR/NoPadding").run {
            init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(data, off, len) ?: ByteArray(0)
        }
    }

    fun hex(b: ByteArray): String {
        val d = "0123456789abcdef"
        return buildString(b.size * 2) { for (x in b) { append(d[x.toInt() ushr 4 and 15]); append(d[x.toInt() and 15]) } }
    }

    fun unhex(s: String): ByteArray {
        require(s.length % 2 == 0) { "odd hex" }
        return ByteArray(s.length / 2) {
            val hi = Character.digit(s[it * 2], 16); val lo = Character.digit(s[it * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "bad hex" }
            (hi * 16 + lo).toByte()
        }
    }
}
