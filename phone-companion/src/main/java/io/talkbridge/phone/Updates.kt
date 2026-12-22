package io.talkbridge.phone

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import io.talkbridge.core.update.ApkCheck
import io.talkbridge.core.update.HttpGet
import io.talkbridge.core.update.Release
import io.talkbridge.core.update.SemVer
import io.talkbridge.core.update.UpdateClient
import io.talkbridge.core.update.UpdateError
import io.talkbridge.core.update.UpdateException
import io.talkbridge.core.update.UpdateState
import io.talkbridge.core.update.UpdateStatus
import io.talkbridge.core.update.UpdateStore
import io.talkbridge.core.update.UrlHttpGet
import io.talkbridge.core.update.WatchUpdateRelay
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** 휴대폰 앱의 업데이트 상태와, 워치에 넘겨줄 APK 중계. 화면이 다시 만들어져도 상태가 유지되도록 화면 밖에 둔다. */
object Updates {
    private lateinit var app: Context
    private lateinit var client: UpdateClient
    private lateinit var relay: WatchUpdateRelay
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "updates").apply { isDaemon = true } }
    private val ui = Handler(Looper.getMainLooper())
    private var release: Release? = null
    private var file: File? = null
    private var waitingForPermission = false
    internal var verifyApk: (Context, File) -> Unit = ApkCheck::verify

    lateinit var installed: String; private set
    @Volatile var state = UpdateState(); private set
    /** 지금까지 확인한 최신 버전. 워치 앱이 뒤처졌는지 알려 줄 때도 쓴다. */
    @Volatile var latest: SemVer? = null; private set
    var onChange: (() -> Unit)? = null

    var autoCheck: Boolean
        get() = prefs().getBoolean("auto", true)
        set(v) = prefs().edit().putBoolean("auto", v).apply()

    private fun prefs() = app.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun init(context: Context, http: HttpGet? = null) {
        app = context.applicationContext
        installed = ApkCheck.installedVersion(app)
        latest = SemVer.parse(installed)
        val dir = File(app.cacheDir, "updates")
        val p = prefs()
        client = UpdateClient(http ?: UrlHttpGet("M100-KakaoBridge-phone/$installed"), object : UpdateStore {
            override fun get(key: String) = p.getString(key, null)
            override fun put(key: String, value: String?) = p.edit().putString(key, value).apply()
        }, dir)
        relay = WatchUpdateRelay(client, dir)
        worker.execute { client.sweep("phone", SemVer.parse(installed)) }
    }

    private fun set(s: UpdateState) { state = s; ui.post { onChange?.invoke() } }
    private fun fail(e: UpdateException) = set(UpdateState(UpdateStatus.FAILED, state.version, error = e.error, message = e.text))
    private val busy get() = state.status in setOf(UpdateStatus.CHECKING, UpdateStatus.DOWNLOADING, UpdateStatus.VERIFYING)

    /** 앱을 열 때. 하루에 한 번만 확인하고, 실패해도 조용히 넘어간다. */
    fun autoCheckIfDue() { if (autoCheck && state.status == UpdateStatus.IDLE && client.autoCheckDue()) check(quiet = true) }

    fun check(quiet: Boolean = false) {
        if (busy) return
        set(UpdateState(UpdateStatus.CHECKING))
        worker.execute {
            try {
                val r = client.latest()
                r.apk("phone")
                latest = maxOf(r.version, latest ?: r.version)
                release = r
                val have = SemVer.parse(installed)
                val newer = have == null || r.version > have
                set(UpdateState(if (newer) UpdateStatus.AVAILABLE else UpdateStatus.UP_TO_DATE, r.version.toString()))
            } catch (e: UpdateException) { if (quiet) set(UpdateState()) else fail(e) }
        }
    }

    fun download() {
        val r = release ?: return check()
        if (busy) return
        val v = r.version.toString()
        set(UpdateState(UpdateStatus.DOWNLOADING, v))
        worker.execute {
            try {
                val f = client.download(r, "phone", { set(UpdateState(UpdateStatus.DOWNLOADING, v, it)) }, { set(UpdateState(UpdateStatus.VERIFYING, v)) })
                try { verifyApk(app, f) } catch (e: UpdateException) { f.delete(); throw e }
                file = f
                set(UpdateState(UpdateStatus.READY_TO_INSTALL, v))
            } catch (e: UpdateException) { fail(e) }
        }
    }

    fun cancel() = client.cancel()

    /** 시스템 설치 화면을 연다. 권한이 없으면 확인된 파일을 둔 채 설정으로 보낸다. */
    fun install(a: Activity) {
        val f = file?.takeIf { it.isFile } ?: return download()
        val v = state.version
        try {
            if (!a.packageManager.canRequestPackageInstalls()) {
                waitingForPermission = true
                set(UpdateState(UpdateStatus.READY_TO_INSTALL, v, error = UpdateError.INSTALL_PERMISSION_DENIED, message = UpdateError.INSTALL_PERMISSION_DENIED.text))
                a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
                return
            }
            waitingForPermission = false
            client.hold(f)
            set(UpdateState(UpdateStatus.READY_TO_INSTALL, v))
            a.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(FileProvider.getUriForFile(a, "${a.packageName}.update_files", f), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) { fail(UpdateException(UpdateError.INSTALL_FAILED, "설치 화면을 열 수 없음")) }
    }

    /** 권한 설정에서 돌아왔을 때 허용됐으면 이어서 설치한다. */
    fun onResume(a: Activity) { if (waitingForPermission && a.packageManager.canRequestPackageInstalls()) install(a) }

    fun onWatchRequest(request: JSONObject, respond: (JSONObject) -> Unit) = worker.execute { relay.handle(request, respond) }
}
