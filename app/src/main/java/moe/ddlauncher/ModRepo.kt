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
 *  - 游戏只在文件夹里存在 project.xml 时才把它当 mod；移植层仍会准备禁用目录。
 *    因此「禁用」同时改 project.xml.off 并把处于顶层、未隐藏的 MOD 目录前缀为
 *    `.darkest-disabled-`，让运行时的顶层点目录过滤跳过整棵目录树。原目录名存回
 *    ModInfo，启动器和存档顺序仍然认为它没改名；启用时恢复目录前缀和 project.xml。
 *  - 游戏启动时会跑 NxMods.prepareAll()，把 PC 格式 mod 转成手机版并写 .port-switch 指纹；
 *    启动器现在也能预转换（ModPreconvert，反射调同一个 prepare），启动前就转好，
 *    引擎看到指纹直接跳过。
 */
class ModRepo {

    companion object {
        const val DISABLED_PREFIX = ".darkest-disabled-"

        fun logicalId(dir: File): String = dir.name.removePrefix(DISABLED_PREFIX)

        /** 即使外部文件管理器改了 project.xml，也只看隐藏前缀判断运行时是否会扫描。 */
        fun hiddenByLauncher(dir: File): Boolean = dir.name.startsWith(DISABLED_PREFIX)
    }

    private val metadataNames = setOf(
        "project.xml", "project.xml.off", "project.xml.broken",
        "modfiles.txt", "modfiles.txt.pc", "filelist.csv",
        "preview_icon.png", "preview_icon.dds", "preview_icon.jpg",
        "modinfo.json", "readme", "introduce.txt",
        "layout_keys.txt", "base_png.txt",
    )

