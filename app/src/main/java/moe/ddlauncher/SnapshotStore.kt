package moe.ddlauncher

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** 快照可在 Documents，换入和回滚必须与当前目录在同一挂载点。 */
internal class SnapshotStore(
    private val kind: Kind,
    private val live: File,
    private val backups: File,
    /** 单元测试可注入的打包收尾钩子（在发布前指纹复核前调用）；生产为 null。 */
    private val onBeforeVerify: (() -> Unit)? = null,
    private val rename: (File, File) -> Boolean = File::renameTo,
) {
    enum class Kind(val prefix: String, val label: String, val keep: Int) {
        SAVE("DD-save", "存档", 20), MODS("DD-mods", "MOD", 5)
    }

    private val modsManaged = Regex(kind.prefix + """_\d{8}-\d{6}(?:-\d{3}-[0-9a-f]{32})?\.zip""")

    private val storeLockFile: File by lazy {
        val canonical = runCatching { backups.canonicalPath }.getOrDefault(backups.absolutePath)
        CrossProcessLock.lockFileFor("snapshot-store:$canonical", backups.parentFile ?: backups)
    }

    /** 进程内可重入 + 跨进程互斥（文件锁放内部存储，主进程与 :nx 共用）。 */
    fun <T> withLock(block: () -> T): T = CrossProcessLock.withLock(storeLockFile, block)

    private fun isManaged(file: File): Boolean = when (kind) {
        Kind.SAVE -> SaveRetention.isManagedSaveFile(file.name)
        Kind.MODS -> modsManaged.matches(file.name)
    }

    // 可正常列出玩家放入的 ZIP，但自动保留裁剪只处理各自池里的托管文件，手动与外部 zip 永不自动删。
    fun list(): List<File> = backups.listFiles().orEmpty()
        .filter { it.extension.equals("zip", true) && !it.name.startsWith('.') && Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }
        .map { it to it.lastModified() }
        .sortedWith(compareByDescending<Pair<File, Long>> { it.second }.thenByDescending { it.first.name })
        .map { it.first }

    private fun prune(pinned: Set<File>) {
        runCatching {
            val ours = list().filter(::isManaged)
            if (kind == Kind.MODS) {
                val ordered = ours.filter { it in pinned } + ours.filterNot { it in pinned }
                ordered.drop(kind.keep).forEach { it.delete() }
                return@runCatching
            }
            val byPool = ours.groupBy { SaveRetention.classify(it.name).pool }
            for ((pool, keep) in listOf(
                SnapshotPool.WEEK_AUTO to SaveRetention.WEEK_AUTO_KEEP,
                SnapshotPool.SAFETY to SaveRetention.SAFETY_KEEP,
            )) {
                val inPool = byPool[pool].orEmpty()
                val ordered = inPool.filter { it in pinned } + inPool.filterNot { it in pinned }
                ordered.drop(keep).forEach { it.delete() }
            }
            // MANUAL 与 EXTERNAL 永不进入任何自动裁剪列表。
        }
    }

    /** 立即按各池上限收敛存量（无需产生新备份）；顺手清理异常中断遗留的过期隐藏临时包。 */
    fun enforceRetention() = withLock {
        prune(emptySet())
        runCatching {
            val cutoff = System.currentTimeMillis() - 3_600_000L
            backups.listFiles().orEmpty()
                .filter { it.name.startsWith(".snapshot-") && it.name.endsWith(".tmp") && it.lastModified() < cutoff }
                .forEach { it.delete() }
        }
    }

    fun deleteArchive(file: File) = withLock {
        check(file.parentFile?.canonicalFile == backups.canonicalFile) { "备份目录不匹配" }
        check(file.delete()) { "无法删除备份，请检查文件权限。" }
    }

    private fun tempArchive(): File {
        check(backups.isDirectory || backups.mkdirs()) { "建不了备份目录：${backups.absolutePath}" }
        return File.createTempFile(".snapshot-", ".tmp", backups)
    }

    private fun publish(tmp: File, reason: String, week: Int? = null, previous: File? = null): File {
        val suffix = if (kind == Kind.SAVE) {
            require(SaveRetention.isAllowedReason(reason)) { "未知存档备份原因：$reason" }
            "_${SaveRetention.tokenFor(reason, week)}"
        } else ""
        // 游戏和启动器由不同进程写入，不能共享固定的秒级临时文件名。
        // 在目录锁内保证 mtime 严格递增，让 lastModified 排序精确反映生成先后。
        val clockNow = System.currentTimeMillis()
        val newestExisting = list().filter(::isManaged).map { it.lastModified() }
            .filter { it <= clockNow + 60_000L }.maxOrNull() ?: 0L
        val now = maxOf(clockNow, newestExisting + 1L, (previous?.lastModified() ?: 0L) + 1L)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(now))
        val id = UUID.randomUUID().toString().replace("-", "")
        val target = File(backups, "${kind.prefix}_$stamp-$id$suffix.zip")
        tmp.setLastModified(now)
        Files.move(tmp.toPath(), target.toPath())
        return target
    }

    fun create(reason: String = "manual", week: Int? = null): File = withLock {
        pack(reason, week).also { prune(setOf(it)) }
    }

    /** 存档事务期间产生的未提交临时文件/旧文件残骸不进 zip（游戏自己的 backup/ 目录仍完整保留）。 */
    private fun isTransientSaveFile(name: String): Boolean = kind == Kind.SAVE && SaveSlots.isTransientFile(name)

    private fun collectFingerprints(): Map<String, Pair<Long, Long>> {
        val out = LinkedHashMap<String, Pair<Long, Long>>()
        Files.walkFileTree(live.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                val name = checkedPath(live.toPath().relativize(path).toString())
                if (!isTransientSaveFile(name)) out[name] = attrs.size() to attrs.lastModifiedTime().toMillis()
                return FileVisitResult.CONTINUE
            }
        })
        return out
    }

    private fun pack(reason: String, week: Int? = null): File {
        if (kind == Kind.SAVE) {
            require(SaveRetention.isAllowedReason(reason)) { "未知存档备份原因：$reason" }
            SaveRetention.tokenFor(reason, week)
        }
        require(Files.isDirectory(live.toPath(), NOFOLLOW_LINKS)) { "找不到${kind.label}目录：$live" }
        val verifyWeekPack = kind == Kind.SAVE && reason == SaveRetention.REASON_WEEK_AUTO
        val tmp = tempArchive()
        try {
            val buffer = ByteArray(64 * 1024)
            var useful = false
            val fingerprints = HashMap<String, Pair<Long, Long>>()
            ZipOutputStream(tmp.outputStream().buffered(buffer.size)).use { zip ->
                if (kind == Kind.MODS) zip.setLevel(1)
                // 默认不跟随链接，目录读取失败直接终止，避免把漏文件的快照当作有效备份。
                Files.walkFileTree(live.toPath(), object : SimpleFileVisitor<Path>() {
                    override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                        val name = checkedPath(live.toPath().relativize(path).toString())
                        if (isTransientSaveFile(name)) return FileVisitResult.CONTINUE
                        check(attrs.isRegularFile) { "无法备份非常规文件：$path" }
                        zip.putNextEntry(ZipEntry(name))
                        path.toFile().inputStream().use { transfer(it, zip, buffer, attrs.size()) }
                        zip.closeEntry()
                        if (verifyWeekPack) fingerprints[name] = attrs.size() to attrs.lastModifiedTime().toMillis()
                        if (!useful) useful = isData(name, attrs.size())
                        return FileVisitResult.CONTINUE
                    }
                })
            }
            require(useful) { "没有可备份的${kind.label}数据" }
            onBeforeVerify?.invoke()
            if (verifyWeekPack) {
                // 打包前后源文件大小与修改时间必须完全一致，杜绝游戏边写边读拼出撕裂快照。
                if (collectFingerprints() != fingerprints) {
                    throw IOException("打包期间源存档仍在写入，稍后重试")
                }
            }
            // 覆盖存档前与周自动备份，对刚写下的恢复副本做一次完整 CRC 回读。
            if (kind == Kind.SAVE && (reason in setOf("before-import", "before-restore") || verifyWeekPack)) {
                extract(tmp, null)
            }
            return publish(tmp, reason, week)
        } finally {
            tmp.delete()
        }
    }

    /** 导入时先在快照目录写好副本，并校验这份副本。存档换入之后不再依赖外部包仍然可读。 */
    fun restore(archive: File, importing: Boolean = false, prepareStage: (File) -> Unit = {}): File = withLock {
        restoreLocked(archive, importing, prepareStage)
    }

    private fun restoreLocked(archive: File, importing: Boolean, prepareStage: (File) -> Unit): File {
        require(archive.isFile) { "备份文件读不到：${archive.name}" }
        require(!importing || kind == Kind.SAVE)
        val parent = requireNotNull(live.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "无法创建目录：$parent" }
        val stage = Files.createTempDirectory(parent.toPath(), ".${live.name}-staging-").toFile()
        var tmp: File? = null
        try {
            val source = if (importing) {
                tempArchive().also { copy ->
                    tmp = copy
                    archive.inputStream().use { input -> copy.outputStream().use { input.copyTo(it, 65536) } }
                }
            } else archive
            extract(source, stage)
            prepareStage(stage)
            val hadLive = !Files.notExists(live.toPath(), NOFOLLOW_LINKS)
            check(!hadLive || Files.isDirectory(live.toPath(), NOFOLLOW_LINKS)) { "当前目录无法访问：$live" }
            val previous = if (kind == Kind.SAVE && hadLive && hasFiles()) {
                try {
                    pack(if (importing) "before-import" else "before-restore")
                } catch (e: Exception) {
                    throw IOException("覆盖前备份失败，当前存档已保留：${e.message}", e)
                }
            } else null
            val snapshot = if (importing) publish(source, "imported", previous = previous) else source
            try {
                replace(stage, hadLive)
            } catch (e: Exception) {
                if (importing) snapshot.delete()
                throw e
            }
            prune(listOfNotNull(previous).toSet())
            return snapshot
        } finally {
            tmp?.delete()
            cleanup(stage)
        }
    }

    fun hasFiles(): Boolean {
        var found = false
        Files.walkFileTree(live.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                val name = path.fileName.toString()
                if (name == ".nomedia" || isJunk(name)) return FileVisitResult.CONTINUE
                found = true
                return FileVisitResult.TERMINATE
            }
        })
        return found
    }

    private fun replace(stage: File, hadLive: Boolean) {
        val rollback = File(live.parentFile, ".${live.name}-rollback-${UUID.randomUUID()}")
        if (hadLive) check(rename(live, rollback)) { "挪不开当前${kind.label}，请退出游戏并检查存储空间" }
        try {
            check(rename(stage, live)) { "无法换入${kind.label}" }
        } catch (e: Exception) {
            if (!hadLive) throw e
            val restored = runCatching { Files.notExists(live.toPath(), NOFOLLOW_LINKS) && rename(rollback, live) }
            if (restored.getOrNull() != true) {
                throw IOException("替换${kind.label}失败且无法回滚，旧目录已保留在 ${rollback.absolutePath}", e)
            }
            throw IOException("替换${kind.label}失败，已恢复原目录", e)
        }
        // 仅在新目录已换入时清理旧目录，绝不在 finally 中无条件删除它。
        if (hadLive) cleanup(rollback)
    }

    private fun cleanup(dir: File) {
        if (Files.notExists(dir.toPath(), NOFOLLOW_LINKS)) return
        runCatching {
            Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(path)
                    return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(path: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(path)
                    return FileVisitResult.CONTINUE
                }
            })
        }
    }

    private fun extract(source: File, stage: File?) {
        val buffer = ByteArray(64 * 1024)
        val rootPath = stage?.canonicalPath?.plus(File.separator)
        val crc = CRC32()
        var useful = false
        ZipFile(source).use { zip ->
            val prefix = if (kind == Kind.SAVE) savePrefix(zip) else ""
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val name = checkedPath(entry.name)
                if (isJunk(name) || isTransientSaveFile(name)) continue
                val rel = name.removePrefix(prefix)
                crc.reset()
                zip.getInputStream(entry).use { input ->
                    if (stage == null) transfer(input, null, buffer, entry.size, crc)
                    else {
                        val dest = File(stage, rel)
                        check(dest.canonicalPath.startsWith(requireNotNull(rootPath))) { "非法路径：$name" }
                        val parent = requireNotNull(dest.parentFile)
                        check(parent.isDirectory || parent.mkdirs()) { "无法创建目录：$parent" }
                        // 同一目标的重复条目或同名文件夹都应拒绝，不能让后一个文件覆盖前一个。
                        Files.newOutputStream(dest.toPath(), CREATE_NEW).use { out -> transfer(input, out, buffer, entry.size, crc) }
                    }
                }
                check(entry.crc == crc.value) { "备份数据校验失败：$name" }
                if (!useful) useful = isData(rel, entry.size)
            }
        }
        require(useful) { "压缩包中没有可还原的${kind.label}数据" }
    }

    private fun transfer(input: InputStream, output: OutputStream?, buffer: ByteArray, size: Long, crc: CRC32? = null) {
        var read = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            read += n
            check(read <= size) { "文件长度与记录不符" }
            crc?.update(buffer, 0, n)
            output?.write(buffer, 0, n)
        }
        check(read == size) { "文件不完整" }
    }

    private fun checkedPath(raw: String): String {
        val path = raw.replace('\\', '/')
        require(!path.startsWith('/') && ':' !in path && '\u0000' !in path) { "压缩包里有非法路径：$raw" }
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
        require(parts.isNotEmpty() && ".." !in parts) { "压缩包里有非法路径：$raw" }
        return parts.joinToString("/")
    }

    private val junkFiles = setOf(".DS_Store", "Thumbs.db", "desktop.ini")
    private fun isJunk(name: String) = name.startsWith("__MACOSX/") || name.substringAfterLast('/') in junkFiles

    private val profile = Regex("""profile_\d+""")
    private fun isData(name: String, size: Long): Boolean {
        if (size <= 0 || isJunk(name)) return false
        val top = name.substringBefore('/')
        val leaf = name.substringAfterLast('/')
        if (leaf.startsWith('.') || "/.port-" in name) return false
        if (kind == Kind.SAVE) {
            return (profile.matches(top) && '/' in name) ||
                (top == name && name.startsWith("persist.") && name.endsWith(".json"))
        }
        if ('/' !in name || (top.startsWith('.') && !top.startsWith(ModRepo.DISABLED_PREFIX))) return false
        val relative = name.substringAfter('/')
        return relative == "project.xml" || relative == "project.xml.off" ||
            ('/' in relative && relative.substringBefore('/') in Game.DATA_DIRS)
    }

    private fun savePrefix(zip: ZipFile): String {
        val allowed = setOf("save", "nx", "files", "android", "data", "com.darkestdungeon",
            "com.darkestdungeon.launcher", Game.PKG, "darkestdungeon")
        var prefix: List<String>? = null
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.isDirectory) continue
            val name = checkedPath(entry.name)
            if ('/' !in name || isJunk(name)) continue
            val parts = name.split('/').dropLast(1)
            val current = prefix
            prefix = if (current == null) parts.takeWhile { it.lowercase(Locale.ROOT) in allowed }
                else current.take(current.indices.firstOrNull { parts.getOrNull(it) != current[it] } ?: current.size)
            if (prefix.isEmpty()) return ""
        }
        return prefix?.joinToString("/", postfix = "/").orEmpty()
    }
}
