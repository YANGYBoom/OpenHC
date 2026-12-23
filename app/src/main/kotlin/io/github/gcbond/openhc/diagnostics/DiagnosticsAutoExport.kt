package io.github.gcbond.openhc.diagnostics

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.gcbond.openhc.AppIntents
import io.github.gcbond.openhc.OpenHcApp
import io.github.gcbond.openhc.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * 「连接后自动导出诊断日志」（[DiagnosticsPreferences.autoExportOnConnect]）：画面出来、连接保持 [SETTLE_MS] 之后，
 * 自动导出一份 [DiagnosticsExport] 的诊断文件，再弹一条通知；点通知把文件分享到邮件等应用
 * （邮箱在设置里填过就预填收件人）。
 *
 * 有线和无线两条连接各自的状态流都看：无线连上 HiCar 时只有 [io.github.gcbond.openhc.wireless.WirelessController] 的状态在动。
 * 一次连接只导出一次（按来源 + 第几次连接去重）；中途断开就放弃这次。
 * 只观察状态，不参与连接本身：导出失败、没有通知权限都不影响投屏，文件仍会留在「下载/OpenHC」。
 *
 * 打开开关时已经连着的这次不补导，从下一次连接开始生效。
 */
internal object DiagnosticsAutoExport {

    /** 出画面后等这么久再导出：日志里能带上解码统计、音频、网络的实际表现。 */
    private const val SETTLE_MS = 45_000L

    private const val CHANNEL_ID = "diagnostics"

    /** 不要用 1、2：那是两个前台服务占用的通知号，会把「正在投屏」的通知顶掉。 */
    private const val NOTIFICATION_ID = 20

    fun start(app: OpenHcApp) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // 导出过的连接（来源#次数）。只有主协程和导出的子协程读写，用原子引用兜住跨线程。
        val handled = AtomicReference<String?>(null)
        var pending: Job? = null
        scope.launch {
            merge(
                app.connection.state.map { Signal("wired", it.active, it.firstFrame, it.attempt) },
                app.wireless.state.map { Signal("wireless", it.active, it.projection.firstFrame, it.attempt) },
            ).collect { signal ->
                val enabled = DiagnosticsPreferences(app).autoExportOnConnect
                val key = "${signal.source}#${signal.attempt}"
                if (!enabled || !signal.active || !signal.firstFrame || signal.attempt <= 0 || handled.get() == key) {
                    return@collect
                }
                if (pending?.isActive == true) return@collect
                android.util.Log.i("OpenHC-Diag", "${signal.source} 第 ${signal.attempt} 次连接已出画面，${SETTLE_MS / 1000} 秒后自动导出诊断")
                pending = scope.launch {
                    delay(SETTLE_MS)
                    if (!stillShowing(app, signal)) return@launch
                    val result = withContext(Dispatchers.IO) { DiagnosticsExport.export(app) }
                    handled.set(key)
                    android.util.Log.i("OpenHC-Diag", "自动导出${if (result is DiagnosticsExport.Result.Saved) "已保存 ${result.location}" else "失败"}")
                    show(app, result)
                }
            }
        }
    }

    /** [signal] 那次连接现在还在出画面吗（中途断开、换了连接就不导了）。 */
    private fun stillShowing(app: OpenHcApp, signal: Signal): Boolean = when (signal.source) {
        "wireless" -> app.wireless.state.value.let {
            it.active && it.projection.firstFrame && it.attempt == signal.attempt
        }
        else -> app.connection.state.value.let {
            it.active && it.firstFrame && it.attempt == signal.attempt
        }
    }

    private fun show(context: Context, result: DiagnosticsExport.Result) {
        val app = context.applicationContext ?: context
        ensureChannel(app)
        val builder = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setShowWhen(false)
            .setAutoCancel(true)
            .setContentTitle(app.getString(R.string.diag_auto_title))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        when (result) {
            is DiagnosticsExport.Result.Saved -> {
                val uri = result.shareUri
                builder.setContentText(app.getString(R.string.diag_auto_text))
                if (uri != null) {
                    val email = DiagnosticsPreferences(app).autoExportEmail
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (email.isNotBlank()) putExtra(Intent.EXTRA_EMAIL, arrayOf(email))
                        putExtra(Intent.EXTRA_SUBJECT, app.getString(R.string.diag_auto_subject))
                    }
                    val chooser = Intent.createChooser(send, app.getString(R.string.diag_auto_chooser)).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    builder.setContentIntent(
                        PendingIntent.getActivity(
                            app,
                            0,
                            chooser,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                } else {
                    builder.setContentText(app.getString(R.string.diag_auto_saved_only, result.location))
                    builder.setContentIntent(AppIntents.openApp(app))
                }
            }
            is DiagnosticsExport.Result.Failed ->
                builder.setContentText(app.getString(R.string.diag_auto_failed, result.reason))
                    .setContentIntent(AppIntents.openApp(app))
        }
        try {
            NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, builder.build())
        } catch (e: SecurityException) {
            // 没给通知权限：文件照样在「下载/OpenHC」，不影响任何功能。
        }
    }

    private fun ensureChannel(app: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            app.getString(R.string.diag_auto_channel),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = app.getString(R.string.diag_auto_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private data class Signal(val source: String, val active: Boolean, val firstFrame: Boolean, val attempt: Int)
}