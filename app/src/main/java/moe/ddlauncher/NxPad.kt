package moe.ddlauncher

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import java.lang.reflect.Method
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 在游戏进程（`:nx`）里给引擎喂手柄按键。
 *
 * `ru.darkest.port.NxActivity.nxPad(boolean on, long buttons, int lx,int ly,int rx,int ry,int vendor)`
 * 是 `private static native`，`[NxPadProvider]` 声明在 `android:process=":nx"`，
 * 代码跑在游戏进程内，反射调用即可。主进程通过 [NxPad] 走 `ContentResolver.call` 触发。
 *
 * 按钮位掩码来自 `NxActivity.button()`：A=1、B=2、X=4、Y=8、L=64、R=128、ZL=256、ZR=512。
 */
object NxPad {

    const val AUTHORITY = "${Game.PKG}.nxpad"
    private val URI = Uri.parse("content://$AUTHORITY/entry")

    /** 游戏进程（:nx）是否活着。没活着时调 provider 会空起一个没加载 libddnx 的 :nx，必须拦掉。 */
    fun gamePids(ctx: Context): List<Int> {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            ?: return emptyList()
        val name = "${ctx.packageName}:nx"
        return am.runningAppProcesses.orEmpty()
            .filter { it.processName == name && it.pid > 0 && it.pid != android.os.Process.myPid() }
            .map { it.pid }
    }

    /** 手柄按键按下（buttons 位掩码）。 */
    fun down(ctx: Context, buttons: Long): Boolean = call(ctx, "down", buttons)

    /** 手柄按键抬起。 */
    fun up(ctx: Context, buttons: Long): Boolean = call(ctx, "up", buttons)

    /**
     * 直接设置当前按住的按钮集合（位掩码，按住=1）。
     * 虚拟手柄要支持多键同时按（比如 ↑ 和 → 一起），所以给引擎的是**整个集合**，
     * 不是单个键的按下/抬起事件。
     */
    fun setButtons(ctx: Context, mask: Long): Boolean = call(ctx, "set", mask)

    /**
     * 设置左右摇杆轴值（lx, ly, rx, ry ∈ [-1,1]）。
     * 虚拟方向键也会输出左摇杆轴值，兼容只读摇杆、不读 D-pad 位的情形。
     */
    fun setAxes(ctx: Context, lx: Float, ly: Float, rx: Float, ry: Float): Boolean {
        if (gamePids(ctx).isEmpty()) return false
        return runCatching {
            ctx.contentResolver.call(
                URI, "axes", null,
                Bundle().apply {
                    putFloat("lx", lx); putFloat("ly", ly)
                    putFloat("rx", rx); putFloat("ry", ry)
                },
            ) != null
        }.onFailure { DdLog.e(ctx, "nxpad", it) }.getOrDefault(false)
    }

    /**
     * 让游戏进程把手柄直接画进自己的窗口。
     *
     * 手柄不再是一个全屏悬浮窗：`NxPadProvider` 跑在 :nx 进程里，
     * 可以直接把 GamePadView 加进 NxActivity 的视图树。这样：
     *  - 非按键区域不消费触摸，自然落到下面的游戏画面；
     *  - 方向键和 ABXY 在同一个窗口里，多指同时按不会跨窗口丢事件；
     *  - 触摸在同进程直接调 nxPad，不用每条事件走一次 ContentResolver。
     */
    fun showPad(ctx: Context, cfg: PadConfig): Boolean {
        if (gamePids(ctx).isEmpty()) return false
        return runCatching {
            ctx.contentResolver.call(
                URI, "padShow", null,
                Bundle().apply {
                    putBoolean("stick", cfg.stick)
                    putBoolean("face", cfg.face)
                    putBoolean("shoulder", cfg.shoulder)
                    putBoolean("haptics", cfg.haptics)
                    putFloat("sx", cfg.stickX)
                    putFloat("sy", cfg.stickY)
                    putFloat("fx", cfg.faceX)
                    putFloat("fy", cfg.faceY)
                    putFloat("shy", cfg.shoulderY)
                    putFloat("scale", cfg.scale)
                    putFloat("alpha", cfg.alpha)
                },
            ) != null
        }.onFailure { DdLog.e(ctx, "nxpad", it) }.getOrDefault(false)
    }

