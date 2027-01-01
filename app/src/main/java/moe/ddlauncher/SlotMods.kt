package moe.ddlauncher

/** 移植层本地 MOD 的固定 source；引擎按 (name, source) 精确匹配，name 取 project.xml <Title>。 */
const val MOD_LOCAL_SOURCE = "mod_local_source"

/** 存档 `applied_ugcs_1_0` 里的一条原始记录（保留 source，不再只留 name）。 */
data class ModRef(val name: String, val source: String)

/**
 * 单个存档的 MOD 启用集合与顺序计算（纯 Kotlin、无 Android / org.json 依赖，可直接跑 JVM 单测）。
 *
 * 规则（启动器是唯一 MOD 管理入口，无手动同步按钮）：
 *  - **已建档**（`persist.game.json` 存在）且没有未落盘的预设改动：以存档里的 `applied_ugcs`
 *    （`saveModRefs` / `saveModNames`）为该存档启用集合与加载顺序的显示来源；每次开关/拖动立即写回它。
 *  - **未建档**（新档还没建）或存在未落盘预设（[presetDirty]）：以启动器为该槽位预排的
 *    `savedEnabled` 为准，建好后写入它的 `persist.game.json`。
 *  - 每次打开/回前台/下拉自动检查各已建档正式槽位与显示期望是否同步并自动对齐；
 *    每次启动游戏前强制执行单槽或全正式槽同步。
 *  - 列表展示顺序：`enabledIds`（按加载优先级从高到低）排在前面，未启用的 mod 排在后面。
 */
object SlotMods {

