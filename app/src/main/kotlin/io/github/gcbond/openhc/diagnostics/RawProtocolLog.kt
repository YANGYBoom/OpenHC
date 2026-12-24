package io.github.gcbond.openhc.diagnostics

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「记录未知协议报文」：把本层不处理的车机-手机协议消息连同**完整字节**记进 [FILE]（[LogRecorder.DIR] 目录下）。
 *
 * 正常日志里的预览只留开头 160 字节、长串还会隐去，够看消息类型、看不清中间的内容；要摸清协议里还有什么
 * （例如导航的转向、距离、路名）就得看原始字节。默认不记，设置里打开才记，下一次连接生效
 * （[io.github.gcbond.openhc.core.session.ReceiverConfig.recordRawDeviceData]）。
 *
 * 文件是环形的：超过 [MAX_BYTES] 只留后半，免得在车机上越积越大。导出诊断日志时只带最后 [EXPORT_TAIL_BYTES] 的行。
 * 写入在协议线程上（每报文一行、几十到几百字节），直接追加，不开线程。
 */
internal object RawProtocolLog {

    const val FILE = "raw-dmsdp.txt"

    /** 会话层交出来的原始报文诊断都以它开头（见 `ReceiverSession` 里 `RAW ` 那几条）。 */
    const val PREFIX = "RAW "

    private const val MAX_BYTES = 8L * 1024 * 1024

    /** 导出时只带最后这么多字节（大概几千条报文，够看清一轮导航播报的全部字段）。 */
    private const val EXPORT_TAIL_BYTES = 2L * 1024 * 1024

    private val lock = Any()

    @Volatile
    private var dir: File? = null

    /** 应用启动时调一次（[OpenHcApp]）。 */
    fun start(context: Context) {
        if (dir != null) return
        dir = File(context.applicationContext.filesDir, LogRecorder.DIR).apply { mkdirs() }
    }

    /** 记一行：[message] 形如 `RAW 1/503 69B 7b226e6176…`（见 ReceiverSession 里 `RAW ` 那些诊断）。 */
    fun append(message: String) {
        val folder = dir ?: return
        val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        synchronized(lock) {
            val file = File(folder, FILE)
            try {
                FileOutputStream(file, true).use { out ->
                    out.write("$time $message\n".toByteArray(Charsets.UTF_8))
                }
            } catch (e: IOException) {
                return
            }
            if (file.length() > MAX_BYTES) trim(file)
        }
    }

    /** 导出用：文件里最后一段（[EXPORT_TAIL_BYTES] 内的完整行）；没有记录时返回 null。 */
    fun tail(): List<String>? {
        val folder = dir ?: return null
        val file = File(folder, FILE)
        if (!file.isFile || file.length() == 0L) return null
        synchronized(lock) {
            // 从后半段开始读，跳过可能被截断的半行。
            val from = (file.length() - EXPORT_TAIL_BYTES).coerceAtLeast(0)
            return try {
                file.inputStream().use { input ->
                    input.skip(from)
                    val lines = input.bufferedReader(Charsets.UTF_8).readLines()
                    if (from > 0 && lines.isNotEmpty()) lines.drop(1) else lines
                }
            } catch (e: IOException) {
                null
            }
        }
    }

    /** 文件现在多大（设置页显示用）。 */
    fun sizeBytes(): Long {
        val folder = dir ?: return 0
        return File(folder, FILE).let { if (it.isFile) it.length() else 0 }
    }

    /** 清空（设置页「清掉已记录」）。 */
    fun clear() {
        val folder = dir ?: return
        synchronized(lock) {
            File(folder, FILE).delete()
        }
    }

    /** 调用时持有 [lock]：只留后半，写到临时文件再换过去，免得留下半个文件。 */
    private fun trim(file: File) {
        try {
            val text = file.readText(Charsets.UTF_8)
            val start = text.length - (MAX_BYTES / 2).toInt()
            val cut = if (start <= 0) 0 else text.indexOf('\n', start).let { if (it < 0) 0 else it + 1 }
            val temp = File(file.parentFile, "$FILE.tmp")
            temp.writeText(text.substring(cut), Charsets.UTF_8)
            if (!temp.renameTo(file)) temp.delete()
        } catch (e: IOException) {
            // 剪不动就先留着，下次再剪。
        }
    }
}