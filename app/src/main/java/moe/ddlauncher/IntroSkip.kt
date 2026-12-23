package moe.ddlauncher

import android.content.Context
import java.io.File

/**
 * 跳过开屏。
 *
 * 分两层，这个开关两层一起管：
 *
 * 1. **开场视频**：`romfs/video/house_of_ruin.mp4`（128 秒）和 `old_road.mp4`（71 秒），
 *    加上 `overlay_ru` 里的两份副本。开启时把原视频备份成 `.ddlauncher.orig`，
 *    用 APK 里自带的 0.1 秒黑屏视频顶替；关闭时还原。
 *    logo 和动画不受影响（它们不是视频）。
 *
 * 2. **流程时长**：`fe_flow.anim.darkest` 的 `fe_flow_times`，把 logo（`.splash0`）、
 *    后续动画（`.splash1` / `.demosplash` / `.hor_trailer` / `.intro_movie`）、
 *    开场描述（`.preamble_read_time` / `.preamble_scroll`）和各段滚动、淡入淡出
 *    全部压到 0.1–1 秒，保留原画面。不含速度类键（`sky_anim_speedX1/X2`、`time_accel`、
 *    `scrolling_text_pps` —— 设成 0 可能让动画卡住，不碰）。
 *
 * 时长表可能**出现两份**：`romfs/` 原件和 `overlay/`（mod 合并结果，引擎优先读它，
 * 实测只改 romfs 完全不生效）。开关对两份都改、都能还原。
 *
 * 时长表**必须等长替换**：`romfs/filelist.csv`、`overlay/filelist.csv` 里都记着这两个文件的
 * 字节数（394 / 393），长度一变清单就对不上。所以 `4.0`→`0.1`、`25.0`→`1.00`，只换成
 * 同样位数的数字，原文件先备份成 `fe_flow.anim.darkest.ddlauncher.orig`，关闭时原样写回。
 */
object IntroSkip {

    private const val PREF = "settings"
    private const val PREF_KEY = "skip_intro"
    private const val BACKUP_SUFFIX = ".ddlauncher.orig"
    private const val PLACEHOLDER = "intro_skip.mp4"

    /** 开场视频的四个副本（romfs + overlay_ru） */
    private val videoTargets = listOf(
        "romfs/video/house_of_ruin.mp4",
        "romfs/video/old_road.mp4",
        "overlay_ru/video/house_of_ruin.mp4",
        "overlay_ru/video/old_road.mp4",
    )

    /**
     * 开屏的两张 logo 贴图（splash0 的 Darkest/Red Hook 页、splash1 的致谢页）。
     * 开启时整张换成纯黑（等长 DXT3，全黑不透明），只留开场描述文字有画面。
     */
    private val splashTargets = listOf(
        "romfs/fe_flow/demo_splash.dds",
        "romfs/fe_flow/fe_flow_splash_skippable_3.dds",
    )

    /** 前端流程的时长表，可能出现两份（romfs 原件 + overlay 引擎实际读的那份） */
    private val timingRels = listOf(
        "romfs/fe_flow/fe_flow.anim.darkest",
        "overlay/fe_flow/fe_flow.anim.darkest",
    )

    /**
     * 要压缩的动画时长：键 → 目标秒数。
     *
     * 值必须和原值**位数相同**（`0.1` 对 3 位、`1.00` 对 4 位），否则文件长度会变。
     */
    private val timingWants = listOf(
        // 第一段：Darkest logo
        "splash0" to "0.1",
        // 第二段：后续动画
        "splash1" to "0.1",
        "demosplash" to "0.1",
        "hor_trailer" to "0.1",
        "intro_movie" to "0.1",
        // 开场描述文字
        "preamble_read_time" to "1.00",
        "preamble_scroll" to "0.50", // 原值 10.0 是 4 位，只能换成 4 位（0.1 会改文件长度）
        // 淡入淡出/滚动恢复原版时长（压太快看着奇怪，用户要求保持原效果），不列入替换清单
    )

    data class Status(
        val available: Boolean,
        val enabled: Boolean,
        val path: String,
        val timingAvailable: Boolean,
        /** 流程时长表是不是已经压到目标值 */
        val timingPatched: Boolean,
        /** 每个副本的实际情况，校验失败时直接看这个 */
        val details: String = "",
    )

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun videoFile(ctx: Context, rel: String) = File(DataPack.dir(ctx), rel)

