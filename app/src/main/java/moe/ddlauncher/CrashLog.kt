package moe.ddlauncher

import android.app.ActivityManager
import android.content.Context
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

        val logs = collectLogs(session)
        val crashed = crashLines(logs).isNotEmpty()
        val report = buildReport(ctx, session, logs, crashed)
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
        val logs = collectLogs(session)
        val crashed = crashLines(logs).isNotEmpty()
        val report = buildReport(ctx, session, logs, crashed)
        writeReport(ctx, report)
        writeSession(ctx, session.copy(reportGenerated = true))
        DdLog.i(ctx, TAG, "manual report id=${session.id} crashed=$crashed")
        return report
    }

    fun reportPath(ctx: Context): String =
        File(crashDir(ctx), REPORT_FILE).absolutePath

    fun clear(ctx: Context) {
        runCatching { crashDir(ctx).deleteRecursively() }
    }

    private fun buildReport(
        ctx: Context,
        session: Session,
        rawLogs: String,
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
            appendLine("崩溃判定: ${if (crashed) "检测到 FATAL / native crash / ANR 迹象" else "暂未检测到崩溃标记"}")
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

    private fun tailForReport(raw: String): String {
        if (raw.length <= MAX_LOG_CHARS) return raw
        val half = MAX_LOG_CHARS / 2
        return raw.take(half) + "\n\n……日志中间已截断……\n\n" + raw.takeLast(half)
    }

    private fun collectLogs(session: Session): String {
        val blocks = ArrayList<String>(3)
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
}
