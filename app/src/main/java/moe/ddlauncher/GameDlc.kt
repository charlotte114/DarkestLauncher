package moe.ddlauncher

/**
 * 当前游戏版本（Switch 移植 2.2.x）的 DLC 开关与难度模式目录（数据与官方简体中文术语均取自本体）。
 *
 * DLC 默认项与引擎空槽 `SaveSlot.dlc` 向量一致（9 项，默认全开，`source = "dlc"`）。
 * 难度表来自引擎全局模式表（`[B+0xb1a8d050]`，结构体步长 `0x548`）：
 * - `required_dlc` 位于 `mode+0x280`（name）/`+0x300`（source），为空则任何存档可选；
 * - 仅 `bloodmoon`（官方中文「血月」）要求 `{name: "crimson_court", source: "dlc"}`，即必须启用猩红庭院；
 * - 顺序与官方 `menu_priority` 一致（radiant 0、base 1、new_game_plus 2、bloodmoon 3）。
 */
object GameDlc {

    data class Item(val id: String, val label: String, val subLabel: String)

    data class ModeItem(
        val id: String,
        val label: String,
        val subLabel: String,
        val requiredDlc: String?,
    )

    val ALL: List<Item> = listOf(
        Item("color_of_madness", "疯狂之色", "Color of Madness"),
        Item("crimson_court", "猩红庭院", "Crimson Court"),
        Item("districts", "区域系统", "Districts"),
        Item("flagellant", "苦修者", "Flagellant"),
        Item("duelist", "决斗家", "Duelist"),
        Item("fires_edge", "浴火之锋", "The Fire's Edge"),
        Item("runaway", "逃离者", "Runaway"),
        Item("musketeer", "火枪手", "Musketeer"),
        Item("shieldbreaker", "破盾者", "Shieldbreaker"),
    )

    val ALL_IDS: List<String> = ALL.map { it.id }
    val DEFAULT_IDS: List<String> = ALL_IDS

    fun isValid(id: String): Boolean = id in ALL_IDS

    fun requiredBy(mode: String): String? = MODES.firstOrNull { it.id == mode }?.requiredDlc

    /** 以串行队列里上一次操作的结果为准。已有战役的难度不可更改，保留它依赖的 DLC。 */
    fun selection(ids: Collection<String>, existingMode: String? = null): List<String> {
        val required = existingMode?.let(::requiredBy)
        return ALL_IDS.filter { it in ids || it == required }
    }

    fun toggle(current: List<String>, id: String, enable: Boolean, existingMode: String? = null): List<String> =
        selection(if (enable) current + id else current - id, existingMode)

    /** 过滤无效项、去重；保持 [ids] 给定顺序。 */
    fun sanitize(ids: Collection<String>): List<String> {
        val valid = ALL_IDS.toSet()
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (id in ids) {
            if (id in valid && seen.add(id)) out.add(id)
        }
        return out
    }

    fun labelOf(id: String): String = ALL.firstOrNull { it.id == id }?.label ?: id

    const val DEFAULT_NAME = "Darkest"
    const val DEFAULT_MODE = "base"

    /** 官方难度表（与引擎 `menu_priority` 顺序一致；中文名取自本体 `schinese.loc2`） */
    val MODES: List<ModeItem> = listOf(
        ModeItem("radiant", "明耀", "Radiant", null),
        ModeItem("base", "极暗", "Darkest", null),
        ModeItem("new_game_plus", "新游戏+", "New Game+", null),
        ModeItem("bloodmoon", "血月", "Bloodmoon", "crimson_court"),
    )

    /** 根据当前勾选的 DLC 返回可用难度列表（只有启用了猩红庭院才会出现「血月」）。 */
    fun availableModes(dlcIds: Collection<String>): List<ModeItem> {
        val set = dlcIds.toSet()
        return MODES.filter { it.requiredDlc == null || it.requiredDlc in set }
    }

    /** 若 [mode] 因当前勾选 DLC 而不可用，自动回退到默认难度 [DEFAULT_MODE]（极暗）。 */
    fun sanitizeModeForDlc(mode: String, dlcIds: Collection<String>): String =
        if (availableModes(dlcIds).any { it.id == mode }) mode else DEFAULT_MODE

    fun sanitizeMode(mode: String): String = sanitizeModeForDlc(mode, DEFAULT_IDS)
}
