package io.talkbridge.core.update

import io.talkbridge.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.util.concurrent.Executors

class SemVerTest {
    private fun v(s: String) = SemVer.parse(s)!!

    @Test fun comparesNumbersNotText() {
        assertTrue(v("v1.10.0") > v("1.9.9")); assertTrue(v("2.0.0") > v("1.99.99")); assertTrue(v("1.2.1") > v("1.2.0"))
        assertEquals(0, v("v1.2.0").compareTo(v("1.2.0")))
    }
    @Test fun preReleaseOrderFollowsSemVer() {
        val order = listOf("1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-beta", "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0").map(::v)
        assertEquals(order, order.shuffled().sorted())
    }
    @Test fun rejectsOtherFormats() = listOf("", "1.2", "v1.2.3.4", "1.2.x", "latest", "1.2.3-", "../1.2.3", "99999999999.0.0")
        .forEach { assertNull(it, SemVer.parse(it)) }
    @Test fun printsWithoutPrefix() { assertEquals("1.2.0", v("v1.2.0").toString()); assertEquals("1.2.0-rc.1", v("v1.2.0-rc.1").toString()) }
}

class ChecksumTest {
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"      // SHA-256("abc")

    @Test fun hashesKnownVector() = assertEquals(hash, Checksum.of("abc".byteInputStream()))
    @Test fun readsSha256sumLine() {
        assertEquals(hash, Checksum.parse("$hash  a.apk\n", "a.apk"))
        assertEquals(hash, Checksum.parse("$hash  a.apk", "a.apk"))
        assertEquals(hash, Checksum.parse("$hash *a.apk\r\n", "a.apk"))
    }
    @Test fun rejectsAnythingElse() = listOf("", hash, "$hash  b.apk\n", "${hash.dropLast(1)}  a.apk\n", "${hash.uppercase()}  a.apk\n",
        "$hash  a.apk\n$hash  a.apk\n", "<html>", "$hash  x/a.apk\n").forEach { assertNull(it, Checksum.parse(it, "a.apk")) }
}

/** 응답을 미리 정해 두는 가짜 GitHub. */
private class FakeGitHub(version: String = "1.3.0") : HttpGet {
    val apk = ByteArray(100_000) { (it * 31 % 251).toByte() }
    private val base = "https://github.com/${Release.REPO}/releases/download/v$version/"
    val phone = "m100-kakaobridge-phone-v$version.apk"; val watch = "m100-kakaobridge-watch-v$version.apk"
    var body = release(version)
    var sum: (String) -> String = { "${Checksum.of(apk.inputStream())}  $it\n" }
    val asked = ArrayList<Pair<String, Map<String, String>>>()
    /** 다음 요청들에 먼저 쓸 응답. null 이면 평소대로. */
    val script = ArrayDeque<((String, Map<String, String>) -> HttpResponse)?>()

    fun release(v: String, edit: JSONObject.() -> Unit = {}): String {
        val list = JSONArray()
        for (n in listOf(phone, watch)) {
            list.put(JSONObject().put("name", n).put("size", apk.size).put("browser_download_url", base + n))
            list.put(JSONObject().put("name", "$n.sha256").put("size", 100).put("browser_download_url", "$base$n.sha256"))
        }
        return JSONObject().put("tag_name", "v$v").put("prerelease", false).put("draft", false).put("assets", list).apply(edit).toString()
    }

    override fun get(url: String, headers: Map<String, String>): HttpResponse {
        asked += url to headers
        script.removeFirstOrNull()?.let { return it(url, headers) }
        return when {
            url == Release.LATEST_URL -> if (headers["If-None-Match"] == "\"e1\"") reply(304) else reply(200, body, "etag" to "\"e1\"")
            url.endsWith(".sha256") -> reply(200, sum(url.substringAfterLast('/').removeSuffix(".sha256")))
            else -> {
                val from = headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                if (from == null) HttpResponse(200, emptyMap(), apk.inputStream())
                else HttpResponse(206, mapOf("content-range" to "bytes $from-${apk.size - 1}/${apk.size}"), apk.inputStream(from, apk.size - from))
            }
        }
    }
    companion object {
        fun reply(code: Int, text: String = "", vararg h: Pair<String, String>) = HttpResponse(code, h.toMap(), text.byteInputStream())
    }
}

