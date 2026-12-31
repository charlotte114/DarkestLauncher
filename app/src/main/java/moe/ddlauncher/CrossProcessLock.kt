package moe.ddlauncher

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * 跨进程文件锁（供启动器主进程与 :nx 游戏进程互斥使用）。
 *
 * 直接把 `FileChannel.lock()` 嵌套调用会在同一 JVM 内抛 `OverlappingFileLockException`，
 * 所以这里按锁文件路径维护一个「进程内 ReentrantLock + 持有深度」状态：
 * - 同一线程重入时只增加深度，不重复打开 channel 锁（天然支持 restore 内部再 pack 等嵌套场景）；
 * - 同一进程不同线程先拿 ReentrantLock 再计数，不会互相改坏深度；
 * - 最外层持有期间一直持有 OS 级 `FileLock`，其它进程（如 :nx）会在 `lock()` 上阻塞等待。
 *
 * 锁文件在 Android 上统一放在 `filesDir/save-locks`（内部 ext4 存储，比 /sdcard FUSE 更可靠）；
 * 纯 JVM 测试未设置 [defaultLockDir] 时退化为放在目标目录旁边的 `.lock` 文件。
 */
object CrossProcessLock {

    @Volatile
    var defaultLockDir: File? = null

    private class LockState {
        val monitor = ReentrantLock()
        var depth = 0
        var raf: RandomAccessFile? = null
        var fileLock: FileLock? = null
    }

    private val states = ConcurrentHashMap<String, LockState>()

    fun lockFileFor(key: String, fallbackParent: File?): File {
        val dir = defaultLockDir
        if (dir != null) return File(dir, "l-${shortHash(key)}.lock")
        val parent = fallbackParent ?: File(".")
        return File(parent, ".l-${shortHash(key)}.lock")
    }

    private fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(32)
        for (i in 0 until 16) hex.append(String.format("%02x", digest[i]))
        return hex.toString()
    }

    fun <T> withLock(file: File, block: () -> T): T {
        val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        val state = states.computeIfAbsent(key) { LockState() }
        state.monitor.lock()
        try {
            if (state.depth == 0) {
                val parent = file.parentFile
                check(parent != null && (parent.isDirectory || parent.mkdirs())) {
                    "建不了锁目录：${parent?.absolutePath}"
                }
                val raf = RandomAccessFile(file, "rw")
                try {
                    val fl = raf.channel.lock()
                    state.raf = raf
                    state.fileLock = fl
                } catch (t: Throwable) {
                    raf.close()
                    throw t
                }
            }
            state.depth++
            try {
                return block()
            } finally {
                state.depth--
                if (state.depth == 0) {
                    runCatching { state.fileLock?.release() }
                    runCatching { state.raf?.close() }
                    state.fileLock = null
                    state.raf = null
                }
            }
        } finally {
            state.monitor.unlock()
        }
    }
}
