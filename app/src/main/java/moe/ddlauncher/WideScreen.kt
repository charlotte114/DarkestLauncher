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
    private const val PROFILE = "wide_profile"
    private const val HASHES = "wide_hashes"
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
        prefs(ctx).edit().remove(ACTIVE).remove(PENDING).remove(PROFILE).remove(HASHES).commit()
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
        if (!WideGeometry.supports(w, h)) {
            return "当前屏幕为 ${w} × ${h}。此模式适用于宽于 16:9、比例不超过 2.4:1 的横屏。"
        }
        val supported = runCatching {
            ctx.assets.open("wide-runtime").bufferedReader().use { it.readText() } == "aspect-v2"
        }.getOrDefault(false)
        return if (supported) null else "当前启动器没有配套的 2.2.1 宽屏运行时。"
    }

    /** 从启动器的 IO 线程调用。普通用户不开宽屏时，连 18 MB 的引擎文件也不读取。 */
    @Synchronized
    fun prepare(ctx: Context, gameStopped: () -> Boolean) {
        val p = prefs(ctx)
        if (!enabled(ctx) && !p.contains(ACTIVE) && !p.contains(PENDING)) return
        // 重新读取本次启动的屏幕尺寸。用户可能在设置页关闭后切换了分辨率或展开折叠屏。
        val size = landscapeSize(ctx)
        val desired = if (enabled(ctx) && size != null && unavailableReason(ctx, size) == null) {
            WideGeometry(size.first, size.second)
        } else null
        if (desired == null && !p.contains(ACTIVE) && !p.contains(PENDING)) return
        check(gameStopped()) { "游戏进程还未退出，请稍后重试" }
        // 不同物理比例可能取整到同一个绘制层。画布宽度也要加入比较，否则点击可能错位。
        // 修改布局算法时应升级版本前缀，让旧数据先还原再计算。#4 没有 PROFILE，也走重算。
        val layer = desired?.let { "${it.layerW}x${it.layerH}" }
        // v8 把加宽后的布局配平回 filelist.csv 记录的字节数，避免末尾字段（如确认框的
        // selected_overlay_offset）被截断；v7 及更早的布局可能超长，必须重算一次。
        // v7 让副本内角色详情按可见中点居中，与城镇角色详情对齐；
        // v6 把出发确认框的 selected_overlay_offset 从 -23 归零，让光圈中心与选项文字、
        // 按钮触摸区重合。v5 让补给窗口复用建筑窗口的 townShift(840)，和城镇一样居中。
        // 即使分辨率不变也要重建布局和 main；Android 绘制层协议未变，仍使用 aspect-v2。
        val profile = desired?.let { "v8:${it.canvas}:$layer" }
        val same = !p.contains(PENDING) && profile == p.getString(PROFILE, null) &&
            layer == p.getString(ACTIVE, null)
        val known = p.getStringSet(HASHES, null).orEmpty()
        val next = WidePatch.apply(DataPack.dir(ctx), ctx.assets.open("widescreen.patch"), desired, known, same) {
            // 必须在首个 rename 之前同步保存过渡期指纹。中断后不使用快速路径。
            check(p.edit().putBoolean(PENDING, true).putStringSet(HASHES, it).commit()) {
                "无法记录宽屏切换状态"
            }
        }
        if (!same || p.contains(PENDING) || next != known) {
            // 新启动的 :nx 第一次读偏好时就会决定绘制层。apply() 异步写盘有机会让
            // 它读到旧值。所有目标文件就绪后，用同一次 commit 发布结果并清除中断标志。
            val edit = p.edit().remove(PENDING)
            if (desired == null) edit.remove(ACTIVE).remove(PROFILE).remove(HASHES)
            else edit.putString(ACTIVE, layer).putString(PROFILE, profile).putStringSet(HASHES, next)
            check(edit.commit()) { "无法保存画面设置，请重试" }
        }
    }
}
