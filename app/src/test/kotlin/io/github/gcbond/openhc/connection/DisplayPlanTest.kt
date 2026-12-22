package io.github.gcbond.openhc.connection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 声明给手机的画布、DPI、帧率和关键帧间隔。 */
class DisplayPlanTest {

    private val screen = ScreenSpec(width = 1920, height = 1080, densityDpi = 240, autoFps = 55)

    @Test
    fun autoUsesTheWholeScreenAndItsRefreshRate() {
        val display = DisplayPlan.resolve(screen, ResolutionChoice.Auto, fpsSetting = 0)
        assertEquals(1920 to 1080, display.width to display.height)
        assertEquals(55, display.fps)
        assertEquals(240, display.dpi)
        assertEquals(1.5, display.density)
        assertEquals(110, display.gop, "默认就声明关键帧间隔：55fps 约 2 秒一个")
    }

    @Test
    fun resolutionShrinksTheCanvasKeepingAspectAndElementSize() {
        // 1920×1080、240 dpi 的屏：75% 画布 1440×810，DPI 跟着降到 180，元素在车机屏上的大小不变。
        val p75 = DisplayPlan.resolve(screen, ResolutionChoice.Auto, 0, resolutionPercent = 75)
        assertEquals(1440 to 810, p75.width to p75.height)
        assertEquals(180, p75.dpi)
        // 50%：960×540、120 dpi；再叠「界面大小」85%：102 dpi。
        val p50 = DisplayPlan.resolve(screen, ResolutionChoice.Auto, 0, uiScalePercent = 85, resolutionPercent = 50)
        assertEquals(960 to 540, p50.width to p50.height)
        assertEquals(102, p50.dpi)
        // 奇数边长向下取偶数；设置页显示的和声明的一致。
        val odd = screen.copy(width = 1920, height = 990)
        assertEquals(1440 to 742, DisplayPlan.canvasFor(odd, 75))
        val declared = DisplayPlan.resolve(odd, ResolutionChoice.Auto, 0, resolutionPercent = 75)
        assertEquals(1440 to 742, declared.width to declared.height)
        assertEquals(DisplayPlan.DEFAULT_RESOLUTION, DisplayPlan.RESOLUTION_CHOICES.first())
        // 2.5K 中控屏（如零跑 C10 的 2560×1440）才命中，1080p 和平板 2800×1980 不命中。
        kotlin.test.assertTrue(DisplayPlan.isCar2kScreen(2560, 1440))
        kotlin.test.assertTrue(DisplayPlan.isCar2kScreen(1440, 2560))
        kotlin.test.assertFalse(DisplayPlan.isCar2kScreen(1920, 1080))
        kotlin.test.assertFalse(DisplayPlan.isCar2kScreen(2800, 1980))
        assertFailsWith<IllegalArgumentException> { DisplayPlan.resolve(screen, ResolutionChoice.Auto, 0, resolutionPercent = 0) }
        assertFailsWith<IllegalArgumentException> { DisplayPlan.resolve(screen, ResolutionChoice.Auto, 0, resolutionPercent = 101) }
    }

    @Test
    fun uiScaleShrinksOnlyTheDeclaredDpi() {
        // 系统 240 dpi 的屏：85% 声明 204，画布、帧率不变。
        val smaller = DisplayPlan.resolve(screen, ResolutionChoice.Auto, fpsSetting = 0, uiScalePercent = 85)
        assertEquals(1920 to 1080, smaller.width to smaller.height)
        assertEquals(55, smaller.fps)
        assertEquals(204, smaller.dpi)
        assertEquals(204 / 160.0, smaller.density)
        assertEquals(156, DisplayPlan.resolve(screen, ResolutionChoice.Auto, 0, uiScalePercent = 65).dpi)
        // 和画布缩放叠加：1280x720 画布放大 1.5 倍显示，DPI 先除以 1.5 再乘 75%。
        assertEquals(120, DisplayPlan.resolve(screen, ResolutionChoice.Fixed(1280, 720), 0, uiScalePercent = 75).dpi)
        // 默认 100% 和原来一样。
        assertEquals(240, DisplayPlan.resolve(screen, ResolutionChoice.Auto, 0).dpi)
        assertEquals(DisplayPlan.DEFAULT_UI_SCALE, DisplayPlan.UI_SCALE_CHOICES.first())
        assertFailsWith<IllegalArgumentException> { DisplayPlan.resolve(screen, ResolutionChoice.Auto, 0, uiScalePercent = 0) }
        assertFailsWith<IllegalArgumentException> { DisplayPlan.resolve(screen, ResolutionChoice.Auto, 0, uiScalePercent = 120) }
    }

