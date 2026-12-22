package io.github.gcbond.openhc.connection

import io.github.gcbond.openhc.core.session.DisplaySettings
import kotlin.math.max
import kotlin.math.roundToInt

/** 车机屏幕：实际像素（含状态栏、导航栏，投屏时全屏）、DPI，以及按刷新率算出的默认帧率。 */
data class ScreenSpec(val width: Int, val height: Int, val densityDpi: Int, val autoFps: Int)

/**
 * 投屏视图实测占的像素（沉浸式布局完成后的真实大小）。
 *
 * 有些车机把屏幕的一部分留给系统（侧边栏、常驻底栏等），应用窗口拿不到那一块，投屏视图比整块屏小。
 * 声明给手机的画布必须和投屏视图一致，手机才按它编码、画面不拉伸也不留黑边。
 *
 * [screenWidth]/[screenHeight] 是量到它时的整屏尺寸：整屏变了（换屏、改分辨率）旧值就不能再用。
 */
data class ProjectionArea(
    val width: Int,
    val height: Int,
    val fullScreen: Boolean,
    val screenWidth: Int,
    val screenHeight: Int,
    /** 测量时的窗口，分屏状态变化后旧测量作废。 */
    val window: WindowArea? = null,
) {
    /** 和当前整屏、这次连接的全屏设置都对得上才可用；比整屏还大说明量错了。 */
    fun isUsableFor(screen: ScreenSpec, fullScreen: Boolean): Boolean =
        width > 0 && height > 0 &&
            this.fullScreen == fullScreen &&
            screenWidth == screen.width && screenHeight == screen.height &&
            width <= screen.width && height <= screen.height

    /** 存设置用，例如 `1680,1080,true,1920,1080`；和界面文字无关，不能改。 */
    fun encode(): String = "$width,$height,$fullScreen,$screenWidth,$screenHeight" +
        (window?.let { ",${it.encode()}" } ?: "")

    companion object {
        /** 解析 [encode] 的结果；认不出来返回 null。 */
        fun parse(text: String?): ProjectionArea? {
            if (text == null) return null
            val parts = text.split(',')
            if (parts.size != 5 && parts.size != 9) return null
            val window = if (parts.size == 9) WindowArea.parse(parts.drop(5).joinToString(",")) ?: return null else null
            val w = parts[0].toIntOrNull()
            val h = parts[1].toIntOrNull()
            val full = parts[2].toBooleanStrictOrNull()
            val sw = parts[3].toIntOrNull()
            val sh = parts[4].toIntOrNull()
            if (w == null || h == null || full == null || sw == null || sh == null) return null
            return ProjectionArea(w, h, full, sw, sh, window)
        }
    }
}

/**
 * Activity 窗口的实际像素（`WindowManager.getCurrentWindowMetrics().bounds`）：沉浸式投屏时投屏视图就是这块窗口；
 * 平时首页、设置页的内容区只是按系统栏让了位置，窗口本身一样大。车机把屏幕的一部分留给系统（侧边栏等）时，
 * 这块窗口比整屏小。
 *
 * 它在连接前就能量到（安卓 11 起直接用窗口大小的接口，更老的系统由「内容区 + 系统栏」反推），所以第一次连接
 * 也能按正确的大小声明。[screenWidth]/[screenHeight] 是量到它时的整屏尺寸：整屏变了旧值就不能再用。
 */
data class WindowArea(val width: Int, val height: Int, val screenWidth: Int, val screenHeight: Int) {
    /** 和当前整屏对得上才可用；比整屏还大说明量错了。 */
    fun isUsableFor(screen: ScreenSpec): Boolean =
        width > 0 && height > 0 &&
            screenWidth == screen.width && screenHeight == screen.height &&
            width <= screen.width && height <= screen.height

    /** 存设置用，例如 `1680,1080,1920,1080`；和界面文字无关，不能改。 */
    fun encode(): String = "$width,$height,$screenWidth,$screenHeight"

    companion object {
        /** 解析 [encode] 的结果；认不出来返回 null。 */
        fun parse(text: String?): WindowArea? {
            if (text == null) return null
            val parts = text.split(',')
            if (parts.size != 4) return null
            val w = parts[0].toIntOrNull()
            val h = parts[1].toIntOrNull()
            val sw = parts[2].toIntOrNull()
            val sh = parts[3].toIntOrNull()
            if (w == null || h == null || sw == null || sh == null) return null
            return WindowArea(w, h, sw, sh)
        }
    }
}

