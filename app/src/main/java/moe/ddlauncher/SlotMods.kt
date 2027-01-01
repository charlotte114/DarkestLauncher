package moe.ddlauncher

const val MOD_LOCAL_SOURCE = "mod_local_source"

/** 引擎按原始名称和来源匹配。目录名仅用于启动器内部标识安装项。 */
data class ModRef(val name: String, val source: String)

/** 存档的 MOD 选择、排序和启动范围。所有计算只依赖本次扫描结果。 */
object SlotMods {
    data class State(
        val enabledIds: List<String>,
        val orderIds: List<String>,
        val missingRefs: List<ModRef> = emptyList(),
        /** 存档无法读取、匹配有歧义或预设不完整时仍可展示，但禁止自动提交。 */
        val issue: String? = null,
    ) {
        fun isEnabled(modId: String): Boolean = modId in enabledIds

        fun toggle(ids: Collection<String>, enable: Boolean): State {
            val installed = orderIds.toSet()
            val enabled = applyToggle(enabledIds, orderIds, ids.filter { it in installed }, enable)
            return copy(enabledIds = enabled, orderIds = fullOrderFrom(orderIds, orderIds, enabled))
        }

        fun reorder(visible: List<String>, reordered: List<String>): State {
            val merged = mergeReordered(orderIds, visible, reordered)
            val active = enabledIds.toSet()
            val enabled = merged.filter { it in active }
            return copy(enabledIds = enabled, orderIds = fullOrderFrom(orderIds, merged, enabled))
        }
    }

    /** 多个槽位共享同一份目录索引。目录是否隐藏只反映上次启动，不能用于消除同名歧义。 */
    class Library(mods: List<ModInfo>) {
        val byId = mods.associateBy { it.id }
        private val byTitle = mods.filter { it.title.isNotBlank() }.groupBy { it.title }
        private val byWorkshop = mods.filter { it.workshopId.isNotBlank() }.groupBy { it.workshopId }

        fun hasDuplicateTitle(mod: ModInfo) = byTitle[mod.title].orEmpty().size > 1

        fun selection(state: State): List<ModInfo> {
            state.issue?.let { error(it) }
            return state.enabledIds.map { id -> byId[id] ?: error("MOD 目录 $id 已变化，请刷新后重试。") }
        }

        fun resolve(slot: SaveSlots.Slot, groups: ModGroups.Snapshot): State {
            val state = resolve(
                slot.hasSave, slot.meta.modRefs, groups.slotOrderOf(slot.index),
                groups.slotEnabledOf(slot.index), slot.index in groups.slotPreset,
            )
            return if (slot.hasSave && slot.meta.config == null) {
                state.copy(issue = "无法完整读取存档配置，请检查存档格式、大小和读取权限。")
            } else state
        }

        fun resolveAll(slots: List<SaveSlots.Slot>, groups: ModGroups.Snapshot): Map<Int, State> =
            slots.associate { it.index to resolve(it, groups) }

        /** 已建档以存档为准。只有空槽草稿和已发起建档的待写预设采用启动器保存的选择。 */
        fun resolve(
            hasSave: Boolean,
            saveModRefs: List<ModRef>,
            savedOrder: List<String>,
            savedEnabled: List<String>?,
            presetDirty: Boolean,
            defaultNewEnabledIds: List<String> = emptyList(),
        ): State {
            val preferred = (savedEnabled ?: if (hasSave) emptyList() else defaultNewEnabledIds).toSet()
            val fromDisk = linkedSetOf<String>()
            val missing = linkedSetOf<ModRef>()
            var issue: String? = null
            for (ref in saveModRefs) {
                val candidates = candidates(ref)
                val match = candidates.singleOrNull() ?: candidates.singleOrNull { it.id in preferred }
                when {
                    match != null -> fromDisk.add(match.id)
                    candidates.isEmpty() -> missing.add(ref)
                    else -> issue = "存档中的「${ref.name}」匹配多个 MOD 目录（${candidates.joinToString("、") { it.id }}），请确认所需版本并移除重名项。"
                }
            }
            val enabled = if (presetDirty || !hasSave) {
                val absent = preferred - byId.keys
                if (presetDirty && savedEnabled == null) issue = "缺少待写预设的启用列表，请检查 MOD 配置。"
                if (absent.isNotEmpty()) issue = "预设中缺少 MOD 目录 ${absent.joinToString("、")}，请补装后刷新。"
                preferred.filter { it in byId }
            } else fromDisk.toList()
            return State(enabled, fullOrderFrom(byId.keys.toList(), savedOrder, enabled), missing.toList(), issue)
        }

