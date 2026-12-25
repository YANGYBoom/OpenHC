package io.github.gcbond.openhc.diagnostics

import android.annotation.TargetApi
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import io.github.gcbond.openhc.BuildConfig
import io.github.gcbond.openhc.IdentityLoader
import io.github.gcbond.openhc.connection.DeviceInfo
import io.github.gcbond.openhc.connection.UsbAutoConnect
import io.github.gcbond.openhc.settings.AppSettings
import io.github.gcbond.openhc.settings.WirelessPreferences
import io.github.gcbond.openhc.startup.BootStart
import io.github.gcbond.openhc.wireless.WirelessPermissions
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「导出诊断日志」：开头一段摘要（版本、系统、车机型号、关键设置、缺的权限，不含地址和密钥），接着上次崩溃的记录和
 * [LogRecorder] 记下的运行日志，存成一个文本文件，车主报告问题时附上。
 *
 * 存到哪：安卓 10 起经系统的媒体库存进公共的「下载/OpenHC」（不要权限，文件管理里能看到）；
 * 更早的系统写公共下载目录要存储权限，所以存进本应用的外部目录（`Android/data/…/files/OpenHC`），那些系统的文件管理一般也看得到。
 *
 * [Result.Saved.shareUri] 用来分享给邮件、网盘等应用：安卓 10 起直接是媒体库的 content URI；
 * 更早的系统经 [FileProvider] 转成 content URI（配置见 `res/xml/file_paths.xml`）。
 *
 * 阻塞：要读写几 MB 文件，别在界面线程上调。
 */
internal object DiagnosticsExport {
    sealed class Result {
        /** 存好了；[location] 是给车主看的位置，[shareUri] 能直接给分享 Intent 用（拿不到时为 null）。 */
        class Saved(val location: String, val shareUri: Uri? = null) : Result()

        class Failed(val reason: String) : Result()
    }

    /** 只导出最近这么久：一次连接从建链到出画面、稳定下来都在里面，再往前的东西对排查没用。 */
    private const val WINDOW_MS = 12 * 60 * 1000L

    private const val DAY_MS = 24 * 60 * 60 * 1000L

    private const val MINUTE_MS = 60 * 1000L

    /** OpenHC 自己的标签全留；系统日志只留这几条真正能说明问题的（surface 生死、崩溃、蓝牙套接字、活动栈）。 */
    private val KEEP_TAGS = setOf(
        "SurfaceView",
        "AndroidRuntime",
        "ActivityManager",
        "ActivityTaskManager",
        "BluetoothGattServer",
        "BluetoothSocket",
    )

    /** `logcat -v threadtime`：`12-24 00:26:05.712 27506 27643 I OpenHC-Wireless: …`。 */
    private val LINE = Regex(
        """^(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})\.(\d{3})\s+\d+\s+\d+\s+[VDIWEF]\s+(\S+?)\s*:""",
    )

    /** 诊断记录自己插的标记行：`===== 12-24 22:49:18.318 OpenHC 诊断记录：进程 123 开始记录 =====`（同样取月日时分秒毫秒）。 */
    private val MARK = Regex("""^===== (\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})\.(\d{3}) OpenHC 诊断记录""")

    /** 未处理的 HiCar 报文里的消息类型：`Diagnostic(DMSDP: …, type=503, …`。 */
    private val DMSDP_TYPE = Regex("""type=(\d+),""")