class UpdateClientTest {
    @get:Rule val tmp = TemporaryFolder()
    private val gh = FakeGitHub()
    private val prefs = HashMap<String, String?>()
    private var time = 1_800_000_000_000L
    private val dir by lazy { File(tmp.root, "updates") }
    private val client by lazy {
        UpdateClient(gh, object : UpdateStore {
            override fun get(key: String) = prefs[key]
            override fun put(key: String, value: String?) { prefs[key] = value }
        }, dir, { time }, {})
    }
    private fun errorOf(f: () -> Unit): UpdateError = try { f(); throw AssertionError("실패하지 않았다") } catch (e: UpdateException) { e.error }
    private fun files() = dir.list().orEmpty().toList()
    private fun reply(code: Int, text: String = "", vararg h: Pair<String, String>) { gh.script.add { _, _ -> FakeGitHub.reply(code, text, *h) } }
    private fun cutAfter(n: Int, e: IOException = IOException("reset")) { gh.script.add { _, _ ->
        HttpResponse(200, emptyMap(), object : InputStream() {
            var i = 0
            override fun read() = if (i < n) gh.apk[i++].toInt() and 255 else throw e
        })
    } }

    @Test fun readsLatestRelease() {
        val r = client.latest()
        assertEquals("1.3.0", r.version.toString())
        assertEquals(gh.phone, r.apk("phone").first.name); assertEquals(gh.watch + ".sha256", r.apk("watch").second.name)
    }

    @Test fun badResponsesAreReportedAndNotCached() {
        val bad = listOf("", "<html>502</html>", "{", "[]", "{}", """{"tag_name":"v1.3.0"}""", """{"tag_name":"v1.3.0","assets":{}}""",
            gh.release("1.3"), gh.release("1.3.0-rc.1"), gh.release("1.3.0") { put("prerelease", true) }, gh.release("1.3.0") { put("draft", true) },
            """{"tag_name":"v1.3.0","assets":[{"name":"x"}]}""")
        for (b in bad) { gh.body = b; assertEquals(b.take(60), UpdateError.INVALID_RESPONSE, errorOf { client.latest() }) }
        assertTrue("실패한 응답은 저장하지 않는다", prefs.isEmpty())
    }

    @Test fun missingAssetsAreReported() {
        gh.body = gh.release("1.3.0") { put("assets", JSONArray()) }
        assertEquals(UpdateError.NO_APK_ASSET, errorOf { client.latest().apk("phone") })
        val foreign = gh.release("1.3.0").replace("https://github.com/${Release.REPO}".replace("/", "\\/"), "https:\\/\\/evil.example").replace("https://github.com/${Release.REPO}", "https://evil.example")
        assertEquals("다른 주소의 자산은 무시한다", UpdateError.NO_APK_ASSET, errorOf { Release.parse(foreign).apk("phone") })
        val noSum = JSONObject(gh.release("1.3.0")).apply { getJSONArray("assets").remove(1) }.toString()
        assertEquals("체크섬이 없으면 받지 않는다", UpdateError.NO_APK_ASSET, errorOf { Release.parse(noSum).apk("phone") })
    }

    @Test fun usesEtagAndCachedBody() {
        client.latest(); client.latest()
        assertEquals("\"e1\"", gh.asked[1].second["If-None-Match"])
        assertEquals("1.3.0", client.latest().version.toString())
        prefs[UpdateClient.PREFIX + "latest_body"] = "broken"
        client.latest()
        assertNull("캐시가 깨졌으면 새로 받는다", gh.asked.last().second["If-None-Match"])
    }