/** 设置里的分辨率选项。 */
sealed class ResolutionChoice {
    /** 按屏幕实际尺寸。 */
    object Auto : ResolutionChoice() {
        override fun toString() = AUTO_TEXT
    }

    data class Fixed(val width: Int, val height: Int) : ResolutionChoice() {
        init {
            require(width > 0 && height > 0) { "分辨率必须是正数" }
        }

        override fun toString() = "${width}x$height"
    }

    companion object {
        const val AUTO_TEXT = "auto"

        /** 解析设置里存的文本（`auto` 或 `宽x高`）；认不出来按自动。 */
        fun parse(text: String?): ResolutionChoice {
            if (text == null || text == AUTO_TEXT) return Auto
            val parts = text.split('x')
            if (parts.size != 2) return Auto
            val w = parts[0].toIntOrNull()
            val h = parts[1].toIntOrNull()
            if (w == null || h == null || w <= 0 || h <= 0) return Auto
            return Fixed(w, h)
        }
    }
}

/**
 * 声明给手机的画布怎么定。纯逻辑。
 *
 * - 画布：自动时优先取投屏视图实测的区域或 Activity 窗口大小（车机可能把屏幕的一部分留给系统，应用窗口比整屏小），
 *   都拿不到才取整屏，再按设置里的「分辨率」百分比等比缩小（宽高比不变，
 *   车机显示时放大铺满，触摸坐标按同样比例换回去）；宽高向下取偶数（H.264 按宏块编码，奇数边长没意义）。
 * - DPI：按屏幕 DPI 声明；画布比屏幕小时，车机显示时会把画面放大，DPI 按同样比例缩小，手机界面上的元素在车机屏上
 *   的实际大小就不变。再乘以设置里的「界面大小」百分比：有的车机为了好点按把系统 DPI 设得偏高，大屏上手机界面
 *   显得很大，声明的 DPI 调小后手机按更小的缩放排版，同一屏放得下更多内容；画布和码率不变。缩放比例（density）= DPI / 160。
 * - 帧率：自动时按屏幕刷新率（见 platform 的 FrameRatePolicy），否则用设置的值。
 * - 关键帧间隔（GOP）：一律声明，约 [KEY_FRAME_SECONDS] 秒一个关键帧，见 [keyFrameInterval]。
 */
object DisplayPlan {
    /** 设置页列出的固定分辨率（常见车机屏）。 */
    val PRESETS: List<ResolutionChoice.Fixed> = listOf(
        ResolutionChoice.Fixed(1920, 1080),
        ResolutionChoice.Fixed(1280, 720),
        ResolutionChoice.Fixed(1024, 600),
    )

    /** 设置页列出的固定帧率；0 表示自动。 */
    val FPS_CHOICES: List<Int> = listOf(30, 60)

    /** 设置页列出的「界面大小」（声明 DPI 的百分比），第一个是默认。 */
    val UI_SCALE_CHOICES: List<Int> = listOf(100, 85, 75, 65)

    const val DEFAULT_UI_SCALE = 100

    /** 设置页列出的「分辨率」（屏幕实际尺寸的百分比，等比缩小），第一个是默认。 */
    val RESOLUTION_CHOICES: List<Int> = listOf(100, 75, 50)

    const val DEFAULT_RESOLUTION = 100

    /** 屏幕像素总数达到这个数（2K 以上，如 2800×1980）算高分辨率大屏，默认分辨率降到 75%。 */
    const val LARGE_SCREEN_PIXELS: Long = 3_200_000

    /**
     * 没设置过「分辨率」时按屏幕选的默认档：大屏默认 75%，其余 100%。
     * 实测 2800×1980@60 时手机侧编码跟不上（只送出约 46 帧），降到 75%（2100×1484）能稳定在 57～60 帧。
     */
    fun defaultResolutionPercent(width: Int, height: Int): Int =
        if (width.toLong() * height >= LARGE_SCREEN_PIXELS) 75 else DEFAULT_RESOLUTION

    private const val BASE_DPI = 160.0
    private const val MIN_DPI = 60

    /** 大约几秒一个关键帧。 */
    const val KEY_FRAME_SECONDS = 2

    /** 协议允许声明的关键帧间隔（帧数）。 */
    const val MIN_GOP = 30
    const val MAX_GOP = 600

