package moe.ddlauncher

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * 游戏崩溃诊断。
 *
 * 每次启动游戏前记录当时的 MOD 顺序和冲突，游戏退出后只抓这次启动之后的
 * logcat（main / system / crash 三个缓冲区），生成一份比原始 logcat 更容易看的报告。
 *
 * 原生引擎崩溃不一定会把 MOD 名字打进日志，所以报告同时保留：
 *  - FATAL EXCEPTION / Fatal signal / tombstone 等崩溃行；
 *  - 启动时启用的 MOD（按实际加载顺序）；
 *  - 日志里直接出现过的 MOD 名称、目录名、工坊 ID；
 *  - 最近冲突列表和崩溃前后的原始日志。
 */
object CrashLog {

    private const val SESSION_FILE = "last-session.json"
    private const val REPORT_FILE = "last-report.txt"
    private const val GOOD_FILE = "last-good.json"
    private const val LIVE_FILE = "live-nx.log"
    private const val GRACE_MS = 15_000L
    private const val MAX_LOG_CHARS = 320_000
    private const val MAX_FILTERED_LINES = 1600
    private const val LOGCAT_CAP = 24_000

    private const val TAG = "crash"

    private val crashRegex = Regex(
        """(?i)(FATAL EXCEPTION|Fatal signal|Abort message|SIGSEGV|SIGABRT|SIGBUS|SIGILL|""" +
            """UnsatisfiedLinkError|NoClassDefFoundError|dlopen failed|tombstone|native crash|""" +
            """ANR in|am_crash|OutOfMemoryError)"""
    )
    /** 只是“进程被结束”的迹象，可能是用户划掉任务或系统清理，不能单独当作崩溃。 */
    private val stopRegex = Regex(
        """(?i)(Force finishing activity|Process .* has died|has died: |Killing \d+:)"""
    )
    private val logTimeRegex = Regex("""^(\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})\s+""")

    data class ModSnapshot(
        val order: Int,
        val title: String,
        val dirName: String,
        val workshopId: String,
        val version: String,
    )

    data class ConflictSnapshot(
        val path: String,
        val mods: List<String>,
        val isData: Boolean,
    )

    data class Session(
        val id: String,
        val startedAt: Long,
        val startedAtText: String,
        val endedAt: Long,
        val launcherVersion: String,
        val gameVersion: String?,
        val cleanExit: Boolean,
        val checked: Boolean,
        val reportGenerated: Boolean,
        val mods: List<ModSnapshot>,
        val disabledCount: Int,
        val nxOffset: Long = 0L,
        val conflicts: List<ConflictSnapshot>,
    )

    data class Check(
        val hasCrash: Boolean = false,
        val report: String? = null,
        val message: String? = null,
        val retryAfterMs: Long = 0L,
    )

    fun isGameAlive(ctx: Context): Boolean {
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return false
        val process = "${ctx.packageName}:nx"
        return am.runningAppProcesses.orEmpty().any {
            it.processName == process && it.pid > 0
        }
    }

    @Synchronized
    fun begin(ctx: Context, mods: List<ModInfo>, conflicts: List<Conflict>) {
        val now = System.currentTimeMillis()
        Live.reset(ctx)
        val nxOffset = runCatching { nxReportFile(ctx).length() }.getOrDefault(0L)
        val enabled = mods.filter { it.enabled }
        val session = Session(
            id = now.toString(),
            startedAt = now,
            startedAtText = logTime(now),
            endedAt = 0L,
            launcherVersion = AppViewModel.LAUNCHER_VERSION,
            gameVersion = runCatching { DataPack.version(ctx) }.getOrNull(),
            cleanExit = false,
            checked = false,
            reportGenerated = false,
            mods = enabled.mapIndexed { index, mod ->
                ModSnapshot(
                    order = index + 1,
                    title = mod.title,
                    dirName = mod.dir.name,
                    workshopId = mod.workshopId,
                    version = mod.version,
                )
            },
            disabledCount = mods.count { !it.enabled },
            nxOffset = nxOffset,
            conflicts = conflicts.map {
                ConflictSnapshot(it.path, it.mods, it.isData)
            },
        )
        writeSession(ctx, session)
        DdLog.i(
            ctx,
            TAG,
            "begin id=${session.id} mods=${enabled.size}/${mods.size} " +
                "conflicts=${conflicts.size} game=${session.gameVersion ?: "?"}",
        )
        session.mods.forEach {
            DdLog.i(ctx, TAG, "  ${it.order}. ${it.title.ifBlank { it.dirName }} [${it.dirName}]")
        }
        conflicts.take(30).forEach {
            DdLog.i(ctx, TAG, "  conflict ${it.path}: ${it.mods.joinToString(" / ")}")
        }
    }

