package moe.ddlauncher

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import java.io.FileNotFoundException
import kotlin.math.roundToInt

/**
 * 2.2.1 的 framerate 是开关式档位。libddnx 把 0 解释成 60、非零解释成 30。
 * 直接往游戏存档填 120 反而会限到 30，退出时还可能被游戏写回。把用户的选择
 * 留在启动器里，冷启动前才发布给独立的游戏进程，取消时原版设置自然恢复。
 */
object FrameRate {
    // DEX 已有字符串，兼作偏好文件名与本次生效值的键。0 在 DEX 一侧表示不覆盖。
    private const val ACTIVE = "fixRefreshRate"
    private const val WANTED = "wanted_fps"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(ACTIVE, Context.MODE_PRIVATE)

    fun selected(ctx: Context): Int = prefs(ctx).getInt(WANTED, 0)

    fun select(ctx: Context, fps: Int) {
        prefs(ctx).edit().putInt(WANTED, fps).apply()
    }

    data class Support(val targets: List<Int>, val reason: String? = null)

    /** 只提供同一物理尺寸下真正存在的刷新率，避免系统为换屏幕模式改变触控坐标。 */
    fun support(ctx: Context): Support = runCatching {
        val paired = ctx.assets.open("fps-runtime").bufferedReader().use { it.readText() == "panel-egl-v1" }
        if (!paired) return Support(emptyList(), "此安装包没有配套的帧率运行时")
        val display = ctx.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: return Support(emptyList(), "无法读取屏幕模式")
        val current = display.mode
        val rates = display.supportedModes.filter {
            it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }.map { it.refreshRate.roundToInt() }.filter { it in 60..240 }.distinct().sorted()
        // 30 FPS 复用 60 Hz 模式，每两次刷新显示一帧。其余目标要求有匹配的面板模式。
        when {
            rates.isEmpty() -> Support(emptyList(), "当前屏幕没有匹配的刷新率")
            60 in rates -> Support(listOf(30) + rates)
            else -> Support(rates)
        }
    }.getOrElse {
        val reason = if (it is FileNotFoundException) "此安装包没有配套的帧率运行时" else "无法确认屏幕模式"
        Support(emptyList(), reason)
    }

    /** 在启动器的 IO 线程、旧游戏进程退出后调用。新进程只读已经核对过的 ACTIVE。 */
    fun logSelection(ctx: Context) {
        val p = prefs(ctx)
        val wanted = selected(ctx)
        val support = if (wanted == 0) null else support(ctx)
        val target = wanted.takeIf { it in support?.targets.orEmpty() }?.toString()
        // 用户可能已切到另一块屏幕或改变了物理分辨率。保留用户偏好，下次再试。
        // 首次切换必须同步提交，避免 :nx 冷启动时读到旧值。相同档位不写盘。
        if (p.getString(ACTIVE, null) != target && !p.edit().putString(ACTIVE, target).commit()) {
            // 写失败时内存里的新值不代表新进程会读到它。先撤销覆盖，避免沿用旧档位。
            check(p.edit().remove(ACTIVE).commit()) { "无法恢复原版帧率，请检查可用空间后重试" }
            DdLog.i(ctx, "fps", "帧率设置写入失败，回退原版")
            return
        }
        val message = when {
            wanted == 0 -> "原版模式，沿用游戏设置"
            target != null -> "请求 $target FPS，实际目标见游戏日志 nx: fps target"
            else -> "请求 $wanted FPS，回退原版，${support?.reason ?: "当前分辨率不支持此档位"}"
        }
        DdLog.i(ctx, "fps", message)
    }

    /** SurfaceTexture 不会像系统窗口那样按引擎的 presentation time 限帧。
     * 画面增强线程以本次已发布的档位排帧，未覆盖时沿用原版 0=60、非零=30 的约定。 */
    internal fun outputTarget(ctx: Context): Int {
        val active = prefs(ctx).getString(ACTIVE, null)?.toIntOrNull()
        if (active != null && (active == 30 || active in 60..240)) return active
        val stock = GameOptions.load(ctx).options.firstOrNull { it.key == "framerate" }?.text?.toIntOrNull()
        return if (stock == null || stock == 0) 60 else 30
    }

    /** 系统可能因省电或温度策略拒绝切换。延迟读取一次，避免把请求值当成实际刷新率。 */
    fun logDisplay(activity: Activity) {
        activity.window.decorView.postDelayed({
            if (activity.isDestroyed || activity.isFinishing) return@postDelayed
            val display = activity.window.decorView.display ?: return@postDelayed
            val hz = display.refreshRate
            val target = prefs(activity).getString(ACTIVE, null)?.toIntOrNull()
            val hint = if (target != null && hz + 1f < target) "，低于目标，系统未切到高刷" else ""
            DdLog.i(activity, "fps", "系统报告屏幕刷新率 ${hz.roundToInt()} Hz$hint（非实测游戏 FPS）")
        }, 3000L)
    }
}