    @Test fun retriesTransientFailures() {
        gh.script.add { _, _ -> throw IOException("x") }; reply(502)
        assertEquals("1.3.0", client.latest().version.toString()); assertEquals(3, gh.asked.size)
        repeat(3) { gh.script.add { _, _ -> throw IOException("x") } }
        assertEquals(UpdateError.NETWORK, errorOf { client.latest() })
        repeat(3) { gh.script.add { _, _ -> throw SocketTimeoutException() } }
        assertEquals(UpdateError.TIMEOUT, errorOf { client.latest() })
        reply(404); assertEquals(UpdateError.HTTP_ERROR, errorOf { client.latest() })
    }

    @Test fun rateLimitStartsCooldownWithoutNetwork() {
        fun limit(minutes: Long, code: Int, vararg h: Pair<String, String>, body: String = "") {
            prefs.clear(); reply(code, body, *h)
            assertEquals(UpdateError.RATE_LIMITED, errorOf { client.latest() })
            val n = gh.asked.size
            time += (minutes * 60_000 - 1000); assertEquals(UpdateError.RATE_LIMITED, errorOf { client.latest() })
            assertEquals("쿨다운 중에는 요청하지 않는다", n, gh.asked.size)
            time += 2000; client.latest()
        }
        limit(2, 429, "retry-after" to "120")
        limit(30, 403, "x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "${time / 1000 + 1800}")
        limit(15, 403, body = "API rate limit exceeded")
        limit(360, 429, "retry-after" to "999999")
        reply(403); assertEquals("한도와 무관한 403", UpdateError.HTTP_ERROR, errorOf { client.latest() })
    }

    @Test fun autoCheckRunsOncePerDay() {
        assertTrue(client.autoCheckDue()); client.latest(); assertFalse(client.autoCheckDue())
        time += UpdateClient.AUTO_INTERVAL_MS; assertTrue(client.autoCheckDue())
        time -= 10 * UpdateClient.AUTO_INTERVAL_MS; assertTrue("시계가 뒤로 가도 멈추지 않는다", client.autoCheckDue())
    }

    @Test fun downloadsVerifiesAndReuses() {
        val r = client.latest(); val seen = ArrayList<Int>()
        val f = client.download(r, "phone", { seen += it })
        assertArrayEquals(gh.apk, f.readBytes()); assertEquals(100, seen.last()); assertEquals(seen.sorted(), seen)
        assertEquals(listOf(gh.phone), files())
        val n = gh.asked.size; client.download(r, "phone")
        assertEquals("체크섬만 다시 받는다", n + 1, gh.asked.size)
    }

    @Test fun wrongHashDeletesEverything() {
        val r = client.latest()
        gh.sum = { "${"0".repeat(64)}  $it\n" }
        assertEquals(UpdateError.CHECKSUM_MISMATCH, errorOf { client.download(r, "phone") }); assertTrue(files().isEmpty())
        gh.sum = { "not a checksum" }
        assertEquals(UpdateError.CHECKSUM_MISMATCH, errorOf { client.download(r, "phone") }); assertTrue(files().isEmpty())
    }

    @Test fun resumesAfterDisconnect() {
        val r = client.latest()
        gh.script.add(null); cutAfter(40_000)
        assertArrayEquals(gh.apk, client.download(r, "phone").readBytes())
        assertTrue(gh.asked.last().second.getValue("Range").startsWith("bytes="))
    }

    @Test fun keepsPartialFileWhenOfflineThenContinuesLater() {
        val r = client.latest()
        gh.script.add(null); cutAfter(40_000); repeat(2) { gh.script.add { _, _ -> throw IOException("off") } }
        assertEquals(UpdateError.NETWORK, errorOf { client.download(r, "phone") })
        assertEquals(listOf(gh.phone + ".part"), files())
        assertArrayEquals(gh.apk, client.download(r, "phone").readBytes())
    }

    @Test fun rangeRejectedStartsOverOnce() {
        val r = client.latest()
        dir.mkdirs(); File(dir, gh.phone + ".part").writeBytes(ByteArray(10))
        gh.script.add(null); reply(416)
        assertArrayEquals(gh.apk, client.download(r, "phone").readBytes())
        File(dir, gh.phone).delete(); File(dir, gh.phone + ".part").writeBytes(ByteArray(10))
        gh.script.add(null); reply(200, String(ByteArray(200_000)))
        assertEquals(UpdateError.SIZE_MISMATCH, errorOf { client.download(r, "phone") }); assertTrue(files().isEmpty())
    }

    @Test fun shortBodyAndCancelLeaveNothing() {
        val r = client.latest()
        gh.script.add(null); reply(200, "short")
        assertEquals(UpdateError.SIZE_MISMATCH, errorOf { client.download(r, "phone") }); assertTrue(files().isEmpty())
        assertEquals(UpdateError.CANCELLED, errorOf { client.download(r, "phone", { client.cancel() }) }); assertTrue(files().isEmpty())
    }

    @Test fun sweepRemovesOnlyStaleFiles() {
        dir.mkdirs()
        fun put(n: String, hours: Int) = File(dir, n).apply { writeText("x"); setLastModified(time - hours * 3_600_000L) }
        put("a.apk.part", 25); put("b.apk.part", 1); put("old.apk", 7); put("m100-kakaobridge-phone-v1.2.0.apk", 0)
        put("m100-kakaobridge-phone-v1.3.0.apk", 0); put("lost.apk.sha256", 0); client.hold(put("held.apk", 99))
        client.sweep("phone", SemVer.parse("1.2.0"))
        assertEquals(setOf("b.apk.part", "m100-kakaobridge-phone-v1.3.0.apk", "held.apk"), files().toSet())
    }

    @Test fun errorCodesMatchTheContract() = assertEquals(
        setOf("network", "timeout", "rateLimited", "httpError", "invalidResponse", "noApkAsset", "checksumMismatch", "sizeMismatch",
            "storage", "cancelled", "installPermissionDenied", "installFailed", "unsupportedPlatform"),
        UpdateError.values().map { it.code }.toSet()
    )
}

/** 실제 암호화 연결 위에서 휴대폰 → 워치 APK 전달을 확인한다. */
class WatchUpdateTest {
    @get:Rule val tmp = TemporaryFolder()
    private val gh = FakeGitHub()
    private val phoneDir by lazy { File(tmp.root, "phone") }
    private val watchDir by lazy { File(tmp.root, "watch") }
    private val keys = HashMap<String, ByteArray>()
    private val pairing = PairingManager()
    private val tcp = TcpServerTransport(0)
    private val worker = Executors.newSingleThreadExecutor()
    private var relayOn = true
    @Volatile private var tamper: (JSONObject) -> JSONObject? = { it }
    @Volatile private var peers = emptyList<BridgeServer.Peer>()
    private lateinit var server: BridgeServer
    private lateinit var watch: BridgeClient
    private lateinit var receiver: WatchUpdateReceiver

