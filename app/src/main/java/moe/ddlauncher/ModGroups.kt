package moe.ddlauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 自定义分组（纯启动器侧的标签，游戏只认 mods 下的平铺目录，不改文件结构） */
data class ModGroup(val id: String, val name: String)

/**
 * 分组 / 组内顺序 / 下载目标组，以及**每个存档位自己的 MOD 启用与顺序配置**的存储。
 *
 * 数据写在 mods 目录下的隐藏文件 `.launcher-groups.json`：
 *  - 和 mod 放在一起，卸载重装启动器也不会丢（mods 目录在 Android/media 下）；
 *  - 点号开头 + 不是目录，ModRepo.scan() 和游戏都不会把它当 mod。
 * 写不进去（没给权限）时退回应用外部目录，读的时候两边都看。
 * 隐藏 MOD 目录用 `.darkest-disabled-` 前缀；启动器仍以不带该前缀的逻辑名存储分组/顺序。
 *
 * 每个存档位（`profile_N`）独立的配置：
 *  - `slotOrder`：该槽位列表 / 优先级的完整 mod 顺序（mod 逻辑名 `id`）；
 *  - `slotEnabled`：该槽位显式启用过的 mod id 列表（空列表也表示“显式全关”，所以键存在与否有意义）；
 *  - `slotPreset`：已发起建档、等待向新建存档写入 MOD 选择的槽位集合。
 *    空槽编辑只保存草稿。启动后确认写入成功才移除待写标记，此后以存档里的 `applied_ugcs` 为准。
 */
class ModGroups internal constructor(private val fallback: File) {
    constructor(context: Context) : this(File(context.getExternalFilesDir(null), "mod-groups.json"))

    data class Snapshot(
        val groups: List<ModGroup> = emptyList(),
        /** mod 目录名 → 组 id；没有键就是未分组 */
        val assign: Map<String, String> = emptyMap(),
        /** 组 id（未分组用空串）→ 组内顺序（mod 目录名） */
        val order: Map<String, List<String>> = emptyMap(),
        /** 上次在工坊里选的「下载到哪个组」 */
        val downloadTarget: String? = null,
        /** 存档槽位 → 这个槽位的完整 mod 顺序（含未启用项，用来决定列表显示顺序） */
        val slotOrder: Map<Int, List<String>> = emptyMap(),
        /** 存档槽位 → 显式启用（并有序）的 mod id 列表；键不存在 = 还没在启动器里为这档单独改过 */
        val slotEnabled: Map<Int, List<String>> = emptyMap(),
        /** 尚未写入已存在 `persist.game.json` 的预置槽位集合 */
        val slotPreset: Set<Int> = emptySet(),
        /** 存档槽位 → 用户显式配置的启用 DLC id 列表（未配置过的槽位键不存在） */
        val slotDlc: Map<Int, List<String>> = emptyMap(),
    ) {
        fun groupOf(modId: String): String = assign[modId].orEmpty()

        fun nameOf(groupId: String?): String =
            if (groupId.isNullOrEmpty()) UNGROUPED
            else groups.firstOrNull { it.id == groupId }?.name ?: UNGROUPED

        fun exists(groupId: String?): Boolean =
            groupId.isNullOrEmpty() || groups.any { it.id == groupId }

        /** 某个槽位存过的完整 mod 顺序；没排过就是空列表。 */
        fun slotOrderOf(slot: Int): List<String> = slotOrder[slot].orEmpty()

        fun slotEnabledOf(slot: Int): List<String>? = slotEnabled[slot]

        fun slotDlcOf(slot: Int): List<String>? = slotDlc[slot]
    }

    companion object {
        const val UNGROUPED = "未分组"
        private const val FILE_NAME = ".launcher-groups.json"
    }

