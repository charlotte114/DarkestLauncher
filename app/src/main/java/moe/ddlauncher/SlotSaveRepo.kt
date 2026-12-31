package moe.ddlauncher

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * **单个存档位**（`profile_N`）的备份、还原、导入、导出、删除仓库。
 *
 * 与 [SaveRepo]（整库快照，`save/` 整体打包，直接放在 `Documents/DarkestSaves` 根下）互不干扰：
 * 单槽位快照放在 `Documents/DarkestSaves/slot_<N>/` 子目录里，只包含 `profile_<N>` 目录里的文件
 * （`persist.*` 等），还原时只原子替换这一个 `profile_N` 目录，不碰其它槽位和全局 `persist.options.json`。
 *
 * 底层仍复用 [SnapshotStore]：CRC 全量回读校验、覆盖前自动备份、原子换入失败回滚、分池保留。
 */
object SlotSaveRepo {

    const val MAX_SLOTS = 3

    /** 单元测试可覆盖目录；正常运行为 null。 */
    @Volatile var alternateSlotRoot: File? = null
    @Volatile var alternateSnapRoot: File? = null

    fun slotDir(index: Int): File = File(alternateSlotRoot ?: Game.saveDir(), "profile_$index")

    fun snapDir(index: Int): File = File(alternateSnapRoot ?: SaveRepo.snapDir(), "slot_${index + 1}")

    private fun store(index: Int): SnapshotStore {
        require(index in 0..31) { "非法存档位编号：$index" }
        return SnapshotStore(SnapshotStore.Kind.SAVE, slotDir(index), snapDir(index))
    }

    fun withSlotLock(index: Int, block: () -> Unit): Unit = store(index).withLock(block)

    fun list(index: Int): List<SaveRepo.Snapshot> = store(index).list().map { SaveRepo.snapshot(it) }

    fun enforceRetention(index: Int) = store(index).enforceRetention()

    fun enforceAllRetention() {
        SaveRepo.enforceRetention()
        val dirs = SaveRepo.snapDir().listFiles().orEmpty()
            .filter { it.isDirectory && Regex("""slot_\d+""").matches(it.name) }
            .mapNotNull { it.name.removePrefix("slot_").toIntOrNull() }
            .filter { it in 1..32 }
            .toMutableSet()
        for (i in 0 until MAX_SLOTS) dirs.add(i + 1)
        for (slotNumber in dirs.sorted()) enforceRetention(slotNumber - 1)
    }

    fun create(index: Int, reason: String = "manual", week: Int? = null): SaveRepo.Snapshot {
        return SaveRepo.snapshot(store(index).create(reason, week))
    }

    fun restore(index: Int, file: File) {
        val s = store(index)
        s.withLock {
            s.restore(file)
            runCatching { WeekAutoBackup.alignBaselineToCurrentDisk(index) }
        }
    }

    /**
     * 把外部 zip 导入**指定槽位**。
     * 自动识别常见结构：
     * - 本仓库单槽位导出格式（`persist.game.json` 在 zip 根目录）；
     * - 带 `profile_N/` 包裹的目录（整库备份 zip、PC/手机存档目录打包），优先取与目标槽同号的 `profile_目标号`，
     *   只有一个 profile 目录或没有同号时取第一个 profile 目录；
     * - 不带 `profile_` 前缀、直接以 `save/` 等包裹的 `persist.*` 目录。
     * 规整后交给 [SnapshotStore.restore] 导入（自动备份当前槽位并校验 CRC）。
     */
    fun importFrom(ctx: Context, index: Int, sourceZip: File): SaveRepo.Snapshot {
        val s = store(index)
        return s.withLock {
            val workDir = snapDir(index).apply { mkdirs() }
            val normalized = normalizeSlotZip(sourceZip, index, workDir)
            try {
                val f = s.restore(normalized, importing = true)
                runCatching { WeekAutoBackup.alignBaselineToCurrentDisk(index) }
                SaveRepo.snapshot(f)
            } finally {
                normalized.delete()
            }
        }
    }

