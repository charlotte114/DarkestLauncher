package moe.ddlauncher

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager

object WideScreen {
    private const val WANTED = "wide_wanted"
    private const val PENDING = "wide_pending"
    private const val PROFILE = "wide_profile"
    private const val HASHES = "wide_hashes"
    private const val ACTIVE = "resolution"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(ACTIVE, Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean(WANTED, false)

    @Synchronized
    fun select(ctx: Context, wide: Boolean) {
        PictureSnapshot.invalidateForScreen(ctx)
        prefs(ctx).edit().putBoolean(WANTED, wide).apply()
    }

    @Synchronized
    fun packReplaced(ctx: Context) {
        PictureSnapshot.invalidateForScreen(ctx)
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
        return maxOf(w, h) to minOf(w, h)
    }

    fun unavailableReason(ctx: Context, size: Pair<Int, Int>? = landscapeSize(ctx)): String? {
        val (w, h) = size ?: return "无法读取屏幕尺寸"
        if (!WideGeometry.supports(w, h)) return "当前屏幕为 $w × $h。此模式适用于宽于 16:9、比例不超过 2.4:1 的横屏。"
        val supported = runCatching {
            ctx.assets.open("wide-runtime").bufferedReader().use { it.readText() == "aspect-v2" }
        }.getOrDefault(false)
        return if (supported) null else "当前启动器没有配套的 2.2.1 宽屏运行时。"
    }

    @JvmStatic
    internal fun wideProfile(desired: WideGeometry): String =
        "v13:${GeometryKey.geometry(desired.displayW, desired.displayH, TextureReadLimit.STOCK)}:${desired.layerW}x${desired.layerH}"

    @Synchronized
    internal fun prepare(ctx: Context, textureMiB: Int, gameStopped: () -> Boolean) {
        PictureSnapshot.invalidateForScreen(ctx)
        val p = prefs(ctx)
        val restore = p.contains(ACTIVE) || p.contains(PENDING) || p.contains(PROFILE)
        val size = if (enabled(ctx)) landscapeSize(ctx) else null
        val desired = if (size != null && unavailableReason(ctx, size) == null) WideGeometry(size.first, size.second) else null
        if (desired == null && textureMiB == TextureReadLimit.STOCK && !restore) return
        check(gameStopped()) { "游戏进程还未退出，请稍后重试" }
        val layer = desired?.let { "${it.layerW}x${it.layerH}" }
        val wideProfile = desired?.let { wideProfile(it) }
        val profile = if (textureMiB == TextureReadLimit.STOCK) wideProfile else "${wideProfile ?: "normal"}:read=$textureMiB"
        val same = !p.contains(PENDING) && profile == p.getString(PROFILE, null) && layer == p.getString(ACTIVE, null)
        val known = p.getStringSet(HASHES, null).orEmpty()
        val wasWide = p.contains(ACTIVE) || known.any { !it.startsWith("exefs/main:") }
        val root = DataPack.dir(ctx)
        val patch = WidePatch.patchSnapshot(ctx.assets.open("widescreen.patch"))
        if (same && textureMiB == TextureReadLimit.STOCK && desired != null && layer != null && profile != null &&
            WidePatch.reuseVerified(root, patch, desired, known, profile, layer)) {
            try {
                if (FeaturePatch.verifyCurrent(root)) {
                    DdLog.i(ctx, "wide", "现有画面补丁已核验，不需要重复写入")
                    return
                }
            } finally { PictureSnapshot.finishUnchanged() }
        }
        FeaturePatch.detach(root)
        var failure: Throwable? = null
        try {
            val next = WidePatch.apply(root, WidePatch.patchStream(patch), desired, textureMiB, wasWide, known, same) {
                check(p.edit().putBoolean(PENDING, true).putStringSet(HASHES, it).commit()) { "无法记录画面切换状态" }
            }
            if (!same || p.contains(PENDING) || next != known) {
                val edit = p.edit().remove(PENDING)
                if (layer == null) edit.remove(ACTIVE) else edit.putString(ACTIVE, layer)
                if (profile == null) edit.remove(PROFILE).remove(HASHES)
                else edit.putString(PROFILE, profile).putStringSet(HASHES, next)
                check(edit.commit()) { "无法保存画面设置，请重试" }
            }
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            try { FeaturePatch.apply(root) }
            catch (t: Throwable) {
                if (failure != null) failure.addSuppressed(t) else throw t
            }
        }
    }
}
