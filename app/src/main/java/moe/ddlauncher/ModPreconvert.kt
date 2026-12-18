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
 * filelist.csv、字体合并（NxFonts）、布局合并（LayoutMerge）、iOS 贴图解包、ASTC 编码，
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

    /** 判断一个 mod 目录是否已转换（.port-switch/<名> 指纹存在） */
    fun isPrepared(dir: File): Boolean = File(Game.switchMarks(), dir.name).isFile

    /**
     * 转换单个 mod。
     *
     * 指纹协议（与游戏一致）：
     *  - `.port-switch/<mod目录名>` 存在且内容与本次算出的 stamp 一致 → prepare 内部会跳过重活；
     *    所以重复调用是安全的（幂等），游戏启动时也会再校验一次。
     *  - 失败时不写指纹，游戏下次启动会对这个 mod 重跑完整转换（兜底兜得住）。
     */
    fun prepareOne(ctx: Context, modDir: File): Result {
        val started = System.currentTimeMillis()
        val bridge = prepareMethod()
        if (bridge == null) {
            return Result(
                id = modDir.name, name = modDir.name, ok = false, ms = 0,
                notes = listOf("移植层类不可用（classes4.dex 没打进包）"),
            )
        }
        return try {
            val notes = bridge.invoke(null, ctx.applicationContext, Game.modsDir(), modDir) as List<*>
            Result(
                id = modDir.name,
                name = modDir.name,
                ok = true,
                notes = notes.filterIsInstance<String>(),
                ms = System.currentTimeMillis() - started,
            )
        } catch (t: java.lang.reflect.InvocationTargetException) {
            // prepare 内部抛出的真实异常在这里（如字体/布局损坏）
            val cause = t.cause ?: t
            Result(
                id = modDir.name, name = modDir.name, ok = false,
                notes = listOf(cause.message ?: cause.javaClass.simpleName),
                ms = System.currentTimeMillis() - started,
            )
        } catch (t: Throwable) {
            Result(
                id = modDir.name, name = modDir.name, ok = false,
                notes = listOf(t.message ?: t.javaClass.simpleName),
                ms = System.currentTimeMillis() - started,
            )
        }
    }

    /**
     * 批量转换。只转「启用了且还没转换指纹」的 mod；指纹已存在的交给引擎自己跳过。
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
                onProgress(idx, list.size, dir.name)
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
    private fun defaultTargets(enabledIds: Set<String>?): List<File> {
        val root = Game.modsDir()
        if (!root.isDirectory) return emptyList()
        return root.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .filter { dir ->
                val hasProject = File(dir, "project.xml").isFile || File(dir, "project.xml.off").isFile
                hasProject || Game.DATA_DIRS.any { File(dir, it).isDirectory }
            }
            .filter { !isPrepared(it) }
            .filter { enabledIds == null || it.name in enabledIds }
            .sortedBy { it.name.lowercase(java.util.Locale.ROOT) }
    }

    // ---------- 「这次启动还要不要逐个检查」的便宜快照 ----------

    private const val KEY_SNAPSHOT = "snapshot"

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("mod-preconvert", Context.MODE_PRIVATE)

    /**
     * 自上次完整检查以来 mod 有没有变过：每个启用 mod 的 project.xml mtime/size、
     * `.port-switch` 指纹文件的 size/mtime，再加上 APK 的安装时间。只做 stat，不读内容。
     */
    private fun snapshot(ctx: Context, dirs: List<File>): String {
        val marks = Game.switchMarks()
        // 覆盖安装（换 APK）后移植层期望的指纹可能变了，但 .port-switch 文件本身没动；
        // 把「这个 APK 的安装时间」混进快照，装完新包第一次启动一定会重新校验一遍。
        val salt = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        return buildString {
            append("v2\t").append(salt).append('\n')
            dirs.sortedBy { it.name.lowercase(java.util.Locale.ROOT) }.forEach { dir ->
                val mark = File(marks, dir.name)
                // 比内容而不是 mtime：引擎每次启动都会往 mod 目录里写 filelist.csv /
                // modfiles.txt，还会重写 project.xml，mtime 一直变，用 mtime 做快照
                // 会永远「有变化」。这两个文件都很小，读一遍几十毫秒。
                val project = File(dir, "project.xml").let {
                    if (it.isFile) it else File(dir, "project.xml.off")
                }
                append(dir.name).append('\t')
                    .append(fingerprintOf(project)).append('\t')
                    .append(fingerprintOf(mark)).append('\n')
            }
        }
    }

    /** 文件内容的短摘要（小文件，够用来判断「有没有变」） */
    private fun fingerprintOf(f: File): String = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-1")
        f.inputStream().use { ins ->
            val buf = ByteArray(8 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }.take(16)
    }.getOrDefault("-")

    private fun normalized(s: String): String =
        s.lineSequence().map { it.trimEnd() }.filter { it.isNotBlank() }.sorted().joinToString("\n")

    /** 变了才值得逐个调 prepare 校验指纹；没变说明上次已经全部检查过 */
    fun needsRefresh(ctx: Context, dirs: List<File>): Boolean {
        val old = prefs(ctx).getString(KEY_SNAPSHOT, null)
        val now = snapshot(ctx, dirs)
        // 按「非空行、行尾空白无关、顺序无关」比较：存进去的字符串偶尔会多出
        // 尾部空白/换行，逐字节比较会把「其实没变」误判成有变化。
        if (old != null && normalized(old) == normalized(now)) return false
        // 只记前几处差异，方便定位到底是目录 mtime 还是指纹文件在变
        if (old == null) {
            DdLog.i(ctx, "preconvert", "快照：还没有记录（首次检查 ${dirs.size} 个）")
        } else {
            val o = old.lineSequence().filter { it.isNotBlank() }
                .associateBy { it.substringBefore('\t') }
            val n = now.lineSequence().filter { it.isNotBlank() }
                .associateBy { it.substringBefore('\t') }
            val diff = (o.keys + n.keys).distinct().filter { o[it] != n[it] }.take(3)
            val at = old.zip(now).indexOfFirst { (a, b) -> a != b }
            DdLog.i(
                ctx, "preconvert",
                "快照长度 ${old.length}/${now.length} 首个差异位置=$at " +
                    "old尾=[${old.takeLast(60).replace("\n", "\\n")}] " +
                    "new尾=[${now.takeLast(60).replace("\n", "\\n")}]",
            )
            DdLog.i(
                ctx, "preconvert",
                "快照变化 ${o.size}->${n.size}：" + diff.joinToString("；") { k ->
                    val a = o[k]?.split('\t')?.drop(1)?.joinToString(",") ?: "-"
                    val b = n[k]?.split('\t')?.drop(1)?.joinToString(",") ?: "-"
                    "${k.take(20)} [$a] -> [$b]"
                },
            )
        }
        return true
    }

    /** 全部检查/转换成功后记下快照，下次启动直接跳过这一遍（commit：进程被强杀也不丢） */
    fun markRefreshed(ctx: Context, dirs: List<File>) {
        val ok = prefs(ctx).edit().putString(KEY_SNAPSHOT, snapshot(ctx, dirs)).commit()
        if (!ok) DdLog.i(ctx, "preconvert", "快照写入失败")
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
