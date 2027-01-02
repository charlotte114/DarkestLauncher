package moe.ddlauncher

import org.json.JSONObject
import org.json.JSONTokener
import java.io.DataInputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/** 一次成功读取的存档配置。节点缺省为 null，显式空表为 emptyList，整个配置读失败时不创建快照。 */
data class SaveConfig(val applied: List<ModRef>?, val dlc: List<ModRef>?, val version: String)

/** 元数据、只读检查和写后复核共用的存档解析入口。结构不合法时抛错，不能降级成空表。 */
internal interface SaveLists {
    fun refs(key: String): List<ModRef>?
    fun replace(key: String, entries: List<ModRef>, history: List<ModRef>): ByteArray

    companion object {
        const val APPLIED = "applied_ugcs_1_0"
        const val DLC = "dlc"
        const val MAX_BYTES = 32 * 1024 * 1024

        fun readBytes(file: File): ByteArray {
            val size = file.length()
            require(size in 1L..MAX_BYTES) { "存档为空或超过 32 MiB，无法安全读取" }
            // 按已检查的文件长度分配，读取时文件继续增大也不会越过上限。
            return DataInputStream(file.inputStream()).use { input ->
                val bytes = ByteArray(size.toInt())
                input.readFully(bytes)
                check(input.read() == -1) { "读取期间存档已变化，请刷新后重试" }
                bytes
            }
        }

        // 同长度的改动也必须检测到，外部存储的 mtime 精度不足以识别快速连续保存。
        fun version(bytes: ByteArray): String =
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))

        fun parse(bytes: ByteArray): SaveLists {
            require(bytes.size in 1..MAX_BYTES) { "存档为空或超过 32 MiB" }
            if (bytes.size >= 2 && (bytes[0].toInt() and 255) == (BinarySave.MAGIC and 255) &&
                (bytes[1].toInt() and 255) == (BinarySave.MAGIC ushr 8)) return BinarySave.parse(bytes)
            val json = JSONTokener(bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF"))
            val root = JSONObject(json)
            require(json.nextClean() == '\u0000') { "存档根对象后存在多余内容" }
            return JsonSave(root)
        }
    }
}

internal class JsonSave(private val root: JSONObject) : SaveLists {
    private fun JSONObject.isCampaign() = has("game_mode") || has("profile_options") || has("estatename") ||
        has("persistent_ugcs") || has(SaveLists.APPLIED) || has(SaveLists.DLC)

    val base: JSONObject = when {
        root.has("base_root") -> root.getJSONObject("base_root")
        root.isCampaign() -> root
        // 原版 starting_save 等明文文件将战役字段放在 version 同级的 data 下。
        root.has("version") && root.has("data") -> root.getJSONObject("data")
        else -> root
    }.also { require(it.isCampaign()) { "找不到战役存档根对象" } }

    override fun refs(key: String): List<ModRef>? {
        if (!base.has(key)) return null
        val list = base.getJSONObject(key)
        // 外部工具可能生成稀疏键，按数值优先级读取，遇到坏条目时拒绝覆盖整个列表。
        val indices = HashSet<Int>()
        return list.keys().asSequence().map { k ->
            val index = k.toInt()
            require(index >= 0 && indices.add(index)) { "$key 含无效或重复的序号 $k" }
            index to k
        }.sortedBy { it.first }.map { (_, k) ->
            val entry = list.getJSONObject(k)
            val name = entry.opt("name") as? String
            require(!name.isNullOrBlank()) { "$key 的第 $k 项缺少有效名称" }
            val source = if (!entry.has("source")) "" else entry.opt("source") as? String
            require(source != null) { "$key 的第 $k 项来源无效" }
            ModRef(name, source)
        }.toList()
    }

    override fun replace(key: String, entries: List<ModRef>, history: List<ModRef>): ByteArray {
        val list = JSONObject()
        entries.forEachIndexed { i, ref -> list.put(i.toString(), ref.json()) }
        base.put(key, list)
        val persistent = base.optJSONObject("persistent_ugcs")?.optJSONObject(SaveLists.APPLIED)
        if (persistent != null && history.isNotEmpty()) {
            val keys = persistent.keys().asSequence().toList()
            var last = keys.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: -1
            val seen = keys.mapNotNullTo(HashSet()) { k ->
                persistent.optJSONObject(k)?.let { ModRef(it.optString("name"), it.optString("source")) }
            }
            for (ref in history) if (seen.add(ref)) {
                check(last < Int.MAX_VALUE) { "历史列表下标溢出" }
                persistent.put((++last).toString(), ref.json())
            }
        }
        return root.toString(2).toByteArray()
    }

    private fun ModRef.json() = JSONObject().put("name", name).put("source", source)
}
