package io.github.gcbond.openhc.ui

import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.gcbond.openhc.R
import io.github.gcbond.openhc.diagnostics.DiagnosticsExport
import io.github.gcbond.openhc.diagnostics.DiagnosticsPreferences
import io.github.gcbond.openhc.diagnostics.RawProtocolLog

/**
 * 设置页「诊断」一组：
 * - 导出诊断日志（[DiagnosticsExport]），导出要读写几 MB 文件，放在后台线程上做，完成后在行下面显示存到了哪里；
 * - 「连接后自动导出」（[DiagnosticsPreferences.autoExportOnConnect]）：出画面后自动存一份，通知里一键分享；
 *   可以填一个收件邮箱预先填进分享邮件。
 */
@Composable
internal fun DiagnosticsSettingsSection() {
    val context = LocalContext.current
    val preferences = remember(context) { DiagnosticsPreferences(context) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var autoExport by remember { mutableStateOf(preferences.autoExportOnConnect) }
    var email by remember { mutableStateOf(preferences.autoExportEmail) }
    var raw by remember { mutableStateOf(preferences.rawDeviceData) }
    // 「另存到…」：系统文件选择器挑位置（U 盘、车机别的分区），选中后把同一份诊断内容写过去。
    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        note = null
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        Thread({
            val result = DiagnosticsExport.exportTo(app, uri)
            main.post {
                busy = false
                note = when (result) {
                    is DiagnosticsExport.Result.Saved -> app.getString(R.string.settings_diag_saved_as, uri.toString()) to false
                    is DiagnosticsExport.Result.Failed -> app.getString(R.string.settings_diag_failed, result.reason) to true
                }
            }
        }, "OpenHC-DiagExport").start()
    }
    var rawSize by remember { mutableStateOf(RawProtocolLog.sizeBytes()) }
    SettingsGroup(stringResource(R.string.settings_group_diagnostics)) {
        GroupRow(spacing = 8.dp) {
            RowHeader(
                stringResource(R.string.settings_diag_export),
                stringResource(R.string.settings_diag_export_hint),
                summary = stringResource(R.string.settings_diag_export_summary),
            )
            ActionButton(
                text = stringResource(R.string.settings_diag_save_as),
                enabled = !busy,
                onClick = { if (!busy) saveTo.launch(DiagnosticsExport.suggestedName()) },
            )
            ActionButton(
                text = stringResource(if (busy) R.string.settings_diag_exporting else R.string.settings_diag_export_button),
                enabled = !busy,
                onClick = {
                    busy = true
                    note = null
                    val app = context.applicationContext
                    val main = Handler(Looper.getMainLooper())
                    Thread({
                        val result = DiagnosticsExport.export(app)
                        main.post {
                            busy = false
                            note = when (result) {
                                is DiagnosticsExport.Result.Saved -> app.getString(R.string.settings_diag_saved, result.location) to false
                                is DiagnosticsExport.Result.Failed -> app.getString(R.string.settings_diag_failed, result.reason) to true
                            }
                        }
                    }, "OpenHC-DiagExport").start()
                },
            )
            note?.let { (text, warn) -> RowNote(text, warn) }
        }
        SwitchRow(
            title = stringResource(R.string.settings_diag_auto),
            summary = stringResource(R.string.settings_diag_auto_summary),
            description = stringResource(R.string.settings_diag_auto_hint),
            checked = autoExport,
        ) { on ->
            autoExport = on
            preferences.autoExportOnConnect = on
        }
        if (autoExport) {
            GroupRow(spacing = 8.dp) {
                OutlinedTextField(
                    value = email,
                    onValueChange = {
                        email = it
                        preferences.autoExportEmail = it
                    },
                    label = { Text(stringResource(R.string.settings_diag_email)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                RowNote(stringResource(R.string.settings_diag_email_hint), warn = false)
            }
        }
        SwitchRow(
            title = stringResource(R.string.settings_diag_raw),
            summary = stringResource(R.string.settings_diag_raw_summary),
            description = stringResource(R.string.settings_diag_raw_hint),
            checked = raw,
        ) { on ->
            raw = on
            preferences.rawDeviceData = on
        }
        if (raw) {
            GroupRow(spacing = 8.dp) {
                RowNote(stringResource(R.string.settings_diag_raw_used, readableSize(rawSize)), warn = false)
                ActionButton(
                    text = stringResource(R.string.settings_diag_raw_clear),
                    enabled = rawSize > 0,
                    onClick = {
                        RawProtocolLog.clear()
                        rawSize = 0
                    },
                )
            }
        }
    }
}

/** 文件大小的口语写法：不到 1MB 说 KB，否则说 MB。 */
private fun readableSize(bytes: Long): String =
    if (bytes < 1024 * 1024) "${(bytes / 1024).coerceAtLeast(1)} KB" else "%.1f MB".format(bytes / 1024.0 / 1024.0)