package moe.ddlauncher

import java.io.File
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.IOException
import java.util.Locale

/**
 * mod 目录的读写都在这里。
 *
 * 关键事实（从游戏 dex / 原生库确认）：
 *  - 游戏只在文件夹里存在 project.xml 时才把它当 mod  → 所以「禁用」= 把 project.xml 改名，
 *    这是全量可逆的，不动游戏私有存档，也不需要 root。
 *  - 游戏启动时会跑 NxMods.prepareAll()，把 PC 格式 mod 转成手机版并写 .port-switch 指纹；
 *    启动器现在也能预转换（ModPreconvert，反射调同一个 prepare），启动前就转好，
 *    引擎看到指纹直接跳过。
 */
class ModRepo {

    private val metadataNames = setOf(
        "project.xml", "project.xml.off", "project.xml.broken",
        "modfiles.txt", "modfiles.txt.pc", "filelist.csv",
        "preview_icon.png", "preview_icon.dds", "preview_icon.jpg",
        "modinfo.json", "readme", "introduce.txt",
    )

    fun ensureDir() {
        val root = Game.modsDir()
        if (!root.isDirectory) root.mkdirs()
        val noMedia = File(root, ".nomedia")
        if (!noMedia.exists()) runCatching { noMedia.createNewFile() }
    }

    /**
     * 只读元数据（project.xml、图标是否存在、开关状态），不遍历 mod 里的文件。
     *
     * 每个 mod 少则几十、多则上千个文件，在 Android 的外部存储上每次 stat 都要过 FUSE，
     * 34 个 mod 走一圈接近 1 秒 —— 那是首屏「卡一下」的另一半原因。
     * 文件数和体积交给 [analyze] 在后台补，界面上先显示「统计中」。
     */
    fun scan(strict: Boolean = false): List<ModInfo> {
        val root = Game.modsDir()
        val children = root.listFiles() ?: run {
            if (strict) throw IOException("无法读取 MOD 目录，请检查存储权限后刷新。")
            return emptyList()
        }
        val marks = Game.switchMarks()
        val list = ArrayList<ModInfo>()
        for (child in children) {
            if (!child.isDirectory) continue
            if (child.name.startsWith(".")) continue
            val info = read(child, File(marks, child.name).isFile) ?: continue
            list.add(info)
        }
        return list.sortedWith(
            compareBy<ModInfo> { !it.enabled }.thenBy { it.displayName.lowercase(Locale.ROOT) }
        )
    }

    private fun read(dir: File, prepared: Boolean): ModInfo? {
        val on = File(dir, "project.xml")
        val off = File(dir, "project.xml.off")
        val xml = when {
            on.isFile -> on
            off.isFile -> off
            else -> null
        }
        val looksLikeMod = xml != null || Game.DATA_DIRS.any { File(dir, it).isDirectory }
        if (!looksLikeMod) return null

        val notes = ArrayList<String>()
        var meta = ProjectXml.Meta()
        if (xml != null) {
            try {
                meta = ProjectXml.meta(ProjectXml.readText(xml))
            } catch (t: Throwable) {
                notes.add("project.xml 读不动：${t.message ?: t.javaClass.simpleName}")
            }
            if (meta.title.isBlank()) notes.add("project.xml 里没有 Title")
        } else {
            notes.add("缺 project.xml")
        }

        if (File(dir, "project.xml.broken").isFile) notes.add("曾被移植层判定为损坏（留了 project.xml.broken）")
        if (File(dir, "modfiles.txt.pc").isFile) notes.add("modfiles.txt 已按 PC 清单备份")

        var icon = meta.previewIcon?.let { File(dir, it) }?.takeIf { it.isFile }
        if (icon == null) {
            icon = listOf("preview_icon.png", "preview_icon.dds", "preview_icon.jpg")
                .map { File(dir, it) }
                .firstOrNull { it.isFile }
        }

        // 文件数和体积留给 analyze() 在后台补（-1 = 还没统计），别在这里遍历目录
        val files = -1
        val bytes = -1L

        return ModInfo(
            dir = dir,
            title = meta.title,
            version = meta.version,
            workshopId = meta.workshopId,
            language = meta.language,
            tags = meta.tags,
            description = meta.description,
            iconFile = icon,
            enabled = on.isFile,
            prepared = prepared,
            fileCount = files,
            sizeBytes = bytes,
            modified = dir.lastModified(),
            notes = notes,
        )
    }

