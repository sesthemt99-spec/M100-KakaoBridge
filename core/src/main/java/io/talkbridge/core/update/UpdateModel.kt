package io.talkbridge.core.update

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** 공통 릴리스 규약 4.1 의 8단계. READY_TO_INSTALL 은 VERIFYING 에서 해시가 맞을 때만 들어간다. */
enum class UpdateStatus { IDLE, CHECKING, AVAILABLE, DOWNLOADING, VERIFYING, READY_TO_INSTALL, UP_TO_DATE, FAILED }

/** 공통 릴리스 규약 4.1 의 오류 코드 13종. */
enum class UpdateError(val code: String, val text: String) {
    NETWORK("network", "네트워크에 연결할 수 없습니다. 인터넷 연결을 확인하세요"),
    TIMEOUT("timeout", "응답이 너무 늦습니다. 잠시 뒤 다시 시도하세요"),
    RATE_LIMITED("rateLimited", "GitHub 요청 한도를 넘었습니다"),
    HTTP_ERROR("httpError", "GitHub 서버가 오류를 돌려줬습니다"),
    INVALID_RESPONSE("invalidResponse", "릴리스 정보를 읽을 수 없습니다"),
    NO_APK_ASSET("noApkAsset", "이 릴리스에 이 기기용 APK나 체크섬이 없습니다"),
    CHECKSUM_MISMATCH("checksumMismatch", "해시가 맞지 않아 설치를 중단하고 파일을 지웠습니다"),
    SIZE_MISMATCH("sizeMismatch", "파일 크기가 맞지 않아 지웠습니다. 다시 받아 주세요"),
    STORAGE("storage", "파일을 저장할 수 없습니다. 저장 공간을 확인하세요"),
    CANCELLED("cancelled", "취소했습니다"),
    INSTALL_PERMISSION_DENIED("installPermissionDenied", "설치 권한이 없습니다. 설정에서 '이 출처 허용'을 켜세요"),
    INSTALL_FAILED("installFailed", "설치할 수 없습니다"),
    UNSUPPORTED_PLATFORM("unsupportedPlatform", "이 기기에서는 앱 안에서 업데이트할 수 없습니다");

    companion object {
        fun of(code: String) = values().firstOrNull { it.code == code } ?: INVALID_RESPONSE
    }
}

class UpdateException(val error: UpdateError, val detail: String = "") : Exception(error.code) {
    val text get() = if (detail.isEmpty()) error.text else "${error.text} ($detail)"
}

/** 화면이 그리는 상태. */
data class UpdateState(
    val status: UpdateStatus = UpdateStatus.IDLE,
    val version: String = "",
    val percent: Int = 0,
    val error: UpdateError? = null,
    val message: String = ""
)

/** 유의적 버전. 태그의 앞 v 는 있어도 된다. 프리릴리스는 같은 번호의 정식보다 낮다. */
data class SemVer(val major: Int, val minor: Int, val patch: Int, val pre: String = "") : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        compareValuesBy(this, other, SemVer::major, SemVer::minor, SemVer::patch).let { if (it != 0) return it }
        if (pre == other.pre) return 0
        if (pre.isEmpty()) return 1
        if (other.pre.isEmpty()) return -1
        val a = pre.split('.'); val b = other.pre.split('.')
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i].toLongOrNull(); val y = b[i].toLongOrNull()
            val c = when {
                x != null && y != null -> x.compareTo(y)
                x != null -> -1                                    // 숫자는 문자보다 낮다 (SemVer 11.4)
                y != null -> 1
                else -> a[i].compareTo(b[i])
            }
            if (c != 0) return c
        }
        return a.size.compareTo(b.size)
    }

    override fun toString() = "$major.$minor.$patch" + if (pre.isEmpty()) "" else "-$pre"

    companion object {
        private val PATTERN = Regex("""^v?(\d{1,9})\.(\d{1,9})\.(\d{1,9})(?:-([0-9A-Za-z][0-9A-Za-z.\-]*))?$""")
        fun parse(s: String): SemVer? = PATTERN.matchEntire(s.trim())?.destructured
            ?.let { (a, b, c, p) -> SemVer(a.toInt(), b.toInt(), c.toInt(), p) }
    }
}

class Asset(val name: String, val url: String, val size: Long)

/** GitHub releases/latest 응답에서 필요한 것만. */
class Release(val version: SemVer, private val assets: Map<String, Asset>) {
    /** [kind] 는 "phone" 또는 "watch". APK 와 .sha256 이 모두 있어야 한다. */
    fun apk(kind: String): Pair<Asset, Asset> {
        val name = apkName(kind, version)
        val apk = assets[name] ?: throw UpdateException(UpdateError.NO_APK_ASSET, name)
        val sum = assets["$name.sha256"] ?: throw UpdateException(UpdateError.NO_APK_ASSET, "$name.sha256")
        if (apk.size !in 1..MAX_APK || sum.size !in 1..1024) throw UpdateException(UpdateError.INVALID_RESPONSE, "크기")
        return apk to sum
    }

    companion object {
        const val REPO = "sesthemt99-spec/M100-KakaoBridge"
        const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
        const val MAX_APK = 50L * 1024 * 1024
        private const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"

        fun apkName(kind: String, v: SemVer) = "m100-kakaobridge-$kind-v$v.apk"

        fun parse(body: String): Release = try {
            val o = JSONObject(body)
            val v = SemVer.parse(o.getString("tag_name")) ?: throw UpdateException(UpdateError.INVALID_RESPONSE, "태그")
            // releases/latest 는 정식만 돌려주지만 한 번 더 막는다.
            if (o.optBoolean("prerelease") || o.optBoolean("draft") || v.pre.isNotEmpty())
                throw UpdateException(UpdateError.INVALID_RESPONSE, "정식 릴리스가 아님")
            val list = o.getJSONArray("assets")
            val assets = HashMap<String, Asset>()
            for (i in 0 until list.length()) {
                val a = list.getJSONObject(i)
                val url = a.getString("browser_download_url")
                if (url.startsWith(DOWNLOAD_PREFIX)) a.getString("name").let { assets[it] = Asset(it, url, a.getLong("size")) }
            }
            Release(v, assets)
        } catch (e: JSONException) { throw UpdateException(UpdateError.INVALID_RESPONSE, "JSON") }
    }
}

object Checksum {
    private val LINE = Regex("""^([0-9a-f]{64}) [ *]([^\s/\\]+)\n?$""")

    /** `sha256sum` 한 줄. 형식이나 파일 이름이 다르면 null. */
    fun parse(text: String, fileName: String): String? =
        LINE.matchEntire(text.replace("\r\n", "\n"))?.destructured?.let { (hash, name) -> hash.takeIf { name == fileName } }

    fun of(file: File): String = file.inputStream().use(::of)

    fun of(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return io.talkbridge.core.Crypto.hex(md.digest())
    }
}