    /**
     * [uiScalePercent]：界面大小，见 [UI_SCALE_CHOICES]；只能缩小（1～100）。
     * [resolutionPercent]：分辨率，见 [RESOLUTION_CHOICES]；只在 [ResolutionChoice.Auto] 时起作用，按屏幕尺寸等比缩小（1～100）。
     */
    fun resolve(
        screen: ScreenSpec,
        resolution: ResolutionChoice,
        fpsSetting: Int,
        uiScalePercent: Int = DEFAULT_UI_SCALE,
        resolutionPercent: Int = DEFAULT_RESOLUTION,
    ): DisplaySettings {
        require(screen.width > 0 && screen.height > 0 && screen.densityDpi > 0 && screen.autoFps > 0) { "屏幕参数非法: $screen" }
        require(uiScalePercent in 1..100) { "界面大小只能是 1～100%: $uiScalePercent" }
        require(resolutionPercent in 1..100) { "分辨率只能是 1～100%: $resolutionPercent" }
        val (rawW, rawH) = when (resolution) {
            ResolutionChoice.Auto -> scaled(screen.width, resolutionPercent) to scaled(screen.height, resolutionPercent)
            is ResolutionChoice.Fixed -> resolution.width to resolution.height
        }
        val width = even(rawW)
        val height = even(rawH)
        // 车机把画面等比放大到屏幕上的倍数。
        val displayScale = minOf(screen.width.toDouble() / width, screen.height.toDouble() / height)
        val dpi = max(MIN_DPI, (screen.densityDpi / displayScale * uiScalePercent / 100.0).roundToInt())
        val fps = if (fpsSetting > 0) fpsSetting else screen.autoFps
        return DisplaySettings(
            width = width,
            height = height,
            fps = fps,
            dpi = dpi,
            density = dpi / BASE_DPI,
            gop = keyFrameInterval(fps),
        )
    }

    /** 设置页显示用：这块屏幕按 [resolutionPercent] 缩小后声明的画布宽、高。 */
    fun canvasFor(screen: ScreenSpec, resolutionPercent: Int): Pair<Int, Int> =
        even(scaled(screen.width, resolutionPercent)) to even(scaled(screen.height, resolutionPercent))

    private fun scaled(length: Int, percent: Int): Int = (length.toLong() * percent / 100).toInt().coerceAtLeast(2)

    /**
     * 声明用的屏幕参数，按可信度依次取：
     * 1. 实测的投屏区域 [measured]（沉浸式布局后的真实像素，最准；没量到时为空）；
     * 2. Activity 窗口 [window]（连接前就能拿到，沉浸式时投屏视图就是这块窗口）；
     * 3. 整块屏。
     * 后两者在「全屏显示」关时再让出底部导航栏 [navigationBarHeight] 像素。整屏变了（换屏、改分辨率）旧值作废。
     */
    fun usableScreen(
        screen: ScreenSpec,
        fullScreen: Boolean,
        navigationBarHeight: Int,
        window: WindowArea?,
        measured: ProjectionArea?,
    ): ScreenSpec {
        measured?.takeIf { it.window == window && it.isUsableFor(screen, fullScreen) }?.let {
            return screen.copy(width = it.width, height = it.height)
        }
        val usable = window?.takeIf { it.isUsableFor(screen) }
            ?.let { screen.copy(width = it.width, height = it.height) }
            ?: screen
        if (fullScreen) return usable
        val height = (usable.height - navigationBarHeight).coerceAtLeast(1) and 1.inv()
        return usable.copy(height = height)
    }

    /**
     * 声明给手机的关键帧间隔（帧数）：帧率 × [KEY_FRAME_SECONDS]，限制在 [MIN_GOP]～[MAX_GOP]。
     *
     * 车机这边丢了帧、换了解码器，都要等到下一个关键帧才能接着解，协议里又没有「请马上发关键帧」的消息；
     * 不声明时手机可能很久才发一个，期间画面一直出不来。声明了手机会照做，最坏也只等这么久。
     * 也不宜太密：关键帧比普通帧大好几倍，太密费码率。
     */
    fun keyFrameInterval(fps: Int): Int {
        require(fps > 0) { "帧率必须是正数" }
        return (fps.toLong() * KEY_FRAME_SECONDS).coerceIn(MIN_GOP.toLong(), MAX_GOP.toLong()).toInt()
    }

    private fun even(value: Int): Int = max(2, value and 1.inv())
}
