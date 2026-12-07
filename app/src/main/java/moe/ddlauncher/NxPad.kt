package moe.ddlauncher

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle

/**
 * 在游戏进程（`:nx`）里给引擎喂手柄按键。
 *
 * `ru.darkest.port.NxActivity.nxPad(boolean on, long buttons, int lx,int ly,int rx,int ry,int vendor)`
 * 是 `private static native`，`[NxPadProvider]` 声明在 `android:process=":nx"`，
 * 代码跑在游戏进程内，反射调用即可。主进程通过 [NxPad] 走 `ContentResolver.call` 触发。
 *
 * 按钮位掩码来自 `NxActivity.button()`：A=1、B=2、X=4(键盘Y语义见映射)、Y=4…
 * 实际用到的：Tab 悬浮键注入 4（keyCode 100，手柄 Y）。
 */
object NxPad {

    const val AUTHORITY = "com.darkestdungeon.launcher.nxpad"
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
     * 摇杆是虚拟手柄左半边的主控件：输出轴值比转成方向键细腻（能走斜方向）。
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
     * 游戏画面在屏幕上的真实矩形（左、上、宽、高）。
     *
     * 这是布局虚拟手柄的唯一可靠依据：logcat 说 view 是 1920x1080 at 240,0，
     * 但那是**游戏内部的图层坐标**；Activity 窗口在屏幕上的实际位置要问窗口系统。
     * 用 ActivityManager 里的 app bounds / 或直接问当前前台 Activity 的窗口。
     */
    fun gameRect(ctx: Context): IntArray? {
        val r = runCatching {
            ctx.contentResolver.call(URI, "rect", null, null)
        }.onFailure { DdLog.e(ctx, "nxpad", it) }.getOrNull() ?: return null
        val v = r.getIntArray("r") ?: return null
        // 拿不到（游戏还没初始化完）时返回空，主进程下一轮再试
        return if (v.size >= 4 && v[2] > 0 && v[3] > 0) v else null
    }

