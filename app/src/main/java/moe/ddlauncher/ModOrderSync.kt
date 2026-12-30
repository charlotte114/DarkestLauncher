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
 * 这只是启动器内部的持久化写入器：调用方在开关/拖动后或启动前自动调用，
 * 不向玩家暴露「同步」按钮、同步进度或同步结果弹窗。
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
    private const val LOCAL_SOURCE = "mod_local_source"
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
    ) {
        val summary: String
            get() = when {
                noSaveYet -> "存档 ${slot + 1} 尚未建档（$kind 配置已记录）"
                saves == 0 -> "存档 ${slot + 1} 不存在"
                changed == 0 && skipped.size >= saves -> "存档 ${slot + 1} 结构无法识别，未改动"
                changed == 0 -> "存档 ${slot + 1} 的 $kind 配置已一致（$mods 个）"
                else -> "已写入存档 ${slot + 1} 的 $kind 配置（$mods 个）"
            }
    }

    /**
     * 把 [orderedEnabled]（此存档启用的 MOD，按优先级从高到低）写进**这一个**槽位的 `applied_ugcs`。
     * 别的存档文件一律不碰。即使 [orderedEnabled] 为空也会把启用表清空。
     */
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

        val notes = ArrayList<String>()
        val r = syncOne(file, orderedEnabled, notes, missingNames.toSet())
        return Result(
            slot = slot,
            saves = 1,
            changed = if (r == true) 1 else 0,
            mods = orderedEnabled.size,
            skipped = if (r == null) listOf(file.absolutePath) else emptyList(),
            notes = notes,
        )
    }

    /**
     * 把 [dlcIds]（启用的 DLC id 列表）写进指定槽位 `persist.game.json` 的根 `dlc` 键（`source = "dlc"`），
     * 只改这一个存档，不动 MOD 启用列表。支持 b101 二进制和明文 JSON 两种存档。
     */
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
            notes = notes, kind = "DLC",
        )
    }

    private fun writeDlcOne(file: File, ids: List<String>, notes: MutableList<String>): Boolean? {
        val bytes = runCatching { file.readBytes() }.getOrElse {
            notes.add("$file 读不了：${it.message}")
            return null
        }
        if (bytes.size >= 0x40 && le32(bytes, 0) == BinarySave.MAGIC) {
            return when (val o = BinarySave.setDlc(bytes, ids, notes)) {
                is BinarySave.Outcome.Changed -> writeBytes(file, o.bytes, notes).takeIf { it }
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
        val base = locateBaseObject(root) ?: return null
        val next = JSONObject()
        ids.forEachIndexed { i, id ->
            next.put(i.toString(), JSONObject().put("name", id).put("source", LOCAL_SOURCE_DLC))
        }
        val cur = base.optJSONObject("dlc")
        if (cur?.let { sameOrder(it, next) } ?: ids.isEmpty()) return false
        base.put("dlc", next)
        if (!writeBytes(file, root.toString(2).toByteArray(), notes)) return null
        val back = runCatching {
            val t = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
            locateBaseObject(JSONObject(t))?.optJSONObject("dlc")?.let(::namesOf)
        }.getOrNull()
        notes.add("DLC 写回后读到 ${back?.size} 项：${back?.take(6)}")
        return if (back == ids) true else null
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
            // 旧版按 4 字节对齐写坏过存档：值读不出来时先用 .bak 还原，再重新同步
            var data = bytes
            val backup = File(file.parentFile, file.name + ".bak")
            val readOrder = BinarySave.appliedOrder(data)
            if (readOrder != null) notes.add("写入前磁盘顺序 ${readOrder.size} 个：${readOrder.take(6)}")
            val backupBytes = if (backup.isFile) runCatching { backup.readBytes() }.getOrNull() else null
            val backupOrder = backupBytes?.let { BinarySave.appliedOrder(it) }
            if (backupBytes != null && backupOrder != null) {
                notes.add("备份 ${backupBytes.size} 字节，${backupOrder.size} 个 mod")
            }
            val broken = readOrder != null && readOrder.isNotEmpty() && readOrder.all { it == "?" } // 旧版坏备份保护
            // 注意：不能因为「当前启用项比备份少」就回滚，用户主动关闭 mod 也会变少。
            // 只有启用列表明显读坏（全是 ?）时才认为需要拿备份救整份存档。
            if (backupBytes != null && backupOrder != null && broken &&
                backupBytes.size >= 0x40 && le32(backupBytes, 0) == BinarySave.MAGIC
            ) {
                data = backupBytes
                notes.add("$file 的值读不出来，已用 .bak 还原后再同步")
            }
            val wants = ordered.map {
                BinarySave.Want(it.title.takeIf { title -> title.isNotBlank() }, candidateNames(it))
            }
            return when (val o = BinarySave.setApplied(data, wants, notes, missingNames)) {
                is BinarySave.Outcome.Changed -> {
                    val ok = writeBytes(file, o.bytes, notes)
                    if (ok) {
                        val back = runCatching { BinarySave.appliedOrder(file.readBytes()) }.getOrNull()
                        notes.add("写回后读到的启用列表 ${back?.size} 个：${back?.take(6)}")
                    }
                    ok.takeIf { it }
                }
                is BinarySave.Outcome.Unchanged -> if (data !== bytes) writeBytes(file, data, notes).takeIf { it } else false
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
        val hadApplied = base.optJSONObject(APPLIED) != null
        val applied = base.optJSONObject(APPLIED) ?: JSONObject()
        val diskOrder = if (hadApplied) namesOf(applied) else emptyList()
        notes.add("存档原启用列表 ${diskOrder.size} 个：${diskOrder.take(6)}")

        val previous = applied.keys().asSequence().sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }
            .mapNotNull { applied.optJSONObject(it) }.toList()
        val requested = ordered.map { it.title.ifBlank { it.id } }.distinct().map {
            JSONObject().put("name", it).put("source", LOCAL_SOURCE)
        }
        val next = JSONObject()
        SlotMods.keepMissing(previous, requested, missingNames) { it.optString("name") }
            .forEachIndexed { index, entry -> next.put(index.toString(), entry) }

        notes.add("要写入的启用列表 ${next.length()} 个：${namesOf(next).take(6)}")
        if (sameOrder(applied, next)) return false

        base.put(APPLIED, next)
        // 新启用的 mod 追加进历史表，保持游戏自己的记录习惯
        val persistent = base.optJSONObject(PERSISTENT)?.optJSONObject(APPLIED)
        if (persistent != null) {
            var index = (persistent.keys().asSequence().mapNotNull { it.toIntOrNull() }.maxOrNull() ?: -1) + 1
            for (entry in requested) {
                val name = entry.getString("name")
                var exists = false
                for (key in persistent.keys()) {
                    if (persistent.optJSONObject(key)?.optString("name") == name) { exists = true; break }
                }
                if (!exists) persistent.put((index++).toString(), entry)
            }
        }

        if (!writeBytes(file, root.toString(2).toByteArray(), notes)) return null

        // 写完立刻读回来，确认落盘的就是我们排的顺序
        val back = runCatching {
            val t = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
            locateBaseObject(JSONObject(t))?.optJSONObject(APPLIED)?.let(::namesOf)
        }.getOrNull()
        notes.add("写回后读到的顺序 ${back?.size} 个：${back?.take(6)}")
        return if (back == namesOf(next)) true else null
    }

    /** 与 SaveMetaReader 共用相同的根层级。没有启用列表时也不能误用 persistent_ugcs 下的历史记录。 */
    private fun locateBaseObject(root: JSONObject): JSONObject? {
        val base = root.optJSONObject("base_root") ?: root
        return base.takeIf {
            it.has("game_mode") || it.has("profile_options") || it.has("estatename") ||
                it.has(PERSISTENT) || it.optJSONObject(APPLIED) != null || it.optJSONObject("dlc") != null
        }
    }

    private fun namesOf(o: JSONObject): List<String> =
        (0 until o.length()).mapNotNull { o.optJSONObject(it.toString())?.optString("name") }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xff) or
            ((b[o + 1].toInt() and 0xff) shl 8) or
            ((b[o + 2].toInt() and 0xff) shl 16) or
            ((b[o + 3].toInt() and 0xff) shl 24)

    private fun writeBytes(file: File, bytes: ByteArray, notes: MutableList<String>): Boolean {
        val backup = File(file.parentFile, file.name + ".bak")
        // 只保留第一次写入前的原件，别让后续写入把可恢复的备份覆盖掉
        val tmp = File(file.parentFile, file.name + ".tmp")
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

    private fun sameOrder(a: JSONObject, b: JSONObject): Boolean {
        if (a.length() != b.length()) return false
        for (i in 0 until b.length()) {
            val x = a.optJSONObject(i.toString()) ?: return false
            val y = b.optJSONObject(i.toString()) ?: return false
            if (x.optString("name") != y.optString("name")) return false
            if (x.optString("source") != y.optString("source")) return false
        }
        return true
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

    /** 工坊 mod 在存档里可能记 folder 名，也可能记 PublishedFileId */
    private fun candidateNames(mod: ModInfo): List<String> = buildList {
        mod.title.trim().takeIf { it.isNotEmpty() }?.let(::add)
        mod.id.takeIf { it.isNotBlank() }?.let(::add)
        mod.workshopId.trim().takeIf { it.isNotEmpty() }?.let(::add)
    }
}
