package moe.ddlauncher

import android.content.Context
import android.content.Intent

// FXAA、SMAA 保留已发布的偏好值，分别对应原来的四点滤波和 High 预设。
internal enum class AntiAliasing(val label: String, val edgeTaps: Int = 0) {
    OFF("关闭"),
    FXAA_2("FXAA · 2 点", 2), FXAA("FXAA · 4 点", 4), FXAA_8("FXAA · 8 点", 8),
    SMAA("SMAA 1x · 高"), SMAA_ULTRA("SMAA 1x · 极高"),
}
internal enum class Upscaling(val label: String) { OFF("关闭"), EASU("FSR 1 EASU"), SGSR("SGSR 1") }
internal enum class UpscaleLimit(val factor: Int) { X2(2), X4(4), X8(8) }

/** 两项都是显示端选项。引擎绘制层、游戏存档和触控仍使用原始尺寸。 */
internal data class RenderOptions(
    val aa: AntiAliasing = AntiAliasing.OFF,
    val sr: Upscaling = Upscaling.OFF,
    val limit: UpscaleLimit = UpscaleLimit.X2,
) {
    val enabled get() = aa != AntiAliasing.OFF || sr != Upscaling.OFF

    fun save(ctx: Context) {
        prefs(ctx).edit().putString(AA, aa.name).putString(SR, sr.name).putString(LIMIT, limit.name).apply()
    }

    // 在启动时传快照，不让 :nx 跨进程读取可能尚未落盘的 SharedPreferences。
    fun publish(intent: Intent) {
        intent.putExtra(AA, aa.name).putExtra(SR, sr.name).putExtra(LIMIT, limit.name)
    }

    /** 与 LayerView.onMeasure 一致：普通档位内接，全屏档位铺满。
     * 用冷启动的完整窗口计算固定输出，不能按还没隐藏导航栏的第一帧反复换 Surface。 */
    fun forScreen(w: Int, h: Int, sw: Int, sh: Int): RenderPlan? {
        if (w <= 0 || h <= 0) return null
        if (w * 9L > h * 16L + 16) return plan(w, h, sw, sh)
        val vw = minOf(sw.toLong(), sh.toLong() * w / h).toInt()
        val vh = minOf(sh.toLong(), sw.toLong() * h / w).toInt()
        return plan(w, h, vw, vh)
    }

    /** 输出受游戏 View 而非整个屏幕限制。原生或更高分辨率不经过放大器。 */
    fun plan(w: Int, h: Int, viewW: Int, viewH: Int): RenderPlan? {
        if (w <= 0 || h <= 0 || !enabled) return null
        val enlarge = sr != Upscaling.OFF && viewW > w && viewH > h
        if (aa == AntiAliasing.OFF && !enlarge) return null
        // 倍率是每边的上限，不是强制输出尺寸。到达游戏区域大小就停，不放大黑边。
        val outW = if (enlarge) minOf(viewW.toLong(), w.toLong() * limit.factor).toInt() else w
        val outH = if (enlarge) minOf(viewH.toLong(), h.toLong() * limit.factor).toInt() else h
        return RenderPlan(w, h, outW, outH, aa, if (enlarge) sr else Upscaling.OFF)
    }

    companion object {
        private const val AA = "moe.ddlauncher.AA"
        private const val SR = "moe.ddlauncher.SR"
        private const val LIMIT = "moe.ddlauncher.SR_LIMIT"
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("render", Context.MODE_PRIVATE)

        /** 设置页还没挂载 LayerView，按与其相同的宽屏选档 / 16:9 内接规则估算。 */
        fun preview(
            sw: Int, sh: Int, wide: Boolean, resolution: String?, limit: UpscaleLimit = UpscaleLimit.X2,
        ): RenderPlan? {
            if (sw <= 0 || sh <= 0) return null
            val sr = RenderOptions(sr = Upscaling.EASU, limit = limit)
            if (wide && WideGeometry.supports(sw, sh)) {
                val layer = WideGeometry(sw, sh)
                return sr.forScreen(layer.layerW, layer.layerH, sw, sh)
            }
            val rw = resolution?.substringBefore('x')?.toIntOrNull() ?: 0
            val rh = resolution?.substringAfter('x')?.toIntOrNull() ?: 0
            val valid = rw >= 640 && rh >= 360 && rw * 9L == rh * 16L
            val w = if (valid) rw and -2 else 1920
            val h = if (valid) rh and -2 else 1080
            return sr.forScreen(w, h, sw, sh)
        }

        fun decode(aa: String?, sr: String?, limit: String? = null) = RenderOptions(
            AntiAliasing.entries.find { it.name == aa } ?: AntiAliasing.OFF,
            Upscaling.entries.find { it.name == sr } ?: Upscaling.OFF,
            UpscaleLimit.entries.find { it.name == limit } ?: UpscaleLimit.X2,
        )

        fun selected(ctx: Context) = prefs(ctx).let {
            decode(it.getString(AA, null), it.getString(SR, null), it.getString(LIMIT, null))
        }

        fun from(intent: Intent) = decode(
            intent.getStringExtra(AA), intent.getStringExtra(SR), intent.getStringExtra(LIMIT),
        )
    }
}

internal data class RenderPlan(
    val w: Int, val h: Int, val outW: Int, val outH: Int,
    val aa: AntiAliasing, val sr: Upscaling,
) {
    val intermediate get() = aa != AntiAliasing.OFF && sr != Upscaling.OFF

    /** 从输出反推最小中间帧。单次每边不超过 2 倍，最多三次，最后一次直接写窗口。 */
    fun upscaleSteps(): List<Pair<Int, Int>> = buildList {
        if (sr == Upscaling.OFF) return@buildList
        var x = outW
        var y = outH
        add(x to y)
        while (x > 2L * w || y > 2L * h) {
            x = maxOf(w, (x + 1) / 2)
            y = maxOf(h, (y + 1) / 2)
            add(0, x to y)
        }
    }
}
