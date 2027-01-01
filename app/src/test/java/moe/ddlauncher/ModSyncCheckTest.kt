package moe.ddlauncher

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModSyncCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun setRoot() { SaveSlots.alternateRoot = tmp.root }
    @After fun clearRoot() { SaveSlots.alternateRoot = null }

    private fun mod(id: String, title: String = id) = ModInfo(
        dir = File(tmp.root, id), title = title, version = "", workshopId = "",
        language = "", tags = emptyList(), description = "", iconFile = null,
        enabled = true, prepared = true, fileCount = 0, sizeBytes = 0L, modified = 0L,
        notes = emptyList(), logicalName = id,
    )

    private fun writeB101(slot: Int, refs: List<ModRef>, includeApplied: Boolean = true) {
        val b = SaveMetaReaderTest.B101Builder()
        if (includeApplied) {
            val ap = b.obj("applied_ugcs_1_0")
            refs.forEachIndexed { i, r ->
                val e = b.obj(i.toString(), parent = ap)
                b.addToParent(e, b.s("name", r.name), b.s("source", r.source))
            }
        }
        val pers = b.obj("persistent_ugcs")
        b.obj("applied_ugcs_1_0", parent = pers)
        b.rootAdd(b.s("game_mode", "base"), b.s("estatename", "S$slot"))
        val dir = File(tmp.root, "profile_$slot").apply { mkdirs() }
        File(dir, "persist.game.json").writeBytes(b.build())
    }

    private fun bytesOf(slot: Int) = SaveSlots.gameFile(slot).readBytes()

    @Test fun isSyncedChecksNameSourceAndOrderReadOnly() {
        writeB101(0, listOf(ModRef("Alpha", MOD_LOCAL_SOURCE), ModRef("Beta", MOD_LOCAL_SOURCE)))
        val a = mod("a", "Alpha")
        val b = mod("b", "Beta")
        val before = bytesOf(0)

        assertTrue(ModOrderSync.isSynced(listOf(a, b), 0) == true)
        assertEquals(false, ModOrderSync.isSynced(listOf(b, a), 0))
        assertEquals(false, ModOrderSync.isSynced(listOf(a), 0))
        assertEquals(true, ModOrderSync.isSynced(listOf(a), 0, missingNames = listOf("Beta")))
        assertFalse(File(tmp.root, "profile_0/persist.game.json.bak").exists())
        assertTrue(before.contentEquals(bytesOf(0)))

        // source 不同（Steam 残留）不算已同步
        writeB101(1, listOf(ModRef("Alpha", MOD_LOCAL_SOURCE), ModRef("Beta", "Steam")))
        assertEquals(false, ModOrderSync.isSynced(listOf(a, b), 1))
    }

    @Test fun zeroModSaveWithoutAppliedNodeIsInSyncOnlyWhenExpectEmpty() {
        writeB101(0, emptyList(), includeApplied = false)
        assertEquals(true, ModOrderSync.isSynced(emptyList(), 0))
        val m = mod("m", "M")
        assertEquals(false, ModOrderSync.isSynced(listOf(m), 0))

        val st = SlotMods.State(emptyList(), listOf("m"))
        val r = ModSyncCheck.runOnOpen(
            mods = listOf(m), slotStates = mapOf(0 to st), isGameRunning = { false }, onPresetCleared = {},
        )
        assertEquals(listOf(0), r.alreadySynced)
        assertTrue(r.issues.isEmpty())
        assertEquals(true, ModOrderSync.isSynced(emptyList(), 0))
    }

    @Test fun runOnOpenWhenStoppedRepairsDesyncedAndKeepsOthers() {
        val a = mod("a", "Alpha")
        val b = mod("b", "Beta")
        // 槽 0：已一致
        writeB101(0, listOf(ModRef("Alpha", MOD_LOCAL_SOURCE)))
        // 槽 1：文件里是 OldMod，且与预设（Beta + 未安装 Lost）不同
        writeB101(1, listOf(ModRef("OldMod", MOD_LOCAL_SOURCE), ModRef("Lost", "Steam")))
        // 槽 2：目标启用里有两个重复 Title，无法自动对齐
        writeB101(2, listOf(ModRef("Dup", MOD_LOCAL_SOURCE)))
        // 槽 3：从未配置过的不需关心，只放未建档槽在 slotStates 里验证会被跳过
        val allStates = mapOf(
            0 to SlotMods.State(listOf("a"), listOf("a")),
            1 to SlotMods.State(listOf("b"), listOf("b"), missingNames = listOf("Lost")),
            2 to SlotMods.State(listOf("d1", "d2"), listOf("d1", "d2")),
        )
        val slot2Before = bytesOf(2)
        val cleared = mutableListOf<Int>()

        val report = ModSyncCheck.runOnOpen(
            mods = listOf(a, b, mod("d1", "Dup"), mod("d2", "Dup")),
            slotStates = allStates,
            isGameRunning = { false },
            onPresetCleared = { cleared.add(it) },
        )

        assertEquals(listOf(0), report.alreadySynced)
        assertEquals(listOf(1), report.repaired)
        assertEquals(setOf(2), report.issues.keys)
        assertTrue(report.issues[2].orEmpty().contains("<Title>"))
        assertFalse(report.allSynced)
        assertTrue(cleared.contains(0) && cleared.contains(1) && 2 !in cleared)

        // 槽 1 已按期望写入（Beta + 保留原 Steam source 的 Lost），并再次检查判定已同步
        assertEquals(
            listOf(ModRef("Beta", MOD_LOCAL_SOURCE), ModRef("Lost", "Steam")),
            BinarySave.appliedRefs(bytesOf(1)),
        )
        assertEquals(true, ModOrderSync.isSynced(listOf(b), 1, listOf("Lost")))
        assertTrue(slot2Before.contentEquals(bytesOf(2)))
        assertTrue(report.summary.contains("自动对齐 1"))
    }

    @Test fun runOnOpenWhenGameRunningOnlyReadsAndReportsWithoutWriting() {
        val a = mod("a", "Alpha")
        val b = mod("b", "Beta")
        writeB101(0, listOf(ModRef("Alpha", MOD_LOCAL_SOURCE)))
        writeB101(1, listOf(ModRef("Alpha", MOD_LOCAL_SOURCE)))
        val before1 = bytesOf(1)
        val cleared = mutableListOf<Int>()

        val report = ModSyncCheck.runOnOpen(
            mods = listOf(a, b),
            slotStates = mapOf(
                0 to SlotMods.State(listOf("a"), listOf("a")),
                1 to SlotMods.State(listOf("b"), listOf("b")), // 期望 Beta，但文件还是 Alpha
            ),
            isGameRunning = { true },
            onPresetCleared = { cleared.add(it) },
        )

        assertEquals(listOf(0), report.alreadySynced)
        assertTrue(report.repaired.isEmpty())
        assertTrue(report.issues[1].orEmpty().contains("游戏仍在运行"))
        assertTrue(before1.contentEquals(bytesOf(1)))
        assertTrue(cleared.isEmpty())
    }

    @Test fun runOnOpenNormalizesLegacyJsonSourceAndClearsPresetCallback() {
        val dir = File(tmp.root, "profile_0").apply { mkdirs() }
        File(dir, "persist.game.json").writeText(
            """{"base_root":{"game_mode":"base","applied_ugcs_1_0":{"0":{"name":"OldTitle","source":"Steam"}}}}""",
        )
        val m = mod("folder", "New Title").copy(workshopId = "999")
        // 显式期望启用 New Title（如脏预设），旧 JSON 的 Steam source 会被规范化写入
        val cleared = mutableListOf<Int>()
        val report = ModSyncCheck.runOnOpen(
            mods = listOf(m),
            slotStates = mapOf(0 to SlotMods.State(listOf("folder"), listOf("folder"))),
            isGameRunning = { false },
            onPresetCleared = { cleared.add(it) },
        )
        assertEquals(listOf(0), report.repaired)
        assertTrue(report.allSynced)
        assertEquals(listOf(0), cleared)
        val readBack = SaveMetaReader.read(dir).modRefs
        assertEquals(listOf(ModRef("New Title", MOD_LOCAL_SOURCE)), readBack)
        assertTrue(ModOrderSync.isSynced(listOf(m), 0) == true)
    }
}
