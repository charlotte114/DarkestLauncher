package moe.ddlauncher

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ddlauncher.ui.BusyDialog
import moe.ddlauncher.ui.DDLTheme
import moe.ddlauncher.ui.DdBottomNavigationBar
import moe.ddlauncher.ui.DdDestination
import moe.ddlauncher.ui.FirstRunNoticeDialog
import moe.ddlauncher.ui.GameSettingsScreen
import moe.ddlauncher.ui.LogDialog
import moe.ddlauncher.ui.ModsApp
import moe.ddlauncher.ui.SettingsScreen
import moe.ddlauncher.ui.ModManagementScreen
import moe.ddlauncher.ui.rememberSlotActions
import moe.ddlauncher.ui.SteamLoginDialog
import moe.ddlauncher.ui.UpdatePromptDialog
import moe.ddlauncher.ui.WorkshopScreen

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WeekAutoBackup.init(applicationContext)
        DdLog.i(applicationContext, "app", "启动器 ${AppViewModel.LAUNCHER_VERSION} 创建")
        enableEdgeToEdge()
        configureImageLoader()
        handleDebugIntent(intent)
        setContent {
            DDLTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                val ws by vm.ws.collectAsStateWithLifecycle()
                val login by vm.login.collectAsStateWithLifecycle()
                val opts by vm.opts.collectAsStateWithLifecycle()
                val appCtx = LocalContext.current
                // 首次安装（或卸载重装）后提醒一次：本软件免费，花钱买到的请退款
                var showFirstRunNotice by remember {
                    mutableStateOf(FirstRunNotice.shouldShow(appCtx))
                }
                var showWeekBackupLogs by remember { mutableStateOf(false) }

                var currentScreen by rememberSaveable { mutableStateOf(Screen.Home) }
                var openSlot by rememberSaveable { mutableStateOf(0) }
                var slotOrigin by rememberSaveable { mutableStateOf(Screen.Home) }
                var workshopOrigin by rememberSaveable { mutableStateOf<Screen?>(null) }
                var settingsOrigin by rememberSaveable { mutableStateOf(Screen.Home) }
                // 底部导航切换页面时保留各自的列表滚动位置
                val homeListState = rememberLazyListState()
                val libraryListState = rememberLazyListState()
                val slotActions = rememberSlotActions(state, vm)
                // 从设置或单档详情点进工坊时保留返回目标；底部导航切换工坊时走平级 Tab。
                val openWorkshop = {
                    workshopOrigin = currentScreen
                    currentScreen = Screen.Workshop
                }
                val closeWorkshop = {
                    val target = workshopOrigin ?: Screen.Home
                    workshopOrigin = null
                    currentScreen = target
                    vm.wsLeave()
                    vm.refresh(reuseStats = true)
                }
                val selectTab: (DdDestination) -> Unit = { dest ->
                    val next = when (dest) {
                        DdDestination.Saves -> Screen.Home
                        DdDestination.Library -> Screen.Library
                        DdDestination.Workshop -> Screen.Workshop
                    }
                    if (currentScreen == Screen.Workshop && next != Screen.Workshop) {
                        vm.wsLeave()
                        vm.refresh(reuseStats = true)
                    }
                    workshopOrigin = null
                    currentScreen = next
                }
                val openSettings = {
                    settingsOrigin = currentScreen
                    currentScreen = Screen.Settings
                }
                val showSlot: (Int) -> Unit = {
                    slotOrigin = currentScreen
                    openSlot = it
                    currentScreen = Screen.SlotMods
                }

                // 启动时静默查一次启动器更新：有新版本才弹窗，忽略过的版本或没网都不打扰
                LaunchedEffect(Unit) { vm.checkLauncherUpdate(prompt = true) }

                // 返回键退出确认：常驻，游戏进程起来后自动把返回键接管掉
                LaunchedEffect(Unit) {
                    ExitOverlay.start(appCtx)
                }

                LaunchedEffect(currentScreen) {
                    when (currentScreen) {
                        Screen.Workshop -> {
                            vm.wsInit()
                            vm.steamInit()
                        }
                        Screen.GameSettings -> vm.optsLoad()
                        Screen.Settings -> vm.settingsInit()
                        else -> Unit
                    }
                }

                AnimatedContent(
                    targetState = currentScreen,
                    transitionSpec = {
                        (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.985f)) togetherWith
                            fadeOut(tween(110))
                    },
                    label = "screen",
                ) { target ->
                    when (target) {
                        Screen.GameSettings -> {
                            BackHandler { currentScreen = Screen.Home }
                            GameSettingsScreen(
                                state = opts,
                                onBack = { currentScreen = Screen.Home },
                                onReload = { vm.optsLoad() },
                                onSave = { vm.optsSave(it) },
                                onSaveRaw = { vm.optsSaveRaw(it) },
                                onRestoreLatest = { vm.optsRestoreLatest() },
                                onDump = { vm.optsDump() },
                                onSetIntroSkip = { vm.optsSetIntroSkip(it) },
                                onSetFont = { vm.optsSetFont(it) },
                            )
                        }
                        Screen.Settings -> {
                            BackHandler { currentScreen = settingsOrigin }
                            SettingsScreen(
                                state = state,
                                ws = ws,
                                onBack = { currentScreen = settingsOrigin },
                                onRemovePack = { vm.removeDataPack() },
                                onLogin = { vm.steamShowLogin(true) },
                                onLogout = { vm.steamLogout() },
                                onOpenWorkshop = openWorkshop,
                                onSetChunks = { vm.wsSetChunkConcurrency(it) },
                                onClearCache = { vm.clearWorkshopCache() },
                                onDisableSuspectMods = { vm.disableSuspectMods() },
                                onRestoreSuspectMods = { vm.restoreSuspectMods() },
                                onCheckLauncherUpdate = { vm.checkLauncherUpdate() },
                                onDownloadLauncherUpdate = { vm.downloadLauncherUpdate() },
                                onClearSkippedUpdate = { vm.clearSkippedUpdateVersion() },
                            )
                        }
                        Screen.Workshop -> {
                            // 从某个存档进入工坊后，返回时仍在同一个存档；作为底部一级 Tab 时返回存档首页。
                            BackHandler {
                                when {
                                    ws.item != null -> vm.wsCloseDetail()
                                    workshopOrigin != null -> closeWorkshop()
                                    else -> selectTab(DdDestination.Saves)
                                }
                            }
                            WorkshopScreen(
                                state = ws,
                                onQueryChange = vm::wsSetQuery,
                                onOpen = { vm.wsOpen(it) },
                                onLookup = { vm.wsLookup() },
                                onSetSort = { vm.wsSetSort(it) },
                                onSetTimeWindow = { vm.wsSetTimeWindow(it) },
                                onSetTag = { vm.wsSetTag(it) },
                                onSetCollection = { vm.wsSetCollection(it) },
                                onLoadMore = { vm.wsLoadMore() },
                                onOnlineSearch = { vm.wsSubmitQuery() },
                                onSubmitQuery = { vm.wsSubmitQuery() },
                                onClearQuery = { vm.wsClearQuery() },
                                onResetSource = { vm.wsResetSource() },
                                onDownload = { vm.wsDownload() },
                                onCloseDetail = { vm.wsCloseDetail() },
                                onShowSettings = { vm.wsShowSettings(it) },
                                onSaveKey = { vm.wsSaveKey(it) },
                                onShowLogin = { vm.steamShowLogin(true) },
                                onMySubs = { vm.wsToggleSubs() },
                                onToggleSubscribe = { id, title, on -> vm.toggleSubscribed(id, title, on) },
                                onLogout = { vm.steamLogout() },
                                onSetChunks = { vm.wsSetChunkConcurrency(it) },
                                onSelfCheck = { vm.runWorkshopSelfCheck() },
                                onCloseSelfCheck = { vm.closeSelfCheck() },
                                onCancelDownload = { vm.wsCancelDownload() },
                                updates = state.updates,
                                updateBusy = state.updateBusy,
                                updateStatus = state.updateStatus,
                                onCheckUpdates = { vm.checkModUpdates() },
                                onUpdateAll = { vm.updateAllMods() },
                                onBack = if (workshopOrigin != null) ({ closeWorkshop() }) else null,
                                bottomBar = {
                                    DdBottomNavigationBar(
                                        current = DdDestination.Workshop,
                                        workshopDownloading = ws.downloading,
                                        onSelect = selectTab,
                                    )
                                },
                                groups = state.groups.groups,
                                downloadGroup = state.groups.downloadTarget,
                                onSetDownloadGroup = { vm.setDownloadGroup(it) },
                                onCreateGroup = { name ->
                                    val ok = vm.createGroup(name)
                                    if (ok) vm.setDownloadGroup(vm.state.value.groups.groups.lastOrNull()?.id)
                                    ok
                                },
                                initialScrollIndex = vm.wsListIndex,
                                initialScrollOffset = vm.wsListOffset,
                                onSaveScroll = { index, offset ->
                                    vm.wsListIndex = index
                                    vm.wsListOffset = offset
                                },
                            )
                        }
                        Screen.Home -> {
                            ModsApp(
                                state = state,
                                onGrant = { askForAccess() },
                                onRefresh = { vm.refresh() },
                                onLaunch = { vm.launch() },
                                onOpenSettings = openSettings,
                                slotActions = slotActions,
                                listState = homeListState,
                                bottomBar = {
                                    DdBottomNavigationBar(
                                        current = DdDestination.Saves,
                                        workshopDownloading = ws.downloading,
                                        onSelect = selectTab,
                                    )
                                },
                                onImportPack = { uri -> vm.importDataPack(uri) },
                                onCheckPack = { vm.checkAndImportDataPack() },
                                onDismissWeekBackupFailure = vm::dismissWeekBackupFailure,
                                onOpenWeekBackupLogs = { showWeekBackupLogs = true },
                                onOpenGameSettings = { currentScreen = Screen.GameSettings },
                                onOpenSlotMods = showSlot,
                                onLaunchSlot = vm::launchSlot,
                            )
                        }
                        Screen.Library -> {
                            ModManagementScreen(
                                slotIndex = null,
                                state = state,
                                slotActions = slotActions,
                                listState = libraryListState,
                                onBack = { selectTab(DdDestination.Saves) },
                                onRefresh = { vm.refresh() },
                                onLaunchSlot = vm::launchSlot,
                                onOpenSlot = showSlot,
                                onOpenWorkshop = { selectTab(DdDestination.Workshop) },
                                onOpenSettings = openSettings,
                                onGrant = { askForAccess() },
                                onImportMods = { vm.importZips(it) },
                                onSetModsEnabled = { slot, ids, enable -> vm.setModsEnabledForSlot(slot, ids, enable) },
                                onReorderMods = { slot, before, after -> vm.reorderModsForSlot(slot, before, after) },
                                onToggleDlc = { slot, id, on -> vm.setDlcEnabledForSlot(slot, id, on) },
                                onSetDlc = { slot, ids -> vm.setDlcForSlot(slot, ids) },
                                onNewSaveNameChange = { slot, v -> vm.setNewSaveName(slot, v) },
                                onNewSaveModeChange = { slot, v -> vm.setNewSaveMode(slot, v) },
                                onUpdateMod = { vm.updateMod(it) },
                                onRenameMod = { id, name -> vm.renameMod(id, name) },
                                onDeleteMod = { vm.delete(it) },
                                onDeleteManyMods = { vm.deleteMany(it) },
                                onMoveModsToGroup = { ids, gid -> vm.moveModsToGroup(ids, gid) },
                                onCreateGroup = { vm.createGroup(it) },
                                onRenameGroup = { id, name -> vm.renameGroup(id, name) },
                                onDeleteGroup = { vm.deleteGroup(it) },
                                onMoveGroup = { from, to -> vm.moveGroup(from, to) },
                                onReorderGroupMods = { gid, ids -> vm.reorderGroupMods(gid, ids) },
                                onLoadModsSnapshots = vm::loadModsSnapshots,
                                onBackupMods = vm::backupMods,
                                onRestoreModsBackup = vm::restoreModsBackup,
                                onDeleteModsBackup = vm::deleteModsBackup,
                                navigationBar = {
                                    DdBottomNavigationBar(
                                        current = DdDestination.Library,
                                        workshopDownloading = ws.downloading,
                                        onSelect = selectTab,
                                    )
                                },
                            )
                        }
                        Screen.SlotMods -> {
                            ModManagementScreen(
                                slotIndex = openSlot,
                                state = state,
                                slotActions = slotActions,
                                onBack = { currentScreen = slotOrigin },
                                onRefresh = { vm.refresh() },
                                onLaunchSlot = vm::launchSlot,
                                onOpenSlot = showSlot,
                                onOpenWorkshop = openWorkshop,
                                onOpenSettings = openSettings,
                                onGrant = { askForAccess() },
                                onImportMods = { vm.importZips(it) },
                                onSetModsEnabled = { slot, ids, enable -> vm.setModsEnabledForSlot(slot, ids, enable) },
                                onReorderMods = { slot, before, after -> vm.reorderModsForSlot(slot, before, after) },
                                onToggleDlc = { slot, id, on -> vm.setDlcEnabledForSlot(slot, id, on) },
                                onSetDlc = { slot, ids -> vm.setDlcForSlot(slot, ids) },
                                onNewSaveNameChange = { slot, v -> vm.setNewSaveName(slot, v) },
                                onNewSaveModeChange = { slot, v -> vm.setNewSaveMode(slot, v) },
                                onUpdateMod = { vm.updateMod(it) },
                                onRenameMod = { id, name -> vm.renameMod(id, name) },
                                onDeleteMod = { vm.delete(it) },
                                onDeleteManyMods = { vm.deleteMany(it) },
                                onMoveModsToGroup = { ids, gid -> vm.moveModsToGroup(ids, gid) },
                                onCreateGroup = { vm.createGroup(it) },
                                onRenameGroup = { id, name -> vm.renameGroup(id, name) },
                                onDeleteGroup = { vm.deleteGroup(it) },
                                onMoveGroup = { from, to -> vm.moveGroup(from, to) },
                                onReorderGroupMods = { gid, ids -> vm.reorderGroupMods(gid, ids) },
                                onLoadModsSnapshots = vm::loadModsSnapshots,
                                onBackupMods = vm::backupMods,
                                onRestoreModsBackup = vm::restoreModsBackup,
                                onDeleteModsBackup = vm::deleteModsBackup,
                            )
                        }
                    }
                }

                // 全局弹层：放在 AnimatedContent 外面，保证在任意页面（含直达准备中、单存档 MOD 页）都能看到反馈
                val repairPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri -> if (uri != null) vm.repairAndLaunch(uri) }

                if (showWeekBackupLogs) {
                    LogDialog(
                        state = state,
                        initialTab = LogSource.Launcher,
                        onDisableSuspects = { vm.disableSuspectMods() },
                        onRestoreSuspects = { vm.restoreSuspectMods() },
                        onDismiss = { showWeekBackupLogs = false },
                    )
                }

                state.busy?.let { message -> BusyDialog(message) }

                state.packProgress?.let { progress ->
                    AlertDialog(
                        onDismissRequest = {},
                        confirmButton = {},
                        icon = { CircularProgressIndicator(Modifier.size(22.dp)) },
                        title = { Text("正在导入数据包") },
                        text = {
                            Column {
                                Text(progress)
                                Spacer(Modifier.height(12.dp))
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        },
                    )
                }

                state.launchError?.let { message ->
                    val files = state.repairTargets
                    val canRepair = files.isNotEmpty()
                    AlertDialog(
                        onDismissRequest = vm::dismissLaunchError,
                        title = { Text("无法启动游戏") },
                        text = {
                            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                                Text(message)
                                if (canRepair) {
                                    Text("\n请选择原版 2.2.1 游戏 APK 或 ZIP。启动器会先备份已有文件，仅恢复下列文件，保留存档和 MOD。")
                                    if (files.any { !it.isEngine }) Text("如果你修改过这些布局，修复会替换你的改动。")
                                    files.forEach { Text("• ${it.path}", style = androidx.compose.material3.MaterialTheme.typography.bodySmall) }
                                }
                            }
                        },
                        confirmButton = {
                            if (canRepair) {
                                TextButton(onClick = { repairPicker.launch(arrayOf("*/*")) }) { Text("选择原包修复并启动") }
                            } else {
                                TextButton(onClick = vm::dismissLaunchError) { Text("知道了") }
                            }
                        },
                        dismissButton = {
                            if (canRepair) TextButton(onClick = vm::dismissLaunchError) { Text("取消") }
                        },
                    )
                }

                state.operationError?.let { message ->
                    AlertDialog(
                        onDismissRequest = vm::dismissOperationError,
                        title = { Text("操作未完成") },
                        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
                        confirmButton = {
                            TextButton(onClick = vm::dismissOperationError) { Text("知道了") }
                        },
                    )
                }
                if (login.open) {
                    SteamLoginDialog(
                        state = login,
                        onDismiss = { vm.steamShowLogin(false) },
                        onLogin = { u, p -> vm.steamLoginStart(u, p) },
                        onGuard = { vm.steamLoginGuard(it) },
                    )
                }

                if (showFirstRunNotice) {
                    FirstRunNoticeDialog(
                        onConfirm = {
                            FirstRunNotice.markShown(appCtx)
                            showFirstRunNotice = false
                        },
                    )
                } else {
                    state.updatePrompt?.let { prompt ->
                        UpdatePromptDialog(
                            release = prompt,
                            currentVersion = "启动器 ${AppViewModel.LAUNCHER_VERSION}",
                            downloading = state.launcherUpdate.downloading,
                            progress = state.launcherUpdate.progress,
                            onUpdate = { vm.installUpdateFromPrompt() },
                            onLater = { vm.dismissUpdatePrompt() },
                            onSkipVersion = { vm.dismissUpdatePromptForever() },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        DdLog.i(applicationContext, "app", "回到前台")
        vm.refresh(reuseStats = true)
        vm.checkGameCrash()
        vm.onLauncherForeground()
    }

    /** 已经在运行时再 `am start ... -e dl` 也要认，否则只能杀进程重开 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDebugIntent(intent)
    }

    /**
     * adb 调试入口，省得靠点屏幕测下载：
     *
     * ```bash
     * adb shell am start -n com.darkestdungeon.launcher/moe.ddlauncher.MainActivity -e dl 840391233
     * adb shell am start -n com.darkestdungeon.launcher/moe.ddlauncher.MainActivity -e checkupdates 1
     * adb shell am start -n com.darkestdungeon.launcher/moe.ddlauncher.MainActivity -e dumpopts 1
     * adb shell am start -n com.darkestdungeon.launcher/moe.ddlauncher.MainActivity -e optset music_volume=35
     * adb shell am start -n com.darkestdungeon.launcher/moe.ddlauncher.MainActivity -e fontpct 110
     * adb shell am start -n com.darkestdungeon.launcher/moe.ddlauncher.MainActivity -e launchercheck 1
     * ```
     *
     * 日志都落在 /sdcard/Android/data/com.darkestdungeon.launcher/files/ddlauncher.log。
     */
    private fun devCopy(src: String) {
        Thread {
            runCatching {
                val s = java.io.File(src)
                val dst = java.io.File(DataPack.dir(this), "exefs/main")
                dst.parentFile?.mkdirs()
                s.inputStream().use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
                DdLog.i(this, "dev", "copied ${s.length()} bytes -> ${dst.absolutePath}")
            }.onFailure { DdLog.i(this, "dev", "copy failed: $it") }
        }.start()
    }

    private fun handleDebugIntent(intent: Intent?) {
        val dl = intent?.getStringExtra("dl")?.trim()?.toLongOrNull()
        val check = intent?.getStringExtra("checkupdates") != null
        val backup = intent?.getStringExtra("backup") != null
        val restore = intent?.getStringExtra("restore")?.trim()?.takeIf { it.isNotEmpty() }
        val selftest = intent?.getStringExtra("selftest")
        val selfcheck = intent?.getStringExtra("selfcheck") != null
        val wsq = intent?.getStringExtra("wsq")
        val wsqt = intent?.getStringExtra("wsqt")?.trim()?.toIntOrNull()
        val dumpOpts = intent?.getStringExtra("dumpopts") != null
        val skipIntro = intent?.getStringExtra("skipintro")?.trim()?.toBooleanStrictOrNull()
        val fontPct = intent?.getStringExtra("fontpct")?.trim()?.toIntOrNull()
        val launcherCheck = intent?.getStringExtra("launchercheck") != null
        val devFile = intent?.getStringExtra("devfile")?.trim()?.takeIf { it.isNotEmpty() }
        val launchGame = intent?.getStringExtra("launchgame") != null
        val directSlot = intent?.getIntExtra("directslot", -1)?.takeIf { it >= 0 }
        val dumpSave = intent?.getStringExtra("dumpsave") != null
        val optSet = intent?.getStringExtra("optset")?.trim()?.takeIf { it.contains('=') }
        if (dl == null && !check && !backup && restore == null && selftest == null && !selfcheck &&
            wsq == null && !dumpOpts && optSet == null && skipIntro == null && !launchGame &&
            !dumpSave && fontPct == null && !launcherCheck && devFile == null && directSlot == null
        ) return
        DdLog.i(this, "adb", "intent dl=$dl checkupdates=$check backup=$backup restore=$restore selftest=$selftest")
        window.decorView.postDelayed({
            when {
                devFile != null -> devCopy(devFile)
                dl != null -> vm.installFromWorkshop(dl)
                selfcheck -> vm.runWorkshopSelfCheck()
                wsq != null -> vm.debugSearch(wsq, wsqt)
                restore != null -> vm.restoreSave(restore)
                selftest != null -> vm.saveSelfTest()
                dumpOpts -> vm.optsDump()
                skipIntro != null -> vm.optsSetIntroSkip(skipIntro)
                fontPct != null -> vm.optsSetFont(fontPct)
                launcherCheck -> vm.checkLauncherUpdate()
                launchGame -> vm.launch()
                directSlot != null -> vm.launchSlot(directSlot)
                dumpSave -> vm.dumpGameSave()
                optSet != null -> vm.optsSave(
                    mapOf(optSet.substringBefore('=') to optSet.substringAfter('='))
                )
                backup -> vm.backupSaves()
                check -> vm.checkModUpdates()
            }
        }, 1200)
    }

    private fun configureImageLoader() {
        runCatching {
            WattAccelerator.init(this)
            val client = WattAccelerator.decorate(
                okhttp3.OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            ).build()
            coil.Coil.setImageLoader(
                coil.ImageLoader.Builder(this)
                    .okHttpClient(client)
                    .build()
            )
        }
    }

    private fun askForAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val specific = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            val ok = runCatching {
                startActivity(specific)
                true
            }.getOrDefault(false)
            if (!ok) {
                runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }
        } else {
            requestPermissions(
                arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQ_STORAGE,
            )
        }
    }

    companion object {
        private const val REQ_STORAGE = 1001
    }
}

private enum class Screen { Home, Library, SlotMods, Workshop, Settings, GameSettings }