    /**
     * 规整压缩包到临时 zip，使其根目录就是该槽位的存档文件。返回临时文件（调用方负责删除）。
     */
    fun normalizeSlotZip(sourceZip: File, targetSlotIndex: Int, workDir: File): File {
        ZipFile(sourceZip).use { zip ->
            val entries = zip.entries().asSequence().toList()
                .filter { !it.isDirectory }
                .filter { entry ->
                    val name = entry.name.replace('\\', '/')
                    !isJunk(name) && !isHiddenLeaf(name)
                }
            require(entries.isNotEmpty()) { "压缩包里没有任何文件" }
            require(entries.size <= 20_000) { "压缩包里文件太多，不像存档" }

            val names = entries.map { it.name.replace('\\', '/') }
            // 1. 优先匹配各层 profile_N/persist.game.json
            val profileRegex = Regex("""(?:^|/)profile_(\d+)/persist\.game\.json$""")
            val byProfileDir = LinkedHashMap<String, Int>() // 完整目录前缀（含结尾 /） -> profile 编号
            for (n in names) {
                val m = profileRegex.find(n)
                if (m != null) {
                    val dirPrefix = n.substring(0, n.length - "persist.game.json".length)
                    val num = m.groupValues[1].toIntOrNull() ?: continue
                    byProfileDir.putIfAbsent(dirPrefix, num)
                }
            }

            val prefix: String = when {
                byProfileDir.isNotEmpty() -> {
                    val matchSame = byProfileDir.entries.firstOrNull { it.value == targetSlotIndex }
                    val chosen = matchSame ?: byProfileDir.entries.first()
                    chosen.key
                }
                names.any { it == "persist.game.json" } -> ""
                else -> {
                    // 兼容不带 profile_N 的纯 persist 文件夹包裹（如 xxx/save/persist.game.json）
                    val candidate = names.filter { it.endsWith("/persist.game.json") }
                    if (candidate.isNotEmpty()) {
                        val shortest = candidate.minByOrNull { it.length }!!
                        shortest.substring(0, shortest.length - "persist.game.json".length)
                    } else {
                        throw IllegalArgumentException("压缩包里找不到 persist.game.json，不像是游戏存档")
                    }
                }
            }

            val backupDir = workDir.apply { mkdirs() }
            val out = File.createTempFile(".slot-import-", ".zip", backupDir)
            try {
                var copied = 0
                ZipOutputStream(out.outputStream().buffered(65536)).use { zout ->
                    zout.setLevel(1)
                    val buf = ByteArray(65536)
                    for (entry in entries) {
                        val full = entry.name.replace('\\', '/')
                        if (!full.startsWith(prefix)) continue
                        val rel = full.removePrefix(prefix)
                        if (rel.isEmpty()) continue
                        if (!isSafeRel(rel)) throw IllegalArgumentException("压缩包含非法路径：$full")
                        val leaf = rel.substringAfterLast('/')
                        // 游戏自身的备份在 profile_N/backup/ 下，必须保留；跳过未写完的临时文件与 .old 残骸。
                        if (leaf.endsWith(".tmp") || leaf.endsWith(".old")) continue
                        // prefix 为空（压缩包根目录直接是存档文件）时，绝不把全局共享文件塞进槽位目录。
                        if (prefix.isEmpty() && (rel == "persist.options.json" || rel == "global.json")) continue
                        val ze = ZipEntry(rel)
                        zout.putNextEntry(ze)
                        val crc = CRC32()
                        zip.getInputStream(entry).use { input ->
                            while (true) {
                                val r = input.read(buf)
                                if (r < 0) break
                                zout.write(buf, 0, r)
                                crc.update(buf, 0, r)
                            }
                        }
                        // 重新打包会生成新的 CRC，必须先对照源 ZIP，避免把损坏的存档当成正常备份。
                        check(crc.value == entry.crc) { "存档数据校验失败：$rel" }
                        zout.closeEntry()
                        copied++
                    }
                }
                require(copied > 0) { "压缩包里没有可导入的存档文件" }
                return out
            } catch (t: Throwable) {
                out.delete()
                throw t
            }
        }
    }

    fun exportTo(ctx: Context, index: Int, snapshot: SaveRepo.Snapshot, treeUri: android.net.Uri?): String {
        require(snapshot.file.isFile) { "备份文件不见了：${snapshot.file.name}" }
        val ts = snapshot.timeText.replace("/", "").replace(" ", "_").replace(":", "")
        val tag = snapshot.week?.let { "第${it}周" } ?: snapshot.reasonText
        val prettyName = "DarkestSave_槽位${index + 1}_${ts}_${tag}.zip"

        if (treeUri == null) {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                Game.saveBackups,
            )
            if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("建不了导出目录：${dir.absolutePath}")
            val target = File(dir, prettyName)
            snapshot.file.copyTo(target, overwrite = true)
            return target.absolutePath.replace("/storage/emulated/0", "内部存储")
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            throw IllegalStateException("系统版本太低，不支持指定文件夹")
        }
        val root = DocumentsContract.getTreeDocumentId(treeUri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, root)
        val created = DocumentsContract.createDocument(ctx.contentResolver, parent, "application/zip", prettyName)
            ?: throw IllegalStateException("这个文件夹不让写，换一个试试")
        ctx.contentResolver.openOutputStream(created)?.use { out ->
            snapshot.file.inputStream().buffered().use { it.copyTo(out, 1 shl 16) }
        } ?: throw IllegalStateException("写不进这个文件夹")
        return prettyName
    }

    fun deleteSnapshot(index: Int, snapshot: SaveRepo.Snapshot) {
        require(snapshot.file.parentFile == snapDir(index)) { "备份与所选存档不符" }
        store(index).deleteArchive(snapshot.file)
    }

    /**
     * 清空某个存档位（用于「删除存档」）：先把当前目录做成一份安全备份再清空文件，
     * 保留 `profile_N` 目录本身（权限和目录结构不变），游戏下次进存档页看到的就是未建档槽位。
     * 整段在同一槽位跨进程锁内完成，避免与 :nx 的周自动打包交错。
     */
    fun clearSlot(index: Int): Boolean {
        val s = store(index)
        return s.withLock {
            val dir = slotDir(index)
            val hadFiles = dir.isDirectory && s.hasFiles()
            if (hadFiles) {
                s.create("before-delete")
            }
            var removed = false
            if (dir.isDirectory) {
                for (f in dir.listFiles().orEmpty()) {
                    val deleted = if (f.isDirectory) f.deleteRecursively() else f.delete()
                    check(deleted) { "无法删除 ${f.name}，请检查存储权限。" }
                    removed = true
                }
            }
            runCatching { WeekAutoBackup.resetSlotBaselineDirect(index) }
            hadFiles || removed
        }
    }

    private fun isSafeRel(rel: String): Boolean {
        if (rel.startsWith('/') || ':' in rel || '\u0000' in rel) return false
        val parts = rel.split('/').filter { it.isNotEmpty() }
        return parts.isNotEmpty() && parts.none { it == ".." || it == "." } && parts.joinToString("/") == rel
    }

    private fun isHiddenLeaf(name: String): Boolean = name.substringAfterLast('/').startsWith('.')

    private val junkFiles = setOf(".DS_Store", "Thumbs.db", "desktop.ini")
    private fun isJunk(name: String): Boolean =
        name.startsWith("__MACOSX/") || name.substringAfterLast('/') in junkFiles

}
