package moe.ddlauncher

import java.io.File

/**
 * 游戏存档槽位（`files/nx/save/profile_N`）。
 *
 * 游戏里能建几个存档位，每个位子各有一份 `persist.game.json`，里面有自己独立的
 * `applied_ugcs_1_0`（启用哪些 mod + 加载顺序）。所以**顺序是每个存档一份的**，
 * 不是全局一份 —— 在 1 号存档排好的顺序，2 号存档看不到，反过来也一样。
 *
 * 启动器这边跟着按槽位存：每个 `profile_N` 有自己的顺序（[ModGroups] 里存），
 * 同步时只写当前选中的那个槽位，不再像以前那样一份顺序刷所有存档。
 */
object SaveSlots {

    /** 一个存档槽位：编号 + 是否真的有存档文件 */
    data class Slot(
        val index: Int,
        val dir: File,
        /** 这个槽位里已经有 persist 文件（= 游戏里建过这个存档） */
        val hasSave: Boolean,
        /** 存档里记的 mod 数；读不出来就是 -1 */
        val modCount: Int,
        /** 最后一次修改时间，用来排序 / 显示 */
        val modified: Long,
    ) {
        val name: String get() = "存档 ${index + 1}"
        fun path(): String = dir.name
    }

    /** 存档根目录 */
    fun root(): File = Game.saveDir()

    private val PROFILE = Regex("profile_(\\d+)")

    /**
     * 列出所有槽位。游戏最多三个（profile_0..2），但这里以磁盘为准：
     * 有目录就算，没建过的也补到 [minCount] 个，方便用户先排顺序再进游戏建存档。
     */
    fun list(minCount: Int = 3): List<Slot> {
        val dir = root()
        val found = HashMap<Int, Slot>()
        dir.listFiles().orEmpty().forEach { f ->
            if (!f.isDirectory) return@forEach
            val m = PROFILE.matchEntire(f.name) ?: return@forEach
            val index = m.groupValues[1].toIntOrNull() ?: return@forEach
            val files = f.listFiles().orEmpty().filter { it.isFile }
            val game = File(f, "persist.game.json")
            val mods = if (game.isFile) {
                runCatching { BinarySave.appliedOrder(game.readBytes())?.size }.getOrNull()
            } else {
                null
            }
            found[index] = Slot(
                index = index,
                dir = f,
                hasSave = files.isNotEmpty(),
                modCount = mods ?: -1,
                modified = files.maxOfOrNull { it.lastModified() } ?: 0L,
            )
        }
        // 没建过的槽位也列出来（不然只能排「已经存在的存档」的顺序）
        val max = maxOf(minCount - 1, found.keys.maxOrNull() ?: -1)
        return (0..max).map { i ->
            found[i] ?: Slot(
                index = i,
                dir = File(dir, "profile_$i"),
                hasSave = false,
                modCount = -1,
                modified = 0L,
            )
        }
    }

    /** 某个槽位的 persist.game.json */
    fun gameFile(index: Int): File = File(root(), "profile_$index/persist.game.json")
}
