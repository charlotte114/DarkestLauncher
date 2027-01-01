package moe.ddlauncher

import org.json.JSONObject
import java.io.File

/**
 * 把**某个存档自己的**启用 MOD 有序列表写进该槽位的 `persist.game.json`。
 *
 * 游戏（包括这个 Switch 移植版）的 mod 启用与加载优先级是**每个存档单独一份**，存在：
 *
 * ```
 * base_root.applied_ugcs_1_0 = { "0": {name, source}, "1": {...}, ... }
 * ```
 *
 * 键 `"0"` 优先级最高，往后依次降低；[write] 的 [orderedEnabled] 参数只放这个存档启用的 mod，
 * 列表第 1 个写到 `"0"`，未启用的 mod 不写进这张表（别的存档不受影响）。
 * `base_root.persistent_ugcs.applied_ugcs_1_0` 只是「曾经启用过」的历史记录，
 * 这里只往尾部补新条目，不重排。
 *
 * 这是启动器内部的持久化写入器：在开关/拖动后、每次打开/回前台的同步检查、以及每次启动游戏前的
 * 强制同步中自动调用。内容已一致时不写盘；需要写入时先校验可写性（非空且不重复、不超过 127 字节的
 * 名称，对应 project.xml Title），写入后立刻读回核对完整 name+source 顺序。
 *
 * name/source 必须和引擎扫 `mods/` 时登记的完全一致：移植层对每个 mod 目录固定登记
 * `mod_local_source`，name 取 project.xml 的 `<Title>`（main NSO 0x8bd988-0x8bd9b0：
 * Title 从 +0xee0 拷到 +0x620，source 直接写 `mod_local_source`）。存档里如果还留着
 * PC/旧版的 PublishedFileId + `Steam` 写法，引擎按 name+source 匹配不上，那个 mod
 * 等于没启用，排序自然也看不出来。
 *
 * 写法：先整份解析、重建、比对；有变化才写，并留一份 `persist.game.json.bak`。
 * 空档可能省略根级启用列表。只在识别出战役根对象后添加，绝不把历史列表当作当前列表。
 */
object ModOrderSync {

    private const val APPLIED = "applied_ugcs_1_0"
    private const val PERSISTENT = "persistent_ugcs"
    private val LOCAL_SOURCE = MOD_LOCAL_SOURCE
    private const val LOCAL_SOURCE_DLC = "dlc"

    data class Result(
        /** 这次针对的存档槽位（0 基） */
        val slot: Int = 0,
        val saves: Int = 0,
        val changed: Int = 0,
        val mods: Int = 0,
        /** 这个槽位还没有 persist.game.json（跟「结构不认识」不是一回事） */
        val noSaveYet: Boolean = false,
        val skipped: List<String> = emptyList(),
        val notes: List<String> = emptyList(),
        val kind: String = "MOD",
        /** 写入被拒绝或失败的具体原因（成功/未变化时为 null） */
        val reason: String? = null,
    ) {
        val summary: String
            get() = when {
                noSaveYet -> "存档 ${slot + 1} 尚未建档（$kind 配置已记录）"
                saves == 0 -> "存档 ${slot + 1} 不存在"
                changed == 0 && skipped.isNotEmpty() ->
                    "存档 ${slot + 1} 的 $kind 配置未写入" + (reason?.let { "：$it" } ?: "（结构无法识别）")
                changed == 0 -> "存档 ${slot + 1} 的 $kind 配置已一致（$mods 个）"
                else -> "已写入存档 ${slot + 1} 的 $kind 配置（$mods 个）"
            }
    }

    /**
     * 把 [orderedEnabled]（此存档启用的 MOD，按优先级从高到低）写进**这一个**槽位的 `applied_ugcs`。
     * 别的存档文件一律不碰。即使 [orderedEnabled] 为空也会把启用表清空。
     * name 严格写 project.xml <Title>，source 写 `mod_local_source`；空 Title 或重复 Title 明确拒绝。
     */
    @Synchronized
    fun write(orderedEnabled: List<ModInfo>, slot: Int, missingNames: List<String> = emptyList()): Result {
        val file = SaveSlots.gameFile(slot)
        if (!file.isFile) {
            return Result(
                slot = slot,
                mods = orderedEnabled.size,
                noSaveYet = true,
                skipped = listOf(file.absolutePath),
            )
        }

        val invalid = SlotMods.validateWritableMods(orderedEnabled)
        if (invalid != null) {
            return Result(
                slot = slot, saves = 1, mods = orderedEnabled.size,
                skipped = listOf(file.absolutePath), notes = listOf(invalid), reason = invalid,
            )
        }

        val notes = ArrayList<String>()
        val r = syncOne(file, orderedEnabled, notes, missingNames.toSet())
        val reason = failureReason(notes, r)
        return Result(
            slot = slot,
            saves = 1,
            changed = if (r == true) 1 else 0,
            mods = orderedEnabled.size,
            skipped = if (r == null) listOf(file.absolutePath) else emptyList(),
            notes = notes,
            reason = reason,
        )
    }