    /** 只修改换入前的临时目录。备份没有分组时，备用配置也只能作为草稿恢复。 */
    internal fun prepareRestore(stage: File) {
        val file = File(stage, FILE_NAME)
        val source = file.takeIf { it.isFile } ?: fallback.takeIf { it.isFile } ?: return
        val json = JSONObject(source.readText())
        json.remove("slotPreset")
        file.writeText(json.toString())
        check(preferPrimary(file)) { "无法更新还原的 MOD 配置时间，已取消还原。" }
    }

    // 备用文件可能来自之前无权限的会话。主文件与备用文件同一时间时，load 优先选主文件。
    private fun preferPrimary(file: File): Boolean {
        if (!fallback.isFile || file.lastModified() >= fallback.lastModified()) return true
        return file.setLastModified(fallback.lastModified()) && file.lastModified() >= fallback.lastModified()
    }

    private fun primary(): File = File(Game.modsDir(), FILE_NAME)

    @Volatile
    private var cached: Snapshot? = null

    @Synchronized fun snapshot(): Snapshot = cached ?: load().also { cached = it }

    /** 禁用目录改名后，用原有逻辑名读取分组，不重写用户已保存的数据。 */
    private fun logicalId(id: String): String = id.removePrefix(ModRepo.DISABLED_PREFIX)

    /** 磁盘上可能被外部改过（比如用户清了 mods），强制重读 */
    @Synchronized fun invalidate() {
        cached = null
    }

