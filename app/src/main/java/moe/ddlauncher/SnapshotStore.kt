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
    private val rename: (File, File) -> Boolean = File::renameTo,
) {
    enum class Kind(val prefix: String, val label: String, val keep: Int) {
        SAVE("DD-save", "存档", 20), MODS("DD-mods", "MOD", 5)
    }

    private val reasonPattern = "manual|before-restore|before-import|imported|before-launch|before-update|before-delete"
    private val managed = Regex(kind.prefix + """_\d{8}-\d{6}(?:-\d{3}-[0-9a-f]{32})?""" +
        (if (kind == Kind.SAVE) "_($reasonPattern)" else "") + """\.zip""")

    // 可正常列出玩家放入的 ZIP，但自动清理和清空历史只能删除启动器生成的文件。
    fun list(): List<File> = backups.listFiles().orEmpty()
        .filter { it.extension.equals("zip", true) && !it.name.startsWith('.') && Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }
        .map { it to it.lastModified() }
        .sortedWith(compareByDescending<Pair<File, Long>> { it.second }.thenByDescending { it.first.name })
        .map { it.first }

    private fun prune(pinned: Set<File>) {
        runCatching {
            val ours = list().filter { managed.matches(it.name) }
            val ordered = ours.filter { it in pinned } + ours.filterNot { it in pinned }
            ordered.drop(kind.keep).forEach { it.delete() }
        }
    }

    fun wipeHistory(): Int {
        val ours = list().filter { managed.matches(it.name) }
        require(ours.isNotEmpty()) { "还没有启动器生成的备份，没有历史可清" }
        // 最新一份也可能被外部程序截断。确认可完整读取后再清理其它快照。
        extract(ours.first(), null)
        return ours.drop(1).count { it.delete() }
    }

    private fun tempArchive(): File {
        check(backups.isDirectory || backups.mkdirs()) { "建不了备份目录：${backups.absolutePath}" }
        return File.createTempFile(".snapshot-", ".tmp", backups)
    }

    private fun publish(tmp: File, reason: String, previous: File? = null): File {
        val suffix = if (kind == Kind.SAVE) {
            require(Regex(reasonPattern).matches(reason))
            "_$reason"
        } else ""
        // 游戏和启动器由不同进程写入，不能共享固定的秒级临时文件名。
        // 导入副本在覆盖前备份之前就开始写入，发布时纠正顺序，保证“导出最新”选中导入的存档。
        val now = maxOf(System.currentTimeMillis(), (previous?.lastModified() ?: 0L) + 1L)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(now))
        val id = UUID.randomUUID().toString().replace("-", "")
        val target = File(backups, "${kind.prefix}_$stamp-$id$suffix.zip")
        tmp.setLastModified(now)
        Files.move(tmp.toPath(), target.toPath())
        return target
    }

    fun create(reason: String = "manual"): File = pack(reason).also { prune(setOf(it)) }

    private fun pack(reason: String): File {
        require(Files.isDirectory(live.toPath(), NOFOLLOW_LINKS)) { "找不到${kind.label}目录：$live" }
        val tmp = tempArchive()
        try {
            val buffer = ByteArray(64 * 1024)
            var useful = false
            ZipOutputStream(tmp.outputStream().buffered(buffer.size)).use { zip ->
                if (kind == Kind.MODS) zip.setLevel(1)
                // 默认不跟随链接，目录读取失败直接终止，避免把漏文件的快照当作有效备份。
                Files.walkFileTree(live.toPath(), object : SimpleFileVisitor<Path>() {
                    override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                        check(attrs.isRegularFile) { "无法备份非常规文件：$path" }
                        val name = checkedPath(live.toPath().relativize(path).toString())
                        zip.putNextEntry(ZipEntry(name))
                        path.toFile().inputStream().use { transfer(it, zip, buffer, attrs.size()) }
                        zip.closeEntry()
                        if (!useful) useful = isData(name, attrs.size())
                        return FileVisitResult.CONTINUE
                    }
                })
            }
            require(useful) { "没有可备份的${kind.label}数据" }
            // 覆盖存档前，对刚写下的唯一恢复副本做一次完整回读。
            if (kind == Kind.SAVE && reason in setOf("before-import", "before-restore")) extract(tmp, null)
            return publish(tmp, reason)
        } finally {
            tmp.delete()
        }
    }

    /** 导入时先在快照目录写好副本，并校验这份副本。存档换入之后不再依赖外部包仍然可读。 */
    fun restore(archive: File, importing: Boolean = false): File {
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
            val hadLive = !Files.notExists(live.toPath(), NOFOLLOW_LINKS)
            check(!hadLive || Files.isDirectory(live.toPath(), NOFOLLOW_LINKS)) { "当前目录无法访问：$live" }
            val previous = if (kind == Kind.SAVE && hadLive && hasFiles()) {
                try {
                    pack(if (importing) "before-import" else "before-restore")
                } catch (e: Exception) {
                    throw IOException("覆盖前备份失败，当前存档已保留：${e.message}", e)
                }
            } else null
            val snapshot = if (importing) publish(source, "imported", previous) else source
            try {
                replace(stage, hadLive)
            } catch (e: Exception) {
                if (importing) snapshot.delete()
                throw e
            }
            prune(listOfNotNull(previous, snapshot).toSet())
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
                if (isJunk(name)) continue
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
