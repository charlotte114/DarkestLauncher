package moe.ddlauncher

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.FileObserver
import java.io.File

/** 仅 textureTest 使用。启动器在 :nx 退出后准备镜像，游戏进程只做一次目录切换。 */
internal object TextureLab {
    const val EXTRA = "moe.ddlauncher.TEXTURE_MIRROR"
    private const val TAG = "textures"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(TAG, Context.MODE_PRIVATE)
    private fun root(ctx: Context) = File(ctx.filesDir, "texture-v1")

    enum class Mode(val label: String) {
        STOCK("原版对照"), AUTO("按需扩容"), ASTC("按需扩容 + ASTC 6×6"),
    }

    fun mode(ctx: Context) = Mode.entries.find { it.name == prefs(ctx).getString("mode", null) } ?: Mode.AUTO
    fun select(ctx: Context, mode: Mode) = prefs(ctx).edit().putString("mode", mode.name).apply()
    fun last(ctx: Context) = prefs(ctx).getString("result", null)

    // GLES 3.2 和 Android Extension Pack 均要求 ASTC LDR；其余设备保守地只做读取扩容。
    fun supportsAstc(ctx: Context) = (ctx.getSystemService(ActivityManager::class.java)
        ?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= 0x30002 ||
        ctx.packageManager.hasSystemFeature("android.hardware.opengles.aep")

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
        val listed = hashSetOf<String>()
        val names = if (astc) mod.sizes.keys.mapTo(hashSetOf()) { it.lowercase() } else emptySet()
        val pages = mutableListOf<Page>()
        File(mod.dir, "filelist.csv").forEachLine { row ->
            val logical = row.substringBefore(',')
            listed.add(logical)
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
        if (pages.isNotEmpty()) {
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
        check(blobs.isDirectory || blobs.mkdirs()) { "无法创建贴图缓存" }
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
                if (image.valid(dds)) report.reused++ else {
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

    /** 只有全部目录就绪才发布；失败时整批回退，不会悄悄漏掉某个 MOD。 */
    fun prepare(ctx: Context, enabled: List<ModInfo>, analysis: ModRepo.Analysis, progress: (String) -> Unit): Boolean {
        check(Game.textureTest)
        val mode = mode(ctx)
        val blobs = File(root(ctx), "dds")
        val mirror = File(root(ctx), "mods")
        val report = Report()
        val mods = if (mode == Mode.STOCK) emptyList() else enabled.map {
            Mod(it.dir, analysis.textureFiles.getValue(it.id), analysis.stamps[it.id])
        }
        val astc = mode == Mode.ASTC && supportsAstc(ctx)
        if (mode == Mode.ASTC && !astc) report.warn("设备未确认支持 ASTC，使用原图")
        var published = false
        try {
            TextureMirror.remove(mirror)
            progress("检查 ${mods.size} 个 MOD 的贴图…")
            val pages = mods.flatMap { inspect(it, report, astc) }
            if (pages.isEmpty()) {
                TextureMirror.remove(blobs)
                ctx.getSharedPreferences("texture-index-v1", Context.MODE_PRIVATE).edit().clear().apply()
            } else {
                encode(ctx, pages, blobs, report, progress)
                val used = mods.flatMap { it.cache.values }.toSet()
                blobs.listFiles()?.filterNot { it in used }?.forEach { it.delete() }
                if (used.isNotEmpty()) {
                    progress("生成独立贴图清单…")
                    for (mod in mods) TextureMirror.build(File(mirror, mod.dir.name), mod.files, mod.cache)
                    published = true
                }
            }
        } catch (e: Exception) {
            report.warn("准备失败，回退原目录：$e")
            DdLog.e(ctx, TAG, e)
        }
        var limit = TextureReadLimit.STOCK
        var oversize = 0
        for (mod in mods) for ((name, original) in mod.images) {
            if (original > TextureReadLimit.STOCK * TextureReadLimit.MIB) oversize++
            val size = if (published) mod.cache[name]?.length() ?: original else original
            if (size > TextureReadLimit.MAX * TextureReadLimit.MIB) {
                report.warn("${mod.dir.name}/$name 超过 ${TextureReadLimit.MAX} MiB，仍可能截断")
            }
            limit = maxOf(limit, TextureReadLimit.required(size))
        }
        // 未通过指纹、指令或写入校验时不能用超出缓冲的 DDS 启动。
        progress("核对贴图读取容量…")
        val changed = TextureReadLimit.apply(File(DataPack.dir(ctx), "exefs/main"), limit)
        val result = buildString {
            append("${mode.label} · 每缓冲 $limit MiB")
            if (mode != Mode.STOCK) append(" · ${mods.sumOf { it.images.size }} 张，超 6 MiB：$oversize")
            if (published) append(" · ASTC 新建 ${report.converted}，复用 ${report.reused}")
            if (report.issues > 0) append(" · ${report.issues} 条提示，详见日志")
        }
        prefs(ctx).edit().putString("result", result).apply()
        DdLog.i(ctx, TAG, "$result；引擎更新=$changed，镜像=$published，候选页 RGBA=${report.uncompressed} ASTC=${report.compressed} B\n" + report.warnings.joinToString("\n"))
        return published
    }

    private var observer: FileObserver? = null

    /** 2.2.1 的 onCreate 先登记原目录，异步 prepareAll 完成后才经 UI 队列调用 nxStart。
     * 在首次 onStart 重新登记私有镜像，不更改 Java 转换目录，也不改游戏 DEX 或 SO。 */
    @Suppress("DEPRECATION")
    fun attach(activity: Activity) {
        if (!activity.intent.getBooleanExtra(EXTRA, false)) return
        val ctx = activity.applicationContext
        val mirror = File(root(ctx), "mods")
        runCatching {
            check(mirror.isDirectory)
            activity.javaClass.getDeclaredMethod("nxMods", String::class.java).apply {
                isAccessible = true
            }.invoke(null, mirror.absolutePath)
            DdLog.i(ctx, TAG, "已切换独立 MOD 清单")
            observer = object : FileObserver(File(root(ctx), "dds").path, OPEN) {
                var opens = 0
                override fun onEvent(event: Int, path: String?) {
                    if (path?.endsWith(".dds") != true) return
                    opens++
                    if (opens <= 5 || opens % 100 == 0) DdLog.i(ctx, TAG, "引擎打开缓存 #$opens ${path.take(12)}")
                }
            }.also { it.startWatching() }
        }.onFailure { DdLog.e(ctx, TAG, it) }
    }
}
