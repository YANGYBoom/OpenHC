package io.github.gcbond.openhc.projection

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import io.github.gcbond.openhc.R
import kotlin.math.roundToInt

/**
 * 投屏画面上叠的 OpenHC 设置入口：蓝底「HC」圆形标记（和首页左上角的应用标记一致），半透明、带描边和阴影，
 * 在什么颜色的手机画面上都看得见。
 *
 * 用原生 View 直接叠在 [ProjectionView] 里（SurfaceView 之上），不用 Compose：拖动只改自己的位置，
 * 不经过 Compose 的组合与指针分发，也不会给满屏的投屏触摸添开销。
 * 点按走 OnClickListener（[View.performClick]）；拖动由 [ProjectionView] 处理（只移动位置，不送给手机）。
 */
internal class SettingsBadgeView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val badgeSizePx = (SIZE_DP * density).roundToInt()
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZE_SP, resources.displayMetrics)
    }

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
        val metrics = textPaint.fontMetrics
        val baseline = height / 2f - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(LABEL, width / 2f, baseline, textPaint)
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        // 按下、拖动时淡一点，给一点反馈。
        alpha = if (pressed) 0.72f else 1f
    }

    private companion object {
        const val LABEL = "HC"
        const val SIZE_DP = 48f
        const val TEXT_SIZE_SP = 15f

        /** 和首页标记一致的蓝色（Palette.On），略透明，压在什么画面上都看得见。 */
        const val FILL_COLOR = 0xDB2563EB.toInt()
        const val STROKE_COLOR = 0x66FFFFFF
    }
}