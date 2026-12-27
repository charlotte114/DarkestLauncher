package moe.ddlauncher

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.ZipInputStream

/**
 * 数据包 = 游戏本体的 Switch romfs 资源（exefs/main + romfs + aoc + overlay）。
 *
 * 移植层的 NxActivity.data() 里有个分支：APK 里的数据文件 ≤1000 个时，改从这个目录读
 * （已实测：`nx: the APK carries 0 files of the data` → `nx: started true`）。
 * 所以本 APK 不带 assets/nx，全靠这里导入的数据。
 */
object DataPack {

    private const val PREFIX = "assets/nx/"
    private const val MARKER = "exefs/main"
    private const val VERSION_FILE = "pack-version.txt"

    /** 导入时顺手把包里的 AndroidManifest.xml 存一份（几 KB），以后能重新解析版本 */
    private const val MANIFEST_FILE = "pack-manifest.xml"

    /**
     * 数据包占用的空间。导入时就把解出来的字节数记下来，启动时直接读这个数，
     * 不用再遍历上万个文件 —— 那是首屏卡一下的主要原因。
     */
    private const val SIZE_FILE = "pack-size.txt"
    internal val TOP_DIRS = listOf("exefs", "romfs", "aoc", "overlay", "overlay_ru", "mods")
    internal val MANAGED = TOP_DIRS + listOf(VERSION_FILE, MANIFEST_FILE, SIZE_FILE)

    fun dir(context: Context): File = File(context.getExternalFilesDir(null), "nx")

    @Synchronized
    internal fun recoverInterrupted(context: Context) {
        val base = context.getExternalFilesDir(null) ?: error("外部存储不可用")
        DataPackSwap(base, { WideScreen.packReplaced(context) }).recover()
    }

    @Synchronized
    fun isInstalled(context: Context): Boolean = try {
        recoverInterrupted(context)
        File(dir(context), MARKER).isFile
    } catch (e: Exception) {
        DdLog.e(context, "pack", e)
        false
    }

    /** 只提取本次报错的条目，不触发整包导入或重置布局记录。 */
    internal fun readOriginals(context: Context, uri: Uri, targets: List<RepairTarget>): Map<String, ByteArray> {
        val resolver = context.contentResolver
        runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull()?.use { fd ->
            if (fd.statSize > 0) {
                val zip = runCatching { java.util.zip.ZipFile("/proc/self/fd/${fd.fd}") }.getOrNull()
                if (zip != null) return zip.use { PatchRecovery.readPack(it, targets) }
            }
        }
        val input = resolver.openInputStream(uri) ?: error("无法读取所选文件，请重新选择游戏安装包")
        return PatchRecovery.readPack(input, targets)
    }

    /**
     * 当前装着的这份数据包对应哪个游戏版本。
     * 优先读导入时记下的版本号；没有记录但存了清单，就重新解析一遍（解析器以后改进了也能自愈）；
     * 都拿不到就返回 null —— 界面显示「版本未知」，绝不拿启动器的 versionName 冒充。
     */
    fun version(context: Context): String? {
        val f = File(dir(context), VERSION_FILE)
        if (f.isFile) {
            val stored = runCatching { PackVersion.normalize(f.readText().trim()) }.getOrNull()
            if (stored != null) return stored
        }
        val manifest = File(dir(context), MANIFEST_FILE)
        if (!manifest.isFile) return null
        val bytes = runCatching { manifest.readBytes() }.getOrNull() ?: return null
        val parsed = PackVersion.fromManifest(bytes) ?: return null
        writeVersion(context, parsed)
        DdLog.i(context, "pack", "版本从存下的清单重新解析出来：$parsed")
        return parsed
    }

    private fun writeVersion(context: Context, value: String?) {
        val f = File(dir(context), VERSION_FILE)
        runCatching {
            if (value.isNullOrBlank()) f.delete() else f.writeText(value)
        }
    }

    private fun writeManifest(context: Context, bytes: ByteArray?) {
        val f = File(dir(context), MANIFEST_FILE)
        runCatching {
            if (bytes == null || bytes.isEmpty()) f.delete() else f.writeBytes(bytes)
        }
    }

