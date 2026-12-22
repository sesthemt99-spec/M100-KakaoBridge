package io.talkbridge.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import io.talkbridge.core.update.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.IOException

/** 화면 버튼으로 확인 → 받기 → 권한 → 설치 화면까지. 네트워크와 APK 검사만 가짜다. */
@RunWith(RobolectricTestRunner::class)
class UpdatesTest {
    private val c: Context = RuntimeEnvironment.getApplication()
    private val apk = ByteArray(50_000) { it.toByte() }
    private var hash = Checksum.of(apk.inputStream())
    private var version = "9.0.0"
    private var online = true
    private var requests = 0

    @Before fun up() {
        Updates.verifyApk = { _, _ -> }
        while (Updates.state.status in setOf(UpdateStatus.CHECKING, UpdateStatus.DOWNLOADING)) Thread.sleep(10)
        Updates.init(c, { url, _ ->
            requests++
            if (!online) throw IOException("offline")
            val base = "https://github.com/${Release.REPO}/releases/download/v$version/"
            val name = Release.apkName("phone", SemVer.parse(version)!!)
            val body = when {
                url == Release.LATEST_URL -> JSONObject().put("tag_name", "v$version").put("assets", JSONArray(listOf(
                    JSONObject().put("name", name).put("size", apk.size).put("browser_download_url", base + name),
                    JSONObject().put("name", "$name.sha256").put("size", 100).put("browser_download_url", "$base$name.sha256")))).toString().toByteArray()
                url.endsWith(".sha256") -> "$hash  $name\n".toByteArray()
                else -> apk
            }
            HttpResponse(200, emptyMap(), body.inputStream())
        })
        Updates.autoCheck = false
    }

    private fun screen() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
    private fun tap(a: Activity) = a.findViewById<Button>(R.id.update).performClick()
    private fun text(a: Activity) = a.findViewById<TextView>(R.id.update_status).text.toString()
    private fun await(s: UpdateStatus) {
        val end = System.nanoTime() + 20_000_000_000
        while (Updates.state.status != s) { if (System.nanoTime() > end) fail("$s 대기, 지금 ${Updates.state}"); Thread.sleep(10) }
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun check(a: Activity, expect: UpdateStatus) {
        if (Updates.state.status in setOf(UpdateStatus.READY_TO_INSTALL, UpdateStatus.AVAILABLE)) Updates.check() else tap(a)
        // 이전 상태를 보고 바로 지나가지 않도록 확인이 시작된 뒤를 기다린다
        val end = System.nanoTime() + 20_000_000_000
        while (Updates.state.status == UpdateStatus.CHECKING && System.nanoTime() < end) Thread.sleep(10)
        await(expect)
    }

    @Test fun downloadsAsksPermissionThenOpensInstaller() {
        val a = screen()
        check(a, UpdateStatus.AVAILABLE)
        assertEquals("9.0.0 받기", a.findViewById<Button>(R.id.update).text.toString())
        tap(a); await(UpdateStatus.READY_TO_INSTALL)

        shadowOf(c.packageManager).setCanRequestPackageInstalls(false)
        while (shadowOf(a).nextStartedActivity != null) Unit
        tap(a); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(a).nextStartedActivity.action)
        assertTrue(text(a), text(a).contains("설치 권한"))
        assertEquals("확인된 파일은 남아 있다", UpdateStatus.READY_TO_INSTALL, Updates.state.status)

        shadowOf(c.packageManager).setCanRequestPackageInstalls(true)
        Updates.onResume(a)
        val i = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertEquals("application/vnd.android.package-archive", i.type)
        assertEquals("io.talkbridge.phone.update_files", i.data!!.authority)
        assertTrue(i.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertArrayEquals(apk, c.contentResolver.openInputStream(i.data!!)!!.readBytes())
    }

    @Test fun failuresExplainTheCause() {
        val a = screen()
        online = false; check(a, UpdateStatus.FAILED); assertTrue(text(a), text(a).contains("네트워크"))
        online = true; hash = "0".repeat(64); version = "9.0.1"
        check(a, UpdateStatus.AVAILABLE); tap(a); await(UpdateStatus.FAILED)
        assertEquals(UpdateError.CHECKSUM_MISMATCH, Updates.state.error); assertTrue(text(a), text(a).contains("해시"))
        hash = Checksum.of(apk.inputStream())
        Updates.verifyApk = { _, _ -> throw UpdateException(UpdateError.INSTALL_FAILED, "서명 키가 다름") }
        check(a, UpdateStatus.AVAILABLE); tap(a); await(UpdateStatus.FAILED); assertTrue(text(a), text(a).contains("서명 키가 다름"))
        assertFalse("문제가 있는 APK 는 남기지 않는다", c.cacheDir.resolve("updates").list().orEmpty().any { it.endsWith("9.0.1.apk") })
    }

    @Test fun sameVersionIsUpToDate() {
        version = Updates.installed
        check(screen(), UpdateStatus.UP_TO_DATE)
    }
}