    /**
     * 只读检查某槽位 `applied_ugcs_1_0` 当前内容是否已经与目标启用列表（name+source+顺序）一致。
     * 不写任何文件；返回 null 表示文件不存在或结构损坏无法确认。与 [write] 的不写入判定口径一致。
     */
    @Synchronized
    fun isSynced(orderedEnabled: List<ModInfo>, slot: Int, missingNames: List<String> = emptyList()): Boolean? {
        if (SlotMods.validateWritableMods(orderedEnabled) != null) return false
        val file = SaveSlots.gameFile(slot)
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val missing = missingNames.toSet()
        if (bytes.size >= 0x40 && le32(bytes, 0) == BinarySave.MAGIC) {
            val refs = BinarySave.appliedRefs(bytes)
            if (refs == null && BinarySave.hasListNode(bytes, APPLIED)) return null // 节点在但解析失败
            val actual = refs.orEmpty()
            val wants = orderedEnabled.map { ModRef(it.title, LOCAL_SOURCE) }
            val expected = SlotMods.keepMissing(actual, wants, missing) { it.name }
            return actual == expected
        }
        val text = runCatching { String(bytes, Charsets.UTF_8).removePrefix("\uFEFF") }.getOrNull() ?: return null
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val base = locateBaseObject(root) ?: return null
        val obj = base.optJSONObject(APPLIED)
        val actual = jsonRefs(obj)
        val wants = orderedEnabled.map { ModRef(it.title, LOCAL_SOURCE) }
        val expected = SlotMods.keepMissing(actual, wants, missing) { it.name }
        return (obj == null && expected.isEmpty()) || sameRefs(obj, expected)
    }

    /**
     * 把 [dlcIds]（启用的 DLC id 列表）写进指定槽位 `persist.game.json` 的根 `dlc` 键（`source = "dlc"`），
     * 只改这一个存档，不动 MOD 启用列表。支持 b101 二进制和明文 JSON 两种存档。
     */
    @Synchronized
    fun writeDlc(dlcIds: List<String>, slot: Int): Result {
        val clean = GameDlc.sanitize(dlcIds)
        val file = SaveSlots.gameFile(slot)
        if (!file.isFile) {
            return Result(
                slot = slot, mods = clean.size, noSaveYet = true,
                skipped = listOf(file.absolutePath), kind = "DLC",
            )
        }
        val notes = ArrayList<String>()
        val r = writeDlcOne(file, clean, notes)
        return Result(
            slot = slot, saves = 1, changed = if (r == true) 1 else 0, mods = clean.size,
            skipped = if (r == null) listOf(file.absolutePath) else emptyList(),
            notes = notes, kind = "DLC", reason = failureReason(notes, r),
        )
    }

    private fun failureReason(notes: List<String>, result: Boolean?): String? {
        if (result != null) return null
        return notes.firstOrNull {
            it.contains("失败") || it.contains("不合法") || it.contains("找不到") ||
                it.contains("无法") || it.contains("不一致") || it.contains("读不了") ||
                it.contains("解析") || it.contains("越界") || it.contains("异常") ||
                it.contains("不是 UTF-8")
        } ?: notes.lastOrNull()
    }

    private fun writeDlcOne(file: File, ids: List<String>, notes: MutableList<String>): Boolean? {
        val bytes = runCatching { file.readBytes() }.getOrElse {
            notes.add("$file 读不了：${it.message}")
            return null
        }
        if (bytes.size >= 0x40 && le32(bytes, 0) == BinarySave.MAGIC) {
            return when (val o = BinarySave.setDlc(bytes, ids, notes)) {
                is BinarySave.Outcome.Changed -> {
                    val expected = ids.map { ModRef(it, LOCAL_SOURCE_DLC) }
                    if (!writeBytes(file, o.bytes, notes)) return null
                    val back = BinarySave.listRefs(file.readBytes(), "dlc")
                    if (back == expected) true else {
                        notes.add("$file DLC 写回后读回校验不一致：${back?.map { it.name }}")
                        null
                    }
                }
                is BinarySave.Outcome.Unchanged -> false
                is BinarySave.Outcome.Unsupported -> null
            }
        }
        var text = runCatching { String(bytes, Charsets.UTF_8) }.getOrElse { return null }
        if (text.startsWith('\uFEFF')) text = text.removePrefix("\uFEFF")
        val root = runCatching { JSONObject(text) }.getOrElse {
            notes.add("$file JSON 解析失败：${it.message}")
            return null
        }
        val base = locateBaseObject(root) ?: run {
            notes.add("$file 里找不到存档根对象")
            return null
        }
        val expected = ids.map { ModRef(it, LOCAL_SOURCE_DLC) }
        val cur = base.optJSONObject("dlc")
        if ((cur == null && expected.isEmpty()) || sameRefs(cur, expected)) return false
        base.put("dlc", jsonFromRefs(expected))
        if (!writeBytes(file, root.toString(2).toByteArray(), notes)) return null
        val back = runCatching {
            val t = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
            jsonRefs(locateBaseObject(JSONObject(t))?.optJSONObject("dlc"))
        }.getOrNull()
        notes.add("DLC 写回后读到 ${back?.size} 项：${back?.take(6)?.map { it.name }}")
        return if (back == expected) true else {
            notes.add("$file DLC 写回后读回校验不一致")
            null
        }
    }

