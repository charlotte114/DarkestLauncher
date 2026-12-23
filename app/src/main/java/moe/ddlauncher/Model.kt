package moe.ddlauncher

import android.os.Environment
import java.io.File

/**
 * 这个 APK 是 Switch 版 romfs + 自制移植层（ru.darkest.port）。
 * 实测出来的关键路径全部集中在这里。
 */
object Game {
    const val PKG = "com.darkestdungeon.launcher"
    const val saveBackups = "DarkestSaves"
    const val modBackups = "DarkestMods"
    const val LAUNCH_ACTIVITY = "ru.darkest.port.NxActivity"

    /** mod 目录：公开可写，第三方 App 拿到「所有文件访问」即可读写。测试时可指定临时目录。 */
    @Volatile var alternateModsDir: File? = null

    fun modsDir(): File = alternateModsDir
        ?: File(Environment.getExternalStorageDirectory(), "Android/media/$PKG/mods")

    /** 移植层的转换指纹：每个已转换的 mod 在这里留一个文件 */
    fun switchMarks(): File = File(modsDir(), ".port-switch")

    /** 转换前原始文件的备份 */
    fun nxOriginals(): File = File(modsDir(), ".port-nx-original")

    /** 存档目录（应用私有区，第三方 App 读不到，仅用于展示路径） */
    fun saveDir(): File =
        File(Environment.getExternalStorageDirectory(), "Android/data/$PKG/files/nx/save")

    /** 游戏实际会扫描的游戏数据子目录，用于判断「这个文件夹像不像一个 mod」 */
    val DATA_DIRS = listOf(
        "heroes", "monsters", "dungeons", "campaign", "panels", "localization",
        "trinkets", "inventory", "scripts", "shared", "curios", "loot", "props",
        "effects", "fx", "modes", "raid", "audio", "video", "upgrades", "maps",
        "colours", "fe_flow", "fonts", "loading_screen", "game_over", "overlays",
        "scrolls", "shaders", "raid_results", "activity_log", "dlc", "cursors",
        "user_information", "pin"
    )
}

data class ModInfo(
    val dir: File,
    val title: String,
    val version: String,
    val workshopId: String,
    val language: String,
    val tags: List<String>,
    val description: String,
    val iconFile: File?,
    val enabled: Boolean,
    val prepared: Boolean,
    val fileCount: Int,
    val sizeBytes: Long,
    val modified: Long,
    val notes: List<String>,
    val customName: String = "",
    /** 目录对运行时隐藏时保留用户原来的目录名；不含目录物理前缀。 */
    val logicalName: String = dir.name,
) {
    val id: String get() = logicalName
    val originalName: String get() = title.trim().ifBlank { logicalName }
    val displayName: String get() = customName.trim().ifBlank { originalName }
    val hasCustomName: Boolean get() = customName.trim().isNotBlank() && customName.trim() != originalName

    /** 游戏按 project.xml 的 <Title> 登记 mod（见 ModOrderSync），缺 Title 时退回目录名。 */
    val titleKey: String get() = title.trim().ifBlank { logicalName }
}

data class GameInfo(
    val installed: Boolean = false,
    val version: String? = null,
)

/**
 * 只记录同一相对路径下内容不同的数据文件，供玩家查看当前存档的加载顺序。
 * 两个 MOD 可能有意修改同一份数据。仅凭文件名或字节差异无法推断两者能否一起运行。
 */
data class DataOverride(
    val path: String,
    val mods: List<String>,
    // 目录名才是唯一 ID。两个 MOD 同名、修改别名、切换存档位时都不能丢掉真实归属。
    val ids: List<String>,
)

data class ImportProgress(
    val total: Int,
    val done: Int,
    val current: String,
)

data class ImportOutcome(
    val name: String,
    val ok: Boolean,
    val detail: String,
)
