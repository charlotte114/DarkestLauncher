package moe.ddlauncher

/**
 * 单个存档的 MOD 启用集合与顺序计算（纯 Kotlin、无 Android / org.json 依赖，可直接跑 JVM 单测）。
 *
 * 规则（启动器是唯一 MOD 管理入口，不再有手动「同步」动作）：
 *  - **已建档**（`persist.game.json` 存在）且没有未落盘的预设改动：以存档里的 `applied_ugcs`
 *    （即 [saveModNames]）为该存档启用集合与加载顺序的真相；用户在此存档 MOD 页每次开关/拖动都会立即写回它。
 *  - **未建档**（新档还没建）或存在未落盘预设（[presetDirty]）：以启动器为该槽位预排的
 *    [savedEnabled] 为准，建好后写入它的 `persist.game.json`。
 *  - 已有存档的列表展示顺序：`enabledIds`（按加载优先级从高到低）排在前面，未启用的 mod 排在后面。
 *  - **新建存档**（传入 [defaultNewOrderIds] 即 MOD 库分组顺序时）：`orderIds` 默认就是 MOD 库的
 *    「分组顺序 → 组内顺序 → 未分组最后」，开关 MOD 不会把已启用项抽到列表最前，
 *    启用列表 `enabledIds` 默认也跟随这个顺序，方便建档后按分组顺序加载。
 */
object SlotMods {

    data class State(
        /** 此存档启用的 mod id，按加载顺序从高到低（键 `"0"` 优先级最高，与 `applied_ugcs` 一致） */
        val enabledIds: List<String>,
        /** 此存档 MOD 页的完整列表顺序：已有存档前段是 enabledIds；新档默认是 MOD 库分组顺序 */
        val orderIds: List<String>,
        /** 存档引用但本地找不到的条目。编辑已安装的 MOD 时仍需保留它们。 */
        val missingNames: List<String> = emptyList(),
        /** 新档分组顺序模式：开关保持 `orderIds` 稳定，`enabledIds` 按 `orderIds` 顺序排列 */
        val groupOrdered: Boolean = false,
    ) {
        fun isEnabled(modId: String): Boolean = enabledIds.contains(modId)

        fun toggle(ids: Collection<String>, enable: Boolean): State {
            val installed = orderIds.toSet()
            val enabled = applyToggle(enabledIds, orderIds, ids.filter { it in installed }, enable)
            if (groupOrdered) {
                val enabledSet = enabled.toSet()
                return copy(enabledIds = orderIds.filter { it in enabledSet }, orderIds = orderIds)
            }
            return copy(enabledIds = enabled, orderIds = fullOrderFrom(orderIds, orderIds, enabled))
        }

        fun reorder(visible: List<String>, reordered: List<String>): State {
            val merged = mergeReordered(orderIds, visible, reordered)
            val active = enabledIds.toSet()
            val enabled = merged.filter { it in active }
            return if (groupOrdered) copy(enabledIds = enabled, orderIds = merged)
            else copy(enabledIds = enabled, orderIds = fullOrderFrom(orderIds, merged, enabled))
        }
    }

    /** 把存档文件里记录的 `name`（`applied_ugcs`）映射回已安装 mod 的逻辑 id（保持存档里的顺序）。 */
    fun mapNamesToIds(names: List<String>, mods: List<ModInfo>, missing: MutableList<String>? = null): List<String> {
        val lookup = HashMap<String, String>()
        for (m in mods) {
            val keys = sequenceOf(m.title, m.title.trim(), m.titleKey, m.id, m.workshopId)
            for (k in keys) {
                if (!k.isNullOrBlank() && !lookup.containsKey(k)) lookup[k] = m.id
            }
        }
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (n in names) {
            val id = lookup[n] ?: lookup[n.trim()]
            if (id == null) missing?.add(n) else if (seen.add(id)) out.add(id)
        }
        return out
    }

