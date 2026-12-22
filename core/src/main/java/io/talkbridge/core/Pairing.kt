package io.talkbridge.core

/** 페어링된 기기와 그 키의 저장소 (휴대폰). */
interface DeviceStore {
    fun key(deviceId: String): ByteArray?
    fun save(deviceId: String, name: String, key: ByteArray)
}

/** 12자리 일회용 페어링 토큰. 5분 또는 5회 실패하면 폐기, 성공하면 즉시 폐기. */
class PairingManager(private val now: () -> Long = System::currentTimeMillis) {
    private class Offer(val salt: ByteArray, val psk: ByteArray, val expires: Long, var attempts: Int)

    private var offer: Offer? = null

    /** PBKDF2 를 계산하므로 백그라운드 스레드에서 부른다. */
    fun newCode(): String {
        val code = Crypto.randomDigits(CODE_LENGTH)
        val salt = Crypto.random(16)
        val psk = Crypto.pbkdf2(code, salt, ITERATIONS)
        synchronized(this) { offer = Offer(salt, psk, now() + TTL_MS, MAX_ATTEMPTS) }
        return code
    }

    @Synchronized fun cancel() { offer = null }

    @Synchronized private fun active(): Offer? {
        val o = offer ?: return null
        if (now() > o.expires || o.attempts <= 0) offer = null
        return offer
    }

    /** (salt, psk) 또는 페어링 중이 아니면 null. */
    @Synchronized internal fun current(): Pair<ByteArray, ByteArray>? = active()?.let { it.salt to it.psk }

    /**
     * 토큰 확인은 잠금 안에서 한 번에 하나씩 한다. 연결을 여러 개 미리 열어 두고
     * 시도 횟수 제한을 우회하는 것을 막기 위해서다.
     */
    @Synchronized internal fun redeem(salt: ByteArray, proofOk: () -> Boolean): Boolean {
        val o = active() ?: return false
        if (!o.salt.contentEquals(salt)) return false
        if (proofOk()) { offer = null; return true }
        o.attempts--
        return false
    }

    companion object {
        const val CODE_LENGTH = 12
        const val TTL_MS = 5 * 60_000L
        const val MAX_ATTEMPTS = 5
        const val ITERATIONS = 100_000
        /** 양쪽이 함께 쓰는 페어링 제한 시간. 저사양 워치의 PBKDF2 계산 시간을 감안한다. */
        const val HANDSHAKE_SEC = 40L
    }
}
