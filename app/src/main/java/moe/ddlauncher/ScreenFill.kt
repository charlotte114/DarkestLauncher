package moe.ddlauncher

import android.content.Context
import java.io.File
import java.io.RandomAccessFile

/**
 * 「画面铺满屏幕」。
 *
 * 引擎自己是按 16:9 居中画的：窗口 2400x1080 时它只画中间 1920 宽，两边各留 240 黑边。
 * 这段逻辑在 exefs/main 的 0x8D9D88 一带（把窗口按 16:9 收缩 + 留黑边），
 * 改成「直接用窗口尺寸」就能铺满，代价是 16:9 的内容被横向拉伸 25%。
 *
 * 真正的按 2400x1080 重新排版会黑屏（引擎 UI 画布写死 1920），所以这里只给两档：
 * 原生（黑边、比例正确） / 铺满（拉伸、无黑边）。
 *
 * 只改 6 条指令，切换时原地写回，不动别的字节；数据包重导后再启动会自动补上。
 */
object ScreenFill {

    private const val PREF = "settings"
    private const val KEY = "screen_fill"

    /** 文件偏移（不是 VA，VA + 0x108）、原生指令、铺满指令 */
    private val WORDS = longArrayOf(
        0x8D9E90L, 0x0B170EE9L, 0x2A1703F3L, // add w9,w23,w23,lsl#3  ->  mov w19,w23
        0x8D9E94L, 0x53047D34L, 0x2A0803F4L, // lsr w20,w9,#4         ->  mov w20,w8
        0x8D9E98L, 0x6B08029FL, 0x52800009L, // cmp w20,w8            ->  mov w9,#0
        0x8D9E9CL, 0x54000109L, 0x52800008L, // b.ls ...              ->  mov w8,#0
        0x8D9EA0L, 0x531C6D09L, 0x1400000AL, // lsl w9,w8,#4          ->  b 0x8D9DC0
        0x8DA104L, 0x711E02FFL, 0x6B1702FFL, // cmp w23,#1920         ->  cmp w23,w23
    )

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY, true)

    fun mainFile(ctx: Context): File = File(DataPack.dir(ctx), "exefs/main")

    /** 只校验引擎文件在、大小够；具体每条指令在 setEnabled 里逐条核对 */
    fun available(ctx: Context): Boolean {
        val f = mainFile(ctx)
        return f.isFile && f.length() >= 0x8DA108L
    }

    fun setEnabled(ctx: Context, on: Boolean): String? {
        val f = mainFile(ctx)
        if (!f.isFile) return "还没导入数据包"
        if (f.length() < 0x8DA108L) return "引擎文件大小不对，跳过"
        return runCatching {
            RandomAccessFile(f, "rw").use { raf ->
                var changed = 0
                var i = 0
                while (i < WORDS.size) {
                    raf.seek(WORDS[i])
                    val cur = readInt(raf)
                    if (cur != WORDS[i + 1] && cur != WORDS[i + 2]) {
                        return "引擎版本和预期不一致，没有改动"
                    }
                    val want = if (on) WORDS[i + 2] else WORDS[i + 1]
                    if (cur != want) {
                        raf.seek(WORDS[i])
                        writeInt(raf, want)
                        changed++
                    }
                    i += 3
                }
                prefs(ctx).edit().putBoolean(KEY, on).apply()
                DdLog.i(ctx, "screen", "fill=$on words=$changed")
                null
            }
        }.getOrElse { "写入失败：${it.message}" }
    }

    /** 启动游戏前无提示地对齐一次（数据包重导后会丢） */
    fun applySaved(ctx: Context) {
        val want = enabled(ctx)
        if (!available(ctx)) return
        runCatching { setEnabled(ctx, want) }
    }

    private fun readInt(raf: RandomAccessFile): Long {
        val b = ByteArray(4)
        raf.readFully(b)
        return (b[0].toLong() and 0xFF) or
            ((b[1].toLong() and 0xFF) shl 8) or
            ((b[2].toLong() and 0xFF) shl 16) or
            ((b[3].toLong() and 0xFF) shl 24)
    }

    private fun writeInt(raf: RandomAccessFile, v: Long) {
        raf.write(byteArrayOf(
            (v and 0xFF).toByte(),
            ((v shr 8) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(),
            ((v shr 24) and 0xFF).toByte(),
        ))
    }
}
