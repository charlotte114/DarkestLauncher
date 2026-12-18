package moe.ddlauncher

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * 2.2.1 有两处尺寸限制。Android 先把游戏 View 缩到 16:9，引擎再决定画布宽度。
 * 只放大 View 会拉宽画面，单改引擎又会让原黑边内的点击落在 View 外。
 * 这里把两处修改绑在一次冷启动上，游戏进程只读 ACTIVE，不读设置页刚选的值。
 */
object WideScreen {
    private const val WANTED = "wide_wanted"
    private const val PENDING = "wide_pending"
    // DEX 里已有字符串 "resolution"。文件名和键名共用它，避免改动字符串表。
    // ACTIVE 是可空字符串，关闭时必须移除该键。写入字符串 "false" 也会被视作开启。
    private const val ACTIVE = "resolution"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(ACTIVE, Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean(WANTED, false)

    fun select(ctx: Context, wide: Boolean) {
        prefs(ctx).edit().putBoolean(WANTED, wide).apply()
    }

    @Synchronized
    fun packReplaced(ctx: Context) {
        // 换包已经替换了 exefs 和布局。保留用户选择，下次重新校验新包，不能拿旧包的
        // ACTIVE 去还原从未修改过的新包，否则换版本后连关闭宽屏也会触发校验失败。
        prefs(ctx).edit().remove(ACTIVE).remove(PENDING).commit()
    }

    @Suppress("DEPRECATION")
    fun landscapeSize(ctx: Context): Pair<Int, Int>? {
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return null
        val (w, h) = if (Build.VERSION.SDK_INT >= 30) {
            wm.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
                .let { it.widthPixels to it.heightPixels }
        }
        // 设置页通常是竖屏。按长短边判断，不能把系统栏扣掉后的内容区当成横屏尺寸。
        return maxOf(w, h) to minOf(w, h)
    }

    fun unavailableReason(ctx: Context, size: Pair<Int, Int>? = landscapeSize(ctx)): String? {
        val (w, h) = size ?: return "无法读取屏幕尺寸"
        // 这组 HUD 坐标按 2403 × 1080 标定，不能直接给所有宽于 16:9 的设备套用。
        if (w != 2670 || h != 1200) {
            return "当前屏幕为 ${w} × ${h}，目前仅支持 2670 × 1200。"
        }
        val supported = runCatching {
            ctx.assets.open("wide-runtime").bufferedReader().use { it.readText() } == "2670x1200-v1"
        }.getOrDefault(false)
        return if (supported) null else "当前启动器没有配套的 2.2.1 宽屏运行时。"
    }

    /** 从启动器的 IO 线程调用。普通用户不开宽屏时，连 18 MB 的引擎文件也不读取。 */
    @Synchronized
    fun prepare(ctx: Context, gameStopped: () -> Boolean) {
        val p = prefs(ctx)
        val enable = enabled(ctx) && unavailableReason(ctx) == null
        if (!enable && !p.contains(ACTIVE) && !p.contains(PENDING)) return
        check(gameStopped()) { "游戏进程还未退出，请稍后重试" }
        // 单个 rename 是原子的，21 个 rename 合起来不是。必须在首个替换之前落盘
        // PENDING。若中途退出后用户又关闭了开关，仍要检查并还原已经替换的那部分。
        WidePatch.apply(DataPack.dir(ctx), ctx.assets.open("wide-2670.patch"), enable) {
            check(p.edit().putBoolean(PENDING, true).commit()) { "无法记录宽屏切换状态" }
        }
        if (p.contains(PENDING) || p.contains(ACTIVE) != enable) {
            // 新启动的 :nx 第一次读偏好时就会决定绘制层。apply() 异步写盘有机会让
            // 它读到旧值。所有目标文件就绪后，用同一次 commit 发布结果并清除中断标志。
            val edit = p.edit().remove(PENDING)
            if (enable) edit.putString(ACTIVE, "1780x800") else edit.remove(ACTIVE)
            check(edit.commit()) { "无法保存画面设置，请重试" }
        }
    }
}
