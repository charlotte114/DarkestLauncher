package moe.ddlauncher

import android.content.Context
import android.os.Process
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 启动器与 :nx 共用的事件日志。逐帧输出仍由 CrashLog.Live 单独采集。 */
object DdLog {
    private const val NAME = "ddlauncher.log"
    private const val MAX_BYTES = 512 * 1024L
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "dd-log").apply { isDaemon = true }
    }
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    // 除了新写入的记录，还要保护旧版 .old、引擎输出、下载异常中的 URL 和导出头中的 MOD 名。
    // 密码可能带空格，Cookie 可能包含多项，发现敏感字段后隐去该行余下的内容。
    private val secret = Regex(
        """(?i)(?:(?:\b(?:authorization|cookie|steamLoginSecure|session[_-]?id|(?:steam[_-]?)?password|""" +
            """passwd|pwd|(?:access|refresh|auth|login|cdn|steam)?[_ -]?token|(?:steam[_-]?)?api[_-]?key|""" +
            """key|guard[_-]?code|steam[_-]?id|client[_-]?id|account(?:Name)?)\b|密码|令牌|验证码)["' \t]*[:=：]|""" +
            """\bBearer[ \t]+|https?://[^\s?#]*\?|https?://[^\s/@]+@|\beyJ[\w-]{6,}\.)[^\r\n]*"""
    )

    fun sanitize(text: String): String = secret.replace(text, "[已脱敏]")

    fun i(ctx: Context, tag: String, msg: String) = append(ctx, "I", tag, msg)

    fun e(ctx: Context, tag: String, t: Throwable) =
        append(ctx, "E", tag, t.stackTraceToString().take(12_000))

    private fun append(ctx: Context, level: String, tag: String, msg: String) {
        // 在调用线程记下时间和 tid。写盘排队，避免设置页、下载回调和点击启动等待存储。
        val app = ctx.applicationContext
        val time = Date()
        val tid = Process.myTid()
        val body = msg.take(32_000)
        writer.execute {
            runCatching {
                val line = "${fmt.format(time)} ${Process.myPid()}/$tid $level [$tag] $body\n"
                val bytes = sanitize(line).toByteArray()
                locked(app) { files ->
                    val current = files.first()
                    if (current.length() + bytes.size > MAX_BYTES) {
                        // 从最老的一端开始移；移动失败时保留原件，不能先删 .old 再尝试重命名。
                        for (i in files.lastIndex downTo 1) {
                            val from = files[i - 1]
                            if (from.exists()) Files.move(
                                from.toPath(), files[i].toPath(), StandardCopyOption.REPLACE_EXISTING,
                            )
                        }
                    }
                    current.appendBytes(bytes)
                }
            }.onFailure {
                // 存储故障时不要递归写日志，也不要把原始消息输出到系统日志。
                android.util.Log.w("DdLog", "写入失败 ${it.javaClass.simpleName}")
            }
        }
    }

    // 同一进程由单线程队列串行处理，另一个进程只能靠独立且不参与轮转的文件锁互斥。
    // 读、清理也排队，避免刚点了“清空”就又写出队列里上次启动的记录。
    private fun <T> locked(ctx: Context, block: (List<File>) -> T): T {
        val dir = checkNotNull(ctx.getExternalFilesDir(null)) { "外部存储不可用" }
        return RandomAccessFile(File(ctx.filesDir, "$NAME.lock"), "rw").use { lock ->
            lock.channel.lock().use {
                block(listOf("", ".old", ".2", ".3").map { suffix -> File(dir, NAME + suffix) })
            }
        }
    }

    /** 这些接口会等待之前的写入，调用方必须在 IO 线程使用。 */
    fun flush() {
        // 进程即将退出，不能因为存储卡离线等原因让引擎一直挂在后台。
        runCatching { writer.submit {}.get(500, TimeUnit.MILLISECONDS) }
    }

    fun bytes(ctx: Context): Long = writer.submit(Callable {
        locked(ctx) { files -> files.sumOf { it.length() } }
    }).get()

    fun read(ctx: Context): String {
        val raw = writer.submit(Callable {
            locked(ctx) { files ->
                files.asReversed().filter { it.exists() }.joinToString("\n") { it.readText() }
            }
        }).get()
        return sanitize(raw)
    }

    fun clear(ctx: Context) {
        writer.submit(Callable {
            locked(ctx) { files -> files.forEach { Files.deleteIfExists(it.toPath()) } }
        }).get()
    }
}
