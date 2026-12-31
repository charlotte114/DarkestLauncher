package moe.ddlauncher

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

data class WeekFailure(
    val week: Int,
    val message: String,
    val timestamp: Long,
)

/**
 * 跨进程共享的周自动备份状态（纯 JVM：java.util.Properties + 文件锁 + 临时文件原子替换）。
 *
 * 为什么不用 SharedPreferences：写入方在 :nx 进程、读取方在启动器主进程（或反之），
 * Android 对 MODE_PRIVATE 的 SharedPreferences 有进程内缓存，多进程读写互相看不到新值。
 *
 * 锁顺序约定：需要同时持有「槽位锁」和「本状态锁」时，必须先拿槽位锁、再拿本状态锁。
 */
open class WeekBackupStateStore(private val dir: File) {

    private val file = File(dir, "week_auto_backup.properties")
    private val lockFile = File(dir, "week_auto_backup.lock")

    fun <T> withLock(block: () -> T): T = CrossProcessLock.withLock(lockFile, block)

    private fun readPropsLocked(): Properties {
        val props = Properties()
        if (file.isFile) {
            runCatching { file.inputStream().buffered().use { props.load(it) } }
        }
        return props
    }

    private fun writePropsLocked(props: Properties) {
        check(dir.isDirectory || dir.mkdirs()) { "建不了周备份状态目录：${dir.absolutePath}" }
        val tmp = File.createTempFile(".week-state-", ".tmp", dir)
        try {
            tmp.outputStream().buffered().use { out -> props.store(out, "DarkestLauncher week auto backup state") }
            try {
                Files.move(
                    tmp.toPath(), file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Exception) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            tmp.delete()
        }
    }

    fun isEnabled(): Boolean = withLock {
        readPropsLocked().getProperty(KEY_ENABLED)?.toBooleanStrictOrNull() ?: true
    }

    fun setEnabledFlag(enabled: Boolean) = withLock {
        val p = readPropsLocked()
        p.setProperty(KEY_ENABLED, enabled.toString())
        writePropsLocked(p)
    }

    fun lastWeek(slot: Int): Int? = withLock {
        readPropsLocked().getProperty(lastWeekKey(slot))?.toIntOrNull()
    }

    fun setLastWeek(slot: Int, week: Int?) = withLock {
        val p = readPropsLocked()
        if (week == null) p.remove(lastWeekKey(slot)) else p.setProperty(lastWeekKey(slot), week.toString())
        writePropsLocked(p)
    }

    fun lastFailure(): WeekFailure? = withLock { readFailureLocked(readPropsLocked()) }

    private fun readFailureLocked(p: Properties): WeekFailure? {
        val week = p.getProperty(KEY_ERR_WEEK)?.toIntOrNull() ?: return null
        val ts = p.getProperty(KEY_ERR_TIME)?.toLongOrNull() ?: return null
        val msg = p.getProperty(KEY_ERR_MSG).orEmpty().ifBlank { "未知错误" }
        return WeekFailure(week, msg, ts)
    }

    fun recordFailure(week: Int, message: String, timestamp: Long = System.currentTimeMillis()) = withLock {
        val p = readPropsLocked()
        val existing = readFailureLocked(p)
        val dismissed = p.getProperty(KEY_DISMISSED_TIME)?.toLongOrNull() ?: 0L
        // 玩家已手动关闭同一周+同一原因的失败时，后续自动重试再次失败仍视为同一条失败，
        // 保留原时间戳不重新弹出；出现不同周/不同原因或成功清空后的新失败才重新提示。
        if (existing != null && existing.week == week && existing.message == message && existing.timestamp <= dismissed) {
            return@withLock
        }
        p.setProperty(KEY_ERR_WEEK, week.toString())
        p.setProperty(KEY_ERR_MSG, message)
        p.setProperty(KEY_ERR_TIME, timestamp.toString())
        writePropsLocked(p)
    }

    /** 单次原子写入提交「基准推进 + 清除失败记录」，避免分两次写文件出现半截状态。 */
    open fun commitWeekSuccess(slot: Int, week: Int) = withLock {
        val p = readPropsLocked()
        p.setProperty(lastWeekKey(slot), week.toString())
        p.remove(KEY_ERR_WEEK)
        p.remove(KEY_ERR_MSG)
        p.remove(KEY_ERR_TIME)
        writePropsLocked(p)
    }

    fun clearFailure() = withLock {
        val p = readPropsLocked()
        p.remove(KEY_ERR_WEEK)
        p.remove(KEY_ERR_MSG)
        p.remove(KEY_ERR_TIME)
        writePropsLocked(p)
    }

    /** 当前应该向玩家展示的失败：存在且晚于上次手动关闭的时间戳。 */
    fun visibleFailure(): WeekFailure? = withLock {
        val p = readPropsLocked()
        val dismissed = p.getProperty(KEY_DISMISSED_TIME)?.toLongOrNull() ?: 0L
        readFailureLocked(p)?.takeIf { it.timestamp > dismissed }
    }

    fun dismissFailure(timestamp: Long) = withLock {
        val p = readPropsLocked()
        val cur = p.getProperty(KEY_DISMISSED_TIME)?.toLongOrNull() ?: 0L
        if (timestamp > cur) {
            p.setProperty(KEY_DISMISSED_TIME, timestamp.toString())
            writePropsLocked(p)
        }
    }

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_ERR_WEEK = "error.week"
        private const val KEY_ERR_MSG = "error.message"
        private const val KEY_ERR_TIME = "error.timestamp"
        private const val KEY_DISMISSED_TIME = "error.dismissedTimestamp"
        private fun lastWeekKey(slot: Int) = "slot.$slot.lastWeek"
    }
}
