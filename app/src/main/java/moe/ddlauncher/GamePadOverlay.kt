package moe.ddlauncher

import android.content.Context
import kotlin.math.abs

/**
 * 游戏内虚拟手柄的配置。
 *
 * 手柄本体在 [GamePadView]，由 [NxPadProvider] 在游戏进程（:nx）里挂进游戏窗口。
 * 这里只负责存偏好：游戏进程启动时自己读偏好并挂载，所以启动器里不会出现
 * 手柄、悬浮窗或常驻通知；游戏已经在跑时改设置会立即推送到游戏进程。
 * 方向键仍然沿用旧字段名 stick，避免升级后用户已有布局丢失。
 */
object GamePadOverlay {

    const val PREF_ENABLED = "gamepad_enabled"
    const val PREF_DPAD = "gamepad_dpad"
    const val PREF_FACE = "gamepad_face"
    const val PREF_SHOULDER = "gamepad_shoulder"
    const val PREF_HAPTICS = "gamepad_haptics"

    private const val PREF_STICK_X = "pad_stick_x"
    private const val PREF_STICK_Y = "pad_stick_y"
    private const val PREF_FACE_X = "pad_face_x"
    private const val PREF_FACE_Y = "pad_face_y"
    private const val PREF_SHOULDER_Y = "pad_shoulder_y"
    private const val PREF_SCALE = "pad_scale"
    private const val PREF_ALPHA = "pad_alpha"

    private const val PREFS = "gamepad"

    fun isEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(PREF_ENABLED, false)

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(PREF_ENABLED, on).apply()
        if (NxPad.gamePids(ctx).isEmpty()) return
        if (on) NxPad.showPad(ctx, config(ctx)) else NxPad.hidePad(ctx)
    }

    fun dpadOn(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_DPAD, true)
    fun faceOn(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_FACE, true)
    fun shoulderOn(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_SHOULDER, true)
    fun hapticsOn(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_HAPTICS, true)

    fun setDpad(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(PREF_DPAD, on).apply()
        pushConfig(ctx)
    }

    fun setFace(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(PREF_FACE, on).apply()
        pushConfig(ctx)
    }

    fun setShoulder(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(PREF_SHOULDER, on).apply()
        pushConfig(ctx)
    }

    fun setHaptics(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(PREF_HAPTICS, on).apply()
        pushConfig(ctx)
    }

    /** 读取完整配置（分组开关 + 布局 + 大小 + 透明度）。 */
    fun config(ctx: Context): PadConfig {
        val def = PadConfig()
        val p = prefs(ctx)
        // 旧版本默认位置是 0.145 / 0.86，升级后直接吸附到贴边；用户改到中间的位置保留。
        val stickX = p.getFloat(PREF_STICK_X, def.stickX).let { if (it < 0.18f) def.stickX else it }
        val faceX = p.getFloat(PREF_FACE_X, def.faceX).let { if (it > 0.90f) def.faceX else it }
        // ABXY 从菱形改成竖排，旧的 0.735 / 0.50 竖直位置吸附到新默认值。
        val faceY = p.getFloat(PREF_FACE_Y, def.faceY).let {
            when {
                abs(it - 0.735f) < 0.02f -> def.faceY
                abs(it - 0.50f) < 0.02f -> def.faceY
                else -> it
            }
        }
        // 方向键上移一点，旧默认 0.74 吸附到新的 0.68。
        val stickY = p.getFloat(PREF_STICK_Y, def.stickY)
            .let { if (abs(it - 0.74f) < 0.02f) def.stickY else it }
        return PadConfig(
            stick = p.getBoolean(PREF_DPAD, def.stick),
            face = p.getBoolean(PREF_FACE, def.face),
            shoulder = p.getBoolean(PREF_SHOULDER, def.shoulder),
            haptics = p.getBoolean(PREF_HAPTICS, def.haptics),
            stickX = stickX,
            stickY = stickY,
            faceX = faceX,
            faceY = faceY,
            shoulderY = p.getFloat(PREF_SHOULDER_Y, def.shoulderY),
            scale = p.getFloat(PREF_SCALE, def.scale),
            alpha = p.getFloat(PREF_ALPHA, def.alpha),
        )
    }

    /** 保存配置；游戏正在运行的话立刻重排，不用等下次启动。 */
    fun saveConfig(ctx: Context, cfg: PadConfig) {
        prefs(ctx).edit()
            .putBoolean(PREF_DPAD, cfg.stick)
            .putBoolean(PREF_FACE, cfg.face)
            .putBoolean(PREF_SHOULDER, cfg.shoulder)
            .putBoolean(PREF_HAPTICS, cfg.haptics)
            .putFloat(PREF_STICK_X, cfg.stickX)
            .putFloat(PREF_STICK_Y, cfg.stickY)
            .putFloat(PREF_FACE_X, cfg.faceX)
            .putFloat(PREF_FACE_Y, cfg.faceY)
            .putFloat(PREF_SHOULDER_Y, cfg.shoulderY)
            .putFloat(PREF_SCALE, cfg.scale)
            .putFloat(PREF_ALPHA, cfg.alpha)
            .apply()
        pushConfig(ctx)
    }

    private fun pushConfig(ctx: Context) {
        if (NxPad.gamePids(ctx).isNotEmpty()) NxPad.showPad(ctx, config(ctx))
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** 手柄的完整配置：显示哪些分组 + 每组摆在哪、多大、多透明。 */
data class PadConfig(
    val stick: Boolean = true,
    val face: Boolean = true,
    val shoulder: Boolean = true,
    val haptics: Boolean = true,
    /** 方向键中心，相对屏幕宽高的比例；默认贴左边、略偏上。 */
    val stickX: Float = 0.06f,
    val stickY: Float = 0.68f,
    /** ABXY 竖排中心，相对屏幕宽高的比例；默认贴右边、竖直居中。 */
    val faceX: Float = 0.97f,
    val faceY: Float = 0.57f,
    /** 肩键所在高度，相对屏幕高度的比例。 */
    val shoulderY: Float = 0.06f,
    val scale: Float = 1f,
    val alpha: Float = 1f,
) {
    val any: Boolean get() = stick || face || shoulder
}