    @Before fun up() {
        val client = UpdateClient(gh, object : UpdateStore {
            val m = HashMap<String, String?>()
            override fun get(key: String) = m[key]
            override fun put(key: String, value: String?) { m[key] = value }
        }, phoneDir, sleep = {})
        val relay = WatchUpdateRelay(client, phoneDir)
        server = BridgeServer("phone-0001", "폰", object : DeviceStore {
            override fun key(deviceId: String) = keys[deviceId]
            override fun save(deviceId: String, name: String, key: ByteArray) { keys[deviceId] = key }
        }, pairing, listOf(tcp), object : BridgeServer.Listener {
            override fun onReply(room: String, text: String) = ReplyResult.OK
            override fun onSessionsChanged(connected: List<BridgeServer.Peer>) { peers = connected }
            override fun onTransportError(transport: String, message: String) {}
            override fun onUpdateRequest(request: JSONObject, respond: (JSONObject) -> Unit) {
                if (relayOn) worker.execute { relay.handle(request) { r -> tamper(r)?.let(respond) } }
            }
        })
        server.start()
        watch = BridgeClient("watch-0001", "M100", object : BridgeClient.State { override var key: ByteArray? = null; override var cursor = "" },
            { listOf(TcpClientTransport { listOf("127.0.0.1" to tcp.boundPort) }) }, object : BridgeClient.Listener {
                override fun onStatus(status: BridgeClient.Status, detail: String) {}
                override fun onMessage(msg: ChatMessage) {}
                override fun onReplyResult(rid: String, result: ReplyResult) {}
                override fun onUpdateMessage(msg: JSONObject) = receiver.onMessage(msg)
            }, "1.2.0")
        receiver = WatchUpdateReceiver(watchDir, 1000, 5000, 500, watch::send)
        watch.pair(pairing.newCode()); watch.start()
        val end = System.nanoTime() + 10_000_000_000
        while (peers.singleOrNull()?.version == null) { assertTrue("연결", System.nanoTime() < end); Thread.sleep(10) }
    }
    @After fun down() { watch.stop(); server.stop(); worker.shutdownNow() }
    private fun errorOf(f: () -> Unit): UpdateError = try { f(); throw AssertionError("실패하지 않았다") } catch (e: UpdateException) { e.error }

