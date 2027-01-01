package moe.ddlauncher

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import java.io.File
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

class AppViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        const val LAUNCHER_VERSION = BuildConfig.LAUNCHER_VERSION

        /** 用户点过「忽略这个版本」的那个版本号 */
        private const val KEY_SKIP_UPDATE = "skip_update_version"

        /**
         * 搜索硬超时。正常网络 1~3 秒就出结果；这个上限只兜「CM 两次重连 + 网页兜底」的
         * 最坏情况——压到 30 秒会把兜底请求从中间掐断，反而变成「明明上游能搜到，这里报错」。
         */
        private const val SEARCH_TIMEOUT_MS = 45_000L
    }

    data class Ui(
        val loading: Boolean = true,
        val mods: List<ModInfo> = emptyList(),
        val launchError: String? = null,
        val operationError: String? = null,
        val repairTargets: List<RepairTarget> = emptyList(),
        val busy: String? = null,
        val hasAccess: Boolean = false,
        val packInstalled: Boolean = false,
        val packSize: Long = 0L,
        val packProgress: String? = null,
        val versionName: String = "",
        /** 已导入数据包对应的游戏版本（2.2.1 / 2.2.2 …）；读不出来就是 null */
        val gameVersion: String? = null,
        val launcherUpdate: LauncherUpdate.Status = LauncherUpdate.Status(),
        /**
         * 启动时自动检查到的、值得弹窗提示的新版本。
         * 已经「忽略这个版本」或者当前就是最新时保持 null，界面就不会弹。
         */
        val updatePrompt: LauncherUpdate.Release? = null,
        /** 用户点过「忽略这个版本」的版本号（空 = 没忽略）；设置页可撤销 */
        val skipUpdateVersion: String = "",
        /** 工坊更新检查：mod 目录名 → 工坊最新 time_updated */
        val updates: Map<String, Long> = emptyMap(),
        val updateBusy: Boolean = false,
        /** 更新 / 检查进行中的一句话，显示在列表顶部 */
        val updateStatus: String? = null,
        /** 存档快照列表（新的在前） */
        val snapshots: List<SaveRepo.Snapshot> = emptyList(),
        val saveBusy: Boolean = false,
        val weekAutoBackupEnabled: Boolean = true,
        val weekBackupFailure: WeekFailure? = null,
        /** 整库备份操作的结果 */
        val saveNote: String? = null,
        /** 当前打开的单槽位备份面板里的快照与槽号 */
        val slotSnaps: List<SaveRepo.Snapshot> = emptyList(),
        val slotSnapsSlot: Int = -1,
        val slotSaveNote: String? = null,
        /** mods 备份快照列表（新的在前） */
        val modsSnaps: List<ModsBackup.Snapshot> = emptyList(),
        val modsBackupBusy: Boolean = false,
        /** 清理下载缓存的结果，显示在设置页那张卡里 */
        val cacheNote: String? = null,
        val cacheBusy: Boolean = false,
        /** 自定义分组（纯标签）：组列表 + 归属 + 组内顺序 + 下载目标组 */
        val groups: ModGroups.Snapshot = ModGroups.Snapshot(),
        /** 各存档槽位（含空槽占位索引）列表 */
        val saveSlots: List<SaveSlots.Slot> = emptyList(),
        /** 槽号 → 该存档自己的 MOD 状态（启用 id 有序列表 + 完整列表顺序） */
        val slotMods: Map<Int, SlotMods.State> = emptyMap(),
        /** 最近一次打开/回前台/下拉同步检查后仍未同步的槽号 → 原因（空 = 全部已同步） */
        val modSyncIssues: Map<Int, String> = emptyMap(),
        /** 最近一次 MOD 同步检查时间戳（0 = 尚未检查） */
        val modSyncCheckedAt: Long = 0L,
        /** 槽号 → 启用的 DLC id 列表（已有存档读 persist.game.json 根 dlc；新档读启动器预选） */
        val slotDlc: Map<Int, List<String>> = emptyMap(),
        /** 新档预填存档名（键为槽号） */
        val newSaveNames: Map<Int, String> = emptyMap(),
        /** 新档预选难度模式（`game_mode` 值） */
        val newSaveModes: Map<Int, String> = emptyMap(),
    )

    private val repo = ModRepo()
    private val importer = ZipImport(repo)
    private val groupStore = ModGroups(app)
    private val aliasStore = ModAliases(app)
    private val newSavePrefs get() = getApplication<Application>().getSharedPreferences("new_save_cfg", 0)

    private val weekBackupBusyCheck: () -> Boolean = {
        launchJob?.isActive == true || toggleJob?.isActive == true ||
            _state.value.saveBusy || _state.value.busy != null ||
            _state.value.packProgress != null || _state.value.modsBackupBusy ||
            _ws.value.downloading
    }

    private val weekBackupStateListener: () -> Unit = {
        viewModelScope.launch {
            refreshWeekBackupStatus()
            val openSlot = _state.value.slotSnapsSlot
            if (openSlot in 0 until SlotSaveRepo.MAX_SLOTS) loadSlotSnapshots(openSlot)
            if (_state.value.snapshots.isNotEmpty()) loadSnapshots()
        }
    }

    init {
        // 加速通道需要 Context 拿开关和日志；失败就静默退回直连
        runCatching { WorkshopRepo.init(app) }
        migrateLegacyPendingOrders()
        runCatching {
            WeekAutoBackup.init(app)
            WeekAutoBackup.busyCheck = weekBackupBusyCheck
            WeekAutoBackup.onStateChanged = weekBackupStateListener
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (WeekAutoBackup.onStateChanged === weekBackupStateListener) WeekAutoBackup.onStateChanged = null
        if (WeekAutoBackup.busyCheck === weekBackupBusyCheck) WeekAutoBackup.busyCheck = { false }
    }

    /** 旧版把“还没建档的预排顺序”存在 `slot_pending` prefs 里，迁移进统一的 ModGroups 配置后清掉旧键。 */
    private fun migrateLegacyPendingOrders() {
        runCatching {
            val legacy = getApplication<Application>().getSharedPreferences("slot_pending", 0)
            if (legacy.all.isEmpty()) return
            groupStore.invalidate()
            val snap = groupStore.snapshot()
            legacy.all.forEach { (k, v) ->
                if (!k.startsWith("p")) return@forEach
                val slot = k.removePrefix("p").toIntOrNull() ?: return@forEach
                val ids = (v as? String).orEmpty().split('\n').filter { it.isNotBlank() }
                if (ids.isEmpty()) return@forEach
                val state = SlotMods.State(snap.slotEnabledOf(slot) ?: ids, snap.slotOrderOf(slot).ifEmpty { ids })
                check(groupStore.setSlotMods(slot, state, pending = true))
            }
            legacy.edit().clear().apply()
            groupStore.invalidate()
        }.onFailure { DdLog.e(getApplication(), "modorder", it) }
    }

    private val _state = MutableStateFlow(
        Ui(
            newSaveNames = readAllNewSaveNames(),
            newSaveModes = readAllNewSaveModes(),
        )
    )

    private fun readAllNewSaveNames(): Map<Int, String> {
        val out = HashMap<Int, String>()
        for ((k, v) in newSavePrefs.all) {
            if (k.startsWith("name_")) {
                k.removePrefix("name_").toIntOrNull()?.let { s -> (v as? String)?.let { out[s] = it } }
            }
        }
        return out
    }

    private fun readAllNewSaveModes(): Map<Int, String> {
        val out = HashMap<Int, String>()
        for ((k, v) in newSavePrefs.all) {
            if (k.startsWith("mode_")) {
                k.removePrefix("mode_").toIntOrNull()?.let { s -> out[s] = GameDlc.sanitizeMode((v as? String).orEmpty()) }
            }
        }
        return out
    }
    val state: StateFlow<Ui> = _state.asStateFlow()

    fun hasStorageAccess(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        getApplication<Application>().checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * 启动时的加载分两段，先出界面再补细节：
     *  1) 快：扫 mods 目录、读分组、读版本记录、读缓存的容量 —— 只碰几百个小文件，几十毫秒；
     *  2) 慢：容量兜底统计（遍历上万个文件）、版本补齐（可能要翻 Download 里的几 GB 包）——
     *     这些放到界面出来之后再跑，别挡着列表显示。
     * 以前这两段是一个事务，慢的那步会把 mod 列表和数据包卡片一起拖住，看起来就是「启动卡一下」。
     */
    private var refreshJob: kotlinx.coroutines.Job? = null
    private var statsJob: kotlinx.coroutines.Job? = null
    private var statsVerifiedAt: Long? = null

    fun refresh(reuseStats: Boolean = false) {
        if (launchJob?.isActive == true || _state.value.packProgress != null || _state.value.saveBusy) return
        statsJob?.cancel()
        // 开关连点、切回前台时旧扫描可能更晚完成，取消旧协程，禁止它回填过期统计。
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            toggleJob?.join()
            val ctx = getApplication<Application>()
            val access = hasStorageAccess()
            _state.update { it.copy(hasAccess = access, loading = true, versionName = versionName()) }
            if (!access) {
                _state.update {
                    it.copy(
                        loading = false, mods = emptyList(),
                        saveSlots = emptyList(), slotMods = emptyMap(), slotDlc = emptyMap(),
                        modSyncIssues = emptyMap(),
                    )
                }
                return@launch
            }

            val t0 = android.os.SystemClock.elapsedRealtime()
            val fast = withContext(Dispatchers.IO) {
                repo.ensureDir()
                val hidden = repo.hideLegacyDisabled()
                if (hidden > 0) DdLog.i(ctx, "mods", "启用过滤：隐藏 $hidden 个旧禁用目录")
                val mods = repo.withCounts(scanMods(), _state.value.mods)
                // 每次打开 / 回前台 / 下拉：检查所有已建档正式槽位的 MOD 是否与启动器显示配置同步。
                // Save & Exit 回启动器会比 :nx 退出早约 300ms，先给最多 3 秒正常退出宽限；仍存活则只读检查不写盘。
                val beforeGroups = groupStore.also { it.invalidate() }.snapshot()
                val beforeSlots = SaveSlots.list()
                val beforeSlotMods = computeAllSlotMods(mods, beforeSlots, beforeGroups)
                val syncReport = try {
                    if (gameProcessAlive()) {
                        withTimeoutOrNull(3000L) {
                            while (gameProcessAlive()) delay(100L)
                        }
                    }
                    ModSyncCheck.runOnOpen(
                        mods = mods,
                        slotStates = beforeSlotMods,
                        isGameRunning = { gameProcessAlive() },
                        onPresetCleared = { slot -> groupStore.clearSlotPresets(slot) },
                    ).also { DdLog.i(ctx, "modorder", it.summary) }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    DdLog.e(ctx, "modorder", t)
                    null
                }
                // 仅在确实改写了存档或清了已建档槽预设时重扫槽位；其余情况直接复用第一次结果，避免双倍 FUSE 读盘
                val touchedSlots = syncReport != null && (
                    syncReport.repaired.isNotEmpty() ||
                        syncReport.alreadySynced.any { it in beforeGroups.slotPreset }
                )
                val groups = if (touchedSlots) groupStore.snapshot() else beforeGroups
                val slotInfo = if (touchedSlots) SaveSlots.list() else beforeSlots
                val slotMods = if (touchedSlots) computeAllSlotMods(mods, slotInfo, groups) else beforeSlotMods
                val slotDlc = computeAllSlotDlc(slotInfo, groups)
                val installed = DataPack.isInstalled(ctx)
                SlotScanBundle(
                    mods = mods,
                    slots = slotInfo,
                    slotMods = slotMods,
                    slotDlc = slotDlc,
                    installed = installed,
                    // 导入时记下的数；没有就先用 0，界面显示「容量统计中」，后台补
                    size = if (installed) DataPack.cachedSize(ctx) else 0L,
                    version = if (installed) DataPack.version(ctx) else null,
                    groups = groups,
                    syncIssues = syncReport?.issues ?: emptyMap(),
                )
            }
            ensureActive()
            _state.update {
                it.copy(
                    loading = false,
                    mods = fast.mods,
                    packInstalled = fast.installed,
                    packSize = fast.size,
                    gameVersion = fast.version,
                    groups = fast.groups,
                    saveSlots = fast.slots,
                    slotMods = fast.slotMods,
                    modSyncIssues = fast.syncIssues,
                    modSyncCheckedAt = System.currentTimeMillis(),
                    slotDlc = fast.slotDlc,
                    newSaveNames = readAllNewSaveNames(),
                    newSaveModes = readAllNewSaveModes(),
                )
            }
            // 未同步问题弹窗按问题签名去重：同一未解决问题不会在连续刷新后重复轰炸
            val issues = fast.syncIssues
            if (issues.isNotEmpty()) {
                val sig = issues.toSortedMap().entries.joinToString(";") { (k, v) -> "$k:$v" }
                if (sig != lastSyncIssueSignature) {
                    lastSyncIssueSignature = sig
                    operationError(
                        "检测到 MOD 配置与存档未同步：\n" +
                            issues.entries.sortedBy { it.key }.joinToString("\n") { "存档 ${it.key + 1}：${it.value}" }
                    )
                }
            } else {
                lastSyncIssueSignature = null
            }
            DdLog.i(
                ctx, "perf",
                "首屏 ${android.os.SystemClock.elapsedRealtime() - t0}ms mods=${fast.mods.size} " +
                    "pack=${fast.installed}"
            )
            // 短时间切回前台仅统计有变化的目录，手动刷新和导入始终重算。
            val recent = statsVerifiedAt?.let { t0 - it in 0L..30_000L } == true
            updateStatistics(fast.mods, all = !reuseStats || !recent)

            if (!fast.installed) return@launch
            // 容量：有记录就不再扫；没有才统计一次，统计完顺手存下来
            if (fast.size <= 0) {
                val size = withContext(Dispatchers.IO) { DataPack.sizeOf(ctx) { ensureActive() } }
                if (size > 0) {
                    DataPack.storeSize(ctx, size)
                    _state.update { it.copy(packSize = size) }
                }
                DdLog.i(
                    ctx, "perf",
                    "容量统计 +${android.os.SystemClock.elapsedRealtime() - t0}ms size=$size"
                )
            }

            // 版本：只有在完全没有记录时才去 Download 里翻包，翻到了再补上
            if (fast.version == null) {
                val ver = withContext(Dispatchers.IO) {
                    runCatching { DataPack.recoverVersion(ctx) }.getOrNull()
                }
                if (ver != null) _state.update { it.copy(gameVersion = ver) }
                DdLog.i(
                    ctx, "perf",
                    "版本补齐 +${android.os.SystemClock.elapsedRealtime() - t0}ms ver=${ver ?: "无"}"
                )
            }
        }
    }

    private fun updateStatistics(mods: List<ModInfo>, all: Boolean) {
        statsJob?.cancel()
        if (all) statsVerifiedAt = null
        val targets = if (all) mods else mods.filter { it.fileCount < 0 || it.sizeBytes < 0L }
        if (targets.isEmpty()) return
        statsJob = viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            val ctx = getApplication<Application>()
            val analysis = try {
                withContext(Dispatchers.IO) { repo.analyze(targets) { ensureActive() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DdLog.e(ctx, "modfiles", e)
                return@launch
            }
            _state.update { ui ->
                val patched = ui.mods.map { mod ->
                    val stats = analysis.stats[mod.id] ?: return@map mod
                    mod.copy(fileCount = stats.files, sizeBytes = stats.bytes)
                }
                ui.copy(mods = patched)
            }
            if (all) statsVerifiedAt = SystemClock.elapsedRealtime()
            DdLog.i(ctx, "perf", "MOD 统计 ${targets.size}/${mods.size} 耗时 ${SystemClock.elapsedRealtime() - started}ms")
        }
    }

    private fun scanMods(strict: Boolean = false): List<ModInfo> {
        val aliases = aliasStore.load()
        return repo.scan(strict).map { mod ->
            aliases[mod.id]?.let { mod.copy(customName = it) } ?: mod
        }
    }

    private data class SlotScanBundle(
        val mods: List<ModInfo>,
        val slots: List<SaveSlots.Slot>,
        val slotMods: Map<Int, SlotMods.State>,
        val slotDlc: Map<Int, List<String>>,
        val installed: Boolean,
        val size: Long,
        val version: String?,
        val groups: ModGroups.Snapshot,
        val syncIssues: Map<Int, String> = emptyMap(),
    )

    /** 计算所有已知槽位各自的 MOD 状态（纯读内存里已有的 slot.meta，不额外扫盘）。 */
    private fun computeAllSlotMods(
        mods: List<ModInfo>,
        slots: List<SaveSlots.Slot>,
        snap: ModGroups.Snapshot,
    ): Map<Int, SlotMods.State> {
        return slots.associate { it.index to resolveSlotMods(mods, it, snap) }
    }

    private fun resolveSlotMods(mods: List<ModInfo>, slot: SaveSlots.Slot, snap: ModGroups.Snapshot) =
        SlotMods.resolve(
            mods = mods, hasSave = slot.hasSave, saveModNames = slot.meta.modNames,
            savedOrder = snap.slotOrderOf(slot.index), savedEnabled = snap.slotEnabledOf(slot.index),
            presetDirty = slot.index in snap.slotPreset, saveModRefs = slot.meta.modRefs,
        )

    private fun readSlotForEdit(index: Int): SaveSlots.Slot? {
        val slot = _state.value.saveSlots.firstOrNull { it.index == index } ?: return null
        if (slot.hasSave != SaveSlots.gameFile(index).isFile) {
            operationError("存档已变化，请刷新后重试。")
            return null
        }
        if (!slot.hasSave) return slot
        val meta = SaveMetaReader.read(slot.dir, previousProgress = slot.meta)
        return slot.copy(meta = meta, modCount = meta.modNames.size)
    }

    private fun publishSlot(index: Int) {
        val slot = readSlotForEdit(index) ?: return
        val snap = groupStore.snapshot()
        _state.update { ui ->
            val slots = ui.saveSlots.map { if (it.index == index) slot else it }
            ui.copy(
                groups = snap, saveSlots = slots,
                slotMods = ui.slotMods + (index to resolveSlotMods(ui.mods, slot, snap)),
                slotDlc = computeAllSlotDlc(slots, snap),
            )
        }
    }

    /** 各槽位的启用 DLC id 列表：已建档以 `persist.game.json` 的 `dlc` 为准；未建档读启动器预选（默认全开）。 */
    private fun computeAllSlotDlc(
        slots: List<SaveSlots.Slot>,
        snap: ModGroups.Snapshot,
    ): Map<Int, List<String>> {
        return slots.associate { slot ->
            slot.index to if (slot.hasSave) GameDlc.sanitize(slot.meta.dlcNames)
            else snap.slotDlcOf(slot.index) ?: GameDlc.DEFAULT_IDS
        }
    }

    fun setNewSaveName(slot: Int, name: String) {
        val clean = name.take(32)
        newSavePrefs.edit().putString("name_$slot", clean).apply()
        _state.update { it.copy(newSaveNames = it.newSaveNames + (slot to clean)) }
    }

    fun setNewSaveMode(slot: Int, mode: String) {
        val dlc = _state.value.slotDlc[slot] ?: GameDlc.DEFAULT_IDS
        val clean = GameDlc.sanitizeModeForDlc(mode, dlc)
        newSavePrefs.edit().putString("mode_$slot", clean).apply()
        _state.update { it.copy(newSaveModes = it.newSaveModes + (slot to clean)) }
    }

    /** 为新档或已有存档设置启用的 DLC 列表：新档记预设；已有档立即写进它的 `persist.game.json` 根 `dlc`。 */
    fun setDlcForSlot(slot: Int, ids: List<String>) = editDlc(slot) { _, mode -> GameDlc.selection(ids, mode) }

    fun setDlcEnabledForSlot(slot: Int, dlcId: String, enable: Boolean) = editDlc(slot) { current, mode ->
        GameDlc.toggle(current, dlcId, enable, mode)
    }

    private fun editDlc(slot: Int, change: (List<String>, String?) -> List<String>) = enqueueSlotEdit {
        withContext(Dispatchers.IO) {
            val target = readSlotForEdit(slot) ?: return@withContext
            val current = if (target.hasSave) GameDlc.sanitize(target.meta.dlcNames)
                else groupStore.snapshot().slotDlcOf(slot) ?: GameDlc.DEFAULT_IDS
            val next = change(current, target.meta.gameMode.takeIf { target.hasSave })
            if (current == next) return@withContext
            if (target.hasSave) {
                val write = ModOrderSync.writeDlc(next, slot)
                DdLog.i(getApplication(), "dlc", write.summary)
                if (write.skipped.isNotEmpty()) operationError("存档 ${slot + 1} 的 DLC 保存失败。")
            } else if (groupStore.setSlotDlc(slot, next)) {
                val mode = _state.value.newSaveModes[slot] ?: GameDlc.DEFAULT_MODE
                val fixed = GameDlc.sanitizeModeForDlc(mode, next)
                if (fixed != mode) {
                    newSavePrefs.edit().putString("mode_$slot", fixed).apply()
                    _state.update { it.copy(newSaveModes = it.newSaveModes + (slot to fixed)) }
                }
            } else operationError("无法保存 DLC 预设。")
            publishSlot(slot)
        }
    }

    /** 上次已弹窗提示过的未同步问题签名（避免连续刷新重复弹同一个错） */
    private var lastSyncIssueSignature: String? = null

    /**
     * 这里只返回启动器自己的版本。
     * APK 的 versionName 固定是 2.2.1（和内置运行时对齐，避免第三方工具误判更新），
     * 但游戏版本要以「这次导入的数据包」为准，见 Ui.gameVersion。
     */
    private fun versionName(): String = "启动器 $LAUNCHER_VERSION"

    fun checkLauncherUpdate() {
        checkLauncherUpdate(prompt = false)
    }

    /**
     * 检查启动器更新。
     *
     * [prompt] = true 是启动时那个自动检查：有新版本就设 [Ui.updatePrompt] 让界面弹窗；
     * 用户点过「忽略这个版本」的版本不再弹（见 [dismissUpdatePrompt]）。
     * 手动点设置里的「检查更新」走 prompt = false，只更新设置页那一块状态。
     */
    fun checkLauncherUpdate(prompt: Boolean) {
        // 预览包使用独立包名，fork 标签包的签名也可能与上游不同。
        if (!BuildConfig.UPSTREAM_UPDATES || _state.value.launcherUpdate.busy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            // 启动时静默检查：别把「正在检查」的文案塞进设置页，用户还没打开它
            if (!prompt) {
                _state.update {
                    it.copy(
                        launcherUpdate = LauncherUpdate.Status(
                            checking = true,
                            message = "正在检查 GitHub Releases…",
                        ),
                    )
                }
            }
            val result = withContext(Dispatchers.IO) {
                runCatching { LauncherUpdate.latest() }
            }
            result.onSuccess { release ->
                val newer = LauncherUpdate.isNewer(release.version, LAUNCHER_VERSION)
                val skipped = skippedVersion()
                _state.update {
                    it.copy(
                        launcherUpdate = it.launcherUpdate.copy(
                            checking = false,
                            release = release.takeIf { newer },
                            message = if (newer) {
                                "发现新版本 ${release.version}"
                            } else {
                                "当前已是最新版本 $LAUNCHER_VERSION"
                            },
                            isError = false,
                        ),
                        updatePrompt = if (newer && prompt && release.version != skipped) release else it.updatePrompt,
                    )
                }
                DdLog.i(
                    ctx, "update",
                    "launcher current=$LAUNCHER_VERSION latest=${release.version} newer=$newer " +
                        "prompt=$prompt skipped=${skipped.ifEmpty { "-" }}",
                )
            }.onFailure { e ->
                // 启动时的静默检查失败不打扰用户（没网是常态），只落日志
                if (!prompt) {
                    _state.update {
                        it.copy(
                            launcherUpdate = it.launcherUpdate.copy(
                                checking = false,
                                message = "检查更新失败：${FailText.of(e)}",
                                isError = true,
                            ),
                        )
                    }
                }
                DdLog.e(ctx, "update", e)
            }
        }
    }

    /** 用户关掉更新弹窗（「以后再说」）：这次不装了，下次启动还会提示 */
    fun dismissUpdatePrompt() {
        _state.update { it.copy(updatePrompt = null) }
    }

    /** 用户选了「忽略这个版本」：记下版本号，以后不再为它弹窗 */
    fun dismissUpdatePromptForever() {
        val version = _state.value.updatePrompt?.version ?: return
        settings.edit().putString(KEY_SKIP_UPDATE, version).apply()
        DdLog.i(getApplication(), "update", "skip version=$version")
        _state.update { it.copy(updatePrompt = null, skipUpdateVersion = version) }
    }

    private fun skippedVersion(): String =
        settings.getString(KEY_SKIP_UPDATE, "").orEmpty().trim()

    /** 设置页显示用：用户之前「忽略」掉的那个版本，空 = 没忽略过 */
    fun skippedUpdateVersion(): String = skippedVersion()

    /** 取消「忽略这个版本」，下次启动重新提示 */
    fun clearSkippedUpdateVersion() {
        settings.edit().remove(KEY_SKIP_UPDATE).apply()
        DdLog.i(getApplication(), "update", "clear skipped version")
        _state.update { it.copy(skipUpdateVersion = "") }
        note("已取消忽略，下次启动会重新提示")
    }

    /** 从弹窗直接下载安装：弹窗留着显示进度，下完（成功或失败）再关掉 */
    fun installUpdateFromPrompt() {
        val release = _state.value.updatePrompt ?: return
        _state.update { it.copy(launcherUpdate = it.launcherUpdate.copy(release = release)) }
        downloadLauncherUpdate()
    }

    fun downloadLauncherUpdate() {
        val status = _state.value.launcherUpdate
        if (status.busy) return
        val release = status.release ?: return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val ready = status.readyPath?.let(::File)?.takeIf { it.isFile }
                ?: LauncherUpdate.cachedFile(ctx, release).takeIf { it.isFile }
            if (ready != null) {
                val err = LauncherUpdate.install(ctx, ready)
                _state.update {
                    it.copy(
                        launcherUpdate = it.launcherUpdate.copy(
                            readyPath = ready.absolutePath,
                            message = err ?: "已打开系统安装器，按提示完成覆盖安装",
                            isError = err != null,
                        ),
                    )
                }
                return@launch
            }

            _state.update {
                it.copy(
                    launcherUpdate = it.launcherUpdate.copy(
                        downloading = true,
                        progress = 0,
                        message = "正在下载 ${release.version}…",
                        isError = false,
                    ),
                )
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    LauncherUpdate.download(ctx, release) { pct ->
                        _state.update {
                            it.copy(
                                launcherUpdate = it.launcherUpdate.copy(
                                    progress = pct,
                                    message = "正在下载 ${release.version}… $pct%",
                                ),
                            )
                        }
                    }
                }
            }
            result.onSuccess { file ->
                _state.update {
                    it.copy(
                        // 装上了就没什么可提示的，把启动弹窗收掉，别压在安装器后面
                        updatePrompt = null,
                        launcherUpdate = it.launcherUpdate.copy(
                            downloading = false,
                            progress = 100,
                            readyPath = file.absolutePath,
                            message = "下载完成，正在打开安装器…",
                        ),
                    )
                }
                val err = LauncherUpdate.install(ctx, file)
                _state.update {
                    it.copy(
                        launcherUpdate = it.launcherUpdate.copy(
                            message = err ?: "已打开系统安装器，按提示完成覆盖安装",
                            isError = err != null,
                        ),
                    )
                }
                DdLog.i(ctx, "update", "launcher downloaded ${file.absolutePath}")
            }.onFailure { e ->
                _state.update {
                    it.copy(
                        launcherUpdate = it.launcherUpdate.copy(
                            downloading = false,
                            progress = null,
                            message = "下载更新失败：${FailText.of(e)}",
                            isError = true,
                        ),
                    )
                }
                DdLog.e(ctx, "update", e)
                note("更新下载失败：${FailText.of(e)}（设置 → 启动器更新，可看详情或去发布页手动下）")
            }
        }
    }

    // ---------- MOD 预转换 ----------

    private suspend fun preconvertBeforeLaunch(
        ctx: android.content.Context,
        dirs: List<File>,
    ) {
        // 只有真的开始转（超过 1.5 秒）才显示进度，避免每次都闪一下；
        // 正常情况下只会处理缺标记的 MOD，界面只显示「正在启动游戏…」。
        val t0 = android.os.SystemClock.elapsedRealtime()
        var progressShown = false
        val summary = withContext(Dispatchers.IO) {
            ModPreconvert.prepareBatch(
                ctx,
                targets = dirs,
                onProgress = { done, total, name ->
                    val slow = progressShown || android.os.SystemClock.elapsedRealtime() - t0 > 1500
                    if (slow) {
                        progressShown = true
                        _state.update { it.copy(busy = "准备 mod ${done + 1}/$total：$name") }
                    }
                },
            )
        }
        ModPreconvert.logSummary(ctx, "preconvert", summary)
        if (summary.failCount > 0) {
            DdLog.i(ctx, "preconvert", "启动前有 ${summary.failCount} 个转换失败，交给游戏启动时兜底")
        }
    }

    // ---------------- 每个存档独立的 MOD 启用与顺序（即时生效落盘，无手动同步） ----------------

    private fun enqueueSlotEdit(edit: suspend () -> Unit) {
        val ui = _state.value
        if (launchJob?.isActive == true || ui.modsBackupBusy || ui.saveBusy || ui.busy != null || !ui.hasAccess) return
        val previous = toggleJob
        val scan = refreshJob.takeIf { ui.loading }
        toggleJob = viewModelScope.launch {
            previous?.join()
            scan?.join()
            if (gameProcessAlive()) {
                operationError("请先退出游戏再修改存档。")
                return@launch
            }
            try {
                edit()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DdLog.e(getApplication(), "save", e)
                operationError("保存失败，请检查存档和存储权限。")
            }
        }
    }

    /** 为指定存档开启 / 关闭一个或多个 MOD（单个开关、全选开关、分组开关、多选批量共用）。 */
    fun setModsEnabledForSlot(slot: Int, ids: Collection<String>, enable: Boolean) {
        if (ids.isEmpty()) return
        val targets = ids.toSet()
        enqueueSlotEdit {
            applySlotModEdit(
                slot = slot,
                addIds = if (enable) targets else emptySet(),
                removeIds = if (enable) emptySet() else targets,
                reorder = null,
            )
        }
    }

    /**
     * 在指定存档的 MOD 页里拖动排序落库。
     * [visibleIds] 是拖动前列表实际显示的 id 顺序，[reorderedVisibleIds] 是拖动后的新顺序；
     * 被搜索 / 分组过滤隐藏的项保持原有相对位置，启用项之间的相对顺序就是游戏加载顺序。
     */
    fun reorderModsForSlot(slot: Int, visibleIds: List<String>, reorderedVisibleIds: List<String>) {
        if (visibleIds == reorderedVisibleIds) return
        val before = visibleIds.toList()
        val after = reorderedVisibleIds.toList()
        enqueueSlotEdit {
            applySlotModEdit(slot, emptySet(), emptySet(), reorder = before to after)
        }
    }

    /**
     * 串行执行一次某槽位的 MOD 修改：更新启动器该槽位的配置，并在存档已存在时立即写入
     * `persist.game.json`（新档还没文件时记入预设，建好后自动落盘）。全程不弹「同步」提示。
     */
    private suspend fun applySlotModEdit(
        slot: Int,
        addIds: Set<String>,
        removeIds: Set<String>,
        reorder: Pair<List<String>, List<String>>?,
    ) {
        val ctx = getApplication<Application>()
        withContext(Dispatchers.IO) {
            if (gameProcessAlive()) {
                operationError("游戏仍在运行，请先退出游戏后再调整存档的 MOD。")
                return@withContext
            }
            val mods = _state.value.mods
            val target = readSlotForEdit(slot) ?: return@withContext
            val cur = resolveSlotMods(mods, target, groupStore.snapshot())
            val next = when {
                reorder != null -> cur.reorder(reorder.first, reorder.second)
                addIds.isNotEmpty() -> cur.toggle(addIds, true)
                else -> cur.toggle(removeIds, false)
            }
            if (next == cur) return@withContext
            if (target.hasSave && next.enabledIds != cur.enabledIds) {
                val byId = mods.associateBy { it.id }
                val write = ModOrderSync.write(next.enabledIds.map { byId.getValue(it) }, slot, cur.missingNames)
                DdLog.i(ctx, "modorder", write.summary)
                write.notes.forEach { DdLog.i(ctx, "modorder", it) }
                if (write.skipped.isNotEmpty()) {
                    operationError("存档 ${slot + 1} 的 MOD 保存失败" + (write.reason?.let { "：$it" } ?: ""))
                    publishSlot(slot)
                    return@withContext
                }
            }
            // 已建档且已写盘（或仅调未启用项显示顺序）→ 非预设；未建档 → 记入 slotPreset 待写，
            // 建档后回启动器刷新会自动补写（导入/还原存档前本就会先 clearSlotPresets，不会污染导入档）。
            if (!groupStore.setSlotMods(slot, next, pending = !target.hasSave)) {
                operationError("无法保存 MOD 预设和列表顺序。")
            }
            publishSlot(slot)
        }
    }

    private fun operationError(message: String) {
        _state.update { it.copy(operationError = message) }
        note(message)
    }

    fun dismissOperationError() = _state.update { it.copy(operationError = null) }

    private fun canReplaceFiles(): Boolean {
        val ui = _state.value
        if (launchJob?.isActive == true || ui.packProgress != null || ui.busy != null ||
            ui.saveBusy || ui.modsBackupBusy || ui.updateBusy || _ws.value.downloading) {
            operationError("还有文件正在处理，请稍后重试。")
            return false
        }
        if (gameProcessAlive()) {
            operationError("游戏仍在运行，请退出游戏后重试。")
            return false
        }
        return true
    }

    fun importDataPack(uri: Uri) {
        if (!canReplaceFiles()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(packProgress = "准备中…") }
            try {
                refreshJob?.cancelAndJoin()
                statsJob?.cancelAndJoin()
                val result = withContext(Dispatchers.IO) {
                    DataPack.install(ctx, uri) { p ->
                        ensureActive()
                        _state.update {
                            it.copy(packProgress = "${DataPack.gb(p.bytes)} · ${p.current.takeLast(36)}")
                        }
                    }
                }
                if (result.ok) note("数据包：${result.message}") else operationError(result.message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                operationError("导入失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                _state.update { it.copy(packProgress = null) }
                refresh()
            }
        }
    }

    /** 扫 Download 目录找数据包，找到就自动导入；找不到提示去下载 */
    fun checkAndImportDataPack() {
        if (!canReplaceFiles()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(busy = "正在检查 Download 目录…") }
            val found = withContext(Dispatchers.IO) { DataPack.findInDownloads() }
            if (found == null) {
                _state.update { it.copy(busy = null) }
                operationError("Download 目录里没找到可导入的安装包，请用「导入数据包」选择原版 APK。")
                return@launch
            }
            note("数据包检查：找到 ${found.name}，开始导入")
            _state.update { it.copy(busy = null) }
            importDataPack(android.net.Uri.fromFile(found))
        }
    }

    fun removeDataPack() {
        if (!canReplaceFiles()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(busy = "正在删除数据包…") }
            refreshJob?.cancelAndJoin()
            statsJob?.cancelAndJoin()
            val ok = withContext(Dispatchers.IO) { DataPack.remove(ctx) }
            _state.update { it.copy(busy = null) }
            if (ok) note("数据包已删除") else operationError("删除未完成，请查看运行日志。")
            refresh()
        }
    }

    // 串行执行 MOD 修改与拖动落库；launchGame 会 join 它，保证点完开关立刻启动也按最新配置进游戏。
    private var toggleJob: kotlinx.coroutines.Job? = null

    fun delete(info: ModInfo) = deleteMany(listOf(info))

    /**
     * 多选批量删除：一次删掉选中的所有 mod。
     * 每个 mod 单独走一遍删除流程（目录、转换备份、别名、工坊安装记录），
     * 中途某个失败不影响其他，最后统一报结果。
     */
    fun deleteMany(infos: List<ModInfo>) {
        if (infos.isEmpty() || !canReplaceFiles()) return
        viewModelScope.launch {
            _state.update { it.copy(busy = "正在删除 ${infos.size} 个 MOD…") }
            toggleJob?.join()
            var failed = 0
            for (info in infos) {
                val ok = withContext(Dispatchers.IO) { repo.delete(info) }
                if (ok) {
                    aliasStore.remove(info.id)
                    val key = prefs.all.keys.firstOrNull {
                        it.startsWith("dir_") && prefs.getString(it, null) in setOf(info.id, info.dir.name)
                    }
                    if (key != null) {
                        prefs.edit().remove(key.removePrefix("dir_")).remove(key).apply()
                    }
                } else {
                    failed++
                }
            }
            loadWorkshopInstalled()
            _state.update { it.copy(busy = null) }
            if (failed > 0) operationError("有 $failed 个 MOD 未能删除，请检查文件权限。")
            else note("已删除 ${infos.size} 个 MOD")
            refresh()
        }
    }

    /**
     * 只改启动器里的显示名称。空名称会删除自定义项，回到 project.xml 的原名。
     * mod 文件夹名和存档里的 Title 都不动，避免破坏加载顺序和游戏识别。
     */
    fun renameMod(id: String, name: String): Boolean {
        val mod = _state.value.mods.firstOrNull { it.id == id } ?: return false
        val clean = ModAliases.normalize(name)
        val alias = if (clean.isBlank() || clean == mod.originalName) "" else clean
        val ok = aliasStore.set(id, alias)
        if (!ok) {
            note("保存自定义名称失败：$id")
            return false
        }
        _state.update { ui ->
            val mods = ui.mods.map {
                if (it.id == id) it.copy(customName = alias) else it
            }
            ui.copy(mods = mods)
        }
        note("自定义名称 ${mod.originalName} -> ${alias.ifBlank { mod.originalName }}", "mods")
        return true
    }

    // ---------------- 自定义分组 ----------------

    /** 分组只是标签，不改任何存档的 MOD 启用与加载顺序，也不触发任何写档动作。 */
    private fun syncGroups() {
        _state.update { it.copy(groups = groupStore.snapshot()) }
    }

    fun createGroup(name: String): Boolean {
        val group = groupStore.createGroup(name) ?: return false
        DdLog.i(getApplication(), "grp", "create ${group.name}")
        syncGroups()
        return true
    }

    fun renameGroup(id: String, name: String): Boolean {
        val ok = groupStore.renameGroup(id, name)
        if (ok) syncGroups()
        return ok
    }

    fun deleteGroup(id: String) {
        groupStore.deleteGroup(id)
        DdLog.i(getApplication(), "grp", "delete $id")
        syncGroups()
    }

    fun moveModsToGroup(ids: List<String>, groupId: String?) {
        if (ids.isEmpty()) return
        groupStore.assign(ids, groupId)
        DdLog.i(getApplication(), "grp", "move ${ids.size} -> ${groupId ?: "-"}")
        syncGroups()
    }

    fun setDownloadGroup(groupId: String?) {
        groupStore.setDownloadTarget(groupId)
        syncGroups()
    }

    fun moveGroup(from: Int, to: Int) {
        groupStore.moveGroups(from, to)
        syncGroups()
    }

    /** 新下载/新装进来的 mod 归到「下载目标组」；本来就属于某个组的（覆盖安装）不动 */
    private fun groupNewInstall(dirName: String?) {
        if (dirName.isNullOrBlank()) return
        val snap = groupStore.snapshot()
        val target = snap.downloadTarget ?: return
        if (!snap.exists(target)) return
        if (snap.groupOf(dirName).isNotEmpty()) return
        groupStore.assign(listOf(dirName), target)
        DdLog.i(getApplication(), "grp", "install $dirName -> ${snap.nameOf(target)}")
    }

    fun importZips(uris: List<Uri>) {
        if (uris.isEmpty() || !canReplaceFiles()) return
        viewModelScope.launch {
            _state.update { it.copy(busy = "正在导入 MOD…") }
            toggleJob?.join()
            val ctx = getApplication<Application>()
            val outcomes = ArrayList<ImportOutcome>()
            for ((index, uri) in uris.withIndex()) {
                _state.update { it.copy(busy = "正在导入 ${index + 1}/${uris.size}") }
                val outcome = withContext(Dispatchers.IO) {
                    importer.import(ctx, uri) { done, total ->
                        _state.update {
                            it.copy(busy = "正在导入 ${index + 1}/${uris.size} · $done/$total")
                        }
                    }
                }
                outcomes.add(outcome)
            }
            val ok = outcomes.count { it.ok }
            val fail = outcomes.filterNot { it.ok }
            val summary = buildString {
                append("导入完成：成功 $ok 个")
                if (fail.isNotEmpty()) {
                    append("，失败 ${fail.size} 个（")
                    append(fail.take(2).joinToString("；") { "${it.name}：${it.detail}" })
                    if (fail.size > 2) append(" 等")
                    append("）")
                }
                if (ok > 0) append("，进游戏时自动转换")
            }
            _state.update { it.copy(busy = null) }
            if (fail.isEmpty()) note(summary) else operationError(summary)
            refresh()
        }
    }

    /**
     * 界面上的 Toast / Snackbar 已全部去掉：这些原本要弹出来的话只写进日志，
     * 想看就去设置 → 查看日志，平时不打扰。
     */
    private fun note(message: String, tag: String = "ui") {
        runCatching { DdLog.i(getApplication(), tag, message) }
    }

    // ---------------- 存档快照 ----------------

    fun openSaveBackups(slot: Int?) {
        _state.update { it.copy(saveNote = null, slotSaveNote = null) }
        viewModelScope.launch { refreshWeekBackupStatus() }
        if (slot == null) loadSnapshots() else loadSlotSnapshots(slot)
    }

    private fun loadSnapshots() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { SaveRepo.enforceRetention() }
                runCatching { SaveRepo.list() }.getOrDefault(emptyList())
            }
            _state.update { it.copy(snapshots = list) }
        }
    }

    private suspend fun refreshWeekBackupStatus() {
        val ctx = getApplication<Application>()
        val (enabled, failure) = withContext(Dispatchers.IO) {
            WeekAutoBackup.isEnabled(ctx) to WeekAutoBackup.visibleFailure(ctx)
        }
        _state.update { it.copy(weekAutoBackupEnabled = enabled, weekBackupFailure = failure) }
    }

    /** 启动器回前台（事件触发）：先同步开关/失败提示状态，再异步做一次池收敛与周漏抓补做。 */
    fun onLauncherForeground() {
        val ctx = getApplication<Application>()
        viewModelScope.launch { refreshWeekBackupStatus() }
        WeekAutoBackup.requestCatchUpAsync(ctx)
    }

    fun setWeekAutoBackupEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            withContext(Dispatchers.IO) {
                runCatching { WeekAutoBackup.setEnabled(ctx, enabled) }
                    .onFailure { DdLog.e(ctx, "save", it) }
            }
            refreshWeekBackupStatus()
        }
    }

    fun dismissWeekBackupFailure() {
        val ts = _state.value.weekBackupFailure?.timestamp ?: return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            withContext(Dispatchers.IO) { runCatching { WeekAutoBackup.dismissFailure(ctx, ts) } }
            refreshWeekBackupStatus()
        }
    }

    fun backupSaves() {
        if (_state.value.saveBusy) return
        viewModelScope.launch {
            _state.update { it.copy(saveBusy = true, saveNote = null) }
            toggleJob?.join()
            val r = withContext(Dispatchers.IO) { runCatching { SaveRepo.create("manual") } }
            _state.update { it.copy(saveBusy = false, saveNote = if (r.isSuccess) "已备份全部存档" else null) }
            r.onSuccess { s ->
                DdLog.i(getApplication(), "save", "backup ok ${s.file.name} ${s.sizeBytes}")
                loadSnapshots()
                note("已备份存档：${s.file.name}")
            }.onFailure {
                DdLog.e(getApplication(), "save", it)
                operationError("备份失败：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    /** 从文件管理器挑来的 zip 导入存档（覆盖前自动备份，导入的包也存一份快照） */
    fun importSave(uri: Uri) {
        if (!canReplaceFiles()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(saveBusy = true, saveNote = null) }
            awaitSlotEdits()
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val tmp = File(ctx.cacheDir, "import-save-${System.currentTimeMillis()}.zip")
                    try {
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            tmp.outputStream().use { input.copyTo(it) }
                        } ?: throw IllegalStateException("读不到这个文件（可能已被移走，或没有读取权限）")
                        check(groupStore.clearSlotPresets()) { "无法清除待写入的 MOD 预设" }
                        SaveRepo.importFrom(tmp)
                    } finally {
                        tmp.delete()
                    }
                }
            }
            _state.update { it.copy(saveBusy = false, saveNote = if (r.isSuccess) "已导入全部存档" else null) }
            r.onSuccess { snap ->
                DdLog.i(ctx, "save", "import ok ${snap.file.name} ${snap.sizeBytes}")
                loadSnapshots()
                refresh(reuseStats = true)
                note("已导入存档，覆盖前的存档留成了「导入前自动备份」")
            }.onFailure {
                DdLog.e(ctx, "save", it)
                operationError("导入失败：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    fun restoreSave(id: String) {
        if (!canReplaceFiles()) return
        val snap = _state.value.snapshots.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            _state.update { it.copy(saveBusy = true, saveNote = null) }
            awaitSlotEdits()
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    check(groupStore.clearSlotPresets()) { "无法清除待写入的 MOD 预设" }
                    SaveRepo.restore(snap)
                }
            }
            _state.update { it.copy(saveBusy = false, saveNote = if (r.isSuccess) "已还原 ${snap.timeText} 的备份" else null) }
            r.onSuccess {
                DdLog.i(getApplication(), "save", "restore ok ${snap.file.name}")
                loadSnapshots()
                refresh(reuseStats = true)
                note("已还原 ${snap.timeText} 的存档（旧存档另存了一份）")
            }.onFailure {
                DdLog.e(getApplication(), "save", it)
                operationError("还原失败：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    /** 导出某份存档：treeUri 为 null 时导出到 Download/DarkestSaves/ */
    fun exportSave(id: String, treeUri: Uri?) {
        val snap = _state.value.snapshots.firstOrNull { it.id == id } ?: return
        if (_state.value.saveBusy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(saveBusy = true, saveNote = null) }
            val r = withContext(Dispatchers.IO) { runCatching { SaveRepo.exportTo(ctx, snap, treeUri) } }
            _state.update {
                it.copy(
                    saveBusy = false,
                    saveNote = r.fold(
                        onSuccess = { path -> "已导出到 $path" },
                        onFailure = { e -> "导出失败：${e.message ?: e.javaClass.simpleName}" },
                    ),
                )
            }
            r.onSuccess { DdLog.i(ctx, "save", "export ok $id -> $it") }
                .onFailure { DdLog.e(ctx, "save", it) }
        }
    }

    fun deleteSave(id: String) {
        if (_state.value.saveBusy) return
        val snap = _state.value.snapshots.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            _state.update { it.copy(saveBusy = true, saveNote = null) }
            val result = withContext(Dispatchers.IO) { runCatching { SaveRepo.delete(snap) } }
            _state.update { it.copy(saveBusy = false) }
            result.onFailure { operationError(it.message ?: "删除备份失败。") }
            loadSnapshots()
        }
    }

    // ---------------- 单存档位管理（直达 / 备份 / 还原 / 导入 / 导出 / 清空） ----------------

    /** 进入 saveBusy 后不再接收开关操作，等正在写的配置结束，防止覆盖刚还原的存档。 */
    private suspend fun awaitSlotEdits() {
        refreshJob?.cancelAndJoin()
        toggleJob?.join()
        _state.update { it.copy(loading = false) }
    }

    private fun loadSlotSnapshots(slot: Int) {
        _state.update { ui -> if (ui.slotSnapsSlot == slot) ui else ui.copy(slotSnapsSlot = slot, slotSnaps = emptyList()) }
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { SlotSaveRepo.enforceRetention(slot) }
                runCatching { SlotSaveRepo.list(slot) }.getOrDefault(emptyList())
            }
            _state.update { if (it.slotSnapsSlot == slot) it.copy(slotSnaps = list) else it }
        }
    }

    fun backupSlot(slot: Int) {
        if (_state.value.saveBusy) return
        viewModelScope.launch {
            _state.update { it.copy(saveBusy = true, slotSaveNote = null) }
            toggleJob?.join()
            val r = withContext(Dispatchers.IO) { runCatching { SlotSaveRepo.create(slot, "manual") } }
            _state.update { it.copy(saveBusy = false) }
            r.onSuccess { snap ->
                DdLog.i(getApplication(), "save", "slot $slot backup ok ${snap.file.name} ${snap.sizeBytes}")
                loadSlotSnapshots(slot)
                refresh(reuseStats = true)
                _state.update { it.copy(slotSaveNote = "已备份存档 ${slot + 1}（${SaveRepo.sizeText(snap.sizeBytes)}）") }
            }.onFailure { e ->
                DdLog.e(getApplication(), "save", e)
                operationError("备份存档 ${slot + 1} 失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun restoreSlotSave(slot: Int, id: String) {
        if (!canReplaceFiles()) return
        val snap = _state.value.slotSnaps.firstOrNull { it.id == id && _state.value.slotSnapsSlot == slot } ?: return
        viewModelScope.launch {
            _state.update { it.copy(saveBusy = true, slotSaveNote = null) }
            awaitSlotEdits()
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    check(groupStore.clearSlotPresets(slot)) { "无法清除待写入的 MOD 预设" }
                    SlotSaveRepo.restore(slot, snap.file)
                }
            }
            _state.update { it.copy(saveBusy = false) }
            r.onSuccess {
                DdLog.i(getApplication(), "save", "slot $slot restore ok ${snap.file.name}")
                loadSlotSnapshots(slot)
                refresh(reuseStats = true)
                _state.update { it.copy(slotSaveNote = "已还原 ${snap.timeText} 的备份") }
            }.onFailure { e ->
                DdLog.e(getApplication(), "save", e)
                operationError("还原到存档 ${slot + 1} 失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun importSlotSave(slot: Int, uri: Uri) {
        if (!canReplaceFiles()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(saveBusy = true, slotSaveNote = null) }
            awaitSlotEdits()
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val tmp = File(ctx.cacheDir, "import-slot-$slot-${System.currentTimeMillis()}.zip")
                    try {
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            tmp.outputStream().use { input.copyTo(it, 65536) }
                        } ?: throw IllegalStateException("读不到这个文件（可能已被移走，或没有读取权限）")
                        check(groupStore.clearSlotPresets(slot)) { "无法清除待写入的 MOD 预设" }
                        SlotSaveRepo.importFrom(ctx, slot, tmp)
                    } finally {
                        tmp.delete()
                    }
                }
            }
            _state.update { it.copy(saveBusy = false) }
            r.onSuccess {
                DdLog.i(ctx, "save", "slot $slot import ok")
                loadSlotSnapshots(slot)
                refresh(reuseStats = true)
                _state.update { it.copy(slotSaveNote = "已导入到存档 ${slot + 1}") }
            }.onFailure { e ->
                DdLog.e(ctx, "save", e)
                operationError("导入到存档 ${slot + 1} 失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun exportSlotSave(slot: Int, id: String, treeUri: Uri?) {
        val snap = _state.value.slotSnaps.firstOrNull { it.id == id && _state.value.slotSnapsSlot == slot } ?: return
        if (_state.value.saveBusy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(saveBusy = true, slotSaveNote = null) }
            val r = withContext(Dispatchers.IO) { runCatching { SlotSaveRepo.exportTo(ctx, slot, snap, treeUri) } }
            _state.update {
                it.copy(
                    saveBusy = false,
                    slotSaveNote = r.fold(
                        onSuccess = { path -> "已导出到 $path" },
                        onFailure = { e -> "导出失败：${e.message ?: e.javaClass.simpleName}" },
                    ),
                )
            }
        }
    }

    fun deleteSlotSave(slot: Int, id: String) {
        if (_state.value.saveBusy) return
        val snap = _state.value.slotSnaps.firstOrNull { it.id == id && _state.value.slotSnapsSlot == slot } ?: return
        viewModelScope.launch {
            _state.update { it.copy(saveBusy = true, slotSaveNote = null) }
            val result = withContext(Dispatchers.IO) { runCatching { SlotSaveRepo.deleteSnapshot(slot, snap) } }
            _state.update { it.copy(saveBusy = false) }
            result.onFailure { operationError(it.message ?: "删除备份失败。") }
            loadSlotSnapshots(slot)
        }
    }

    /** 清空某个槽位的游戏存档（先自动安全备份再清，不影响其它槽位和全局设置；重置周自动基准，保留旧周包供救回）。 */
    fun deleteGameSlot(slot: Int) {
        if (!canReplaceFiles()) return
        viewModelScope.launch {
            _state.update { it.copy(saveBusy = true) }
            awaitSlotEdits()
            val r = withContext(Dispatchers.IO) {
                runCatching { SlotSaveRepo.clearSlot(slot) }
            }
            _state.update { it.copy(saveBusy = false) }
            r.onSuccess { hadBackup ->
                groupStore.clearSlotModConfig(slot)
                newSavePrefs.edit().remove("name_$slot").remove("mode_$slot").apply()
                refresh(reuseStats = true)
                DdLog.i(getApplication(), "save", "slot $slot cleared hadData=$hadBackup")
            }.onFailure { e ->
                DdLog.e(getApplication(), "save", e)
                operationError("清空存档 ${slot + 1} 失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    // ---------------- Mods 备份 ----------------
    // mods 在 media 目录，卸载 App 会被连删（丢过一次 14 个 mod），所以必须能备份到 Documents。

    fun loadModsSnapshots() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { ModsBackup.list() }.getOrDefault(emptyList())
            }
            _state.update { it.copy(modsSnaps = list) }
        }
    }

    fun backupMods() {
        if (_state.value.modsBackupBusy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(modsBackupBusy = true) }
            toggleJob?.join()
            val r = withContext(Dispatchers.IO) { runCatching { ModsBackup.create() } }
            _state.update { it.copy(modsBackupBusy = false) }
            r.onSuccess { s ->
                DdLog.i(ctx, "modsbackup", "ok ${s.id} ${SaveRepo.sizeText(s.sizeBytes)}")
                loadModsSnapshots()
                note("mods 已备份（${SaveRepo.sizeText(s.sizeBytes)}），存在 Documents/${Game.modBackups}")
            }.onFailure {
                DdLog.e(ctx, "modsbackup", it)
                operationError("备份失败：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    /** 还原 mods 备份：整目录换入，游戏开着会因文件被占用失败，弹窗里已提醒 */
    fun restoreModsBackup(id: String) {
        if (!canReplaceFiles()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val snap = _state.value.modsSnaps.firstOrNull { it.id == id } ?: return@launch
            _state.update { it.copy(modsBackupBusy = true, busy = "正在还原 mods…") }
            toggleJob?.join()
            refreshJob?.cancelAndJoin()
            statsJob?.cancelAndJoin()
            val r = withContext(Dispatchers.IO) { runCatching { ModsBackup.restore(snap) } }
            _state.update { it.copy(modsBackupBusy = false, busy = null) }
            r.onSuccess {
                DdLog.i(ctx, "modsbackup", "restore ok ${snap.id}")
                loadModsSnapshots()
                refresh()
                note("mods 已还原自 ${snap.timeText} 的备份")
            }.onFailure {
                DdLog.e(ctx, "modsbackup", it)
                operationError("还原失败：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    fun deleteModsBackup(id: String) {
        if (_state.value.modsBackupBusy) return
        viewModelScope.launch {
            val snap = _state.value.modsSnaps.firstOrNull { it.id == id } ?: return@launch
            _state.update { it.copy(modsBackupBusy = true) }
            val result = withContext(Dispatchers.IO) { runCatching { ModsBackup.delete(snap) } }
            _state.update { it.copy(modsBackupBusy = false) }
            result.onFailure { operationError(it.message ?: "删除 MOD 备份失败。") }
            loadModsSnapshots()
        }
    }

    /**
     * 存档备份/还原自检：写测试文件 → 备份 → 篡改 → 还原 → 校验 → 清理。
     * 只由 adb 入口触发（`-e selftest save`），正常使用永远不会跑到。
     * 存档目录第三方 App 读不到，端到端验证只能让 App 自己来。
     */
    fun saveSelfTest() {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val probe = java.io.File(Game.saveDir(), "profile_0/__selftest.txt")
                    probe.parentFile?.mkdirs()
                    probe.writeText("v1-original")
                    val snap = SaveRepo.create("manual")
                    probe.writeText("v2-modified")
                    SaveRepo.restore(snap)
                    val after = probe.readText()
                    probe.delete()
                    SaveRepo.delete(snap)
                    after
                }
            }
            result.onSuccess { text ->
                val ok = text == "v1-original"
                DdLog.i(ctx, "save", "selftest ${if (ok) "PASS" else "FAIL"} restored=[$text]")
                note(if (ok) "存档自检通过" else "存档自检失败：还原后是 $text")
            }.onFailure {
                DdLog.e(ctx, "save", it)
                note("存档自检失败：${it.message ?: it.javaClass.simpleName}")
            }
            loadSnapshots()
        }
    }

    // ---------------- 日志 ----------------

    /**
     * 游戏退出、启动器回到前台时调用。若上次启动没有正常结束且系统日志里有崩溃标记，
     * 自动生成报告并只写进日志；普通返回桌面/划掉进程不会误报。
     * 不自动弹窗，想看时走 设置 → 运行日志 → 崩溃诊断。
     */
    private var crashCheckJob: kotlinx.coroutines.Job? = null

    fun checkGameCrash() {
        crashCheckJob?.cancel()
        crashCheckJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            var result = withContext(Dispatchers.IO) { CrashLog.checkPending(ctx) }
            if (result.retryAfterMs > 0) {
                delay(result.retryAfterMs + 300)
                result = withContext(Dispatchers.IO) { CrashLog.checkPending(ctx) }
            }
            if (result.hasCrash && result.report != null) {
                // 只记日志，不自动弹出运行日志窗口
                note(
                    "检测到游戏异常退出，已生成崩溃诊断；" +
                        "设置 → 运行日志 → 崩溃诊断可查看",
                    "crash",
                )
            }
        }
    }

    /**
     * 崩溃排查模式：把「本次新增 / 版本变化」的 MOD 一次性关掉，并记下名单，
     * 方便确认问题后一键恢复。
     */
    fun disableSuspectMods() {
        if (!canReplaceFiles()) return
        val ctx = getApplication<Application>()
        val suspects = CrashLog.suspects(ctx)
        if (suspects.isEmpty()) {
            note(
                if (!CrashLog.hasGoodBaseline(ctx)) {
                    "还没有一次正常退出的基线，暂时无法判断新增 MOD"
                } else {
                    "本次 MOD 与上次正常退出一致，没有新增或版本变化"
                },
            )
            return
        }
        val names = suspects.map { it.dirName }.toSet()
        val previous = toggleJob
        toggleJob = viewModelScope.launch {
            previous?.join()
            val removedBySlot = withContext(Dispatchers.IO) {
                val slots = SaveSlots.list()
                val curMap = computeAllSlotMods(_state.value.mods, slots, groupStore.snapshot())
                val out = LinkedHashMap<Int, List<String>>()
                for ((slot, st) in curMap) {
                    val hit = st.enabledIds.filter { it in names }
                    if (hit.isNotEmpty()) out[slot] = hit
                }
                for ((slot, hit) in out) {
                    applySlotModEdit(slot, emptySet(), hit.toSet(), null)
                }
                out
            }
            if (removedBySlot.isEmpty()) {
                note("这些 MOD 在当前各存档里已经处于关闭状态")
                return@launch
            }
            runCatching {
                org.json.JSONObject().apply {
                    removedBySlot.forEach { (slot, ids) -> put(slot.toString(), org.json.JSONArray(ids)) }
                }.toString()
            }.onSuccess { saved ->
                ctx.getSharedPreferences("crash-debug", 0).edit()
                    .putString("suspect-disabled", saved)
                    .apply()
            }
            note("已在相关存档关闭：" + suspects.take(8).joinToString("、") { it.title.ifBlank { it.dirName } })
        }
    }

    /** 恢复上面「排查模式」临时在各存档里关闭的 MOD。 */
    fun restoreSuspectMods() {
        val ctx = getApplication<Application>()
        val prefs = ctx.getSharedPreferences("crash-debug", 0)
        val raw = prefs.getString("suspect-disabled", null)
        if (raw.isNullOrBlank()) {
            note("没有需要恢复的 MOD")
            return
        }
        val bySlot = HashMap<Int, Set<String>>()
        runCatching {
            val trimmed = raw.trim()
            if (trimmed.startsWith("{")) {
                val obj = org.json.JSONObject(trimmed)
                for (k in obj.keys()) {
                    val slot = k.toIntOrNull() ?: continue
                    val arr = obj.optJSONArray(k) ?: continue
                    val ids = (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.toSet()
                    if (ids.isNotEmpty()) bySlot[slot] = ids
                }
            } else {
                // 兼容旧版只存一个数组的记录：恢复到所有已存在的存档
                val arr = org.json.JSONArray(trimmed)
                val ids = (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.toSet()
                if (ids.isNotEmpty()) {
                    for (slot in _state.value.saveSlots.filter { it.hasSave }) bySlot[slot.index] = ids
                }
            }
        }
        if (bySlot.isEmpty()) {
            note("没有需要恢复的 MOD")
            return
        }
        if (!canReplaceFiles()) return
        val previous = toggleJob
        toggleJob = viewModelScope.launch {
            previous?.join()
            for ((slot, ids) in bySlot) applySlotModEdit(slot, ids, emptySet(), null)
            if (_state.value.operationError == null) {
                prefs.edit().remove("suspect-disabled").apply()
                note("已恢复排查时关闭的 MOD")
            }
        }
    }

    private fun wsNote(message: String) = note(message, "ws")

    /**
     * 工坊自检：把三条链路各自跑一遍并计时，用来区分「是网络的问题还是代码的问题」。
     * 思路来自 Sts2MobileLauncher 的 `SteamWorkshopCatalog.runDiagnostics()`。
     * 这个网络下 Steam 的 HTTPS 时常间歇性黑洞，没有这个东西只能靠猜。
     */
    fun runWorkshopSelfCheck() {
        if (_ws.value.selfCheckBusy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _ws.update { it.copy(selfCheckBusy = true, selfCheck = listOf("跑测试中…")) }
            val lines = mutableListOf<String>()
            fun add(s: String) {
                lines.add(s)
                _ws.update { it.copy(selfCheck = lines.toList()) }
            }

            // 1) Web API 元数据（可选，但要能连上 api.steampowered.com）
            val t1 = System.currentTimeMillis()
            runCatching { WorkshopRepo.details(840391233) }
                .onSuccess { add("① 元数据 API  OK ${System.currentTimeMillis() - t1}ms · ${it.title}") }
                .onFailure { add("① 元数据 API  失败 ${System.currentTimeMillis() - t1}ms · ${FailText.of(it)}") }

            // 2) CM 匿名握手（下载必须，走 wss:443）
            val t2 = System.currentTimeMillis()
            runCatching { WorkshopRepo.probeCm() }
                .onSuccess { add("② CM 握手  OK ${System.currentTimeMillis() - t2}ms · $it") }
                .onFailure { add("② CM 握手  失败 ${System.currentTimeMillis() - t2}ms · ${FailText.of(it)}") }

            // 3) 登录态 CM（订阅/带身份下载要用）
            val acc = SteamAuth.load(ctx)
            if (acc == null) {
                add("③ 登录态 CM  跳过（没登录 Steam）")
            } else {
                val t3 = System.currentTimeMillis()
                runCatching {
                    WorkshopRepo.mySubscriptionsViaCm(acc.toSession("DD Launcher"), page = 1, pageSize = 1)
                }.onSuccess {
                    add("③ 登录态 CM  OK ${System.currentTimeMillis() - t3}ms · 订阅 ${it.total} 条")
                }.onFailure {
                    add("③ 登录态 CM  失败 ${System.currentTimeMillis() - t3}ms · ${FailText.of(it)}")
                }
            }

            add("— 内置目录 ${WorkshopCatalog.items.size} 条（离线可用，不受网络影响）")
            add("— 并发抓块 ${chunkConcurrency()} · 登录 ${if (acc != null) acc.accountName else "未登录"}")
            lines.forEach { DdLog.i(ctx, "selfcheck", it) }
            _ws.update { it.copy(selfCheckBusy = false) }
        }
    }

    fun closeSelfCheck() = _ws.update { it.copy(selfCheck = null) }

    // ---------------- 工坊 ----------------

    data class WorkshopState(
        /** 输入框里的字。打字只改它，不动列表、不联网 */
        val queryDraft: String = "",
        /** 已提交的搜索词：只有点「搜索」/回车 才会从 queryDraft 落到这里 */
        val query: String = "",
        /** 当前列表（已按 query/tag/sort 过滤好） */
        val results: List<WorkshopCatalog.Entry> = emptyList(),
        /** 外部合集的原始条目；非空时列表以它为准，而不是内置目录 */
        val collectionEntries: List<WorkshopCatalog.Entry> = emptyList(),
        val item: WorkshopRepo.Item? = null,
        val looking: Boolean = false,
        val downloading: Boolean = false,
        val status: String = "",
        val detail: String = "",
        val progress: Float? = null,
        val error: String? = null,
        val installed: Map<Long, Long> = emptyMap(),
        val targetId: Long? = null,
        // 浏览
        val sort: WorkshopCatalog.Sort = WorkshopCatalog.Sort.Popular,
        val timeWindow: WorkshopCatalog.TimeWindow = WorkshopCatalog.TimeWindow.All,
        val tag: String? = null,
        val collection: String? = null,
        val visible: Int = 36,
        val catalogTotal: Int = 0,
        val builtAt: Long = 0L,
        val collections: List<WorkshopCatalog.CollectionInfo> = emptyList(),
        val topTags: List<Pair<String, Int>> = emptyList(),
        val loadingList: Boolean = false,
        val apiKey: String = "",
        val onlinePage: Int = 0,
        /** 联网搜索命中的总数（用来判断还能不能翻页） */
        val onlineTotal: Int = 0,
        val estimatedTotal: Boolean = false,
        /** 当前列表是不是联网搜索结果 */
        val onlineSource: Boolean = false,
        val onlineLoadingMore: Boolean = false,
        val pageFailed: Boolean = false,
        val resetScroll: Long = 0L,
        val showSettings: Boolean = false,
        // Steam 账号
        val loggedIn: Boolean = false,
        val accountName: String = "",
        val steamId: Long = 0L,
        /** Steam 公开资料：昵称 + 头像 URL。拉不到就留空，界面回退账号名 / 首字母 */
        val persona: String = "",
        val avatarUrl: String = "",
        val subsLoading: Boolean = false,
        val subscriptions: List<WorkshopCatalog.Entry> = emptyList(),
        val subsTotal: Int = 0,
        val showSubs: Boolean = false,
        val subscribing: Set<Long> = emptySet(),
        /** 并发抓块的条数，工坊设置里可调 */
        val chunkConcurrency: Int = 4,
        /** 工坊自检的逐行结果 */
        val selfCheck: List<String>? = null,
        val selfCheckBusy: Boolean = false,
    ) {
        val total: Int get() = results.size
        val shown: List<WorkshopCatalog.Entry> get() = if (visible >= results.size) results else results.subList(0, visible)
        val hasNextPage get() = onlineSource && onlinePage > 0 && results.size < onlineTotal
        val submittingSameQuery get() = loadingList && queryDraft.trim() == query
    }

    private val workshopList = LatestRequest()
    private val workshopDetail = LatestRequest()
    private val workshopProfile = LatestRequest()
    private var listLoadedAt = 0L
    private var warmupJob: kotlinx.coroutines.Job? = null
    private val _ws = MutableStateFlow(WorkshopState())
    val ws: StateFlow<WorkshopState> = _ws.asStateFlow()

    /** 工坊列表的滚动位置。进详情、去设置再返回时不跳回顶部。 */
    var wsListIndex = 0
    var wsListOffset = 0

    private val prefs get() = getApplication<Application>().getSharedPreferences("workshop", 0)

    private val settings get() = getApplication<Application>().getSharedPreferences("settings", 0)

    private val installedCheck = LatestRequest()

    fun loadWorkshopInstalled() {
        if (!hasStorageAccess()) return
        installedCheck.submit(viewModelScope, {
            withContext(Dispatchers.IO) {
                val all = prefs.all
                val dirs = installedWorkshopMap(all).values.associate { it.first to it.second }.toMutableMap()
                // 0.4 以前仅有工坊 ID 的记录没有路径可验证。
                for ((key, value) in all) {
                    val id = key.toLongOrNull() ?: continue
                    if ("dir_$id" !in all) dirs[id] = value as? Long ?: 0L
                }
                dirs.toMap()
            }
        }) { result -> result.onSuccess { installed -> _ws.update { it.copy(installed = installed) } } }
    }

    /**
     * 从工坊装过的 mod：mod 目录名 → (workshop id, 安装时的 time_updated)。
     * 只有走过工坊下载的 mod 才有这份记录，手动拖进来的 zip 没有，也就没法检查更新。
     */
    private fun installedWorkshopMap(all: Map<String, *> = prefs.all): Map<String, Pair<Long, Long>> {
        val out = LinkedHashMap<String, Pair<Long, Long>>()
        val root = Game.modsDir()
        all.forEach { (k, v) ->
            if (!k.startsWith("dir_")) return@forEach
            val id = k.removePrefix("dir_").toLongOrNull() ?: return@forEach
            val storedName = v as? String ?: return@forEach
            val name = ModRepo.logicalId(File(storedName))
            // 外部存储暂时不可用、开关改名中都可能短暂查不到，读取时不修改安装记录。
            val matched = matchInstalledModDir(root, name) ?: return@forEach
            val installedAt = (all[id.toString()] as? Long) ?: 0L
            out[matched] = id to installedAt
        }
        return out
    }

    /** 工坊记录可能来自改名前的禁用目录；真实路径统一成启动器界面的逻辑目录名。 */
    private fun matchInstalledModDir(root: File, name: String): String? {
        if (name.isBlank() || name != name.trim() || '/' in name || '\\' in name) return null
        if (File(root, name).isDirectory) return name
        if (File(root, ModRepo.DISABLED_PREFIX + name).isDirectory) return name
        return null
    }

    /** 主界面「检查工坊更新」：批量问一次工坊的 time_updated，比本地记录新就算有更新 */
    fun checkModUpdates() {
        if (_state.value.updateBusy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(updateBusy = true, updateStatus = "检查工坊更新…") }
            val map = withContext(Dispatchers.IO) { installedWorkshopMap() }
            if (map.isEmpty()) {
                _state.update { it.copy(updateBusy = false, updateStatus = "没有从工坊安装的 MOD", updates = emptyMap()) }
                return@launch
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val byId = map.values.map { it.first }.distinct()
                        .chunked(50)
                        .flatMap { chunk -> retryIo { WorkshopRepo.detailsBatch(chunk) } }
                        .associateBy { it.id }
                    map.mapNotNull { (name, v) ->
                        val remote = byId[v.first]?.updated ?: return@mapNotNull null
                        if (remote > v.second) name to remote else null
                    }.toMap()
                }
            }
            _state.update { it.copy(updateBusy = false, updateStatus = null) }
            result.onSuccess { updates ->
                DdLog.i(ctx, "upd", "checked=${map.size} updates=${updates.size}")
                _state.update { it.copy(updates = updates) }
                note(if (updates.isEmpty()) "检查完了，${map.size} 个 mod 都是最新的" else "有 ${updates.size} 个 mod 可以更新")
            }.onFailure { e ->
                DdLog.e(ctx, "upd", e)
                note("检查更新失败：${FailText.of(e)}")
            }
        }
    }

    /** 主界面单个 mod「更新」：走和工坊页一样的下载，装回原来的目录名 */
    fun updateMod(dirName: String) {
        viewModelScope.launch {
            val entry = withContext(Dispatchers.IO) { installedWorkshopMap()[dirName] }
            if (entry == null) note("找不到 $dirName 对应的工坊条目")
            else installFromWorkshop(entry.first, dirName)
        }
    }

    /**
     * 按工坊 ID 下载并装进 mods —— 工坊更新、批量更新、以及 adb 调试入口都走这一条。
     * [preferDir] 传了就覆盖那个目录，不然按 prefs 里记的原目录覆盖，都没有就新建。
     */
    fun installFromWorkshop(id: Long, preferDir: String? = null) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            DdLog.i(ctx, "upd", "installFromWorkshop id=$id prefer=$preferDir")
            // 优先级：显式指定 > prefs 记的目录名 > 扫 project.xml 里的 PublishedFileId
            // 最后这条是为了 0.4.0 装过的老 mod —— 那时候还没记 dir_<id>，
            // 不兜底就会在前面加一份「标题 (2)」出来。
            val dirName = preferDir?.removePrefix(ModRepo.DISABLED_PREFIX)
                ?: prefs.getString("dir_$id", null)
                    ?.removePrefix(ModRepo.DISABLED_PREFIX)
                ?: withContext(Dispatchers.IO) {
                    runCatching {
                        repo.scan()
                            .filter { it.workshopId == id.toString() }
                            .minByOrNull { if (it.dir.name.endsWith(")")) 1 else 0 }
                            ?.dir?.name
                    }.getOrNull()
                }
            val label = dirName?.removePrefix(ModRepo.DISABLED_PREFIX) ?: "工坊 $id"
            _state.update { it.copy(updateBusy = true, updateStatus = "准备 $label") }
            val result = runCatching {
                performInstall(ctx, id, dirName) { text ->
                    _state.update { it.copy(updateStatus = "$label $text") }
                }
            }
            _state.update { it.copy(updateBusy = false, updateStatus = null) }
            result.onSuccess { res ->
                DdLog.i(ctx, "upd", "install id=$id dir=$dirName ok=${res.ok} msg=${res.message}")
                if (res.ok && dirName != null) {
                    val installedName = res.dirName ?: dirName
                    _state.update {
                        it.copy(updates = it.updates - dirName - installedName)
                    }
                }
                note(if (res.ok) res.message else "安装失败：${res.message}")
                refresh()
            }.onFailure { e ->
                DdLog.e(ctx, "upd", e)
                note("安装失败：${FailText.of(e)}")
            }
        }
    }

    /**
     * Steam 的 HTTPS 在这网络下是间歇性黑洞（TCP 能连、TLS 握手超时），
     * 单次请求经常 timeout，隔几百毫秒再试基本就过。只对「查元数据」这种无害请求用。
     */
    private suspend fun <T> retryIo(times: Int = 4, block: suspend () -> T): T {
        var last: Throwable? = null
        repeat(times) { i ->
            runCatching { block() }.onSuccess { return it }.onFailure {
                currentCoroutineContext().ensureActive()
                last = it
                DdLog.i(getApplication(), "retry", "attempt ${i + 1}/$times failed: ${it.javaClass.simpleName}")
            }
            if (i < times - 1) kotlinx.coroutines.delay(600L + i * 500L)
        }
        throw last ?: IllegalStateException("retry failed")
    }

    /** 真正的下载 + 安装，返回结果；不让异常穿透，交给调用方 runCatching */
    private suspend fun performInstall(
        ctx: Application,
        id: Long,
        preferDir: String?,
        onStatus: (String) -> Unit = {},
    ): WorkshopRepo.InstallResult = withContext(Dispatchers.IO) {
        val item = retryIo { WorkshopRepo.details(id) }
        DdLog.i(ctx, "upd", "resolved id=$id title=${item.title} size=${item.sizeBytes} updated=${item.updated}")
        // 只在确实登录着的时候才用账号态；否则走匿名，才能命中公开 CDN 回退
        val account = SteamAuth.load(ctx)?.takeIf { _ws.value.loggedIn }?.toSession("DD Launcher")
        val outDir = java.io.File(ctx.cacheDir, "workshop/$id")
        // 保留 .chunks 缓存以便续传/复用，只有装成功后才清
        outDir.mkdirs()
        WorkshopRepo.download(
            item, outDir, account, chunkConcurrency(), SteamIdentity.of(ctx),
        ).collect { ev ->
            when (ev) {
                is top.apricityx.workshop.workshop.DownloadEvent.Progress -> {
                    val ratio = ev.totalBytes?.takeIf { it > 0 }?.let {
                        (ev.writtenBytes.toFloat() / it).coerceIn(0f, 1f)
                    }
                    onStatus(
                        DataPack.gb(ev.writtenBytes) + (ratio?.let { r -> " ${(r * 100).toInt()}%" } ?: ""),
                    )
                }
                is top.apricityx.workshop.workshop.DownloadEvent.LogAppended ->
                    DdLog.i(ctx, "upd", ev.line)
                is top.apricityx.workshop.workshop.DownloadEvent.Failed ->
                    throw IllegalStateException(ev.message)
                else -> Unit
            }
        }
        val res = WorkshopRepo.install(ctx, repo, item, outDir, preferDir)
        if (res.ok) outDir.deleteRecursively()
        if (res.ok) {
            prefs.edit()
                .putLong(item.id.toString(), item.updated)
                .putString("dir_${item.id}", res.dirName ?: preferDir?.removePrefix(ModRepo.DISABLED_PREFIX))
                .apply()
        }
        res
    }

    /** 一次更新全部可更新的 mod，串行跑，别把带宽和 CM 连接挤爆 */
    fun updateAllMods() {
        val names = _state.value.updates.keys.toList()
        if (names.isEmpty() || _state.value.updateBusy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(updateBusy = true, updateStatus = "正在读取已安装的 MOD…") }
            val installed = withContext(Dispatchers.IO) { installedWorkshopMap() }
            var ok = 0
            var fail = 0
            names.forEachIndexed { idx, name ->
                _state.update { it.copy(updateBusy = true, updateStatus = "(${idx + 1}/${names.size}) 更新 $name") }
                val id = installed[name]?.first
                val r = if (id == null) Result.failure(IllegalStateException("找不到 $name 的工坊 ID"))
                else runCatching { performInstall(ctx, id, name) }
                if (r.getOrNull()?.ok == true) {
                    ok++
                    _state.update { it.copy(updates = it.updates - name) }
                } else {
                    fail++
                    DdLog.i(ctx, "upd", "batch $name failed: ${r.exceptionOrNull()?.message ?: r.getOrNull()?.message}")
                }
            }
            _state.update { it.copy(updateBusy = false, updateStatus = null) }
            note("批量更新完成：成功 $ok 个，失败 $fail 个")
            refresh()
        }
    }

    /** 进入工坊时加载本地配置，最近浏览的短列表可直接恢复。 */
    fun wsInit() {
        // 只保留最近一次成功的有限列表。再次提交搜索始终重新请求。
        if (listLoadedAt == 0L || SystemClock.elapsedRealtime() - listLoadedAt > 120_000L) {
            resetWorkshopResults()
        }
        _ws.update {
            it.copy(
                apiKey = settings.getString("steam_api_key", "").orEmpty(),
                chunkConcurrency = chunkConcurrency(),
            )
        }
        loadWorkshopInstalled()
        warmWorkshop()
    }

    private fun resetWorkshopResults() {
        workshopList.cancel()
        workshopDetail.cancel()
        listLoadedAt = 0L
        wsListIndex = 0
        wsListOffset = 0
        _ws.update {
            it.copy(
                results = emptyList(), collectionEntries = emptyList(), tag = null, collection = null,
                onlineSource = false, onlinePage = 0, onlineTotal = 0, showSubs = false,
                loadingList = false, onlineLoadingMore = false, pageFailed = false, subsLoading = false,
                looking = false, targetId = null, item = null, error = null,
                status = if (it.downloading) it.status else "", resetScroll = it.resetScroll + 1,
            )
        }
    }

    fun wsReload() = wsSearchOnline()

    fun wsSetTimeWindow(w: WorkshopCatalog.TimeWindow) {
        if (w == _ws.value.timeWindow) return
        _ws.update { it.copy(timeWindow = w) }
        refreshWorkshopBrowse()
    }

    fun wsLeave() {
        workshopList.cancel()
        workshopDetail.cancel()
        workshopProfile.cancel()
        warmupJob?.cancel()
        WorkshopCatalog.release()
        val state = _ws.value
        if (!state.onlineSource || state.results.size > 180 || state.onlinePage == 0) {
            resetWorkshopResults()
        } else {
            _ws.update { it.copy(loadingList = false, onlineLoadingMore = false, subsLoading = false,
                looking = false, item = null, targetId = null, error = null) }
        }
    }

    private fun recompute(keepVisible: Boolean = false) {
        val s = _ws.value
        val list = WorkshopCatalog.search(
            query = s.query,
            tag = null,
            collection = null,
            sort = s.sort,
            source = s.collectionEntries,
        )
        _ws.update {
            it.copy(results = list, visible = if (keepVisible) maxOf(it.visible, 36) else 36)
        }
    }

    /**
     * 输入框打字：只更新草稿。
     *
     * 这里以前每敲一个字就 `recompute()`，而 `recompute()` 会改 `results.size` /
     * `visible`，工坊页那个「滚到底自动翻页」的 LaunchedEffect 就被连锁唤醒，
     * 于是打一个字母就发一次联网请求 —— 用户看到的就是「自己拼字自己搜」。
     * 现在打字只落草稿，真正搜索由 [wsSubmitQuery]（搜索按钮 / 键盘回车）触发。
     */
    fun wsSetQuery(text: String) {
        _ws.update { it.copy(queryDraft = text, error = null) }
    }

    /** 提交搜索：把草稿落成正式搜索词，然后拉第一页 */
    fun wsSubmitQuery() {
        val text = _ws.value.queryDraft.trim()
        if (_ws.value.submittingSameQuery) return
        if (text != _ws.value.query || !_ws.value.onlineSource) resetWorkshopResults()
        _ws.update { it.copy(query = text, queryDraft = text, showSubs = false) }
        wsSearchOnline()
    }

    fun wsClearQuery() {
        resetWorkshopResults()
        _ws.update { it.copy(queryDraft = "", query = "") }
    }

    fun wsSetSort(sort: WorkshopCatalog.Sort) {
        if (sort == _ws.value.sort) return
        _ws.update { it.copy(sort = sort) }
        refreshWorkshopBrowse()
    }

    private fun refreshWorkshopBrowse() {
        if (_ws.value.query.isNotBlank()) return
        resetWorkshopResults()
        wsReload()
    }

    fun wsSetTag(tag: String?) {
        _ws.update { it.copy(tag = if (it.tag == tag) null else tag) }
        recompute()
    }

    fun wsSetCollection(id: String?) {
        _ws.update { it.copy(collection = if (it.collection == id) null else id) }
        recompute()
    }

    fun wsLoadMore() {
        val s = _ws.value
        // 联网结果：本地只有已拉到的那几页。先把已加载的显示完，显示完了才去问下一页，
        // 否则「打字 -> 列表变化 -> 滚到底判定」会连锁触发一串没人要的请求。
        if (s.onlineSource) {
            when {
                s.visible < s.results.size -> _ws.update { it.copy(visible = it.visible + 36) }
                s.hasNextPage && !s.loadingList && !s.onlineLoadingMore -> wsSearchOnline(append = true)
                else -> Unit
            }
            return
        }
        _ws.update { it.copy(visible = it.visible + 36) }
    }

    /** 清掉筛选重新拉第一页 */
    fun wsResetSource() {
        resetWorkshopResults()
        _ws.update {
            it.copy(collection = null, tag = null, queryDraft = "", query = "", onlinePage = 0)
        }
        wsReload()
    }

    fun wsShowSettings(show: Boolean) {
        _ws.update { it.copy(showSettings = show) }
    }

    fun wsSaveKey(key: String) {
        if (key.trim() != _ws.value.apiKey) resetWorkshopResults()
        settings.edit().putString("steam_api_key", key.trim()).apply()
        _ws.update { it.copy(apiKey = key.trim(), showSettings = false) }
        wsNote(if (key.isBlank()) "已清空 API Key，继续使用工坊搜索" else "已保存，可联网搜索整个工坊")
    }

    /** 打开条目详情：先用本地元数据秒开，再后台补完整简介 */
    fun wsOpen(entry: WorkshopCatalog.Entry) {
        if (_ws.value.looking) resetWorkshopResults()
        _ws.update {
            it.copy(item = WorkshopRepo.itemOf(entry), error = null, targetId = entry.id, looking = false)
        }
        workshopDetail.submit(viewModelScope, { WorkshopRepo.details(entry.id) }) { result ->
            result.onSuccess { full -> _ws.update { it.copy(item = full) } }
        }
    }

    /** 链接可能是合集或单条 MOD。读取合集与搜索共享取消逻辑，避免跨来源混入条目。 */
    fun wsLookup() {
        val id = WorkshopRepo.parseId(_ws.value.queryDraft.ifBlank { _ws.value.query })
        if (id == null) {
            _ws.update { it.copy(error = "认不出工坊 ID，贴链接或纯数字都行", item = null) }
            return
        }
        if (_ws.value.looking && _ws.value.targetId == id) return
        resetWorkshopResults()
        _ws.update { it.copy(looking = true, targetId = id, query = "", queryDraft = "") }
        workshopList.submit(viewModelScope, {
            val children = runCatching { WorkshopRepo.collection(id) }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (children.isNullOrEmpty()) return@submit WorkshopRepo.details(id) to emptyList<WorkshopCatalog.Entry>()
            val collected = ArrayList<WorkshopRepo.Item>(children.size)
            for (batch in children.distinct().chunked(100)) {
                currentCoroutineContext().ensureActive()
                _ws.update { it.copy(status = "读取元数据 ${collected.size}/${children.size}") }
                runCatching { WorkshopRepo.detailsBatch(batch) }.getOrNull()?.let { collected += it }
            }
            check(collected.isNotEmpty()) { "合集里没有可用的条目" }
            null to collected.distinctBy { it.id }.map { it.toEntry(collectionId = id.toString()) }
        }) { result ->
            val (item, entries) = result.getOrNull() ?: (null to emptyList())
            _ws.update {
                it.copy(looking = false, item = item, status = "", collectionEntries = entries,
                    results = entries, visible = 36, error = result.exceptionOrNull()?.let { e -> FailText.of(e) })
            }
        }
    }

    /**
     * 一次联网搜索，三条通道按优先级：
     *  1. 已登录 → CM `PublishedFile.QueryFiles#1`（只依赖 refresh token）
     *  2. 填了 API Key → 公开 Web API
     *  3. 都没有 → 匿名 CM
     *
     * CM / Web API 失败后统一退回爬 `steamcommunity.com/workshop/browse/`，这正是上游
     * `browseWorkshopPageWithAuthenticatedFallback` 的做法：登录态也有网页兜底。
     * 这里以前只在匿名时兜底，登录后 CM 一抖整页就直接报错。
     */
    private suspend fun searchWorkshopOnce(
        account: SteamAuth.Account?,
        key: String,
        text: String,
        page: Int,
        sort: WorkshopCatalog.Sort,
        queryTypeOverride: Int? = null,
        days: Int = 0,
    ): WorkshopRepo.SubscriptionPage {
        val ctx = getApplication<Application>()
        val anonymous = account == null && key.isEmpty()
        val primaryMs = if (anonymous) 24_000L else 30_000L
        return searchWithFallback(primaryMs, webDelayMs = if (anonymous) 6_000L else primaryMs, primary = {
            when {
                account != null -> retryIo(times = 2) {
                    WorkshopRepo.searchViaCm(account.toSession("DD Launcher"), text, page, sort, queryTypeOverride, days)
                }
                key.isNotEmpty() -> WorkshopRepo.queryPage(key, text, page, sort, days)
                else -> retryIo(times = 2) {
                    WorkshopRepo.searchAnonymousViaCm(text, page, sort, queryTypeOverride, days)
                }
            }
        }) { failure ->
            DdLog.i(ctx, "search", "尝试网页查询 ${failure.javaClass.simpleName}")
            withTimeout(18_000L) { WorkshopBrowseRepo.search(text, page, sort, days = days) }
        }
    }

    /** 页码只在成功后推进。切换来源或刷新时撤销旧请求，失败时允许原页重试。 */
    private fun wsSearchOnline(append: Boolean = false) {
        val state = _ws.value
        if (append && (!state.hasNextPage || state.loadingList || state.onlineLoadingMore)) return
        val text = state.query.trim()
        val sort = if (text.isNotEmpty()) WorkshopCatalog.Sort.Popular else state.sort
        val days = if (text.isEmpty() && sort.supportsTimeWindow) state.timeWindow.days else 0
        val page = if (append) state.onlinePage + 1 else 1
        val ctx = getApplication<Application>()
        val account = SteamAuth.load(ctx)
        val started = SystemClock.elapsedRealtime()
        if (!append) {
            listLoadedAt = 0L
            workshopDetail.cancel()
        }
        _ws.update {
            it.copy(loadingList = !append, onlineLoadingMore = append, error = null, pageFailed = false,
                onlinePage = if (append) it.onlinePage else 0, onlineSource = true, showSubs = false,
                looking = false, subsLoading = false, tag = null, collection = null,
                status = if (it.downloading) it.status else "")
        }
        workshopList.submit(viewModelScope, {
            withTimeout(SEARCH_TIMEOUT_MS) {
                searchWorkshopOnce(account, state.apiKey.trim(), text, page, sort, days = days)
            }
        }) { result ->
            val elapsed = SystemClock.elapsedRealtime() - started
            result.onSuccess { data ->
                val entries = data.items.map { it.toEntry() }
                _ws.update { it.pageReceived(page, entries, data.total, data.nextPage) }
                listLoadedAt = SystemClock.elapsedRealtime()
                DdLog.i(ctx, "search", "page=$page items=${entries.size} total=${data.total} ${elapsed}ms")
            }.onFailure { error ->
                DdLog.i(ctx, "search", "page=$page ${elapsed}ms ${error.javaClass.simpleName}")
                _ws.update {
                    it.copy(loadingList = false, onlineLoadingMore = false, pageFailed = append,
                        error = when {
                            append -> "第 ${page} 页加载失败，请在列表底部重试。"
                            error is kotlinx.coroutines.TimeoutCancellationException || error is java.net.SocketTimeoutException ->
                                "创意工坊响应超时，请检查网络后重试。"
                            error is java.net.UnknownHostException -> "无法解析 Steam 域名，请检查网络后重试。"
                            else -> "暂时无法搜索创意工坊，请检查网络后重试。"
                        })
                }
            }
        }
    }

    /** adb 调试：直接跑一次联网搜索并把结果写进日志 */
    fun debugSearch(text: String, queryType: Int? = null) {
        val ctx = getApplication<Application>()
        _ws.update { it.copy(queryDraft = text, query = text) }
        viewModelScope.launch {
            val account = SteamAuth.load(ctx)
            val key = _ws.value.apiKey.trim()
            DdLog.i(ctx, "search", "debug query=[$text] loggedIn=${account != null} hasKey=${key.isNotEmpty()}")
            val started = System.currentTimeMillis()
            runCatching {
                searchWorkshopOnce(
                    account, key, text, 1, _ws.value.sort, queryTypeOverride = queryType,
                )
            }.onSuccess { page ->
                DdLog.i(ctx, "search", "OK ${System.currentTimeMillis() - started}ms items=${page.items.size} total=${page.total}")
                page.items.take(5).forEach { DdLog.i(ctx, "search", "  ${it.id} ${it.title}") }
                // 顺便验证翻页：再拉一页，看有没有重复/是不是真新内容
                if (account != null && page.items.size >= 10) {
                    runCatching {
                        searchWorkshopOnce(account, key, text, 2, _ws.value.sort)
                    }.onSuccess { p2 ->
                        val overlap = p2.items.map { it.id }.intersect(page.items.map { it.id }.toSet()).size
                        DdLog.i(
                            ctx, "search",
                            "page2 items=${p2.items.size} total=${p2.total} 与第一页重复=$overlap 首条=${p2.items.firstOrNull()?.title}",
                        )
                    }.onFailure { DdLog.e(ctx, "search", it) }
                }
            }.onFailure {
                DdLog.e(ctx, "search", it)
            }
        }
    }

    fun wsCloseDetail() {
        workshopDetail.cancel()
        _ws.update { it.copy(item = null, targetId = null) }
    }

    private fun WorkshopRepo.Item.toEntry(collectionId: String? = null) = WorkshopCatalog.Entry(
        id = id,
        title = title,
        author = creator,
        summary = description.take(160),
        subs = subscriptions.toInt(),
        updated = updated,
        tags = tags,
        size = sizeBytes,
        preview = previewUrl,
        collections = listOfNotNull(collectionId),
    )

    // ---------------- Steam 登录 ----------------

    enum class LoginStage { Credentials, Guard, Waiting }

    data class LoginState(
        val open: Boolean = false,
        val busy: Boolean = false,
        val stage: LoginStage = LoginStage.Credentials,
        val hint: String = "",
        val error: String? = null,
    )

    private val _login = MutableStateFlow(LoginState())
    val login: StateFlow<LoginState> = _login.asStateFlow()

    private var pendingLogin: SteamAuth.Pending? = null

    /** 进工坊页时恢复登录态 */
    /** 打开设置页时轻量同步一次（只读本地，不联网、不拉列表） */
    fun settingsInit() {
        steamInit()
        _state.update { it.copy(skipUpdateVersion = skippedVersion(), cacheNote = null) }
        _ws.update {
            it.copy(
                chunkConcurrency = chunkConcurrency(),
                apiKey = settings.getString("steam_api_key", "").orEmpty(),
            )
        }
    }

    /** 清掉 cacheDir 下下载相关的临时文件；已经装进 mods 的不动 */
    fun clearWorkshopCache() {
        if (_state.value.cacheBusy || _ws.value.downloading || _state.value.updateBusy) return
        resetWorkshopResults()
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(cacheBusy = true, cacheNote = "正在清理…") }
            val report = withContext(Dispatchers.IO) {
                runCatching {
                    // workshop/ = 工坊 mod 的 chunk 缓存，updates/ = 启动器更新的 APK，
                    // import-*.zip = 导入时解出来的临时包
                    val targets = listOf(
                        File(ctx.cacheDir, "workshop"),
                        File(ctx.cacheDir, "updates"),
                    )
                    var freed = 0L
                    var files = 0
                    for (dir in targets) {
                        if (!dir.exists()) continue
                        dir.walkTopDown().forEach { f ->
                            if (f.isFile) {
                                freed += f.length()
                                files++
                            }
                        }
                        dir.deleteRecursively()
                    }
                    ctx.cacheDir.listFiles().orEmpty()
                        .filter { it.isFile && it.name.startsWith("import-") }
                        .forEach { f ->
                            freed += f.length()
                            files++
                            f.delete()
                        }
                    freed to files
                }
            }
            val (freed, files) = report.getOrElse { -1L to 0 }
            val text = when {
                freed < 0 -> "清理失败：${report.exceptionOrNull()?.message ?: "未知原因"}"
                files == 0 -> "没有可清理的下载缓存（已经是干净的）"
                else -> "已清理 ${repo.humanSize(freed)} 下载缓存（$files 个文件）"
            }
            DdLog.i(ctx, "cache", "clear: $text")
            _state.update { it.copy(cacheBusy = false, cacheNote = text) }
        }
    }

    fun steamInit() {
        val ctx = getApplication<Application>()
        val acc = SteamAuth.load(ctx)
        val cached = acc?.let { SteamProfile.cached(ctx, it.steamId) }
        _ws.update {
            it.copy(
                loggedIn = acc != null,
                accountName = acc?.accountName.orEmpty(),
                steamId = acc?.steamId ?: 0L,
                persona = cached?.persona.orEmpty(),
                avatarUrl = cached?.avatar.orEmpty(),
            )
        }
        // 本地缓存过期就后台补一次；失败保留缓存值，界面不动
        if (acc != null && !SteamProfile.isFresh(ctx, acc.steamId)) refreshProfile()
    }

    /** 后台拉 Steam 头像 / 昵称。只在设置页展示用，失败静默。 */
    fun refreshProfile() {
        val ctx = getApplication<Application>()
        val acc = SteamAuth.load(ctx) ?: return
        workshopProfile.submit(viewModelScope, { SteamProfile.fetch(ctx, acc.steamId) }) { result ->
            val info = result.getOrNull() ?: return@submit
            _ws.update { if (it.steamId == acc.steamId) it.copy(persona = info.persona, avatarUrl = info.avatar) else it }
        }
    }

    // CM 搜索和下载使用账号会话，进入工坊只预热节点目录，不单独登录换取未使用的访问令牌。
    private fun warmWorkshop() {
        if (warmupJob?.isActive == true) return
        warmupJob = viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            runCatching { WorkshopRepo.warmCmDirectory() }
                .onSuccess { DdLog.i(ctx, "warm", "CM 目录预热 ${it}ms") }
                .onFailure { ensureActive(); DdLog.i(ctx, "warm", "CM 目录预热失败：${it.javaClass.simpleName}") }
        }
    }

    fun steamShowLogin(open: Boolean) {
        if (!open) {
            pendingLogin?.close()
            pendingLogin = null
        }
        _login.update {
            if (open) it.copy(open = true, busy = false, stage = LoginStage.Credentials, error = null, hint = "")
            else it.copy(open = false, busy = false, error = null, hint = "")
        }
    }

    fun steamLoginStart(username: String, password: String) {
        if (username.isBlank() || password.isEmpty()) {
            _login.update { it.copy(error = "账号和密码都要填") }
            return
        }
        _login.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val pending = withTimeout(120_000L) {
                    withContext(Dispatchers.IO) {
                        SteamAuth.Pending(
                            SteamAuth.client(WorkshopRepo.http).beginAuthSession(
                                details = top.apricityx.workshop.steam.protocol.SteamAuthSessionDetails(
                                    username = username.trim(),
                                    password = password,
                                    deviceFriendlyName = "DD Launcher",
                                ),
                                debugLogger = { line ->
                                    android.util.Log.d("SteamLogin", line)
                                },
                            )
                        )
                    }
                }
                pendingLogin = pending
                if (pending.needsCode) {
                    _login.update {
                        it.copy(
                            busy = false,
                            stage = LoginStage.Guard,
                            hint = when (pending.preferredType) {
                                top.apricityx.workshop.steam.protocol.SteamGuardChallengeType.DeviceCode ->
                                    "输入 Steam 手机令牌上的验证码"
                                else -> "输入发送到邮箱的验证码"
                            },
                        )
                    }
                } else {
                    _login.update {
                        it.copy(busy = true, stage = LoginStage.Waiting, hint = "请在手机上打开 Steam App 确认登录")
                    }
                    finishLogin(pending)
                }
            } catch (e: Throwable) {
                pendingLogin?.close()
                pendingLogin = null
                _login.update {
                    it.copy(busy = false, error = "登录失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    fun steamLoginGuard(code: String) {
        val pending = pendingLogin ?: run {
            _login.update { it.copy(error = "登录会话已过期，请重新输入密码") }
            return
        }
        if (code.isBlank()) {
            _login.update { it.copy(error = "验证码不能为空") }
            return
        }
        _login.update { it.copy(busy = true, error = null, stage = LoginStage.Waiting, hint = "正在验证…") }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    pending.session.submitGuardCode(pending.preferredType, code.trim())
                }
                finishLogin(pending)
            } catch (e: Throwable) {
                _login.update {
                    it.copy(
                        busy = false,
                        stage = LoginStage.Guard,
                        error = "验证码不对或已过期：${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    private suspend fun finishLogin(pending: SteamAuth.Pending) {
        try {
            val result = withTimeout(180_000L) {
                withContext(Dispatchers.IO) { pending.session.awaitResult() }
            }
            val ctx = getApplication<Application>()
            resetWorkshopResults()
            SteamAuth.save(
                ctx,
                SteamAuth.Account(
                    accountName = result.accountName.ifBlank { "steam" },
                    steamId = result.steamId,
                    refreshToken = result.refreshToken,
                    displayName = result.accountName,
                ),
            )
            if (result.accessToken.isNotBlank()) SteamAuth.putAccessToken(ctx, result.accessToken)
            val cached = SteamProfile.cached(ctx, result.steamId)
            _ws.update {
                it.copy(
                    loggedIn = true, subscriptions = emptyList(), subsTotal = 0, subscribing = emptySet(),
                    accountName = result.accountName,
                    steamId = result.steamId,
                    persona = cached?.persona.orEmpty(),
                    avatarUrl = cached?.avatar.orEmpty(),
                    showSubs = false,
                )
            }
            refreshProfile()
            _login.update { it.copy(open = false, busy = false, error = null) }
            pendingLogin?.close()
            pendingLogin = null
            wsNote("已登录 ${result.accountName}")
            loadSubscriptions()
        } catch (e: Throwable) {
            _login.update {
                it.copy(busy = false, error = "等待确认超时或被拒绝：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun steamLogout() {
        val ctx = getApplication<Application>()
        resetWorkshopResults()
        workshopProfile.cancel()
        SteamAuth.logout(ctx)
        SteamProfile.clear(ctx)
        pendingLogin?.close()
        pendingLogin = null
        _ws.update {
            it.copy(
                loggedIn = false, accountName = "", steamId = 0L,
                persona = "", avatarUrl = "",
                subscriptions = emptyList(), subsTotal = 0, showSubs = false, subscribing = emptySet(),
            )
        }
        wsNote("已退出 Steam 账号（本地 token 已删除；要彻底撤销请到 Steam 设置里移除已授权设备）")
    }

    /** 拉我订阅的 mod */
    fun loadSubscriptions() {
        val acc = SteamAuth.load(getApplication())
        if (acc == null) {
            _ws.update { it.copy(error = "先登录 Steam") }
            return
        }
        if (_ws.value.subsLoading) return
        resetWorkshopResults()
        _ws.update { it.copy(subsLoading = true) }
        workshopList.submit(viewModelScope, {
            withTimeout(SEARCH_TIMEOUT_MS) {
                retryIo(times = 2) {
                    WorkshopRepo.mySubscriptionsViaCm(acc.toSession("DD Launcher"), page = 1, pageSize = 200)
                }
            }
        }) { result ->
            if (_ws.value.steamId != acc.steamId) return@submit
            result.onSuccess { page ->
                val entries = page.items.distinctBy { it.id }.map { it.toEntry() }
                _ws.update {
                    it.copy(subsLoading = false, subscriptions = entries, showSubs = true,
                        subsTotal = maxOf(page.total, entries.size), collectionEntries = entries,
                        results = entries, visible = 36, query = "", queryDraft = "",
                        error = if (entries.isEmpty()) "这个账号在 Darkest Dungeon 工坊没有订阅" else null)
                }
            }.onFailure { e ->
                _ws.update { it.copy(subsLoading = false, error = "读取订阅失败：${FailText.of(e)}") }
            }
        }
    }

    fun wsToggleSubs() {
        val s = _ws.value
        when {
            !s.loggedIn -> steamShowLogin(true)
            s.showSubs || s.subsLoading -> resetWorkshopResults()
            s.subscriptions.isEmpty() -> loadSubscriptions()
            else -> {
                resetWorkshopResults()
                _ws.update {
                    it.copy(showSubs = true, collectionEntries = s.subscriptions,
                        results = s.subscriptions, visible = 36, query = "", queryDraft = "")
                }
            }
        }
    }

    /** 真的向 Steam 订阅 / 取消订阅 */
    fun toggleSubscribed(id: Long, title: String, subscribe: Boolean) {
        if (!_ws.value.loggedIn) {
            steamShowLogin(true)
            return
        }
        viewModelScope.launch {
            _ws.update { it.copy(subscribing = it.subscribing + id) }
            val r = runCatching {
                val acc = SteamAuth.load(getApplication())
                    ?: throw IllegalStateException("登录状态丢失，请重新登录")
                WorkshopRepo.setSubscribedViaCm(acc.toSession("DD Launcher"), id, subscribe)
            }
            _ws.update { it.copy(subscribing = it.subscribing - id) }
            r.onSuccess {
                DdLog.i(getApplication(), "subs", "setSubscribed id=$id subscribe=$subscribe ok")
                wsNote(if (subscribe) "已订阅「${title.take(20)}」" else "已取消订阅")
                if (_ws.value.showSubs) loadSubscriptions()
            }.onFailure {
                DdLog.e(getApplication(), "subs", it)
                _ws.update { st ->
                    st.copy(error = "订阅失败：${FailText.of(it)}")
                }
            }
        }
    }

    /** 正在跑的工坊下载任务，用来支持「取消」 */
    private var wsDownloadJob: kotlinx.coroutines.Job? = null

    fun wsCancelDownload() {
        wsDownloadJob?.cancel()
        wsDownloadJob = null
        _ws.update {
            it.copy(downloading = false, status = "", progress = null, detail = "", error = "已取消下载")
        }
    }

    private fun chunkConcurrency(): Int =
        settings.getInt("chunk_concurrency", 4).coerceIn(1, 12)

    fun wsSetChunkConcurrency(n: Int) {
        settings.edit().putInt("chunk_concurrency", n.coerceIn(1, 12)).apply()
        _ws.update { it.copy(chunkConcurrency = n.coerceIn(1, 12)) }
        wsNote("并发下载线程数已设为 $n（下次下载生效）")
    }

    fun wsDownload() {
        val item = _ws.value.item ?: return
        if (_ws.value.downloading) return
        val ctx0 = getApplication<Application>()
        DdLog.i(ctx0, "dl", "==== start id=${item.id} title=${item.title} ====")
        wsDownloadJob = viewModelScope.launch {
            _ws.update {
                it.copy(downloading = true, status = "查询元数据", detail = "", progress = null, error = null)
            }
            try {
                val installed = wsDownloadOne(item) { status, ratio, detail ->
                    _ws.update { st ->
                        st.copy(
                            status = status ?: st.status,
                            progress = ratio ?: st.progress,
                            detail = detail ?: st.detail,
                        )
                    }
                }
                loadWorkshopInstalled()
                _ws.update {
                    it.copy(
                        downloading = false,
                        status = "",
                        progress = null,
                        detail = "",
                        error = if (installed.ok) null else installed.message,
                    )
                }
                wsNote("工坊：${installed.message}")
                refresh()
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 取消当暂停：不清缓存，下次点下载接着下
                DdLog.i(ctx0, "dl", "cancelled by user（保留缓存，可续传）")
                throw e
            } catch (e: Throwable) {
                DdLog.e(ctx0, "dl", e)
                // 失败也保留缓存：已完成的 chunk 下次直接复用，不用从头再下
                _ws.update {
                    it.copy(
                        downloading = false,
                        status = "",
                        progress = null,
                        error = "下载失败：${FailText.of(e)}",
                    )
                }
            } finally {
                wsDownloadJob = null
            }
        }
    }

    /**
     * 单个工坊条目的下载 + 安装，[wsDownload]（单个）和 [wsDownloadAll]（批量）共用。
     * onStage(status, ratio, detail)：null 表示保持现状不动。
     */
    private suspend fun wsDownloadOne(
        item: WorkshopRepo.Item,
        onStage: (String?, Float?, String?) -> Unit,
    ): WorkshopRepo.InstallResult {
        val ctx = getApplication<Application>()
        val outDir = java.io.File(ctx.cacheDir, "workshop/${item.id}")
        // 不删缓存：引擎会按 chunk 复用（.chunks/*.chunk），删了就等于每次从零下，
        // 网络一抖就白费。成功安装后再清，失败/取消留着下次续传。
        outDir.mkdirs()
        DdLog.i(ctx, "dl", "cacheDir=$outDir sdk=${Build.VERSION.SDK_INT} chunks=${chunkConcurrency()} loggedIn=${_ws.value.loggedIn}")
        // 进度刷新节流 + 速度采样：每块完成都重组整页太浪费，200ms 一次足够
        var lastUiAt = 0L
        var sampleAt = System.currentTimeMillis()
        var sampleBytes = 0L
        var speed = 0L
        val account = SteamAuth.load(ctx)?.takeIf { _ws.value.loggedIn }?.toSession("DD Launcher")
        WorkshopRepo.download(
            item, outDir, account, chunkConcurrency(), SteamIdentity.of(ctx),
        ).collect { ev ->
            when (ev) {
                is top.apricityx.workshop.workshop.DownloadEvent.StateChanged ->
                    onStage(WorkshopRepo.stateLabel(ev.state), null, null)

                is top.apricityx.workshop.workshop.DownloadEvent.Progress -> {
                    val total = ev.totalBytes
                    val ratio = if (total != null && total > 0) {
                        (ev.writtenBytes.toFloat() / total).coerceIn(0f, 1f)
                    } else null
                    val now = System.currentTimeMillis()
                    val finished = ev.totalChunks != null && ev.completedChunks == ev.totalChunks
                    if (finished || now - lastUiAt >= 200) {
                        lastUiAt = now
                        val dt = now - sampleAt
                        if (dt >= 500) {
                            speed = ((ev.writtenBytes - sampleBytes) * 1000 / dt).coerceAtLeast(0)
                            sampleAt = now
                            sampleBytes = ev.writtenBytes
                        }
                        onStage(
                            null,
                            ratio,
                            buildString {
                                append(DataPack.gb(ev.writtenBytes))
                                if (total != null && total > 0) append(" / ${DataPack.gb(total)}")
                                if (speed > 0) append(" · ${DataPack.gb(speed)}/s")
                            },
                        )
                    }
                }

                is top.apricityx.workshop.workshop.DownloadEvent.FileCompleted -> Unit

                // 文件名 / 分块细节只进日志，不往界面上刷（界面上只看进度）
                is top.apricityx.workshop.workshop.DownloadEvent.LogAppended ->
                    DdLog.i(ctx, "dl", ev.line)

                is top.apricityx.workshop.workshop.DownloadEvent.Completed ->
                    onStage("整理文件", null, null)

                is top.apricityx.workshop.workshop.DownloadEvent.Failed ->
                    throw IllegalStateException(ev.message)
            }
        }

        onStage("安装中", null, null)
        val prevDir = prefs.getString("dir_${item.id}", null)
        val installed = withContext(Dispatchers.IO) {
            WorkshopRepo.install(ctx, repo, item, outDir, prevDir)
        }
        DdLog.i(ctx, "dl", "install ok=${installed.ok} msg=${installed.message}")
        if (installed.ok) {
            prefs.edit()
                .putLong(item.id.toString(), item.updated)
                .putString("dir_${item.id}", installed.dirName)
                .apply()
            groupNewInstall(installed.dirName)
            // 装成功才清缓存；装失败也保留，下次还能复用已下好的 chunk
            outDir.deleteRecursively()
        }
        return installed
    }

    // ---------------- 游戏内设置（persist.options.json） ----------------

    data class Opts(
        val loading: Boolean = true,
        val path: String = "",
        val raw: String = "",
        val modifiedAt: Long = 0L,
        val options: List<GameOptions.Option> = emptyList(),
        val introSkipAvailable: Boolean = false,
        val introSkipEnabled: Boolean = false,
        val font: GameFont.Status = GameFont.Status(),
        val fontBusy: Boolean = false,
        val fontMessage: String? = null,
        /** 读文件失败的说明（文件不存在 / 不是 JSON），只在界面上显示一次，不当弹窗 */
        val error: String? = null,
        /** 保存后的结果一句话，成功/失败都写在这儿 */
        val message: String? = null,
        val saving: Boolean = false,
        val backups: List<File> = emptyList(),
    )

    private val _opts = MutableStateFlow(Opts())
    val opts: StateFlow<Opts> = _opts.asStateFlow()

    fun optsLoad() {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val loaded = withContext(Dispatchers.IO) { GameOptions.load(ctx) }
            val backups = withContext(Dispatchers.IO) { GameOptions.listBackups() }
            val installed = withContext(Dispatchers.IO) { DataPack.isInstalled(ctx) }
            val font = withContext(Dispatchers.IO) { GameFont.status(ctx) }
            _opts.update {
                it.copy(
                    loading = false,
                    path = loaded.path,
                    raw = loaded.raw,
                    modifiedAt = loaded.modifiedAt,
                    options = loaded.options,
                    introSkipAvailable = installed,
                    introSkipEnabled = IntroSkip.enabled(ctx),
                    font = font,
                    error = loaded.error,
                    backups = backups,
                )
            }
        }
    }

    fun optsMessage(msg: String?) = _opts.update { it.copy(message = msg) }

    fun optsSetIntroSkip(enabled: Boolean) {
        if (_opts.value.saving) return
        viewModelScope.launch {
            _opts.update { it.copy(saving = true, message = null) }
            val ctx = getApplication<Application>()
            val err = withContext(Dispatchers.IO) { IntroSkip.setEnabled(ctx, enabled) }
            _opts.update { it.copy(saving = false) }
            if (err == null) {
                val msg = if (enabled) "下次启动游戏时直接进入标题页" else "下次启动游戏时恢复开屏动画"
                note(msg)
                _opts.update { it.copy(introSkipEnabled = enabled, message = msg) }
            } else {
                _opts.update { it.copy(message = err) }
            }
        }
    }

    fun optsSetFont(percent: Int) {
        if (_opts.value.fontBusy) return
        viewModelScope.launch {
            _opts.update { it.copy(fontBusy = true, fontMessage = null) }
            val ctx = getApplication<Application>()
            val err = withContext(Dispatchers.IO) { GameFont.apply(ctx, percent) }
            _opts.update { it.copy(fontBusy = false) }
            if (err == null) {
                val msg = if (percent == GameFont.NORMAL) "已恢复原版字体" else "字体大小已设为 $percent%，下次启动游戏生效"
                note(msg)
                optsLoad()
                _opts.update { it.copy(fontMessage = msg) }
            } else {
                _opts.update { it.copy(fontMessage = err) }
            }
        }
    }

    /** 保存若干键（值是界面上的文本，按原类型回转） */
    fun optsSave(edits: Map<String, String>) {
        if (_opts.value.saving) return
        viewModelScope.launch {
            _opts.update { it.copy(saving = true, message = null) }
            val ctx = getApplication<Application>()
            val err = withContext(Dispatchers.IO) { GameOptions.save(ctx, edits) }
            _opts.update { it.copy(saving = false) }
            if (err == null) {
                note("游戏设置已保存")
                optsLoad()
                _opts.update { it.copy(message = "已保存，下次启动游戏生效") }
            } else {
                _opts.update { it.copy(message = err) }
            }
        }
    }

    /** 原始 JSON 模式整段写回 */
    fun optsSaveRaw(text: String) {
        if (_opts.value.saving) return
        viewModelScope.launch {
            _opts.update { it.copy(saving = true, message = null) }
            val ctx = getApplication<Application>()
            val err = withContext(Dispatchers.IO) { GameOptions.saveRaw(ctx, text) }
            _opts.update { it.copy(saving = false) }
            if (err == null) {
                note("游戏设置（原始 JSON）已保存")
                optsLoad()
                _opts.update { it.copy(message = "原始 JSON 已写回，下次启动游戏生效") }
            } else {
                _opts.update { it.copy(message = err) }
            }
        }
    }

    /** 把最近一份备份写回去（写之前会再备份当前状态） */
    fun optsRestoreLatest() {
        val latest = _opts.value.backups.firstOrNull() ?: run {
            _opts.update { it.copy(message = "还没有备份") }
            return
        }
        viewModelScope.launch {
            _opts.update { it.copy(saving = true, message = null) }
            val ctx = getApplication<Application>()
            val err = withContext(Dispatchers.IO) { GameOptions.restore(ctx, latest) }
            _opts.update { it.copy(saving = false) }
            if (err == null) {
                note("游戏设置已从备份还原：${latest.name}")
                optsLoad()
                _opts.update { it.copy(message = "已还原 ${latest.name}") }
            } else {
                _opts.update { it.copy(message = err) }
            }
        }
    }

    /** 调试：把当前设置拷到 /sdcard/Documents/DarkestSaves/options/current-options.json */
    fun optsDump() {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val path = withContext(Dispatchers.IO) { runCatching { GameOptions.dumpToPublic(ctx) } }
            // 顺手把解析结果写进日志，用来核对键名/类型有没有认错
            val loaded = withContext(Dispatchers.IO) { GameOptions.load(ctx) }
            note("opts parse: ${loaded.options.size} 项 err=${loaded.error ?: "-"}")
            loaded.options.forEach { note("opts  ${it.group} | ${it.key}=${it.text} (${it.kind})") }
            optsLoad()
            _opts.update { it.copy(message = path.getOrElse { "导出失败：${it.message}" }) }
        }
    }

    private var launchJob: kotlinx.coroutines.Job? = null

    fun dismissLaunchError() = _state.update { it.copy(launchError = null, repairTargets = emptyList()) }

    fun repairAndLaunch(uri: Uri) = startLaunch(uri)

    /** 启动入口（普通启动到标题/存档页）。 */
    fun launch() {
        startLaunch()
    }

    private data class NewSaveDraft(
        val name: String,
        val mode: String,
        val dlcIds: List<String>,
    )

    /** 直接启动并进入第 [slot] 个存档位（0 起）：按该槽位的 MOD / DLC 配置直接读档；空槽按预填新建配置建档。 */
    fun launchSlot(slot: Int) {
        if (slot in 0..2) startLaunch(directSlot = slot)
    }

    private fun startLaunch(repairPack: Uri? = null, directSlot: Int? = null) {
        val ui = _state.value
        if (launchJob?.isActive == true || ui.busy != null || ui.packProgress != null) return
        if (ui.saveBusy || ui.modsBackupBusy || ui.updateBusy || _ws.value.downloading) {
            operationError("文件处理完成后再启动游戏。")
            return
        }
        if (repairPack != null && ui.repairTargets.isEmpty()) return
        val ctx = getApplication<Application>()
        launchJob = viewModelScope.launch {
            var repairing = repairPack != null
            _state.update { it.copy(
                busy = when {
                    repairing -> "正在校验并恢复游戏文件…"
                    directSlot != null -> "正在准备进入存档 ${directSlot + 1}…"
                    else -> "正在启动游戏…"
                },
                launchError = null, repairTargets = emptyList(),
            ) }
            try {
                if (repairPack != null) {
                    withContext(Dispatchers.IO) {
                        val stock = DataPack.readOriginals(ctx, repairPack, ui.repairTargets)
                        PatchRecovery.install(DataPack.dir(ctx), ui.repairTargets, stock) { gamePids().isEmpty() }
                    }
                    repairing = false
                    DdLog.i(ctx, "engine", "已从原包恢复 ${ui.repairTargets.size} 个游戏文件")
                    _state.update { it.copy(busy = "正在启动游戏…") }
                }
                launchGame(directSlot)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                DdLog.e(ctx, "launch", t)
                val targets = if (repairing) ui.repairTargets else (t as? PatchMismatch)?.targets.orEmpty()
                if (!repairing) targets.forEach { DdLog.i(ctx, "engine", "校验失败 ${it.path} SHA-256=${it.fingerprint}") }
                val message = if (repairing) "修复失败。\n${t.message ?: "无法读取安装包"}"
                    else t.message ?: t.javaClass.simpleName
                _state.update { it.copy(launchError = message, repairTargets = targets) }
            } finally {
                _state.update { it.copy(busy = null, loading = false) }
            }
        }
    }

    /** 调试：把当前存档的 persist.game.json 拷到 files/，方便 adb 拉下来分析结构 */
    fun dumpGameSave() {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val src = java.io.File(Game.saveDir(), "profile_0/persist.game.json")
                    require(src.isFile) { "没有 profile_0/persist.game.json" }
                    val out = java.io.File(ctx.getExternalFilesDir(null), "persist.game.dump")
                    src.copyTo(out, overwrite = true)
                    "已导出 ${src.length()} 字节 -> ${out.absolutePath}"
                }.getOrElse { "导出失败：${it.message}" }
            }
            DdLog.i(ctx, "save", msg)
            note(msg)
        }
    }

    /**
     * 游戏跑在 `android:process=":nx"` 的独立进程里，启动器关掉它也不会退。
     * 这里按进程名找到它并直接 kill（同一个 uid，系统允许）。
     */
    private fun gamePids(): List<Int> {
        val ctx = getApplication<Application>()
        val am = ctx.getSystemService(android.app.ActivityManager::class.java) ?: return emptyList()
        val name = "${ctx.packageName}:nx"
        return am.runningAppProcesses.orEmpty()
            .filter { it.processName == name && it.pid > 0 }
            .map { it.pid }
    }

    fun gameProcessAlive(): Boolean = gamePids().isNotEmpty()

    private suspend fun launchGame(directSlot: Int? = null) {
        val ctx = getApplication<Application>()
        val started = SystemClock.elapsedRealtime()
        var last = started
        val stages = StringBuilder()
        fun stage(label: String) {
            val now = SystemClock.elapsedRealtime()
            stages.append(" $label=${now - last}ms")
            last = now
        }
        // 让待写的开关和顺序先落盘，取消首屏统计以免它回填过期统计结果。
        refreshJob?.cancelAndJoin()
        statsJob?.cancel()
        toggleJob?.join()
        check(_state.value.operationError == null) { "请先检查存档配置。" }
        var newSave: NewSaveDraft? = null
        var newModTitles = ArrayList<String>()
        val textureMirror = withContext(Dispatchers.IO) {
            DataPack.recoverInterrupted(ctx)
            check(DataPack.isInstalled(ctx)) { "还没有导入数据包，请先导入游戏本体。" }
            runCatching { GameOptions.ensureChineseDefault(ctx)?.let { msg -> DdLog.i(ctx, "opts", msg) } }
                .onFailure { DdLog.e(ctx, "opts", it) }
            stage("数据包")
            crashCheckJob?.cancel()
            // :nx 缓存分辨率和存档。保留原有的正常退出宽限，发送 kill 后按实际状态继续。
            if (gamePids().isNotEmpty()) {
                withTimeoutOrNull(3000L) {
                    while (gamePids().isNotEmpty()) delay(80L)
                }
                gamePids().forEach { android.os.Process.killProcess(it) }
                withTimeoutOrNull(1000L) {
                    while (gamePids().isNotEmpty()) delay(25L)
                }
                check(gamePids().isEmpty()) { "上一局游戏仍在退出，请稍后重试。" }
            }
            stage("旧进程")
            // 旧 :nx 已完全退出，现在可以安全地按目标存档配置对齐磁盘上的 MOD 目录可见性与顺序。
            repo.ensureDir()
            val hidden = repo.hideLegacyDisabled()
            if (hidden > 0) DdLog.i(ctx, "mods", "启用过滤：整理旧禁用目录 $hidden 个")
            val snap = groupStore.also { it.invalidate() }.snapshot()
            val slots = SaveSlots.list()
            val scannedBefore = scanMods(strict = true)
            val slotMap = computeAllSlotMods(scannedBefore, slots, snap)
            if (directSlot != null) {
                val slot = slots.first { it.index == directSlot }
                val ui = _state.value
                val expected = ui.saveSlots.firstOrNull { it.index == directSlot }
                check(expected == null || expected.hasSave == slot.hasSave) { "存档已变化，请刷新后重试。" }
                if (!slot.hasSave) {
                    // 等开关队列写完再读配置，避免最后一次 DLC 选择和本次启动不一致。
                    val dlc = snap.slotDlcOf(directSlot) ?: GameDlc.DEFAULT_IDS
                    val mode = GameDlc.sanitizeModeForDlc(ui.newSaveModes[directSlot].orEmpty(), dlc)
                    val name = ui.newSaveNames[directSlot].orEmpty().trim().ifBlank { GameDlc.DEFAULT_NAME }.take(32)
                    newSave = NewSaveDraft(name, mode, dlc)
                }
            }
            // 目录可见性范围：直达 = 目标槽启用集合；普通菜单启动 = 正式槽位（含空槽预设）启用并集，
            // 这样无论直达还是菜单里手动选档/建档，需要的 MOD 都已在本次进程启动时登记。
            val launchPlan = SlotMods.planLaunchModSync(
                directSlot = directSlot,
                existingIndices = slots.filter { it.hasSave }.map { it.index },
                slotMap = slotMap,
                configuredNewSlots = (snap.slotEnabled.keys + snap.slotPreset).toSet(),
            )
            val targetEnabledIds: Set<String> = launchPlan.visibleIds
            // 在改动任何目录名之前先校验启用集合可写（空 Title / 重复 Title 明确拦截并说明原因）
            val earlyById = scannedBefore.associateBy { it.id }
            val earlyEnabledMods = targetEnabledIds.map { id ->
                earlyById[id] ?: throw IllegalStateException("MOD 库已变化，请刷新后重试。")
            }
            SlotMods.validateWritableMods(earlyEnabledMods)?.let { throw IllegalStateException(it) }
            val targetOrderIds: List<String> = if (directSlot != null) {
                slotMap[directSlot]?.orderIds.orEmpty()
            } else {
                scannedBefore.map { it.id }
            }
            fun orderedFor(ms: List<ModInfo>): List<ModInfo> {
                val byId = ms.associateBy { it.id }
                val used = HashSet<String>()
                val out = ArrayList<ModInfo>(ms.size)
                for (id in targetOrderIds) byId[id]?.let { if (used.add(id)) out.add(it) }
                for (m in ms) if (used.add(m.id)) out.add(m)
                return out
            }
            var visibleChanges = 0
            for (m in scannedBefore) {
                val want = m.id in targetEnabledIds
                if (m.enabled != want) {
                    check(repo.setEnabled(m, want)) { "无法${if (want) "启用" else "关闭"} ${m.displayName}，请检查 MOD 文件。" }
                    visibleChanges++
                }
            }
            if (visibleChanges > 0) {
                DdLog.i(ctx, "mods", "按目标存档调整 MOD 目录可见性：$visibleChanges 项，目标启用 ${targetEnabledIds.size}")
            }
            var mods = scanMods(strict = true)
            var ordered = orderedFor(mods)
            var enabled = ordered.filter { it.id in targetEnabledIds }
            stage("目录")
            // 必须在旧 :nx 退出后、创建新进程前发布，避免跨进程复用旧的偏好缓存。
            FrameRate.logSelection(ctx)
            // 直达存档位时本次启动强制套用跳开屏补丁（不改写用户的持久 skip_intro 偏好）。
            val skipIntro = IntroSkip.enabled(ctx) || directSlot != null
            IntroSkip.restoreLegacy(ctx)
            stage("帧率和片头")
            if (enabled.isNotEmpty() && ModPreconvert.available()) {
                val dirs = ModPreconvert.pendingDirs(enabled)
                DdLog.i(ctx, "preconvert", "本存档启用 ${enabled.size}，待转换 ${dirs.size}，已转换 ${enabled.size - dirs.size}")
                if (dirs.isNotEmpty()) {
                    preconvertBeforeLaunch(ctx, dirs)
                    mods = scanMods(strict = true)
                    ordered = orderedFor(mods)
                    enabled = ordered.filter { it.id in targetEnabledIds }
                    DdLog.i(ctx, "preconvert", "转换后启用 ${enabled.size} 个 MOD")
                }
            }
            stage("转换")
            check(gamePids().isEmpty()) { "上一局游戏仍在退出，请稍后重试。" }
            val textureMode = TextureLab.mode(ctx)
            val analysis = repo.analyzeTextures(enabled, textureMode)
            stage("贴图扫描")
            val current = _state.value.mods.associateBy { it.id }
            val patched = mods.map { mod ->
                val stats = analysis.stats[mod.id]
                val old = current[mod.id]
                mod.copy(
                    fileCount = stats?.files ?: old?.fileCount ?: -1,
                    sizeBytes = stats?.bytes ?: old?.sizeBytes ?: -1L,
                )
            }
            val freshGroups = groupStore.snapshot()
            val freshSlots = SaveSlots.list()
            _state.update { ui ->
                ui.copy(
                    mods = patched, groups = freshGroups, loading = false,
                    saveSlots = freshSlots,
                    slotMods = computeAllSlotMods(patched, freshSlots, freshGroups),
                    slotDlc = computeAllSlotDlc(freshSlots, freshGroups),
                )
            }
            val textures = TextureLab.prepare(ctx, textureMode, enabled, analysis) { text ->
                _state.update { it.copy(busy = text) }
            }
            stage("贴图")
            // 转换后的 DDS 大小才是实际的读取需求。两项共用 exefs/main，必须一起校验、
            // 还原并写入；失败时不得把镜像或不匹配的布局交给游戏进程。
            val root = DataPack.dir(ctx)
            val stopped = { gamePids().isEmpty() }
            // 覆盖升级后即使补丁选项完全相同也核对一次代码段，以后恢复普通启动的快速检查。
            val apk = File(ctx.applicationInfo.sourceDir)
            val installKey = "${apk.path}:${apk.lastModified()}:${apk.length()}"
            val verifyExisting = settings.getString("engine_verified_install", null) != installKey
            PatchRecovery.prepare(root, stopped, { hash ->
                DdLog.i(ctx, "engine", "已恢复旧版引擎，原文件 SHA-256=$hash")
            }) {
                WideScreen.prepare(ctx, textures.limit, stopped)
                // 画面切换或复用成功后统一安装本次选择的功能层。
                if (FeaturePatch.apply(root, skipIntro, verifyExisting)) {
                    DdLog.i(ctx, "feature", "已更新角色面板、战利品与开屏设置，跳过开屏=$skipIntro (直达=${directSlot != null})")
                }
            }
            if (verifyExisting) settings.edit().putString("engine_verified_install", installKey).apply()
            textures.record(ctx)
            stage("画面")
            // 启动前按 launchPlan 落盘：直达只写目标已建档槽；普通菜单启动把所有已建档正式槽位都规范化写入
            // （顺带修复 Steam/旧 source、脏预设落盘），保证游戏进程内读到的 applied_ugcs 与启动器一致。
            val byIdNow = mods.associateBy { it.id }
            if (directSlot != null) {
                val target = slotMap.getValue(directSlot)
                check(enabled.map { it.id } == target.enabledIds && enabled.all { it.enabled }) {
                    "MOD 库已变化，请刷新后重试。"
                }
            } else {
                check(enabled.map { it.id }.toSet() == targetEnabledIds && enabled.all { it.enabled }) {
                    "MOD 目录启用状态与目标不一致，请刷新后重试。"
                }
            }
            for (w in launchPlan.diskWrites) {
                val list = w.enabledIds.map { id ->
                    byIdNow[id] ?: throw IllegalStateException("MOD 库已变化，请刷新后重试。")
                }
                check(list.all { it.enabled }) { "MOD 目录启用失败，请检查文件权限后重试。" }
                val write = ModOrderSync.write(list, w.slot, w.missingNames)
                DdLog.i(ctx, "modorder", write.summary)
                write.notes.forEach { DdLog.i(ctx, "modorder", it) }
                check(write.skipped.isEmpty()) {
                    "存档 ${w.slot + 1} 的 MOD 保存失败" + (write.reason?.let { "：$it" } ?: "")
                }
                check(groupStore.setSlotMods(w.slot, slotMap.getValue(w.slot), pending = false)) {
                    "无法保存 MOD 配置。"
                }
            }
            if (directSlot != null && newSave != null) {
                check(!SaveSlots.gameFile(directSlot).exists()) { "该存档已存在，请刷新后重试。" }
            }
            for (slot in launchPlan.pendingAfterLaunch.sorted()) {
                // 直达新槽必标待写；普通启动只对尚不存在文件的槽位保持待写（不覆盖启动间隙出现的文件）
                if (directSlot != null || !SaveSlots.gameFile(slot).exists()) {
                    check(groupStore.setSlotMods(slot, slotMap.getValue(slot), pending = true)) {
                        "无法保存 MOD 配置。"
                    }
                }
            }
            newModTitles = ArrayList(ordered.filter { it.id in targetEnabledIds }.map { m -> m.title })
            DdLog.i(
                ctx, "modorder",
                "启动前强制同步完成：核对写入槽位 " +
                    launchPlan.diskWrites.joinToString("、") { "${it.slot + 1}(${it.enabledIds.size}个)" } +
                    "，待建档预设 ${launchPlan.pendingAfterLaunch.sorted()}，磁盘放开 MOD ${targetEnabledIds.size} 个",
            )
            stage("MOD落盘")
            crashCheckJob?.join()
            // 会话记录按本次目标存档的启用集合记录（磁盘可见性已经一致，copy 只为顺序精确对应优先级）
            CrashLog.begin(ctx, ordered.map { it.copy(enabled = it.id in targetEnabledIds) })
            stage("会话")
            textures.mirror
        }
        if (directSlot != null) {
            // 供游戏进程内 BattleArt 按本存档 applied_ugcs 顺序查找图标覆盖；同步提交，保证 :nx 启动前已落盘
            ctx.getSharedPreferences("launch_state", 0).edit().putInt("last_direct_slot", directSlot).commit()
        }
        val intent = Intent().apply {
            component = ComponentName(ctx.packageName, Game.LAUNCH_ACTIVITY)
            putExtra("moe.ddlauncher.START_MS", started)
            if (directSlot != null) putExtra(DirectSave.EXTRA_DIRECT_SLOT, directSlot)
            newSave?.let { draft ->
                putExtra(DirectSave.EXTRA_NEW_NAME, draft.name)
                putExtra(DirectSave.EXTRA_NEW_MODE, draft.mode)
                putStringArrayListExtra(DirectSave.EXTRA_NEW_DLC, ArrayList(draft.dlcIds))
                putStringArrayListExtra(DirectSave.EXTRA_NEW_MOD_TITLES, newModTitles)
            }
            if (textureMirror) putExtra(TextureLab.EXTRA, true)
            RenderOptions.selected(ctx).publish(this)
            BattleSidebar.publish(ctx, this)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
        stage("拉起")
        DdLog.i(ctx, "launch", "点击至发出启动请求 ${last - started}ms$stages")
        runCatching {
            // 返回键退出确认（装在游戏进程里，不需要悬浮权限）
            ExitOverlay.start(ctx)
        }.onFailure { DdLog.e(ctx, "game", it) }
    }

}