    private fun backupOf(file: File): File =
        File(file.parentFile, file.name + BACKUP_SUFFIX)

    @Volatile private var placeholderCache: ByteArray? = null

    private fun placeholderBytes(ctx: Context): ByteArray? =
        placeholderCache ?: runCatching { ctx.assets.open(PLACEHOLDER).use { it.readBytes() } }
            .getOrNull()?.also { placeholderCache = it }

    fun status(ctx: Context): Status {
        val timings = timingStates(ctx)
        val timingAvailable = timings.any { it.available }
        // 只要有一份没改（比如引擎优先读的 overlay 那份），就算没生效
        val timingPatched = timingAvailable && timings.filter { it.available }.all { it.patched }
        val present = ArrayList<String>()
        val detail = ArrayList<String>()
        timings.forEach {
            if (it.available) present += it.file?.absolutePath ?: ""
            detail += "${it.rel} patched=${it.patched} size=${it.size}"
        }
        val videoAvailable = videoTargets.any { videoFile(ctx, it).isFile || backupOf(videoFile(ctx, it)).isFile }
        val phSize = placeholderBytes(ctx)?.size ?: -1
        val videoReplaced = videoTargets.count { videoFile(ctx, it).isFile && videoFile(ctx, it).length() == phSize.toLong() }
        detail += "video replaced=$videoReplaced available=$videoAvailable"
        return Status(
            available = timingAvailable || videoAvailable,
            enabled = timingAvailable && timingPatched,
            path = present.joinToString("\n"),
            timingAvailable = timingAvailable,
            timingPatched = timingPatched,
            details = detail.joinToString(" | "),
        )
    }

    /** 返回 null 表示成功。 */
    fun setEnabled(ctx: Context, enabled: Boolean): String? {
        return runCatching {
            setVideos(ctx, enabled)?.let { return it }
            setSplashes(ctx, enabled)?.let { return it }
            setTiming(ctx, enabled)?.let { return it }

            val now = status(ctx)
            if (enabled && !now.enabled) {
                DdLog.i(ctx, "introskip", "verify timing=${now.timingPatched}: ${now.details}")
                return "写入后检查失败：流程时长${if (now.timingPatched) "已改" else "没改成"}。${now.details}"
            }
            if (!enabled && now.enabled) {
                DdLog.i(ctx, "introskip", "verify restore: ${now.details}")
                return "恢复后检查失败，流程时长仍然是改过的状态"
            }

            // commit 而不是 apply：刚关掉就点「启动」时，applySavedPreference 不能读到旧值
            prefs(ctx).edit().putBoolean(PREF_KEY, enabled).commit()
            cleanupLegacy(ctx)
            DdLog.i(ctx, "introskip", "${if (enabled) "enabled" else "disabled"} timing=${now.timingPatched}")
            null
        }.getOrElse {
            DdLog.e(ctx, "introskip", it)
            "修改开屏设置失败：${it.message ?: it.javaClass.simpleName}"
        }
    }

    // ---------------- 开场视频 ----------------

    /**
     * 换/还原开场视频。开启时把原视频备份成 `.ddlauncher.orig`，写 0.1 秒黑屏；
     * 关闭时还原。备份已存在且更大（是原片）就不覆盖，避免小文件顶掉大原片。
     */
    private fun setVideos(ctx: Context, enabled: Boolean): String? {
        val bytes = placeholderBytes(ctx)
            ?: return "安装包里缺少 $PLACEHOLDER，无法替换开场视频"
        val any = videoTargets.any { videoFile(ctx, it).isFile || backupOf(videoFile(ctx, it)).isFile }
        if (!any) return null // 没导数据包时不动视频层，时长表层自己报错

        for (rel in videoTargets) {
            val file = videoFile(ctx, rel)
            val backup = backupOf(file)
            if (enabled) {
                if (file.isFile && file.length() != bytes.size.toLong()) {
                    // 当前是原片（或别的版本），先备份
                    val keepBackup = backup.isFile && backup.length() >= file.length()
                    if (!keepBackup && !runCatching {
                            file.parentFile?.mkdirs()
                            file.copyTo(backup, overwrite = true)
                        }.isSuccess) {
                        return "备份 ${file.name} 失败（空间不足？）"
                    }
                    if (!writeBytes(ctx, file, bytes)) return "写入 ${rel} 后校验不一致"
                } else if (!file.isFile && backup.isFile) {
                    // 只有备份没有正身（上次中断），把黑屏写回
                    if (!writeBytes(ctx, file, bytes)) return "写入 ${rel} 后校验不一致"
                }
            } else {
                if (backup.isFile && (!file.isFile || file.length() == bytes.size.toLong())) {
                    if (!writeBytes(ctx, file, backup.readBytes())) return "恢复 ${rel} 后校验不一致"
                    backup.delete()
                }
            }
        }
        DdLog.i(ctx, "introskip", if (enabled) "videos replaced with ${PLACEHOLDER}" else "videos restored")
        return null
    }

