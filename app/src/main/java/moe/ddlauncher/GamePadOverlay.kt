package moe.ddlauncher

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * 游戏内虚拟手柄。
 *
 * 移植层的手柄输入通道是 `NxActivity.nxPad(boolean on, long buttons, int lx,int ly,int rx,int ry,int vendor)`
 * （`private static native`）。[NxPadProvider] 声明在 `android:process=":nx"`，
 * 代码跑在游戏进程内，反射调用即可把手柄状态送进引擎。
 *
 * 按钮位掩码来自 `NxActivity.button()`：
 *   A=1  B=2  X(alt)=8  Y(alt)=4  X=16  Y=32
 *   L1=64 R1=128 L2=256 R2=512 L3=1024 R3=2048
 *   十字：上=8192 下=32768 左=4096 右=16384
 *
 * 布局：全部放在**两侧黑边**里，不挡游戏画面：
 *   左黑边：十字键（上下左右四个键）、L / ZL
 *   右黑边：ABXY 四个键、R / ZR
 *   黑边太窄（开了全屏分辨率）时自动贴边，仍然不压画面中央。
 *
 * 游戏切后台/被杀时收起，回前台再放出来（100ms 轮询）。
 */
object GamePadOverlay {

    /** 分组开关的 key（存 SharedPreferences）。 */
    const val PREF_ENABLED = "gamepad_enabled"
    const val PREF_DPAD = "gamepad_dpad"
    const val PREF_FACE = "gamepad_face"
    const val PREF_SHOULDER = "gamepad_shoulder"

    private const val PREFS = "gamepad"