    /** 资源类的确定性覆盖：引擎按存档加载顺序取优先级最高的那份，
     *  属于正常用法（汉化、UI 皮肤、贴图包），不算会出问题的「冲突」。 */
    private val assetExts = setOf(
        "dds", "png", "jpg", "jpeg", "tga", "pvr", "astc", "webp", "bmp",
        "atlas", "skel", "mp3", "ogg", "wav", "fmod", "fsb", "bank",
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
            val hidden = child.name.startsWith(DISABLED_PREFIX)
            val name = if (hidden) child.name.removePrefix(DISABLED_PREFIX) else child.name
            if (!hidden && child.name.startsWith(".")) continue
            if (name.isBlank()) continue
            val legacy = File(root, name)
            // 同类物理目录并存时不能凭逻辑同名导回两个，留下前缀名供人工恢复。
            if (hidden && legacy.exists()) continue
            val info = read(child, name, File(marks, name).isFile) ?: continue
            list.add(info)
        }
        return list.sortedWith(
            compareBy<ModInfo> { !it.enabled }.thenBy { it.displayName.lowercase(Locale.ROOT) }
        )
    }

    private fun read(dir: File, name: String, prepared: Boolean): ModInfo? {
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
            logicalName = name,
        )
    }

    /** 启用 = 恢复隐藏的目录前缀和 project.xml；禁用 = 标记 project.xml.off 并隐藏顶层目录。 */
    fun setEnabled(info: ModInfo, enabled: Boolean): Boolean {
        val root = Game.modsDir()
        val on = File(info.dir, "project.xml")
        val off = File(info.dir, "project.xml.off")
        return if (enabled) {
            if (!hiddenByLauncher(info.dir)) {
                // 外部搬入的可见目录或仍用旧开关的目录不因点启用而被改成隐藏。
                when {
                    on.isFile -> true
                    off.isFile -> off.renameTo(on)
                    else -> false
                }
            } else {
                val visible = File(root, logicalId(info.dir))
                // 名称被外部占用（或同名目录并存）时不要覆盖。
                if (visible.exists()) return false
                if (!info.dir.renameTo(visible)) return false
                val targetOn = File(visible, "project.xml")
                val targetOff = File(visible, "project.xml.off")
                if (targetOn.isFile || (targetOff.isFile && targetOff.renameTo(targetOn))) true
                else {
                    info.dir.renameTo(visible)
                    false
                }
            }
        } else {
            val marked = when {
                off.isFile -> true
                on.isFile -> on.renameTo(off)
                else -> false
            }
            // 旧禁用目录没有 project.xml.off 时，维持现有扫描行为；文件改名失败也不隐藏，
            // 否则丢失 project.xml 的目录会被扫描跳过，用户就看不到失败原因。
            if (!marked) return false
            if (info.dir.parentFile != root || info.dir.name.startsWith(DISABLED_PREFIX)) return true
            val hidden = File(root, DISABLED_PREFIX + info.dir.name)
            // 前缀只用于排重。另一个隐藏目录同名时不要跨目录覆盖或隐藏两份。
            if (hidden.exists() || !info.dir.renameTo(hidden)) return true
            true
        }
    }

    /** 兼容只改了 project.xml 后缀的旧禁用项：启动前让它们也进入运行时跳过的隐藏目录。 */
    fun hideLegacyDisabled(): Int {
        val root = Game.modsDir()
        if (!root.isDirectory) return 0
        var moved = 0
        for (dir in root.listFiles().orEmpty()) {
            if (!dir.isDirectory || dir.name.startsWith(".")) continue
            val on = File(dir, "project.xml")
            val off = File(dir, "project.xml.off")
            if (on.isFile || !off.isFile) continue
            val hidden = File(root, DISABLED_PREFIX + dir.name)
            if (hidden.exists()) continue
            if (dir.renameTo(hidden)) moved++
        }
        return moved
    }

    fun delete(info: ModInfo): Boolean {
        val ok = deleteTree(info.dir)
        File(Game.switchMarks(), info.id).delete()
        deleteTree(File(Game.nxOriginals(), info.id))
        return ok
    }

    data class Stats(val files: Int, val bytes: Long)

    data class Analysis(
        val stats: Map<String, Stats>,
        val dataOverrides: List<DataOverride>,
        // 只有启动检查才计算。无可靠时间戳、无移植层标记时不返回该 MOD 的快照。
        val stamps: Map<String, String>,
        /** 按路径计数。资源覆盖和移植层合并另列，不混入数据文件列表。 */
        val overlaps: OverlapCounts = OverlapCounts(),
        /** 启用了多个相同 <Title> 的目录：游戏按 Title 登记 mod，存档里只会启用其中一个。 */
        val duplicateTitles: List<String> = emptyList(),
        // 仅启用贴图增强时复用启动扫描的真实文件名和长度，避免反复跨 FUSE 遍历。
        val textureFiles: Map<String, Map<String, Long>> = emptyMap(),
    )

    /** 只计入有不同内容的路径。 */
    data class OverlapCounts(
        val assets: Int = 0,
        val merged: Int = 0,
    )

    /** 目录 ID 标识来源，显示名和先后顺序跟随当前存档，不必为改名、拖动再扫磁盘。 */
    fun orderedOverrides(dataOverrides: List<DataOverride>, ordered: List<ModInfo>): List<DataOverride> {
        if (dataOverrides.isEmpty()) return emptyList()
        val rank = ordered.withIndex().associate { it.value.id to it.index }
        val duplicates = ordered.groupingBy { it.displayName }.eachCount()
        return dataOverrides.map { c ->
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
     * 否则一个无权读取的目录会被当成空目录，后续记录也会漏掉它提供的文件。
     */
    fun analyze(mods: List<ModInfo>, forLaunch: Boolean = false, collectTextures: Boolean = false): Analysis {
        val stats = HashMap<String, Stats>()
        val stamps = HashMap<String, String>()
        val textureFiles = mutableMapOf<String, Map<String, Long>>()
        val owners = HashMap<String, MutableList<Pair<ModInfo, File>>>()
        val checkOverlaps = mods.count { it.enabled } >= 2
        val bufferA = ByteArray(64 * 1024)
        for (m in mods) {
                        var files = 0
            var bytes = 0L
            val mark = File(Game.switchMarks(), m.id)
            // API 26 的 stat 只精确到秒，无法安全识别同秒等长覆盖，保留原版校验。
            val digest = if (forLaunch && android.os.Build.VERSION.SDK_INT >= 27 && mark.isFile)
                java.security.MessageDigest.getInstance("SHA-256") else null
            var lists = 0
            val snapshot = if (forLaunch && collectTextures) linkedMapOf<String, Long>() else null
            walk(m.dir) { f, stat ->
                files++
                bytes += stat.st_size
                if (!m.enabled) return@walk
                val rel = relative(m.dir, f) ?: return@walk
                // 镜像只能使用 listFiles 读到的原始相对路径，不能归一化文件名中的反斜杠。
                snapshot?.put(f.path.substring(m.dir.path.length + 1), stat.st_size)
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
                if (!checkOverlaps) return@walk
                // 只用相对 MOD 根目录的完整文件路径匹配。不同英雄各自的 skills.json
                // 可以同时存在。必须在统计和启动快照之后筛选，不能让无关文件逃过预转换检查。
                owners.getOrPut(rel.lowercase(Locale.ROOT)) { ArrayList() }.add(m to f)
            }
            stats[m.id] = Stats(files, bytes)
            if (snapshot != null) textureFiles[m.id] = snapshot
            if (digest != null && lists == 2) {
                digest.updateFile(mark, bufferA)
                stamps[m.id] = android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
            }
        }
        val titles = duplicateTitles(mods)
        val bufferB = ByteArray(bufferA.size)
        var assets = 0
        var merged = 0
        val dataOverrides = ArrayList<DataOverride>()
        for ((path, list) in owners) {
            if (list.size < 2) continue
            val kind = fileKind(path) ?: continue
            // Title 是存档的登记名。只在这一条路径的提供者都属于同一个登记名时跳过。
            // 不能用“每个 Title 都出现在重名列表里”代替相等判断，A/A 和 B/B 仍是两组。
            val first = list.first()
            if (list.all { it.first.titleKey == first.first.titleKey }) continue
            // 只读同路径的候选文件。相同副本很常见，即使长度、头尾都一样也要核对中间。
            // 单个文件读失败不能证明内容不同，也不应清空其他文件的分析结果。
            val different = try {
                list.drop(1).any { !sameFileContent(first.second, it.second, bufferA, bufferB) }
            } catch (_: IOException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
            if (!different) continue
            when (kind) {
                FileKind.ASSET -> assets++
                FileKind.MERGED -> merged++
                FileKind.DATA -> dataOverrides.add(DataOverride(path, emptyList(), list.map { it.first.id }.distinct()))
            }
        }
        dataOverrides.sortWith(compareByDescending<DataOverride> { it.ids.size }.thenBy { it.path })
        val analysis = Analysis(
            stats = stats,
            dataOverrides = orderedOverrides(dataOverrides, mods),
            stamps = stamps,
            overlaps = OverlapCounts(assets, merged),
            duplicateTitles = titles.toList(),
            textureFiles = textureFiles,
        )
        return analysis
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

    /** 启用了多个目录、且 project.xml 的 <Title> 相同的那些 Title。 */
    fun duplicateTitles(mods: List<ModInfo>): Set<String> =
        mods.filter { it.enabled }
            .groupingBy { it.titleKey }
            .eachCount()
            .filter { it.value > 1 }
            .keys

    private enum class FileKind { DATA, ASSET, MERGED }

    /**
     * 只分类已经发现多个来源的路径。未知扩展名、说明文档和生成清单没有可靠的
     * 数据覆盖语义，不能让它们落入兜底分支。传入的路径已用 Locale.ROOT 统一大小写。
     */
    private fun fileKind(path: String): FileKind? {
        val leaf = path.substringAfterLast('/')
        if (leaf in metadataNames || leaf.startsWith("._") || leaf.contains("preview_icon")) return null
        val ext = leaf.substringAfterLast('.', "")
        val dirs = path.split('/').dropLast(1)
        if ("fonts" in dirs) return null

        // .layout.darkest 也以 .darkest 结尾。先识别移植层合并的布局和译文，再排除平台
        // 目录内的其他文件。先过滤 localization 或 scripts/layout 会使合并统计始终漏项。
        val scriptLayout = "/scripts/layout/" in "/$path"
        return when {
            leaf.endsWith(".layout.darkest") || (scriptLayout && ext == "darkest") ||
                leaf.endsWith(".string_table.xml") || ext == "loc2" || ext == "loc" -> FileKind.MERGED
            scriptLayout || "localization" in dirs || "iphone" in dirs || "ipad" in dirs -> null
            ext in assetExts -> FileKind.ASSET
            ext == "json" || ext == "darkest" -> FileKind.DATA
            else -> null
        }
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
