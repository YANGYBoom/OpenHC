package io.github.gcbond.openhc.wireless

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import io.github.gcbond.openhc.platform.log.Log

/**
 * 仅调试构建：无线连接的试验开关，用 adb 设系统属性，下次连接时生效。正式包里是同名的空实现，开关恒为关。
 */
internal object DebugOverrides {
    /**
     * `adb shell setprop debug.openhc.rfcomm_sdp 1`：车机主动回连时，认证子通道不按手机给的通道号直连，
     * 改按 SDP 查（验证拿不到直连接口的车机上那条退路）。设回 0 或清空恢复。
     */
    val forceRfcommSdp: Boolean get() = property("debug.openhc.rfcomm_sdp") == "1"

    /**
     * `adb shell setprop debug.openhc.dial_last 1`：点「开始」、以及设置改完按新设置重连时，就算手机蓝牙没连着车机，
     * 也照最近连成功过的那台手机直接拨（验证车机主动回连能不能不扫码连上）。设回 0 或清空恢复。
     */
    val dialLastPhone: Boolean get() = property("debug.openhc.dial_last") == "1"

    /**
     * `adb shell setprop debug.openhc.voice_keys 304,312`：这些车机键码当「语音键」，连接中收到就给手机发语音助手键
     * （试方向盘语音键能不能唤起手机的语音助手）。清空关掉。
     */
    val voiceKeys: Set<Int>
        get() = property("debug.openhc.voice_keys").split(',').mapNotNull { it.trim().toIntOrNull()?.takeIf { code -> code in 1..0xFFFF } }.toSet()

    /**
     * `adb shell setprop debug.openhc.audio_legacy 1`：无线时音乐、导航两路切回旧的缓冲做法（起播压回、稳态削峰、
     * 超上限就丢、不变速），和新做法对照。清空恢复新做法。下次连接生效。
     */
    val legacyAudioBuffer: Boolean get() = property("debug.openhc.audio_legacy") == "1"

    /**
     * `adb shell setprop debug.openhc.wifi_lock 1`：无线连接期间拿一把 WiFi 锁（安卓 10 起低延迟档，更早高性能档），
     * 关掉车机 WiFi 的省电，看画面、声音会不会更稳。车机当热点或直连组主时作用可能很小，也挡不住扫描。下次连接生效。
     * 返回的对象关掉时放锁；没开或拿不到时返回 null。
     */
    fun holdWifiLowLatency(context: Context, label: String): AutoCloseable? {
        if (property("debug.openhc.wifi_lock") != "1") return null
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        return try {
            val lock = wifi.createWifiLock(mode, "OpenHC-$label")
            lock.setReferenceCounted(false)
            lock.acquire()
            Log.i("OpenHC-Wireless", "$label 拿着 WiFi 锁（${if (mode == WifiManager.WIFI_MODE_FULL_LOW_LATENCY) "低延迟" else "高性能"}档，调试试验）")
            AutoCloseable {
                try {
                    lock.release()
                } catch (e: RuntimeException) {
                    // 已经放过。
                }
            }
        } catch (e: RuntimeException) {
            Log.w("OpenHC-Wireless", "$label 拿不到 WiFi 锁：${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * `adb shell setprop debug.openhc.frame_pacing 0|1`：无线连接的上屏节拍开关，覆盖画面设置里的值（不设按设置）。
     * 下次连接生效（改完在设置里改任意一项并按返回，会自动断开重连）。
     */
    val framePacingOverride: Boolean?
        get() = when (property("debug.openhc.frame_pacing")) {
            "1" -> true
            "0" -> false
            else -> null
        }

    /** 调试构建里主界面收到的每个按键都记进日志，看方向盘各键的键码。 */
    const val logAllKeys: Boolean = true

    private fun property(key: String): String = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, key) as? String ?: ""
    } catch (e: ReflectiveOperationException) {
        ""
    } catch (e: RuntimeException) {
        ""
    }
}