    /** true=改了，false=本来就一致，null=结构不认识没动 */
    private fun syncOne(file: File, ordered: List<ModInfo>, notes: MutableList<String>, missingNames: Set<String>): Boolean? {
        val bytes = runCatching { file.readBytes() }.getOrElse {
            notes.add("$file 读不了：${it.message}")
            return null
        }
        notes.add("$file ${bytes.size} 字节，开头 ${bytes.take(8).joinToString(" ") { b -> "%02x".format(b) }}")
        if (bytes.size >= 0x40 && le32(bytes, 0) == BinarySave.MAGIC) {
            notes.add("$file 是引擎二进制存档，目标 ${ordered.size} 个")
            val readOrder = BinarySave.appliedOrder(bytes)
            if (readOrder != null) notes.add("写入前磁盘顺序 ${readOrder.size} 个：${readOrder.take(6)}")
            // 不再因为读坏标记回滚整份旧 .bak（会把周数/进度/dlc 等其它字段退回远古版本）；
            // 只重建 applied_ugcs 子树，结构无法解析则明确返回失败。
            val oldRefs = BinarySave.appliedRefs(bytes).orEmpty()
            val wants = ordered.map { ModRef(it.title, LOCAL_SOURCE) }
            val expected = SlotMods.keepMissing(oldRefs, wants, missingNames) { it.name }
            return when (val o = BinarySave.setApplied(bytes, wants, notes, missingNames)) {
                is BinarySave.Outcome.Changed -> {
                    if (!writeBytes(file, o.bytes, notes)) return null
                    val back = BinarySave.appliedRefs(file.readBytes())
                    if (back == expected) {
                        notes.add("写回后读到的启用列表 ${back.size} 个（name+source 校验通过）")
                        true
                    } else {
                        notes.add("$file 写回后读回校验不一致：读回 ${back?.size} 项，期望 ${expected.size} 项")
                        null
                    }
                }
                is BinarySave.Outcome.Unchanged -> false
                is BinarySave.Outcome.Unsupported -> null
            }
        }
        var text = runCatching { String(bytes, Charsets.UTF_8) }.getOrElse {
            notes.add("$file 不是 UTF-8：${it.message}")
            return null
        }
        if (text.startsWith('\uFEFF')) {
            text = text.removePrefix("\uFEFF")
            notes.add("$file 有 UTF-8 BOM，已去掉")
        }
        val root = runCatching { JSONObject(text) }.getOrElse {
            notes.add("$file JSON 解析失败：${it.message}")
            dumpForDebug(file, notes)
            return null
        }
        notes.add("顶层 keys=${root.keys().asSequence().toList()}")
        // 0 MOD 档可能省略 applied_ugcs_1_0 键；找到所属对象（base_root）后按需新建
        val base = locateBaseObject(root)
        if (base == null) {
            notes.add("$file 里找不到存档根对象 / $APPLIED")
            dumpShape(root, notes)
            return null
        }
        val appliedObj = base.optJSONObject(APPLIED)
        val previous = jsonRefs(appliedObj)
        if (appliedObj != null) notes.add("存档原启用列表 ${previous.size} 个：${previous.take(6).map { it.name }}")

        val requested = ordered.map { ModRef(it.title, LOCAL_SOURCE) }
        val expected = SlotMods.keepMissing(previous, requested, missingNames) { it.name }
        notes.add("要写入的启用列表 ${expected.size} 个：${expected.take(6).map { it.name }}")
        if ((appliedObj == null && expected.isEmpty()) || sameRefs(appliedObj, expected)) return false

        base.put(APPLIED, jsonFromRefs(expected))
        // 新启用的 mod 追加进历史表，保持游戏自己的记录习惯
        val persistent = base.optJSONObject(PERSISTENT)?.optJSONObject(APPLIED)
        if (persistent != null) {
            var index = (persistent.keys().asSequence().mapNotNull { it.toIntOrNull() }.maxOrNull() ?: -1) + 1
            val persistentNames = HashSet<String>()
            for (key in persistent.keys()) {
                persistent.optJSONObject(key)?.optString("name")?.let { persistentNames.add(it) }
            }
            for (entry in requested) {
                if (persistentNames.add(entry.name)) {
                    persistent.put(
                        (index++).toString(),
                        JSONObject().put("name", entry.name).put("source", entry.source),
                    )
                }
            }
        }

        if (!writeBytes(file, root.toString(2).toByteArray(), notes)) return null

        // 写完立刻读回来，同时确认 name、source 与顺序都与期望一致
        val back = runCatching {
            val t = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
            jsonRefs(locateBaseObject(JSONObject(t))?.optJSONObject(APPLIED))
        }.getOrNull()
        notes.add("写回后读到的顺序 ${back?.size} 个：${back?.take(6)?.map { it.name }}")
        return if (back == expected) true else {
            notes.add("$file 写回后读回校验不一致")
            null
        }
    }

