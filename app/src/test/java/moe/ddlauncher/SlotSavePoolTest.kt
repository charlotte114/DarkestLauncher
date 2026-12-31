package moe.ddlauncher

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SlotSavePoolTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var liveRoot: File
    private lateinit var snapRoot: File

    @Before fun setUp() {
        liveRoot = tmp.newFolder("live-save")
        snapRoot = File(tmp.root, "snaps")
        SlotSaveRepo.alternateSlotRoot = liveRoot
        SlotSaveRepo.alternateSnapRoot = snapRoot
    }

    @After fun tearDown() {
        SlotSaveRepo.alternateSlotRoot = null
        SlotSaveRepo.alternateSnapRoot = null
        WeekAutoBackup.resetForTests()
    }

    private fun writeSlot(slot: Int, week: Int, marker: String) {
        val dir = SlotSaveRepo.slotDir(slot)
        dir.mkdirs()
        File(dir, "persist.game.json").writeText("{\"marker\":\"$marker\"}")
        val b = SaveMetaReaderTest.B101Builder()
        b.rootAdd(b.i("total_weeks", week))
        File(dir, "persist.campaign_log.json").writeBytes(b.build())
    }

    @Test fun perSlotWeekAutoBackupsAndRestoreStayIsolatedWithLabels() {
        writeSlot(0, 38, "s0-v1")
        writeSlot(1, 5, "s1-v1")

        val s0w38 = SlotSaveRepo.create(0, SaveRetention.REASON_WEEK_AUTO, 38)
        assertEquals(SnapshotPool.WEEK_AUTO, s0w38.pool)
        assertEquals(38, s0w38.week)
        assertEquals("第 38 周自动备份", s0w38.reasonText)
        assertEquals("slot_1", s0w38.file.parentFile!!.name)

        // 改 slot_0 再打第 39 周包，同时改 slot_1 内容确认单槽位还原不影响其它槽位。
        writeSlot(0, 39, "s0-v2")
        SlotSaveRepo.create(0, "week-auto", 39)
        writeSlot(1, 6, "s1-changed")

        SlotSaveRepo.restore(0, s0w38.file)
        assertEquals("{\"marker\":\"s0-v1\"}", File(SlotSaveRepo.slotDir(0), "persist.game.json").readText())
        assertEquals(38, SaveMetaReader.readWeek(SlotSaveRepo.slotDir(0)))
        assertEquals("{\"marker\":\"s1-changed\"}", File(SlotSaveRepo.slotDir(1), "persist.game.json").readText())

        // 还原前安全包进入安全池，周自动池仍有 2 份（第 38 与第 39 周包未互相挤掉）。
        val list = SlotSaveRepo.list(0)
        assertEquals(2, list.count { it.pool == SnapshotPool.WEEK_AUTO })
        assertEquals(1, list.count { it.pool == SnapshotPool.SAFETY && it.reason == "before-restore" })
    }

    @Test fun restoreAlignsBaselineToRestoredWeekSoNextForwardWeekTriggersImmediately() {
        WeekAutoBackup.initForTests(tmp.newFolder("internal-files"))
        val state = WeekBackupStateStore(File(tmp.root, "internal-files/week-auto-backup"))
        writeSlot(0, 12, "week12")
        val snap12 = SlotSaveRepo.create(0, "manual")
        state.setLastWeek(0, 12)

        // 之后玩到第 50 周，再手动还原回第 12 周的备份：lastWeek 必须在槽位锁内对齐到 12，而不是停在 50。
        state.setLastWeek(0, 50)
        SlotSaveRepo.restore(0, snap12.file)
        assertEquals(12, state.lastWeek(0))

        // 推进到第 13 周：状态机判定为前进并触发打包（而不是把 13 < 50 当成回滚降基准漏掉）。
        writeSlot(0, 13, "week13")
        val outcome = WeekAutoBackupCore.execute(
            stateStore = state, slot = 0,
            hasSave = true, observedWeek = SaveMetaReader.readWeek(SlotSaveRepo.slotDir(0)),
            pack = { w -> SlotSaveRepo.create(0, SaveRetention.REASON_WEEK_AUTO, w) },
        )
        assertEquals(WeekRunOutcome.PACKED, outcome.outcome)
        assertEquals(13, state.lastWeek(0))
    }

    @Test fun clearSlotMakesSafetyBackupResetsBaselineCallbackAndKeepsOldWeekZipsForRescue() {
        writeSlot(1, 50, "old-campaign")
        SlotSaveRepo.create(1, "week-auto", 48)
        SlotSaveRepo.create(1, "week-auto", 49)
        SlotSaveRepo.create(1, "week-auto", 50)
        SlotSaveRepo.create(1, "manual")

        WeekAutoBackup.initForTests(tmp.newFolder("internal-files"))
        val state = WeekBackupStateStore(File(tmp.root, "internal-files/week-auto-backup"))
        state.setLastWeek(1, 50)

        val had = SlotSaveRepo.clearSlot(1)
        assertTrue(had)
        assertNull("清槽后该槽位周基准必须重置为未初始化", state.lastWeek(1))
        assertEquals(0, SlotSaveRepo.slotDir(1).listFiles().orEmpty().size)

        val after = SlotSaveRepo.list(1)
        assertEquals(3, after.count { it.pool == SnapshotPool.WEEK_AUTO })
        assertEquals(1, after.count { it.pool == SnapshotPool.MANUAL })
        assertTrue(after.any { it.reason == "before-delete" && it.pool == SnapshotPool.SAFETY })

        // 删档重建后：新档第 1 周产生新周包，旧高周包仍在；新档出到第 4 周时旧周包全部轮换出局。
        writeSlot(1, 1, "new-campaign")
        SlotSaveRepo.create(1, "week-auto", 1)
        assertEquals(3, SlotSaveRepo.list(1).count { it.pool == SnapshotPool.WEEK_AUTO })
        assertEquals(1, SlotSaveRepo.list(1).count { it.pool == SnapshotPool.MANUAL })
        assertTrue(SlotSaveRepo.list(1).any { it.pool == SnapshotPool.MANUAL })

        SlotSaveRepo.create(1, "week-auto", 2)
        SlotSaveRepo.create(1, "week-auto", 3)
        val weeksLeft = SlotSaveRepo.list(1).filter { it.pool == SnapshotPool.WEEK_AUTO }.mapNotNull { it.week }.toSet()
        assertEquals(setOf(1, 2, 3), weeksLeft)
    }

    @Test fun manualAndExternalFilesSurviveAnyNumberOfSlotWeekAndSafetyBackups() {
        writeSlot(0, 10, "v")
        repeat(30) { SlotSaveRepo.create(0, "manual") }
        val external = File(SlotSaveRepo.snapDir(0), "user-copy.zip").apply {
            parentFile!!.mkdirs()
            writeText("external")
        }
        repeat(15) { SlotSaveRepo.create(0, "week-auto", 100 + it) }
        repeat(15) { SlotSaveRepo.create(0, "before-restore") }

        val list = SlotSaveRepo.list(0)
        assertEquals(30, list.count { it.pool == SnapshotPool.MANUAL })
        assertEquals(3, list.count { it.pool == SnapshotPool.WEEK_AUTO })
        assertEquals(10, list.count { it.pool == SnapshotPool.SAFETY })
        assertEquals(1, list.count { it.pool == SnapshotPool.EXTERNAL })
        assertEquals("external", external.readText())
    }
}
