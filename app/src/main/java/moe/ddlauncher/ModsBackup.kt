package moe.ddlauncher

import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Mods 备份快照：把 `Android/media/com.darkestdungeon/mods` 整目录打成 zip。
 *
 * 为什么要有：mods 放在 media 目录，卸载 App 会被系统连着删——已经丢过一次
 * （14 个 mod 全没，用户明确不再恢复，但这个坑不能再踩）。存档有 SaveRepo 兜底，
 * mods 一直是裸奔的。
 *
 * 快照放在 `/sdcard/Documents/DarkestMods/`：卸载 App 不会跟着删，用户也能用
 * 数据线直接拷走。zip 里的路径就是 mods 目录的相对路径，还原时整目录换入；
 * `.port-switch` 转换指纹也一起备份，装回去不用重新转换。
 */
object ModsBackup {

    private const val KEEP = 5
    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    data class Snapshot(
        val file: File,
        val createdAt: Long,
        val sizeBytes: Long,
    ) {
        val id: String get() = file.name
        val timeText: String
            get() = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(createdAt))
    }

    fun modsDir(): File = Game.modsDir()

    fun snapDir(): File =
        File(Environment.getExternalStorageDirectory(), "Documents/${Game.modBackups}")

    fun hasMods(): Boolean {
        val d = modsDir()
        return d.isDirectory && d.listFiles().orEmpty().any { it.isDirectory }
    }

    fun list(): List<Snapshot> {
        val dir = snapDir()
        val files = dir.listFiles() ?: return emptyList()
        return files
            .filter { it.isFile && it.name.endsWith(".zip", ignoreCase = true) && !it.name.startsWith(".") }
            .map { Snapshot(it, it.lastModified(), it.length()) }
            .sortedByDescending { it.createdAt }
    }

    /**
     * 打一份 mods 快照。几十个 mod 轻松上 GB，资源文件压缩率低还费 CPU，
     * deflate 用快速档（level 1），别让用户等太久。
     */
    fun create(): Snapshot {
        val src = modsDir()
        require(src.isDirectory) { "找不到 mods 目录：${src.absolutePath}" }
        val files = src.walkTopDown().filter { it.isFile }.toList()
        require(files.isNotEmpty()) { "mods 目录是空的，没东西可备份" }

        val dir = snapDir()
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("建不了备份目录：${dir.absolutePath}")

        val name = "DD-mods_${stamp.format(Date())}.zip"
        val target = File(dir, name)
        val tmp = File(dir, ".$name.tmp")
        ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
            zip.setLevel(1)
            files.forEach { f ->
                val rel = f.relativeTo(src).path.replace('\\', '/')
                zip.putNextEntry(ZipEntry(rel))
                f.inputStream().buffered().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        target.setLastModified(System.currentTimeMillis())
        prune()
        return Snapshot(target, target.lastModified(), target.length())
    }

    /**
     * 还原一份快照：先把 zip 解到 staging 校验，再把现有 mods 整目录挪走、staging 换进来
     * ——中间任何一步失败都不会把 mods 搞没（照抄 SaveRepo 的 staging / rollback 模式）。
     * staging 必须和 mods 在同一个文件系统里（都在 media/<包名> 下），跨挂载点 renameTo 会失败。
     */
    fun restore(snapshot: Snapshot) {
        require(snapshot.file.isFile) { "备份文件不见了：${snapshot.file.name}" }
        val mods = modsDir()
        val host = mods.parentFile ?: throw IllegalStateException("找不到 mods 的上级目录")
        host.mkdirs()
        val suffix = System.nanoTime()
        val staging = File(host, ".mods-staging-$suffix")
        val rollback = File(host, ".mods-rollback-$suffix")
        staging.mkdirs()
        try {
            ZipFile(snapshot.file).use { zip ->
                val entries = Collections.list(zip.entries()).filter { !it.isDirectory }
                entries.forEach { e ->
                    if (e.name.startsWith("__MACOSX/") || e.name.endsWith(".DS_Store")) return@forEach
                    val out = File(staging, e.name)
                    if (!out.canonicalPath.startsWith(staging.canonicalPath + File.separator)) {
                        throw IllegalStateException("压缩包里有非法路径：${e.name}")
                    }
                    out.parentFile?.mkdirs()
                    zip.getInputStream(e).use { input -> out.outputStream().use { input.copyTo(it) } }
                }
            }
            val had = mods.exists()
            if (had && !mods.renameTo(rollback)) {
                throw IllegalStateException("挪不开当前 mods（游戏还开着，或存储占用满了）")
            }
            if (!staging.renameTo(mods)) {
                if (had) rollback.renameTo(mods)
                throw IllegalStateException("替换 mods 失败，已回滚")
            }
            rollback.deleteRecursively()
            prune()
        } finally {
            staging.deleteRecursively()
            rollback.deleteRecursively()
        }
    }

    fun delete(snapshot: Snapshot) {
        snapshot.file.delete()
    }

    /** 只留最近 KEEP 份，别把存储塞满 */
    private fun prune(keep: Int = KEEP) {
        list().drop(keep).forEach { runCatching { it.file.delete() } }
    }
}
