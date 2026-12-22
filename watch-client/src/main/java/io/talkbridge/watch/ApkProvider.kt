package io.talkbridge.watch

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** cache/updates 의 APK 만 읽기 전용으로 설치 관리자에게 넘긴다. (워치에는 AndroidX FileProvider 를 넣지 않는다) */
class ApkProvider : ContentProvider() {
    private fun file(uri: Uri): File {
        val name = uri.lastPathSegment.orEmpty()
        if (uri.pathSegments.size != 1 || !name.matches(Regex("""[0-9A-Za-z.\-]+\.apk"""))) throw FileNotFoundException()
        return File(dir(context!!), name).takeIf { it.isFile } ?: throw FileNotFoundException()
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("read only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor {
        val f = file(uri)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(f.name, f.length())) }
    }
    override fun getType(uri: Uri) = MIME
    override fun onCreate() = true
    override fun insert(uri: Uri, v: ContentValues?): Uri? = null
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0

    companion object {
        private const val MIME = "application/vnd.android.package-archive"
        fun dir(c: Context) = File(c.cacheDir, "updates")

        /** Android 7 부터는 content://, 그 아래 설치 관리자는 file:// 만 받는다. */
        fun installIntent(c: Context, apk: File): Intent {
            val uri = if (Build.VERSION.SDK_INT >= 24) Uri.parse("content://${c.packageName}.update_files/${apk.name}") else {
                // 설치 관리자가 읽을 수 있게 이 파일만 연다. APK 는 공개된 파일이라 비밀이 아니다.
                @Suppress("SetWorldReadable") apk.setReadable(true, false)
                dir(c).setExecutable(true, false); c.cacheDir.setExecutable(true, false)
                Uri.fromFile(apk)
            }
            return Intent(Intent.ACTION_VIEW).setDataAndType(uri, MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