    /** 从游戏窗口里摘掉手柄。游戏进程已经没了就不用调，避免空起 :nx。 */
    fun hidePad(ctx: Context): Boolean {
        if (gamePids(ctx).isEmpty()) return false
        return runCatching {
            ctx.contentResolver.call(URI, "padHide", null, null) != null
        }.onFailure { DdLog.e(ctx, "nxpad", it) }.getOrDefault(false)
    }

    /**
     * 游戏画面在屏幕上的真实矩形（左、上、宽、高）。
     * 拿不到（游戏还没初始化完）时返回 null，主进程下一轮再试。
     */
    fun gameRect(ctx: Context): IntArray? {
        val r = runCatching {
            ctx.contentResolver.call(URI, "rect", null, null)
        }.onFailure { DdLog.e(ctx, "nxpad", it) }.getOrNull() ?: return null
        val v = r.getIntArray("r") ?: return null
        return if (v.size >= 4 && v[2] > 0 && v[3] > 0) v else null
    }

    /**
     * 让手机返回键改成「弹窗问要不要退出游戏」。
     * 必须在游戏进程里做（游戏是独立进程），这里只是把请求送过去。
     */
    fun installBackDialog(ctx: Context): Boolean {
        if (gamePids(ctx).isEmpty()) return false
        val result = runCatching {
            ctx.contentResolver.call(URI, "backDialog", null, null)
        }.onFailure { DdLog.e(ctx, "nxpad", it) }.getOrNull() ?: return false
        return result.getBoolean("installed", false)
    }

    private fun call(ctx: Context, method: String, buttons: Long): Boolean {
        if (gamePids(ctx).isEmpty()) {
            DdLog.i(ctx, "nxpad", "$method($buttons) skipped: no :nx process")
            return false
        }
        return runCatching {
            ctx.contentResolver.call(
                URI, method, null,
                Bundle().apply { putLong("b", buttons) },
            ) != null
        }.onFailure { DdLog.e(ctx, "nxpad", it) }.getOrDefault(false)
    }
}

/** 跑在 `:nx` 进程的注入入口（见 [NxPad]）。 */
class NxPadProvider : ContentProvider() {

