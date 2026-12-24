package io.github.gcbond.openhc.diagnostics

import android.content.Context
import androidx.core.content.edit

/**
 * 「连接后自动导出诊断日志」的设置（单独一个 SharedPreferences 文件）。开关切换立即生效，下一次连接开始起作用。
 * 任意线程可读写。
 */
class DiagnosticsPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * 连接成功、画面出来后自动导出一份诊断日志（默认关）：导出完弹一条通知，点通知把文件发到邮箱等应用。
     * 用户反馈"导航卡""画面糊"这类问题时，不用再教他手动去设置里点导出。
     */
    var autoExportOnConnect: Boolean
        get() = prefs.getBoolean(KEY_AUTO_EXPORT, false)
        set(value) = prefs.edit { putBoolean(KEY_AUTO_EXPORT, value) }

    /** 分享邮件里预填的收件人；空串表示不预填，用户在系统邮件应用里自己填。 */
    var autoExportEmail: String
        get() = prefs.getString(KEY_EMAIL, null).orEmpty()
        set(value) = prefs.edit { putString(KEY_EMAIL, value.trim()) }

    /**
     * 记录本层不处理的协议报文的完整字节（默认关），存在 [RawProtocolLog.FILE]，随诊断日志一起导出。
     * 用来摸清 HiCar 协议里有没有我们还没解析的东西（导航的转向、距离、路名等）；下一次连接生效。
     */
    var rawDeviceData: Boolean
        get() = prefs.getBoolean(KEY_RAW, false)
        set(value) = prefs.edit { putBoolean(KEY_RAW, value) }

    private companion object {
        const val FILE = "openhc-diagnostics"
        const val KEY_AUTO_EXPORT = "auto_export_on_connect"
        const val KEY_EMAIL = "auto_export_email"
        const val KEY_RAW = "record_raw_device_data"
    }
}