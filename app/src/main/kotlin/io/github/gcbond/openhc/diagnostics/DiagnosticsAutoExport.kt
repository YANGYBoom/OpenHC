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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「连接后自动导出诊断日志」（[DiagnosticsPreferences.autoExportOnConnect]）：画面出来、连接保持 [SETTLE_MS] 之后，
 * 自动导出一份 [DiagnosticsExport] 的诊断文件，再弹一条通知；点通知把文件分享到邮件等应用
 * （邮箱在设置里填过就预填收件人）。
 *
 * 一次连接只导出一次，按 [ConnectionUiState.attempt] 去重；中途断开就放弃这次。
 * 只观察状态，不参与连接本身：导出失败、没有通知权限都不影响投屏，文件仍会留在「下载/OpenHC」。
 */
internal object DiagnosticsAutoExport {

    /** 出画面后等这么久再导出：日志里能带上解码统计、音频、网络的实际表现。 */
    private const val SETTLE_MS = 45_000L

    private const val CHANNEL_ID = "diagnostics"
    private const val NOTIFICATION_ID = 2

    fun start(app: OpenHcApp) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val handledAttempt = AtomicInteger(0)
        var pending: Job? = null
        scope.launch {
            app.connection.state.collect { state ->
                val enabled = DiagnosticsPreferences(app).autoExportOnConnect
                if (!enabled || !state.active || !state.firstFrame || state.attempt <= 0 ||
                    handledAttempt.get() == state.attempt
                ) {
                    return@collect
                }
                if (pending?.isActive == true) return@collect
                val attempt = state.attempt
                pending = scope.launch {
                    delay(SETTLE_MS)
                    val now = app.connection.state.value
                    if (!now.active || !now.firstFrame || now.attempt != attempt) return@launch
                    val result = withContext(Dispatchers.IO) { DiagnosticsExport.export(app) }
                    handledAttempt.set(attempt)
                    show(app, result)
                }
            }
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
}