    /**
     * 这个 provider 声明在 `:nx` 进程里，系统启动游戏进程时会自动创建它。
     * 因此手柄不需要主进程的前台服务盯着：进程一起来就按偏好把手柄挂进游戏窗口，
     * 游戏退出进程消失，手柄和通知都不会残留。
     */
    override fun onCreate(): Boolean {
        val ctx = context ?: return true
        runCatching { WeekAutoBackup.init(ctx) }.onFailure { DdLog.e(ctx, "save", it) }
        // startActivity 返回只表示系统接收了请求。进程创建、加载运行库也会花时间，
        // 在游戏 Activity 进入 onStart 时再记一次，同一开机周期的单调时钟可跨进程比较。
        //
        // 同时持续监听 Activity 生命周期：NxActivity.onCreate 里游戏会先注册一个
        // PRIORITY_DEFAULT 的返回键回调，我们必须在它之后用 PRIORITY_OVERLAY 注册，
        // 才能保证按返回键先弹「退出游戏？」。Activity 重建时也要重装，所以不能
        // 像以前那样在第一次 onStart 后就把生命周期回调注销掉。
        val app = ctx.applicationContext as? android.app.Application
        app?.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) {
                if (a.javaClass.name != Game.LAUNCH_ACTIVITY) return
                ExitToLauncher.start(ctx)
                // 游戏内周自动备份：FileObserver 内核文件事件驱动（不轮询周数），跑在 :nx 内不怕主进程被杀。
                runCatching { GameWeekWatcher.start(ctx) }.onFailure { DdLog.e(ctx, "save", it) }
                DirectSave.maybeStartForActivity(a)
                if (!launchStartLogged) {
                    launchStartLogged = true
                    TextureLab.attach(a)
                    val start = a.intent.getLongExtra("moe.ddlauncher.START_MS", -1L)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (start in 1..now) DdLog.i(ctx, "launch", "点击至 NxActivity.onStart ${now - start}ms")
                }
                val effects = RenderOptions.from(a.intent)
                if (effects.enabled && a is android.view.SurfaceHolder.Callback) {
                    runCatching {
                        val layer = findLayerView(a.window.decorView) as? android.view.SurfaceView
                            ?: error("未找到游戏 SurfaceView，保留原版输出")
                        GameSurface(layer, a, effects, staticInt("LAYER_W"), staticInt("LAYER_H")).install()
                    }.onFailure { DdLog.e(ctx, "render", it) }
                }
                gameActivity = a
                updateSidebar()
                // onCreate 已经执行完，此时注册能稳定盖住游戏自己的返回键回调。
                ensureBackDialog(a)
            }
            override fun onActivityResumed(a: android.app.Activity) {
                if (a.javaClass.name == Game.LAUNCH_ACTIVITY) {
                    if (gameActivity !== a) gameActivity = a
                    updateSidebar()
                    ensureBackDialog(a)
                }
            }
            override fun onActivityDestroyed(a: android.app.Activity) {
                if (backActivity === a) {
                    clearBackDialog(a)
                    exitDialogShowing = false
                }
                if (gameActivity === a) {
                    gameActivity = null
                    updateSidebar()
                } else if (sidebar?.activity === a) {
                    sidebar?.close()
                    sidebar = null
                }
            }
            override fun onActivityCreated(a: android.app.Activity, state: android.os.Bundle?) = Unit
            override fun onActivityPaused(a: android.app.Activity) = Unit
            override fun onActivityStopped(a: android.app.Activity) {
                if (a === gameActivity) {
                    gameActivity = null
                    updateSidebar()
                }
            }
            override fun onActivitySaveInstanceState(a: android.app.Activity, state: android.os.Bundle) = Unit
        })
        lastCfg = GamePadOverlay.config(ctx)
        attachRequested = GamePadOverlay.isEnabled(ctx)
        if (attachRequested) startWatch()
        // 面板是否切换与虚拟手柄开关无关。Provider 比游戏窗口更早创建，稍后再取
        // Activity。取不到窗口只缺这一条诊断，实际排帧由游戏运行时负责。
        mainHandler.postDelayed({ currentNxActivity()?.let { FrameRate.logDisplay(it) } }, 1000L)
        DdLog.i(ctx, "nxpad", "provider created enabled=$attachRequested")
        return true
    }

    override fun query(
        uri: Uri,
        ps: Array<String>?,
        s: String?,
        sel: Array<String>?,
        so: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, s: String?, sel: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, s: String?, sel: Array<String>?): Int = 0

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        return try {
            val buttons = extras?.getLong("b") ?: 0L
            when (method) {
                "down" -> nxPad(buttons)
                "up" -> nxPad(0L, lastLx, lastLy, lastRx, lastRy)
                "set" -> nxPad(buttons, lastLx, lastLy, lastRx, lastRy)
                "axes" -> {
                    val lx = extras?.getFloat("lx") ?: 0f
                    val ly = extras?.getFloat("ly") ?: 0f
                    val rx = extras?.getFloat("rx") ?: 0f
                    val ry = extras?.getFloat("ry") ?: 0f
                    nxPad(lastButtons, lx, ly, rx, ry)
                }
                "padShow" -> {
                    attachRequested = true
                    startWatch()
                    val cfg = PadConfig(
                        stick = extras?.getBoolean("stick") ?: true,
                        face = extras?.getBoolean("face") ?: true,
                        shoulder = extras?.getBoolean("shoulder") ?: true,
                        haptics = extras?.getBoolean("haptics") ?: true,
                        stickX = extras?.getFloat("sx") ?: 0.06f,
                        stickY = extras?.getFloat("sy") ?: 0.68f,
                        faceX = extras?.getFloat("fx") ?: 0.97f,
                        faceY = extras?.getFloat("fy") ?: 0.57f,
                        shoulderY = extras?.getFloat("shy") ?: 0.06f,
                        scale = extras?.getFloat("scale") ?: 1f,
                        alpha = extras?.getFloat("alpha") ?: 1f,
                    )
                    lastCfg = cfg
                    postMain { updateSidebar(); attachPad(cfg) }
                }
                "padHide" -> {
                    attachRequested = false
                    mainHandler.removeCallbacks(attachWatch)
                    postMain { detachPad(); updateSidebar() }
                }
                "rect" -> return Bundle().apply { putIntArray("r", gameRect()) }
                "touch" -> {
                    // 调试入口：按游戏逻辑层归一化坐标 (0..1, 0..1) 发一次按下+抬起（复用 NxActivity.nxTouch）
                    val fx = extras?.getFloat("x") ?: 0.5f
                    val fy = extras?.getFloat("y") ?: 0.5f
                    val ms = (extras?.getLong("ms") ?: 110L).coerceIn(30L, 1000L)
                    postMain {
                        runCatching {
                            val lw = staticInt("LAYER_W").takeIf { it > 0 } ?: 1920
                            val lh = staticInt("LAYER_H").takeIf { it > 0 } ?: 1080
                            val cls = Class.forName("ru.darkest.port.NxActivity")
                            val m = cls.getDeclaredMethod("nxTouch", Int::class.javaPrimitiveType, FloatArray::class.java)
                                .apply { isAccessible = true }
                            m.invoke(null, 1, floatArrayOf(lw * fx, lh * fy))
                            mainHandler.postDelayed({
                                runCatching { m.invoke(null, 0, FloatArray(8)) }
                            }, ms)
                        }
                    }
                }
                "direct" -> {
                    val slot = extras?.getInt("slot") ?: (arg?.toIntOrNull() ?: -1)
                    val ctx = context
                    if (ctx != null && slot in 0..15) {
                        DirectSave.start(ctx, slot)
                    } else {
                        return Bundle().apply { putString("err", "bad slot or null context") }
                    }
                }
                "backDialog" -> {
                    // 必须把真实结果返回给启动器服务：Activity 还没建好时返回 false，
                    // 服务才会继续重试；不能走进下面的 ok=1，把失败当成功。
                    val installed = installBackDialog()
                    return Bundle().apply {
                        putBoolean("installed", installed)
                        putString("ok", if (installed) "1" else "0")
                    }
                }
            }
            Bundle().apply { putString("ok", "1") }
        } catch (t: Throwable) {
            context?.let { DdLog.e(it, "nxpad", t) }
            Bundle().apply {
                putString("err", "${t.javaClass.simpleName}: ${t.message}")
                putBoolean("installed", false)
            }
        }
    }

    /** 上次设置的按钮集合（摇杆更新时要一起带上）。 */
    private var lastButtons = 0L

    /** 游戏窗口里正在显示的手柄。 */
    private var padView: GamePadView? = null
    private var gameActivity: android.app.Activity? = null
    private var sidebar: BattleSidebar? = null

    private var sidebarRetryScheduled = false
    private var sidebarAttachAttempt = 0
    private val sidebarRetry = Runnable {
        sidebarRetryScheduled = false
        updateSidebar(sidebarAttachAttempt + 1)
    }

    private fun cancelSidebarRetry() {
        mainHandler.removeCallbacks(sidebarRetry)
        sidebarRetryScheduled = false
    }

    private fun updateSidebar(attempt: Int = 0) {
        val activity = gameActivity?.takeUnless { attachRequested }
        val options = activity?.let { BattleSidebar.selected(it, it.intent) }
        if (sidebar?.activity === activity && sidebar?.options == options) {
            cancelSidebarRetry()
            return
        }
        if (activity == null || options == null || !options.enabled || activity.isFinishing || activity.isDestroyed) {
            cancelSidebarRetry()
            sidebar?.close()
            sidebar = null
            return
        }
        // 已有排队中的挂载重试时不重复重置计时。
        if (sidebar == null && sidebarRetryScheduled && attempt == 0) return

        cancelSidebarRetry()
        sidebar?.close()
        sidebar = null
        runCatching {
            val layer = findLayerView(activity.window.decorView)
            val parent = layer?.parent
            // 和 LayerView 以相同阈值区分宽屏与取偶后的普通档位。画布宽度用启动时的物理比例。
            val w = staticInt("LAYER_W")
            val h = staticInt("LAYER_H")
            val wantWide = h > 0 && w * 9L > h * 16L + 16
            var sizeOk = true
            val wide = if (wantWide) {
                val size = WideScreen.landscapeSize(activity)
                if (size != null && WideGeometry.supports(size.first, size.second)) {
                    WideGeometry(size.first, size.second)
                } else {
                    // 冷启动横竖屏切换/窗口过渡期读取到瞬时屏幕尺寸，等下一轮重试而不是抛异常放弃。
                    sizeOk = false
                    null
                }
            } else null
            if (layer != null && parent is ViewGroup && sizeOk) {
                sidebar = BattleSidebar(activity, layer, wide, options).also { it.attach() }
            }
        }.onFailure {
            if (attempt == 0 || attempt % 20 == 0) DdLog.e(activity, "battle", it)
        }
        if (sidebar == null && gameActivity === activity && !activity.isFinishing && !activity.isDestroyed) {
            if (attempt == 0) DdLog.i(activity, "battle", "游戏视图或屏幕尺寸尚未就绪，稍后重试挂载侧栏")
            sidebarAttachAttempt = attempt
            sidebarRetryScheduled = true
            mainHandler.postDelayed(sidebarRetry, 500L)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 手柄总开关。进程启动时从偏好读一次；主进程调用 padShow / padHide 时同步改。 */
    @Volatile
    private var attachRequested = false

    /** 最近一次收到的完整配置。Activity 重建后直接用它，避免跨进程 SharedPreferences 读到旧值。 */
    @Volatile
    private var lastCfg: PadConfig? = null

    /** 等 Activity 建好、以及 Activity 重建后把手柄重新挂上。 */
    private val attachWatch = object : Runnable {
        override fun run() {
            val ctx = context ?: return
            if (!attachRequested) return
            if (padView?.isAttachedToWindow != true) {
                attachPad(lastCfg ?: GamePadOverlay.config(ctx))
            }
            mainHandler.postDelayed(this, 1500L)
        }
    }

    private fun startWatch() {
        mainHandler.removeCallbacks(attachWatch)
        mainHandler.postDelayed(attachWatch, 600L)
    }

    private fun postMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    /**
     * 把手柄挂到游戏自己的视图树里。
     *
     * 关键是宿主：NxActivity 把 LayerView 放在一个 FrameLayout 里，手柄要加到这个
     * FrameLayout（LayerView 的父容器），才能和游戏画面同尺寸、盖在最上层。
     * 直接挂 DecorView 会绕过游戏的布局逻辑，容易测量错位。
     *
     * 游戏进程里的 Activity 可能还没建好，这里直接返回，服务会隔一会儿再请求。
     */
    private fun attachPad(cfg: PadConfig) {
        if (!cfg.any) {
            detachPad()
            return
        }
        lastCfg = cfg
        val act = currentNxActivity() ?: currentActivity()
        if (act == null) {
            return
        }
        val decor = act.window?.decorView as? ViewGroup ?: return
        val layer = findLayerView(decor)
        val host = (layer?.parent as? ViewGroup)
            ?: act.findViewById<ViewGroup>(android.R.id.content)
            ?: decor
        val old = padView
        if (old != null && old.parent === host && old.isAttachedToWindow) {
            old.applyConfig(cfg)
            return
        }
        if (old != null) (old.parent as? ViewGroup)?.removeView(old)
        val view = GamePadView(act, layer) { mask, x, y ->
            runCatching { nxPad(mask, x, y, 0f, 0f) }
                .onFailure { DdLog.e(act, "nxpad", it) }
        }
        view.applyConfig(cfg)
        runCatching {
            host.isMotionEventSplittingEnabled = true
            host.addView(
                view,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            view.bringToFront()
            padView = view
            DdLog.i(act, "nxpad", "pad attached ${host.width}x${host.height} host=${host.javaClass.simpleName}")
        }.onFailure { DdLog.e(act, "nxpad", it) }
    }

    private fun detachPad() {
        val view = padView ?: return
        padView = null
        runCatching { view.releaseAll() }
        runCatching { (view.parent as? ViewGroup)?.removeView(view) }
        context?.let { DdLog.i(it, "nxpad", "pad detached") }
    }

    /** 退出确认框是否已经在显示，防止连按返回键弹出多个。 */
    private var exitDialogShowing = false

    /** 我们注册的返回键回调（退出时要撤掉）。 */
    private var backCallback: android.window.OnBackInvokedCallback? = null

    /** 返回键回调对应的 Activity（Activity 重建后要换新回调）。 */
    private var backActivity: android.app.Activity? = null

    private var backNotReadyLogged = false
    private var backUnsupportedLogged = false
    private var launchStartLogged = false

    /** 游戏内「立即备份」是否在进行，防止连点重复打包。 */
    private val saveBackupRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 上次的摇杆轴值（虚拟方向键也会用）。 */
    private var lastLx = 0f
    private var lastLy = 0f
    private var lastRx = 0f
    private var lastRy = 0f

    /**
     * 游戏画面在屏幕上的真实矩形（左、上、宽、高）。
     *
     * 优先用 ActivityThread 拿当前 Activity 的窗口位置；拿不到就退回
     * 「屏幕尺寸 + 引擎图层尺寸居中」（LAYER_W/LAYER_H 是引擎画面大小）。
     */
    private fun gameRect(): IntArray {
        val ctx = context ?: return intArrayOf(0, 0, 0, 0)
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        (ctx.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)
            ?.defaultDisplay?.getRealMetrics(dm)
        var sw = dm.widthPixels
        var sh = dm.heightPixels
        if (sh > sw) { val t = sw; sw = sh; sh = t }

        // 1) 试当前 Activity 的 LayerView
        val act = currentActivity()
        if (act != null) {
            runCatching {
                val decor = act.window?.decorView
                val v = decor?.let { findLayerView(it) }
                if (v != null && v.width > 0) {
                    val p = IntArray(2)
                    v.getLocationOnScreen(p)
                    return intArrayOf(p[0], p[1], v.width, v.height)
                }
            }
        }

        // 2) 退回：引擎图层尺寸居中
        val lw = staticInt("LAYER_W")
        val lh = staticInt("LAYER_H")
        context?.let { DdLog.i(it, "nxpad", "gameRect fallback lw=$lw lh=$lh sw=$sw sh=$sh act=${act != null}") }
        if (lw <= 0 || lh <= 0) return intArrayOf(0, 0, 0, 0)
        return intArrayOf((sw - lw) / 2, (sh - lh) / 2, lw, lh)
    }

    /**
     * 把手机返回键改成「弹窗问要不要退出游戏」。
     *
     * 在 :nx 进程里做：游戏自己在 NxActivity.onCreate 里注册了一个
     * PRIORITY_DEFAULT 的 OnBackInvokedCallback（直接走 nxBack()）。
     * 同优先级下后注册的优先，而 ExitOverlayService 的调用时机不确定，
     * 所以不能只靠「比它晚注册」；这里固定用 PRIORITY_OVERLAY 注册，
     * 无论先后都排到游戏回调前面。
     *
     * 选「退出」→ 调游戏自己的 nxBack()（它会走游戏内的退出流程）；
     * 选「取消」→ 什么都不做。
     *
     * NxActivity 有个 private static self 字段指向当前 Activity，反射拿得到。
     */
    private fun installBackDialog(): Boolean {
        val ctx = context ?: return false
        if (Build.VERSION.SDK_INT < 33) {
            if (!backUnsupportedLogged) {
                backUnsupportedLogged = true
                DdLog.i(ctx, "nxpad", "back dialog needs API 33+ (sdk=${Build.VERSION.SDK_INT})")
            }
            return false
        }
        fun attempt(): Boolean {
            val act = currentNxActivity()
            if (act == null) {
                if (!backNotReadyLogged) {
                    backNotReadyLogged = true
                    DdLog.i(ctx, "nxpad", "back dialog: activity not ready")
                }
                return false
            }
            backNotReadyLogged = false
            return ensureBackDialog(act)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return attempt()
        // ContentProvider.call 跑在 Binder 线程；返回键回调的注册和游戏自己的
        // 注册都在主线程，必须切到主线程串行做，避免并发改同一个 dispatcher。
        val latch = CountDownLatch(1)
        var ok = false
        if (!mainHandler.post {
                ok = runCatching { attempt() }
                    .onFailure { DdLog.e(ctx, "nxpad", it) }
                    .getOrDefault(false)
                latch.countDown()
            }
        ) return false
        return try {
            if (latch.await(1200L, TimeUnit.MILLISECONDS)) ok else false
        } catch (t: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    /** 在主线程给指定 NxActivity 装上高优先级返回键拦截。 */
    private fun ensureBackDialog(act: android.app.Activity): Boolean {
        val ctx = context ?: return false
        if (act.javaClass.name != Game.LAUNCH_ACTIVITY) return false
        if (Build.VERSION.SDK_INT < 33) return false
        return runCatching {
            val fresh = backActivity !== act || backCallback == null
            if (fresh) {
                clearBackDialog()
                backCallback = android.window.OnBackInvokedCallback { showExitDialog(act) }
                backActivity = act
                exitDialogShowing = false
            }
            val cb = backCallback ?: return false
            // 同一个回调重复注册会被系统移到栈顶；onResume 时重注册一次也能
            // 修复窗口重建/回调被清空的情况。
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                cb,
            )
            if (fresh) DdLog.i(ctx, "nxpad", "back dialog installed priority=overlay")
            true
        }.onFailure {
            backCallback = null
            backActivity = null
            DdLog.e(ctx, "nxpad", it)
        }.getOrDefault(false)
    }

    /** 撤掉当前返回键回调；Activity 销毁或确认退出时调用。 */
    private fun clearBackDialog(act: android.app.Activity? = backActivity) {
        val cb = backCallback
        backCallback = null
        backActivity = null
        if (act != null && cb != null && Build.VERSION.SDK_INT >= 33) {
            runCatching { act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
        }
    }

    /** 弹「退出游戏？」对话框。 */
    private fun showExitDialog(act: android.app.Activity) {
        runCatching {
            act.runOnUiThread {
                if (exitDialogShowing) return@runOnUiThread
                exitDialogShowing = true
                val dlg = android.app.AlertDialog.Builder(act)
                    .setTitle("退出游戏？")
                    .setMessage("「立即备份」把当前存档存一份到 内部存储/Documents/${Game.saveBackups}；「退出」结束游戏并回到启动器。")
                    .setNeutralButton("立即备份") { _, _ ->
                        exitDialogShowing = false
                        backupSaveFromDialog(act)
                    }
                    .setPositiveButton("退出") { _, _ ->
                        exitDialogShowing = false
                        doExit(act)
                    }
                    .setNegativeButton("取消") { _, _ -> exitDialogShowing = false }
                    // 点外面 / 按返回键算取消，不能把标志位卡住
                    .setOnCancelListener { exitDialogShowing = false }
                    .setCancelable(true)
                    .create()
                dlg.show()
            }
        }.onFailure {
            exitDialogShowing = false
            DdLog.e(context ?: act, "nxpad", it)
        }
    }

    /**
     * 游戏内点「立即备份」：在 :nx 进程里直接打一份手动存档快照，不退出游戏。
     * 压缩是 IO，放到后台线程做，完成后回主线程弹结果框。
     */
    private fun backupSaveFromDialog(act: android.app.Activity) {
        val ctx = act.applicationContext
        if (!saveBackupRunning.compareAndSet(false, true)) {
            showInGameMessage(act, "存档备份", "正在备份，请稍候…")
            return
        }
        Thread({
            val result = runCatching { SaveRepo.create("manual") }
            val title = if (result.isSuccess) "已备份当前存档" else "备份失败"
            val message = result.fold(
                onSuccess = { s ->
                    DdLog.i(ctx, "save", "in-game backup ok ${s.file.name} ${s.sizeBytes}")
                    "${s.file.name}\n${SaveRepo.sizeText(s.sizeBytes)} · 内部存储/Documents/${Game.saveBackups}"
                },
                onFailure = { e ->
                    DdLog.e(ctx, "save", e)
                    FailText.of(e)
                },
            )
            saveBackupRunning.set(false)
            mainHandler.post {
                if (act.isFinishing || act.isDestroyed) return@post
                showInGameMessage(act, title, message)
            }
        }, "nx-save-backup").start()
    }

    /** 游戏进程里弹一个只有「好的」的提示框。 */
    private fun showInGameMessage(act: android.app.Activity, title: String, message: String) {
        runCatching {
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                android.app.AlertDialog.Builder(act)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton("好的", null)
                    .show()
            }
        }.onFailure { DdLog.e(context ?: act, "nxpad", it) }
    }

    /**
     * 确认退出：结束 `:nx` 并回到启动器（不是退回 Android 桌面，也不是只退到后台）。
     *
     * 细节统一走 [ExitToLauncher.exitNow]：先 `nxBack()` 引擎收尾、撤返回键回调、
     * 标记 `markCleanExit`，把启动器提到前台后只对 `NxActivity` 调 `finish()`
     * （不能用 `finishAndRemoveTask()`：它和启动器在同一个 task，会把启动器也抹掉），
     * 最后延时杀掉 `:nx` 进程，保证下次进游戏是全新引擎状态。
     */
    private fun doExit(act: android.app.Activity) {
        ExitToLauncher.exitNow(
            ctx = act.applicationContext,
            act = act,
            reason = "back_dialog",
            doEngineBack = true,
            beforeFinish = { clearBackDialog(act) },
        )
    }

    private val nxClass: Class<*>? by lazy {
        runCatching { Class.forName("ru.darkest.port.NxActivity") }.getOrNull()
    }

    private val selfField by lazy {
        runCatching {
            nxClass?.getDeclaredField("self")?.apply { isAccessible = true }
        }.getOrNull()
    }

    private val layerWField by lazy {
        runCatching {
            nxClass?.getDeclaredField("LAYER_W")?.apply { isAccessible = true }
        }.getOrNull()
    }

    private val layerHField by lazy {
        runCatching {
            nxClass?.getDeclaredField("LAYER_H")?.apply { isAccessible = true }
        }.getOrNull()
    }

    private val nxPadMethod: Method? by lazy {
        runCatching {
            nxClass?.getDeclaredMethod(
                "nxPad",
                Boolean::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )?.apply { isAccessible = true }
        }.getOrNull()
    }

    /** 反射读 NxActivity 的 private static self 字段（当前 Activity）。 */
    private fun currentNxActivity(): android.app.Activity? = try {
        selfField?.get(null) as? android.app.Activity
    } catch (t: Throwable) {
        null
    }

    /** 反射读 NxActivity 的 private static int 字段（LAYER_W / LAYER_H）。 */
    private fun staticInt(name: String): Int = try {
        when (name) {
            "LAYER_W" -> layerWField?.getInt(null) ?: 0
            "LAYER_H" -> layerHField?.getInt(null) ?: 0
            else -> 0
        }
    } catch (t: Throwable) {
        0
    }

    /** 反射拿当前线程的 Activity。 */
    private fun currentActivity(): android.app.Activity? = try {
        val cls = Class.forName("android.app.ActivityThread")
        val m = cls.getDeclaredMethod("currentActivity")
        m.isAccessible = true
        m.invoke(null) as? android.app.Activity
    } catch (t: Throwable) {
        null
    }

    /** 在 view 树里找 NxActivity$LayerView（游戏画面）。 */
    private fun findLayerView(root: android.view.View): android.view.View? {
        if (root.javaClass.name.contains("LayerView")) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findLayerView(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /** 反射调 `NxActivity.nxPad(boolean on, long buttons, int,int,int,int,int)`。 */
    private fun nxPad(buttons: Long) = nxPad(buttons, 0f, 0f, 0f, 0f)

    /** 和 NxActivity.dirs(FFI) 一致：摇杆推过一半时补上对应的方向位。 */
    private fun dirs(x: Float, y: Float, base: Int): Long {
        var bits = 0L
        if (x < -0.5f) bits = bits or (1L shl base)
        if (y < -0.5f) bits = bits or (1L shl (base + 1))
        if (x > 0.5f) bits = bits or (1L shl (base + 2))
        if (y > 0.5f) bits = bits or (1L shl (base + 3))
        return bits
    }

    /**
     * 带摇杆轴的 nxPad。
     *
     * 移植层 padSend() 的真实做法：
     *  - 按钮位 = keys | hat | triggers | dirs(lx,ly,16) | dirs(rx,ry,20)；
     *  - 轴值 = (int)(lx * 32767)，ly / ry 取负。
     */
    private fun nxPad(buttons: Long, lx: Float, ly: Float, rx: Float, ry: Float) {
        lastButtons = buttons
        lastLx = lx; lastLy = ly; lastRx = rx; lastRy = ry
        val m = nxPadMethod ?: return
        val mask = buttons or dirs(lx, ly, 16) or dirs(rx, ry, 20)
        runCatching {
            m.invoke(
                null,
                true,
                mask,
                (lx * 32767f).toInt(),
                (-ly * 32767f).toInt(),
                (rx * 32767f).toInt(),
                (-ry * 32767f).toInt(),
                0,
            )
        }.onFailure { context?.let { ctx -> DdLog.e(ctx, "nxpad", it) } }
    }
}
