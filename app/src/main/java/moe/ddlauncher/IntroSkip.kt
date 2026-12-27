package moe.ddlauncher

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 开关沿用原偏好。启动前由 FeaturePatch 切换前端入口，不再替换视频、贴图或时长表。 */
object IntroSkip {
    private const val PREF_KEY = "skip_intro"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean(PREF_KEY, false)

    fun setEnabled(ctx: Context, enabled: Boolean): String? =
        if (prefs(ctx).edit().putBoolean(PREF_KEY, enabled).commit()) null else "无法保存开屏设置，请重试"

    // 旧版生成的 3503 字节黑片、黑色 DDS 和两版等长时长表的 SHA-256。
    private const val VIDEO = "ef7db8cdf1a686681a7fbb579e7935fd65eb527a1c0bc7c315ba4efcb247032e"
    private const val SPLASH = "35505ef1c59acf938fb84ad81cc2f1f557e7844331988e56671bb4be653dcbe4"

    private class Legacy(val path: String, val original: String, vararg val replacements: String)

    private val legacy = listOf(
        Legacy("romfs/video/house_of_ruin.mp4",
            "c4f6dab43a018d801159238af928d0825fadbd9a8a93ddedae49604af8793771", VIDEO),
        Legacy("romfs/video/old_road.mp4",
            "1b58a7ce88988bae7bf6ad3de66175798cdc40b31f5673cf79092fd921f550ad", VIDEO),
        Legacy("overlay_ru/video/house_of_ruin.mp4",
            "e4fa0f8ce2315d4a6f7fbd6a0a65564b83415092158b40e462cd129e08a6420a", VIDEO),
        Legacy("overlay_ru/video/old_road.mp4",
            "56ec78938881a702ffcc3efa9a87a310e8fb48f8aa9809c70b3612d6d948e925", VIDEO),
        Legacy("romfs/fe_flow/demo_splash.dds",
            "0d05348fa3d25783a8f9147a8d4d4e7817cccc073bbe13c2b45c87006bafac72", SPLASH),
        Legacy("romfs/fe_flow/fe_flow_splash_skippable_3.dds",
            "9aa33885e22d6eb505b6c6a1f787fda4608bf53258d83a0715dc64de646d02c9", SPLASH),
        Legacy("romfs/fe_flow/fe_flow.anim.darkest",
            "af8a515e728246fddaa6010dd16bd077a9cb358ae416013b54f890061ac711d3",
            "595499a5d255f7f1583b6e7bcb9a852f47743284a36b20b2f8b5d2b9022166a3",
            "3ffa9452c0d2ec5ec9cfd1a510caed1e618fb38b6a6475f9d9ed9333cf513cd9"),
        Legacy("overlay/fe_flow/fe_flow.anim.darkest",
            "9c0cb68cb3568741a8e8b135dca610db95e8c0742721f51d7bc4975472881834",
            "965cccb42372d9a4006a0e28580e66ec728b1bc2615f3e64f73f40186e27cce5",
            "b589969033d48834ba9a5523908086e80d5afb52d80a622867da5e2a0e8bf1bc"),
    )

    /** 只在游戏进程退出后恢复。不能用旧备份覆盖重新导入的数据包或玩家自定义资源。 */
    fun restoreLegacy(ctx: Context) {
        val count = restoreLegacy(DataPack.dir(ctx)) { DdLog.i(ctx, "introskip", it) }
        if (count > 0) DdLog.i(ctx, "introskip", "已恢复 $count 份原版开屏资源")
    }

    internal fun restoreLegacy(root: File, warn: (String) -> Unit): Int {
        var restored = 0
        for (item in legacy) {
            val backup = File(root, item.path + ".ddlauncher.orig")
            if (!backup.isFile) continue
            val target = File(root, item.path)
            try {
                // 旧版只写过一种 3503 字节的替换视频，长度不同的原片或自定义视频无需整段读取。
                if (item.path.endsWith(".mp4") && target.isFile && target.length() != 3503L) continue
                if (target.exists() && (!target.isFile || target.sha256Hex() !in item.replacements)) continue
                if (backup.sha256Hex() != item.original) {
                    warn("${item.path} 的备份与原版不符，保留现状")
                    continue
                }
                Files.move(backup.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                restored++
            } catch (e: java.io.IOException) {
                warn("未能还原 ${item.path}，下次启动重试：${e.message}")
            }
        }
        return restored
    }
}