    @Synchronized
    fun markCleanExit(ctx: Context) {
        val session = readSession(ctx) ?: return
        if (session.cleanExit) return
        writeSession(
            ctx,
            session.copy(cleanExit = true, endedAt = System.currentTimeMillis()),
        )
        writeGood(ctx, session.mods)
        DdLog.i(ctx, TAG, "clean exit id=${session.id}")
    }

    /**
     * 应用回到前台时调用。游戏还在跑、已经标记正常退出、或者刚启动还在宽限期内时不抓。
     */
    @Synchronized
    fun checkPending(ctx: Context): Check {
        val session = readSession(ctx) ?: return Check()
        if (session.cleanExit || session.checked) return Check()
        if (isGameAlive(ctx)) return Check()

        val age = System.currentTimeMillis() - session.startedAt
        if (age in 0 until GRACE_MS) {
            return Check(retryAfterMs = GRACE_MS - age)
        }

        Live.stop()
        val logs = collectLogs(ctx, session)
        val nx = analyzeNx(readNxNew(ctx, session))
        val crashed = crashLines(logs).isNotEmpty() || nx.crashes.isNotEmpty()
        val report = buildReport(ctx, session, logs, nx, crashed)
        writeReport(ctx, report)
        writeSession(
            ctx,
            session.copy(
                endedAt = System.currentTimeMillis(),
                checked = true,
                reportGenerated = true,
            ),
        )
        DdLog.i(
            ctx,
            TAG,
            "check id=${session.id} crashed=$crashed report=${reportPath(ctx)}",
        )
        return Check(
            hasCrash = crashed,
            report = report,
            message = if (crashed) "检测到游戏崩溃，已生成崩溃诊断" else "上次游戏退出，未检测到崩溃",
        )
    }

    /** 手动点“崩溃诊断”时用：即使游戏还开着，也只抓当前日志并生成报告。 */
    @Synchronized
    fun reportNow(ctx: Context): String {
        val session = readSession(ctx)
            ?: return "还没有启动过游戏，暂时没有可分析的会话。\n先启动一次游戏，退出后再点“崩溃诊断”。"
        val logs = collectLogs(ctx, session)
        val nx = analyzeNx(readNxNew(ctx, session))
        val crashed = crashLines(logs).isNotEmpty() || nx.crashes.isNotEmpty()
        val report = buildReport(ctx, session, logs, nx, crashed)
        writeReport(ctx, report)
        writeSession(ctx, session.copy(reportGenerated = true))
        DdLog.i(ctx, TAG, "manual report id=${session.id} crashed=$crashed")
        return report
    }

    fun reportPath(ctx: Context): String =
        File(crashDir(ctx), REPORT_FILE).absolutePath

    fun clear(ctx: Context) {
        Live.stop()
        runCatching { crashDir(ctx).deleteRecursively() }
    }

    data class Suspect(val dirName: String, val title: String, val reason: String)

    /** 对比上次正常退出，找出本次新增或版本变化的 MOD，用作崩溃排查对象。 */
    fun suspects(ctx: Context): List<Suspect> {
        val session = readSession(ctx) ?: return emptyList()
        val baseline = readGood(ctx) ?: return emptyList()
        val baseByKey = baseline.associateBy(::modKey)
        return session.mods.mapNotNull { mod ->
            val old = baseByKey[modKey(mod)]
            when {
                old == null -> Suspect(mod.dirName, mod.title, "新增")
                old.version != mod.version -> Suspect(mod.dirName, mod.title, "版本变化")
                else -> null
            }
        }
    }

