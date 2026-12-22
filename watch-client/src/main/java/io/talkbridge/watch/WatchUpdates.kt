package io.talkbridge.watch

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import io.talkbridge.core.update.ApkCheck
import io.talkbridge.core.update.Release
import io.talkbridge.core.update.SemVer
import io.talkbridge.core.update.UpdateError
import io.talkbridge.core.update.UpdateException
import io.talkbridge.core.update.UpdateState
import io.talkbridge.core.update.UpdateStatus
import io.talkbridge.core.update.WatchUpdateReceiver
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** 워치 앱 업데이트. 사용자가 누를 때만 움직이고, 인터넷 대신 연결된 휴대폰에서 APK 를 받는다. */
object WatchUpdates {
    private lateinit var app: Context
    private lateinit var receiver: WatchUpdateReceiver
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "updates").apply { isDaemon = true } }
    private var offer: WatchUpdateReceiver.Offer? = null
    private var file: File? = null
    internal var verifyApk: (Context, File) -> Unit = ApkCheck::verify

    lateinit var installed: String; private set
    @Volatile var state = UpdateState(); private set
    val sizeKb get() = ((offer?.size ?: 0) + 1023) / 1024

    fun init(context: Context) {
        app = context.applicationContext
        installed = ApkCheck.installedVersion(app)
        state = UpdateState()
        receiver = WatchUpdateReceiver(ApkProvider.dir(app), send = Hub::sendToPhone)
        // 설치가 끝났거나 오래된 파일을 치운다.
        worker.execute {
            ApkProvider.dir(app).listFiles()?.forEach {
                if (it.name == Release.apkName("watch", SemVer.parse(installed) ?: return@forEach) ||
                    System.currentTimeMillis() - it.lastModified() > 6 * 3_600_000L) it.delete()
            }
        }
    }

    fun onMessage(o: JSONObject) = receiver.onMessage(o)

    private fun set(s: UpdateState) { state = s; Hub.changed() }
    private fun fail(e: UpdateException) = set(UpdateState(UpdateStatus.FAILED, state.version, error = e.error, message = e.text))

    /** 버튼 하나로 단계에 맞는 다음 일을 한다. */
    fun next(a: Activity) = when (state.status) {
        UpdateStatus.CHECKING, UpdateStatus.DOWNLOADING, UpdateStatus.VERIFYING -> Unit
        UpdateStatus.AVAILABLE -> download()
        UpdateStatus.READY_TO_INSTALL -> install(a)
        else -> check()
    }

    private fun check() {
        set(UpdateState(UpdateStatus.CHECKING))
        worker.execute {
            try {
                val o = receiver.check(installed)
                offer = o
                set(if (o == null) UpdateState(UpdateStatus.UP_TO_DATE, installed) else UpdateState(UpdateStatus.AVAILABLE, o.version.toString()))
            } catch (e: UpdateException) { fail(e) }
        }
    }

    private fun download() {
        val o = offer ?: return check()
        val v = o.version.toString()
        set(UpdateState(UpdateStatus.DOWNLOADING, v))
        worker.execute {
            try {
                val f = receiver.download(o, { set(UpdateState(UpdateStatus.DOWNLOADING, v, it)) }, { set(UpdateState(UpdateStatus.VERIFYING, v)) })
                try { verifyApk(app, f) } catch (e: UpdateException) { f.delete(); throw e }
                file = f
                set(UpdateState(UpdateStatus.READY_TO_INSTALL, v))
            } catch (e: UpdateException) { fail(e) }
        }
    }

    private fun install(a: Activity) {
        val f = file?.takeIf { it.isFile } ?: return check()
        try {
            if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
                set(UpdateState(UpdateStatus.READY_TO_INSTALL, state.version, error = UpdateError.INSTALL_PERMISSION_DENIED, message = UpdateError.INSTALL_PERMISSION_DENIED.text))
                a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
                return
            }
            set(UpdateState(UpdateStatus.READY_TO_INSTALL, state.version))
            a.startActivity(ApkProvider.installIntent(a, f))
        } catch (e: ActivityNotFoundException) { fail(UpdateException(UpdateError.INSTALL_FAILED, "설치 화면이 없는 펌웨어. ADB로 설치하세요"))
        } catch (e: SecurityException) { fail(UpdateException(UpdateError.INSTALL_FAILED, "펌웨어가 설치를 막음. ADB로 설치하세요")) }
    }
}
