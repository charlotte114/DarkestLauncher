package moe.ddlauncher

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** 统一协调回前台、手动编辑和启动前的槽位同步。文件读写和格式校验由 [ModOrderSync] 完成。 */
class ModSyncCheck(private val groups: ModGroups, private val isGameRunning: () -> Boolean) {
    data class Scan(
        val mods: List<ModInfo>,
        val slots: List<SaveSlots.Slot>,
        val states: Map<Int, SlotMods.State>,
        val groups: ModGroups.Snapshot,
        val repaired: List<Int>,
        val issues: Map<Int, String>,
    ) {
        val summary: String get() = "打开同步检查：自动对齐 ${repaired.size}，未同步 ${issues.size} $issues"
    }

    private val refreshLock = Mutex()

    /** 等待旧进程结束后再读取存档。超时后这一轮保持只读，即使扫描中途进程退出也不升级为写入。 */
    suspend fun runOnOpen(
        exitGraceMillis: Long = 3000L,
        scanMods: (readOnly: Boolean) -> List<ModInfo>,
    ): Scan = refreshLock.withLock {
        val readOnly = withTimeoutOrNull(exitGraceMillis) {
            while (isGameRunning()) delay(100L)
        } == null
        val mods = scanMods(readOnly)
        val library = SlotMods.Library(mods)
        groups.invalidate()
        val before = groups.snapshot()
        val slots = SaveSlots.list()
        val states = library.resolveAll(slots, before)
        val repaired = mutableListOf<Int>()
        val issues = linkedMapOf<Int, String>()
        for (slot in slots) {
            currentCoroutineContext().ensureActive()
            if (!slot.hasSave || slot.index !in 0..2) continue
            val state = states.getValue(slot.index)
            try {
                val enabled = library.selection(state)
                val synced = ModOrderSync.isSynced(enabled, checkNotNull(slot.meta.config), state.missingRefs)
                // 普通一致槽位一次扫描就够。清预设之前仍需重新核对文件版本。
                if (synced && slot.index !in before.slotPreset) continue
                if (readOnly || isGameRunning()) {
                    if (!synced) issues[slot.index] = "游戏仍在运行，请退出游戏后刷新以同步 MOD。"
                    continue
                }
                val result = writeSlot(slot, state, library, rememberSelection = false)
                if (result.changed) repaired.add(slot.index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                issues[slot.index] = e.message ?: "同步失败，请刷新后重试。"
            }
        }
        val after = groups.snapshot()
        // 预设清除失败前存档可能已写入。只重读受影响槽的配置，保留大文件中的进度统计。
        val latest = slots.map { slot ->
            if (slot.index in repaired || slot.index in issues) slot.reloadConfig() else slot
        }
        val resolved = if (after == before && latest == slots) states else library.resolveAll(latest, after)
        Scan(mods, latest, resolved, after, repaired, issues)
    }

    /** 空槽编辑只存草稿。启动建档是唯一能新增待写标记的操作。 */
    fun saveEdit(
        slot: SaveSlots.Slot,
        state: SlotMods.State,
        library: SlotMods.Library,
        markCustomOrder: Boolean = false,
    ): ModOrderSync.Result? {
        if (slot.hasSave) return writeSlot(slot, state, library, rememberSelection = true, markCustomOrder = markCustomOrder)
        check(!isGameRunning()) { "请先退出游戏再修改存档。" }
        check(!SaveSlots.gameFile(slot.index).exists()) { "存档已变化，请刷新后重试。" }
        state.issue?.let { error(it) }
        check(groups.setSlotMods(slot.index, state, pending = false, markCustomOrder = markCustomOrder)) { "无法保存 MOD 预设和列表顺序。" }
        return null
    }

    private fun writeSlot(
        slot: SaveSlots.Slot, state: SlotMods.State, library: SlotMods.Library, rememberSelection: Boolean,
        markCustomOrder: Boolean = false,
    ): ModOrderSync.Result {
        check(!isGameRunning()) { "请先退出游戏再修改存档。" }
        val enabled = library.selection(state)
        val version = checkNotNull(slot.meta.config) { "无法确认存档配置，请刷新后重试。" }.version
        val index = slot.index
        val snap = groups.snapshot()
        val result = ModOrderSync.write(enabled, index, state.missingRefs, version) {
            // 通过版本和编码校验后、丢失 Steam ID 之前，先保存能从同名 Title 反查到原目录的选择。
            if (enabled.any(library::hasDuplicateTitle) && snap.slotEnabledOf(index) != state.enabledIds) {
                check(groups.setSlotMods(index, state, pending = index in snap.slotPreset, markCustomOrder = markCustomOrder)) { "无法记录同名 MOD 的目录选择。" }
            }
        }
        check(result.success) { result.summary }
        if (rememberSelection) {
            check(groups.setSlotMods(index, state, pending = false, markCustomOrder = markCustomOrder)) { "无法保存 MOD 配置。" }
        } else if (index in snap.slotPreset) {
            check(groups.clearSlotPresets(index)) { "MOD 已核对，但无法清除待写预设，请检查存储权限后刷新。" }
        }
        return result
    }

    /** 目录变更与预转换完成后，再校验一次实际可见的集合及其 Title，然后提交本次启动计划。 */
    fun prepareLaunch(
        plan: SlotMods.LaunchModPlan, slots: List<SaveSlots.Slot>, states: Map<Int, SlotMods.State>,
        before: SlotMods.Library, mods: List<ModInfo>,
    ) {
        check(!isGameRunning()) { "游戏仍在运行，请先退出游戏。" }
        val library = SlotMods.Library(mods)
        val visible = mods.filter { it.enabled }
        check(visible.map { it.id }.toSet() == plan.visibleIds && visible.all { it.title == before.byId[it.id]?.title }) {
            "MOD 目录或标题已变化，请刷新后重试。"
        }
        SlotMods.validateWritableMods(visible)?.let { error(it) }
        for (index in plan.diskWrites) {
            writeSlot(slots.first { it.index == index }, states.getValue(index), library, rememberSelection = true)
        }
        val pending = plan.pendingAfterLaunch.associateWith { index ->
            check(!SaveSlots.gameFile(index).exists()) { "存档 ${index + 1} 已存在，请刷新后重试。" }
            states.getValue(index)
        }
        check(groups.setSlotMods(pending, pending = true)) { "无法保存 MOD 预设。" }
    }
}