    /**
     * 让手机返回键改成「弹窗问要不要退出游戏」。
     * 必须在游戏进程里做（游戏是独立进程），这里只是把请求送过去。
     */
    fun installBackDialog(ctx: Context): Boolean {
        if (gamePids(ctx).isEmpty()) return false
        return runCatching {
            ctx.contentResolver.call(URI, "backDialog", null, null) != null
        }.onFailure { DdLog.e(ctx, "nxpad", it) }.getOrDefault(false)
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

    override fun onCreate(): Boolean = true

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
                "up" -> nxPad(0L)
                "set" -> nxPad(buttons, lastLx, lastLy, lastRx, lastRy)
                "axes" -> {
                    val lx = extras?.getFloat("lx") ?: 0f
                    val ly = extras?.getFloat("ly") ?: 0f
                    val rx = extras?.getFloat("rx") ?: 0f
                    val ry = extras?.getFloat("ry") ?: 0f
                    nxPad(lastButtons, lx, ly, rx, ry)
                }
                "rect" -> return Bundle().apply { putIntArray("r", gameRect()) }
                "backDialog" -> installBackDialog()
            }
            Bundle().apply { putString("ok", "1") }
        } catch (t: Throwable) {
            context?.let { DdLog.e(it, "nxpad", t) }
            Bundle().apply { putString("err", "${t.javaClass.simpleName}: ${t.message}") }
        }
    }

    /** 上次设置的按钮集合（摇杆更新时要一起带上）。 */
    private var lastButtons = 0L

    /** 上次的摇杆轴值。 */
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
     * 在 :nx 进程里做：游戏自己注册了 OnBackInvokedCallback（走 nxBack()），
     * 我们用优先级更高的回调把它顶掉，按返回键先弹窗。
     * 选「退出」→ 调游戏自己的 nxBack()（它会走游戏内的退出流程）；
     * 选「取消」→ 什么都不做。
     *
     * NxActivity 有个 private static self 字段指向当前 Activity，反射拿得到。
     */
    private fun installBackDialog() {
        val ctx = context ?: return
        val act = currentNxActivity()
        if (act == null) {
            DdLog.i(ctx, "nxpad", "back dialog: activity not ready")
            return
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                val dispatcher = act.getOnBackInvokedDispatcher()
                // 先把游戏自己注册的那个撤掉（优先级 0），再注册我们的（优先级更高）
                runCatching { dispatcher.registerOnBackInvokedCallback(0) { } }
                dispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
                ) {
                    showExitDialog(act)
                }
                DdLog.i(ctx, "nxpad", "back dialog installed")
            } else {
                // Android 13 以下：走 onBackPressed 覆盖（子类不行，但可以调 super 之外的路）
                DdLog.i(ctx, "nxpad", "back dialog needs API 33+")
            }
        }.onFailure { DdLog.e(ctx, "nxpad", it) }
    }

    /** 弹「退出游戏？」对话框。 */
    private fun showExitDialog(act: android.app.Activity) {
        runCatching {
            act.runOnUiThread {
                val dlg = android.app.AlertDialog.Builder(act)
                    .setTitle("退出游戏？")
                    .setMessage("退出后回到启动器，存档已自动备份。")
                    .setPositiveButton("退出") { _, _ -> doExit(act) }
                    .setNegativeButton("取消", null)
                    .setCancelable(false)
                    .create()
                dlg.show()
            }
        }
    }

    /** 确认退出：调游戏自己的 nxBack()，再 finish 掉 Activity。 */
    private fun doExit(act: android.app.Activity) {
        runCatching {
            val cls = Class.forName("ru.darkest.port.NxActivity")
            val m = cls.getDeclaredMethod("nxBack")
            m.isAccessible = true
            m.invoke(null)
        }.onFailure { DdLog.e(context ?: act, "nxpad", it) }
        runCatching { act.finish() }
    }

    /** 反射读 NxActivity 的 private static self 字段（当前 Activity）。 */
    private fun currentNxActivity(): android.app.Activity? = try {
        val f = Class.forName("ru.darkest.port.NxActivity").getDeclaredField("self")
        f.isAccessible = true
        f.get(null) as? android.app.Activity
    } catch (t: Throwable) {
        null
    }

    /** 反射读 NxActivity 的 private static int 字段（LAYER_W / LAYER_H）。 */
    private fun staticInt(name: String): Int = try {
        val f = Class.forName("ru.darkest.port.NxActivity").getDeclaredField(name)
        f.isAccessible = true
        f.getInt(null)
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
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                findLayerView(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /** 反射调 `NxActivity.nxPad(boolean on, long buttons, int,int,int,int,int)`。 */
    private fun nxPad(buttons: Long) = nxPad(buttons, 0f, 0f, 0f, 0f)

    /**
     * 带摇杆轴的 nxPad。
     *
     * 移植层 padSend() 里是 `(int)(lx * 1191181824)`，1191181824 = 0x47000000，
     * 正好是 float 1.0f 的位模式——也就是把 -1..1 的 float 直接按 IEEE754 位模式截断成 int。
     * 所以这里照抄：`(lx * 1191181824).toInt()`，ly 取负（移植层是 -ly）。
     */
    private fun nxPad(buttons: Long, lx: Float, ly: Float, rx: Float, ry: Float) {
        lastButtons = buttons
        lastLx = lx; lastLy = ly; lastRx = rx; lastRy = ry
        val cls = Class.forName("ru.darkest.port.NxActivity")
        val m = cls.getDeclaredMethod(
            "nxPad",
            Boolean::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        m.isAccessible = true
        m.invoke(
            null,
            true,
            buttons,
            (lx * 1191181824f).toInt(),
            (-ly * 1191181824f).toInt(),
            (rx * 1191181824f).toInt(),
            (-ry * 1191181824f).toInt(),
            0,
        )
    }
}
