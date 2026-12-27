package moe.ddlauncher

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** 路径及原版 SHA-256 只来自启动器的补丁表。fingerprint 为 null 表示检查时文件缺失。 */
class RepairTarget internal constructor(val path: String, val original: String, val fingerprint: String?) {
    val isEngine get() = path == "exefs/main"
    internal val entry get() = "assets/nx/$path"
}

internal open class PatchMismatch(message: String, val targets: List<RepairTarget>) : IOException(message)
internal class EngineMismatch(message: String, val fingerprint: String) :
    PatchMismatch(message, listOf(RepairTarget("exefs/main", FeaturePatch.STOCK_SHA256, fingerprint)))

internal object PatchRecovery {
    private const val WRONG_PACK = "所选文件不含匹配的原版游戏资源。"

    /** 自动恢复只接受能还原到整份原版指纹的引擎，随后完整重试一次。 */
    fun prepare(root: File, stopped: () -> Boolean, recovered: (String) -> Unit, applyPatches: () -> Unit) {
        try {
            applyPatches()
        } catch (e: EngineMismatch) {
            val engine = File(root, "exefs/main")
            if (engine.length() != FeaturePatch.ENGINE_SIZE.toLong()) throw e
            val image = engine.readBytes()
            if (!FeaturePatch.recoverStockImage(image)) throw e
            install(root, e.targets, mapOf("exefs/main" to image), stopped)
            recovered(e.fingerprint)
            applyPatches()
        }
    }

    fun readPack(zip: ZipFile, targets: List<RepairTarget>): Map<String, ByteArray> =
        targets.associate { target ->
            val entry = zip.getEntry(target.entry) ?: error(WRONG_PACK)
            target.path to zip.getInputStream(entry).use { readOriginal(it, target) }
        }

    // 云盘等只支持顺序读取的来源。只保留目标条目，绝不按压缩包提供的路径写盘。
    fun readPack(stream: InputStream, targets: List<RepairTarget>): Map<String, ByteArray> =
        ZipInputStream(stream.buffered(64 * 1024)).use { zip ->
            val pending = targets.associateBy { it.entry }.toMutableMap()
            val result = mutableMapOf<String, ByteArray>()
            while (pending.isNotEmpty()) {
                val entry = zip.nextEntry ?: error(WRONG_PACK)
                val target = pending.remove(entry.name) ?: continue
                result[target.path] = readOriginal(zip, target)
            }
            result
        }

    private fun readOriginal(input: InputStream, target: RepairTarget): ByteArray {
        val data = if (target.isEngine) {
            ByteArray(FeaturePatch.ENGINE_SIZE).also {
                DataInputStream(input).readFully(it)
                require(input.read() == -1) { WRONG_PACK }
            }
        } else {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size() + n <= 1024 * 1024) { WRONG_PACK }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        require(GeometryKey.digest(data) == target.original) { WRONG_PACK }
        return data
    }

    /** 只恢复本次报错的文件。所有原件备份和临时文件均通过校验后才开始逐文件原子替换。
     *  保留宽屏记录，中途退出时下次仍能识别已恢复的原版文件和剩余的旧版布局。 */
    fun install(root: File, targets: List<RepairTarget>, stock: Map<String, ByteArray>, stopped: () -> Boolean) {
        fun checkTargets() {
            check(stopped()) { "游戏仍在运行，请退出游戏后重试" }
            for (t in targets) {
                val file = File(root, t.path)
                val unchanged = if (t.fingerprint == null) !file.exists()
                    else file.isFile && file.sha256Hex() == t.fingerprint
                check(unchanged) { "文件已变化，请重新启动游戏后再试（${t.path}）" }
            }
        }
        checkTargets()
        val staged = mutableMapOf<File, File>()
        try {
            for (t in targets) {
                val file = File(root, t.path)
                val data = stock[t.path] ?: error(WRONG_PACK)
                require(GeometryKey.digest(data) == t.original) { WRONG_PACK }
                val dir = requireNotNull(file.parentFile)
                check(dir.isDirectory || dir.mkdirs()) { "无法创建目录（${t.path}）" }
                val tmp = File.createTempFile(".dd-repair-", ".tmp", dir)
                staged[file] = tmp
                tmp.writeBytes(data)
                check(tmp.sha256Hex() == t.original) { "写入校验失败（${t.path}）" }
                if (t.fingerprint != null) backup(root, file, t.fingerprint)
            }
            checkTargets()
            PictureSnapshot.endInspection()
            for ((file, tmp) in staged) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            staged.values.forEach { it.delete() }
        }
    }

    private fun backup(root: File, file: File, fingerprint: String) {
        val backup = File(root, ".${file.name}-$fingerprint.bak")
        if (!backup.exists()) {
            val copy = File.createTempFile(".dd-backup-", ".tmp", root)
            try {
                file.inputStream().use { input -> copy.outputStream().use { input.copyTo(it, 65536) } }
                check(copy.sha256Hex() == fingerprint) { "备份校验失败（${file.name}）" }
                Files.move(copy.toPath(), backup.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } finally {
                copy.delete()
            }
        }
        check(backup.sha256Hex() == fingerprint) { "备份校验失败（${file.name}）" }
    }
}
