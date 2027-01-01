package moe.ddlauncher

import java.io.File
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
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
 *    启动器也能预转换（ModPreconvert，反射调同一个 prepare），但只负责给缺标记的
 *    mod 补第一次转换；游戏启动时仍会完整校验全部 mod。
 */
class ModRepo {

    companion object {
        const val DISABLED_PREFIX = ".darkest-disabled-"

        fun logicalId(dir: File): String = dir.name.removePrefix(DISABLED_PREFIX)

        /** 即使外部文件管理器改了 project.xml，也只看隐藏前缀判断运行时是否会扫描。 */
        fun hiddenByLauncher(dir: File): Boolean = dir.name.startsWith(DISABLED_PREFIX)
    }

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
        return sorted(list)
    }

    internal fun sorted(mods: List<ModInfo>) = mods.sortedWith(
        compareBy<ModInfo> { !it.enabled }.thenBy { it.originalName.lowercase(Locale.ROOT) }
    )

    /** 普通开关只改目录名和清单后缀。按实际位置重读图标、清单和转换状态。 */
    internal fun afterToggle(previous: ModInfo, enabled: Boolean): ModInfo? {
        val root = Game.modsDir()
        val visible = File(root, previous.id)
        val dir = if (visible.isDirectory) visible else File(root, DISABLED_PREFIX + previous.id)
        val mod = read(dir, previous.id, File(Game.switchMarks(), previous.id).isFile) ?: return null
        if (mod.enabled != enabled) return null
        return mod.copy(customName = previous.customName, fileCount = previous.fileCount, sizeBytes = previous.sizeBytes)
    }

    /** 仅用于首页的文件数和容量。深层变更由定期统计、下拉刷新或实际启动扫描重新读取。 */
    internal fun withCounts(mods: List<ModInfo>, previous: List<ModInfo>): List<ModInfo> {
        if (previous.isEmpty()) return mods
        val old = previous.associateBy { it.id }
        return mods.map { mod ->
            val prior = old[mod.id] ?: return@map mod
            if (prior.dir == mod.dir && prior.modified == mod.modified && prior.enabled == mod.enabled &&
                prior.prepared == mod.prepared && prior.iconVersion == mod.iconVersion && prior.fileCount >= 0) {
                mod.copy(fileCount = prior.fileCount, sizeBytes = prior.sizeBytes)
            } else mod
        }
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

        val icon = sequenceOf(meta.previewIcon, "preview_icon.png", "preview_icon.dds", "preview_icon.jpg")
            .filterNotNull().distinct().map { File(dir, it) }.firstOrNull { it.isFile }
        val iconVersion = icon?.let {
            runCatching {
                val attrs = Files.readAttributes(it.toPath(), BasicFileAttributes::class.java)
                "${attrs.lastModifiedTime().toMillis()}:${attrs.size()}"
            }.getOrNull()
        }.orEmpty()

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
            iconVersion = iconVersion,
            // 运行时跳过顶层点开头的目录：隐藏目录里即便残留 project.xml 也绝不能算已启用，
            // 否则启动前目录对齐会因 m.enabled == want 而跳过恢复目录名。
            enabled = !hiddenByLauncher(dir) && xml == on,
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
                    // 此时目录已经从 info.dir 改名到 visible：必须把 visible 改回原路径，
                    // 用 info.dir.renameTo(visible) 永远不可能成功（旧路径已不存在）。
                    if (visible.isDirectory && !info.dir.exists()) runCatching { visible.renameTo(info.dir) }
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
        // 只有启动检查才计算。无可靠时间戳、无移植层标记时不返回该 MOD 的快照。
        val stamps: Map<String, String>,
        // 仅启用贴图增强时复用启动扫描的真实文件名和长度，避免反复跨 FUSE 遍历。
        val textureFiles: Map<String, Map<String, Long>> = emptyMap(),
    )

    /** 启动时已在 IO 线程。最多两批并行读取独立的 MOD，全部成功后才交给镜像和容量检查。 */
    internal suspend fun analyzeTextures(enabled: List<ModInfo>, mode: TextureLab.Mode): Analysis {
        if (mode == TextureLab.Mode.STOCK || enabled.isEmpty()) return Analysis(emptyMap(), emptyMap())
        return coroutineScope {
            if (enabled.size == 1) return@coroutineScope analyze(enabled, mode) { ensureActive() }
            val (a, b) = enabled.chunked((enabled.size + 1) / 2).map { batch ->
                async { analyze(batch, mode) { ensureActive() } }
            }.awaitAll()
            Analysis(a.stats + b.stats, a.stamps + b.stamps, a.textureFiles + b.textureFiles)
        }
    }

    /**
     * 每个文件只做一次 lstat，避免在外部存储上反复查询类型和大小。
     * 首页按需统计全部 MOD，启动只传入当前存档启用的目录。扫描失败必须上报，
     * 否则一个无权读取的目录会被当成空目录，后续记录也会漏掉它提供的文件。
     */
    internal fun analyze(
        mods: List<ModInfo>,
        textureMode: TextureLab.Mode = TextureLab.Mode.STOCK,
        checkpoint: () -> Unit = {},
    ): Analysis {
        val stats = HashMap<String, Stats>()
        val stamps = HashMap<String, String>()
        val textureFiles = mutableMapOf<String, Map<String, Long>>()
        // 只有 ASTC 编码缓存使用文件树指纹。按需扩容仍核对清单与磁盘长度。
        val marks = if (textureMode == TextureLab.Mode.ASTC && android.os.Build.VERSION.SDK_INT >= 27)
            Game.switchMarks() else null
        val buffer by lazy { ByteArray(64 * 1024) }
        for (m in mods) {
            var files = 0
            var bytes = 0L
            // API 26 的 stat 只精确到秒，无法安全识别同秒等长的文件改动，保留原版校验。
            val mark = marks?.let { File(it, m.id) }?.takeIf { m.enabled && it.isFile }
            val digest = mark?.let { java.security.MessageDigest.getInstance("SHA-256") }
            var lists = 0
            val snapshot = if (textureMode != TextureLab.Mode.STOCK && m.enabled)
                linkedMapOf<String, Long>() else null
            val prefixLength = m.dir.path.length + 1
            walk(m.dir, digest != null, checkpoint) { f, stat ->
                files++
                bytes += stat.st_size
                if (snapshot == null) return@walk
                // 镜像只能使用 listFiles 读到的原始相对路径，不能归一化文件名中的反斜杠。
                val name = f.path.substring(prefixLength)
                snapshot[name] = stat.st_size
                if (digest != null && android.os.Build.VERSION.SDK_INT >= 27) {
                    val rel = name.replace('\\', '/')
                    digest.update(rel.toByteArray())
                    digest.update(0.toByte())
                    if (rel == "project.xml" || rel == "modfiles.txt" || rel == "filelist.csv") {
                        // 移植层会重写清单，即使内容完全相同。读内容避免每次误判变化。
                        if (rel != "project.xml") lists++
                        digest.updateFile(f, buffer)
                    } else {
                        // 即使解压工具还原了 mtime，原位改写会变 ctime，替换文件会变 inode。
                        val stamp = "${stat.st_ino}:${stat.st_size}:${stat.st_mtim.tv_sec}:" +
                            "${stat.st_mtim.tv_nsec}:${stat.st_ctim.tv_sec}:${stat.st_ctim.tv_nsec}"
                        digest.update(stamp.toByteArray())
                    }
                    digest.update(0.toByte())
                }
            }
            stats[m.id] = Stats(files, bytes)
            if (snapshot != null) textureFiles[m.id] = snapshot
            if (digest != null && lists == 2) {
                digest.updateFile(mark, buffer)
                stamps[m.id] = android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
            }
        }
        return Analysis(
            stats = stats,
            stamps = stamps,
            textureFiles = textureFiles,
        )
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

    private fun walk(root: File, stableOrder: Boolean, checkpoint: () -> Unit, onFile: (File, StructStat) -> Unit) {
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        var guard = 0
        while (stack.isNotEmpty()) {
            checkpoint()
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: throw IOException("无法读取 MOD 目录：${dir.name}")
            // 仅文件树指纹依赖稳定顺序，首页统计和按需扩容无需排序。
            if (stableOrder) children.sortBy { it.name }
            for (c in children) {
                if (++guard > 250_000) throw IOException("MOD 文件过多：${root.name}")
                if (guard % 32 == 0) checkpoint()
                if (c.name.startsWith(".port-") || c.name == ".DS_Store" || c.name == "Thumbs.db") continue
                val stat = Os.lstat(c.path)
                if (OsConstants.S_ISDIR(stat.st_mode)) stack.addLast(c)
                else if (OsConstants.S_ISREG(stat.st_mode)) onFile(c, stat)
            }
        }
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