    @Test
    fun gopFollowsTheDeclaredFps() {
        assertEquals(60, DisplayPlan.resolve(screen, ResolutionChoice.Fixed(1280, 720), fpsSetting = 30).gop)
        assertEquals(120, DisplayPlan.resolve(screen, ResolutionChoice.Auto, fpsSetting = 60).gop)
    }

    @Test
    fun gopIsAboutTwoSecondsWithinTheAllowedRange() {
        assertEquals(120, DisplayPlan.keyFrameInterval(60))
        assertEquals(96, DisplayPlan.keyFrameInterval(48))
        assertEquals(30, DisplayPlan.keyFrameInterval(15), "正好在下限")
        assertEquals(30, DisplayPlan.keyFrameInterval(10), "不足下限按下限")
        assertEquals(30, DisplayPlan.keyFrameInterval(1))
        assertEquals(600, DisplayPlan.keyFrameInterval(300), "正好在上限")
        assertEquals(600, DisplayPlan.keyFrameInterval(500), "超出上限按上限")
        assertEquals(600, DisplayPlan.keyFrameInterval(Int.MAX_VALUE), "不会溢出")
        assertFailsWith<IllegalArgumentException> { DisplayPlan.keyFrameInterval(0) }
    }

    @Test
    fun smallerCanvasScalesTheDpiDown() {
        // 1280×720 显示在 1920×1080 的屏上放大 1.5 倍：DPI 缩小 1.5 倍，界面元素实际大小不变。
        val display = DisplayPlan.resolve(screen, ResolutionChoice.Fixed(1280, 720), fpsSetting = 30)
        assertEquals(1280 to 720, display.width to display.height)
        assertEquals(30, display.fps)
        assertEquals(160, display.dpi)
        assertEquals(1.0, display.density)
    }

    @Test
    fun differentAspectRatioUsesTheFittingScale() {
        // 1024×600 在 1920×1080 上按高放大 1.8 倍（按宽是 1.875 倍，装不下）。
        val display = DisplayPlan.resolve(screen, ResolutionChoice.Fixed(1024, 600), fpsSetting = 0)
        assertEquals(133, display.dpi)
    }

    @Test
    fun oddSizesAreRoundedDownToEven() {
        val odd = ScreenSpec(width = 1365, height = 767, densityDpi = 160, autoFps = 60)
        val display = DisplayPlan.resolve(odd, ResolutionChoice.Auto, fpsSetting = 0)
        assertEquals(1364 to 766, display.width to display.height)
    }

    @Test
    fun rejectsBrokenScreenSpecs() {
        assertFailsWith<IllegalArgumentException> {
            DisplayPlan.resolve(ScreenSpec(0, 1080, 160, 60), ResolutionChoice.Auto, 0)
        }
    }

    @Test
    fun resolutionSettingRoundTrips() {
        assertEquals(ResolutionChoice.Auto, ResolutionChoice.parse(null))
        assertEquals(ResolutionChoice.Auto, ResolutionChoice.parse(ResolutionChoice.Auto.toString()))
        for (preset in DisplayPlan.PRESETS) assertEquals(preset, ResolutionChoice.parse(preset.toString()))
        for (bad in listOf("", "1920", "1920x", "x1080", "0x1080", "-1x2", "axb", "1x2x3")) {
            assertEquals(ResolutionChoice.Auto, ResolutionChoice.parse(bad), bad)
        }
    }

    @Test
    fun measuredProjectionAreaBeatsTheWholeScreen() {
        // 车机把侧边留给系统：整屏 1920×1080，投屏视图只拿到 1680×1080，画布要按后者声明。
        val measured = ProjectionArea(width = 1680, height = 1080, fullScreen = true, screenWidth = 1920, screenHeight = 1080)
        val used = DisplayPlan.usableScreen(screen, fullScreen = true, navigationBarHeight = 0, window = null, measured = measured)
        assertEquals(1680 to 1080, used.width to used.height)
        assertEquals(240, used.densityDpi, "只换画布，DPI、帧率不变")
        assertEquals(55, used.autoFps)
    }

    @Test
    fun staleOrMismatchedProjectionAreaIsIgnored() {
        val measured = ProjectionArea(1680, 1080, true, 1920, 1080)
        fun widthHeight(area: ProjectionArea?) =
            DisplayPlan.usableScreen(screen, fullScreen = true, navigationBarHeight = 0, window = null, measured = area)
                .let { it.width to it.height }

        assertEquals(1920 to 1080, widthHeight(measured.copy(fullScreen = false)), "全屏设置变了")
        assertEquals(1920 to 1080, widthHeight(measured.copy(screenWidth = 1280, screenHeight = 720)), "整屏尺寸变了")
        assertEquals(1920 to 1080, widthHeight(measured.copy(width = 2560, height = 1440)), "比整屏还大说明量错了")
        assertEquals(1920 to 1080, widthHeight(measured.copy(width = 0)), "0 尺寸不能用")
        assertEquals(1920 to 1080, widthHeight(null), "还没量到")
    }