    /** 写完立刻读回来比对；FUSE 偶发 close 报错但内容已写入，以读回内容为准 */
    private fun writeBytes(ctx: Context, file: File, bytes: ByteArray): Boolean {
        runCatching {
            file.parentFile?.mkdirs()
            file.outputStream().use { it.write(bytes); it.flush() }
        }
        val back = runCatching { file.readBytes() }.getOrNull() ?: return false
        return back.contentEquals(bytes)
    }

    // ---------------- 开屏贴图 ----------------

    /** 纯黑 splash 的字节缓存（1920×1080 DXT3 全黑不透明，等长替换用） */
    @Volatile
    private var blackSplash: ByteArray? = null

    /**
     * 换/还原两张开屏 logo 贴图。开启时备份原图，写入纯黑 DXT3（长度必须和原图一致，
     * 否则跳过该张）；关闭时还原。
     */
    private fun setSplashes(ctx: Context, enabled: Boolean): String? {
        val present = splashTargets.any { videoFile(ctx, it).isFile || backupOf(videoFile(ctx, it)).isFile }
        if (!present) return null

        for (rel in splashTargets) {
            val file = videoFile(ctx, rel)
            val backup = backupOf(file)
            if (enabled) {
                if (!file.isFile) continue
                if (backup.isFile && file.length() == backup.length()) continue // 已是替换状态
                val original = runCatching { file.readBytes() }.getOrNull() ?: continue
                val black = blackSplashBytes(original.size.toLong())
                    ?: return "生成黑色贴图失败（原图 ${rel} 尺寸非 1920×1080？）"
                if (!runCatching { backup.writeBytes(original) }.isSuccess) {
                    return "备份 ${file.name} 失败（空间不足？）"
                }
                if (!writeBytes(ctx, file, black)) return "写入 ${rel} 后校验不一致"
            } else {
                if (backup.isFile) {
                    val bytes = runCatching { backup.readBytes() }.getOrNull() ?: continue
                    if (!writeBytes(ctx, file, bytes)) return "恢复 ${rel} 后校验不一致"
                    backup.delete()
                }
            }
        }
        DdLog.i(ctx, "introskip", if (enabled) "splashes blacked out" else "splashes restored")
        return null
    }

    /**
     * 生成与原图等长的纯黑 DXT3 DDS：保留原 128 字节头（尺寸/格式不变），数据段换成
     * 全黑不透明的块。DXT3 每 4×4 块 16 字节 = 8 字节 alpha（0xFF 全不透明）+ 8 字节
     * 色彩端点（0 = 黑）。
     */
    private fun blackSplashBytes(size: Long): ByteArray? {
        blackSplash?.let { if (it.size.toLong() == size) return it }
        val w = 1920
        val h = 1080
        val blocks = ((w + 3) / 4) * ((h + 3) / 4)
        val expect = 128L + blocks * 16L
        if (size != expect) return null
        val blackBlock = ByteArray(16) { if (it < 8) 0xFF.toByte() else 0x00 }
        val data = ByteArray(blocks * 16)
        var p = 0
        while (p < data.size) {
            System.arraycopy(blackBlock, 0, data, p, 16)
            p += 16
        }
        val out = ByteArray(128 + data.size)
        // 头部从已知的原版 header 拷贝：调用方保证等长，这里重建同样内容
        val hdr = ByteArray(128)
        // dwMagic 'DDS ' | dwSize 124 | flags 0x81007 | height | width | pitch | depth 1 | mips 1
        fun put(off: Int, v: Int) = run {
            hdr[off] = (v and 0xFF).toByte()
            hdr[off + 1] = ((v shr 8) and 0xFF).toByte()
            hdr[off + 2] = ((v shr 16) and 0xFF).toByte()
            hdr[off + 3] = ((v shr 24) and 0xFF).toByte()
        }
        put(0, 0x20534444)
        put(4, 124)
        put(8, 0x81007)
        put(12, h)
        put(16, w)
        put(20, w * h)          // pitch，原文件如此
        put(24, 1)
        put(28, 1)
        put(76, 32)             // pfSize
        put(80, 0x4)            // DDPF_FOURCC
        put(84, 0x33465844)     // 'DXT3' little-endian
        System.arraycopy(hdr, 0, out, 0, 128)
        System.arraycopy(data, 0, out, 128, data.size)
        blackSplash = out
        return out
    }

