package moe.ddlauncher

import java.io.File
import java.util.concurrent.CancellationException

/** 单槽读改写事务。MOD 与 DLC 共用版本检查、原子替换及写后读回，格式细节交给 [SaveLists]。 */
object ModOrderSync {
    data class Result(
        val slot: Int,
        val mods: Int,
        val kind: String,
        val changed: Boolean = false,
        val reason: String? = null,
        val noSaveYet: Boolean = false,
    ) {
        val success: Boolean get() = reason == null
        val summary: String get() = when {
            reason != null -> "存档 ${slot + 1} 的 $kind 配置同步失败：$reason"
            changed -> "已写入存档 ${slot + 1} 的 $kind 配置（$mods 个）"
            else -> "存档 ${slot + 1} 的 $kind 配置已一致（$mods 个）"
        }
    }

    private fun localRefs(mods: List<ModInfo>): List<ModRef> {
        SlotMods.validateWritableMods(mods)?.let { error(it) }
        return mods.map { ModRef(it.title, MOD_LOCAL_SOURCE) }
    }

    /** 只比较同一次扫描的结果。无法读取的槽位没有 [SaveConfig]，不能参与比较。 */
    fun isSynced(orderedEnabled: List<ModInfo>, config: SaveConfig, missingRefs: List<ModRef> = emptyList()): Boolean {
        val actual = config.applied.orEmpty()
        return actual == SlotMods.keepMissing(actual, localRefs(orderedEnabled), missingRefs)
    }

    @Synchronized
    fun write(
        orderedEnabled: List<ModInfo>,
        slot: Int,
        missingRefs: List<ModRef> = emptyList(),
        expectedVersion: String? = null,
        beforeReplace: () -> Unit = {},
    ): Result = update(slot, SaveLists.APPLIED, orderedEnabled.size, expectedVersion, missingRefs, beforeReplace) {
        localRefs(orderedEnabled)
    }

    @Synchronized
    fun writeDlc(dlcIds: List<String>, slot: Int, expectedVersion: String? = null): Result {
        val clean = GameDlc.sanitize(dlcIds)
        return update(slot, SaveLists.DLC, clean.size, expectedVersion, emptyList()) {
            clean.map { ModRef(it, "dlc") }
        }
    }

    private inline fun update(
        slot: Int, key: String, count: Int, expectedVersion: String?, missing: List<ModRef>,
        beforeReplace: () -> Unit = {}, requested: () -> List<ModRef>,
    ): Result {
        val file = SaveSlots.gameFile(slot)
        val result = Result(slot, count, if (key == SaveLists.APPLIED) "MOD" else "DLC")
        if (!file.isFile) return result.copy(reason = "存档文件不存在", noSaveYet = true)
        return try {
            val wanted = requested()
            val bytes = SaveLists.readBytes(file)
            check(expectedVersion == null || SaveLists.version(bytes) == expectedVersion) { STALE }
            val lists = SaveLists.parse(bytes)
            val otherKey = if (key == SaveLists.APPLIED) SaveLists.DLC else SaveLists.APPLIED
            val untouched = lists.refs(otherKey)
            val old = lists.refs(key).orEmpty()
            val target = SlotMods.keepMissing(old, wanted, missing)
            if (target == old) return result

            val history = if (key == SaveLists.APPLIED) wanted else emptyList()
            val encoded = lists.replace(key, target, history)
            val rebuilt = SaveLists.parse(encoded)
            check(rebuilt.refs(key) == target && rebuilt.refs(otherKey) == untouched) { "重建后列表校验失败" }
            replace(file, bytes, encoded, beforeReplace)
            // 编码结果已按列表逐项校验，读回与它逐字节相同即可。
            check(SaveLists.readBytes(file).contentEquals(encoded)) { "写入后读回校验失败" }
            result.copy(changed = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            result.copy(reason = e.message ?: e.javaClass.simpleName)
        }
    }

    private const val STALE = "存档已变化，请刷新后重试。"

    private inline fun replace(file: File, original: ByteArray, encoded: ByteArray, beforeReplace: () -> Unit) {
        // .tmp 和 .old 由引擎管理。只保留首次写入前的备份，不用旧备份自动覆盖当前进度。
        val backup = File(file.parentFile, file.name + ".bak")
        val tmp = File(file.parentFile, file.name + SaveSlots.TEMP_SUFFIX)
        try {
            tmp.writeBytes(encoded)
            if (!backup.exists()) backup.writeBytes(original)
            beforeReplace()
            check(SaveLists.readBytes(file).contentEquals(original)) { STALE }
            check(tmp.renameTo(file)) { "无法替换存档文件" }
        } finally {
            if (tmp.isFile) tmp.delete()
        }
    }
}
