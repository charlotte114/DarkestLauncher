package moe.ddlauncher

import android.content.Context
import java.io.File

/**
 * MOD 预转换：在启动器进程里先把 PC 格式 mod 转成手机（Switch 数据）格式，
 * 让点「启动游戏」时引擎不用再现场转。
 *
 * 实现方式不是重写转换逻辑，而是**直接调移植层自己的代码**：
 *  - 打包时 tools/pack.py 把游戏的 classes.dex 合进来当 classes4.dex，本进程的 PathClassLoader
 *    里就有 ru.darkest.port.* 全部类；
 *  - libddastc.so 也在 APK 的 lib/ 里，Textures.astcEncode/Decode 这些 native 桥随用随绑。
 * 所以这里用反射调 `NxMods.prepare(Context, modsRoot, modDir)` —— 和游戏启动时
 * `NxMods.prepareAll()` 对每个 mod 调的是**同一个方法**：`.port-switch` 指纹、modfiles.txt /
 * filelist.csv、字体合并（NxFonts）、布局合并（LayoutMerge）、iOS 贴图解包。普通 PC PNG 的 ASTC 编码不在这条路径里，
 * 行为与游戏自己转完全一致（包括指纹格式），游戏启动时看到指纹存在就跳过。
 *
 * 逐 mod 粒度（而不是调 prepareAll 整批跑）是刻意的：
 *  - prepareAll 是静态方法，内部对每个 mod 各自 try/catch 并把失败文案记进返回的列表，
 *    不抛异常 —— 调它拿不到「哪个 mod 失败、失败在哪」的结构化结果；
 *  - 逐个调 prepare 可以单 mod 进度、单 mod 失败文案（prepare 返回 List<String> 笔记），
 *    也方便详情页只转一个。
 *
 * 线程：prepare 内部只做文件 IO 和 Bitmap 解码，无 UI 访问，必须在 IO 线程调。
 * Context：传 application context，不要传 Activity（避免泄漏；方法里也没用到界面）。
 */
object ModPreconvert {

    /** 单个 mod 的转换结果 */
    data class Result(
        val id: String,
        val name: String,
        val ok: Boolean,
        /** 转换笔记（移植层自己给的文案，如 "filelist.csv: 12 files"）；失败时是异常摘要 */
        val notes: List<String>,
        /** 耗时毫秒 */
        val ms: Long,
    )

    /** 一批转换的汇总 */
    data class Summary(
        val results: List<Result>,
        val okCount: Int,
        val failCount: Int,
        val skippedCount: Int,
        val totalMs: Long,
    ) {
        fun line(): String = buildString {
            append("成功 $okCount")
            if (failCount > 0) append(" · 失败 $failCount")
            if (skippedCount > 0) append(" · 跳过 $skippedCount")
            append("，用时 ${totalMs / 1000} 秒")
        }
    }

    /**
     * 反射桥是否可用。不可用的情形：包被打坏（classes4.dex 缺失）或 ROM 裁掉了 ABI。
     * 启动器 APK 本来就带这两样，正常安装都在；这个检查只是兜底，失败时 UI 走「进游戏转换」老路。
     */
    fun available(): Boolean = prepareMethod() != null

    private var cached: java.lang.reflect.Method? = null
    private var resolved = false

    /**
     * 解析 `ru.darkest.port.NxMods.prepare(Context, File, File)`。
     * 类加载失败 / 方法签名对不上都返回 null，调用方降级。
     */
    private fun prepareMethod(): java.lang.reflect.Method? {
        if (resolved) return cached
        resolved = true
        cached = runCatching {
            val loader = ModPreconvert::class.java.classLoader
            val cls = Class.forName("ru.darkest.port.NxMods", false, loader)
            val m = cls.getDeclaredMethod("prepare", Context::class.java, File::class.java, File::class.java)
            m.isAccessible = true
            m
        }.onFailure {
            // 静默：只在真正尝试转换时才把原因写日志，别在启动路径上刷屏
        }.getOrNull()
        return cached
    }

    /** 判断一个 mod 目录是否已转换（.port-switch/<逻辑目录名> 指纹存在） */
    fun isPrepared(dir: File, id: String = ModRepo.logicalId(dir)): Boolean = File(Game.switchMarks(), id).isFile

    /**
     * 转换单个 mod。
     *
     * 指纹协议（与游戏一致）：
     *  - `.port-switch/<mod目录名>` 存在且内容与本次算出的 stamp 一致 → prepare 内部会跳过重活；
     *    所以重复调用是安全的（幂等），游戏启动时也会再校验一次。
     *  - 失败时不写指纹，游戏下次启动会对这个 mod 重跑完整转换（兜底兜得住）。
     */
    fun prepareOne(ctx: Context, modDir: File, id: String = ModRepo.logicalId(modDir)): Result {
        val started = System.currentTimeMillis()
        val bridge = prepareMethod()
        if (bridge == null) {
            return Result(
                id = id, name = id, ok = false, ms = 0,
                notes = listOf("移植层类不可用（classes4.dex 没打进包）"),
            )
        }
        return try {
            val physicalId = modDir.name
            val physicalRoot = Game.modsDir()
            val hidden = ModRepo.hiddenByLauncher(modDir)
            val visible = if (hidden) File(physicalRoot, id) else modDir
            val renamed = hidden && !visible.exists() && modDir.renameTo(visible)
            try {
                check(renamed || !hidden) { "MOD 目录名称冲突或无法临时恢复" }
                val notes = bridge.invoke(null, ctx.applicationContext, physicalRoot, visible) as List<*>
                Result(
                    id = id,
                    name = id,
                    ok = true,
                    notes = notes.filterIsInstance<String>(),
                    ms = System.currentTimeMillis() - started,
                )
            } finally {
                if (renamed && visible.isDirectory && !modDir.exists()) runCatching { visible.renameTo(modDir) }
            }
        } catch (t: java.lang.reflect.InvocationTargetException) {
            // prepare 内部抛出的真实异常在这里（如字体/布局损坏）
            val cause = t.cause ?: t
            Result(
                id = id, name = id, ok = false,
                notes = listOf(cause.message ?: cause.javaClass.simpleName),
                ms = System.currentTimeMillis() - started,
            )
        } catch (t: Throwable) {
            Result(
                id = id, name = id, ok = false,
                notes = listOf(t.message ?: t.javaClass.simpleName),
                ms = System.currentTimeMillis() - started,
            )
        }
    }

