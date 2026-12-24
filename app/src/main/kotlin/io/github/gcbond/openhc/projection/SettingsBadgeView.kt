package io.github.gcbond.openhc.projection

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import io.github.gcbond.openhc.R
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 投屏画面上叠的 OpenHC 设置入口：蓝底圆形标记，中间画应用图标里的图形（两块屏幕 + 投屏光轨），
 * 和首页左上角的应用标记、桌面图标一致；半透明、带描边和阴影，在什么颜色的手机画面上都看得见。
 *
 * 用原生 View 直接叠在 [ProjectionView] 里（SurfaceView 之上），不用 Compose：拖动只改自己的位置，
 * 不经过 Compose 的组合与指针分发，也不会给满屏的投屏触摸添开销。
 * 点按走 OnClickListener（[View.performClick]）；拖动由 [ProjectionView] 处理（只移动位置，不送给手机）。
 *
 * **大小**：不只看 `dp`。车机（例如零跑 C10 的 2560×1440）`density` 常常是 1.0，48dp 只有 48 像素，
 * 在这么大的屏上几乎看不见；所以再按所在区域的短边算一个比例值，两者取大（见 [sizeFor]）。
 *
 * **图标**：前景图四周有一圈透明留白（图形只占画布约 61%），整张缩放会把留白也放大、又被 View 边界裁掉，
 * 看起来"图标很小还有一圈被切"。这里先把透明留白裁掉（[cropToContent]），再等比放到圆内 [GLYPH_FILL]。
 */
internal class SettingsBadgeView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private var badgeSizePx = (SIZE_DP * density).roundToInt()
    private val strokePx = density.roundToInt().coerceAtLeast(1)

    /** 图标前景图（透明底，只有屏幕和光轨），只解码、裁剪一次。 */
    private val glyph = BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_foreground)?.let { cropToContent(it) }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glyphRect = RectF()

    init {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(FILL_COLOR)
            setStroke(strokePx, STROKE_COLOR)
        }
        // 有背景 drawable 的椭圆轮廓，elevation 才有阴影。
        elevation = 4f * density
        contentDescription = context.getString(R.string.projection_settings_entry)
        isClickable = true
        isFocusable = false
    }

    /**
     * 按所在区域的短边 [areaShortSide]（像素）算这个圆标的边长：`dp` 换算值和区域短边的 [SIZE_RATIO] 取大，
     * 再限制不超过短边的 [MAX_RATIO]（免得小窗口里占满）。返回的像素值由调用方设进 LayoutParams。
     */
    fun sizeFor(areaShortSide: Int): Int {
        val byDp = (SIZE_DP * density).roundToInt()
        val byArea = (areaShortSide * SIZE_RATIO).roundToInt()
        val limit = (areaShortSide * MAX_RATIO).roundToInt()
        return maxOf(byDp, byArea).coerceAtMost(maxOf(limit, byDp))
    }

    /** 调用方（[ProjectionView]）在区域大小确定后调：记下边长并重新测量。 */
    fun useSize(side: Int) {
        if (side == badgeSizePx) return
        badgeSizePx = side
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(badgeSizePx, widthMeasureSpec),
            resolveSize(badgeSizePx, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = glyph ?: return
        // 圆内留出描边的宽度，图标不压到边上；图形按较长边占圆的 GLYPH_FILL 等比放，居中。
        val area = min(width, height) - 2f * strokePx
        if (area <= 0f) return
        val side = area * GLYPH_FILL
        val scale = min(side / bitmap.width, side / bitmap.height)
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        val left = (width - w) / 2f
        val top = (height - h) / 2f
        glyphRect.set(left, top, left + w, top + h)
        canvas.drawBitmap(bitmap, null, glyphRect, glyphPaint)
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        // 按下、拖动时淡一点，给一点反馈。
        alpha = if (pressed) 0.72f else 1f
    }

    /** 裁掉四周的透明留白：自适应图标的前景层图形只占画布中间一部分，留着会显得小、放大后还会被边界裁掉。 */
    private fun cropToContent(source: Bitmap): Bitmap {
        val bounds = Rect(0, 0, source.width, source.height)
        val content = Rect()
        val paint = Paint()
        // 找出不透明的包围盒：逐行逐列看有没有 alpha 超过阈值的像素，图形很小，几万次判断而已。
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        var left = source.width
        var top = source.height
        var right = -1
        var bottom = -1
        for (y in 0 until source.height) {
            val row = y * source.width
            for (x in 0 until source.width) {
                if ((pixels[row + x] ushr 24) > ALPHA_THRESHOLD) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    if (y > bottom) bottom = y
                }
            }
        }
        paint.reset()
        if (right < left || bottom < top) return source
        // 四周各留 2% 的边，免得光束尖端贴着边缘。
        val padX = ((right - left + 1) * 0.02f).roundToInt().coerceAtLeast(1)
        val padY = ((bottom - top + 1) * 0.02f).roundToInt().coerceAtLeast(1)
        content.set(
            (left - padX).coerceAtLeast(0),
            (top - padY).coerceAtLeast(0),
            (right + 1 + padX).coerceAtMost(source.width),
            (bottom + 1 + padY).coerceAtMost(source.height),
        )
        if (content == bounds) return source
        return Bitmap.createBitmap(source, content.left, content.top, content.width(), content.height())
    }

    private companion object {
        const val SIZE_DP = 48f

        /** 圆标至少占所在区域短边的这么多（车机 density 偏低时靠它把标记撑到看得见）。 */
        const val SIZE_RATIO = 0.07f

        /** 最多占短边的这么多，免得小窗口里一个圆标糊住半屏。 */
        const val MAX_RATIO = 0.12f

        /** 图标图形占圆内区域的比例（正方形差不多是这个数，再大四角就会顶到圆边）。 */
        const val GLYPH_FILL = 0.70f

        /** 判断「这里有图形」的透明度下限（0～255）。 */
        const val ALPHA_THRESHOLD = 8

        /** 和首页标记一致的蓝色（Palette.On），略透明，压在什么画面上都看得见。 */
        const val FILL_COLOR = 0xDB2563EB.toInt()
        const val STROKE_COLOR = 0x66FFFFFF
    }
}