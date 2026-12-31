package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WeekBackupStateStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun settingsAndPerSlotWeekPersistAcrossStoreInstancesAndDismissalIsSticky() {
        val dir = tmp.newFolder("persist-state")
        val s1 = WeekBackupStateStore(dir)
        assertTrue(s1.isEnabled())
        s1.setEnabledFlag(false)
        s1.setLastWeek(0, 38)
        s1.setLastWeek(1, 5)

        val s2 = WeekBackupStateStore(dir)
        assertFalse(s2.isEnabled())
        assertEquals(38, s2.lastWeek(0))
        assertEquals(5, s2.lastWeek(1))
        assertNull(s2.lastWeek(2))

        s2.setLastWeek(0, null)
        assertNull(WeekBackupStateStore(dir).lastWeek(0))

        // 中文与特殊字符原因跨 Properties 读写不丢内容。
        s2.recordFailure(39, "存储空间不足\n请清理磁盘（剩余=0）", timestamp = 1_000L)
        assertEquals(WeekFailure(39, "存储空间不足\n请清理磁盘（剩余=0）", 1_000L), s2.visibleFailure())

        // 手动关闭同一条失败：同时间戳不再显示；同一周同原因重试失败也不反复弹出；
        // 不同周/原因的新失败再次显示；成功后 clearFailure 全清（之后的失败重新可见）。
        s2.dismissFailure(1_000L)
        assertNull(WeekBackupStateStore(dir).visibleFailure())
        assertNotNull(s2.lastFailure())
        s2.recordFailure(39, "存储空间不足\n请清理磁盘（剩余=0）", timestamp = 1_500L)
        assertEquals(1_000L, s2.lastFailure()?.timestamp)
        assertNull("同一失败重试不应打破手动关闭", s2.visibleFailure())

        s2.recordFailure(40, "权限被拒", timestamp = 2_000L)
        assertEquals(40, s2.visibleFailure()?.week)
        s2.dismissFailure(2_000L)
        assertNull(s2.visibleFailure())
        s2.clearFailure()
        assertNull(s2.lastFailure())
        assertNull(s2.visibleFailure())
        s2.recordFailure(40, "权限被拒", timestamp = 3_000L)
        assertEquals(3_000L, s2.visibleFailure()?.timestamp)
    }

    @Test fun crossProcessLockIsReentrantInProcessAndMutuallyExcludingAcrossThreads() {
        val lockFile = tmp.newFile("test.lock")
        // 同线程嵌套同一锁文件不会抛 OverlappingFileLockException 或死锁。
        val nested = CrossProcessLock.withLock(lockFile) {
            CrossProcessLock.withLock(lockFile) {
                CrossProcessLock.withLock(lockFile) { 42 }
            }
        }
        assertEquals(42, nested)

        val counter = AtomicInteger(0)
        val threads = 6
        val loops = 200
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        repeat(threads) {
            pool.execute {
                start.await()
                repeat(loops) {
                    CrossProcessLock.withLock(lockFile) {
                        val v = counter.get()
                        counter.set(v + 1)
                    }
                }
                done.countDown()
            }
        }
        start.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertEquals(threads * loops, counter.get())
    }
}