    /** 与 SaveMetaReader 共用相同的根层级。没有启用列表时也不能误用 persistent_ugcs 下的历史记录。 */
    private fun locateBaseObject(root: JSONObject): JSONObject? {
        val base = root.optJSONObject("base_root") ?: root
        return base.takeIf {
            it.has("game_mode") || it.has("profile_options") || it.has("estatename") ||
                it.has(PERSISTENT) || it.optJSONObject(APPLIED) != null || it.optJSONObject("dlc") != null
        }
    }

    /** 与引擎/读档器一致按数字键顺序枚举（兼容外部工具产生的稀疏键，数字键按数值升序）。 */
    private fun sortedKeys(o: JSONObject): List<String> =
        o.keys().asSequence().toList().sortedWith { a, b ->
            val ia = a.toIntOrNull()
            val ib = b.toIntOrNull()
            when {
                ia != null && ib != null -> ia.compareTo(ib)
                ia != null -> -1
                ib != null -> 1
                else -> a.compareTo(b)
            }
        }

    private fun jsonRefs(o: JSONObject?): List<ModRef> {
        if (o == null) return emptyList()
        return sortedKeys(o).mapNotNull { k ->
            val e = o.optJSONObject(k) ?: return@mapNotNull null
            val name = e.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ModRef(name, e.optString("source", ""))
        }
    }

    private fun jsonFromRefs(refs: List<ModRef>): JSONObject {
        val out = JSONObject()
        refs.forEachIndexed { index, ref ->
            out.put(index.toString(), JSONObject().put("name", ref.name).put("source", ref.source))
        }
        return out
    }

    private fun sameRefs(o: JSONObject?, expected: List<ModRef>): Boolean =
        o != null && o.length() == expected.size && jsonRefs(o) == expected

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xff) or
            ((b[o + 1].toInt() and 0xff) shl 8) or
            ((b[o + 2].toInt() and 0xff) shl 16) or
            ((b[o + 3].toInt() and 0xff) shl 24)

    private fun writeBytes(file: File, bytes: ByteArray, notes: MutableList<String>): Boolean {
        val backup = File(file.parentFile, file.name + ".bak")
        // 只保留第一次写入前的原件，别让后续写入把可恢复的备份覆盖掉
        // 临时文件不能用引擎事务协议占用的 `.tmp` 后缀（避免与引擎崩溃恢复/提交逻辑冲突）
        val tmp = File(file.parentFile, file.name + ".launcher-tmp")
        val ok = runCatching {
            if (!backup.exists()) file.copyTo(backup, overwrite = false)
            tmp.writeBytes(bytes)
            // 同目录重命名失败时不再直接截断原件重写。
            check(tmp.renameTo(file)) { "无法替换存档文件" }
            true
        }.getOrElse {
            if (tmp.isFile) runCatching { tmp.delete() }
            notes.add("$file 写回失败：${it.message}")
            false
        }
        if (ok) notes.add("$file 已写入新顺序")
        return ok
    }

    /** 结构对不上时把顶层类型打进日志，别再靠猜 */
    private fun dumpShape(o: JSONObject, notes: MutableList<String>) {
        notes.add(
            "顶层类型=" + o.keys().asSequence()
                .map { k -> "$k:${o.opt(k)?.javaClass?.simpleName}" }
                .toList(),
        )
    }

    /** 存档不是明文 JSON 时，复制一份到 files/ 下方便 adb 拉出来分析 */
    private fun dumpForDebug(file: File, notes: MutableList<String>) {
        runCatching {
            val files = file.parentFile?.parentFile?.parentFile?.parentFile ?: return
            val out = File(files, "persist.dump.bin")
            file.copyTo(out, overwrite = true)
            notes.add("已复制一份到 ${out.absolutePath}")
        }.onFailure { notes.add("复制失败：${it.message}") }
    }

}
