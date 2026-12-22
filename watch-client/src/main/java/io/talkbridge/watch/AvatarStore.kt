package io.talkbridge.watch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.talkbridge.core.Avatar
import java.io.File
import java.io.IOException

/** 휴대폰에서 받은 프로필 사진. 앱 전용 저장소에 최근 60장만 둔다. */
class AvatarStore(context: Context) {
    private val dir = File(context.filesDir, "avatars")

    fun has(id: String) = file(id)?.isFile == true

    fun save(id: String, jpeg: ByteArray) {
        val f = file(id) ?: return
        if (jpeg.size > Avatar.MAX_BYTES || Avatar.id(jpeg) != id) return
        try {
            dir.mkdirs()
            f.writeBytes(jpeg)
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(60)?.forEach { it.delete() }
        } catch (_: IOException) { f.delete() }      // 저장 공간 부족: 사진 없이도 동작한다
    }

    fun load(id: String): Bitmap? = file(id)?.takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }
    fun clear() { dir.listFiles()?.forEach { it.delete() } }
    private fun file(id: String) = if (Avatar.isId(id)) File(dir, "$id.jpg") else null
}
