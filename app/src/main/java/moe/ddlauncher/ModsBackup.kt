package moe.ddlauncher

import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Mods 备份快照：把 `Android/media/com.darkestdungeon/mods` 整目录打成 zip。
 *
 * 为什么要有：mods 放在 media 目录，卸载 App 会被系统连着删——已经丢过一次
 * （14 个 mod 全没，用户明确不再恢复，但这个坑不能再踩）。存档有 SaveRepo 兜底，
 * mods 一直是裸奔的。
 *
 * 快照放在 `/sdcard/Documents/DarkestMods/`：卸载 App 不会跟着删，用户也能用
 * 数据线直接拷走。zip 里的路径就是 mods 目录的相对路径，还原时整目录换入；
 * `.port-switch` 转换指纹也一起备份，装回去不用重新转换。
 */
object ModsBackup {

    private fun store() = SnapshotStore(SnapshotStore.Kind.MODS, modsDir(), snapDir())

    data class Snapshot(
        val file: File,
        val createdAt: Long,
        val sizeBytes: Long,
    ) {
        val id: String get() = file.name
        val timeText: String
            get() = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(createdAt))
    }

    fun modsDir(): File = Game.modsDir()

    fun snapDir(): File =
        File(Environment.getExternalStorageDirectory(), "Documents/${Game.modBackups}")

    fun hasMods(): Boolean = modsDir().listFiles().orEmpty().any {
        it.isDirectory && (!it.name.startsWith('.') || it.name.startsWith(ModRepo.DISABLED_PREFIX))
    }

    private fun snapshot(file: File) = Snapshot(file, file.lastModified(), file.length())

    fun list(): List<Snapshot> = store().list().map(::snapshot)

    @Synchronized
    fun create(): Snapshot = snapshot(store().create())

    @Synchronized
    fun restore(snapshot: Snapshot, groups: ModGroups) {
        store().restore(snapshot.file, prepareStage = groups::prepareRestore)
        groups.invalidate()
    }

    @Synchronized
    fun delete(snapshot: Snapshot) {
        check(snapshot.file.delete()) { "无法删除备份，请检查文件权限。" }
    }
}
