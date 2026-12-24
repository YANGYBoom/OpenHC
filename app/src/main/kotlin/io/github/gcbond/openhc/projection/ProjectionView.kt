package io.github.gcbond.openhc.projection

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewConfiguration
import android.view.Window
import android.widget.FrameLayout
import io.github.gcbond.openhc.connection.DisplayArea
import io.github.gcbond.openhc.core.hisight.HiSightInput
import io.github.gcbond.openhc.platform.media.DisplayRefreshRate
import io.github.gcbond.openhc.platform.media.TouchMapper
import io.github.gcbond.openhc.platform.media.VideoDecoder
import io.github.gcbond.openhc.platform.media.VideoViewport
import io.github.gcbond.openhc.platform.media.onMotionEvent
import io.github.gcbond.openhc.settings.AppSettings
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 投屏视图：按视频宽高比显示解码出来的手机画面（居中、黑边），把触摸换算成发给手机的 [HiSightInput]。
 * 显示期间保持屏幕常亮，挂到窗口上时（[immersive] 为 true）藏起状态栏和底部导航栏。
 *
 * 画面用 [SurfaceView] 显示，不用 TextureView：
 * - 解码器的输出直接作为独立图层交给系统合成，不经过本应用的界面绘制，少一次 GPU 拷贝、少一到两帧延迟，
 *   界面线程卡顿也不影响画面；
 * - [VideoDecoder] 按屏幕刷新的节拍送显（同一次刷新最多一帧新画面），时间戳总在过去，帧不会在合成器里越积越多；
 *   节拍按视图所在屏幕的刷新时序算，Surface 交给解码器时一并给它（[DisplayRefreshRate.timingOf]）；
 * - 性能弱的车机上更省电、更不容易掉帧。
 * 代价是 Surface 在切后台时会被销毁，[VideoDecoder] 为此会把输出临时切到占位 Surface、继续解码，回来时再切回。
 *
 * 用法：
 * ```
 * view.attachDecoder(decoder)                 // Surface 变化时同步交给解码器
 * view.onInput = { input -> 发给手机 }         // 主线程回调
 * // 解码器的 onVideoSizeChanged 里：
 * view.setVideoSize(width, height)            // 任意线程
 * ```
 */
class ProjectionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    /** 输出 Surface 的接收方，在界面线程上同步回调。传 null 时必须在返回前停止往原来的 Surface 上画。 */
    fun interface SurfaceListener {
        fun onSurfaceChanged(surface: Surface?)
    }

    /** 换算好的触摸事件，在主线程上依次回调；没设置时触摸照常跟踪但不发出。 */
    var onInput: ((HiSightInput) -> Unit)? = null

    /**
     * 浮在画面上的 OpenHC 设置入口（[SettingsBadgeView]，可拖动，位置记在 [AppSettings.floatingBadgeX] /
     * [floatingBadgeY]）被点了。为 null 时不显示这个入口。入口自己消费掉触摸，不会转给手机。
     */
    var onSettingsClick: (() -> Unit)? = null
        set(value) {
            if (field == value) return
            field = value
            settingsBadge.visibility = if (value == null) GONE else VISIBLE
        }

    /** 挂到窗口上时是否藏起状态栏和导航栏（离开窗口时恢复）。 */
    var immersive: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (!isAttachedToWindow) return
            if (value) hideSystemBars() else restoreSystemBars()
        }

    private val surfaceView = SurfaceView(context)
    private val touchMapper = TouchMapper(edgeSlopPx = EDGE_SLOP_DP * resources.displayMetrics.density)
    private val settingsBadge = SettingsBadgeView(context)
    private val settings = AppSettings(context)
    private val badgeMarginPx = BADGE_MARGIN_DP * resources.displayMetrics.density
    private val badgeTouchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    /** 设置入口的位置比例（0~1）；NaN 表示还没从设置里读出来。 */
    private var badgeFractionX = Float.NaN
    private var badgeFractionY = Float.NaN
    private var badgeDownRawX = 0f
    private var badgeDownRawY = 0f
    private var badgeStartX = 0f
    private var badgeStartY = 0f
    private var badgeDragging = false
    private var surface: Surface? = null
    private var surfaceListener: SurfaceListener? = null
    private var attachedDecoder: VideoDecoder? = null
    private var videoWidth = 0
    private var videoHeight = 0
    private var lastScaleKey: String? = null
    private var barsHidden = false

    init {
        setBackgroundColor(Color.BLACK)
        keepScreenOn = true
        addView(surfaceView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        badgeFractionX = settings.floatingBadgeX
        badgeFractionY = settings.floatingBadgeY
        settingsBadge.visibility = GONE
        settingsBadge.setOnClickListener { onSettingsClick?.invoke() }
        settingsBadge.setOnTouchListener { _, event -> onBadgeTouch(event) }
        addView(settingsBadge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = updateSurface(holder.surface)

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                updateSurface(holder.surface)

            override fun surfaceDestroyed(holder: SurfaceHolder) = updateSurface(null)
        })
    }

    /** 把画面交给 [decoder]（null 解绑）。换解码器时旧的先收到 null。主线程调用，重复传同一个解码器没有影响。 */
    fun attachDecoder(decoder: VideoDecoder?) {
        if (decoder === attachedDecoder) return
        replaceSurfaceListener(
            decoder?.let { d ->
                SurfaceListener { s ->
                    // 有 Surface 时视图一定挂在窗口上，拿得到所在的屏幕。
                    if (s != null) d.setDisplayTiming(DisplayRefreshRate.timingOf(display))
                    d.setSurface(s)
                }
            },
        )
        attachedDecoder = decoder
    }

    /** 不用 [VideoDecoder] 时自己接收 Surface。主线程调用。 */
    fun setSurfaceListener(listener: SurfaceListener?) {
        attachedDecoder = null
        replaceSurfaceListener(listener)
    }

    /** 视频画面尺寸（解码器 onVideoSizeChanged 给的），决定显示比例和触摸换算；0 表示还不知道。任意线程。 */
    fun setVideoSize(width: Int, height: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post { setVideoSize(width, height) }
            return
        }
        if (width == videoWidth && height == videoHeight) return
        videoWidth = width
        videoHeight = height
        requestLayout()
    }

    /**
     * 只清本地的触摸状态，不再发任何事件。发送端报告触摸状态对不上（sendInput 抛 IllegalStateException，
     * 一般是回控连接就绪前的输入被静默丢弃了）时调用：这时补发抬起也会被拒。还按着的手指忽略到抬起为止，
     * 下一次按下重新开始。主线程调用。
     */
    fun resetTouches() {
        touchMapper.reset()
    }

    /** 失焦、离开窗口：手机上按着的一组按上次的位置抬起，免得手机那边一直按着。 */
    private fun releaseTouches() {
        deliver(touchMapper.cancel())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val viewport = viewportFor(measuredWidth, measuredHeight) ?: return
        surfaceView.measure(
            MeasureSpec.makeMeasureSpec(viewport.width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(viewport.height, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // 显示画面的 Surface 摆在等比缩放后的矩形里，触摸按同一个矩形换算。
        val viewport = viewportFor(right - left, bottom - top)
        if (viewport != null) {
            val rect = surfaceRect(viewport, right - left, bottom - top)
            surfaceView.layout(rect.left, rect.top, rect.right, rect.bottom)
            logScale(viewport, right - left, bottom - top)
        }
        deliver(touchMapper.setViewport(viewport))
        placeBadge()
    }

    /**
     * 视图实际占的像素就是车机能给投屏的区域：车机若把屏幕的一部分留给系统（侧边栏等），这里会比整块屏小。
     * 记下来给下次连接声明画布用（[DisplayArea.onProjectionArea]）；和本次声明的画布对不上时打日志，
     * 说明这次手机按更宽的画布编码，画面放进这个视图会留黑边。
     */
    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width <= 0 || height <= 0) return
        // 圆标大小按这块区域的短边算（车机 density 偏低时只靠 dp 会小得看不见），面积变了重新量。
        settingsBadge.useSize(settingsBadge.sizeFor(minOf(width, height)))
        DisplayArea.onProjectionArea(context, width, height, fullScreen)
        val declaredWidth = DisplayArea.declaredWidth
        val declaredHeight = DisplayArea.declaredHeight
        Log.i(
            TAG,
            "投屏区域 ${width}x$height，本次声明画布 ${declaredWidth}x$declaredHeight" +
                if (declaredWidth > 0 && (width != declaredWidth || height != declaredHeight)) "（不一致：按实测区域声明要下次连接才生效）" else "",
        )
    }

    // 触摸原样转给手机，本地没有点击动作，无障碍的 performClick 没有意义。
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // 整组手势改成不缓冲下发：触摸采样一到就送过来，不攒到屏幕刷新节拍再重采样，拖动更跟手。
            requestUnbufferedDispatch(event)
        }
        deliver(touchMapper.onMotionEvent(event))
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 沉浸式布局开始前先置位：之后窗口的重新布局都按「投屏页在显示」处理，不再反推窗口大小。
        DisplayArea.projectionVisible = true
        if (immersive) hideSystemBars()
    }

    override fun onDetachedFromWindow() {
        releaseTouches()
        restoreSystemBars()
        DisplayArea.projectionVisible = false
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            // 弹框、下拉通知栏之后系统可能把栏放出来，拿回焦点时再藏一次。
            if (immersive) hideSystemBars()
        } else {
            releaseTouches()
        }
    }

    private fun updateSurface(newSurface: Surface?) {
        // SurfaceView 重建时给的是同一个 Surface 对象，中间一定先经过销毁（null），所以按引用比较就够了。
        if (newSurface === surface) return
        surface = newSurface
        surfaceListener?.onSurfaceChanged(newSurface)
    }

    private fun replaceSurfaceListener(listener: SurfaceListener?) {
        if (listener === surfaceListener) return
        surfaceListener?.onSurfaceChanged(null)
        surfaceListener = listener
        surface?.let { listener?.onSurfaceChanged(it) }
    }

    /**
     * Surface 要摆的矩形。画面尺寸和视图尺寸只差几个像素时（视图比画布小一两像素、或反过来），按**画面原尺寸**居中摆，
     * 让解码输出 1:1 上屏；否则那 0.998 倍的非整数缩放会让整屏的字都发虚。差出来的那一两像素落在屏幕边上看不出。
     */
    private fun surfaceRect(viewport: VideoViewport, viewWidth: Int, viewHeight: Int): Rect {
        val near = abs(viewport.width - videoWidth) <= ALMOST_SAME_PX && abs(viewport.height - videoHeight) <= ALMOST_SAME_PX
        if (!near) return Rect(viewport.left, viewport.top, viewport.right, viewport.bottom)
        val left = (viewWidth - videoWidth) / 2
        val top = (viewHeight - videoHeight) / 2
        return Rect(left, top, left + videoWidth, top + videoHeight)
    }

    /** 画面被缩放时记一条：拿到车机上的日志就能一眼看出是「声明画布和实际编码尺寸对不上」还是「车机把窗口缩小了」。 */
    private fun logScale(viewport: VideoViewport, viewWidth: Int, viewHeight: Int) {
        val key = "${videoWidth}x$videoHeight@${viewWidth}x$viewHeight"
        if (key == lastScaleKey) return
        lastScaleKey = key
        val ratio = viewport.width.toFloat() / videoWidth
        val describe = when {
            ratio > 1.001f -> "，画面被放大 ${"%.2f".format(ratio)} 倍（分辨率低于屏幕，字会发虚；把分辨率调到 100% 才 1:1）"
            ratio < 0.999f -> "，画面被缩小 ${"%.2f".format(1 / ratio)} 倍（分辨率高于屏幕，多余像素没用上）"
            else -> "，1:1 不缩放"
        }
        Log.i(
            TAG,
            "画面 ${videoWidth}x$videoHeight 放进 ${viewWidth}x$viewHeight 的视图：显示区 ${viewport.width}x${viewport.height}$describe",
        )
    }

    private fun viewportFor(width: Int, height: Int): VideoViewport? =
        if (width > 0 && height > 0 && videoWidth > 0 && videoHeight > 0) {
            VideoViewport(width, height, videoWidth, videoHeight)
        } else {
            null
        }

    private fun deliver(touches: List<HiSightInput.Touch>) {
        val listener = onInput ?: return
        for (touch in touches) listener(touch)
    }

    // ---------------------------------------------------------------- 设置入口（可拖动）

    private fun badgeMinX(): Float = badgeMarginPx
    private fun badgeMaxX(): Float = maxOf(badgeMarginPx, width - settingsBadge.width - badgeMarginPx)
    private fun badgeMinY(): Float = badgeMarginPx
    private fun badgeMaxY(): Float = maxOf(badgeMarginPx, height - settingsBadge.height - badgeMarginPx)

    /** 按记下的比例摆到当前视图里（首次布局、旋转、视频尺寸变化后都会重新摆）。 */
    private fun placeBadge() {
        if (settingsBadge.width <= 0 || settingsBadge.height <= 0 || width <= 0 || height <= 0) return
        settingsBadge.x = badgeMinX() + badgeFractionX * (badgeMaxX() - badgeMinX())
        settingsBadge.y = badgeMinY() + badgeFractionY * (badgeMaxY() - badgeMinY())
    }

    /** 把入口当前位置换算回比例；[save] 为 true 时同时写进设置，下次连接、重启后还在原处。 */
    private fun rememberBadgePosition(save: Boolean) {
        val spanX = badgeMaxX() - badgeMinX()
        val spanY = badgeMaxY() - badgeMinY()
        badgeFractionX = if (spanX > 0f) ((settingsBadge.x - badgeMinX()) / spanX).coerceIn(0f, 1f) else 1f
        badgeFractionY = if (spanY > 0f) ((settingsBadge.y - badgeMinY()) / spanY).coerceIn(0f, 1f) else 1f
        if (save) {
            settings.floatingBadgeX = badgeFractionX
            settings.floatingBadgeY = badgeFractionY
        }
    }

    // 入口的触摸：移动不超过触摸阈值算点击（performClick → onSettingsClick），超过后改为拖动，
    // 只挪自己的位置、钳在视图内，不送给手机。全程消费掉，不会漏给底下的投屏画面。
    @SuppressLint("ClickableViewAccessibility")
    private fun onBadgeTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                badgeDownRawX = event.rawX
                badgeDownRawY = event.rawY
                badgeStartX = settingsBadge.x
                badgeStartY = settingsBadge.y
                badgeDragging = false
                settingsBadge.isPressed = true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - badgeDownRawX
                val dy = event.rawY - badgeDownRawY
                if (!badgeDragging && hypot(dx, dy) > badgeTouchSlop) {
                    badgeDragging = true
                    settingsBadge.isPressed = false
                }
                if (badgeDragging) {
                    settingsBadge.x = (badgeStartX + dx).coerceIn(badgeMinX(), badgeMaxX())
                    settingsBadge.y = (badgeStartY + dy).coerceIn(badgeMinY(), badgeMaxY())
                    rememberBadgePosition(save = false)
                }
            }
            MotionEvent.ACTION_UP -> {
                settingsBadge.isPressed = false
                if (badgeDragging) rememberBadgePosition(save = true) else settingsBadge.performClick()
                badgeDragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                settingsBadge.isPressed = false
                if (badgeDragging) rememberBadgePosition(save = true)
                badgeDragging = false
            }
        }
        return true
    }

    /** 「全屏显示」：false 时只藏状态栏、保留底部导航栏（见 [SystemBars.hide]）。在 [immersive] 之前设。 */
    var fullScreen: Boolean = true

    private fun hideSystemBars() {
        val window = hostWindow() ?: return
        SystemBars.hide(window, this, fullScreen)
        barsHidden = true
    }

    private fun restoreSystemBars() {
        if (!barsHidden) return
        barsHidden = false
        hostWindow()?.let { SystemBars.show(it, this) }
    }

    /** 所在 Activity 的窗口；不在 Activity 里（例如副屏 Presentation）时不处理系统栏。 */
    private fun hostWindow(): Window? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current.window
            current = current.baseContext
        }
        return null
    }

    private companion object {
        const val TAG = "OpenHC-Projection"

        /** 按下点在黑边里、离画面边缘不超过这个距离时仍然接受（钳到边缘），方便从边缘滑入的手势。 */
        const val EDGE_SLOP_DP = 24f

        /** 画面和视图差这么几个像素以内时，按画面原尺寸 1:1 摆放，不做那 0.99 倍的插值缩放。 */
        const val ALMOST_SAME_PX = 8

        /** 设置入口离视图边缘（或拖动后贴边）的最小距离。 */
        const val BADGE_MARGIN_DP = 14f
    }
}
