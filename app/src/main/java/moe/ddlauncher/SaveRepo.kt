package moe.ddlauncher

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 存档快照：把 `<外部存储>/Android/data/com.darkestdungeon/files/nx/save` 打成 zip。
 *
 * 为什么要有：mod 的坑（尤其是战役/角色类）能直接把存档搞坏，而这游戏的存档在
 * `Android/data/<包名>` 下面，第三方文件管理器根本读不到 —— 只有 App 自己（包名就是
 * com.darkestdungeon）能碰。所以备份必须由启动器来做。
 *
 * 快照放在 `/sdcard/Documents/DarkestSaves/`：卸载 App 不会连带删掉，用户也能直接
 * 用数据线拷走。思路来自 ModinMobileSTS/Sts2MobileLauncher 的 LocalSaveSnapshotManager
 * （MIT），做了精简：不存 metadata JSON，时间/原因直接写进文件名。
 */
object SaveRepo {

    private fun store() = SnapshotStore(SnapshotStore.Kind.SAVE, saveDir(), snapDir())

    /** 测试可覆盖备份根目录；正常运行为 null。 */
    @Volatile var alternateSnapDir: File? = null

    data class Snapshot(
        val file: File,
        val createdAt: Long,
        val sizeBytes: Long,
        val reason: String,
        val week: Int? = null,
        val pool: SnapshotPool = SnapshotPool.MANUAL,
    ) {
        val id: String get() = file.name
        val timeText: String
            get() = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(createdAt))
        val reasonText: String
            get() = when (pool) {
                SnapshotPool.WEEK_AUTO -> week?.let { "第 ${it} 周自动备份" } ?: "周自动备份"
                SnapshotPool.MANUAL -> "手动备份"
                SnapshotPool.EXTERNAL -> "外部 ZIP"
                SnapshotPool.SAFETY -> when (reason) {
                    "before-restore" -> "还原前自动备份"
                    "before-import" -> "导入前自动备份"
                    "imported" -> "导入的存档"
                    "before-launch" -> "启动前自动备份"
                    "before-update" -> "更新 mod 前自动备份"
                    "before-delete" -> "删除存档前自动备份"
                    else -> reason
                }
            }
    }

    fun saveDir(): File = Game.saveDir()

    fun snapDir(): File =
        alternateSnapDir ?: File(Environment.getExternalStorageDirectory(), "Documents/${Game.saveBackups}")

    fun hasSaves(): Boolean = saveDir().isDirectory && store().hasFiles()

    internal fun snapshot(file: File): Snapshot {
        val tag = SaveRetention.classify(file.name)
        return Snapshot(file, file.lastModified(), file.length(), tag.reason, tag.week, tag.pool)
    }

    fun list(): List<Snapshot> = store().list().map(::snapshot)

    fun enforceRetention() = store().enforceRetention()

    fun <T> withLock(block: () -> T): T = store().withLock(block)

    @Synchronized
    fun create(reason: String): Snapshot = snapshot(store().create(reason))

    /**
     * 把某份快照导出到用户指定的文件夹。
     * treeUri 为空 = 默认导出到 Download/DarkestSaves/。
     * 指定文件夹走 SAF，这样用户挑 U 盘、网盘目录也能写。
     */
    fun exportTo(ctx: Context, snapshot: Snapshot, treeUri: Uri?): String {
        require(snapshot.file.isFile) { "备份文件不见了：${snapshot.file.name}" }
        val name = snapshot.file.name

        if (treeUri == null) {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), Game.saveBackups)
            if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("建不了导出目录：${dir.absolutePath}")
            val target = File(dir, name)
            snapshot.file.copyTo(target, overwrite = true)
            return target.absolutePath.replace("/storage/emulated/0", "内部存储")
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            throw IllegalStateException("系统版本太低，不支持指定文件夹")
        }
        val root = DocumentsContract.getTreeDocumentId(treeUri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, root)
        val created = DocumentsContract.createDocument(ctx.contentResolver, parent, "application/zip", name)
            ?: throw IllegalStateException("这个文件夹不让写，换一个试试")
        ctx.contentResolver.openOutputStream(created)?.use { out ->
            snapshot.file.inputStream().buffered().use { it.copyTo(out, 1 shl 16) }
        } ?: throw IllegalStateException("写不进这个文件夹")
        return name
    }

    @Synchronized
    fun restore(snapshot: Snapshot) {
        store().withLock {
            store().restore(snapshot.file)
            runCatching { WeekAutoBackup.alignAllBaselinesToCurrentDisk() }
        }
    }

    /** 导入前安全保存当前存档，确认导入副本完整后再换入。 */
    @Synchronized
    fun importFrom(source: File): Snapshot = store().withLock {
        val f = store().restore(source, importing = true)
        runCatching { WeekAutoBackup.alignAllBaselinesToCurrentDisk() }
        snapshot(f)
    }

    fun delete(snapshot: Snapshot) {
        store().deleteArchive(snapshot.file)
    }

    fun sizeText(bytes: Long): String = when {
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
