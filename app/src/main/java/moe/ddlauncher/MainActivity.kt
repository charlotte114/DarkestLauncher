package moe.ddlauncher

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ddlauncher.ui.DDLTheme
import moe.ddlauncher.ui.FirstRunNoticeDialog
import moe.ddlauncher.ui.GameSettingsScreen
import moe.ddlauncher.ui.ModsApp
import moe.ddlauncher.ui.SettingsScreen
import moe.ddlauncher.ui.SteamLoginDialog
import moe.ddlauncher.ui.UpdatePromptDialog
import moe.ddlauncher.ui.WorkshopScreen

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                var showWorkshop by remember { mutableStateOf(false) }
                var showSettings by remember { mutableStateOf(false) }
                var showGameSettings by remember { mutableStateOf(false) }


                // 启动时静默查一次启动器更新：有新版本才弹窗，忽略过的版本或没网都不打扰
                LaunchedEffect(Unit) { vm.checkLauncherUpdate(prompt = true) }

                // 返回键退出确认：常驻，游戏进程起来后自动把返回键接管掉
                LaunchedEffect(Unit) {
                    ExitOverlay.start(appCtx)
                }

                LaunchedEffect(showWorkshop) {
                    if (showWorkshop) {
                        vm.wsInit()
                        vm.steamInit()
                    }
                }

                LaunchedEffect(showGameSettings) {
                    if (showGameSettings) vm.optsLoad()
                }

                LaunchedEffect(showSettings) {
                    // 设置页只看本地状态，不触发联网搜索
                    if (showSettings) vm.settingsInit()
                }

                val screen = when {
                    showGameSettings -> Screen.GameSettings
                    showSettings -> Screen.Settings
                    showWorkshop -> Screen.Workshop
                    else -> Screen.Home
                }

                AnimatedContent(
                    targetState = screen,
                    transitionSpec = {
                        (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.985f)) togetherWith
                            fadeOut(tween(110))
                    },
                    label = "screen",
                ) { target ->
                    when (target) {
                        Screen.GameSettings -> {
                            BackHandler { showGameSettings = false }
                    GameSettingsScreen(
                        state = opts,
                        onBack = { showGameSettings = false },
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

                    BackHandler { showSettings = false }
                    SettingsScreen(
                        state = state,
                        ws = ws,
                        onBack = { showSettings = false },
                        onRemovePack = { vm.removeDataPack() },
                        onLogin = { vm.steamShowLogin(true) },
                        onLogout = { vm.steamLogout() },
                        onOpenWorkshop = {
                            showSettings = false
                            showWorkshop = true
                        },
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

                    // 系统返回键：详情 -> 列表 -> 主界面，而不是直接退出 App
                    BackHandler {
                        if (ws.item != null) {
                            vm.wsCloseDetail()
                        } else {
                            showWorkshop = false
                            vm.wsLeave()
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
                        // 输入框和这个按钮都走同一条「提交搜索」：先落草稿，再拉第一页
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
                        onBack = {
                            showWorkshop = false
                            vm.wsLeave()
                        },
                        groups = state.groups.groups,
                        downloadGroup = state.groups.downloadTarget,
                        onSetDownloadGroup = { vm.setDownloadGroup(it) },
                        onCreateGroup = { name ->
                            val ok = vm.createGroup(name)
                            // 在工坊里新建的组，直接设成这次的下载目标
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
                        onDismissLaunchError = vm::dismissLaunchError,
                        onRepair = vm::repairAndLaunch,
                        onToggle = { mod, on -> vm.toggle(mod, on) },
                        onRenameMod = { id, name -> vm.renameMod(id, name) },
                        onDelete = { vm.delete(it) },
                        onDeleteMany = { vm.deleteMany(it) },
                        onImport = { vm.importZips(it) },
                        onImportPack = { uri -> vm.importDataPack(uri) },
                        onCheckPack = { vm.checkAndImportDataPack() },
                        onOpenWorkshop = { showWorkshop = true },
                        onOpenSettings = { showSettings = true },
                        onUpdateMod = { vm.updateMod(it) },
                        onToggleAllMods = { vm.setAllMods(it) },
                        onToggleGroupMods = { name, ids -> vm.setGroupMods(name, ids) },
                        onLoadSnapshots = { vm.loadSnapshots() },
                        onBackupSaves = { vm.backupSaves() },
                        onImportSave = { vm.importSave(it) },
                        onRestoreSave = { vm.restoreSave(it) },
                        onDeleteSave = { vm.deleteSave(it) },
                        onWipeSnapshots = { vm.wipeSnapshots() },
                        onExportSave = { id, uri -> vm.exportSave(id, uri) },
                        exportNote = state.saveNote,
                        onLoadModsSnapshots = { vm.loadModsSnapshots() },
                        onBackupMods = { vm.backupMods() },
                        onRestoreModsBackup = { vm.restoreModsBackup(it) },
                        onDeleteModsBackup = { vm.deleteModsBackup(it) },
                        onOpenGameSettings = { showGameSettings = true },
                        onCreateGroup = { vm.createGroup(it) },
                        onRenameGroup = { id, name -> vm.renameGroup(id, name) },
                        onDeleteGroup = { vm.deleteGroup(it) },
                        onMoveGroup = { from, to -> vm.moveGroup(from, to) },
                        onMoveModsToGroup = { ids, gid -> vm.moveModsToGroup(ids, gid) },
                        onReorderGroup = { gid, ids -> vm.reorderGroup(gid, ids) },
                        onForceSync = { vm.forceSyncMods() },
                        onSelectSlot = { vm.setActiveSlot(it) },
                        onDismissSyncReport = { vm.dismissSyncReport() },
                    )
                        }
                    }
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
                    // 首次安装提醒优先于更新弹窗；确认后再显示可能存在的更新提示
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
        // 有人先在启动器排好顺序再进游戏建存档：回到启动器时存档已存在，把顺序补进去
        vm.flushPendingSlotOrder()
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
        // -e devfile /sdcard/xxx ：把外部文件塞进数据包（调试引擎用）
        val devFile = intent?.getStringExtra("devfile")?.trim()?.takeIf { it.isNotEmpty() }
        val launchGame = intent?.getStringExtra("launchgame") != null
        val dumpSave = intent?.getStringExtra("dumpsave") != null
        // -e optset music_volume=35 ：改一个游戏设置键（值按原类型回转）
        val optSet = intent?.getStringExtra("optset")?.trim()?.takeIf { it.contains('=') }
        if (dl == null && !check && !backup && restore == null && selftest == null && !selfcheck &&
            wsq == null && !dumpOpts && optSet == null && skipIntro == null && !launchGame &&
            !dumpSave && fontPct == null && !launcherCheck && devFile == null
        ) return
        DdLog.i(this, "adb", "intent dl=$dl checkupdates=$check backup=$backup restore=$restore selftest=$selftest")
        // 等 ViewModel 起来再动手，不然沙盒还没准备好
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
                dumpSave -> vm.dumpGameSave()
                optSet != null -> vm.optsSave(
                    mapOf(optSet.substringBefore('=') to optSet.substringAfter('='))
                )
                backup -> vm.backupSaves()
                check -> vm.checkModUpdates()
            }
        }, 1200)
    }

    /** 工坊缩略图也走加速通道（图片 CDN 在 Watt 的名单里），加载不出来的就还是直连 */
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

private enum class Screen { Home, Workshop, Settings, GameSettings }
