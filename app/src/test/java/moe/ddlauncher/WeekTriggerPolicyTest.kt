package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WeekTriggerPolicyTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun weekProgressionAndThresholdRules() {
        // 序章未生成 campaign_log 或周数为 0 不触发周包。
        assertEquals(WeekTriggerPolicy.Decision.None, WeekTriggerPolicy.decide(null, -1))
        assertEquals(WeekTriggerPolicy.Decision.BaselineOnly(0), WeekTriggerPolicy.decide(null, 0))
        assertEquals(WeekTriggerPolicy.Decision.Backup(1, false), WeekTriggerPolicy.decide(0, 1))

        // 首次接入已有存档：第 38 周立即留基线包。
        assertEquals(WeekTriggerPolicy.Decision.Backup(38, true), WeekTriggerPolicy.decide(null, 38))
        // 正常推进与同一周重复存档。
        assertEquals(WeekTriggerPolicy.Decision.Backup(39, false), WeekTriggerPolicy.decide(38, 39))
        assertEquals(WeekTriggerPolicy.Decision.None, WeekTriggerPolicy.decide(39, 39))
    }

    @Test fun rollbackOnlyLowersBaselineAndNeverGetsStuckBehindHistoryHigh() {
        // 历史玩到第 12 周，回滚到第 8 周：只降基准不打包；再玩到第 9 周立即触发。
        assertEquals(WeekTriggerPolicy.Decision.BaselineOnly(8), WeekTriggerPolicy.decide(12, 8))
        assertEquals(WeekTriggerPolicy.Decision.Backup(9, false), WeekTriggerPolicy.decide(8, 9))
        // 回滚到第 0 周同样降基准到 0，进第 1 周触发。
        assertEquals(WeekTriggerPolicy.Decision.BaselineOnly(0), WeekTriggerPolicy.decide(12, 0))
        assertEquals(WeekTriggerPolicy.Decision.Backup(1, false), WeekTriggerPolicy.decide(0, 1))
        // 读不到周数（-1）绝不改变基准判断。
        assertEquals(WeekTriggerPolicy.Decision.None, WeekTriggerPolicy.decide(12, -1))

        // 开关重开对齐：当前周设为基准，不追溯补打，下周正常触发。
        assertEquals(20, WeekTriggerPolicy.alignOnEnable(20))
        assertNull(WeekTriggerPolicy.alignOnEnable(-1))
        assertEquals(WeekTriggerPolicy.Decision.Backup(21, false), WeekTriggerPolicy.decide(20, 21))
    }

    @Test fun coreCommitsLastWeekOnlyAfterPackSucceedsAndRetriesTransientFailures() {
        val dir = tmp.newFolder("state")
        val store = WeekBackupStateStore(dir)
        store.setLastWeek(0, 38)

        // 前两次 pack 抛异常（模拟边写边读），第三次成功：lastWeek 前进到 39，基准未提前污染，无失败记录。
        var calls = 0
        val r1 = WeekAutoBackupCore.execute(
            store, slot = 0, hasSave = true, observedWeek = 39,
            maxAttempts = 3, sleepMillis = {},
            pack = {
                calls++
                if (calls < 3) throw IllegalStateException("打包期间源存档仍在写入")
            },
        )
        assertEquals(WeekRunOutcome.PACKED, r1.outcome)
        assertEquals(3, calls)
        assertEquals(39, store.lastWeek(0))
        assertNull(store.visibleFailure())

        // 全部尝试失败：lastWeek 仍停留在 39（下次事件/补做还会重试），并记录第 40 周失败提示。
        val r2 = WeekAutoBackupCore.execute(
            store, slot = 0, hasSave = true, observedWeek = 40,
            maxAttempts = 3, sleepMillis = {}, clock = { 10_000L },
            pack = { throw IllegalStateException("存储空间不足") },
        )
        assertEquals(WeekRunOutcome.FAILED, r2.outcome)
        assertEquals(39, store.lastWeek(0))
        assertEquals(WeekFailure(40, "存储空间不足", 10_000L), store.visibleFailure())

        // 同一周（w=40）后续文件事件再次触发：因为 lastWeek 仍是 39，40 > 39 会重试并可在成功后清掉失败提示。
        val r3 = WeekAutoBackupCore.execute(
            store, slot = 0, hasSave = true, observedWeek = 40,
            sleepMillis = {}, pack = {},
        )
        assertEquals(WeekRunOutcome.PACKED, r3.outcome)
        assertEquals(40, store.lastWeek(0))
        assertNull(store.visibleFailure())
    }

    @Test fun packSucceededButStateWriteFailsDoesNotRepackDuplicateZips() {
        val dir = tmp.newFolder("commit-fail-state")
        // 子类注入 commit 异常（不依赖 POSIX 权限位，root 环境也稳定生效）。
        val store = object : WeekBackupStateStore(dir) {
            override fun commitWeekSuccess(slot: Int, week: Int) {
                throw java.io.IOException("模拟内部存储状态提交失败")
            }
        }
        store.setLastWeek(0, 38)
        val packedWeeks = mutableListOf<Int>()
        val result = WeekAutoBackupCore.execute(
            store, slot = 0, hasSave = true, observedWeek = 39,
            sleepMillis = {}, pack = { w -> packedWeeks.add(w) },
        )
        assertEquals("打包成功后的状态写失败绝不能触发重打包", 1, packedWeeks.size)
        assertEquals(WeekRunOutcome.PACKED, result.outcome)
        assertNotNull(result.errorMessage)
        assertNull("不应误报备份失败卡片", store.lastFailure())
        assertEquals(38, store.lastWeek(0))
    }

    @Test fun coreHonorsDisabledRollbackDeleteAndSilentAbort() {
        val store = WeekBackupStateStore(tmp.newFolder("state2"))
        store.setLastWeek(1, 50)

        store.setEnabledFlag(false)
        var packed = 0
        assertEquals(
            WeekRunOutcome.DISABLED,
            WeekAutoBackupCore.execute(store, 1, true, 51, pack = { packed++ }).outcome,
        )
        assertEquals(0, packed)
        assertEquals(50, store.lastWeek(1))

        // 重新开启对齐到当前周 55，旧周不补打。
        store.setLastWeek(1, WeekTriggerPolicy.alignOnEnable(55))
        store.setEnabledFlag(true)
        assertEquals(WeekRunOutcome.NO_CHANGE, WeekAutoBackupCore.execute(store, 1, true, 55, pack = { packed++ }).outcome)
        assertEquals(WeekRunOutcome.NO_CHANGE, WeekAutoBackupCore.execute(store, 1, true, 55, pack = { packed++ }).outcome)
        assertEquals(WeekRunOutcome.PACKED, WeekAutoBackupCore.execute(store, 1, true, 56, pack = { packed++ }).outcome)
        assertEquals(1, packed)

        // 周数倒退（60 -> 20 人为模拟）：只降基准不打 zip。
        store.setLastWeek(1, 60)
        assertEquals(WeekRunOutcome.BASELINE_ONLY, WeekAutoBackupCore.execute(store, 1, true, 20, pack = { packed++ }).outcome)
        assertEquals(20, store.lastWeek(1))
        assertEquals(1, packed)

        // 删档（persist.game.json 消失）：重置基准为未初始化。
        assertEquals(WeekRunOutcome.RESET_NO_SAVE, WeekAutoBackupCore.execute(store, 1, false, -1, pack = { packed++ }).outcome)
        assertNull(store.lastWeek(1))

        // 补做途中游戏启动（SilentAbort）：不算失败、不写失败提示、不动基准。
        store.setLastWeek(1, 10)
        val aborted = WeekAutoBackupCore.execute(
            store, 1, true, 11, sleepMillis = {},
            pack = { throw WeekRunAbortException("游戏启动") },
        )
        assertEquals(WeekRunOutcome.NO_CHANGE, aborted.outcome)
        assertEquals(10, store.lastWeek(1))
        assertNull(store.lastFailure())
    }
}
