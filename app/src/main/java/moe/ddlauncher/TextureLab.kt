package moe.ddlauncher

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** 启动器在 :nx 退出后准备贴图镜像，游戏进程只做一次目录切换。 */
internal object TextureLab {
    const val EXTRA = "moe.ddlauncher.TEXTURE_MIRROR"
    private const val TAG = "textures"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(TAG, Context.MODE_PRIVATE)
    private fun root(ctx: Context) = File(ctx.filesDir, "texture-v1")

    enum class Mode(val label: String) {
        STOCK("关闭"), AUTO("按需扩容"), ASTC("按需扩容 + ASTC 6×6"),
    }

    fun mode(ctx: Context) = Mode.entries.find { it.name == prefs(ctx).getString("mode", null) } ?: Mode.STOCK
    fun select(ctx: Context, mode: Mode) = prefs(ctx).edit().putString("mode", mode.name).apply()
    fun last(ctx: Context) = prefs(ctx).getString("result", null)

    /** 手动保底容量（MiB）；0 表示未填写，恢复纯按需扩容。仅在非 STOCK 模式启动时生效。 */
    fun manualFloor(ctx: Context): Int = prefs(ctx).getInt("manualMiB", 0)
        .takeIf { it in TextureReadLimit.STOCK..TextureReadLimit.MAX } ?: 0

    fun selectManualFloor(ctx: Context, mib: Int) {
        require(mib == 0 || mib in TextureReadLimit.STOCK..TextureReadLimit.MAX)
        prefs(ctx).edit().putInt("manualMiB", mib).apply()
    }