    @Test
    fun windowAreaIsUsedBeforeTheFirstProjection() {
        // 车机把侧边留给系统：整屏 1920×1080，Activity 窗口只有 1680×1080；连接前就能拿到。
        val window = WindowArea(1680, 1080, 1920, 1080)
        val used = DisplayPlan.usableScreen(screen, fullScreen = true, navigationBarHeight = 0, window = window, measured = null)
        assertEquals(1680 to 1080, used.width to used.height)
        assertEquals(240, used.densityDpi)
    }

    @Test
    fun measuredAreaBeatsTheWindowAndTheWindowBeatsTheScreen() {
        val window = WindowArea(1680, 1080, 1920, 1080)
        val measured = ProjectionArea(1720, 1080, true, 1920, 1080, window)
        val used = DisplayPlan.usableScreen(screen, fullScreen = true, navigationBarHeight = 0, window = window, measured = measured)
        assertEquals(1720 to 1080, used.width to used.height, "实测最准")
        // 窗口的整屏对不上（换屏）就作废，退回整屏。
        val staleWindow = WindowArea(1680, 1080, 1280, 720)
        assertEquals(
            1920 to 1080,
            DisplayPlan.usableScreen(screen, true, 0, window = staleWindow, measured = null).let { it.width to it.height },
        )
        // 窗口比整屏还大也是量错了。
        val tooBig = WindowArea(2560, 1440, 1920, 1080)
        assertEquals(
            1920 to 1080,
            DisplayPlan.usableScreen(screen, true, 0, window = tooBig, measured = null).let { it.width to it.height },
        )
    }

    @Test
    fun noMeasurementLeavesTheNavBarOutWhenNotFullScreen() {
        val used = DisplayPlan.usableScreen(screen, fullScreen = false, navigationBarHeight = 100, window = null, measured = null)
        assertEquals(1920 to 980, used.width to used.height, "不全屏又没量到：高度让出底部导航栏")
        // 实测过就按实测来，不再重复扣导航栏。
        val measured = ProjectionArea(1680, 980, false, 1920, 1080)
        val usedMeasured = DisplayPlan.usableScreen(screen, fullScreen = false, navigationBarHeight = 100, window = null, measured = measured)
        assertEquals(1680 to 980, usedMeasured.width to usedMeasured.height)
    }

    @Test
    fun windowAreaAlsoRespectsTheNavBarWhenNotFullScreen() {
        val window = WindowArea(1680, 1080, 1920, 1080)
        val used = DisplayPlan.usableScreen(screen, fullScreen = false, navigationBarHeight = 100, window = window, measured = null)
        assertEquals(1680 to 980, used.width to used.height, "窗口窄了，高度再让出导航栏")
    }

    @Test
    fun leavingSplitScreenInvalidatesTheMeasuredArea() {
        val half = WindowArea(960, 1080, 1920, 1080)
        val measured = ProjectionArea(960, 1080, true, 1920, 1080, half)
        assertEquals(measured, ProjectionArea.parse(measured.encode()))
        val full = half.copy(width = 1920)
        assertEquals(screen, DisplayPlan.usableScreen(screen, true, 0, full, measured))
    }

    @Test
    fun projectionAreaRoundTripsTheStoredText() {
        val area = ProjectionArea(1680, 1080, true, 1920, 1080)
        assertEquals(area, ProjectionArea.parse(area.encode()))
        assertEquals(ProjectionArea(1680, 980, false, 1920, 1080), ProjectionArea.parse(ProjectionArea(1680, 980, false, 1920, 1080).encode()))
        for (bad in listOf("", "1680", "1680,1080", "1680,1080,yes,1920,1080", "a,1080,true,1920,1080", "1680,1080,true,1920")) {
            assertNull(ProjectionArea.parse(bad), bad)
        }
    }

    @Test
    fun windowAreaRoundTripsTheStoredText() {
        val area = WindowArea(1680, 1080, 1920, 1080)
        assertEquals(area, WindowArea.parse(area.encode()))
        assertEquals(WindowArea(1920, 1080, 1920, 1080), WindowArea.parse(WindowArea(1920, 1080, 1920, 1080).encode()))
        for (bad in listOf("", "1680", "1680,1080", "1680,1080,1920", "a,1080,1920,1080")) {
            assertNull(WindowArea.parse(bad), bad)
        }
    }
}
