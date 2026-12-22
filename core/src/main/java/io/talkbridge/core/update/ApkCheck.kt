package io.talkbridge.core.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File

/** 설치 화면을 띄우기 전에 패키지, 버전 코드, 서명을 미리 본다. 최종 확인은 시스템 설치 관리자가 한다. */
object ApkCheck {
    fun installedVersion(c: Context): String = c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: ""

    @Suppress("DEPRECATION")
    private fun PackageInfo.code(): Long = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

    /** 문제가 있으면 [UpdateError.INSTALL_FAILED]. */
    @Suppress("DEPRECATION")
    fun verify(c: Context, apk: File) {
        val pm = c.packageManager
        val next = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)
            ?: throw UpdateException(UpdateError.INSTALL_FAILED, "APK 를 읽을 수 없음")
        val mine = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNATURES)
        check(c.packageName, mine.code(), mine.signatures, next.packageName, next.code(), next.signatures)
    }

    internal fun check(pkg: String, code: Long, sigs: Array<Signature>?, newPkg: String?, newCode: Long, newSigs: Array<Signature>?) {
        fun fail(why: String): Nothing = throw UpdateException(UpdateError.INSTALL_FAILED, why)
        if (newPkg != pkg) fail("다른 앱의 APK")
        if (newCode <= code) fail("설치된 버전보다 새 버전이 아님")
        // 일부 버전은 파일의 서명을 돌려주지 않는다. 그때는 시스템 판단에 맡긴다.
        if (!sigs.isNullOrEmpty() && !newSigs.isNullOrEmpty() && sigs.toSet() != newSigs.toSet())
            fail("서명 키가 다름. 예전 zip이나 직접 빌드한 앱이라면 삭제한 뒤 새로 설치하세요")
    }
}
