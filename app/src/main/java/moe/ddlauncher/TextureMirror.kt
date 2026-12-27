package moe.ddlauncher

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes

/** 仅供原生 nxMods 读取。Java 的 NxMods.prepareAll 仍维护原目录，永远看不到缓存清单。 */
internal object TextureMirror {
    // 镜像内有指向用户资源的链接，清理时禁止跟随，尤其不能用 File.deleteRecursively()。
    fun remove(root: File) {
        if (Files.notExists(root.toPath(), NOFOLLOW_LINKS)) return
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    fun physical(name: String) = name.dropLast(4) + ".dds"

    // 先确认私有缓存的各级目录，不能穿过旧缓存中的目录链接建文件。
    fun ensureDirectory(dir: File) {
        if (Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) return
        remove(dir)
        check(dir.mkdirs()) { "无法创建贴图目录：${dir.name}" }
    }

    class Mod(val name: String, val files: Map<String, File>, val replacements: Map<String, File>)

    /** 仅在游戏已退出时调用。验证依据是本轮文件扫描和编码结果，不从旧镜像反推源路径。 */
    fun update(root: File, mods: List<Mod>): Int {
        if (mods.isEmpty()) {
            remove(root)
            return 0
        }
        ensureDirectory(root)
        val active = hashSetOf<String>()
        var reused = 0
        for (mod in mods) {
            check(mod.name.isNotEmpty() && mod.name != "." && mod.name != ".." &&
                File(mod.name).name == mod.name && active.add(mod.name))
            val dir = File(root, mod.name)
            val plan = Plan(mod.files, mod.replacements)
            if (plan.matches(dir)) {
                reused++
            } else {
                remove(dir)
                plan.write(dir)
            }
        }
        // 已禁用或删除的 MOD 和中断留下的临时目录都不能传给 nxMods。
        for (child in checkNotNull(root.listFiles())) if (child.name !in active) remove(child)
        return reused
    }

    fun build(dir: File, files: Map<String, File>, replacements: Map<String, File>) =
        Plan(files, replacements).write(dir)

    // Android 上的反斜杠是普通文件名字符，只转换当前平台实际使用的分隔符。
    private fun key(path: String) = path.replace(File.separatorChar, '/')

    private class Plan(raw: Map<String, File>, replacements: Map<String, File>) {
        private val files = if (File.separatorChar == '/') raw else raw.mapKeys { key(it.key) }
        private val csv = if (replacements.isEmpty()) null else manifest(files, replacements)
        private val links = HashMap<String, File>(files.size)
        private val directories = hashSetOf<String>()

        init {
            for ((relative, source) in files) {
                if (csv != null && (relative == "modfiles.txt" || relative == "filelist.csv")) continue
                val dds = replacements[relative]
                val name = if (dds == null) relative else physical(relative)
                check(!name.startsWith('/') && !name.startsWith("../") && !name.contains("/../") && name != "..")
                check(links.put(name, dds ?: source) == null) { "贴图路径重复：$name" }
                var parent = name.substringBeforeLast('/', "")
                while (parent.isNotEmpty() && directories.add(parent)) {
                    parent = parent.substringBeforeLast('/', "")
                }
            }
            check(directories.none { it in links }) { "贴图文件和目录重名" }
        }

        // walkFileTree 默认不跟随链接。逐项比较链接原文，拒绝链接链、同名副本和多余的目录。
        fun matches(dir: File): Boolean {
            val root = dir.toPath()
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return false
            var count = 0
            var complete = false
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(path: Path, attrs: BasicFileAttributes): FileVisitResult =
                    if (path == root || key(root.relativize(path).toString()) in directories) FileVisitResult.CONTINUE
                    else FileVisitResult.TERMINATE

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val name = key(root.relativize(file).toString())
                    val valid = when {
                        csv != null && name == "modfiles.txt" -> attrs.isRegularFile && attrs.size() == 0L
                        csv != null && name == "filelist.csv" -> attrs.isRegularFile &&
                            attrs.size() == csv.size.toLong() && Files.readAllBytes(file).contentEquals(csv)
                        else -> attrs.isSymbolicLink && Files.readSymbolicLink(file) == links[name]?.toPath()
                    }
                    if (!valid) return FileVisitResult.TERMINATE
                    count++
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(path: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    if (path == root) complete = true
                    return FileVisitResult.CONTINUE
                }
            })
            return complete && count == links.size + (if (csv == null) 0 else 2)
        }

        fun write(dir: File) {
            check(dir.mkdirs())
            for (parent in directories) File(dir, parent).mkdirs()
            for ((name, source) in links) Files.createSymbolicLink(File(dir, name).toPath(), source.toPath())
            if (csv == null) return
            // 非空 PC 清单会抢在 CSV 前面。只创建新文件，绝不通过已有链接截断原始清单。
            Files.createFile(File(dir, "modfiles.txt").toPath())
            Files.write(File(dir, "filelist.csv").toPath(), csv, CREATE_NEW)
        }
    }

    private fun manifest(files: Map<String, File>, replacements: Map<String, File>): ByteArray {
        val mapped = mutableSetOf<String>()
        // Spine 仍按原逻辑 PNG 路径查找，第二列指向物理 DDS。
        val out = StringBuilder()
        files.getValue("filelist.csv").forEachLine { row ->
            val name = row.substringBefore(',')
            val dds = replacements[name]
            when {
                dds != null -> {
                    check(Files.isRegularFile(dds.toPath(), NOFOLLOW_LINKS)) { "贴图缓存缺失：$name" }
                    check(mapped.add(name) && row == "$name,,${files.getValue(name).length()}") {
                        "贴图清单已变化：$name"
                    }
                    out.appendLine("$name,${physical(name)},${dds.length()}")
                }
                name == "modfiles.txt" -> out.appendLine("modfiles.txt,,0")
                else -> out.appendLine(row)
            }
        }
        check(mapped == replacements.keys) { "贴图清单缺少映射" }
        return out.toString().toByteArray()
    }
}
