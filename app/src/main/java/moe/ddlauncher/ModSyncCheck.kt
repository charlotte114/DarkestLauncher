package moe.ddlauncher

/**
 * 「每次打开启动器检查 MOD 是否同步」的执行器（纯 JVM 可测，不依赖 Android Context）。
 *
 * 规则：
 * - 检查范围：正式槽位 `0..2` 中已经建档（`persist.game.json` 存在）的槽位；期望状态直接取
 *   [slotStates]（与启动器 MOD 页开关显示完全同一套 [SlotMods.resolve] 结果）。
 * - 游戏进程未运行：逐槽调用 [ModOrderSync.write]。内容一致时它不写盘也不建 `.bak`；不一致时
 *   立即按目标 `{name=Title, source=mod_local_source}` 有序列表对齐并做写后读回校验，成功后清预设标记。
 * - 游戏进程仍在运行：**只读检查**（[ModOrderSync.isSynced]），绝不写运行中的存档；未同步的槽位
 *   记录到 [Report.issues] 提示用户退出游戏后会自动对齐。
 * - 无法自动对齐的情况（空/重复/超长 `<Title>`、结构损坏、写盘失败）全部进入 [Report.issues]，不静默。
 */
object ModSyncCheck {

    data class Report(
        val alreadySynced: List<Int> = emptyList(),
        val repaired: List<Int> = emptyList(),
        val issues: Map<Int, String> = emptyMap(),
    ) {
        val checkedCount: Int get() = alreadySynced.size + repaired.size + issues.size
        val allSynced: Boolean get() = issues.isEmpty()

        val summary: String
            get() = "打开同步检查：检查已建档 $checkedCount 槽，一致 ${alreadySynced.size}，" +
                "自动对齐 ${repaired.size}，未同步 ${issues.size}" +
                (if (issues.isNotEmpty()) "（${issues.entries.sortedBy { it.key }.joinToString("；") { "槽${it.key + 1}:${it.value}" }}）" else "")
    }

    fun runOnOpen(
        mods: List<ModInfo>,
        slotStates: Map<Int, SlotMods.State>,
        isGameRunning: () -> Boolean,
        onPresetCleared: (Int) -> Unit,
        hasSaveFile: (Int) -> Boolean = { SaveSlots.gameFile(it).isFile },
    ): Report {
        val already = ArrayList<Int>()
        val repaired = ArrayList<Int>()
        val issues = LinkedHashMap<Int, String>()
        val byId = mods.associateBy { it.id }

        for (slot in 0..2) {
            val st = slotStates[slot] ?: continue
            if (!hasSaveFile(slot)) continue // 尚未建档：预选已存在 slotPreset，建档后刷新再写

            val enabledMods = st.enabledIds.mapNotNull { byId[it] }
            val invalid = SlotMods.validateWritableMods(enabledMods)
            if (invalid != null) {
                issues[slot] = invalid
                continue
            }

            if (isGameRunning()) {
                when (val ok = ModOrderSync.isSynced(enabledMods, slot, st.missingNames)) {
                    true -> already.add(slot)
                    false -> issues[slot] = "游戏仍在运行，存档配置与启动器不一致（游戏退出后回到启动器会自动对齐）"
                    null -> issues[slot] = "游戏仍在运行，且存档文件暂时无法读取确认"
                }
                continue
            }

            // 先看当前 applied_ugcs 是否已与期望一致：一致就不动文件（也不改历史表 persistent_ugcs）
            if (ModOrderSync.isSynced(enabledMods, slot, st.missingNames) == true) {
                already.add(slot)
                runCatching { onPresetCleared(slot) }
                continue
            }
            val r = ModOrderSync.write(enabledMods, slot, st.missingNames)
            if (r.skipped.isEmpty()) {
                // write 自身带读回 name+source 校验；写后再确认一次当前表已同步
                if (ModOrderSync.isSynced(enabledMods, slot, st.missingNames) == true) {
                    repaired.add(slot)
                    runCatching { onPresetCleared(slot) }
                } else {
                    issues[slot] = "写盘后复核仍未一致"
                }
            } else {
                issues[slot] = r.reason ?: r.summary
            }
        }
        return Report(alreadySynced = already, repaired = repaired, issues = issues)
    }
}