    fun export(context: Context): Result {
        val app = context.applicationContext ?: context
        LogRecorder.flush()
        val now = Date()
        val name = DiagnosticsReport.fileName(SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now))
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveToDownloads(app, name, now) else saveToAppFolder(app, name, now)
        } catch (e: IOException) {
            Result.Failed(describe(e))
        } catch (e: RuntimeException) {
            Result.Failed(describe(e))
        }
    }

    /** 让用户自己挑保存位置（系统文件选择器）：U 盘、车机的其他分区、网盘客户端都行，不需要存储权限。 */
    fun exportTo(context: Context, uri: Uri): Result {
        val app = context.applicationContext ?: context
        LogRecorder.flush()
        val now = Date()
        return try {
            val out = app.contentResolver.openOutputStream(uri) ?: return Result.Failed("打不开这个位置")
            out.use { writeReport(app, it, now) }
            Result.Saved(uri.toString(), uri)
        } catch (e: IOException) {
            Result.Failed(describe(e))
        } catch (e: RuntimeException) {
            Result.Failed(describe(e))
        } catch (e: SecurityException) {
            Result.Failed("没有写入这个位置的权限")
        }
    }

    /** 「另存到…」时文件选择器里的默认文件名。 */
    fun suggestedName(): String =
        DiagnosticsReport.fileName(SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()))

    @TargetApi(Build.VERSION_CODES.Q)
    private fun saveToDownloads(app: Context, name: String, now: Date): Result {
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/${DiagnosticsReport.FOLDER}")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return Result.Failed("系统不让在「下载」里建文件")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("打不开要写的文件")
            out.use { writeReport(app, it, now) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
        return Result.Saved("下载/${DiagnosticsReport.FOLDER}/$name", uri)
    }

    private fun saveToAppFolder(app: Context, name: String, now: Date): Result {
        val base = app.getExternalFilesDir(null) ?: return Result.Failed("读不到存储（可能没挂载）")
        val dir = File(base, DiagnosticsReport.FOLDER)
        if (!dir.isDirectory && !dir.mkdirs()) return Result.Failed("建不了文件夹 ${dir.absolutePath}")
        val file = File(dir, name)
        FileOutputStream(file).use { writeReport(app, it, now) }
        return Result.Saved(file.absolutePath, shareUriOf(app, file))
    }

    /** 老系统存的是普通文件：经 [FileProvider] 转成能分享的 content URI，失败时返回 null（照样能手动拷文件）。 */
    private fun shareUriOf(app: Context, file: File): Uri? = try {
        FileProvider.getUriForFile(app, "${BuildConfig.APPLICATION_ID}.files", file)
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    private fun writeReport(app: Context, out: OutputStream, now: Date) {
        val writer = out.bufferedWriter(Charsets.UTF_8)
        writer.write(DiagnosticsReport.header(facts(app, now)))
        LogRecorder.crashFile()?.let {
            writer.write(DiagnosticsReport.section("上次崩溃的记录"))
            copyAll(it, writer)
        }
        val logs = LogRecorder.logFiles()
        writer.write(
            DiagnosticsReport.section(
                if (logs.isEmpty()) "运行日志（没有记录：可能这台车机不让本应用读日志）"
                else "运行日志（最近 ${WINDOW_MS / 60_000} 分钟，旧的在前；只留 OpenHC 自己的记录和几条关键系统记录，" +
                    "各家系统自己的刷屏日志、重复的协议报文已折叠，末尾有省略统计）",
            ),
        )
        writeCompactLogs(writer, logs, now)
        // 「记录未知协议报文」打开过才有：完整字节不在上面的运行日志里（预览只留开头，长串还会隐去）。
        RawProtocolLog.tail()?.let { lines ->
            writer.write(DiagnosticsReport.section("未知协议报文（完整字节，最新的一批）"))
            writer.write("格式：月-日 时:分:秒.毫秒 RAW 模块/类型 字节数 十六进制\n")
            for (line in lines) {
                writer.write(DiagnosticsReport.redact(line))
                writer.write("\n")
            }
        }
        writer.flush()
    }

    /** 整份抄进去（崩溃记录用：本来就短）。抄的时候遮掉完整地址。 */
    private fun copyAll(file: File, writer: Writer) {
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                writer.write(DiagnosticsReport.redact(line))
                writer.write("\n")
            }
        }
    }

    /**
     * 只抄最近 [WINDOW_MS] 的、有用的行：
     * - 系统、驱动、图形栈自己的刷屏日志（某家的 `OplusFeedbackInfo`、`mali_gralloc` 之类）一行几百条，只看标签就整批丢掉，末尾报个数；
     * - OpenHC 自己和少数几条关键系统标签（SurfaceView 的 surface 生死、崩溃、蓝牙套接字）整行留着；
     * - HiCar 协议里我们没处理的报文（`Diagnostic(DMSDP: … type=N …)`）同一种 type 只留第一条，末尾报每种出现多少次——
     *   排查协议时看类型和样例就够了，重复的几千行没用。
     */
    private fun writeCompactLogs(writer: Writer, files: List<File>, now: Date) {
        val nowYear = java.util.Calendar.getInstance().apply { time = now }.get(java.util.Calendar.YEAR)
        val dropped = LinkedHashMap<String, Int>()
        val folded = LinkedHashMap<String, Int>()
        var tooOld = 0
        var kept = 0
        for (file in files) {
            file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    // 诊断记录自己插的标记行（进程开始记录、logcat 重启等）：留着，它们是时间轴；同样只留窗口里的。
                    if (line.startsWith("=====")) {
                        val mark = MARK.find(line)
                        if (mark != null) {
                            val age = now.time - stampMillis(mark.groupValues, nowYear)
                            if (age > WINDOW_MS || age < -MINUTE_MS) {
                                tooOld++
                                continue
                            }
                        }
                        writer.write(DiagnosticsReport.redact(line))
                        writer.write("\n")
                        kept++
                        continue
                    }
                    val parsed = LINE.find(line)
                    if (parsed == null) {
                        dropped.merge("其他（非标准格式）", 1, Int::plus)
                        continue
                    }
                    val tag = parsed.groupValues[7].trim()
                    if (tag !in KEEP_TAGS && !tag.startsWith("OpenHC-")) {
                        dropped.merge(tag, 1, Int::plus)
                        continue
                    }
                    // 只按真实时间比：日志文件里可能还留着几天前的轮转内容，跨午夜（前一晚的行）照样算在窗口里。
                    val age = now.time - stampMillis(parsed.groupValues, nowYear)
                    if (age > WINDOW_MS || age < -MINUTE_MS) {
                        tooOld++
                        continue
                    }
                    if (tag == "OpenHC-Wireless" && "Diagnostic(DMSDP:" in line) {
                        val type = DMSDP_TYPE.find(line)?.groupValues?.get(1)
                        if (type != null) {
                            val seen = folded[type]
                            if (seen != null) {
                                folded[type] = seen + 1
                                continue
                            }
                            folded[type] = 0
                        }
                    }
                    writer.write(DiagnosticsReport.redact(line))
                    writer.write("\n")
                    kept++
                }
            }
        }
        writer.write(DiagnosticsReport.section("省略统计"))
        writer.write("保留 $kept 行")
        if (tooOld > 0) writer.write("；另有 $tooOld 行早于最近 ${WINDOW_MS / 60_000} 分钟，已省")
        writer.write("\n")
        if (dropped.isEmpty()) {
            writer.write("没有省略系统日志\n")
        } else {
            val top = dropped.entries.sortedByDescending { it.value }.take(12)
            val rest = dropped.size - top.size
            writer.write("省掉的系统日志共 ${dropped.values.sum()} 行：")
            writer.write(top.joinToString("、") { "${it.key} ${it.value}" })
            if (rest > 0) writer.write("、另有 $rest 个标签")
            writer.write("\n")
        }
        if (folded.isEmpty()) {
            writer.write("没有重复的协议报文\n")
        } else {
            val top = folded.entries.sortedByDescending { it.value }.take(16)
            val rest = folded.size - top.size
            writer.write("协议报文按 type 折叠（每种只留第一条）：")
            writer.write(top.joinToString("、") { "type=${it.key} 出现 ${it.value + 1} 次" })
            if (rest > 0) writer.write("、另有 $rest 种")
            writer.write("\n")
        }
    }

    /**
     * 行首的 `MM-dd HH:mm:ss.SSS`（日志里不带年）换成毫秒时间戳，按今年的年份补：算出来比现在晚一天以上说明是去年 12 月
     * 的行（今年 1 月导出），减一年。
     */
    private fun stampMillis(g: List<String>, year: Int): Long {
        val calendar = java.util.Calendar.getInstance()
        calendar.clear()
        calendar.set(year, g[1].toInt() - 1, g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt())
        calendar.set(java.util.Calendar.MILLISECOND, g[6].toInt())
        var stamp = calendar.timeInMillis
        if (stamp > System.currentTimeMillis() + DAY_MS) {
            calendar.set(year - 1, g[1].toInt() - 1, g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt())
            stamp = calendar.timeInMillis
        }
        return stamp
    }

    private fun facts(app: Context, now: Date): List<Pair<String, String>> {
        val sdk = Build.VERSION.SDK_INT
        val wireless = WirelessPreferences(app)
        val metrics = app.resources.displayMetrics
        val missing = WirelessPermissions.missing(sdk) { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        return listOf(
            "导出时间" to SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(now),
            "OpenHC" to "${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}，${BuildConfig.BUILD_TYPE}）",
            "系统" to "Android ${Build.VERSION.RELEASE}（API $sdk）",
            "车机" to "${Build.MANUFACTURER} / ${Build.BRAND} / ${Build.MODEL}（${Build.DEVICE}，${Build.HARDWARE}）",
            "固件" to Build.DISPLAY,
            "屏幕" to "${metrics.widthPixels}x${metrics.heightPixels}，${metrics.densityDpi} dpi",
            "界面大小" to "${AppSettings(app).uiScalePercent}%",
            "连接参数" to if (IdentityLoader.load(app) is IdentityLoader.Result.Loaded) "已带" else "缺",
            "系统读得到车机蓝牙地址" to yesNo(DeviceInfo.systemBluetoothAddress() != null),
            "只用数据线连接" to yesNo(wireless.wiredOnly),
            "无线方式" to when {
                wireless.carHotspot -> "车机自带热点（试验，${if (wireless.carHotspotFiveGhz) "5 GHz" else "2.4 GHz"}，" +
                    "名称密码${if (wireless.carHotspotSettings() != null) "已填" else "没填齐"}）"
                wireless.usesWifiDirect -> "WiFi 直连（试验）"
                wireless.wifiDirect -> "选了 WiFi 直连，但这台车机不支持，实际用热点"
                else -> "车机开热点"
            },
            "自动连接手机" to yesNo(wireless.connectOnBluetooth),
            "用无线连成功过的手机" to "${wireless.knownPhones.size} 台",
            "插线时不再弹窗" to yesNo(UsbAutoConnect.isEnabled(app)),
            "开机自动打开" to yesNo(BootStart.isEnabled(app)),
            "悬浮窗权限" to yesNo(BootStart.canDrawOverlays(app)),
            "无线缺的权限" to if (missing.isEmpty()) "无" else missing.joinToString("、") { it.substringAfterLast('.') },
        )
    }

    private fun yesNo(value: Boolean) = if (value) "是" else "否"

    private fun describe(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
}
