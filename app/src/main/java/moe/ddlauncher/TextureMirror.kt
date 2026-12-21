package moe.ddlauncher

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** 仅供原生 nxMods 读取。Java 的 NxMods.prepareAll 仍维护原目录，永远看不到缓存清单。 */
internal object TextureMirror {
    // 镜像内有指向用户资源的链接，清理时禁止跟随，尤其不能用 File.deleteRecursively()。
    fun remove(root: File) {
        if (!root.exists()) return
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

    fun build(dir: File, files: Map<String, File>, replacements: Map<String, File>) {
        check(dir.mkdirs())
        for ((relative, source) in files) {
            if (replacements.isNotEmpty() && (relative == "modfiles.txt" || relative == "filelist.csv")) continue
            val dds = replacements[relative]
            val target = File(dir, if (dds == null) relative else physical(relative))
            target.parentFile!!.mkdirs()
            Files.createSymbolicLink(target.toPath(), (dds ?: source).toPath())
        }
        if (replacements.isEmpty()) return

        // 非空的 PC 清单会抢在 CSV 前面，且不支持别名：写 PNG 仍读原图，写 DDS 则
        // 失去逻辑 PNG 的覆盖。只在私有镜像中创建空清单，让 NX 按 filelist.csv 加载。
        // 原始 MOD 的清单仍由 NxMods 维护，任何情况下都不要通过链接清空它。
        check(File(dir, "modfiles.txt").createNewFile())
        val mapped = mutableSetOf<String>()
        // Spine 仍按原逻辑 PNG 路径查找，第二列指向物理 DDS。
        File(dir, "filelist.csv").bufferedWriter().use { out ->
            files.getValue("filelist.csv").forEachLine { row ->
                val name = row.substringBefore(',')
                val dds = replacements[name]
                when {
                    dds != null -> {
                        check(mapped.add(name) && row == "$name,,${files.getValue(name).length()}") {
                            "贴图清单已变化：$name"
                        }
                        out.appendLine("$name,${physical(name)},${dds.length()}")
                    }
                    name == "modfiles.txt" -> out.appendLine("modfiles.txt,,0")
                    else -> out.appendLine(row)
                }
            }
        }
        check(mapped == replacements.keys) { "贴图清单缺少映射" }
    }
}
