package io.talkbridge.core.update

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** 헤더 이름은 소문자. */
class HttpResponse(val code: Int, val headers: Map<String, String>, val body: InputStream) : Closeable {
    override fun close() = try { body.close() } catch (_: IOException) {}
}

fun interface HttpGet { @Throws(IOException::class) fun get(url: String, headers: Map<String, String>): HttpResponse }

/** 저장소 접두어는 규약 4.4 의 `<app_snake>_updater:`. */
interface UpdateStore { fun get(key: String): String?; fun put(key: String, value: String?) }

/** HTTPS 만 쓴다. HttpURLConnection 은 https → http 리다이렉트를 따라가지 않는다. */
class UrlHttpGet(private val userAgent: String) : HttpGet {
    override fun get(url: String, headers: Map<String, String>): HttpResponse {
        require(url.startsWith("https://"))
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Accept-Encoding", "identity")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            val h = HashMap<String, String>()
            for ((k, v) in c.headerFields) if (k != null && v.isNotEmpty()) h[k.lowercase()] = v[0]
            val body = (if (code >= 400) c.errorStream else c.inputStream) ?: ByteArray(0).inputStream()
            return HttpResponse(code, h, object : java.io.FilterInputStream(body) {
                override fun close() { super.close(); c.disconnect() }
            })
        } catch (e: Exception) { c.disconnect(); throw e }
    }
}

/**
 * GitHub Releases 조회와 다운로드. 화면이나 Android 에 의존하지 않는다.
 * 모든 메서드는 블로킹이고 실패는 [UpdateException] 이다. 한 스레드에서 차례로 부른다([cancel] 만 예외).
 */