    // ---------------- 流程时长表 ----------------

    private class Timing(
        val rel: String,
        val available: Boolean,
        val patched: Boolean,
        val size: Long,
        val file: File?,
        val text: String?,
    )

    /** `.splash0<TAB>4.0` 这种行：缩进 + 键 + 空白 + 数字 + 行尾空白 */
    private val lineRe = Regex("^(\\s*\\.([A-Za-z0-9_]+)\\s+)([0-9]+(?:\\.[0-9]+)?)(\\s*)$")

    private fun timingStates(ctx: Context): List<Timing> = timingRels.map { timingState(ctx, it) }

    private fun timingState(ctx: Context, rel: String): Timing {
        val f = File(DataPack.dir(ctx), rel)
        if (!f.isFile) return Timing(rel, false, false, 0, f, null)
        val bytes = runCatching { f.readBytes() }.getOrNull()
            ?: return Timing(rel, true, false, 0, f, null)
        // ISO-8859-1 保证 String 与字节一一对应，改完还能按原样写回去
        val text = String(bytes, Charsets.ISO_8859_1)
        val patched = timingWants.all { (key, want) -> timingValue(text, key) == want }
        return Timing(rel, true, patched, bytes.size.toLong(), f, text)
    }

    private fun timingValue(text: String, key: String): String? {
        for (line in text.split('\n')) {
            val body = line.removeSuffix("\r")
            val m = lineRe.matchEntire(body) ?: continue
            if (m.groupValues[2] == key) return m.groupValues[3]
        }
        return null
    }

    /**
     * 改/还原所有存在的时长表。
     *
     * 只做等长替换：目标值位数和原值不一致就跳过这一行（绝不改变文件大小，
     * 否则两份 `filelist.csv` 里记的字节数会对不上）。
     */
    private fun setTiming(ctx: Context, enable: Boolean): String? {
        for (st in timingStates(ctx)) {
            if (!st.available || st.file == null) continue
            applyTiming(ctx, st, enable)?.let { return it }
        }
        return null
    }

