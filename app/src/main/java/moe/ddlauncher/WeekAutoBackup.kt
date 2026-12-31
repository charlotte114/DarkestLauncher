package moe.ddlauncher

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * 游戏内周自动备份的运行时调度（开关、跨进程状态、补做与失败提示）。
 *
 * 事件来源（[GameWeekWatcher]，运行在 :nx 进程）与漏抓补做（主进程回前台 / 游戏进程退出事件）
 * 最终都走同一个 [WeekAutoBackupCore] 状态机，并在同一槽位跨进程锁内执行：
 * - 手动 `_manual` 与安全池不受本功能开关影响；
 * - 周自动只在开关开启时执行，且主进程补做还要求游戏 `:nx` 未运行、启动器没有正在进行的存档操作。
 */
object WeekAutoBackup {

    /** 状态变化回调（主进程 AppViewModel 注册用于刷新界面提示卡；:nx 进程里为 null）。 */
    @Volatile var onStateChanged: (() -> Unit)? = null

    /** 主进程启动器忙闲检查（launchJob / saveBusy 等），由 AppViewModel 注册；:nx 进程里保持默认 false。 */
    @Volatile var busyCheck: () -> Boolean = { false }

    @Volatile private var stateDir: File? = null

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "week-backup-runtime").apply { isDaemon = true }
    }

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        CrossProcessLock.defaultLockDir = File(app.filesDir, "save-locks")
        stateDir = File(app.filesDir, "week-auto-backup")
    }

    internal fun initForTests(filesDir: File) {
        CrossProcessLock.defaultLockDir = File(filesDir, "save-locks")
        stateDir = File(filesDir, "week-auto-backup")
    }

    internal fun resetForTests() {
        stateDir = null
        CrossProcessLock.defaultLockDir = null
    }

    private fun stateStore(): WeekBackupStateStore? = stateDir?.let { WeekBackupStateStore(it) }

    private fun stateStore(ctx: Context): WeekBackupStateStore {
        init(ctx)
        return WeekBackupStateStore(stateDir!!)
    }

    fun isEnabled(ctx: Context): Boolean = runCatching { stateStore(ctx).isEnabled() }.getOrDefault(true)

    fun visibleFailure(ctx: Context): WeekFailure? = runCatching { stateStore(ctx).visibleFailure() }.getOrNull()

    fun dismissFailure(ctx: Context, timestamp: Long) {
        runCatching { stateStore(ctx).dismissFailure(timestamp) }
        onStateChanged?.invoke()
    }

    /** 在槽位锁内自动重置基准（SlotSaveRepo.clearSlot 内部直接调用，覆盖所有 clearSlot 调用方）。 */
    fun resetSlotBaselineDirect(slot: Int) {
        stateStore()?.setLastWeek(slot, null)
    }

    /**
     * 还原/导入覆盖存档后，在槽位锁内把周基准对齐到新落盘的周数（不立即打 zip）。
     * 这样之后推进到新存档的下一周时判定为「前进」，不会被旧周数误判成回滚而降基准。
     * 未初始化状态目录（如纯 JVM 单测未注入）时静默跳过。
     */
    fun alignBaselineToCurrentDisk(slot: Int) {
        val state = stateStore() ?: return
        val dir = SlotSaveRepo.slotDir(slot)
        val w = if (File(dir, "persist.game.json").isFile) SaveMetaReader.readWeek(dir) else -1
        state.setLastWeek(slot, WeekTriggerPolicy.alignOnEnable(w))
    }

    /** 整库覆盖后调用：对全部已知槽位在各槽位锁内对齐基准（锁顺序 L_root → L_slot → L_state）。 */
    fun alignAllBaselinesToCurrentDisk() {
        if (stateStore() == null) return
        for (slot in discoverSlotIndices()) {
            SlotSaveRepo.withSlotLock(slot) { alignBaselineToCurrentDisk(slot) }
        }
    }

    /**
     * 设置开关。打开时按当前磁盘有效周数对齐基准（不立即补打当前周基线、不追溯关闭期间周数），
     * 关闭后不再产生新的周自动包，直到重新打开并推进到下一周。
     */
    fun setEnabled(ctx: Context, enabled: Boolean) {
        init(ctx)
        val app = ctx.applicationContext
        val state = stateStore(app)
        if (!enabled) {
            state.setEnabledFlag(false)
            DdLog.i(app, "save", "week auto backup disabled by user")
            onStateChanged?.invoke()
            return
        }
        // 先在开关仍为关闭的状态下逐槽对齐基准（期间事件触发会因开关关闭直接跳过，不会边对齐边打包），
        // 全部对齐完再置为开启，消除「开关已开但基准还是旧值」的竞态窗口。
        state.setEnabledFlag(false)
        for (slot in discoverSlotIndices()) {
            SlotSaveRepo.withSlotLock(slot) {
                alignBaselineToCurrentDisk(slot)
            }
        }
        state.setEnabledFlag(true)
        DdLog.i(app, "save", "week auto backup enabled by user, baseline aligned")
        onStateChanged?.invoke()
    }

    /**
     * 异步请求一次「池存量收敛 + 漏抓补最新」检查。
     * 若触发时 `:nx` 尚在退出收尾（ExitToLauncher 先拉起主界面约 300ms 后才杀 :nx）或启动器正忙，
     * 则在专用单线程 IO executor 上做有上限的间隔重查（最多 20 秒；只查进程存活与 busy 标志，绝不读盘/读周数）。
     * 单线程 executor 天然串行：后来的请求排在后面，若前一轮等待已补做完成，后续请求会立即空转返回，
     * 不存在 CAS 释放空窗导致请求丢失的问题。
     */
    fun requestCatchUpAsync(ctx: Context) {
        val app = ctx.applicationContext
        executor.execute {
            runCatching {
                init(app)
                convergePools(app)
                if (!tryCatchUp(app)) {
                    var remaining = 10
                    while (remaining-- > 0) {
                        Thread.sleep(2_000L)
                        if (tryCatchUp(app)) break
                    }
                }
            }.onFailure { DdLog.e(app, "save", it) }
            onStateChanged?.invoke()
        }
    }

    fun catchUpSync(ctx: Context) {
        init(ctx)
        convergePools(ctx)
        tryCatchUp(ctx)
        onStateChanged?.invoke()
    }

    private fun convergePools(ctx: Context) {
        if (!hasStorageAccess(ctx)) return
        // 池保留上限与周自动开关无关：手动池永久留，安全池（含旧 before-launch）每目录留 10 份。
        runCatching { SlotSaveRepo.enforceAllRetention() }.onFailure { DdLog.e(ctx, "save", it) }
    }

    /** 可立即执行补做（或开关关闭/无权限无需补做）时执行并返回 true；需等待游戏退出/空闲或有槽位未完成时返回 false。 */
    private fun tryCatchUp(ctx: Context): Boolean {
        if (!hasStorageAccess(ctx) || !stateStore(ctx).isEnabled()) return true
        if (busyCheck() || gameProcessAlive(ctx)) return false
        var allCompleted = true
        for (slot in discoverSlotIndices()) {
            SlotSaveRepo.withSlotLock(slot) {
                if (!busyCheck() && !gameProcessAlive(ctx)) {
                    processSlotLocked(ctx, slot, requireGameExited = true)
                } else {
                    allCompleted = false
                }
            }
        }
        return allCompleted
    }

    /** 由 :nx 进程里的 FileObserver 静默去抖后调用；游戏运行中也允许打包（有锁与防撕裂校验）。 */
    fun processObservedSlot(ctx: Context, slot: Int) {
        init(ctx)
        if (!hasStorageAccess(ctx)) return
        SlotSaveRepo.withSlotLock(slot) {
            processSlotLocked(ctx, slot, requireGameExited = false)
        }
        onStateChanged?.invoke()
    }

    private fun processSlotLocked(ctx: Context, slot: Int, requireGameExited: Boolean) {
        val state = stateStore(ctx)
        if (requireGameExited && (busyCheck() || gameProcessAlive(ctx))) return
        if (!state.isEnabled()) return

        val slotDir = SlotSaveRepo.slotDir(slot)
        val hasSave = File(slotDir, "persist.game.json").isFile
        val observedWeek = if (hasSave) SaveMetaReader.readWeek(slotDir) else -1

        val result = WeekAutoBackupCore.execute(
            stateStore = state,
            slot = slot,
            hasSave = hasSave,
            observedWeek = observedWeek,
            maxAttempts = 3,
            pack = { targetWeek ->
                if (requireGameExited && (busyCheck() || gameProcessAlive(ctx))) {
                    throw WeekRunAbortException("补做过程中游戏启动或有存档操作，延后到下次事件")
                }
                val snap = SlotSaveRepo.create(slot, SaveRetention.REASON_WEEK_AUTO, targetWeek)
                DdLog.i(ctx, "save", "week auto backup ok slot=$slot week=$targetWeek ${snap.file.name}")
            },
        )
        when (result.outcome) {
            WeekRunOutcome.PACKED -> if (result.errorMessage != null) {
                DdLog.e(ctx, "save", IOException("周自动备份已生成但状态提交异常（存档 ${slot + 1}）：${result.errorMessage}"))
            } else {
                DdLog.i(ctx, "save", "week auto backup committed slot=$slot week=${result.targetWeek}")
            }
            WeekRunOutcome.FAILED -> DdLog.e(
                ctx, "save",
                IOException("周自动备份失败（存档 ${slot + 1} 第 ${result.targetWeek} 周）：${result.errorMessage}"),
            )
            else -> Unit
        }
    }

    private fun discoverSlotIndices(): List<Int> {
        val found = sortedSetOf(0, 1, 2)
        val root = SlotSaveRepo.slotDir(0).parentFile ?: Game.saveDir()
        val profileRe = Regex("""profile_(\d+)""")
        for (f in root.listFiles().orEmpty()) {
            if (!f.isDirectory) continue
            val m = profileRe.matchEntire(f.name) ?: continue
            val idx = m.groupValues[1].toIntOrNull() ?: continue
            if (idx in 0..31) found.add(idx)
        }
        return found.toList()
    }

    private fun hasStorageAccess(ctx: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
    } else {
        ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun gameProcessAlive(ctx: Context): Boolean {
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return false
        val name = "${ctx.packageName}:nx"
        return am.runningAppProcesses.orEmpty().any { it.processName == name }
    }
}