    // GLES 3.2 和 Android Extension Pack 均要求 ASTC LDR；其余设备保守地只做读取扩容。
    fun supportsAstc(ctx: Context): Boolean {
        val paired = runCatching {
            ctx.assets.open("astc-runtime").bufferedReader().use { it.readText() == "nxmods-v1" }
        }.getOrDefault(false)
        if (!paired) return false
        return (ctx.getSystemService(ActivityManager::class.java)
            ?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= 0x30002 ||
            ctx.packageManager.hasSystemFeature("android.hardware.opengles.aep")
    }

    private class Mod(val dir: File, val sizes: Map<String, Long>, val stamp: String?) {
        // 文件名来自 ModRepo 的真实目录遍历。CSV 仅用于比对，不能拿它的路径拼写入目标。
        val files by lazy { sizes.keys.associateWith { File(dir, it) } }
        val images = sizes.filterKeys { '/' in it && (it.endsWith(".png", true) || it.endsWith(".dds", true)) }
        val cache = mutableMapOf<String, File>()
    }

    private class Report {
        var issues = 0
        val warnings = mutableListOf<String>()
        var converted = 0
        var reused = 0
        var compressed = 0L
        var uncompressed = 0L
        fun warn(text: String) {
            if (++issues <= 20) warnings.add(text)
        }
    }

    private data class Page(val mod: Mod, val name: String, val image: AstcTexture)

    private fun inspect(mod: Mod, report: Report, astc: Boolean): List<Page> {
        if (mod.images.isEmpty()) return emptyList()
        if ("filelist.csv" !in mod.sizes || "modfiles.txt" !in mod.sizes) {
            report.warn("${mod.dir.name} 缺少清单，使用原图")
            return emptyList()
        }
        val listed = if (astc) hashSetOf<String>() else null
        val names = if (astc) mod.sizes.keys.mapTo(hashSetOf()) { it.lowercase() } else emptySet()
        val pages = mutableListOf<Page>()
        File(mod.dir, "filelist.csv").forEachLine { row ->
            val logical = row.substringBefore(',')
            listed?.add(logical)
            if (!logical.endsWith(".png", true) && !logical.endsWith(".dds", true)) return@forEachLine
            val physical = row.substringAfter(',').substringBefore(',').ifBlank { logical }
            val length = mod.sizes[physical]
            if (length == null || row.substringAfterLast(',').toLongOrNull() != length) {
                report.warn("${mod.dir.name}/$physical 缺失、大小写或清单长度不符")
            } else if (astc && logical in mod.images && row.startsWith("$logical,,") &&
                TextureMirror.physical(logical).lowercase() !in names) {
                AstcTexture.candidate(logical, mod.files.getValue(logical))?.let { pages.add(Page(mod, logical, it)) }
            }
        }
        if (pages.isNotEmpty() && listed != null) {
            // 切到 NX 清单之前确认它没有比 PC 清单多启用或漏掉文件。旧转换器可能不列自身。
            val pc = mod.files.getValue("modfiles.txt").useLines { lines ->
                lines.filter { it.isNotBlank() }.map { it.substringBeforeLast(' ') }.toMutableSet()
            }
            pc.remove("modfiles.txt")
            listed.remove("modfiles.txt")
            if (pc != listed) {
                report.warn("${mod.dir.name} 两份清单不一致，使用原图")
                return emptyList()
            }
        }
        return pages
    }

    private fun encode(ctx: Context, pages: List<Page>, blobs: File, report: Report, progress: (String) -> Unit) {
        TextureMirror.ensureDirectory(blobs)
        val encoder = AstcEncoder()
        val index = ctx.getSharedPreferences("texture-index-v1", Context.MODE_PRIVATE)
        val next = index.edit().clear()
        for ((i, page) in pages.withIndex()) {
            val (mod, name, image) = page
            val input = mod.files.getValue(name)
            progress("优化贴图 ${i + 1}/${pages.size}：${input.name}")
            try {
                // 只有文件树、清单和转换标记都未变化时才能省去整张 PNG 的读取。无快照则重新哈希。
                val id = mod.stamp?.let { "$it:${mod.dir.name}/$name" }
                val key = id?.let { index.getString(it, null) } ?: AstcTexture.key(input)
                val dds = File(blobs, "$key.dds")
                if (Files.isRegularFile(dds.toPath(), NOFOLLOW_LINKS) && image.valid(dds)) report.reused++ else {
                    check(blobs.usableSpace > image.size + 128L * TextureReadLimit.MIB) { "缓存空间不足" }
                    encoder.convert(input, image, dds)
                    report.converted++
                }
                if (id != null) next.putString(id, key)
                mod.cache[name] = dds
                report.compressed += image.blocks
                report.uncompressed += image.rgbaBytes
            } catch (e: Exception) {
                report.warn("${mod.dir.name}/$name 使用原图：${e.cause ?: e}")
            } catch (_: OutOfMemoryError) {
                report.warn("贴图编码内存不足，余下使用原图")
                break
            }
        }
        next.apply()
    }

    data class Prepared(val limit: Int, val mirror: Boolean, val summary: String? = null) {
        // 合并引擎补丁成功后才更新设置页，不能把失败的尝试显示为已生效。
        fun record(ctx: Context) {
            if (last(ctx) != summary) prefs(ctx).edit().putString("result", summary).apply()
        }
    }

    /** 只计算容量并准备镜像，不直接写引擎。目录不完整时整批回退，不能漏掉某个 MOD。 */
    fun prepare(
        ctx: Context, mode: Mode, enabled: List<ModInfo>, analysis: ModRepo.Analysis, progress: (String) -> Unit,
    ): Prepared {
        val cacheRoot = root(ctx)
        if (mode == Mode.STOCK) {
            if (!Files.notExists(cacheRoot.toPath(), NOFOLLOW_LINKS)) runCatching {
                TextureMirror.remove(cacheRoot)
                ctx.getSharedPreferences("texture-index-v1", Context.MODE_PRIVATE).edit().clear().apply()
            }.onFailure { DdLog.e(ctx, TAG, it) }
            return Prepared(TextureReadLimit.STOCK, false)
        }
        val blobs = File(cacheRoot, "dds")
        val mirror = File(cacheRoot, "mods")
        val report = Report()
        val mods = enabled.map {
            Mod(it.dir, analysis.textureFiles.getValue(it.id), analysis.stamps[it.id])
        }
        val astc = mode == Mode.ASTC && supportsAstc(ctx)
        if (mode == Mode.ASTC && !astc) report.warn("设备或运行时未确认支持 ASTC，使用原图")
        var published = false
        var reusedMods = 0
        try {
            progress("检查 ${mods.size} 个 MOD 的贴图…")
            val pages = mods.flatMap { inspect(it, report, astc) }
            if (pages.isEmpty()) {
                TextureMirror.remove(cacheRoot)
                ctx.getSharedPreferences("texture-index-v1", Context.MODE_PRIVATE).edit().clear().apply()
            } else {
                TextureMirror.ensureDirectory(cacheRoot)
                encode(ctx, pages, blobs, report, progress)
                val used = mods.flatMap { it.cache.values }.toSet()
                blobs.listFiles()?.filterNot { it in used }?.forEach { it.delete() }
                if (used.isNotEmpty()) {
                    progress("核对独立贴图清单…")
                    reusedMods = TextureMirror.update(mirror, mods.map { TextureMirror.Mod(it.dir.name, it.files, it.cache) })
                    published = true
                }
            }
        } catch (e: Exception) {
            report.warn("准备失败，回退原目录：$e")
            DdLog.e(ctx, TAG, e)
        } finally {
            // 禁用、全部编码失败或某个 MOD 构建失败时，不能留下可供下次误用的半套镜像。
            if (!published && Files.isDirectory(cacheRoot.toPath(), NOFOLLOW_LINKS)) {
                runCatching { TextureMirror.remove(mirror) }.onFailure { DdLog.e(ctx, TAG, it) }
            }
        }
        val manual = manualFloor(ctx)
        val entries = ArrayList<Triple<String, String, Long>>()
        var oversize = 0
        for (mod in mods) for ((name, original) in mod.images) {
            if (original > TextureReadLimit.STOCK * TextureReadLimit.MIB) oversize++
            val size = if (published) mod.cache[name]?.length() ?: original else original
            entries.add(Triple(mod.dir.name, name, size))
        }
        val limit = TextureReadLimit.resolveLimit(entries.map { it.third }, manual)
        val limitBytes = limit.toLong() * TextureReadLimit.MIB
        for ((modName, name, size) in entries) {
            if (size > limitBytes) {
                val sizeMiB = (size + TextureReadLimit.MIB - 1) / TextureReadLimit.MIB
                report.warn("$modName/$name 约 $sizeMiB MiB，超过每缓冲 $limit MiB，仍可能截断")
            }
        }
        val result = buildString {
            append("${mode.label} · 每缓冲 $limit MiB")
            if (manual > 0) append("（保底 $manual）")
            append(" · 六缓冲 ${TextureReadLimit.totalMiB(limit)} MiB")
            append(" · ${mods.sumOf { it.images.size }} 张，超 6 MiB：$oversize")
            if (published) append(" · ASTC 新建 ${report.converted}，复用 ${report.reused}")
            if (report.issues > 0) append(" · ${report.issues} 条提示，详见日志")
        }
        DdLog.i(ctx, TAG, "准备：$result；镜像=$published，复用目录=$reusedMods/${mods.size}，候选页 RGBA=${report.uncompressed} ASTC=${report.compressed} B\n" + report.warnings.joinToString("\n"))
        return Prepared(limit, published, result)
    }

    /** 2.2.1 的 onCreate 先登记原目录，异步 prepareAll 完成后才经 UI 队列调用 nxStart。
     * 在首次 onStart 重新登记私有镜像，不更改 Java 转换目录，也不改游戏 DEX 或 SO。 */
    fun attach(activity: Activity) {
        if (!activity.intent.getBooleanExtra(EXTRA, false)) return
        val ctx = activity.applicationContext
        if (mode(ctx) != Mode.ASTC || !supportsAstc(ctx)) return
        val mirror = File(root(ctx), "mods")
        runCatching {
            check(Files.isDirectory(root(ctx).toPath(), NOFOLLOW_LINKS) && Files.isDirectory(mirror.toPath(), NOFOLLOW_LINKS))
            activity.javaClass.getDeclaredMethod("nxMods", String::class.java).apply {
                isAccessible = true
            }.invoke(null, mirror.absolutePath)
            DdLog.i(ctx, TAG, "已切换独立 MOD 清单")
        }.onFailure { DdLog.e(ctx, TAG, it) }
    }
}
