package moe.ddlauncher

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 面板、导出和清理共用同一份分类。所有涉及文件和 logcat 的操作都在 IO 线程调用。 */
enum class LogSource(val title: String, val empty: String, val clearHint: String) {
    Launcher(
        "启动器日志", "尚无启动器日志。",
        "删除启动器日志及所有轮转历史。保留游戏日志和崩溃诊断。",
    ),
    Game(
        "游戏日志", "暂未读到游戏输出。请先启动游戏，系统也可能已覆盖旧日志。",
        "在本面板隐藏此前的游戏输出。系统日志缓冲区和崩溃诊断会保留。",
    ),
    Crash(
        "崩溃诊断", "尚无游戏会话。先启动一次游戏，再来查看诊断。",
        "删除本地会话、诊断报告、实时记录及上次正常退出的 MOD 对照表。保留启动器日志和游戏存档。",
    );

    fun read(ctx: Context): String = when (this) {
        Launcher -> DdLog.read(ctx)
        Game -> CrashLog.gameOutput(ctx, ctx.getSharedPreferences("log-view", 0).getLong("since", 0))
        Crash -> CrashLog.reportNow(ctx)
    }

    fun clear(ctx: Context) {
        when (this) {
            Launcher -> DdLog.clear(ctx)
            // logcat 属于系统，不能调用 logcat -c 把其他应用、崩溃诊断用到的记录也一并抹掉。
            Game -> check(ctx.getSharedPreferences("log-view", 0).edit()
                .putLong("since", System.currentTimeMillis()).commit()) { "未能保存日志起始时间" }
            Crash -> CrashLog.clear(ctx)
        }
        exports(ctx).listFiles().orEmpty().filter { it.name.startsWith("$name-") }
            .forEach { Files.deleteIfExists(it.toPath()) }
    }

    private fun exports(ctx: Context) = File(ctx.cacheDir, "log-exports")

    /** 只分享当前选中的日志快照，不能让分享目标直接访问不断更新的日志或游戏目录。 */
    fun shareIntent(ctx: Context, state: AppViewModel.Ui, text: String): Intent {
        val now = System.currentTimeMillis()
        val dir = exports(ctx)
        check(dir.isDirectory || dir.mkdirs()) { "无法创建日志导出目录" }
        // 不能复用同名文件，系统分享目标可能稍后才取内容。保留最近一天的少量分享副本。
        dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.forEachIndexed { i, f ->
            if (i >= 5 || now - f.lastModified() > 86_400_000) f.delete()
        }
        val file = File.createTempFile("$name-", ".txt", dir)
        val header = buildString {
            appendLine("Darkest $title · ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(now))}")
            appendLine("启动器 ${AppViewModel.LAUNCHER_VERSION} · 游戏 ${state.gameVersion ?: "未知"}")
            appendLine("设备 ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            // 玩家可能崩溃后已经调整过 MOD，导出时的各存档列表不一定等于崩溃启动时的现场（现场见会话快照）。
            appendLine("== 导出时各存档的 MOD 配置 ==")
            if (state.loading || !state.hasAccess) {
                appendLine("MOD 列表尚未就绪或没有读取权限。")
            } else {
                val byId = state.mods.associateBy { it.id }
                val existing = state.saveSlots.filter { it.hasSave }
                if (existing.isEmpty()) appendLine("当前没有已建立的存档。")
                for (s in existing) {
                    val enabled = state.slotMods[s.index]?.enabledIds.orEmpty()
                    appendLine("存档 ${s.index + 1}（${s.meta.estateName.ifBlank { "-" }}）：启用 MOD ${enabled.size} 个")
                    enabled.forEach { id ->
                        val m = byId[id]
                        if (m != null) appendLine("  ${m.originalName} [${m.id}] ${m.version}") else appendLine("  $id")
                    }
                }
            }
            appendLine("== $title ==")
        }
        file.bufferedWriter().use {
            it.write(DdLog.sanitize(header))
            it.write(text) // read() 已对原文脱敏，和面板使用同一个快照。
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Darkest $title")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "导出$title")
    }
}