    /**
     * 批量转换。调用方传入的未转换 mod 才进入 [list]；已有指纹由 prepareOne 背后的移植层跳过。
     *
     * [targets] 传 null = 扫描 mods 目录挑出待转的；非空 = 精确转这些目录（详情页单转/重转）。
     * [onProgress] 每 200ms 至少回调一次（当前第几个、名字），用于 UI 的 busy 文案。
     * 单个失败不中断整批（和游戏 prepareAll 的容错语义一致），失败明细进 Summary。
     */
    fun prepareBatch(
        ctx: Context,
        targets: List<File>? = null,
        enabledIds: Set<String>? = null,
        onProgress: ((done: Int, total: Int, name: String) -> Unit)? = null,
    ): Summary {
        val t0 = System.currentTimeMillis()
        val list = targets ?: defaultTargets(enabledIds)
        val results = ArrayList<Result>(list.size)
        var lastReport = 0L
        list.forEachIndexed { idx, dir ->
            val now = System.currentTimeMillis()
            if (onProgress != null && (now - lastReport > 200 || idx == 0)) {
                onProgress(idx, list.size, ModRepo.logicalId(dir))
                lastReport = now
            }
            results += prepareOne(ctx, dir)
        }
        val ok = results.count { it.ok }
        return Summary(
            results = results,
            okCount = ok,
            failCount = results.size - ok,
            skippedCount = 0,
            totalMs = System.currentTimeMillis() - t0,
        )
    }

    /**
     * 默认待转清单：启用中 + 未转换 + 顶层目录（跳过点开头目录）。
     * 排序与 ModRepo.scan() 一致（名字序），日志里看起来稳定。
     */
    internal fun defaultTargets(
        enabledIds: Set<String>?,
        root: File = Game.modsDir(),
        prepared: (File) -> Boolean = { isPrepared(it) },
    ): List<File> {
        if (!root.isDirectory) return emptyList()
        return root.listFiles().orEmpty()
            .filter { it.isDirectory && (!it.name.startsWith(".") || ModRepo.hiddenByLauncher(it)) }
            .filter { dir ->
                val hasProject = File(dir, "project.xml").isFile || File(dir, "project.xml.off").isFile
                hasProject || Game.DATA_DIRS.any { File(dir, it).isDirectory }
            }
            .filter { !prepared(it) }
            .filter { enabledIds == null || ModRepo.logicalId(it) in enabledIds }
            .sortedBy { ModRepo.logicalId(it).lowercase(java.util.Locale.ROOT) }
    }

    // 不能只比较 project.xml 和 .port-switch。原版 prepare 在读取标记之后仍会递归
    // 遍历目录、合并布局、核对清单。复用冲突扫描的文件快照，只把变化的目录交给它。
    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("mod-preconvert", Context.MODE_PRIVATE)

    fun invalidate(ctx: Context) {
        // 数据包替换时连旧快照一并丢弃，避免拿新包里的原始文件与旧包的输入快照复用。
        prefs(ctx).edit().clear().commit()
    }

    private fun runtime(ctx: Context): String {
        val installed = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
        // 生成结果对应的是各 MOD 的文件，不含画面比例。比例变化不应当让所有未变的 MOD
        // 全部重新转换。APK 升级仍会触发一次校验，换数据包会清空已有快照。
        return installed.toString()
    }

    fun pending(ctx: Context, mods: List<ModInfo>, stamps: Map<String, String>): List<File> {
        val p = prefs(ctx)
        val changed = p.getString("runtime", null) != runtime(ctx)
        return mods.filter { mod ->
            val stamp = stamps[mod.id]
            changed || stamp == null || stamp != p.getString("mod:${mod.id}", null)
        }.map { it.dir }
    }

    /** 缺标记、失败、被移除的目录不进缓存。记录的是转换完成后重新读取的文件树。 */
    fun remember(ctx: Context, stamps: Map<String, String>) {
        val edit = prefs(ctx).edit().clear().putString("runtime", runtime(ctx))
        stamps.forEach { (id, stamp) -> edit.putString("mod:$id", stamp) }
        if (!edit.commit()) DdLog.i(ctx, "preconvert", "快照写入失败，下次重新检查")
    }

    /** 汇总日志（一次 DdLog 调用写全，别一行行刷） */
    fun logSummary(ctx: Context, tag: String, s: Summary) {
        val sb = StringBuilder("preconvert: ${s.line()}")
        s.results.forEach { r ->
            sb.append("\n  ${if (r.ok) "OK " else "ERR"} ${r.id} (${r.ms}ms)")
            r.notes.take(8).forEach { sb.append("\n      ").append(it) }
        }
        DdLog.i(ctx, tag, sb.toString())
    }
}
