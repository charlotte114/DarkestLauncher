package moe.ddlauncher

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes

/**
 * 同一文件系统内用目录改名记录进度。只交换白名单条目，nx 本身以及其中的存档、
 * 补丁备份和玩家文件一直留在原位。导入和恢复由 DataPack 在同一把锁下调用。
 */
internal class DataPackSwap(
    base: File,
    private val packReplaced: () -> Unit,
    private val move: (File, File) -> Unit = { from, to ->
        Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
    },
) {
    private val root = File(base, "nx")
    private val work = File(base, ".ddpack-work")
    private val pending = File(base, ".ddpack-pending")
    private val committed = File(base, ".ddpack-committed")

    private fun File.present(): Boolean = !Files.notExists(toPath(), NOFOLLOW_LINKS)

    private fun directory(dir: File) {
        check(Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) { "数据目录不可用：${dir.name}" }
    }

    /** 在触碰现有文件之前完成所有解压、校验和版本记录。 */
    fun <T> install(extract: (File) -> T): T {
        recover()
        check(work.mkdir()) { "无法创建数据包临时目录，请检查存储空间" }
        try {
            val staging = File(work, "new")
            check(staging.mkdir() && File(work, "old").mkdir() && File(work, "added").mkdir()) {
                "无法创建数据包临时目录"
            }
            val result = extract(staging)
            if (!root.present()) Files.createDirectory(root.toPath())
            directory(root)
            move(work, pending)
            try {
                for (name in DataPack.MANAGED) {
                    val from = File(pending, "new/$name")
                    val to = File(root, name)
                    // 可选的游戏目录没随包提供时沿用旧目录。版本信息则和新包一起更新或清空。
                    val incoming = from.present()
                    if (!incoming && name in DataPack.TOP_DIRS) continue
                    if (to.present()) {
                        check(!Files.isSymbolicLink(to.toPath())) { "数据目录含链接：$name" }
                        move(to, File(pending, "old/$name"))
                    } else if (incoming) {
                        // 仅增加文件时也要有凭据。回滚时不能凭当前目录存在就删掉它。
                        Files.createFile(File(pending, "added/$name").toPath())
                    }
                    if (incoming) move(from, to)
                }
                move(pending, committed)
            } catch (e: Exception) {
                try {
                    rollback()
                } catch (failure: Exception) {
                    failure.addSuppressed(e)
                    throw IOException("数据包还原未完成，已保留旧文件，下次启动会重试", failure)
                }
                throw IOException("数据包替换失败，已还原导入前的文件：${e.message}", e)
            }
            finish()
            return result
        } finally {
            // 只有解压中的文件、回滚后的新文件、确认提交后的旧文件才会出现在 work。
            // 回滚中断时 pending 可能是唯一原件，不能在 finally 中清理。
            discardWork()
        }
    }

    fun recover() {
        if (!pending.present() && !committed.present()) {
            discardWork()
            return
        }
        check(!work.present() && !(pending.present() && committed.present())) { "数据包恢复目录冲突，已保留所有文件" }
        directory(root)
        if (pending.present()) rollback() else finish()
        discardWork()
    }

    private fun rollback() {
        directory(pending)
        for (dir in listOf("new", "old", "added")) directory(File(pending, dir))
        for (name in DataPack.MANAGED.asReversed()) {
            val old = File(pending, "old/$name")
            val added = File(pending, "added/$name")
            if (!old.present() && !added.present()) continue
            val live = File(root, name)
            val incoming = File(pending, "new/$name")
            if (live.present()) {
                check(!incoming.present()) { "还原 $name 时文件已变化，已保留两份文件" }
                move(live, incoming)
            }
            if (old.present()) move(old, live)
        }
        move(pending, work)
    }

    private fun finish() {
        directory(committed)
        // 提交后如进程在重置宽屏状态之前退出，下次只补做这一步，不回退已经换好的包。
        packReplaced()
        move(committed, work)
    }

    private fun discardWork() {
        // 清理失败不应将已提交的数据包报告成失败。下次导入会先重试清理。
        if (work.present()) runCatching { deleteTree(work) }
    }

    companion object {
        /** 只删除指定目录树，遇到链接只删除链接本身。 */
        fun deleteTree(file: File) {
            if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return
            Files.walkFileTree(file.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(path)
                    return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            })
        }
    }
}