    fun hasGoodBaseline(ctx: Context): Boolean = readGood(ctx) != null

    /** 用系统分享面板导出崩溃报告；返回空串表示已经打开面板。 */
    fun exportReport(ctx: Context): String {
        val f = File(crashDir(ctx), REPORT_FILE)
        if (!f.isFile || f.length() == 0L) return "还没有可导出的崩溃报告"
        return runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Darkest 崩溃诊断")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, "导出崩溃诊断")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(chooser)
            ""
        }.getOrElse { "导出失败：${it.message ?: it.javaClass.simpleName}" }
    }

    private fun buildReport(
        ctx: Context,
        session: Session,
        rawLogs: String,
        nx: NxAnalysis,
        crashed: Boolean,
    ): String {
        val hits = crashLines(rawLogs)
        val modHits = session.mods.mapNotNull { mod ->
            val keys = buildList {
                mod.title.trim().takeIf { it.length >= 3 }?.let(::add)
                mod.dirName.trim().takeIf { it.length >= 3 }?.let(::add)
                mod.workshopId.trim().takeIf { it.length >= 5 }?.let(::add)
            }
            if (keys.isEmpty()) return@mapNotNull null
            val lines = rawLogs.lineSequence().map { it.trimEnd() }.filter { line ->
                keys.any { line.contains(it, ignoreCase = true) }
            }.toList()
            if (lines.isEmpty()) null else mod to lines.takeLast(12)
        }

        val logTail = tailForReport(rawLogs)
        return buildString {
            appendLine("Darkest 游戏崩溃诊断")
            appendLine("生成时间: ${dateText(System.currentTimeMillis())}")
            appendLine("启动器: ${session.launcherVersion}")
            appendLine("游戏数据包: ${session.gameVersion ?: "未知"}")
            appendLine("启动时间: ${dateText(session.startedAt)}")
            appendLine("结束时间: ${if (session.endedAt > 0) dateText(session.endedAt) else "未记录"}")
            appendLine("会话 ID: ${session.id}")
            appendLine("进程状态: ${if (isGameAlive(ctx)) "仍在运行" else "已退出"}")
            appendLine(
                "崩溃判定: " + if (crashed) {
                    "检测到崩溃（" + listOfNotNull(
                        "系统日志".takeIf { hits.isNotEmpty() },
                        "nx-report CRASH".takeIf { nx.crashes.isNotEmpty() },
                    ).joinToString(" / ").ifEmpty { "异常退出" } + "）"
                } else {
                    "暂未检测到崩溃标记"
                },
            )
            if (!crashed && stopLines(rawLogs).isNotEmpty()) {
                appendLine("退出迹象: 进程被结束（划掉最近任务、系统清理或强停也会这样，不算崩溃）")
            }
            appendLine()

            appendLine("== 崩溃关键行 ==")
            if (hits.isEmpty()) {
                if (rawLogs.isBlank()) {
                    appendLine("（没读到系统日志，可能被系统限制。可先点一次“游戏日志”确认能否读取。）")
                } else {
                    appendLine("（没有发现 FATAL EXCEPTION、Fatal signal、tombstone 等标记）")
                }
            } else {
                hits.take(80).forEach { appendLine(it) }
            }
            appendLine()

            appendLine("== 引擎日志 nx-report ==")
            if (nx.bytes <= 0L) {
                appendLine("（本次启动后 nx-report 没有新增内容）")
            } else {
                appendLine("本次新增 ${fmtBytes(nx.bytes)} · FAILURE ${nx.failureTotal} 行（重复项已折叠）")
                if (nx.crashes.isEmpty()) {
                    appendLine("（没有 CRASH 记录）")
                } else {
                    nx.crashes.forEachIndexed { index, block ->
                        appendLine(buildString {
                            append("---- CRASH ${index + 1}")
                            if (block.count > 1) append(" ×${block.count}")
                            append(" ----")
                        })
                        block.lines.forEach { line ->
                            appendLine(if (line.contains("CRASH")) ">>> $line" else "    $line")
                        }
                    }
                }
                if (nx.failureGroups.isNotEmpty()) {
                    appendLine()
                    appendLine("FAILURE 分类:")
                    nx.failureGroups.forEach { (label, count) -> appendLine("  $count × $label") }
                }
            }
            appendLine()

            appendLine("== 本次新增 / 版本变化（对比上次正常退出）==")
            val baseline = readGood(ctx)
            if (baseline == null) {
                appendLine("（还没有一次正常退出的记录，暂时无法对比）")
            } else {
                val baseByKey = baseline.associateBy(::modKey)
                val added = session.mods.filter { modKey(it) !in baseByKey }
                val changed = session.mods.mapNotNull { mod ->
                    val old = baseByKey[modKey(mod)] ?: return@mapNotNull null
                    if (old.version == mod.version) null else Triple(mod, old.version, mod.version)
                }
                if (added.isEmpty() && changed.isEmpty()) {
                    appendLine("（MOD 组合与上次正常退出一致）")
                }
                added.forEach {
                    appendLine("新增: ${it.title.ifBlank { it.dirName }} [${it.dirName}]" +
                        if (it.version.isNotBlank()) " v${it.version}" else "")
                }
                changed.forEach { (mod, from, to) ->
                    appendLine("版本变化: ${mod.title.ifBlank { mod.dirName }} [${mod.dirName}] " +
                        "${from.ifBlank { "?" }} -> ${to.ifBlank { "?" }}")
                }
                if (added.isNotEmpty()) {
                    appendLine("提示：先单独禁用上面“新增”的 MOD 再启动，最容易定位问题。")
                }
            }
            appendLine()

            appendLine("== 启动时启用的 MOD（按加载顺序，越靠上优先级越高）==")
            if (session.mods.isEmpty()) {
                appendLine("（没有启用 MOD）")
            } else {
                session.mods.forEach { mod ->
                    appendLine(buildString {
                        append("${mod.order}. ${mod.title.ifBlank { mod.dirName }} [${mod.dirName}]")
                        if (mod.version.isNotBlank()) append(" v${mod.version}")
                        if (mod.workshopId.isNotBlank()) append(" · 工坊 ${mod.workshopId}")
                    })
                }
            }
            if (session.disabledCount > 0) {
                appendLine("另有 ${session.disabledCount} 个 MOD 已禁用。")
            }
            appendLine()

            appendLine("== 日志中直接出现的 MOD ==")
            if (modHits.isEmpty()) {
                appendLine("日志里没有直接出现 MOD 名称。原生崩溃可能只给地址和 so 堆栈，")
                appendLine("这时请优先检查最近安装/更新的 MOD，或从冲突列表里的 MOD 开始逐个禁用。")
            } else {
                modHits.forEach { (mod, lines) ->
                    appendLine("---- ${mod.title.ifBlank { mod.dirName }} [${mod.dirName}] ----")
                    lines.forEach { appendLine(it) }
                }
            }
            appendLine()

            appendLine("== 启动时检测到的冲突 ==")
            if (session.conflicts.isEmpty()) {
                appendLine("（没有记录到冲突）")
            } else {
                session.conflicts.take(100).forEach {
                    appendLine("${it.path}: ${it.mods.joinToString(" / ")}")
                }
                if (session.conflicts.size > 100) {
                    appendLine("……另有 ${session.conflicts.size - 100} 条冲突")
                }
            }
            appendLine()

            appendLine("== 本次启动后的日志 ==")
            appendLine(logTail)
            appendLine()
            appendLine("提示：MOD 不兼容、贴图/数据缺文件、或者两个 MOD 改同一份文件时，")
            appendLine("游戏可能在 native 层直接 SIGSEGV；报告会保留当时的加载顺序和原始堆栈。")
        }
    }

    private data class NxText(val text: String, val bytes: Long)

    private data class CrashBlock(val lines: List<String>, val count: Int)

    private data class NxAnalysis(
        val crashes: List<CrashBlock>,
        val failureGroups: List<Pair<String, Int>>,
        val failureTotal: Int,
        val bytes: Long,
    )

    /**
     * 只读 nx-report 在本次启动之后追加的部分。
     *
     * nx-report 是引擎自己追加写的，没有会话分隔和时间戳；靠 begin() 记下的文件长度
     * 做 offset，才能把「这次」的 CRASH 和历史上那 7 条区分开。
     */
    private fun readNxNew(ctx: Context, session: Session): NxText {
        val f = nxReportFile(ctx)
        if (!f.isFile) return NxText("", 0L)
        val len = runCatching { f.length() }.getOrDefault(0L)
        val offset = if (session.nxOffset in 0L..len) session.nxOffset else 0L
        val take = (len - offset).coerceIn(0L, 8_000_000L)
        val text = runCatching {
            java.io.RandomAccessFile(f, "r").use { raf ->
                raf.seek(offset)
                val buf = ByteArray(take.toInt())
                raf.readFully(buf)
                String(buf, Charsets.UTF_8)
            }
        }.getOrDefault("")
        return NxText(text, take)
    }

    private fun analyzeNx(nx: NxText): NxAnalysis {
        if (nx.text.isBlank()) return NxAnalysis(emptyList(), emptyList(), 0, nx.bytes)
        val lines = nx.text.lines()
        val blocks = LinkedHashMap<String, CrashBlock>()
        val counts = LinkedHashMap<String, Int>()
        val groups = HashMap<String, Int>()
        var failureTotal = 0
        lines.forEachIndexed { index, raw ->
            val line = raw.trimEnd()
            if (line.startsWith("FAILURE", ignoreCase = true)) {
                failureTotal++
                val key = failureKey(line)
                groups[key] = (groups[key] ?: 0) + 1
            }
            if (!line.contains("CRASH")) return@forEachIndexed
            val key = crashKey(line)
            val seen = counts[key] ?: 0
            counts[key] = seen + 1
            if (seen == 0) {
                val start = (index - 20).coerceAtLeast(0)
                val end = (index + 20).coerceAtMost(lines.size - 1)
                blocks[key] = CrashBlock(lines.subList(start, end + 1).map { it.trimEnd() }, 1)
            }
        }
        val blockList = blocks.map { (key, block) ->
            CrashBlock(block.lines, counts[key] ?: 1)
        }.take(8)
        val topGroups = groups.entries.sortedByDescending { it.value }.take(24)
            .map { it.key to it.value }
        return NxAnalysis(blockList, topGroups, failureTotal, nx.bytes)
    }

    /** 同一线程 + 同一组堆栈地址视为同一种崩溃，多条只保留一份。 */
    private fun crashKey(line: String): String {
        val thread = Regex("""\[([^\]]+?)\s+tid""").find(line)?.groupValues?.get(1) ?: ""
        val frames = line.substringAfter("frames:", "").trim()
        return "$thread|$frames"
    }

    private fun failureKey(line: String): String {
        val s = line.trim()
        return when {
            s.contains("audio stream error", ignoreCase = true) ->
                "音频设备断开（AAUDIO_ERROR_DISCONNECTED）"
            s.contains("audio out", ignoreCase = true) && s.contains("made again", ignoreCase = true) ->
                "音频输出重建"
            s.contains("strlcpy", ignoreCase = true) ->
                "strlcpy 字符串截断（疑似资源名/路径过长，单条通常无害）"
            s.contains("No such file", ignoreCase = true) || s.contains("fs open", ignoreCase = true) -> {
                val path = Regex("""fs open\s+(\S+)""").find(s)?.groupValues?.get(1)
                if (path.isNullOrBlank()) "缺文件（路径被截断）"
                else "缺文件: " + path.substringBeforeLast('/', path)
            }
            else -> s.replace(Regex("""\b\d+\b"""), "#").take(160)
        }
    }

    private fun fmtBytes(n: Long): String = when {
        n >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", n / 1048576.0)
        n >= 1024L -> "${n / 1024} KB"
        else -> "$n B"
    }

    private fun tailForReport(raw: String): String {
        if (raw.length <= MAX_LOG_CHARS) return raw
        val half = MAX_LOG_CHARS / 2
        return raw.take(half) + "\n\n……日志中间已截断……\n\n" + raw.takeLast(half)
    }

    private fun collectLogs(ctx: Context, session: Session): String {
        val blocks = ArrayList<String>(4)
        val live = readLive(ctx)
        if (live.isNotBlank()) {
            val liveLines = live.lines()
            blocks += buildString {
                appendLine("===== live（游戏运行期间按 pid 抓取）=====")
                appendLine("${liveLines.size} lines")
                liveLines.takeLast(MAX_FILTERED_LINES).forEach(::appendLine)
            }
        }
        listOf("main", "system", "crash").forEach { buffer ->
            val lines = runLogcat(buffer, session.startedAtText)
                .let { filterSince(it, session.startedAtText) }
                .let { lines ->
                    if (buffer == "crash") lines else lines.filter(::isRelevantLine)
                }
            if (lines.isEmpty()) return@forEach
            blocks += buildString {
                appendLine("===== $buffer =====")
                appendLine("since ${session.startedAtText} · ${lines.size} lines")
                lines.takeLast(MAX_FILTERED_LINES).forEach(::appendLine)
            }
        }
        return blocks.joinToString("\n")
    }

    private fun runLogcat(buffer: String, since: String): List<String> {
        val attempts = listOf(
            listOf("logcat", "-d", "-v", "time", "-b", buffer, "-T", since, "-t", "$LOGCAT_CAP"),
            listOf("logcat", "-d", "-v", "time", "-b", buffer, "-t", "$LOGCAT_CAP"),
        )
        for (args in attempts) {
            val text = runCatching {
                val proc = ProcessBuilder(args)
                    .redirectErrorStream(true)
                    .start()
                val output = proc.inputStream.bufferedReader().use { it.readText() }
                if (!proc.waitFor(2, TimeUnit.SECONDS)) proc.destroy()
                output
            }.getOrDefault("")
            if (text.isNotBlank() && !text.contains("Invalid argument", ignoreCase = true)) {
                return text.lines()
            }
        }
        return emptyList()
    }

    private fun filterSince(lines: List<String>, since: String): List<String> {
        val cutoff = parseLogTime(since) ?: return lines
        return lines.filter { line ->
            val at = parseLogTime(logTimeRegex.find(line)?.groupValues?.get(1) ?: "")
            at == null || at >= cutoff - 1500L
        }
    }

    private fun parseLogTime(text: String): Long? {
        if (text.isBlank()) return null
        return runCatching {
            val parsed = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).apply {
                timeZone = TimeZone.getDefault()
                isLenient = true
            }.parse(text) ?: return null
            val now = Calendar.getInstance()
            val out = Calendar.getInstance().apply {
                time = parsed
                set(Calendar.YEAR, now.get(Calendar.YEAR))
            }
            out.timeInMillis
        }.getOrNull()
    }

    private fun isRelevantLine(line: String): Boolean {
        val lower = line.lowercase(Locale.US)
        return lower.contains("nx:") ||
            lower.contains("com.darkestdungeon.launcher") ||
            lower.contains("ru.darkest.port") ||
            lower.contains("nxactivity") ||
            lower.contains("libddnx") ||
            lower.contains("darkest") ||
            lower.contains("androidruntime") ||
            crashRegex.containsMatchIn(line) || stopRegex.containsMatchIn(line)
    }

    private fun crashLines(raw: String): List<String> =
        raw.lineSequence()
            .map { it.trimEnd() }
            .filter { crashRegex.containsMatchIn(it) }
            .distinct()
            .toList()

    private fun stopLines(raw: String): List<String> =
        raw.lineSequence()
            .map { it.trimEnd() }
            .filter { stopRegex.containsMatchIn(it) }
            .distinct()
            .toList()

    private fun modKey(mod: ModSnapshot): String =
        mod.dirName.ifBlank { mod.workshopId.ifBlank { mod.title } }

    private fun crashDir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "crash").apply { mkdirs() }

    private fun nxReportFile(ctx: Context): File =
        File(File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "nx"), "nx-report.txt")

    private fun readLive(ctx: Context): String = runCatching {
        val f = File(crashDir(ctx), LIVE_FILE)
        if (!f.isFile) "" else {
            val text = f.readText(Charsets.UTF_8)
            if (text.length > 500_000) text.takeLast(500_000) else text
        }
    }.getOrDefault("")

    private fun sessionFile(ctx: Context): File = File(crashDir(ctx), SESSION_FILE)

    private fun writeSession(ctx: Context, session: Session) {
        val mods = JSONArray()
        session.mods.forEach { mods.put(modJson(it)) }
        val conflicts = JSONArray()
        session.conflicts.forEach {
            conflicts.put(
                JSONObject()
                    .put("path", it.path)
                    .put("mods", JSONArray(it.mods))
                    .put("data", it.isData)
            )
        }
        val obj = JSONObject()
            .put("id", session.id)
            .put("startedAt", session.startedAt)
            .put("startedAtText", session.startedAtText)
            .put("endedAt", session.endedAt)
            .put("launcher", session.launcherVersion)
            .put("game", session.gameVersion ?: "")
            .put("cleanExit", session.cleanExit)
            .put("checked", session.checked)
            .put("reportGenerated", session.reportGenerated)
            .put("mods", mods)
            .put("disabled", session.disabledCount)
            .put("nxOffset", session.nxOffset)
            .put("conflicts", conflicts)
        runCatching { sessionFile(ctx).writeText(obj.toString(2), Charsets.UTF_8) }
    }

    private fun modJson(mod: ModSnapshot): JSONObject = JSONObject()
        .put("order", mod.order)
        .put("title", mod.title)
        .put("dir", mod.dirName)
        .put("workshop", mod.workshopId)
        .put("version", mod.version)

    /** 上次正常退出时的 MOD 组合，用来在崩溃时对比新增/变化的 MOD。 */
    private fun writeGood(ctx: Context, mods: List<ModSnapshot>) {
        val arr = JSONArray()
        mods.forEach { arr.put(modJson(it)) }
        runCatching {
            File(crashDir(ctx), GOOD_FILE).writeText(arr.toString(2), Charsets.UTF_8)
        }
    }

    private fun readGood(ctx: Context): List<ModSnapshot>? = runCatching {
        val f = File(crashDir(ctx), GOOD_FILE)
        if (!f.isFile) return null
        val arr = JSONArray(f.readText(Charsets.UTF_8))
        val out = ArrayList<ModSnapshot>(arr.length())
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            out += ModSnapshot(
                order = m.optInt("order", i + 1),
                title = m.optString("title"),
                dirName = m.optString("dir"),
                workshopId = m.optString("workshop"),
                version = m.optString("version"),
            )
        }
        out
    }.getOrNull()

    private fun readSession(ctx: Context): Session? = runCatching {
        val f = sessionFile(ctx)
        if (!f.isFile) return null
        val o = JSONObject(f.readText(Charsets.UTF_8))
        val modsJson = o.optJSONArray("mods") ?: JSONArray()
        val mods = ArrayList<ModSnapshot>()
        for (i in 0 until modsJson.length()) {
            val m = modsJson.optJSONObject(i) ?: continue
            mods += ModSnapshot(
                order = m.optInt("order", i + 1),
                title = m.optString("title"),
                dirName = m.optString("dir"),
                workshopId = m.optString("workshop"),
                version = m.optString("version"),
            )
        }
        val conflictsJson = o.optJSONArray("conflicts") ?: JSONArray()
        val conflicts = ArrayList<ConflictSnapshot>()
        for (i in 0 until conflictsJson.length()) {
            val c = conflictsJson.optJSONObject(i) ?: continue
            val ids = c.optJSONArray("mods") ?: JSONArray()
            conflicts += ConflictSnapshot(
                path = c.optString("path"),
                mods = List(ids.length()) { ids.optString(it) },
                isData = c.optBoolean("data"),
            )
        }
        Session(
            id = o.optString("id"),
            startedAt = o.optLong("startedAt"),
            startedAtText = o.optString("startedAtText"),
            endedAt = o.optLong("endedAt"),
            launcherVersion = o.optString("launcher"),
            gameVersion = o.optString("game").takeIf { it.isNotBlank() },
            cleanExit = o.optBoolean("cleanExit"),
            checked = o.optBoolean("checked"),
            reportGenerated = o.optBoolean("reportGenerated"),
            mods = mods,
            disabledCount = o.optInt("disabled"),
            nxOffset = o.optLong("nxOffset"),
            conflicts = conflicts,
        )
    }.getOrNull()

    private fun writeReport(ctx: Context, text: String) {
        runCatching {
            File(crashDir(ctx), REPORT_FILE).writeText(text, Charsets.UTF_8)
        }
    }

    private fun logTime(at: Long): String =
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(at))

    private fun dateText(at: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(at))

    /**
     * 游戏运行期间持续抓 :nx 日志。
     *
     * logcat 是环形缓冲区，长会话退出后再用 `logcat -d` 往往只剩最后几条；这里在游戏
     * 还活着时就按 pid 把输出落到 live-nx.log，文件超过 2.5 MB 后只保留尾部 1.5 MB。
     */
    object Live {
        private const val MAX_BYTES = 2_500_000L
        private const val KEEP_BYTES = 1_500_000L

        private var process: Process? = null
        private var worker: Thread? = null
        private var pid = 0

        @Synchronized
        fun reset(ctx: Context) {
            stop()
            runCatching { File(crashDir(ctx), LIVE_FILE).delete() }
        }

        @Synchronized
        fun start(ctx: Context, gamePid: Int) {
            if (pid == gamePid && process?.isAlive == true) return
            stop()
            val file = File(crashDir(ctx), LIVE_FILE)
            runCatching { file.writeText("", Charsets.UTF_8) }
            val p = runCatching {
                ProcessBuilder("logcat", "-v", "time", "--pid=$gamePid")
                    .redirectErrorStream(true)
                    .start()
            }.getOrNull() ?: return
            pid = gamePid
            process = p
            worker = Thread({
                runCatching {
                    var out = file.outputStream().buffered()
                    var written = 0L
                    var lastFlush = System.currentTimeMillis()
                    try {
                        p.inputStream.bufferedReader().use { reader ->
                            while (true) {
                                val line = reader.readLine() ?: break
                                val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
                                out.write(bytes)
                                written += bytes.size
                                if (System.currentTimeMillis() - lastFlush > 1200L) {
                                    out.flush()
                                    lastFlush = System.currentTimeMillis()
                                }
                                if (written > MAX_BYTES) {
                                    out.flush()
                                    val all = runCatching { file.readBytes() }.getOrNull() ?: ByteArray(0)
                                    var from = (all.size - KEEP_BYTES).toInt().coerceAtLeast(0)
                                    while (from < all.size && all[from] != '\n'.code.toByte()) from++
                                    val tail = if (from < all.size) all.copyOfRange(from, all.size) else all
                                    out.close()
                                    val tmp = File(file.absolutePath + ".tmp")
                                    tmp.writeBytes(tail)
                                    tmp.renameTo(file)
                                    out = file.outputStream().buffered()
                                    written = tail.size.toLong()
                                }
                            }
                        }
                    } finally {
                        runCatching { out.flush() }
                        runCatching { out.close() }
                    }
                }
            }, "nx-live-log").apply {
                isDaemon = true
                start()
            }
        }

        @Synchronized
        fun stop() {
            val p = process
            process = null
            pid = 0
            runCatching { p?.destroy() }
            val w = worker
            worker = null
            runCatching { w?.join(800L) }
        }
    }
}
