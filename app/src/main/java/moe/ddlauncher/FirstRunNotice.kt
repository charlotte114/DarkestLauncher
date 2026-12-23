package moe.ddlauncher

import android.content.Context

/**
 * 首次安装后的「本软件免费」提醒。
 *
 * 每个安装只提醒一次：用户点确认后，记下这次安装的 firstInstallTime。
 * 覆盖升级不会改变 firstInstallTime，所以以后升级不会再弹；
 * 卸载重装（或换一台手机安装）会得到新的 firstInstallTime，会重新提醒。
 */
object FirstRunNotice {
    private const val PREFS = "first_run_notice"
    private const val KEY_ACK = "ack"
    private const val KEY_INSTALL_TIME = "install_time"

    private fun installTime(ctx: Context): Long = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).firstInstallTime
    }.getOrDefault(0L)

    fun shouldShow(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.getBoolean(KEY_ACK, false)) return true
        val saved = p.getLong(KEY_INSTALL_TIME, 0L)
        val now = installTime(ctx)
        return saved > 0L && now > 0L && saved != now
    }

    fun markShown(ctx: Context) {
        val now = installTime(ctx)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ACK, true)
            .putLong(KEY_INSTALL_TIME, now)
            .apply()
        DdLog.i(ctx, "app", "首次安装免费提醒已确认 installTime=$now")
    }
}