    fun canDraw(ctx: Context): Boolean =
        runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)

    fun isEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(PREF_ENABLED, false)

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(PREF_ENABLED, on).apply()
        if (on) start(ctx) else stop(ctx)
    }

    fun dpadOn(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_DPAD, true)
    fun faceOn(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_FACE, true)
    fun shoulderOn(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_SHOULDER, true)

    fun setDpad(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean(PREF_DPAD, on).apply()

    fun setFace(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean(PREF_FACE, on).apply()

    fun setShoulder(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean(PREF_SHOULDER, on).apply()

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun start(ctx: Context) {
        if (!canDraw(ctx)) return
        runCatching {
            val intent = Intent(ctx, GamePadOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        }
    }

    fun stop(ctx: Context) {
        runCatching { ctx.stopService(Intent(ctx, GamePadOverlayService::class.java)) }
    }
}

class GamePadOverlayService : Service() {

    private var wm: WindowManager? = null
    private val handler = Handler(Looper.getMainLooper())
    private val buttons = mutableMapOf<View, Long>()

    /** 当前按下的掩码集合（同一组可能多键同时按下）。 */
    private val held = mutableSetOf<Long>()

    /** 左摇杆当前轴值。 */
    private var lx = 0f
    private var ly = 0f

    private val watch = object : Runnable {
        override fun run() {
            val pids = NxPad.gamePids(this@GamePadOverlayService)
            if (pids.isEmpty()) {
                // 游戏没开就收起来但**不停服务**，下次游戏启动会自动出现
                if (buttons.isNotEmpty()) teardown()
                handler.postDelayed(this, 500L)
                return
            }
            val fg = isForeground(pids.first())
            // 布局算错（coerceIn 参数非法之类）会把服务带崩、进而拖垮启动器，
            // 所以这里兜住异常：宁可不出手柄，也不能让 App 挂。
            runCatching {
                if (fg && buttons.isEmpty()) build()
                if (!fg && buttons.isNotEmpty()) teardown()
            }.onFailure { DdLog.e(this@GamePadOverlayService, "gamepad", it) }
            handler.postDelayed(this, 100L)
        }
    }

    private fun isForeground(pid: Int): Boolean {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return am.runningAppProcesses.orEmpty()
            .firstOrNull { it.pid == pid }
            ?.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafely()
        // 兜住异常：布局算错不能把服务带崩（会拖垮整个启动器）
        runCatching { if (buttons.isEmpty()) build() }
            .onFailure { DdLog.e(this, "gamepad", it) }
        handler.removeCallbacks(watch)
        handler.postDelayed(watch, 100L)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        teardown()
        super.onDestroy()
    }

    private fun startForegroundSafely() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = "game_gamepad"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(channel) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(channel, "游戏运行中", NotificationManager.IMPORTANCE_MIN),
                )
            }
            val notif = Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("Darkest Dungeon 运行中")
                .setContentText("虚拟手柄已开启")
                .setOngoing(true)
                .build()
            startForeground(0x6e7b, notif)
        }
    }

    /**
     * 悬浮窗的可用显示区域（左、上、右、下）和屏幕尺寸。
     *
     * 悬浮窗（TYPE_APPLICATION_OVERLAY + FLAG_LAYOUT_NO_LIMITS）的坐标原点
     * **不是**物理屏幕原点：它落在「去掉系统栏/挖孔后的显示区域」上。
     * 实测按全屏坐标摆的键会偏 +55px / -80px。
     * `currentWindowMetrics.bounds` 给的正是这块区域，用它来算就不会偏。
     */
    private fun displayArea(): IntArray {
        val (sw, sh) = screenRealSize()
        return try {
            val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (Build.VERSION.SDK_INT >= 30) {
                val b = manager.currentWindowMetrics.bounds
                intArrayOf(b.left, b.top, b.right, b.bottom)
            } else {
                intArrayOf(0, 0, sw, sh)
            }
        } catch (t: Throwable) {
            intArrayOf(0, 0, sw, sh)
        }
    }

    /** 屏幕尺寸（**当前方向**，要和悬浮窗坐标一致）。 */
    private fun screenRealSize(): Pair<Int, Int> = try {
        val d = resources.displayMetrics
        var sw = d.widthPixels
        var sh = d.heightPixels
        // 游戏横屏：宽 > 高。若拿到的是竖屏值，说明系统没跟着转，按物理尺寸摆正。
        if (sh > sw) {
            val t = sw; sw = sh; sh = t
        }
        Pair(sw, sh)
    } catch (t: Throwable) {
        val d = resources.displayMetrics
        Pair(maxOf(d.widthPixels, d.heightPixels), minOf(d.widthPixels, d.heightPixels))
    }

    /**
     * 造一个圆钮。
     *
     * 定位一律用 **END 对齐**（x = 距右缘多少）。
     *
     * 坑：这套悬浮窗的 START 对齐不是屏幕左缘（实测左缘键渲染出来偏 +95px，
     * 会压到游戏画面），而 END 对齐是准的。所以左边的键也用 END：
     * 传 sw - 目标x 作为「距右缘」，位置就准了。
     */
    private fun makeKey(
        manager: WindowManager,
        label: String,
        mask: Long,
        fromRight: Int,
        dy: Int,
        size: Int,
        color: Int,
        anchorEnd: Boolean = true,
    ): View {
        val view = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(150, 20, 20, 20))
                setStroke((2 * resources.displayMetrics.density).toInt(), color)
            }
        }
        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = if (anchorEnd) Gravity.TOP or Gravity.END else Gravity.TOP or Gravity.START
            this.x = fromRight
            this.y = dy
        }
        runCatching { manager.addView(view, lp) }
        buttons[view] = mask
        bindTouch(view, mask)
        return view
    }

    /** 按下 → 注入掩码；抬起 → 释放。只在该键自己的掩码上做加减。 */
    private fun bindTouch(view: View, mask: Long) {
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    held.add(mask)
                    sendState()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    held.remove(mask)
                    sendState()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    held.remove(mask)
                    sendState()
                    true
                }
                else -> true
            }
        }
    }

    /** 把当前按住的掩码 + 摇杆轴值一起送进引擎（引擎按帧轮询，所以要持续按着）。 */
    private fun sendState() {
        val ctx = this
        val mask = held.fold(0L) { acc, m -> acc or m }
        val ax = lx
        val ay = ly
        Thread {
            runCatching { NxPad.setAxes(ctx, ax, ay, 0f, 0f) }
                .onFailure { DdLog.e(ctx, "gamepad", it) }
            runCatching { NxPad.setButtons(ctx, mask) }
                .onFailure { DdLog.e(ctx, "gamepad", it) }
        }.start()
    }

    /**
     * 造一个虚拟摇杆盘（左黑边）。
     *
     * 手指按住盘面拖动 → 输出 -1..1 的轴值给引擎（比方向键细腻，能走斜方向）。
     * 盘面是个大圆，中间一个小圆跟着手指走。
     * dx = 距左缘多少，dy = 距顶缘多少（顶缘居中用 midOffset）。
     */
    private fun makeStick(
        manager: WindowManager,
        fromRight: Int,
        dy: Int,
        size: Int,
        centerX: Int,
    ) {
        val d = resources.displayMetrics.density
        val pad = android.view.View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(110, 20, 20, 20))
                setStroke((2 * d).toInt(), Color.argb(150, 90, 180, 220))
            }
        }
        val radius = size / 2f
        // 手指能推出多远（超出盘面也算）
        val maxTravel = radius * 0.92f

        val padLp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            this.x = fromRight
            this.y = dy
        }

        // 浮动摇杆：手指按到哪就是原点，往哪拖就朝哪走（没有中间的圆头）
        var originX = 0f
        var originY = 0f

        fun applyAxis(mdx: Float, mdy: Float) {
            val len = kotlin.math.sqrt(mdx * mdx + mdy * mdy)
            val k = if (len > maxTravel && len > 0f) maxTravel / len else 1f
            lx = (mdx * k / maxTravel).coerceIn(-1f, 1f)
            ly = (mdy * k / maxTravel).coerceIn(-1f, 1f)
        }

        pad.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    originX = e.rawX
                    originY = e.rawY
                    applyAxis(0f, 0f)
                    sendState()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    applyAxis(e.rawX - originX, e.rawY - originY)
                    sendState()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    lx = 0f; ly = 0f
                    sendState()
                    true
                }
                else -> true
            }
        }

        runCatching { manager.addView(pad, padLp) }
        buttons[pad] = 0L
    }

    private fun teardown() {
        held.clear()
        sendState()
        val mgr = wm
        buttons.keys.forEach { v -> runCatching { mgr?.removeView(v) } }
        buttons.clear()
    }

    private fun build() {
        val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = manager
        val d = resources.displayMetrics.density
        // 屏幕尺寸：displayMetrics 跟着当前方向。游戏横屏 → 2400x1080。
        val (sw, sh) = screenRealSize()

        // 画面 16:9 居中：实测本机 2400x1080 屏 → 画面 x=240..2159（1920 宽），
        // 左右黑边各 240px（和 logcat 的 "view 1920x1080 at 240,0" 一致）。
        val pictureW = if (sw > sh) sh * 16f / 9f else sw * 9f / 16f
        val bar = ((sw - pictureW) / 2f).coerceAtLeast(0f)

        // 键尺寸：黑边 240px 宽。左右两边的键**一样大**（~120px），手指都好按。
        //  - 右缘一列：R3 / ZR / Y / X / B / A
        //  - 左缘一列：L3 / ZL / L
        //  - 摇杆：比黑边宽，允许探进游戏画面一点（盘更大更好按）
        // coerceIn 的上下限必须合法（min<=max），否则 Kotlin 直接抛异常。
        val face = (bar * 0.50f).coerceIn(30f * d, 50f * d).toInt()
        val small = face
        // 摇杆：黑边宽 + 一点，允许探进画面
        val stickSize = (bar * 1.15f).coerceAtLeast(60f * d).toInt()

        val leftCx = bar / 2f
        val midY = sh / 2f

        DdLog.i(this, "gamepad", "layout sw=$sw sh=$sh bar=$bar d=$d face=$face stick=$stickSize")

        val cyan = Color.argb(170, 90, 180, 220)
        val green = Color.argb(170, 120, 210, 130)
        val orange = Color.argb(170, 220, 150, 80)

        if (GamePadOverlay.dpadOn(this)) {
            // 左边：摇杆盘**居中**、往右探进画面一点（盘大一点更好按）；
            // L3 / ZL 放在摇杆**上方**，L 放在最底。
            val topY = (10 * d).toInt()
            val bottomY = (sh - bottomInset(this) - small - (10 * d).toInt())
            val stickY = (midY - stickSize / 2f).toInt()
            // 摇杆：盘心往画面里偏一点（比黑边中线右移 ~1/4 盘宽）
            val stickCx = bar * 0.62f
            makeKey(manager, "L3", 1024L, sw - small, topY, small, cyan)
            makeKey(manager, "ZL", 256L, sw - small, topY + small + (14 * d).toInt(), small, orange)
            makeKey(manager, "L", 64L, sw - small, bottomY, small, orange)
            makeStick(
                manager,
                fromRight = sw - stickCx.toInt() - stickSize / 2,                dy = stickY,
                size = stickSize,
                centerX = stickCx.toInt(),
            )
        }

        if (GamePadOverlay.faceOn(this)) {
            // 右缘一列：R3、ZR、Y、X、B、A —— 同一列竖排，纵向均匀铺满黑边高度
            val fromRight = (bar / 2f - face / 2f).toInt()
            val topY = (10 * d).toInt()
            val bottomY = (sh - bottomInset(this) - face - (10 * d).toInt())
            val n = 6
            // 6 个键 + 5 个间隙，铺满可用高度
            val gap = ((bottomY - topY - face * n) / (n - 1)).coerceAtLeast(2)
            makeKey(manager, "R3", 2048L, fromRight, topY, face, cyan, anchorEnd = true)
            makeKey(manager, "ZR", 512L, fromRight, topY + (face + gap), face, orange, anchorEnd = true)
            makeKey(manager, "Y", 32L, fromRight, topY + (face + gap) * 2, face, green, anchorEnd = true)
            makeKey(manager, "X", 16L, fromRight, topY + (face + gap) * 3, face, green, anchorEnd = true)
            makeKey(manager, "B", 2L, fromRight, topY + (face + gap) * 4, face, green, anchorEnd = true)
            makeKey(manager, "A", 1L, fromRight, topY + (face + gap) * 5, face, green, anchorEnd = true)
        }
    }

    /** 系统手势条高度（底部那条），肩键别压上去。 */
    @Suppress("unused")
    private fun bottomInset(ctx: Context): Int = try {
        val id = ctx.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        if (id > 0) ctx.resources.getDimensionPixelSize(id) else 0
    } catch (t: Throwable) {
        0
    }
}