    fun sizeOf(context: Context, checkpoint: () -> Unit = {}): Long {
        val root = dir(context)
        if (!root.isDirectory) return 0
        var total = 0L
        for (name in TOP_DIRS) total += treeSize(File(root, name), checkpoint)
        return total
    }

    /** 上次算好/导入时记下的容量，没有就 0（交给后台补算） */
    fun cachedSize(context: Context): Long {
        val f = File(dir(context), SIZE_FILE)
        if (!f.isFile) return 0L
        return runCatching { f.readText().trim().toLong() }.getOrDefault(0L)
    }

    fun storeSize(context: Context, bytes: Long) {
        if (bytes <= 0) return
        runCatching { File(dir(context), SIZE_FILE).writeText(bytes.toString()) }
    }

    private fun treeSize(root: File, checkpoint: () -> Unit): Long {
        if (!root.exists()) return 0
        var sum = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            checkpoint()
            val d = stack.removeLast()
            val kids = d.listFiles() ?: continue
            for ((i, k) in kids.withIndex()) {
                if (i % 32 == 0) checkpoint()
                if (k.isDirectory) stack.addLast(k) else sum += k.length()
            }
        }
        return sum
    }

    data class Progress(val bytes: Long, val entries: Int, val current: String)

    data class Result(val ok: Boolean, val message: String)

    /**
     * 在 Download（含一层子目录）里找一个可导入的数据包。
     * 不解压、只查 zip 中央目录里有没有 assets/nx/exefs/main，所以几 GB 的包也是秒级。
     * 命中后返回 File，交给 install() 走正常导入流程。
     */
    fun findInDownloads(): File? = downloadCandidates().firstOrNull()

    /** Download（顶层 + 一层子目录）里所有看着像数据包的文件，按修改时间倒序 */
    fun downloadCandidates(): List<File> {
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            ?: return emptyList()
        if (!dl.isDirectory) return emptyList()
        val files = ArrayList<File>()
        dl.listFiles()?.forEach { f ->
            if (f.isFile) files.add(f)
            else if (f.isDirectory) f.listFiles()?.filter { it.isFile }?.let { files.addAll(it) }
        }
        files.sortByDescending { it.lastModified() }
        return files.filter { f ->
            val name = f.name.lowercase(Locale.ROOT)
            (name.endsWith(".apk") || name.endsWith(".zip")) &&
                f.length() >= 64L * 1024 * 1024 && // 数据包至少几十 MB，跳过小文件
                looksLikeDataPack(f)
        }
    }

    /** 只读 zip 中央目录，看是否含游戏数据的标记文件 */
    private fun looksLikeDataPack(file: File): Boolean {
        return try {
            java.util.zip.ZipFile(file).use { zip ->
                zip.getEntry("${PREFIX}${MARKER}") != null
            }
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * 已经装好、但没有版本记录（早期版本导入的）：从 Download 里那份数据包补一次。
     * 只有当所有候选包认出来的版本一致时才补，避免张冠李戴。
     */
    fun recoverVersion(context: Context): String? {
        val candidates = downloadCandidates()
        if (candidates.isEmpty()) {
            DdLog.i(context, "pack", "版本缺失，Download 里没有候选包，无法补")
            return null
        }
        val found = candidates.map { it to versionFromFile(context, it) }
        val versions = found.mapNotNull { it.second.first }.distinct()
        val ver = if (versions.size == 1) versions[0] else null
        if (ver == null) {
            DdLog.i(
                context, "pack",
                "版本补齐失败：候选 ${candidates.size} 个，版本 ${versions.ifEmpty { listOf("都没认出来") }.joinToString()}"
            )
            return null
        }
        writeManifest(context, found.firstOrNull { it.second.first == ver }?.second?.second)
        writeVersion(context, ver)
        DdLog.i(context, "pack", "版本从 Download 里补齐：$ver")
        return ver
    }

    /** 只读 zip 里的清单 + 文件名，得出一个版本号；顺手把清单字节带回去存起来 */
    private fun versionFromFile(context: Context, file: File): Pair<String?, ByteArray?> {
        var manifest: ByteArray? = null
        runCatching {
            java.util.zip.ZipFile(file).use { zip ->
                val entry = zip.getEntry("AndroidManifest.xml")
                    ?: zip.entries().asSequence().firstOrNull {
                        it.name.substringAfterLast('/').equals("AndroidManifest.xml", true)
                    }
                if (entry != null) {
                    manifest = zip.getInputStream(entry).use { it.readBytes() }
                }
            }
        }.onFailure { DdLog.e(context, "pack", it) }
        val fromLevel = PackVersion.fromManifest(manifest)
        val fromName = PackVersion.fromFileName(file.name)
        DdLog.i(context, "pack", "读包 ${file.name}: 清单 ${manifest?.size ?: 0}B → ${fromLevel ?: "-"}，文件名 → ${fromName ?: "-"}")
        return (fromLevel ?: fromName) to manifest
    }

    /**
     * 从用户选的 APK / zip 里流式抽出 assets/nx 下的内容。
     * 不落地临时副本（3.6 GB 再复制一份太浪费），直接顺序读 zip 流。
     */
    @Synchronized
    fun install(
        context: Context,
        uri: Uri,
        onProgress: (Progress) -> Unit,
    ): Result {
        val base = context.getExternalFilesDir(null) ?: return Result(false, "外部存储不可用")
        val sourceName = displayName(context, uri)
        val pack = try {
            val swap = DataPackSwap(base, { WideScreen.packReplaced(context) })
            swap.install { staging ->
                val free = base.usableSpace
                check(free >= 4L * 1024 * 1024 * 1024) {
                    "剩余空间不足（需要约 4 GB，现在只有 ${gb(free)}）"
                }
                val input = context.contentResolver.openInputStream(uri)
                    ?: error("读不到这个文件（授权失效？）")
                extract(input, staging, sourceName, onProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DdLog.e(context, "pack", e)
            return Result(false, "导入失败：${e.message ?: e.javaClass.simpleName}")
        }
        DdLog.i(context, "pack", "导入完成 entries=${pack.entries} 清单=${pack.manifestBytes}B " +
            "版本=${pack.version ?: "未识别"} 文件名=$sourceName")
        onProgress(Progress(pack.bytes, pack.entries, "完成"))
        val verText = pack.version?.let { "，游戏 $it" } ?: "，版本未识别"
        return Result(true, "数据包已导入：${pack.entries} 个文件，${gb(pack.bytes)}$verText")
    }

    internal data class Extracted(val entries: Int, val bytes: Long, val version: String?, val manifestBytes: Int)

    /** 输入流只读一遍。每次导入共用一块缓冲，短读时凑满一块再写。 */
    internal fun extract(
        input: InputStream,
        staging: File,
        sourceName: String?,
        onProgress: (Progress) -> Unit = {},
    ): Extracted {
        var bytes = 0L
        var entries = 0
        var lastReport = 0L
        var manifest: ByteArray? = null
        var previousDir: File? = null
        val buffer = ByteArray(64 * 1024)
        val archive = ArchiveInput(input)
        val raw = BufferedInputStream(archive, 512 * 1024)
        ZipInputStream(raw).use { zip ->
            var totalEntries = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                totalEntries++
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                if (!name.startsWith(PREFIX)) {
                    if (manifest == null && name.substringAfterLast('/').equals("AndroidManifest.xml", true)) {
                        manifest = readCapped(zip, 8 shl 20)
                    }
                    continue
                }
                val rel = name.removePrefix(PREFIX)
                if (rel.substringBefore('/') !in TOP_DIRS) continue
                require('/' in rel && rel.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
                    "数据包路径不正确：$rel"
                }
                val target = File(staging, rel)
                val parent = requireNotNull(target.parentFile)
                if (parent != previousDir) {
                    check(parent.isDirectory || parent.mkdirs()) { "无法创建目录：${parent.name}" }
                    previousDir = parent
                }
                // 每个条目必须完整写入。重复文件、目录冲突、CRC 错误和空间不足均中止换入。
                Files.newOutputStream(target.toPath(), CREATE_NEW).use { out ->
                    var used = 0
                    while (true) {
                        val count = zip.read(buffer, used, buffer.size - used)
                        if (count < 0) break
                        used += count
                        if (used == buffer.size) {
                            out.write(buffer)
                            bytes += used
                            used = 0
                        }
                    }
                    if (used > 0) {
                        out.write(buffer, 0, used)
                        bytes += used
                    }
                }
                entries++
                val now = System.currentTimeMillis()
                if (now - lastReport > 400) {
                    lastReport = now
                    onProgress(Progress(bytes, entries, rel))
                }
            }
            require(totalEntries > 0) { "请选择有效的游戏 APK 或 ZIP 数据包" }
            // ZipInputStream 遇到下一项头部缺失也会返回 null。继续读完中央目录，防止恰好在条目边界截断。
            while (raw.read(buffer) != -1) { /* 只留末尾 */ }
            require(archive.complete(totalEntries)) { "压缩包不完整，请重新选择完整的游戏安装包" }
        }
        val engine = File(staging, MARKER)
        require(engine.isFile && engine.length() > 0) { "这个包里没有有效的 exefs/main，请选择游戏安装包" }
        require(File(staging, "romfs").isDirectory) { "缺少 romfs 游戏资源，请选择完整的游戏安装包" }
        val version = PackVersion.fromManifest(manifest) ?: PackVersion.fromFileName(sourceName)
        manifest?.let { File(staging, MANIFEST_FILE).writeBytes(it) }
        version?.let { File(staging, VERSION_FILE).writeText(it) }
        File(staging, SIZE_FILE).writeText(bytes.toString())
        return Extracted(entries, bytes, version, manifest?.size ?: 0)
    }

    /** 顺序读取 APK / ZIP 时，保留最多一个目录结束记录（22 字节 + 最长注释）。
     * 放在 BufferedInputStream 下层，兼容解压器提前读入中央目录及不支持 seek 的来源。
     */
    private class ArchiveInput(source: InputStream) : FilterInputStream(source) {
        private val tail = ByteArray(22 + 65535)
        private var size = 0L

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            val n = super.read(bytes, offset, length)
            if (n <= 0) return n
            val kept = minOf(n, tail.size)
            val start = ((size + n - kept) % tail.size).toInt()
            val first = minOf(kept, tail.size - start)
            bytes.copyInto(tail, start, offset + n - kept, offset + n - kept + first)
            if (kept != first) bytes.copyInto(tail, 0, offset + n - kept + first, offset + n)
            size += n
            return n
        }

        fun complete(entries: Int): Boolean {
            fun byteAt(position: Long) = tail[(position % tail.size).toInt()].toInt() and 255
            fun word(position: Long) = byteAt(position) or (byteAt(position + 1) shl 8)
            for (p in size - 22 downTo maxOf(0L, size - tail.size)) {
                if (word(p) == 0x4b50 && word(p + 2) == 0x0605 && p + 22 + word(p + 20) == size &&
                    word(p + 10) == minOf(entries, 65535)) return true
            }
            return false
        }
    }

    /** 读 sd 卡上的 uri 没法用 ZipFile，只能顺序读；这里只读小文件（清单） */
    private fun readCapped(input: InputStream, limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1 shl 13)
        while (true) {
            val r = input.read(buf)
            if (r <= 0) break
            if (out.size() + r > limit) return null
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }

    /** 选择器给的 uri 拿不到真实文件名，去问 ContentResolver，拿不到就退回路径尾段 */
    private fun displayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.path?.let { File(it).name }
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst() && c.columnCount > 0) c.getString(0) else null }
        }.getOrNull()
        return queried ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    @Synchronized
    fun remove(context: Context): Boolean = try {
        recoverInterrupted(context)
        val root = dir(context)
        if (root.exists()) {
            check(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) { "数据目录不可用" }
            for (name in MANAGED) {
                if (name != "mods") DataPackSwap.deleteTree(File(root, name))
            }
        }
        true
    } catch (e: Exception) {
        DdLog.e(context, "pack", e)
        false
    }

    fun gb(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0)
        bytes >= 1024L * 1024 -> String.format(Locale.ROOT, "%.0f MB", bytes / 1048576.0)
        else -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
    }
}