        private fun candidates(ref: ModRef): List<ModInfo> {
            if (ref.source != MOD_LOCAL_SOURCE) {
                byWorkshop[ref.name]?.let { return it }
                // Steam 的数字 ID 不能落到同名的本地 MOD 上。
                if (ref.source == "Steam" && ref.name.all { it in '0'..'9' }) return emptyList()
            }
            return byTitle[ref.name].orEmpty()
        }
    }

    /** 写盘和设置目录可见性之前都要校验。引擎的 char name[128] 需要保留结尾 NUL。 */
    fun validateWritableMods(mods: List<ModInfo>): String? {
        val blanks = mods.filter { it.title.isBlank() }
        if (blanks.isNotEmpty()) {
            return "以下 MOD 的 project.xml 缺少有效 <Title>，请补全后重试：" + blanks.take(5).joinToString("、") { it.id }
        }
        val tooLong = mods.filter { it.title.toByteArray().size > 127 }
        if (tooLong.isNotEmpty()) {
            return "以下 MOD 的 <Title> 超过 127 字节，请缩短后重试：" + tooLong.take(3).joinToString("、") { it.id }
        }
        val dups = mods.groupBy { it.title }.filterValues { it.size > 1 }
        if (dups.isNotEmpty()) {
            val detail = dups.entries.take(3).joinToString("；") { (title, list) ->
                "\"$title\"（${list.joinToString("、") { it.id }}）"
            }
            return "多个 MOD 的 <Title> 相同，游戏按名称匹配无法区分：$detail（请只启用其中一个）"
        }
        return null
    }

    data class LaunchModPlan(
        val visibleIds: Set<String>,
        val diskWrites: List<Int>,
        val pendingAfterLaunch: Set<Int>,
    )

    /** 直达仅准备目标槽。菜单启动使用正式槽位的并集，已建档强制核对，空槽仅提交明确配置过的草稿。 */
    fun planLaunchModSync(
        directSlot: Int?,
        existingIndices: Collection<Int>,
        slotMap: Map<Int, State>,
        configuredNewSlots: Collection<Int> = emptyList(),
    ): LaunchModPlan {
        val targets = if (directSlot != null) listOf(directSlot) else (0..2).toList()
        val (existing, empty) = targets.partition { it in existingIndices }
        val pending = empty.filter { directSlot != null || it in configuredNewSlots }.toSet()
        for (slot in existing + pending) {
            slotMap.getValue(slot).issue?.let { error("存档 ${slot + 1}：$it") }
        }
        return LaunchModPlan(targets.flatMap { slotMap[it]?.enabledIds.orEmpty() }.toSet(), existing, pending)
    }

    /** 缺失条目按原位置插回。两个来源的同名引用可以同时存在。 */
    internal fun keepMissing(old: List<ModRef>, requested: List<ModRef>, missing: Collection<ModRef>): List<ModRef> {
        if (missing.isEmpty()) return requested
        val result = requested.toMutableList()
        val remaining = missing.toMutableSet().apply { removeAll(requested.toSet()) }
        old.forEachIndexed { index, ref ->
            if (remaining.remove(ref)) result.add(index.coerceAtMost(result.size), ref)
        }
        return result
    }

    /** 启用项排前，未启用项保持上一次的相对顺序，新安装项追加到最后。 */
    fun fullOrderFrom(allIds: List<String>, previousOrder: List<String>, enabledOrdered: List<String>): List<String> {
        val installed = allIds.toSet()
        return (enabledOrdered + previousOrder + allIds).filter { it in installed }.distinct()
    }

    fun applyToggle(
        enabledOrdered: List<String>,
        allOrderIds: List<String>,
        ids: Collection<String>,
        enable: Boolean,
    ): List<String> {
        val targets = ids.toSet()
        if (targets.isEmpty()) return enabledOrdered.distinct()
        if (!enable) return enabledOrdered.filterNot { it in targets }
        val out = LinkedHashSet<String>(enabledOrdered)
        for (id in allOrderIds) if (id in targets) out.add(id)
        out.addAll(ids)
        return out.toList()
    }

    /** 只重排筛选后可见的条目。拖动期间若列表已变化，忽略过期的排列。 */
    fun mergeReordered(fullOrder: List<String>, visibleIds: List<String>, reorderedVisible: List<String>): List<String> {
        val visibleSet = visibleIds.toSet()
        if (visibleSet.size != reorderedVisible.size || visibleSet != reorderedVisible.toSet() ||
            fullOrder.filter { it in visibleSet } != visibleIds) return fullOrder
        val queue = reorderedVisible.iterator()
        return fullOrder.map { if (it in visibleSet) queue.next() else it }
    }
}
