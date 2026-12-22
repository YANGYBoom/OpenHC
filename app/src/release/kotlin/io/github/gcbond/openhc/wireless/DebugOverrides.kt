package io.github.gcbond.openhc.wireless

import android.content.Context

/** 正式包：试验开关恒为关（调试构建里的同名对象才读系统属性）。 */
internal object DebugOverrides {
    const val forceRfcommSdp: Boolean = false
    val voiceKeys: Set<Int> = emptySet()
    const val logAllKeys: Boolean = false
    const val legacyAudioBuffer: Boolean = false
    val dialLastPhone: Boolean = false
    val framePacingOverride: Boolean? = null

    @Suppress("UNUSED_PARAMETER")
    fun holdWifiLowLatency(context: Context, label: String): AutoCloseable? = null
}