    @Test fun phoneLearnsWatchVersion() = assertEquals(listOf(BridgeServer.Peer("M100", "1.2.0")), peers)

    @Test fun apkArrivesIntactThroughThePhone() {
        val offer = receiver.check("1.2.0")!!
        assertEquals("1.3.0", offer.version.toString())
        val f = receiver.download(offer)
        assertEquals(gh.watch, f.name); assertArrayEquals(gh.apk, f.readBytes()); assertEquals(1, watchDir.list()!!.size)
    }

    @Test fun nothingNewer() { assertNull(receiver.check("1.3.0")); assertNull(receiver.check("1.10.0")); assertFalse(phoneDir.exists()) }

    @Test fun lostChunkIsAskedAgain() {
        val offer = receiver.check("1.2.0")!!
        var drop = true
        tamper = { if (it.optLong("off") == 16384L && drop) { drop = false; null } else it }
        assertArrayEquals(gh.apk, receiver.download(offer).readBytes()); assertFalse(drop)
    }

    @Test fun corruptedChunkIsRejected() {
        val offer = receiver.check("1.2.0")!!
        tamper = { if (it.optLong("off", -1) == 0L) it.put("d", "00".repeat(16384)) else it }
        assertEquals(UpdateError.CHECKSUM_MISMATCH, errorOf { receiver.download(offer) }); assertEquals(0, watchDir.list()!!.size)
    }

    @Test fun phoneErrorsReachTheWatch() {
        gh.body = "<html>"; assertEquals(UpdateError.INVALID_RESPONSE, errorOf { receiver.check("1.2.0") })
        gh.body = gh.release("1.3.0"); gh.sum = { "bad" }; assertEquals(UpdateError.CHECKSUM_MISMATCH, errorOf { receiver.check("1.2.0") })
    }

    @Test fun oldPhoneAppAndLostConnectionAreExplained() {
        relayOn = false
        assertEquals(UpdateError.TIMEOUT, errorOf { receiver.check("1.2.0") })
        watch.stop(); Thread.sleep(200)
        assertEquals(UpdateError.NETWORK, errorOf { receiver.check("1.2.0") })
    }

    @Test fun relayNeverLeavesItsFolder() {
        val relay = WatchUpdateRelay(UpdateClient(gh, object : UpdateStore { override fun get(key: String): String? = null; override fun put(key: String, value: String?) {} }, phoneDir), phoneDir)
        for (v in listOf("../../secret", "1.3.0/../../x", "")) relay.handle(JSONObject().put("t", "update_get").put("ver", v).put("off", 0)) { assertTrue(it.has("err")) }
        relay.handle(JSONObject().put("t", "update_get").put("ver", "9.9.9").put("off", 0)) { assertEquals("storage", it.getString("err")) }
    }
}
