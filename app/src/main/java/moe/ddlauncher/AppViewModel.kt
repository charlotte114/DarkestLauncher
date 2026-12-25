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
        const val LAUNCHER_VERSION = "1.7"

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
        val dataOverrides: List<DataOverride> = emptyList(),
        /** 资源覆盖和布局、汉化合并数量，仅供查看。 */
        val overlaps: ModRepo.OverlapCounts = ModRepo.OverlapCounts(),
        /** 启用了多个 <Title> 相同的目录：游戏按 Title 登记 mod，存档里只会启用其中一个。 */
        val duplicateTitles: List<String> = emptyList(),
        val launchError: String? = null,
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
        /** 导出存档的结果，显示在存档面板里 */
        val saveNote: String? = null,
        /** mods 备份快照列表（新的在前） */
        val modsSnaps: List<ModsBackup.Snapshot> = emptyList(),
        val modsBackupBusy: Boolean = false,
        /** 清理下载缓存的结果，显示在设置页那张卡里 */
        val cacheNote: String? = null,
        val cacheBusy: Boolean = false,
        /** 自定义分组：组列表 + 归属 + 组内顺序 + 下载目标组 */
        val groups: ModGroups.Snapshot = ModGroups.Snapshot(),
        /** mod 详情里改分组后，重新按组排好的段落（给 UI 直接用）；按当前存档位排 */
        val sections: List<ModGroups.Section> = emptyList(),
        /** 存档槽位（游戏里能建几个就有几个），顺序是每个位子各一份 */
        val saveSlots: List<SaveSlots.Slot> = emptyList(),
        /** 当前在编辑 / 同步哪个存档位 */
        val activeSlot: Int = 0,
        /** 手动「强制同步」正在进行 */
        val syncRunning: Boolean = false,
        /** 同步结果，非空就弹对话框 */
        val syncReport: String? = null,
        /**
         * 用户排好顺序的那份「计划」，等着某个存档建好后自动写入。
         *
         * key = 存档槽位，value = 那个位的 mod 顺序（目录名，从高到低）。
         * 只在「那个位还没有 persist.game.json」时才有意义：有人先在启动器排完再进游戏建存档，
         * 那时没有文件可写，只能记下来，等回到启动器发现存档出现了再补写。
         */
        val pendingSlotOrder: Map<Int, List<String>> = emptyMap(),
    )

    private val repo = ModRepo()
    private val importer = ZipImport(repo)
    private val groupStore = ModGroups(app)
    private val aliasStore = ModAliases(app)

    /** 已在内存里读过的 pending（启动时读一次，之后跟着写）；声明在 init 之前 */
    private var pendingSlotOrder: Map<Int, List<String>> = emptyMap()

    init {
        // 加速通道需要 Context 拿开关和日志；失败就静默退回直连
        runCatching { WorkshopRepo.init(app) }
        // 上次排过但当时还没有存档的顺序，先读回来，补写时机在 onResume
        pendingSlotOrder = loadPendingSlotOrder()
    }

    private val _state = MutableStateFlow(Ui())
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
    fun refresh() {
        if (launchJob?.isActive == true) return
        // 开关连点、切回前台时旧扫描可能更晚完成，取消旧协程，禁止它回填过期覆盖记录。
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            val access = hasStorageAccess()
            _state.update { it.copy(hasAccess = access, loading = true, versionName = versionName()) }
            if (!access) {
                _state.update {
                    it.copy(
                        loading = false, mods = emptyList(), dataOverrides = emptyList(),
                        overlaps = ModRepo.OverlapCounts(), duplicateTitles = emptyList(),
                        sections = emptyList(),
                    )
                }
                return@launch
            }

            val t0 = android.os.SystemClock.elapsedRealtime()
            val fast = withContext(Dispatchers.IO) {
                repo.ensureDir()
                val hidden = repo.hideLegacyDisabled()
                if (hidden > 0) DdLog.i(ctx, "mods", "启用过滤：隐藏 $hidden 个旧禁用目录")
                val mods = scanMods()
                val installed = DataPack.isInstalled(ctx)
                ScanResult(
                    mods = mods,
                    installed = installed,
                    // 导入时记下的数；没有就先用 0，界面显示「容量统计中」，后台补
                    size = if (installed) DataPack.cachedSize(ctx) else 0L,
                    version = if (installed) DataPack.version(ctx) else null,
                    groups = groupStore.also { it.invalidate() }.snapshot(),
                )
            }
            val slotInfo = withContext(Dispatchers.IO) { SaveSlots.list() }
            _state.update {
                it.copy(
                    loading = false,
                    mods = fast.mods,
                    // 后台分析完成前先清掉上一批 MOD 的统计，避免刚禁用或移除的项继续提示。
                    dataOverrides = emptyList(),
                    overlaps = ModRepo.OverlapCounts(),
                    duplicateTitles = emptyList(),
                    packInstalled = fast.installed,
                    packSize = fast.size,
                    gameVersion = fast.version,
                    groups = fast.groups,
                    activeSlot = fast.groups.activeSlot,
                    saveSlots = slotInfo,
                    sections = fast.groups.arrangeForSlot(fast.mods, fast.groups.activeSlot),
                    pendingSlotOrder = pendingSlotOrder,
                )
            }
            DdLog.i(
                ctx, "perf",
                "首屏 ${android.os.SystemClock.elapsedRealtime() - t0}ms mods=${fast.mods.size} " +
                    "pack=${fast.installed}"
            )
            // 文件数、体积、跨 MOD 文件覆盖：要挨个 stat 几千个文件，放到界面出来之后再算。
            // 算完按 id 贴回当前列表，中途用户切了开关也不会错位。
            if (fast.mods.isNotEmpty()) {
                val analysis = withContext(Dispatchers.IO) {
                    runCatching { repo.analyze(fast.mods) }.onFailure { DdLog.e(ctx, "modfiles", it) }.getOrNull()
                }
                if (analysis != null) {
                    _state.update { ui ->
                        val patched = ui.mods.map { mod ->
                            val s = analysis.stats[mod.id] ?: return@map mod
                            mod.copy(fileCount = s.files, sizeBytes = s.bytes)
                        }
                        ui.copy(
                            mods = patched,
                            dataOverrides = repo.orderedOverrides(analysis.dataOverrides, ui.groups.loadOrderOf(patched, ui.activeSlot)),
                            overlaps = analysis.overlaps,
                            duplicateTitles = analysis.duplicateTitles,
                            sections = ui.groups.arrangeForSlot(patched, ui.activeSlot),
                        )
                    }
                    DdLog.i(
                        ctx, "perf",
                        "mod 统计 +${android.os.SystemClock.elapsedRealtime() - t0}ms " +
                            "dataOverrides=${analysis.dataOverrides.size} overlaps=${analysis.overlaps.assets}/" +
                            "${analysis.overlaps.merged} dupTitles=${analysis.duplicateTitles.size}"
                    )
                }
            }

            if (!fast.installed) return@launch
            // 容量：有记录就不再扫；没有才统计一次，统计完顺手存下来
            if (fast.size <= 0) {
                val size = withContext(Dispatchers.IO) { DataPack.sizeOf(ctx) }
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

    private fun scanMods(strict: Boolean = false): List<ModInfo> {
        val aliases = aliasStore.load()
        return repo.scan(strict).map { mod ->
            aliases[mod.id]?.let { mod.copy(customName = it) } ?: mod
        }
    }

    private data class ScanResult(
        val mods: List<ModInfo>,
        val installed: Boolean,
        val size: Long,
        val version: String?,
        val groups: ModGroups.Snapshot,
    )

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
        if (_state.value.launcherUpdate.busy) return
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
    ): ModPreconvert.Summary {
        // 只有真的开始转（超过 1.5 秒）才显示进度，避免每次都闪一下；
        // 正常情况下 45 个 mod 的指纹校验不到 1 秒，界面只显示「正在启动游戏…」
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
        return summary
    }

    /** 一键开启 / 关闭全部 mod（改 project.xml 后缀，启动游戏时同步进存档） */
    fun setAllMods(enabled: Boolean) {
        setModsEnabled(_state.value.mods, enabled, scope = "全部")
    }

    /**
     * 一键开启 / 关闭某个分组里的 mod。
     *
     * [groupIds] 是这个组里的 mod id；按当前状态决定方向：全开着就全关，否则全开。
     * 只是改文件后缀，和单点开关走同一条路径，启动游戏时一样会同步进存档。
     */
    fun setGroupMods(groupName: String, ids: List<String>) {
        val group = _state.value
        val targets = group.mods.filter { it.id in ids }
        if (targets.isEmpty()) {
            note("「$groupName」里没有 mod")
            return
        }
        // 全开着 → 关；否则 → 开。有一个没开就当成「要全开」，点两下能回到全关
        val enabled = targets.any { !it.enabled }
        setModsEnabled(targets, enabled, scope = "「$groupName」")
    }

    /**
     * 批量开关的共同实现。只处理状态和目标不一致的那些，已经是目标状态的不重复改动。
     */
    private fun setModsEnabled(mods: List<ModInfo>, enabled: Boolean, scope: String) {
        val targets = mods.filter { it.enabled != enabled }
        if (targets.isEmpty()) {
            note(if (enabled) "$scope 已经全部开启了" else "$scope 已经全部关闭了")
            return
        }
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update {
                it.copy(busy = "正在${if (enabled) "开启" else "关闭"} ${targets.size} 个 mod…")
            }
            val failed = withContext(Dispatchers.IO) {
                targets.count { m -> runCatching { repo.setEnabled(m, enabled) }.getOrDefault(false).not() }
            }
            _state.update { it.copy(busy = null) }
            DdLog.i(ctx, "mods", "setEnabled scope=$scope enabled=$enabled total=${targets.size} failed=$failed")
            refresh()
            note(
                if (failed == 0) "已${if (enabled) "开启" else "关闭"} $scope 的 ${targets.size} 个 mod（启动游戏时自动同步）"
                else "$scope 有 $failed 个没改成，可能目录被占用"
            )
        }
    }

    fun importDataPack(uri: Uri) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(packProgress = "准备中…") }
            val result = withContext(Dispatchers.IO) {
                DataPack.install(ctx, uri) { p ->
                    _state.update {
                        it.copy(packProgress = "${DataPack.gb(p.bytes)} · ${p.current.takeLast(36)}")
                    }
                }
            }
            _state.update { it.copy(packProgress = null) }
            note("数据包：${result.message}")
            refresh()
        }
    }

    /** 扫 Download 目录找数据包，找到就自动导入；找不到提示去下载 */
    fun checkAndImportDataPack() {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(busy = "正在检查 Download 目录…") }
            val found = withContext(Dispatchers.IO) { DataPack.findInDownloads() }
            if (found == null) {
                _state.update { it.copy(busy = null) }
                note("数据包检查：Download 目录里没找到可导入的安装包，先用「导入数据包」选原版 APK，或把 APK 放进 Download 后点「检查数据包」")
                return@launch
            }
            note("数据包检查：找到 ${found.name}，开始导入")
            _state.update { it.copy(busy = null) }
            importDataPack(android.net.Uri.fromFile(found))
        }
    }

    fun removeDataPack() {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(busy = "正在删除数据包…") }
            val ok = withContext(Dispatchers.IO) { DataPack.remove(ctx) }
            _state.update { it.copy(busy = null) }
            note(if (ok) "数据包已删除" else "删除未完成")
            refresh()
        }
    }

    // 同一帧点开关再点启动时，不能让磁盘扫描抢在改名之前读到旧状态。
    private var toggleJob: kotlinx.coroutines.Job? = null

    fun toggle(info: ModInfo, enabled: Boolean) {
        if (launchJob?.isActive == true) return
        val previous = toggleJob
        toggleJob = viewModelScope.launch {
            previous?.join()
            val ok = withContext(Dispatchers.IO) { repo.setEnabled(info, enabled) }
            if (ok && !enabled) {
                // 禁用后从当前槽位的顺序表里摘掉，别让它把后面的 mod 一起顶下去
                dropDisabledFromSlotOrder(groupStore.snapshot().activeSlot, setOf(info.id))
            }
            val name = info.displayName
            note(
                if (ok) {
                    if (enabled) "已启用 $name（启动游戏时自动同步）" else "已禁用 $name（启动游戏时自动同步）"
                } else "改名失败：目录可能被占用"
            )
            refresh()
        }
    }

    fun delete(info: ModInfo) {
        viewModelScope.launch {
            _state.update { it.copy(busy = "正在删除 ${info.displayName}") }
            val ok = withContext(Dispatchers.IO) { repo.delete(info) }
            if (ok) {
                aliasStore.remove(info.id)
                // 工坊安装记录一并清掉，工坊页不再显示「已安装」
                val key = prefs.all.keys.firstOrNull {
                    it.startsWith("dir_") && prefs.getString(it, null) == info.dir.name
                }
                if (key != null) {
                    prefs.edit().remove(key.removePrefix("dir_")).remove(key).apply()
                }
                loadWorkshopInstalled()
            }
            _state.update { it.copy(busy = null) }
            note(if (ok) "已删除 ${info.displayName}" else "删除不完整，可能有文件被占用")
            refresh()
        }
    }

    /**
     * 多选批量删除：一次删掉选中的所有 mod。
     * 每个 mod 单独走一遍删除流程（目录、转换备份、别名、工坊安装记录），
     * 中途某个失败不影响其他，最后统一报结果。
     */
    fun deleteMany(infos: List<ModInfo>) {
        if (infos.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(busy = "正在删除 ${infos.size} 个 mod…") }
            var failed = 0
            for (info in infos) {
                val ok = withContext(Dispatchers.IO) { repo.delete(info) }
                if (ok) {
                    aliasStore.remove(info.id)
                    val key = prefs.all.keys.firstOrNull {
                        it.startsWith("dir_") && prefs.getString(it, null) == info.dir.name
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
            note(
                if (failed == 0) "已删除 ${infos.size} 个 mod"
                else "已删除 ${infos.size - failed} 个，$failed 个删除不完整（可能有文件被占用）"
            )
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
            ui.copy(
                mods = mods, sections = ui.groups.arrangeForSlot(mods, ui.activeSlot),
                dataOverrides = repo.orderedOverrides(ui.dataOverrides, ui.groups.loadOrderOf(mods, ui.activeSlot)),
            )
        }
        note("自定义名称 ${mod.originalName} -> ${alias.ifBlank { mod.originalName }}", "mods")
        return true
    }

    // ---------------- 自定义分组 ----------------

    /** 分组只影响启动器里的列表，不动 mods 目录结构（游戏只认平铺的 mod 文件夹） */
    private fun syncGroups() {
        val snap = groupStore.snapshot()
        val sections = snap.arrangeForSlot(_state.value.mods, snap.activeSlot)
        _state.update {
            it.copy(
                groups = snap,
                activeSlot = snap.activeSlot,
                sections = sections,
                dataOverrides = repo.orderedOverrides(it.dataOverrides, sections.flatMap { section -> section.mods }),
            )
        }
        queueIfNoSave(snap.activeSlot, sections.flatMap { it.mods })
    }

    /**
     * 禁用 mod 后，它原来在 [loadOrder] 里的位置会把它后面的 mod 一起往后顶。
     * 把禁用项从当前槽位的顺序表里摘掉，否则「先禁用第 1 个、再启动」时，
     * 剩下的 mod 会整体顺延一位，覆盖优先级跟玩家看到的列表对不上。
     */
    private fun dropDisabledFromSlotOrder(slot: Int, disabledIds: Set<String>) {
        if (disabledIds.isEmpty()) return
        val snap = groupStore.snapshot()
        val ids = snap.slotOrderOf(slot)
        if (ids.isEmpty() || ids.none { it in disabledIds }) return
        groupStore.setSlotOrder(slot, ids.filter { it !in disabledIds })
    }

    /**
     * 当前槽位还没建档时，把排好的顺序记成「待补写」。
     *
     * 所有改变顺序的入口（拖动、移动分组、开关 mod、切槽位）最后都会走 [syncGroups]，
     * 所以在这一处记录就够，不用每个调用点都写一遍。
     *
     * [loadOrder] 是整个显示顺序（含已禁用的 mod）：只把启用中的 mod 记进待补写，
     * 已禁用的不该出现在游戏存档的启用列表里。
     *
     * 存档已经存在时**不清**记录：清不清由真正写盘成功的那些地方决定
     * （[launchGame] / [flushPendingSlotOrder]），否则「建完档又拖了一下」会把顺序丢掉。
     */
    private fun queueIfNoSave(slot: Int, loadOrder: List<ModInfo>) {
        val enabled = loadOrder.filter { it.enabled }.map { it.id }
        if (enabled.isEmpty()) return
        if (SaveSlots.gameFile(slot).isFile) return
        setPendingOrder(slot, enabled)
    }

    /** 切存档位：列表顺序、拖动排序、同步目标全跟着换 */
    fun setActiveSlot(slot: Int) {
        val slots = _state.value.saveSlots
        if (slots.isNotEmpty() && slots.none { it.index == slot }) return
        groupStore.setActiveSlot(slot)
        DdLog.i(getApplication(), "slot", "active=$slot")
        syncGroups()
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

    /**
     * 拖动排序落库。**只写当前存档位**的顺序：游戏里每个存档各有一份 mod 顺序，
     * 以前这里写的是全局一份、同步时刷进所有存档，所以三个存档会互相打架。
     *
     * [ids] 是这一组拖动后的完整段内顺序。把这一段替换进「当前槽位的整体顺序」里，
     * 别的段原样保留，这样跨组拖动和段间顺序都不会被冲掉。
     */
    fun reorderGroup(groupId: String?, ids: List<String>) {
        val snap = groupStore.snapshot()
        val sections = snap.arrangeForSlot(_state.value.mods, snap.activeSlot)
        val isTarget = { s: ModGroups.Section -> (s.group?.id.orEmpty()) == groupId.orEmpty() }
        val next = ArrayList<String>()
        for (s in sections) {
            if (isTarget(s)) next.addAll(ids) else next.addAll(s.mods.map { it.id })
        }
        groupStore.setOrder(groupId, ids)
        groupStore.setSlotOrder(snap.activeSlot, next)
        // syncGroups 里会顺手把「还没建档」的顺序记成待补写
        syncGroups()
    }

    fun setDownloadGroup(groupId: String?) {
        groupStore.setDownloadTarget(groupId)
        syncGroups()
    }

    /**
     * 手动强制同步：把启动器里「哪些 mod 开着 + 它们的顺序」重新写进**当前存档位**。
     *
     * 和启动前那次自动同步走同一条路（[ModOrderSync.sync]），区别是：
     * 先重新扫盘拿最新的 project.xml / project.xml.off 状态，再把结果原样报给用户，
     * 所以游戏里没勾上 / 顺序不对时，点一下就能对齐，不用靠猜。
     * 游戏里每个存档的 mod 顺序是各一份的，这里只同步 UI 上选中的那个位子。
     */
    fun forceSyncMods() {
        if (_state.value.syncRunning || launchJob?.isActive == true) return
        viewModelScope.launch {
            _state.update { it.copy(syncRunning = true) }
            toggleJob?.join()
            flushJob?.join()
            val ctx = getApplication<Application>()
            val report = withContext(Dispatchers.IO) {
                runCatching {
                    val mods = scanMods(strict = true)
                    groupStore.invalidate()
                    val snap = groupStore.snapshot()
                    val slot = snap.activeSlot
                    // 当前存档位下的列表顺序（段间按分组，段内按这个位子排过的顺序）
                    val ordered = snap.loadOrderOf(mods, slot)
                    val analysis = repo.analyze(ordered)
                    _state.update {
                        it.copy(
                            mods = mods, groups = snap, activeSlot = slot, dataOverrides = analysis.dataOverrides,
                            overlaps = analysis.overlaps, duplicateTitles = analysis.duplicateTitles,
                            saveSlots = SaveSlots.list(),
                            sections = snap.arrangeForSlot(mods, slot),
                        )
                    }
                    if (ordered.isEmpty()) return@runCatching "没有 Mod 可以同步"
                    val r = ModOrderSync.sync(ordered, slot)
                    DdLog.i(ctx, "modorder", "manual slot=$slot: ${r.summary}")
                    r.notes.forEach { DdLog.i(ctx, "modorder", it) }
                    // 没建档：记下顺序，等玩家进游戏建完档回来自动补写（只记启用中的）
                    if (r.noSaveYet) setPendingOrder(slot, ordered.filter { it.enabled }.map { it.id })
                    // 真写进存档了才清暂存；结构不认识时保留，别静默丢掉排好的顺序
                    else if (r.saves > 0 && r.skipped.isEmpty()) clearPendingOrder(slot)
                    val names = ordered.filter { it.enabled }
                        .map { m -> m.title.trim().ifBlank { m.id } }
                    buildString {
                        append(r.summary)
                        if (r.noSaveYet) {
                            append("\n\n建好档回来自动写入存档 ${slot + 1}：")
                        } else {
                            append("\n\n写入存档 ${slot + 1}：")
                        }
                        if (names.isEmpty()) {
                            append("\n（全部关闭）")
                        } else {
                            names.forEachIndexed { i, name -> append("\n${i + 1}. $name") }
                        }
                    }
                }.getOrElse { "同步失败：${it.message ?: it.javaClass.simpleName}" }
            }
            _state.update { it.copy(syncRunning = false, syncReport = report) }
        }
    }

    fun dismissSyncReport() {
        _state.update { it.copy(syncReport = null) }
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
        if (uris.isEmpty()) return
        viewModelScope.launch {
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
            note(summary)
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

    fun loadSnapshots() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { SaveRepo.list() }.getOrDefault(emptyList())
            }
            _state.update { it.copy(snapshots = list) }
        }
    }

    fun backupSaves() {
        if (_state.value.saveBusy) return
        viewModelScope.launch {
            _state.update { it.copy(saveBusy = true) }
            val r = withContext(Dispatchers.IO) { runCatching { SaveRepo.create("manual") } }
            _state.update { it.copy(saveBusy = false) }
            r.onSuccess { s ->
                DdLog.i(getApplication(), "save", "backup ok ${s.file.name} ${s.sizeBytes}")
                loadSnapshots()
                note("已备份存档：${s.file.name}")
            }.onFailure {
                DdLog.e(getApplication(), "save", it)
                note("备份失败：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    /** 从文件管理器挑来的 zip 导入存档（覆盖前自动备份，导入的包也存一份快照） */
    fun importSave(uri: Uri) {
        if (_state.value.saveBusy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(saveBusy = true) }
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val tmp = File(ctx.cacheDir, "import-save-${System.currentTimeMillis()}.zip")
                    try {
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            tmp.outputStream().use { input.copyTo(it) }
                        } ?: throw IllegalStateException("读不到这个文件（可能已被移走，或没有读取权限）")
                        SaveRepo.importFrom(tmp)
                    } finally {
                        tmp.delete()
                    }
                }
            }
            _state.update { it.copy(saveBusy = false) }
            r.onSuccess { snap ->
                DdLog.i(ctx, "save", "import ok ${snap.file.name} ${snap.sizeBytes}")
                loadSnapshots()
                note("已导入存档，覆盖前的存档留成了「导入前自动备份」")
            }.onFailure {
                DdLog.e(ctx, "save", it)
                note("导入失败：${FailText.of(it)}")
            }
        }
    }

    fun restoreSave(id: String) {
        if (_state.value.saveBusy) return
        val snap = _state.value.snapshots.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            _state.update { it.copy(saveBusy = true) }
            val r = withContext(Dispatchers.IO) { runCatching { SaveRepo.restore(snap) } }
            _state.update { it.copy(saveBusy = false) }
            r.onSuccess {
                DdLog.i(getApplication(), "save", "restore ok ${snap.file.name}")
                loadSnapshots()
                note("已还原 ${snap.timeText} 的存档（旧存档另存了一份）")
            }.onFailure {
                DdLog.e(getApplication(), "save", it)
                note("还原失败：${it.message ?: it.javaClass.simpleName}")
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

    fun clearSaveNote() = _state.update { it.copy(saveNote = null) }

    fun deleteSave(id: String) {
        val snap = _state.value.snapshots.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { SaveRepo.delete(snap) } }
            loadSnapshots()
            note("已删除这个备份")
        }
    }

    /** 一键清空备份历史：删掉旧快照，保留最新一份；游戏当前存档不受影响 */
    fun wipeSnapshots() {
        if (_state.value.saveBusy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(saveBusy = true) }
            val r = withContext(Dispatchers.IO) { runCatching { SaveRepo.wipeHistory() } }
            _state.update { it.copy(saveBusy = false) }
            r.onSuccess { n ->
                DdLog.i(ctx, "save", "wipe-history ok deleted=$n")
                loadSnapshots()
                note(if (n > 0) "已清空历史备份（删了 $n 份，最新一份和当前存档都保留）" else "历史备份已经是空的")
            }.onFailure {
                DdLog.e(ctx, "save", it)
                note("清空失败：${it.message ?: it.javaClass.simpleName}")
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
            val r = withContext(Dispatchers.IO) { runCatching { ModsBackup.create() } }
            _state.update { it.copy(modsBackupBusy = false) }
            r.onSuccess { s ->
                DdLog.i(ctx, "modsbackup", "ok ${s.id} ${SaveRepo.sizeText(s.sizeBytes)}")
                loadModsSnapshots()
                note("mods 已备份（${SaveRepo.sizeText(s.sizeBytes)}），存在 Documents/${Game.modBackups}")
            }.onFailure {
                DdLog.e(ctx, "modsbackup", it)
                note("备份失败：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    /** 还原 mods 备份：整目录换入，游戏开着会因文件被占用失败，弹窗里已提醒 */
    fun restoreModsBackup(id: String) {
        if (_state.value.modsBackupBusy) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val snap = _state.value.modsSnaps.firstOrNull { it.id == id } ?: return@launch
            _state.update { it.copy(modsBackupBusy = true, busy = "正在还原 mods…") }
            val r = withContext(Dispatchers.IO) { runCatching { ModsBackup.restore(snap) } }
            _state.update { it.copy(modsBackupBusy = false, busy = null) }
            r.onSuccess {
                DdLog.i(ctx, "modsbackup", "restore ok ${snap.id}")
                loadModsSnapshots()
                refresh()
                note("mods 已还原自 ${snap.timeText} 的备份")
            }.onFailure {
                DdLog.e(ctx, "modsbackup", it)
                note("还原失败：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    fun deleteModsBackup(id: String) {
        if (_state.value.modsBackupBusy) return
        viewModelScope.launch {
            val snap = _state.value.modsSnaps.firstOrNull { it.id == id } ?: return@launch
            withContext(Dispatchers.IO) { runCatching { ModsBackup.delete(snap) } }
            loadModsSnapshots()
            note("已删除这个 mods 备份")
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
        val targets = _state.value.mods.filter { it.id in names && it.enabled }
        if (targets.isEmpty()) {
            note("这些 MOD 已经处于禁用状态")
            return
        }
        runCatching {
            org.json.JSONArray(targets.map { it.id }).toString()
        }.onSuccess { saved ->
            ctx.getSharedPreferences("crash-debug", 0).edit()
                .putString("suspect-disabled", saved)
                .apply()
        }
        note("排查对象：" + suspects.take(8).joinToString("、") { it.title.ifBlank { it.dirName } })
        setModsEnabled(targets, false, "本次新增的 MOD")
    }

    /** 恢复上面「排查模式」临时禁用的 MOD。 */
    fun restoreSuspectMods() {
        val ctx = getApplication<Application>()
        val prefs = ctx.getSharedPreferences("crash-debug", 0)
        val raw = prefs.getString("suspect-disabled", null)
        if (raw.isNullOrBlank()) {
            note("没有需要恢复的 MOD")
            return
        }
        val names = runCatching {
            val arr = org.json.JSONArray(raw)
            List(arr.length()) { arr.optString(it) }.toSet()
        }.getOrDefault(emptySet())
        prefs.edit().remove("suspect-disabled").apply()
        if (names.isEmpty()) {
            note("没有需要恢复的 MOD")
            return
        }
        val targets = _state.value.mods.filter { it.id in names && !it.enabled }
        if (targets.isEmpty()) {
            note("这些 MOD 已经恢复或已被删除")
            return
        }
        setModsEnabled(targets, true, "排查时禁用的 MOD")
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
        /** 当前列表是不是联网搜索结果 */
        val onlineSource: Boolean = false,
        val onlineLoadingMore: Boolean = false,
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
        val shown: List<WorkshopCatalog.Entry> get() = results.take(visible)
    }

    private val _ws = MutableStateFlow(WorkshopState())
    val ws: StateFlow<WorkshopState> = _ws.asStateFlow()

    /** 工坊列表的滚动位置。进详情、去设置再返回时不跳回顶部。 */
    var wsListIndex = 0
    var wsListOffset = 0

    private val prefs get() = getApplication<Application>().getSharedPreferences("workshop", 0)

    // ---------------- 待建存档的「预排顺序」 ----------------

    /** 专门存 pending 顺序的 prefs，别和工坊那堆混在一起 */
    private val orderPrefs
        get() = getApplication<Application>().getSharedPreferences("slot_pending", 0)

    private fun loadPendingSlotOrder(): Map<Int, List<String>> {
        val out = HashMap<Int, List<String>>()
        orderPrefs.all.forEach { (k, v) ->
            if (!k.startsWith("p")) return@forEach
            val slot = k.removePrefix("p").toIntOrNull() ?: return@forEach
            val ids = (v as? String).orEmpty().split('\n').filter { it.isNotBlank() }
            if (ids.isNotEmpty()) out[slot] = ids
        }
        return out
    }

    private fun savePendingSlotOrder(map: Map<Int, List<String>>) {
        pendingSlotOrder = map
        val editor = orderPrefs.edit().clear()
        map.forEach { (slot, ids) -> editor.putString("p$slot", ids.joinToString("\n")) }
        editor.apply()
    }

    private fun setPendingOrder(slot: Int, ids: List<String>) {
        val next = HashMap(pendingSlotOrder)
        if (ids.isEmpty()) next.remove(slot) else next[slot] = ids
        savePendingSlotOrder(next)
        _state.update { it.copy(pendingSlotOrder = next) }
    }

    private fun clearPendingOrder(slot: Int) {
        if (!pendingSlotOrder.containsKey(slot)) return
        val next = HashMap(pendingSlotOrder)
        next.remove(slot)
        savePendingSlotOrder(next)
        _state.update { it.copy(pendingSlotOrder = next) }
    }

    /**
     * 回到启动器时补写「排好了但当时没有存档」的顺序。
     *
     * 典型场景：新玩家先在启动器把 mod 排好，然后进游戏建存档 —— 那时 `persist.game.json`
     * 还不存在，顺序没地方写，进游戏自然是默认顺序。这里在回到启动器、发现那个槽位
     * 已经有存档了，就把当初排的顺序补进去。
     *
     * 只补写**明确记过**的槽位，绝不猜；写完就清掉记录，不会反复覆盖玩家后来在游戏里的改动。
     */
    private var flushJob: kotlinx.coroutines.Job? = null

    fun flushPendingSlotOrder() {
        if (pendingSlotOrder.isEmpty() || launchJob?.isActive == true ||
            flushJob?.isActive == true || _state.value.syncRunning) return
        flushJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            val done = ArrayList<Int>()
            withContext(Dispatchers.IO) {
                val mods = repo.scan()
                pendingSlotOrder.forEach { (slot, ids) ->
                    val file = SaveSlots.gameFile(slot)
                    if (!file.isFile) return@forEach
                    val rank = ids.withIndex().associate { it.value to it.index }
                    // 按当时记下的顺序重排，磁盘上已经没有的 mod 自动忽略
                    val ordered = mods.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
                    val r = runCatching { ModOrderSync.sync(ordered, slot) }.getOrNull()
                    DdLog.i(ctx, "modorder", "flush slot=$slot ${r?.summary ?: "失败"}")
                    r?.notes?.forEach { DdLog.i(ctx, "modorder", "  $it") }
                    // 只有「真的写成功了」才清记录。
                    // 存档结构不认识（skipped 非空）时留着，免得把用户排的顺序静默丢掉；
                    // 本来就已经一致（changed=0 且没跳过）也算成功。
                    val ok = r != null && r.saves > 0 && r.skipped.isEmpty()
                    if (ok) done.add(slot)
                }
            }
            done.forEach { slot ->
                clearPendingOrder(slot)
                DdLog.i(ctx, "modorder", "slot $slot 的存档已建好，预排顺序补写完成")
            }
            if (done.isNotEmpty()) refresh()
        }
    }
    private val settings get() = getApplication<Application>().getSharedPreferences("settings", 0)

    fun loadWorkshopInstalled() {
        val root = Game.modsDir()
        val map = prefs.all.mapNotNull { (k, v) ->
            val id = k.toLongOrNull() ?: return@mapNotNull null
            val at = v as? Long ?: 0L
            // 目录已经不在了（在启动器里删的、或外部文件管理器删的）就顺手清掉记录，
            // 工坊页不再显示「已安装」。没有 dir_ 记录的老条目（0.4.0 之前）没法校验，保持原样。
            val storedName = prefs.getString("dir_$id", null)
            val dirName = storedName?.removePrefix(ModRepo.DISABLED_PREFIX)
            val visible = dirName?.let { matchInstalledModDir(root, it) }
            if (storedName != null && visible == null) {
                prefs.edit().remove(id.toString()).remove("dir_$id").apply()
                return@mapNotNull null
            }
            if (dirName != null && storedName != visible) {
                prefs.edit().putString("dir_$id", visible).apply()
            }
            id to at
        }.toMap()
        _ws.update { it.copy(installed = map) }
    }

    /**
     * 从工坊装过的 mod：mod 目录名 → (workshop id, 安装时的 time_updated)。
     * 只有走过工坊下载的 mod 才有这份记录，手动拖进来的 zip 没有，也就没法检查更新。
     */
    private fun installedWorkshopMap(): Map<String, Pair<Long, Long>> {
        val out = LinkedHashMap<String, Pair<Long, Long>>()
        val root = Game.modsDir()
        val all = prefs.all
        all.forEach { (k, v) ->
            if (!k.startsWith("dir_")) return@forEach
            val id = k.removePrefix("dir_").toLongOrNull() ?: return@forEach
            val storedName = v as? String ?: return@forEach
            val name = ModRepo.logicalId(File(storedName))
            // 目录已经没了的记录：跳过并清掉，检查更新不再把它们算进来
            val matched = matchInstalledModDir(root, name ?: storedName)
            if (matched == null) {
                prefs.edit().remove(id.toString()).remove("dir_$id").apply()
                return@forEach
            }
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
        val map = installedWorkshopMap()
        if (map.isEmpty()) {
            note("没有从工坊安装的 mod，没法检查更新")
            return
        }
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            _state.update { it.copy(updateBusy = true, updateStatus = "检查 ${map.size} 个 mod 的更新…") }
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
        val entry = installedWorkshopMap()[dirName] ?: run {
            note("找不到 $dirName 对应的工坊条目")
            return
        }
        installFromWorkshop(entry.first, dirName)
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
                last = it
                DdLog.i(getApplication(), "retry", "attempt ${i + 1}/$times failed: ${it.message}")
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
        if (names.isEmpty()) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            var ok = 0
            var fail = 0
            names.forEachIndexed { idx, name ->
                _state.update { it.copy(updateBusy = true, updateStatus = "(${idx + 1}/${names.size}) 更新 $name") }
                val id = installedWorkshopMap()[name]?.first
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

    /** 进工坊页时调用：解析内置目录（一次），把 key 一起读出来 */
    fun wsInit() {
        // 只用创意工坊的在线内容，内置那 670 条目录不再参与列表。
        // 注意：这里**不**自动拉列表——进页就联网（首次连 CM 要 ~64s）又慢又挡路。
        // 列表空着只显示提示，用户点「搜索整个工坊」/ 打字搜索 / 点「刷新」才联网。
        _ws.update {
            it.copy(
                apiKey = settings.getString("steam_api_key", "").orEmpty(),
                chunkConcurrency = chunkConcurrency(),
            )
        }
    }

    /** 重新拉第一页（切排序、切时间窗、或者列表空着的时候用） */
    fun wsReload() {
        _ws.update { it.copy(onlinePage = 0) }
        wsSearchOnline(append = false)
    }

    fun wsSetTimeWindow(w: WorkshopCatalog.TimeWindow) {
        _ws.update { it.copy(timeWindow = w) }
        wsReload()
    }

    fun wsLeave() {
        // 页面关掉就把目录放掉，别一直占着
        WorkshopCatalog.release()
        _ws.update {
            it.copy(
                results = emptyList(), catalogTotal = 0, collectionEntries = emptyList(),
                collections = emptyList(), topTags = emptyList(),
            )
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
        val text = _ws.value.queryDraft
        if (text == _ws.value.query && _ws.value.loadingList) return
        _ws.update {
            it.copy(query = text, queryDraft = text, onlinePage = 0, showSubs = false)
        }
        wsSearchOnline(append = false)
    }

    /** 清空输入框：草稿和已提交的词一起清，列表回到浏览态 */
    fun wsClearQuery() {
        _ws.update { it.copy(queryDraft = "", query = "") }
    }

    /** 输入框里是工坊 ID / 链接时点「打开」：清掉草稿，避免链接被当成搜索词 */
    private fun consumeDraftQuery() {
        _ws.update { it.copy(queryDraft = "", query = "") }
    }

    fun wsSetSort(sort: WorkshopCatalog.Sort) {
        _ws.update { it.copy(sort = sort) }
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
                s.results.size < s.onlineTotal && !s.loadingList && !s.onlineLoadingMore -> {
                    _ws.update { it.copy(onlineLoadingMore = true) }
                    wsSearchOnline(append = true)
                }
                else -> Unit
            }
            return
        }
        _ws.update { it.copy(visible = it.visible + 36) }
    }

    /** 清掉筛选重新拉第一页 */
    fun wsResetSource() {
        _ws.update {
            it.copy(collection = null, tag = null, queryDraft = "", query = "", onlinePage = 0)
        }
        wsReload()
    }

    fun wsShowSettings(show: Boolean) {
        _ws.update { it.copy(showSettings = show) }
    }

    fun wsSaveKey(key: String) {
        settings.edit().putString("steam_api_key", key.trim()).apply()
        _ws.update { it.copy(apiKey = key.trim(), showSettings = false) }
        wsNote(if (key.isBlank()) "已清空 API Key，改用内置目录搜索" else "已保存，可联网搜索整个工坊")
    }

    /** 打开条目详情：先用本地元数据秒开，再后台补完整简介 */
    fun wsOpen(entry: WorkshopCatalog.Entry) {
        _ws.update {
            it.copy(item = WorkshopRepo.itemOf(entry), error = null, targetId = entry.id, looking = false)
        }
        viewModelScope.launch {
            val full = runCatching { WorkshopRepo.details(entry.id) }.getOrNull() ?: return@launch
            if (_ws.value.targetId == entry.id) _ws.update { it.copy(item = full) }
        }
    }

    /**
     * 粘贴链接 / ID 打开。
     * 先当"合集"试一次（合集能一次带出几十上百个 mod），不是合集再当单条查。
     */
    fun wsLookup() {
        val id = WorkshopRepo.parseId(_ws.value.queryDraft.ifBlank { _ws.value.query })
        if (id == null) {
            _ws.update { it.copy(error = "认不出工坊 ID，贴链接或纯数字都行", item = null) }
            return
        }
        consumeDraftQuery()
        viewModelScope.launch {
            _ws.update {
                it.copy(
                    looking = true, error = null, item = null, targetId = id,
                    collectionEntries = emptyList(), collection = null, tag = null, onlinePage = 0,
                )
            }
            val children = runCatching { WorkshopRepo.collection(id) }.getOrNull()
            if (!children.isNullOrEmpty()) {
                _ws.update { it.copy(status = "展开合集：${children.size} 个条目") }
                val collected = ArrayList<WorkshopRepo.Item>(children.size)
                children.chunked(100).forEachIndexed { i, batch ->
                    _ws.update { it.copy(status = "读取元数据 ${collected.size}/${children.size}") }
                    runCatching { WorkshopRepo.detailsBatch(batch) }.getOrNull()?.let { collected += it }
                }
                val entries = collected.map { it.toEntry(collectionId = id.toString()) }
                if (entries.isEmpty()) {
                    _ws.update { it.copy(looking = false, status = "", error = "合集里没有可用的条目") }
                    return@launch
                }
                _ws.update {
                    it.copy(
                        looking = false, status = "",
                        collectionEntries = entries,
                        collection = null, tag = null, query = "", queryDraft = "",
                        onlineSource = false, onlineTotal = 0, onlinePage = 0,
                    )
                }
                recompute()
                wsNote("已展开合集：${entries.size} 个 mod")
                return@launch
            }

            val result = runCatching { WorkshopRepo.details(id) }
            _ws.update {
                it.copy(
                    looking = false,
                    item = result.getOrNull(),
                    error = result.exceptionOrNull()?.let { e -> e.message ?: e.javaClass.simpleName },
                )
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
        if (account != null) {
            return runCatching {
                retryIo(times = 2) {
                    WorkshopRepo.searchViaCm(
                        account.toSession("DD Launcher"), text, page, sort, queryTypeOverride, days,
                    )
                }
            }.recoverCatching { cmErr ->
                DdLog.i(ctx, "search", "登录态 CM 失败，退回网页抓取：${cmErr.message}")
                WorkshopBrowseRepo.search(text, page, sort, days = days)
                    .let { WorkshopRepo.SubscriptionPage(it.items, it.total) }
            }.getOrThrow()
        }
        if (key.isNotEmpty()) {
            return WorkshopRepo.queryFiles(key, text, page, sort)
                .let { WorkshopRepo.SubscriptionPage(it, it.size) }
        }
        return runCatching {
            retryIo(times = 2) {
                WorkshopRepo.searchAnonymousViaCm(text, page, sort, queryTypeOverride, days)
            }
        }.recoverCatching { cmErr ->
            DdLog.i(ctx, "search", "匿名 CM 失败，退回网页抓取：${cmErr.message}")
            WorkshopBrowseRepo.search(text, page, sort, days = days)
                .let { WorkshopRepo.SubscriptionPage(it.items, it.total) }
        }.getOrThrow()
    }

    /**
     * 搜索整个工坊：公开条目匿名可搜（CM / 网页兜底），登录 / API Key 只是更快的备用链路。
     *
     * 排序策略照搬上游 `searchCurrentGameWorkshop`：
     * **有搜索词时一律按「文本相关度」搜、且不限时间窗**。
     * 否则「本周 + 订阅最多」这类过滤会叠在关键词上，把结果压到几乎没有，
     * 表现出来就是「搜不到东西」。UI 上用户选的排序/时间窗保持不变，只影响浏览。
     */
    fun wsSearchOnline(append: Boolean = false) {
        val key = _ws.value.apiKey.trim()
        val account = SteamAuth.load(getApplication())
        val text = _ws.value.query.trim()
        val searching = text.isNotBlank()
        // 搜索就用 Popular 的文本相关度 query_type（12），时间窗不参与
        val reqSort = if (searching) WorkshopCatalog.Sort.Popular else _ws.value.sort
        val reqDays = if (searching) 0 else if (reqSort.supportsTimeWindow) _ws.value.timeWindow.days else 0
        val page = if (append) _ws.value.onlinePage + 1 else 1
        val ctx = getApplication<Application>()
        DdLog.i(
            ctx, "search",
            "start text=[$text] sort=${reqSort.label}${if (reqSort != _ws.value.sort) "(UI:${_ws.value.sort.label})" else ""} " +
                "days=$reqDays page=$page loggedIn=${account != null} hasKey=${key.isNotEmpty()}",
        )
        viewModelScope.launch {
            // 刷新（非翻页）时不清空旧列表，避免搜一下先闪成空白
            _ws.update { it.copy(loadingList = true, error = null, onlinePage = page) }
            val res = runCatching {
                // 30 秒硬超时：网络卡住时别让用户一直看着转圈
                withTimeout(SEARCH_TIMEOUT_MS) {
                    searchWorkshopOnce(account, key, text, page, reqSort, days = reqDays)
                }
            }
            res.onSuccess { result ->
                DdLog.i(ctx, "search", "ok items=${result.items.size} total=${result.total}")
                val entries = result.items.map { it.toEntry() }
                val merged = if (append) {
                    (_ws.value.results + entries).distinctBy { e -> e.id }
                } else {
                    entries
                }
                // 服务端已经按关键词筛过一遍，这里**不能**再用本地目录的「标题/摘要包含」规则
                // 二次过滤：CM 的相关性看的是全文和标签，本地只看标题+160 字摘要，
                // 一过滤就会把真结果全吃掉，表现出来就是「搜到了却是空列表」。
                _ws.update {
                    it.copy(
                        loadingList = false,
                        onlineLoadingMore = false,
                        collectionEntries = merged.toMutableList(),
                        onlinePage = page,
                        onlineTotal = result.total,
                        onlineSource = true,
                        results = merged,
                        visible = merged.size.coerceAtLeast(36),
                    )
                }
                if (entries.isEmpty() && !append) {
                    _ws.update { it.copy(error = "没有匹配的 mod") }
                }
            }.onFailure { e ->
                DdLog.e(getApplication(), "search", e)
                val networkish = generateSequence(e) { it.cause }.any {
                    it is java.io.IOException ||
                        it is kotlinx.coroutines.TimeoutCancellationException ||
                        it.javaClass.simpleName.contains("Timeout", ignoreCase = true)
                }
                _ws.update {
                    it.copy(
                        loadingList = false,
                        onlineLoadingMore = false,
                        error = if (networkish)
                            "连不上创意工坊：网络环境可能无法直连 Steam，开加速器 / 科学上网后重试，或登录 Steam 账号"
                        else "联网搜索失败：${FailText.of(e)}",
                    )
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
        if (_state.value.cacheBusy) return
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
        viewModelScope.launch {
            val info = SteamProfile.fetch(ctx, acc.steamId) ?: return@launch
            _ws.update { it.copy(persona = info.persona, avatarUrl = info.avatar) }
        }
    }

    /**
     * App 启动时后台预热工坊链路：CM 节点目录 + 登录态的 access token。
     * 失败一律静默（没网/没登录都不打扰），只是让之后进工坊页少等。
     */
    fun warmWorkshop() {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val t0 = System.currentTimeMillis()
            val dirMs = runCatching { WorkshopRepo.warmCmDirectory() }
                .onFailure { DdLog.i(ctx, "warm", "CM 目录预热失败：${it.message}") }
                .getOrNull()
            var tokenOk = false
            if (SteamAuth.load(ctx) != null) {
                tokenOk = runCatching { ensureAccessToken() }.isSuccess
            }
            DdLog.i(
                ctx, "warm",
                "预热完成 dir=${dirMs ?: -1}ms token=$tokenOk total=${System.currentTimeMillis() - t0}ms",
            )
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

    private suspend fun accessTokenFrom(acc: SteamAuth.Account): String {
        val ctx = getApplication<Application>()
        SteamAuth.cachedAccessToken(ctx)?.let { return it }
        val tokens = withContext(Dispatchers.IO) {
            SteamAuth.client(WorkshopRepo.http)
                .generateAccessTokenForApp(acc.toSession("DD Launcher"), allowRenewal = true)
        }
        tokens.refreshToken?.let { SteamAuth.save(ctx, acc.copy(refreshToken = it)) }
        SteamAuth.putAccessToken(ctx, tokens.accessToken)
        return tokens.accessToken
    }

    private suspend fun ensureAccessToken(): String {
        val acc = SteamAuth.load(getApplication()) ?: throw IllegalStateException("还没有登录 Steam")
        return accessTokenFrom(acc)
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
                    loggedIn = true,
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
        SteamAuth.logout(ctx)
        SteamProfile.clear(ctx)
        pendingLogin?.close()
        pendingLogin = null
        _ws.update {
            it.copy(
                loggedIn = false, accountName = "", steamId = 0L,
                persona = "", avatarUrl = "",
                subscriptions = emptyList(), subsTotal = 0, showSubs = false,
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
        viewModelScope.launch {
            _ws.update { it.copy(subsLoading = true, error = null) }
            // CM 连接时好时坏（掉线常见报 Socket closed / timeout），失败一次自动重连，
            // 别让用户对着「读取订阅失败」自己点第二遍
            val result = runCatching {
                runCatching {
                    WorkshopRepo.mySubscriptionsViaCm(acc.toSession("DD Launcher"), page = 1, pageSize = 200)
                }.recoverCatching { first ->
                    DdLog.e(getApplication(), "subs", first)
                    kotlinx.coroutines.delay(800)
                    WorkshopRepo.mySubscriptionsViaCm(acc.toSession("DD Launcher"), page = 1, pageSize = 200)
                }.getOrThrow()
            }
            result.onSuccess { page ->
                val entries = page.items.map { it.toEntry() }
                _ws.update {
                    it.copy(
                        subsLoading = false,
                        subscriptions = entries,
                        subsTotal = if (page.total > 0) page.total else entries.size,
                        showSubs = true,
                        // 订阅列表当成数据源，不然列表还停在 670 条内置目录上
                        collectionEntries = entries,
                        onlineSource = false, onlineTotal = 0, onlinePage = 0,
                        query = "", queryDraft = "",
                        tag = null,
                        collection = null,
                    )
                }
                recompute()
                if (entries.isEmpty()) _ws.update { it.copy(error = "这个账号在 Darkest Dungeon 工坊没有订阅") }
            }.onFailure { e ->
                DdLog.e(getApplication(), "subs", e)
                _ws.update {
                    it.copy(subsLoading = false, error = "读取订阅失败：${FailText.of(e)}")
                }
            }
        }
    }

    fun wsToggleSubs() {
        val s = _ws.value
        if (!s.loggedIn) {
            steamShowLogin(true)
            return
        }
        if (s.showSubs) {
            _ws.update { it.copy(showSubs = false, collectionEntries = emptyList()) }
            recompute()
        } else if (s.subscriptions.isNotEmpty()) {
            // 已经拉过一次就直接切显示，别每次都重连 CM（很慢，会 timeout）
            _ws.update {
                it.copy(
                    showSubs = true, collectionEntries = s.subscriptions,
                    query = "", queryDraft = "", tag = null, collection = null, error = null,
                )
            }
            recompute()
        } else {
            loadSubscriptions()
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
        val introSkipPath: String = "",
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
            val intro = withContext(Dispatchers.IO) { IntroSkip.status(ctx) }
            val font = withContext(Dispatchers.IO) { GameFont.status(ctx) }
            _opts.update {
                it.copy(
                    loading = false,
                    path = loaded.path,
                    raw = loaded.raw,
                    modifiedAt = loaded.modifiedAt,
                    options = loaded.options,
                    introSkipAvailable = intro.available,
                    introSkipEnabled = intro.enabled,
                    introSkipPath = intro.path,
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
                note(if (enabled) "已设置跳过开屏动画，下次启动游戏生效" else "已恢复开屏动画")
                optsLoad()
                _opts.update {
                    it.copy(message = if (enabled) "开屏动画已跳过，下次启动游戏生效" else "开屏动画已恢复")
                }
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

    fun dismissLaunchError() = _state.update { it.copy(launchError = null) }

    /** 启动入口：文件覆盖只在首页提示，不再先弹确认框。 */
    fun launch() {
        startLaunch()
    }

    private fun startLaunch() {
        val ui = _state.value
        if (launchJob?.isActive == true || ui.busy != null || ui.packProgress != null || ui.syncRunning) return
        val ctx = getApplication<Application>()
        launchJob = viewModelScope.launch {
            _state.update { it.copy(busy = "正在启动游戏…", launchError = null) }
            try {
                launchGame()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                DdLog.e(ctx, "launch", t)
                _state.update { it.copy(launchError = t.message ?: t.javaClass.simpleName) }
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

    /** 目录、顺序、文件统计取自同一轮读取。旧游戏退出和 prepare 都可能改写磁盘，
     * 所以只在这些边界重新读取，不能再拿首页上一次异步统计的结果同步存档。
     */
    private class LaunchMods(
        val ordered: List<ModInfo>,
        val enabled: List<ModInfo>,
        val analysis: ModRepo.Analysis,
    )

    private suspend fun launchGame() {
        val ctx = getApplication<Application>()
        val started = SystemClock.elapsedRealtime()
        var last = started
        val stages = StringBuilder()
        fun stage(label: String) {
            val now = SystemClock.elapsedRealtime()
            stages.append(" $label=${now - last}ms")
            last = now
        }
        // 让待写的开关和顺序先落盘，取消首屏统计以免它回填过期覆盖记录。
        toggleJob?.join()
        flushJob?.join()
        refreshJob?.cancel()
        val prep = withContext(Dispatchers.IO) {
            check(DataPack.isInstalled(ctx)) { "还没有导入数据包，请先导入游戏本体。" }
            repo.ensureDir()
            // 早先禁用只改清单后缀；旧条目在拉起新 :nx 前隐藏。已显示的项目目录名不变。
            val hidden = repo.hideLegacyDisabled()
            if (hidden > 0) DdLog.i(ctx, "mods", "启用过滤：启动前隐藏 $hidden 个旧禁用目录")
            stage("数据包")
            val snap = groupStore.also { it.invalidate() }.snapshot()
            val slot = snap.activeSlot
            // 所有重扫与镜像生成共用本次启动的选择，关闭时不收集额外的文件快照。
            val textureMode = TextureLab.mode(ctx)

            fun readMods(): LaunchMods {
                val mods = scanMods(strict = true)
                val ordered = snap.loadOrderOf(mods)
                val enabled = ordered.filter { it.enabled }
                val analysis = repo.analyze(enabled, forLaunch = true, collectTextures = textureMode != TextureLab.Mode.STOCK)
                val dataOverrides = analysis.dataOverrides
                val current = _state.value.mods.associateBy { it.id }
                val patched = mods.map { mod ->
                    val stats = analysis.stats[mod.id]
                    val old = current[mod.id]
                    mod.copy(
                        fileCount = stats?.files ?: old?.fileCount ?: -1,
                        sizeBytes = stats?.bytes ?: old?.sizeBytes ?: -1L,
                    )
                }
                _state.update { ui ->
                    ui.copy(
                        mods = patched, groups = snap, activeSlot = slot, loading = false,
                        sections = snap.arrangeForSlot(patched), dataOverrides = dataOverrides,
                        overlaps = analysis.overlaps, duplicateTitles = analysis.duplicateTitles,
                    )
                }
                // 盘点写进日志和崩溃诊断，不挡启动：引擎按加载顺序确定生效方，
                // 同名文件的覆盖结果在游戏里是稳定的。
                if (dataOverrides.isNotEmpty() || analysis.duplicateTitles.isNotEmpty()) {
                    val names = dataOverrides.flatMap { it.mods }.distinct().joinToString(" / ")
                    DdLog.i(
                        ctx, "modfiles",
                        "存档 ${slot + 1}，${dataOverrides.size} 个文件被多个 MOD 以不同内容提供（按顺序取前者）" +
                            "，重复 Title ${analysis.duplicateTitles.size} 个，$names",
                    )
                }
                return LaunchMods(ordered, enabled, analysis)
            }

            // 扫描只提供加载顺序信息，不凭文件覆盖推断兼容性或拦截启动。
            var current = readMods() ?: return@withContext null
            crashCheckJob?.cancel()
            stage("目录及文件")
            // :nx 缓存分辨率和存档。保留原有的正常退出宽限，发送 kill 后按实际状态
            // 继续，不再固定睡 300ms，更不能在进程仍存活时覆盖布局或同步存档。
            if (gamePids().isNotEmpty()) {
                withTimeoutOrNull(3000L) {
                    while (gamePids().isNotEmpty()) delay(80L)
                }
                gamePids().forEach { android.os.Process.killProcess(it) }
                withTimeoutOrNull(1000L) {
                    while (gamePids().isNotEmpty()) delay(25L)
                }
                check(gamePids().isEmpty()) { "上一局游戏仍在退出，请稍后重试。" }
                // 旧进程可能在退出时刚写完清单。只在确实等过上一局时重新核对。
                current = readMods()
            }
            stage("旧进程")
            // 必须在旧 :nx 退出后、创建新进程前发布，避免跨进程复用旧的偏好缓存。
            FrameRate.logSelection(ctx)
            runCatching { IntroSkip.applySavedPreference(ctx) }
                .onFailure { DdLog.e(ctx, "introskip", it) }
                .getOrThrow()?.let { error(it) }
            stage("帧率和片头")
            val enabled = current.enabled
            if (enabled.isNotEmpty() && ModPreconvert.available()) {
                val initialStamps = current.analysis.stamps
                val dirs = ModPreconvert.pending(ctx, enabled, initialStamps)
                DdLog.i(ctx, "preconvert", "检查 ${enabled.size}，需转换校验 ${dirs.size}，复用 ${enabled.size - dirs.size}")
                if (dirs.isNotEmpty()) {
                    val result = preconvertBeforeLaunch(ctx, dirs)
                    // 移植层可能重写清单、布局，甚至隔离损坏的 project.xml。
                    // 后续存档顺序和会话记录必须使用转换完成后的实际目录。
                    current = readMods()
                    DdLog.i(ctx, "preconvert", "转换后启用 ${current.enabled.size} 个 MOD")

                    // 未参与本次转换的目录也可能被外部改动。只有前后快照一致的旧结果
                    // 和本轮成功的目录才可复用。失败、缺少清单和标记的目录下次继续校验。
                    val completed = result.results.associate { it.id to it.ok }
                    if (result.okCount > 0) {
                        // 临时恢复原目录转换会留下原目录名的指纹；隐藏目录后续按逻辑名复用。
                        result.results.filter { it.ok }.forEach { r ->
                            current.enabled.filter { it.id == r.id }.forEach { mod ->
                                if (ModRepo.hiddenByLauncher(mod.dir)) {
                                    val mark = File(Game.switchMarks(), mod.dir.name)
                                    val logical = File(Game.switchMarks(), mod.id)
                                    if (mark.isFile && !logical.exists()) runCatching { mark.copyTo(logical) }
                                }
                            }
                        }
                    }
                    ModPreconvert.remember(ctx, current.analysis.stamps.filter { (id, stamp) ->
                        completed[id] ?: (initialStamps[id] == stamp)
                    })
                }
            }
            stage("转换")
            check(gamePids().isEmpty()) { "上一局游戏仍在退出，请稍后重试。" }
            val textures = TextureLab.prepare(ctx, textureMode, current.enabled, current.analysis) { text ->
                _state.update { it.copy(busy = text) }
            }
            stage("贴图")
            // 转换后的 DDS 大小才是实际的读取需求。两项共用 exefs/main，必须一起校验、
            // 还原并写入；失败时不得把镜像或不匹配的布局交给游戏进程。
            WideScreen.prepare(ctx, textures.limit) { gamePids().isEmpty() }
            // 画面切换会临时卸下功能补丁；不需要改动引擎时 prepare 会早返回，所以每次启动都在这里补装。
            if (FeaturePatch.apply(DataPack.dir(ctx))) {
                DdLog.i(ctx, "feature", "已启用小镇角色面板连续切换")
            }
            textures.record(ctx)
            stage("画面")
            val ordered = current.ordered
            val dataOverrides = current.analysis.dataOverrides
            val sync = if (ordered.isEmpty()) null else ModOrderSync.sync(ordered, slot)
            if (sync != null) {
                DdLog.i(ctx, "modorder", sync.summary)
                sync.notes.forEach { DdLog.i(ctx, "modorder", it) }
            }
            stage("顺序")
            crashCheckJob?.join()
            CrashLog.begin(ctx, ordered, dataOverrides)
            stage("会话")
            LaunchPrep(ordered, slot, sync, textures.mirror)
        } ?: return
        if (prep.sync != null) {
            // 没建档就记下这份顺序，等这次进游戏建完档、回到启动器时自动补写
            if (prep.sync.noSaveYet) {
                setPendingOrder(prep.slot, prep.ordered.filter { it.enabled }.map { it.id })
                DdLog.i(ctx, "modorder", "存档 ${prep.slot + 1} 还没建，顺序已暂存（${prep.ordered.count { it.enabled }} 个）")
            } else if (prep.sync.saves > 0 && prep.sync.skipped.isEmpty() &&
                pendingSlotOrder.containsKey(prep.slot)
            ) {
                // 这次真写进去了，之前的暂存可以扔了（结构不认识时保留，别静默丢顺序）
                clearPendingOrder(prep.slot)
                DdLog.i(ctx, "modorder", "存档 ${prep.slot + 1} 已写入，清掉暂存顺序")
            }
        }
        val intent = Intent().apply {
            component = ComponentName(ctx.packageName, Game.LAUNCH_ACTIVITY)
            putExtra("moe.ddlauncher.START_MS", started)
            if (prep.textureMirror) putExtra(TextureLab.EXTRA, true)
            RenderOptions.selected(ctx).publish(this)
            putExtra(BattleSidebar.EXTRA, BattleSidebar.enabled(ctx))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
        stage("拉起")
        DdLog.i(ctx, "launch", "点击至发出启动请求 ${last - started}ms$stages")
        runCatching {
            // 返回键退出确认（装在游戏进程里，不需要悬浮权限）
            ExitOverlay.start(ctx)
            // 顺手在后台留一份存档快照（6 小时内已备份过就跳过），mod 把存档搞坏时能退回去
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    if (!SaveRepo.hasSaves()) return@runCatching
                    val last = SaveRepo.list().firstOrNull()
                    val sixHours = 6 * 60 * 60 * 1000L
                    if (last == null || System.currentTimeMillis() - last.createdAt > sixHours) {
                        SaveRepo.create("before-launch")
                        DdLog.i(getApplication(), "save", "auto snapshot before launch")
                    }
                }.onFailure { DdLog.e(getApplication(), "save", it) }
            }
        }.onFailure { DdLog.e(ctx, "game", it) }
    }

    /** [launchGame] 在 IO 线程算好、带回主线程更新状态的结果 */
    private class LaunchPrep(
        val ordered: List<ModInfo>,
        val slot: Int,
        val sync: ModOrderSync.Result?,
        val textureMirror: Boolean,
    )
}
