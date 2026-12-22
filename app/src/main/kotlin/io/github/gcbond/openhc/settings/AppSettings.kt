package io.github.gcbond.openhc.settings

import android.content.Context
import androidx.core.content.edit
import io.github.gcbond.openhc.connection.BluetoothAddressPolicy
import io.github.gcbond.openhc.connection.BluetoothSource
import io.github.gcbond.openhc.connection.DeviceInfo
import io.github.gcbond.openhc.connection.DisplayPlan
import java.security.SecureRandom

/**
 * 应用设置（SharedPreferences）。连接相关的几项在下一次连接开始时读。任意线程可读写。
 */
class AppSettings(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 声明给手机的帧率；0 表示按屏幕刷新率。 */
    var fps: Int
        get() = prefs.getInt(KEY_FPS, 0).coerceAtLeast(0)
        set(value) = prefs.edit { putInt(KEY_FPS, value.coerceAtLeast(0)) }

    /** 「界面大小」：声明给手机的 DPI 按这个百分比缩小，只认设置页列出的档位，别的值按默认。下次连接生效。 */
    var uiScalePercent: Int
        get() = prefs.getInt(KEY_UI_SCALE, DisplayPlan.DEFAULT_UI_SCALE).takeIf { it in DisplayPlan.UI_SCALE_CHOICES }
            ?: DisplayPlan.DEFAULT_UI_SCALE
        set(value) = prefs.edit { putInt(KEY_UI_SCALE, value) }

    /** 用户手填的车机蓝牙地址（原样保存，用的时候再校验）；没填为 null。 */
    /**
     * 「分辨率」：屏幕实际尺寸的百分比（见 [DisplayPlan.RESOLUTION_CHOICES]）。没设置过时按屏幕选
     * （[DisplayPlan.defaultResolutionPercent]：2K 以上大屏默认 75%，其余 100%）。下次连接生效。
     */
    var resolutionPercent: Int
        get() {
            val screen = DeviceInfo.screen(appContext)
            val fallback = DisplayPlan.defaultResolutionPercent(screen.width, screen.height)
            return prefs.getInt(KEY_RESOLUTION, fallback).takeIf { it in DisplayPlan.RESOLUTION_CHOICES } ?: fallback
        }
        set(value) = prefs.edit { putInt(KEY_RESOLUTION, value) }

    /**
     * 有线用的本机固定蓝牙地址（系统里读不到、也没手填时用，见 [BluetoothSource.GENERATED]）：第一次要用时生成并存下，
     * 之后一直不变。
     */
    @Synchronized
    fun generatedBluetoothAddress(): String {
        BluetoothAddressPolicy.normalize(prefs.getString(KEY_GENERATED_BT, null))?.let { return it }
        val generated = BluetoothAddressPolicy.generate(ByteArray(6).also { SecureRandom().nextBytes(it) })
        prefs.edit(commit = true) { putString(KEY_GENERATED_BT, generated) }
        return generated
    }

    var manualBluetoothAddress: String?
        get() = prefs.getString(KEY_MANUAL_BT, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit {
            if (value.isNullOrBlank()) remove(KEY_MANUAL_BT) else putString(KEY_MANUAL_BT, value.trim())
        }

    /**
     * 应用被「设备接入」拉起过：用户在系统框里同意过用本应用打开手机（勾了「默认」之后系统会自动授权）。
     * 这之后（「插线时不再弹窗」开着时）有线会话先等一会儿看系统会不会自动授权，再自己弹授权框，免掉一个多余的框。
     */
    var usbAttachAccepted: Boolean
        get() = prefs.getBoolean(KEY_USB_ATTACH_ACCEPTED, false)
        set(value) = prefs.edit { putBoolean(KEY_USB_ATTACH_ACCEPTED, value) }

    /**
     * 「全屏显示」：开（默认）时投屏藏起状态栏和底部导航栏、铺满整屏；关时保留底部导航栏，画面让出它的位置，
     * 声明给手机的尺寸也随之变小。下次连接生效。
     */
    var fullScreen: Boolean
        get() = prefs.getBoolean(KEY_FULL_SCREEN, true)
        set(value) = prefs.edit { putBoolean(KEY_FULL_SCREEN, value) }

    /** 界面用深色（默认）还是浅色：页面顶上的太阳 / 月亮切换。 */
    var darkTheme: Boolean
        get() = prefs.getBoolean(KEY_DARK_THEME, true)
        set(value) = prefs.edit { putBoolean(KEY_DARK_THEME, value) }

    /** 安卓 13 起的通知权限问过一次了（拒绝了也不再追问）。 */
    var notificationPermissionAsked: Boolean
        get() = prefs.getBoolean(KEY_NOTIFICATION_ASKED, false)
        set(value) = prefs.edit { putBoolean(KEY_NOTIFICATION_ASKED, value) }

    /**
     * 投屏视图实测占的像素，存成 `宽,高,全屏,整屏宽,整屏高`（见 DisplayArea.onProjectionArea）；没量到为 null。
     * 车机把屏幕的一部分留给系统时，声明画布要按这个尺寸，不能按整块屏。
     */
    var projectionArea: String?
        get() = prefs.getString(KEY_PROJECTION_AREA, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit {
            if (value.isNullOrBlank()) remove(KEY_PROJECTION_AREA) else putString(KEY_PROJECTION_AREA, value)
        }

    /**
     * Activity 窗口的实际像素，存成 `宽,高,整屏宽,整屏高`（见 DisplayArea.onWindowArea）；没量到为 null。
     * 连接前就能拿到，第一次连接按它声明就对了；投屏视图的实测值更准，会盖过它。
     */
    var windowArea: String?
        get() = prefs.getString(KEY_WINDOW_AREA, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit {
            if (value.isNullOrBlank()) remove(KEY_WINDOW_AREA) else putString(KEY_WINDOW_AREA, value)
        }

    /**
     * 投屏画面上 OpenHC 设置入口（「HC」圆标）的位置，按它在视图内可移动范围的比例存（0~1：x、y 都是 0 在左上，
     * 1 在右下），默认右下角。换屏幕尺寸后按比例还原。
     */
    var floatingBadgeX: Float
        get() = prefs.getFloat(KEY_BADGE_X, 1f).coerceIn(0f, 1f)
        set(value) = prefs.edit { putFloat(KEY_BADGE_X, value.coerceIn(0f, 1f)) }

    var floatingBadgeY: Float
        get() = prefs.getFloat(KEY_BADGE_Y, 1f).coerceIn(0f, 1f)
        set(value) = prefs.edit { putFloat(KEY_BADGE_Y, value.coerceIn(0f, 1f)) }

    private companion object {
        const val FILE = "openhc-settings"
        const val KEY_FPS = "fps"
        const val KEY_UI_SCALE = "ui_scale_percent"
        const val KEY_RESOLUTION = "resolution_percent"
        const val KEY_MANUAL_BT = "manual_bluetooth_address"
        const val KEY_GENERATED_BT = "generated_bluetooth_address"
        const val KEY_USB_ATTACH_ACCEPTED = "usb_attach_accepted"
        const val KEY_NOTIFICATION_ASKED = "notification_permission_asked"
        const val KEY_FULL_SCREEN = "full_screen"
        const val KEY_DARK_THEME = "dark_theme"
        const val KEY_PROJECTION_AREA = "projection_area"
        const val KEY_WINDOW_AREA = "window_area"
        const val KEY_BADGE_X = "floating_badge_x"
        const val KEY_BADGE_Y = "floating_badge_y"
    }
}
