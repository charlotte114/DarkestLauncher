package moe.ddlauncher

import java.io.File

/**
 * 游戏存档槽位（`files/nx/save/profile_N`）。
 *
 * 游戏里每个正式存档位各有一份 `persist.game.json`，里面有自己独立的 `applied_ugcs_1_0`
 * （启用哪些 mod + 加载顺序）。启动器按槽位读取与写入，不再把一份配置刷到所有存档。
 */
object SaveSlots {

    /** 单元测试可替换存档根目录（与 [Game.alternateModsDir] 同一做法）；正常运行为 null。 */
    @Volatile var alternateRoot: File? = null

    /**
     * 一个存档槽位：编号 + 是否真的有已建立的存档。
     * [hasSave] 与游戏 `SaveSlot.hasSave` 对齐：看 `persist.game.json` 是否存在，
     * 而不是只看目录非空（空目录或残留文件不算一个已建好的存档）。
     */
    data class Slot(
        val index: Int,
        val dir: File,
        val hasSave: Boolean,
        /** 存档里记的 mod 数；读不出来就是 -1 */
        val modCount: Int,
        /** 最后一次修改时间 */
        val modified: Long,
        /** 从存档文件解析出的详情（名字、周数、地点、时长、英雄数、mod 列表等） */
        val meta: SaveMetaReader.SlotMeta = SaveMetaReader.SlotMeta(),
    ) {
        val name: String get() = "存档 ${index + 1}"
        fun path(): String = dir.name

        fun reloadConfig(): Slot {
            val file = File(dir, "persist.game.json")
            val exists = file.isFile
            val current = if (exists) SaveMetaReader.read(dir, previousProgress = meta.takeIf { hasSave })
                else SaveMetaReader.SlotMeta()
            return copy(
                hasSave = exists, meta = current,
                modified = maxOf(modified, file.lastModified()),
                modCount = if (current.config != null) current.modRefs.size else -1,
            )
        }
    }

    internal const val TEMP_SUFFIX = ".launcher-tmp"

    /** 引擎和启动器写入时的中间文件不能进入备份或还原目录。 */
    internal fun isTransientFile(name: String): Boolean =
        name.endsWith(".tmp") || name.endsWith(".old") || name.endsWith(TEMP_SUFFIX)

    /** 存档根目录 */
    fun root(): File = alternateRoot ?: Game.saveDir()

    fun slotDir(index: Int): File = File(root(), "profile_$index")

    private val PROFILE = Regex("profile_(\\d+)")

    /**
     * 列出槽位（原生注册 `profile_0..2` 三个正式位，`minCount` 默认 3）。
     * 未建档的槽位也会作为空槽占位项返回（`hasSave = false`），方便新建存档 / 导入存档时挑空位；
     * 主界面存档卡片只渲染 `hasSave == true` 的项（有一个渲染一个）。
     */
    fun list(minCount: Int = 3): List<Slot> {
        val dir = root()
        val found = HashMap<Int, Slot>()
        dir.listFiles().orEmpty().forEach { f ->
            if (!f.isDirectory) return@forEach
            val m = PROFILE.matchEntire(f.name) ?: return@forEach
            val index = m.groupValues[1].toIntOrNull() ?: return@forEach
            val files = f.listFiles().orEmpty().filter { it.isFile }
            val gameFile = File(f, "persist.game.json")
            val hasGame = gameFile.isFile
            val meta = runCatching { SaveMetaReader.read(f) }.getOrDefault(SaveMetaReader.SlotMeta())
            found[index] = Slot(
                index = index,
                dir = f,
                hasSave = hasGame,
                modCount = if (hasGame && meta.config != null) meta.modRefs.size else -1,
                modified = files.maxOfOrNull { it.lastModified() } ?: 0L,
                meta = meta,
            )
        }
        val max = maxOf(minCount - 1, found.keys.maxOrNull() ?: -1)
        return (0..max).map { i ->
            found[i] ?: Slot(
                index = i,
                dir = slotDir(i),
                hasSave = false,
                modCount = -1,
                modified = 0L,
            )
        }
    }

    /** 某个槽位的 persist.game.json */
    fun gameFile(index: Int): File = File(root(), "profile_$index/persist.game.json")
}
