package io.github.gcbond.openhc.projection

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import io.github.gcbond.openhc.R
import kotlin.math.roundToInt

/**
 * 投屏画面上叠的 OpenHC 设置入口：蓝底圆形标记，中间画应用图标里的图形（两块屏幕 + 投屏光轨），
 * 和首页左上角的应用标记、桌面图标一致；半透明、带描边和阴影，在什么颜色的手机画面上都看得见。
 *
 * 用原生 View 直接叠在 [ProjectionView] 里（SurfaceView 之上），不用 Compose：拖动只改自己的位置，
 * 不经过 Compose 的组合与指针分发，也不会给满屏的投屏触摸添开销。
 * 点按走 OnClickListener（[View.performClick]）；拖动由 [ProjectionView] 处理（只移动位置，不送给手机）。
 */
internal class SettingsBadgeView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val badgeSizePx = (SIZE_DP * density).roundToInt()

    /** 图标前景图（透明底，只有屏幕和光轨），只解码一次。 */
    private val glyph = BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_foreground)
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glyphRect = RectF()

    init {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(FILL_COLOR)
            setStroke((density).roundToInt().coerceAtLeast(1), STROKE_COLOR)
        }
        // 有背景 drawable 的椭圆轮廓，elevation 才有阴影。
        elevation = 4f * density
        contentDescription = context.getString(R.string.projection_settings_entry)
        isClickable = true
        isFocusable = false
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
        // 前景图里图形只占画布约 58%，放大到 1.35 倍画，圆标里才够满。
        val side = width * GLYPH_SCALE
        val left = (width - side) / 2f
        val top = (height - side) / 2f
        glyphRect.set(left, top, left + side, top + side)
        canvas.drawBitmap(bitmap, null, glyphRect, glyphPaint)
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        // 按下、拖动时淡一点，给一点反馈。
        alpha = if (pressed) 0.72f else 1f
    }

    private companion object {
        const val SIZE_DP = 48f
        const val GLYPH_SCALE = 1.35f

        /** 和首页标记一致的蓝色（Palette.On），略透明，压在什么画面上都看得见。 */
        const val FILL_COLOR = 0xDB2563EB.toInt()
        const val STROKE_COLOR = 0x66FFFFFF
    }
}