    /** 启用 = 恢复 project.xml；禁用 = 改名 project.xml.off（游戏就不再认得这个文件夹） */
    fun setEnabled(info: ModInfo, enabled: Boolean): Boolean {
        val on = File(info.dir, "project.xml")
        val off = File(info.dir, "project.xml.off")
        return if (enabled) {
            when {
                on.isFile -> true
                off.isFile -> off.renameTo(on)
                else -> false
            }
        } else {
            when {
                off.isFile -> true
                on.isFile -> on.renameTo(off)
                else -> false
            }
        }
    }

    fun delete(info: ModInfo): Boolean {
        val ok = deleteTree(info.dir)
        File(Game.switchMarks(), info.dir.name).delete()
        deleteTree(File(Game.nxOriginals(), info.dir.name))
        return ok
    }

    data class Stats(val files: Int, val bytes: Long)

    data class Analysis(
        val stats: Map<String, Stats>,
        val conflicts: List<Conflict>,
        // 只有启动检查才计算。无可靠时间戳、无移植层标记时不返回该 MOD 的快照。
        val stamps: Map<String, String>,
    )

    /** 目录 ID 决定是否冲突，显示名和先后顺序跟随当前存档，不必为改名、拖动再扫磁盘。 */
    fun orderedConflicts(conflicts: List<Conflict>, ordered: List<ModInfo>): List<Conflict> {
        if (conflicts.isEmpty()) return emptyList()
        val rank = ordered.withIndex().associate { it.value.id to it.index }
        val duplicates = ordered.groupingBy { it.displayName }.eachCount()
        return conflicts.map { c ->
            val ids = c.ids.sortedBy { rank[it] }
            val labels = ids.map { id ->
                val name = rank[id]?.let { ordered[it].displayName } ?: id
                if ((duplicates[name] ?: 0) > 1) "$name [$id]" else name
            }
            c.copy(mods = labels, ids = ids)
        }
    }

    /**
     * 每个文件只做一次 lstat，避免在外部存储上反复查询类型和大小。
     * 首页按需统计全部 MOD，启动只传入当前存档启用的目录。扫描失败必须上报，
     * 否则一个无权读取的目录会被当成空目录，后续记录也会错误地显示没有冲突。
     */
    fun analyze(mods: List<ModInfo>, forLaunch: Boolean = false): Analysis {
        val stats = HashMap<String, Stats>()
        val stamps = HashMap<String, String>()
        val owners = HashMap<String, MutableList<Pair<String, File>>>()
        val checkConflicts = mods.count { it.enabled } >= 2
        val bufferA = ByteArray(64 * 1024)
        for (m in mods) {
            var files = 0
            var bytes = 0L
            val mark = File(Game.switchMarks(), m.id)
            // API 26 的 stat 只精确到秒，无法安全识别同秒等长覆盖，保留原版校验。
            val digest = if (forLaunch && android.os.Build.VERSION.SDK_INT >= 27 && mark.isFile)
                java.security.MessageDigest.getInstance("SHA-256") else null
            var lists = 0
            walk(m.dir) { f, stat ->
                files++
                bytes += stat.st_size
                if (!m.enabled) return@walk
                val rel = relative(m.dir, f) ?: return@walk
                if (digest != null && android.os.Build.VERSION.SDK_INT >= 27) {
                    digest.update(rel.toByteArray())
                    digest.update(0.toByte())
                    if (rel == "project.xml" || rel == "modfiles.txt" || rel == "filelist.csv") {
                        // 移植层会重写清单，即使内容完全相同。读内容避免每次误判变化。
                        if (rel != "project.xml") lists++
                        digest.updateFile(f, bufferA)
                    } else {
                        // 即使解压工具还原了 mtime，原位改写会变 ctime，替换文件会变 inode。
                        val stamp = "${stat.st_ino}:${stat.st_size}:${stat.st_mtim.tv_sec}:" +
                            "${stat.st_mtim.tv_nsec}:${stat.st_ctim.tv_sec}:${stat.st_ctim.tv_nsec}"
                        digest.update(stamp.toByteArray())
                    }
                    digest.update(0.toByte())
                }
                if (!checkConflicts) return@walk
                val lower = rel.lowercase(Locale.ROOT)
                val leaf = lower.substringAfterLast('/')
                if (leaf in metadataNames || leaf.startsWith("._") || leaf == ".ds_store" ||
                    leaf == "thumbs.db" || lower.endsWith(".md") || leaf == "readme.txt") return@walk
                owners.getOrPut(lower) { ArrayList() }.add(m.id to f)
            }
            stats[m.id] = Stats(files, bytes)
            if (digest != null && lists == 2) {
                digest.updateFile(mark, bufferA)
                stamps[m.id] = android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
            }
        }
        val conflicts = findConflicts(owners, mods)
        return Analysis(stats, conflicts, stamps)
    }

