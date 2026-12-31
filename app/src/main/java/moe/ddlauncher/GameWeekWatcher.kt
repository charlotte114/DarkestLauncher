package moe.ddlauncher

import android.content.Context
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 游戏进程（:nx）内的周推进文件事件监听器。
 *
 * 严格【不轮询】周数：FileObserver 底层是 Linux inotify，线程阻塞在内核中等待文件事件，
 * 没有任何周期任务读取 total_weeks。只有某槽位根目录的 `persist.*` 文件发生写入完成/改名替换事件时，
 * 才重置一个 3 秒的一次性静默计时；静默期满后才读一次周数并交给 [WeekAutoBackup] 判定。
 *
 * - 监听器跑在 :nx 进程里，随游戏进程同生共死：启动器主进程被系统杀掉也不影响监听。
 * - 监听的是整个槽位目录而非单个文件，引擎「先写 .tmp 再 rename 覆盖正式文件」不会让监听失效。
 * - [activeSession] 与各个 FileObserver 均以单例静态字段/成员强引用常驻持有，防止 GC 回收回调。
 * - HandlerThread 只负责计时与目录映射，打 zip / 重试在独立单线程执行，绝不卡住事件去抖。
 */
object GameWeekWatcher {

    private const val QUIET_DELAY_MS = 3_000L
    private val started = AtomicBoolean(false)

    /** 进程生命周期内常驻的强引用 GC Root，确保 Session 与其内部全部 FileObserver 不被回收。 */
    @Volatile private var activeSession: Session? = null

    fun start(ctx: Context): Boolean {
        if (!started.compareAndSet(false, true)) return true
        return runCatching {
            WeekAutoBackup.init(ctx)
            val s = Session(ctx.applicationContext)
            activeSession = s
            s.start()
            true
        }.getOrElse {
            activeSession = null
            started.set(false)
            DdLog.e(ctx.applicationContext, "save", it)
            false
        }
    }

    private class Session(private val app: Context) {
        private val thread = HandlerThread("game-week-events", Process.THREAD_PRIORITY_LOWEST).apply {
            isDaemon = true
            start()
        }
        private val handler = Handler(thread.looper)
        private val packExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
            Thread(r, "game-week-pack").apply { isDaemon = true }
        }

        // 以下容器与观察者字段只在 handler 线程读写；强引用常驻保证回调不被 GC。
        private val slotObservers = HashMap<Int, FileObserver>()
        private val debounceTasks = HashMap<Int, Runnable>()
        private var rootObserver: FileObserver? = null
        private var parentObserver: FileObserver? = null

        private val profileRe = Regex("""profile_(\d+)""")
        private val slotMask = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or
            FileObserver.CREATE or FileObserver.MOVED_FROM or FileObserver.DELETE

        fun start() {
            handler.post {
                runCatching {
                    ensureWatchers()
                    attachAllExistingSlots()
                    DdLog.i(app, "save", "game week FileObserver started in :nx, slots=${slotObservers.keys.sorted()}")
                }.onFailure { DdLog.e(app, "save", it) }
            }
        }

        private fun ensureWatchers() {
            val saveDir = Game.saveDir()
            // 常驻监听 save/ 的父目录（files/nx）：处理 save/ 自身被删除/重建时重挂根目录监听。
            val parent = saveDir.parentFile
            if (parentObserver == null && parent != null && parent.isDirectory) {
                val observer = newObserver(parent, FileObserver.CREATE or FileObserver.MOVED_TO or
                    FileObserver.DELETE or FileObserver.MOVED_FROM) { event, name ->
                    if (name != saveDir.name) return@newObserver
                    val removed = (event and FileObserver.DELETE != 0) || (event and FileObserver.MOVED_FROM != 0)
                    handler.post {
                        runCatching {
                            if (removed) {
                                detachRootAndSlots()
                            } else {
                                ensureWatchers()
                                attachAllExistingSlots()
                            }
                        }.onFailure { DdLog.e(app, "save", it) }
                    }
                }
                runCatching { observer.startWatching(); parentObserver = observer }
                    .onFailure { DdLog.e(app, "save", it) }
            }
            if (saveDir.isDirectory && rootObserver == null) {
                val observer = newObserver(saveDir, slotMask) { event, name ->
                    val m = name?.let { profileRe.matchEntire(it) } ?: return@newObserver
                    val slot = m.groupValues[1].toIntOrNull() ?: return@newObserver
                    if (slot !in 0..31) return@newObserver
                    val removed = (event and FileObserver.DELETE != 0) || (event and FileObserver.MOVED_FROM != 0)
                    handler.post {
                        if (removed) detachSlotObserver(slot) else reconcileSlotObserver(slot)
                        schedule(slot)
                    }
                }
                runCatching { observer.startWatching(); rootObserver = observer }
                    .onFailure { DdLog.e(app, "save", it) }
            }
        }

        private fun detachRootAndSlots() {
            runCatching { rootObserver?.stopWatching() }
            rootObserver = null
            for (slot in slotObservers.keys.toList()) detachSlotObserver(slot)
        }

        private fun attachAllExistingSlots() {
            for (f in Game.saveDir().listFiles().orEmpty()) {
                if (!f.isDirectory) continue
                val m = profileRe.matchEntire(f.name) ?: continue
                val slot = m.groupValues[1].toIntOrNull() ?: continue
                if (slot in 0..31) reconcileSlotObserver(slot)
            }
        }

        private fun detachSlotObserver(slot: Int) {
            val old = slotObservers.remove(slot) ?: return
            runCatching { old.stopWatching() }
        }

        private fun reconcileSlotObserver(slot: Int) {
            val dir = SlotSaveRepo.slotDir(slot)
            if (!dir.isDirectory) {
                detachSlotObserver(slot)
                return
            }
            if (slotObservers.containsKey(slot)) return
            val observer = newObserver(dir, slotMask) { _, name ->
                if (isRelevantName(name)) handler.post { schedule(slot) }
            }
            try {
                observer.startWatching()
                slotObservers[slot] = observer
            } catch (t: Throwable) {
                DdLog.e(app, "save", t)
            }
        }

        /** 只能在 handler 线程执行（所有调用处均在 handler 线程）。 */
        private fun schedule(slot: Int) {
            debounceTasks.remove(slot)?.let { handler.removeCallbacks(it) }
            val task = Runnable {
                debounceTasks.remove(slot)
                runCatching { reconcileSlotObserver(slot) }
                // 直接排入单线程队列，不丢弃已到期的静默结果。任务真正执行时会在槽位锁内重读最新状态与周数，
                // 若前一个排队任务已经备到了最新周，本次检查会作为毫秒级空操作结束（自我收敛，绝不漏周）。
                packExecutor.execute {
                    try {
                        WeekAutoBackup.processObservedSlot(app, slot)
                    } catch (t: Throwable) {
                        DdLog.e(app, "save", t)
                    }
                }
            }
            debounceTasks[slot] = task
            handler.postDelayed(task, QUIET_DELAY_MS)
        }

        private fun isRelevantName(name: String?): Boolean {
            val n = name ?: return true
            // 只关心槽位根目录的 persist.* 写入/替换/删除；backup/ 目录自身的属性事件不触发读档。
            return n.startsWith("persist.")
        }
    }

    private fun newObserver(
        file: File,
        mask: Int,
        onChange: (Int, String?) -> Unit,
    ): FileObserver {
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(file, mask) {
                override fun onEvent(event: Int, path: String?) = onChange(event, path)
            }
        } else {
            object : FileObserver(file.absolutePath, mask) {
                override fun onEvent(event: Int, path: String?) = onChange(event, path)
            }
        }
    }
}
