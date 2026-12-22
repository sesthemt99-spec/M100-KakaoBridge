package io.talkbridge.core

import org.junit.Assert.*
import org.junit.Test

class CryptoTest {
    @Test fun pbkdf2MatchesKnownVector() = assertEquals(
        "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
        Crypto.hex(Crypto.pbkdf2("password", "salt".toByteArray(), 4096))
    )

    /** RFC 5869 A.1 */
    @Test fun hkdfMatchesRfc5869() = assertEquals(
        "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
        Crypto.hex(Crypto.hkdf(ByteArray(22) { 0x0b }, Crypto.unhex("000102030405060708090a0b0c"),
            Crypto.unhex("f0f1f2f3f4f5f6f7f8f9"), 42))
    )

    /** RFC 6455 §1.3 */
    @Test fun websocketAcceptKeyMatchesRfc() =
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocketLink.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="))

    @Test fun base64MatchesJdk() = (0..50).forEach {
        val b = Crypto.random(it)
        assertEquals(java.util.Base64.getEncoder().encodeToString(b), Base64.encode(b))
    }

    @Test fun ecdhAgrees() {
        val a = Crypto.newEcKeyPair(); val b = Crypto.newEcKeyPair()
        assertArrayEquals(Crypto.ecdh(a, b.public.encoded), Crypto.ecdh(b, a.public.encoded))
    }
}

class DuplicateFilterTest {
    private val f = DuplicateFilter(capacity = 3)
    @Test fun repostOfSameMessageIsDropped() {
        assertTrue(f.isNew("r", "a", "안녕", 1000, true))
        assertFalse(f.isNew("r", "a", "안녕", 1000, true))
    }
    @Test fun sameTextSentTwiceIsKept() {
        assertTrue(f.isNew("r", "a", "ㅋㅋ", 1000, true))
        assertTrue(f.isNew("r", "a", "ㅋㅋ", 1300, true))
    }
    @Test fun withoutExactTimeUsesWindow() {
        assertTrue(f.isNew("r", "a", "x", 1000, false))
        assertFalse(f.isNew("r", "a", "x", 2500, false))
        assertTrue(f.isNew("r", "a", "x", 9000, false))
    }
    @Test fun differentRoomsAreIndependent() {
        assertTrue(f.isNew("r1", "a", "x", 1, true)); assertTrue(f.isNew("r2", "a", "x", 1, true))
    }
    @Test fun capacityIsBounded() {
        (0..3).forEach { f.isNew("r", "a", "$it", 1, true) }
        assertTrue("가장 오래된 항목은 잊는다", f.isNew("r", "a", "0", 1, true))
    }
    @Test fun clippingKeepsEmojiWhole() {
        val m = ChatMessage.of("r", "n", false, "s", "a".repeat(1999) + "😀", 1, true)
        assertEquals("a".repeat(1999) + "…", m.text)
    }
}
