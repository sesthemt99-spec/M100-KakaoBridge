package io.talkbridge.watch

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 첫 자식은 입력한 글, 나머지 16개는 4×4 키로 화면을 꽉 채운다.
 * 원형 화면에서는 줄마다 그 높이의 원 폭에 맞춰 키 너비를 정한다.
 * 키 영역끼리는 틈이 없다. 보이는 간격은 키 배경의 안쪽 여백이라, 사이를 눌러도 가까운 키가 눌린다.
 */
class KeypadLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    var round = false
        set(v) { field = v; requestLayout() }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec))
        if (childCount < 1 + ROWS * COLS || measuredWidth == 0) return
        forEachCell { v, l, t, r, b ->
            if (v is TextView && v !== getChildAt(0)) {
                val perChar = (r - l) * 0.72f / max(2, v.text.length)
                // 점(ㆍ)은 글자 안에서 작게 그려져 키우고, 두 글자 한글 이름의 기능 키는 낱자보다 작게 한다.
                val scale = if (v.text.toString() == "ㆍ") 1.7f else if (v.text.length == 2 && v.text[0] in '가'..'힣') 0.8f else 1f
                v.setTextSize(TypedValue.COMPLEX_UNIT_PX, min((b - t) * 0.42f, perChar * 1.15f) * scale)
            }
            v.measure(MeasureSpec.makeMeasureSpec(r - l, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(b - t, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (childCount >= 1 + ROWS * COLS) forEachCell { v, x0, y0, x1, y1 -> v.layout(x0, y0, x1, y1) }
    }

    private inline fun forEachCell(f: (View, Int, Int, Int, Int) -> Unit) {
        val w = measuredWidth; val h = measuredHeight
        val top = if (round) h * 4 / 100 else 0
        val gridTop = top + if (round) h * 15 / 100 else h * 17 / 100
        val gridBottom = if (round) h * 92 / 100 else h
        val textInset = inset(w, h, top, gridTop)
        f(getChildAt(0), textInset, top, w - textInset, gridTop)
        for (row in 0 until ROWS) {
            val y0 = gridTop + (gridBottom - gridTop) * row / ROWS
            val y1 = gridTop + (gridBottom - gridTop) * (row + 1) / ROWS
            val x = inset(w, h, y0, y1)
            for (col in 0 until COLS) f(
                getChildAt(1 + row * COLS + col),
                x + (w - 2 * x) * col / COLS, y0, x + (w - 2 * x) * (col + 1) / COLS, y1
            )
        }
    }

    /** 원의 중심에서 먼 쪽 가장자리에서 30% 들어온 높이의 원 폭. 모서리 키는 끝만 조금 잘리고 글자는 다 보인다. */
    private fun inset(w: Int, h: Int, y0: Int, y1: Int): Int {
        if (!round) return 0
        val c = h / 2f
        val far = if (abs(y0 - c) > abs(y1 - c)) y0 + (y1 - y0) * 0.3f else y1 - (y1 - y0) * 0.3f
        val r = min(w, h) / 2f
        val half = sqrt(max(0f, r * r - (far - c) * (far - c)))
        return max(w * 3 / 100, (w / 2f - half).toInt())     // 테두리에 너무 붙으면 누르기 어렵다
    }

    companion object { const val ROWS = 4; const val COLS = 4 }
}