    private fun applyTiming(ctx: Context, st: Timing, enable: Boolean): String? {
        val f = st.file ?: return null
        val text = st.text ?: return null
        val backup = File(f.parentFile, f.name + BACKUP_SUFFIX)

        if (enable) {
            if (st.patched) return null
            val original = runCatching { f.readBytes() }.getOrNull()
                ?: return "读 ${st.rel} 失败"
            // 走到这里说明当前文件不是改过的状态 = 它就是原始文件，备份跟着它走：
            // 换了数据包（时长值变了）也能自动刷新，别拿旧包的备份去还原新包
            val bak = if (backup.isFile) runCatching { backup.readBytes() }.getOrNull() else null
            if (bak == null || !bak.contentEquals(original)) {
                val ok = runCatching {
                    backup.writeBytes(original)
                    backup.length() == original.size.toLong()
                }.getOrDefault(false)
                if (!ok) return "备份 ${f.name} 失败（空间不足？）"
            }

            val next = patchTiming(text)
            if (next == text) return null
            val out = next.toByteArray(Charsets.ISO_8859_1)
            if (out.size != original.size) {
                return "改 ${st.rel} 后大小变了（${out.size} ≠ ${original.size}），" +
                    "数据包清单会对不上，已放弃"
            }
            val err = runCatching { f.outputStream().use { it.write(out); it.flush() } }.exceptionOrNull()
            val back = runCatching { f.readBytes() }.getOrNull()
            if (back == null || !back.contentEquals(out)) {
                DdLog.i(
                    ctx, "introskip",
                    "timing write failed ${st.rel} size=${f.length()} want=${out.size}" +
                        (err?.let { " err=${it.javaClass.simpleName}: ${it.message}" } ?: ""),
                )
                return "写入 ${st.rel} 后校验不一致"
            }
            DdLog.i(ctx, "introskip", "timing patched ${st.rel} ${original.size} bytes")
            return null
        }

        if (!st.patched) return null
        if (!backup.isFile) {
            return "找不到 ${f.name} 的原始备份，重新导入一次数据包就能恢复"
        }
        if (isTimingPatched(backup)) {
            return "${f.name} 的备份是改过的版本，重新导入一次数据包就能恢复"
        }
        val bytes = runCatching { backup.readBytes() }.getOrNull()
            ?: return "读 ${f.name} 的备份失败"
        val err = runCatching { f.outputStream().use { it.write(bytes); it.flush() } }.exceptionOrNull()
        val back = runCatching { f.readBytes() }.getOrNull()
        if (back == null || !back.contentEquals(bytes)) {
            DdLog.i(
                ctx, "introskip",
                "timing restore failed ${st.rel} size=${f.length()} want=${bytes.size}" +
                    (err?.let { " err=${it.javaClass.simpleName}: ${it.message}" } ?: ""),
            )
            return "恢复 ${st.rel} 失败"
        }
        DdLog.i(ctx, "introskip", "timing restored ${st.rel} ${bytes.size} bytes")
        return null
    }

    private fun isTimingPatched(file: File): Boolean {
        val text = runCatching { String(file.readBytes(), Charsets.ISO_8859_1) }.getOrNull() ?: return false
        return timingWants.all { (key, want) -> timingValue(text, key) == want }
    }

    /** 逐行替换，保留行尾的 \r\n，长度不足的行原样返回 */
    private fun patchTiming(text: String): String {
        val out = StringBuilder(text.length)
        var start = 0
        while (start < text.length) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = text.length - 1
            out.append(patchLine(text.substring(start, end + 1)))
            start = end + 1
        }
        return out.toString()
    }

    private fun patchLine(raw: String): String {
        val ending = when {
            raw.endsWith("\r\n") -> "\r\n"
            raw.endsWith("\n") -> "\n"
            raw.endsWith("\r") -> "\r"
            else -> ""
        }
        val body = raw.dropLast(ending.length)
        val m = lineRe.matchEntire(body) ?: return raw
        val key = m.groupValues[2]
        val want = timingWants.firstOrNull { it.first == key }?.second ?: return raw
        val old = m.groupValues[3]
        if (old == want) return raw
        if (old.length != want.length) return raw // 位数不同 = 会改文件大小，宁可不改
        return m.groupValues[1] + want + m.groupValues[4] + ending
    }

    /**
     * 数据包重装后时长表和视频都会恢复原版，开游戏前按已保存的选择再替换一次。
     */
    fun applySavedPreference(ctx: Context): String? {
        if (!prefs(ctx).getBoolean(PREF_KEY, false)) return null
        return runCatching {
            // 只查恢复所需项；不读开屏贴图和视频内容来生成状态。
            val timings = timingStates(ctx)
            val ready = timings.any { it.available } && timings.filter { it.available }.all { it.patched }
            val video = videoTargets.any { videoFile(ctx, it).isFile || backupOf(videoFile(ctx, it)).isFile }
            val splashes = splashTargets.any { videoFile(ctx, it).isFile || backupOf(videoFile(ctx, it)).isFile }
            // 流程时长已是目标值，视频和贴图没有备份残留即可。无需为了一个只读判断
            // 重新解码视频大小或生成 DXT 贴图；残余副本仍走完整修复，恢复原版也仍走完整恢复。
            if (ready && !video && !splashes) null else setEnabled(ctx, true)
        }.getOrElse {
            DdLog.e(ctx, "introskip", it)
            "修改开屏设置失败：${it.message ?: it.javaClass.simpleName}"
        }
    }

    /** 旧版本留下的视频替换残留已经不用了。 */
    private fun cleanupLegacy(ctx: Context) {
        runCatching {
            File(ctx.filesDir, "introskip-backup").deleteRecursively()
        }
    }
}