    private fun java.security.MessageDigest.updateFile(file: File, buffer: ByteArray) {
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                update(buffer, 0, n)
            }
        }
    }

    private fun findConflicts(
        owners: Map<String, List<Pair<String, File>>>,
        mods: List<ModInfo>,
    ): List<Conflict> {
        // 只读不同 MOD 提供的同路径候选。大贴图的头尾可能相同，中间像素仍不同。
        // 缓冲区按扫描复用，内存开销不随贴图大小增加。
        val bufferA = ByteArray(64 * 1024)
        val bufferB = ByteArray(bufferA.size)
        val conflicts = owners.mapNotNull { (path, list) ->
            if (list.size < 2) return@mapNotNull null
            val ids = list.map { it.first }.distinct()
            if (ids.size < 2) return@mapNotNull null
            val first = list.first().second
            if (list.drop(1).all { sameFileContent(first, it.second, bufferA, bufferB) }) return@mapNotNull null
            Conflict(path, emptyList(), path.endsWith(".darkest") || path.endsWith(".json"), ids)
        }.sortedWith(compareByDescending<Conflict> { it.ids.size }.thenBy { it.path })
        return orderedConflicts(conflicts, mods)
    }

    private fun sameFileContent(a: File, b: File, left: ByteArray, right: ByteArray): Boolean {
        if (a.length() != b.length()) return false
        a.inputStream().use { x ->
            java.io.DataInputStream(b.inputStream()).use { y ->
                while (true) {
                    val n = x.read(left)
                    if (n < 0) return y.read() == -1
                    y.readFully(right, 0, n)
                    for (i in 0 until n) if (left[i] != right[i]) return false
                }
            }
        }
    }

    private fun walk(root: File, onFile: (File, StructStat) -> Unit) {
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        var guard = 0
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: throw IOException("无法读取 MOD 目录：${dir.name}")
            // 文件系统不保证枚举顺序。对同一目录稳定排序，避免两次检查产生无意义的差异。
            for (c in children.sortedBy { it.name }) {
                if (++guard > 250_000) throw IOException("MOD 文件过多：${root.name}")
                if (c.name.startsWith(".port-") || c.name == ".DS_Store" || c.name == "Thumbs.db") continue
                val stat = Os.lstat(c.path)
                if (OsConstants.S_ISDIR(stat.st_mode)) stack.addLast(c)
                else if (OsConstants.S_ISREG(stat.st_mode)) onFile(c, stat)
            }
        }
    }

    private fun relative(root: File, file: File): String? {
        val r = root.absolutePath.trimEnd('/')
        val f = file.absolutePath
        if (!f.startsWith("$r/")) return null
        return f.substring(r.length + 1).replace('\\', '/')
    }

    fun deleteTree(file: File): Boolean {
        if (!file.exists()) return true
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteTree(it) }
        }
        return file.delete()
    }

    /** 给新建的 mod 目录取一个不重名的名字 */
    fun uniqueName(base: String): String {
        var name = base
        var i = 2
        while (File(Game.modsDir(), name).exists()) {
            name = "$base ($i)"
            i++
        }
        return name
    }

    fun humanSize(bytes: Long): String = when {        bytes >= 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0)
        bytes >= 1024L * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