class UpdateClient(
    private val http: HttpGet,
    private val store: UpdateStore,
    private val dir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep
) {
    @Volatile private var cancelled = false
    /** 설치 화면에 넘긴 파일. [sweep] 이 지우지 않는다. */
    private val held = HashSet<String>()

    fun cancel() { cancelled = true }

    fun autoCheckDue(): Boolean {
        val last = store.get(LAST_CHECK)?.toLongOrNull() ?: return true
        return now() - last !in 0 until AUTO_INTERVAL_MS
    }

    /** 최신 정식 릴리스. 304 면 저장해 둔 본문을 쓴다. 쿨다운 중에는 네트워크를 쓰지 않는다. */
    fun latest(): Release {
        val until = store.get(COOLDOWN)?.toLongOrNull() ?: 0
        if (until - now() in 1..MAX_COOLDOWN_MS) throw limited(until)       // 더 길면 시계가 바뀐 것이므로 무시
        val cached = store.get(BODY)?.let { b -> try { Release.parse(b) } catch (_: UpdateException) { null } }
        val headers = HashMap<String, String>()
        headers["Accept"] = "application/vnd.github+json"
        if (cached != null) store.get(ETAG)?.let { headers["If-None-Match"] = it }
        request(Release.LATEST_URL, headers).use { r ->
            val release = when (r.code) {
                200 -> {
                    val body = readText(r.body, 1024 * 1024)
                    Release.parse(body).also { store.put(BODY, body); store.put(ETAG, r.headers["etag"]) }
                }
                304 -> cached ?: throw UpdateException(UpdateError.INVALID_RESPONSE, "304")
                else -> throw UpdateException(UpdateError.HTTP_ERROR, "HTTP ${r.code}")
            }
            store.put(LAST_CHECK, now().toString())
            return release
        }
    }

    /** 받아서 크기와 SHA-256 을 확인한 APK. 이미 확인된 파일이 있으면 다시 받지 않는다. */
    fun download(release: Release, kind: String, onProgress: (Int) -> Unit = {}, onVerify: () -> Unit = {}): File {
        cancelled = false
        val (apk, sum) = release.apk(kind)
        val expected = request(sum.url, emptyMap()).use { r ->
            if (r.code != 200) throw UpdateException(UpdateError.HTTP_ERROR, "HTTP ${r.code}")
            Checksum.parse(readText(r.body, 1024), apk.name)
        }
        val target = File(dir, apk.name)
        val part = File(dir, apk.name + ".part")
        fun discard(e: UpdateError, detail: String = ""): Nothing { part.delete(); target.delete(); throw UpdateException(e, detail) }

        if (expected == null) discard(UpdateError.CHECKSUM_MISMATCH, "체크섬 파일 형식")
        if (!dir.isDirectory && !dir.mkdirs()) throw UpdateException(UpdateError.STORAGE)
        if (target.isFile) {
            onVerify()
            if (storage { Checksum.of(target) } == expected) return target
            target.delete()
        }

        var restarted = false
        var failures = 0
        while (part.length() != apk.size) {
            if (part.length() > apk.size) discard(UpdateError.SIZE_MISMATCH)
            val from = part.length()
            try {
                val headers = if (from > 0) mapOf("Range" to "bytes=$from-") else emptyMap()
                val again = http.get(apk.url, headers).use { r ->
                    when {
                        r.code == 416 && !restarted -> { restarted = true; part.delete(); true }
                        r.code == 206 && r.headers["content-range"]?.startsWith("bytes $from-") == true -> { receive(r.body, part, true, apk.size, onProgress); false }
                        r.code == 200 -> { receive(r.body, part, false, apk.size, onProgress); false }
                        r.code >= 500 -> throw IOException("HTTP ${r.code}")
                        else -> { part.delete(); throw UpdateException(UpdateError.HTTP_ERROR, "HTTP ${r.code}") }
                    }
                }
                if (!again && part.length() != apk.size) discard(UpdateError.SIZE_MISMATCH)
            } catch (e: UpdateException) {
                if (e.error == UpdateError.CANCELLED || e.error == UpdateError.SIZE_MISMATCH) discard(e.error)
                throw e
            } catch (e: IOException) {                  // .part 를 남겨 두고 이어받는다
                if (++failures >= TRIES) throw network(e)
                sleep(failures * 1500L)
            }
        }
        onVerify()
        if (storage { Checksum.of(part) } != expected) discard(UpdateError.CHECKSUM_MISMATCH)
        if (!part.renameTo(target)) discard(UpdateError.STORAGE)
        return target
    }

    private fun receive(input: InputStream, part: File, append: Boolean, size: Long, onProgress: (Int) -> Unit) {
        val out = storage { FileOutputStream(part, append) }
        out.use {
            var total = if (append) part.length() else 0L
            var shown = -1
            val buf = ByteArray(16 * 1024)
            while (true) {
                if (cancelled) throw UpdateException(UpdateError.CANCELLED)
                val n = input.read(buf)
                if (n < 0) return
                total += n
                if (total > size) throw UpdateException(UpdateError.SIZE_MISMATCH)
                storage { out.write(buf, 0, n) }
                val p = (total * 100 / size).toInt()
                if (p != shown) { shown = p; onProgress(p) }
            }
        }
    }

    fun hold(file: File) { synchronized(held) { held += file.name } }

    /** 시작할 때 정리: 24시간 지난 .part, 이미 설치했거나 6시간 지난 APK, 짝 잃은 .sha256. */
    fun sweep(kind: String, installed: SemVer?) {
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (synchronized(held) { f.name in held }) continue
            val age = now() - f.lastModified()
            val old = when {
                f.name.endsWith(".part") -> age > 24 * HOUR
                f.name.endsWith(".apk") -> age > 6 * HOUR || installed != null &&
                    SemVer.parse(f.name.removePrefix("m100-kakaobridge-$kind-").removeSuffix(".apk"))?.let { it <= installed } == true
                f.name.endsWith(".sha256") -> !File(dir, f.name.removeSuffix(".sha256")).exists()
                else -> false
            }
            if (old) f.delete()
        }
    }

    /** 일시 오류(연결 실패, 5xx)는 다시 시도하고, 요청 한도는 쿨다운으로 바꾼다. */
    private fun request(url: String, headers: Map<String, String>): HttpResponse {
        var failures = 0
        while (true) {
            try {
                val r = http.get(url, headers)
                if (r.code == 403 || r.code == 429) {
                    val body = r.use { try { readText(it.body, 64 * 1024) } catch (_: IOException) { "" } }
                    if (r.code == 429 || r.headers["x-ratelimit-remaining"] == "0" || "retry-after" in r.headers || body.contains("rate limit", true)) {
                        val until = cooldownEnd(r.headers)
                        store.put(COOLDOWN, until.toString())
                        store.put(COOLDOWN_REASON, "HTTP ${r.code}")
                        throw limited(until)
                    }
                    throw UpdateException(UpdateError.HTTP_ERROR, "HTTP ${r.code}")
                }
                if (r.code < 500) return r
                r.close()
                if (++failures >= TRIES) throw UpdateException(UpdateError.HTTP_ERROR, "HTTP ${r.code}")
            } catch (e: IOException) {
                if (++failures >= TRIES) throw network(e)
            }
            sleep(failures * 1500L)
        }
    }

    private fun cooldownEnd(h: Map<String, String>): Long {
        val t = now()
        val retry = h["retry-after"]?.trim()
        val end = retry?.toLongOrNull()?.takeIf { it in 0..MAX_COOLDOWN_MS }?.let { t + it * 1000 }
            ?: retry?.let(::httpDate)
            ?: h["x-ratelimit-reset"]?.toLongOrNull()?.takeIf { it < Long.MAX_VALUE / 1000 }?.let { it * 1000 }
            ?: (t + 15 * 60_000L)
        return end.coerceIn(t, t + MAX_COOLDOWN_MS)
    }

    private fun httpDate(s: String): Long? = try {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }.parse(s)?.time
    } catch (_: ParseException) { null }

    private fun limited(until: Long) = UpdateException(UpdateError.RATE_LIMITED, "약 ${(until - now() + 59_999) / 60_000}분 뒤 다시 시도")
    private fun network(e: IOException) =
        UpdateException(if (e is SocketTimeoutException) UpdateError.TIMEOUT else UpdateError.NETWORK)

    private inline fun <T> storage(f: () -> T): T = try { f() } catch (e: IOException) { throw UpdateException(UpdateError.STORAGE) }

    private fun readText(input: InputStream, limit: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toString("UTF-8")
            out.write(buf, 0, n)
            if (out.size() > limit) throw UpdateException(UpdateError.INVALID_RESPONSE, "응답이 너무 큼")
        }
    }

    companion object {
        const val PREFIX = "m100_kakaobridge_updater:"
        const val AUTO_INTERVAL_MS = 24 * 3_600_000L
        private const val ETAG = PREFIX + "etag"
        private const val BODY = PREFIX + "latest_body"
        private const val LAST_CHECK = PREFIX + "last_check_ms"
        private const val COOLDOWN = PREFIX + "cooldown_until_ms"
        private const val COOLDOWN_REASON = PREFIX + "cooldown_reason"
        private const val HOUR = 3_600_000L
        private const val MAX_COOLDOWN_MS = 6 * HOUR
        private const val TRIES = 3
    }
}
