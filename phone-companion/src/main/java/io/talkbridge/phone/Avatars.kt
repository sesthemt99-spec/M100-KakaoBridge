package io.talkbridge.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Icon
import io.talkbridge.core.Avatar
import java.io.ByteArrayOutputStream

/** 알림에 든 프로필 사진을 워치용으로 작게 줄여 메모리에만 둔다. 워치가 처음 보는 사진일 때만 가져간다. */
class Avatars(private val context: Context) {
    private val cache = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ByteArray>) = size > 60
    }

    /** 사진 ID. 읽을 수 없으면 빈 문자열이고, 워치는 이름 첫 글자를 대신 그린다. */
    fun remember(icon: Icon?): String {
        val jpeg = try { icon?.let(::encode) } catch (e: RuntimeException) { null } ?: return ""
        if (jpeg.size > Avatar.MAX_BYTES) return ""
        val id = Avatar.id(jpeg)
        synchronized(cache) { cache[id] = jpeg }
        return id
    }

    fun get(id: String): ByteArray? = synchronized(cache) { cache[id] }

    private fun encode(icon: Icon): ByteArray? {
        val d = icon.loadDrawable(context) ?: return null
        val b = Bitmap.createBitmap(Avatar.PIXELS, Avatar.PIXELS, Bitmap.Config.ARGB_8888)
        val w = d.intrinsicWidth.coerceAtLeast(1); val h = d.intrinsicHeight.coerceAtLeast(1)
        val scale = Avatar.PIXELS / minOf(w, h).toFloat()                 // 가운데를 정사각형으로 자른다
        val dw = (w * scale).toInt(); val dh = (h * scale).toInt()
        d.setBounds((Avatar.PIXELS - dw) / 2, (Avatar.PIXELS - dh) / 2, (Avatar.PIXELS + dw) / 2, (Avatar.PIXELS + dh) / 2)
        Canvas(b).run { drawColor(Color.DKGRAY); d.draw(this) }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 75, it); b.recycle() }.toByteArray()
    }
}
