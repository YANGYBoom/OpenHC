package io.github.gcbond.openhc.settings

import android.content.Context
import androidx.core.content.edit
import io.github.gcbond.openhc.connection.DeviceInfo
import io.github.gcbond.openhc.connection.DisplayPlan
import io.github.gcbond.openhc.connection.VideoClarity

/**
 * 清晰度设置（单独一个 SharedPreferences 文件）。改动在下一次连接时生效，有线、无线都用。任意线程可读写。
 */
class ClarityPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * 没设置过时按屏幕选默认：14.6 英寸 2.5K 中控屏（如零跑 C10 的 2560×1440）默认「高」（12 Mbps，
     * 这种屏上标准码率压出来的画面会发虚）；其余默认「标准」（不声明码率）。
     */
    var clarity: VideoClarity
        get() {
            prefs.getString(KEY_CLARITY, null)?.let { return VideoClarity.parse(it) }
            val screen = DeviceInfo.screen(appContext)
            return if (DisplayPlan.isCar2kScreen(screen.width, screen.height)) VideoClarity.HIGH else VideoClarity.STANDARD
        }
        set(value) = prefs.edit { putString(KEY_CLARITY, value.key) }

    private companion object {
        const val FILE = "openhc-clarity"
        const val KEY_CLARITY = "clarity"
    }
}