    data class State(
        /** 此存档启用的 mod id，按加载顺序从高到低（键 `"0"` 优先级最高，与 `applied_ugcs` 一致） */
        val enabledIds: List<String>,
        /** 此存档 MOD 页的完整列表顺序：前段是 enabledIds，后段是未启用 mod */
        val orderIds: List<String>,
        /** 存档引用但本地找不到的条目。编辑已安装的 MOD 时仍需保留它们。 */
        val missingNames: List<String> = emptyList(),
    ) {
        fun isEnabled(modId: String): Boolean = enabledIds.contains(modId)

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

    /**
     * 只给 name 的旧调用入口：按本地存档规则精确匹配 `m.title`（不 trim、不用目录名/工坊 ID 兜底）。
     */
    fun mapNamesToIds(names: List<String>, mods: List<ModInfo>, missing: MutableList<String>? = null): List<String> =
        mapRefsToIds(names.map { ModRef(it, MOD_LOCAL_SOURCE) }, mods, missing)

    /**
     * 按引擎真实规则把存档条目映射回已安装 MOD：
     * - `source == mod_local_source`：只认**未 trim 的精确 `m.title`**（引擎 `strncmp` 逐字节比较），
     *   绝不把目录名 `id` / workshopId 或 `title.trim()` 混进同一个查找表；
     * - 非本地 source（如 PC 迁移档残留的 `Steam` + PublishedFileId）：只在**无歧义**时
     *   （唯一 workshopId 或唯一精确 Title）识别为待迁移项，随后写盘统一规范化；
     * - 同名 `<Title>` 的多个 MOD 由引擎匹配注册表第一个，这里按逻辑 `id` 固定选同一个，
     *   不受 `mods` 列表里物理可见性排序变化影响；同时写盘前会由 [validateWritableMods] 拦截重复启用。
     */
    fun mapRefsToIds(
        refs: List<ModRef>,
        mods: List<ModInfo>,
        missing: MutableList<String>? = null,
    ): List<String> {
        val stable = mods.sortedBy { it.id }
        val byExactTitle = HashMap<String, MutableList<ModInfo>>()
        val byWorkshop = HashMap<String, MutableList<ModInfo>>()
        for (m in stable) {
            if (m.title.isNotBlank()) byExactTitle.getOrPut(m.title) { ArrayList() }.add(m)
            if (m.workshopId.isNotBlank()) byWorkshop.getOrPut(m.workshopId) { ArrayList() }.add(m)
        }
        val localTitleToId = HashMap<String, String>()
        for ((title, list) in byExactTitle) localTitleToId[title] = list.first().id

        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (ref in refs) {
            val id: String? = if (ref.source == MOD_LOCAL_SOURCE) {
                localTitleToId[ref.name]
            } else {
                val wsList = byWorkshop[ref.name]
                val titleList = byExactTitle[ref.name]
                when {
                    wsList != null && wsList.size == 1 -> wsList.first().id
                    titleList != null && titleList.size == 1 -> titleList.first().id
                    else -> null
                }
            }
            if (id == null) missing?.add(ref.name) else if (seen.add(id)) out.add(id)
        }
        return out
    }

    /**
     * 写 `applied_ugcs_1_0` 前的强校验：
     * - `<Title>` 为空时引擎登记的是空串，不能拿目录名兜底（否则启动器内自洽、引擎永不匹配）；
     * - 本次要启用/可见的 MOD 里不能有重复 `<Title>`，否则引擎按名称只会命中其中一个。
     * 返回 null 表示可写；否则返回给用户的明确错误原因。
     */
    fun validateWritableMods(mods: List<ModInfo>): String? {
        val blanks = mods.filter { it.title.isBlank() }
        if (blanks.isNotEmpty()) {
            return "以下 MOD 的 project.xml 缺少有效 <Title>，引擎无法按名称匹配：" +
                blanks.take(5).joinToString("、") { it.id } + "（请补全 <Title>）"
        }
        // 引擎 char name[128] 用 strlcpy 最多存 127 字节；超长 Title 回写截断后启动器全串映射会对不上
        val tooLong = mods.filter { it.title.toByteArray(Charsets.UTF_8).size > 127 }
        if (tooLong.isNotEmpty()) {
            return "以下 MOD 的 <Title> 超过 127 字节（引擎 name[128] 上限），回写截断会导致错配：" +
                tooLong.take(3).joinToString("、") { "${it.id}（${it.title.toByteArray(Charsets.UTF_8).size} 字节）" } +
                "（请缩短 project.xml 的 <Title>）"
        }
        val dups = mods.groupBy { it.title }.filter { it.value.size > 1 }
        if (dups.isNotEmpty()) {
            val detail = dups.entries.take(3).joinToString("；") { (title, list) ->
                "\"$title\"（${list.joinToString("、") { it.id }}）"
            }
            return "多个 MOD 的 <Title> 相同，游戏按名称匹配无法区分：$detail" +
                "（请只保留一个启用，或修改各自 project.xml 的 <Title>）"
        }
        return null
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
        /** 带 source 的存档原始条目；不传时退回把 saveModNames 视为本地 source（兼容旧调用/测试）。 */
        saveModRefs: List<ModRef>? = null,
    ): State {
        val missing = mutableListOf<String>()
        val refs = saveModRefs ?: saveModNames.map { ModRef(it, MOD_LOCAL_SOURCE) }
        // 无论是否使用预设，都先算出存档里未安装/未识别的引用，保证写盘时 keepMissing 能保留它们
        val fromDisk = mapRefsToIds(refs, mods, missing)
        val allIds = mods.map { it.id }.distinct()
        val allSet = allIds.toSet()
        val enabled = when {
            savedEnabled != null && (presetDirty || !hasSave) ->
                savedEnabled.filter { it in allSet }.distinct()
            hasSave ->
                fromDisk
            else ->
                defaultNewEnabledIds.filter { it in allSet }.distinct()
        }
        return State(enabled, fullOrderFrom(allIds, savedOrder, enabled), missing.distinct())
    }

    /**
     * 启动前 MOD 同步计划（纯函数，供 launchGame 执行与单测核对）：
     * - 直达：目录只放开目标槽启用集合；已建档写目标槽并清预设，未建档标待写并由原生向量建档。
     * - 普通菜单启动：放开所有正式槽位启用集合的并集（含空槽预设），启动前把所有已建档正式槽位
     *   的 `applied_ugcs` 规范化写入（含 Steam 旧 source 迁移与脏预设落盘），未建档已配置预设标待写。
     */
    data class LaunchModPlan(
        val visibleIds: Set<String>,
        val diskWrites: List<TargetWrite>,
        val pendingAfterLaunch: Set<Int>,
    ) {
        data class TargetWrite(val slot: Int, val enabledIds: List<String>, val missingNames: List<String>)
    }

    fun planLaunchModSync(
        directSlot: Int?,
        existingIndices: Collection<Int>,
        slotMap: Map<Int, State>,
        configuredNewSlots: Collection<Int> = emptyList(),
    ): LaunchModPlan {
        val existing = existingIndices.filter { it in 0..2 }.toSet()
        if (directSlot != null) {
            val t = slotMap[directSlot] ?: return LaunchModPlan(emptySet(), emptyList(), emptySet())
            val write = if (directSlot in existing) {
                listOf(LaunchModPlan.TargetWrite(directSlot, t.enabledIds, t.missingNames))
            } else emptyList()
            val pending = if (directSlot in existing) emptySet() else setOf(directSlot)
            return LaunchModPlan(t.enabledIds.toSet(), write, pending)
        }
        val official = (0..2).toList()
        val visible = official.flatMap { slotMap[it]?.enabledIds.orEmpty() }.toSet()
        val writes = existing.sorted().map { i ->
            val t = slotMap.getValue(i)
            LaunchModPlan.TargetWrite(i, t.enabledIds, t.missingNames)
        }
        val pendingNew = official.filter { it !in existing && it in configuredNewSlots }.toSet()
        return LaunchModPlan(visible, writes, pendingNew)
    }

    /**
     * 未安装的条目保留原始条目（含原 name 和 source），重新安装后仍能按原位置匹配。
     * 已在 requested 里的名字或重复的旧条目不会重复插入。
     */
    internal fun <T> keepMissing(old: List<T>, requested: List<T>, missing: Set<String>, name: (T) -> String): List<T> {
        if (missing.isEmpty()) return requested
        val result = requested.toMutableList()
        val seen = HashSet<String>()
        for (item in requested) seen.add(name(item))
        old.forEachIndexed { index, item ->
            val n = name(item)
            if (n in missing && seen.add(n)) result.add(index.coerceAtMost(result.size), item)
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