    fun resolve(
        mods: List<ModInfo>,
        hasSave: Boolean,
        saveModNames: List<String>,
        savedOrder: List<String>,
        savedEnabled: List<String>?,
        presetDirty: Boolean,
        // 目录可见性反映上次启动的存档，不能作为新档默认值。
        defaultNewEnabledIds: List<String> = emptyList(),
        /** MOD 库的分组展平顺序（组间按分组顺序，组内按组内顺序，未分组最后）；新档默认按它排列。 */
        defaultNewOrderIds: List<String> = emptyList(),
        /** 新档是否被用户用「排序」手动调过顺序；false 时始终跟随 [defaultNewOrderIds]（只保留启用选择） */
        newSaveManualOrder: Boolean = false,
    ): State {
        val missing = mutableListOf<String>()
        val allIds = mods.map { it.id }.distinct()
        val allSet = allIds.toSet()
        val useGroupOrder = !hasSave && defaultNewOrderIds.isNotEmpty()
        val baseAllIds = if (useGroupOrder) {
            val preferred = defaultNewOrderIds.filter { it in allSet }.distinct()
            preferred + allIds.filterNot { it in preferred.toSet() }
        } else allIds
        val enabled = when {
            savedEnabled != null && (presetDirty || !hasSave) ->
                savedEnabled.filter { it in allSet }.distinct()
            hasSave ->
                mapNamesToIds(saveModNames, mods, missing)
            else ->
                defaultNewEnabledIds.filter { it in allSet }.distinct()
        }
        val orderIds = when {
            !useGroupOrder -> fullOrderFrom(allIds, savedOrder, enabled)
            !newSaveManualOrder -> baseAllIds
            else -> {
                // 用户在该新档的「排序」模式里手动排过：保留相对顺序，新装进来的 mod 补进列表
                val prev = savedOrder.filter { it in allSet }.distinct()
                if (prev.isEmpty()) baseAllIds
                else prev + baseAllIds.filterNot { it in prev.toSet() }
            }
        }
        val finalEnabled = if (useGroupOrder) {
            val enabledSet = enabled.toSet()
            orderIds.filter { it in enabledSet }
        } else enabled
        return State(finalEnabled, orderIds, missing, groupOrdered = useGroupOrder)
    }

    /** 未安装的条目保留原始 name 和 source，重新安装后仍能按原位置匹配。 */
    internal fun <T> keepMissing(old: List<T>, requested: List<T>, missing: Set<String>, name: (T) -> String): List<T> {
        if (missing.isEmpty()) return requested
        val result = requested.toMutableList()
        old.forEachIndexed { index, item ->
            if (name(item) in missing) result.add(index.coerceAtMost(result.size), item)
        }
        return result
    }

    /** 启用项按 [enabledOrdered] 排前；未启用项保持 [previousOrder] 中的相对顺序（没排过的按 [allIds] 顺序补齐）。 */
    fun fullOrderFrom(allIds: List<String>, previousOrder: List<String>, enabledOrdered: List<String>): List<String> {
        val allSet = allIds.toSet()
        val enabled = enabledOrdered.filter { it in allSet }.distinct()
        val enabledSet = enabled.toSet()
        val out = ArrayList<String>(allIds.size)
        val seen = HashSet<String>()
        for (id in enabled) if (seen.add(id)) out.add(id)
        for (id in previousOrder) {
            if (id in allSet && id !in enabledSet && seen.add(id)) out.add(id)
        }
        for (id in allIds) {
            if (id !in enabledSet && seen.add(id)) out.add(id)
        }
        return out
    }

    /**
     * 开关（单个 / 批量共用）计算新的启用列表。
     * 新开启的 mod 追加到末尾（优先级最低一档），保持已有启用项的相对顺序；关闭的从列表移除。
     */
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
        // 先按现有整体顺序补开启项（批量开关一组时顺序稳定），再补传入但未在 allOrderIds 里的
        for (id in allOrderIds) if (id in targets) out.add(id)
        for (id in ids) out.add(id)
        return out.toList()
    }

    /**
     * 把「过滤后可见子集」里的新顺序合并回完整顺序，不扰动被搜索/分组过滤隐藏的项的相对位置。
     */
    fun mergeReordered(fullOrder: List<String>, visibleIds: List<String>, reorderedVisible: List<String>): List<String> {
        val visibleSet = visibleIds.toSet()
        // 拖动期间若库或筛选结果已变化，过期的排列不能覆盖新顺序。
        if (visibleSet.size != reorderedVisible.size || visibleSet != reorderedVisible.toSet() ||
            fullOrder.filter { it in visibleSet } != visibleIds) return fullOrder
        val queue = reorderedVisible.iterator()
        return fullOrder.map { if (it in visibleSet) queue.next() else it }
    }
}