    private fun readStringArrayMap(root: JSONObject, key: String): Map<Int, List<String>> {
        val json = root.optJSONObject(key) ?: return emptyMap()
        val out = HashMap<Int, List<String>>()
        for (k in json.keys()) {
            val slot = k.toIntOrNull() ?: continue
            val arr = json.optJSONArray(k) ?: continue
            val ids = ArrayList<String>()
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { ids.add(logicalId(it)) }
            }
            out[slot] = ids.distinct()
        }
        return out
    }

    private fun load(): Snapshot {
        val file = listOf(primary(), fallback).filter { it.isFile }.maxByOrNull { it.lastModified() } ?: return Snapshot()
        val text = runCatching { file.readText() }.getOrNull() ?: return Snapshot()
        return runCatching {
            val root = JSONObject(text)
            val groupsJson = root.optJSONArray("groups") ?: JSONArray()
            val groups = ArrayList<ModGroup>()
            for (i in 0 until groupsJson.length()) {
                val o = groupsJson.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val name = o.optString("name")
                if (id.isNotBlank() && name.isNotBlank()) groups.add(ModGroup(id, name))
            }
            val assignJson = root.optJSONObject("assign") ?: JSONObject()
            val assign = HashMap<String, String>()
            for (key in assignJson.keys()) {
                val v = assignJson.optString(key)
                val id = logicalId(key)
                if (v.isNotBlank() && groups.any { it.id == v }) assign[id] = v
            }
            val orderJson = root.optJSONObject("order") ?: JSONObject()
            val order = HashMap<String, List<String>>()
            for (key in orderJson.keys()) {
                val arr = orderJson.optJSONArray(key) ?: continue
                val ids = ArrayList<String>()
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { ids.add(logicalId(it)) }
                order[key] = ids
            }
            val slotOrder = HashMap(readStringArrayMap(root, "slotOrder"))
            // 兼容旧版：以前只有一个全局 loadOrder 数组，读到就当成槽位 0 的顺序
            if (slotOrder.isEmpty()) {
                val legacy = root.optJSONArray("loadOrder")
                if (legacy != null) {
                    val ids = ArrayList<String>()
                    for (i in 0 until legacy.length()) {
                        legacy.optString(i).takeIf { it.isNotBlank() }?.let { ids.add(logicalId(it)) }
                    }
                    if (ids.isNotEmpty()) slotOrder[0] = ids
                }
            }
            val slotEnabled = readStringArrayMap(root, "slotEnabled")
            val presetArr = root.optJSONArray("slotPreset")
            val slotPreset = HashSet<Int>()
            if (presetArr != null) {
                for (i in 0 until presetArr.length()) {
                    presetArr.optInt(i, -1).takeIf { it >= 0 }?.let { slotPreset.add(it) }
                }
            }
            val slotDlcRaw = readStringArrayMap(root, "slotDlc")
            val slotDlc = HashMap<Int, List<String>>()
            for ((slot, ids) in slotDlcRaw) slotDlc[slot] = GameDlc.sanitize(ids)
            val target = root.optString("download").takeIf { it.isNotBlank() }
            Snapshot(
                groups = groups,
                assign = assign,
                order = order,
                downloadTarget = target?.takeIf { id -> groups.any { it.id == id } },
                slotOrder = slotOrder,
                slotEnabled = slotEnabled,
                slotPreset = slotPreset,
                slotDlc = slotDlc,
            )
        }.getOrElse { Snapshot() }
    }

    private fun save(snap: Snapshot): Boolean {
        val json = JSONObject().apply {
            put("v", 3)
            put("groups", JSONArray().apply {
                snap.groups.forEach { g -> put(JSONObject().put("id", g.id).put("name", g.name)) }
            })
            put("assign", JSONObject().apply { snap.assign.forEach { (k, v) -> put(k, v) } })
            put("order", JSONObject().apply { snap.order.forEach { (k, v) -> put(k, JSONArray(v)) } })
            put("download", snap.downloadTarget ?: "")
            put("slotOrder", JSONObject().apply {
                snap.slotOrder.forEach { (slot, ids) -> put(slot.toString(), JSONArray(ids)) }
            })
            put("slotEnabled", JSONObject().apply {
                snap.slotEnabled.forEach { (slot, ids) -> put(slot.toString(), JSONArray(ids)) }
            })
            put("slotPreset", JSONArray().apply { snap.slotPreset.sorted().forEach { put(it) } })
            put("slotDlc", JSONObject().apply {
                snap.slotDlc.forEach { (slot, ids) -> put(slot.toString(), JSONArray(ids)) }
            })
        }.toString()
        val primary = primary()
        for (f in listOf(primary, fallback)) {
            val ok = runCatching {
                f.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
                val tmp = File(f.parentFile, f.name + ".tmp")
                try {
                    tmp.writeText(json)
                    if (f == primary) {
                        check(preferPrimary(tmp))
                    } else if (primary.isFile && tmp.lastModified() <= primary.lastModified()) {
                        // 外部存储 mtime 可能只有秒级精度。只有下次重读会选中备用文件才算成功。
                        check(tmp.setLastModified(primary.lastModified() + 1000L) && tmp.lastModified() > primary.lastModified())
                    }
                    check(tmp.renameTo(f))
                } finally {
                    tmp.delete()
                }
            }.isSuccess
            if (ok) {
                cached = snap
                return true
            }
        }
        return false
    }

    // ---------------- 分组与下载目标 ----------------

    @Synchronized fun createGroup(name: String): ModGroup? {
        val clean = name.trim().take(24)
        if (clean.isEmpty()) return null
        val snap = snapshot()
        if (snap.groups.any { it.name.equals(clean, ignoreCase = true) }) return null
        val group = ModGroup("g" + UUID.randomUUID().toString().take(8), clean)
        return group.takeIf { save(snap.copy(groups = snap.groups + group)) }
    }

    @Synchronized fun renameGroup(id: String, name: String): Boolean {
        val clean = name.trim().take(24)
        if (clean.isEmpty()) return false
        val snap = snapshot()
        if (!snap.groups.any { it.id == id }) return false
        if (snap.groups.any { it.id != id && it.name.equals(clean, ignoreCase = true) }) return false
        return save(snap.copy(groups = snap.groups.map { if (it.id == id) it.copy(name = clean) else it }))
    }

    /** 删组不删 mod：组里的 mod 回落到未分组 */
    @Synchronized fun deleteGroup(id: String) {
        val snap = snapshot()
        save(
            snap.copy(
                groups = snap.groups.filterNot { it.id == id },
                assign = snap.assign.filterValues { it != id },
                order = snap.order - id,
                downloadTarget = snap.downloadTarget?.takeIf { it != id },
            )
        )
    }

    @Synchronized fun moveGroups(from: Int, to: Int) {
        val snap = snapshot()
        if (from !in snap.groups.indices || to !in snap.groups.indices || from == to) return
        val list = snap.groups.toMutableList()
        list.add(to, list.removeAt(from))
        save(snap.copy(groups = list))
    }

    @Synchronized fun assign(modIds: Collection<String>, groupId: String?) {
        if (modIds.isEmpty()) return
        val target = groupId.orEmpty()
        val snap = snapshot()
        if (!snap.exists(target)) return
        val assign = HashMap(snap.assign)
        val order = HashMap(snap.order)
        for (id in modIds) {
            if (target.isEmpty()) assign.remove(id) else assign[id] = target
            // 从旧组的顺序表里摘掉，避免同一 id 出现在两个组
            order.keys.toList().forEach { key ->
                val list = order[key] ?: return@forEach
                if (key != target && list.contains(id)) order[key] = list - id
            }
            if (!order[target].orEmpty().contains(id)) {
                order[target] = order[target].orEmpty() + id
            }
        }
        save(snap.copy(assign = assign, order = order))
    }

    /** 组内标签顺序（只影响分组标签，不代表任何存档的加载优先级） */
    @Synchronized fun setOrder(groupId: String?, ids: List<String>) {
        val snap = snapshot()
        save(snap.copy(order = snap.order + (groupId.orEmpty() to ids)))
    }

    @Synchronized fun setDownloadTarget(groupId: String?) {
        val snap = snapshot()
        save(snap.copy(downloadTarget = groupId?.takeIf { snap.exists(it) && it.isNotEmpty() }))
    }

    // ---------------- 每个存档位独立的 MOD 顺序 / 启用集合 / 新建预设标记 ----------------

    fun setSlotMods(slot: Int, state: SlotMods.State, pending: Boolean): Boolean =
        setSlotMods(mapOf(slot to state), pending)

    /** 同一次编辑或启动只落盘一次，避免分批标记多个空槽。空的启用列表代表显式全关。 */
    @Synchronized fun setSlotMods(states: Map<Int, SlotMods.State>, pending: Boolean): Boolean {
        if (states.isEmpty()) return true
        val snap = snapshot()
        val next = snap.copy(
            slotOrder = snap.slotOrder + states.mapValues { it.value.orderIds },
            slotEnabled = snap.slotEnabled + states.mapValues { it.value.enabledIds },
            slotPreset = if (pending) snap.slotPreset + states.keys else snap.slotPreset - states.keys,
        )
        return next == snap || save(next)
    }

    /** 替换存档前先取消待写标记，避免旧预设在刷新时覆盖导入档。保留草稿中的选择。 */
    @Synchronized fun clearSlotPresets(slot: Int? = null): Boolean {
        val snap = snapshot()
        val next = if (slot == null) emptySet() else snap.slotPreset - slot
        return next == snap.slotPreset || save(snap.copy(slotPreset = next))
    }

    @Synchronized fun setSlotDlc(slot: Int, ids: List<String>): Boolean {
        val snap = snapshot()
        return save(snap.copy(slotDlc = snap.slotDlc + (slot to GameDlc.sanitize(ids))))
    }

    /** 清空某槽位的启动器 MOD / DLC 配置（用于删除该存档后恢复未配置状态）。 */
    @Synchronized fun clearSlotModConfig(slot: Int): Boolean {
        val snap = snapshot()
        val next = snap.copy(
            slotOrder = snap.slotOrder - slot, slotEnabled = snap.slotEnabled - slot,
            slotPreset = snap.slotPreset - slot, slotDlc = snap.slotDlc - slot,
        )
        return next == snap || save(next)
    }
}
