package moe.ddlauncher

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 走真实的槽位扫描、分组文件、格式解析和读改写流程，所有文件均位于临时目录。 */
class ModSyncCheckTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var groups: ModGroups
    private lateinit var sync: ModSyncCheck
    private val alpha by lazy { mod("a", "Alpha") }
    private val beta by lazy { mod("b", "Beta") }
    private val mods by lazy { listOf(alpha, beta) }
    private val fallback by lazy { File(tmp.root, "fallback/groups.json") }

    @Before fun setRoot() {
        SaveSlots.alternateRoot = tmp.newFolder("save")
        Game.alternateModsDir = tmp.newFolder("mods")
        groups = ModGroups(fallback)
        sync = ModSyncCheck(groups) { false }
    }

    @After fun clearRoot() {
        SaveSlots.alternateRoot = null
        Game.alternateModsDir = null
    }

    private fun mod(id: String, title: String) = ModInfo(
        dir = File(Game.modsDir(), id), title = title, version = "", workshopId = "",
        language = "", tags = emptyList(), description = "", iconFile = null,
        enabled = true, prepared = true, fileCount = 0, sizeBytes = 0L, modified = 0L,
        notes = emptyList(), logicalName = id,
    )

    private fun local(name: String) = ModRef(name, MOD_LOCAL_SOURCE)
    private fun game(slot: Int = 0) = SaveSlots.gameFile(slot).apply { parentFile!!.mkdirs() }
    private fun refs(slot: Int = 0) = SaveMetaReader.read(SaveSlots.slotDir(slot)).modRefs
    private fun refresh(library: List<ModInfo> = mods) = runBlocking { sync.runOnOpen { library } }
    private fun preset(slot: Int, vararg ids: String) {
        assertTrue(groups.setSlotMods(slot, SlotMods.State(ids.toList(), ids.toList()), pending = true))
    }

    private fun writeB101(slot: Int, vararg refs: ModRef) {
        val b = SaveMetaReaderTest.B101Builder()
        val ap = b.obj(SaveLists.APPLIED)
        refs.forEachIndexed { i, ref -> b.obj(i.toString(), b.s("name", ref.name), b.s("source", ref.source), parent = ap) }
        b.obj(SaveLists.APPLIED, parent = b.obj("persistent_ugcs"))
        b.rootAdd(b.s("game_mode", "base"), b.s("estatename", "S$slot"))
        game(slot).writeBytes(b.build())
    }

    @Test fun isSyncedChecksNameSourceAndOrderReadOnly() {
        writeB101(0, local("Alpha"), local("Beta"))
        val before = game().readBytes()
        val config = SaveMetaReader.read(SaveSlots.slotDir(0)).config!!
        assertTrue(ModOrderSync.isSynced(mods, config))
        assertFalse(ModOrderSync.isSynced(mods.reversed(), config))
        assertFalse(ModOrderSync.isSynced(listOf(alpha), config))
        assertTrue(ModOrderSync.isSynced(listOf(alpha), config, listOf(local("Beta"))))
        assertFalse(File(game().path + ".bak").exists())
        assertArrayEquals(before, game().readBytes())
        writeB101(1, local("Alpha"), ModRef("Beta", "Steam"))
        assertFalse(ModOrderSync.isSynced(mods, SaveMetaReader.read(SaveSlots.slotDir(1)).config!!))
    }

    @Test fun omittedListAndExplicitEmptyAreBothValidAndStayUntouched() {
        game().writeBytes(SaveMetaReaderTest.B101Builder().apply {
            rootAdd(s("game_mode", "base"))
            obj(SaveLists.APPLIED, parent = obj("persistent_ugcs"))
        }.build())
        writeB101(1)
        val result = refresh()
        assertTrue(result.issues.isEmpty())
        assertTrue(result.repaired.isEmpty())
        assertNull(result.slots[0].meta.config!!.applied)
        assertEquals(emptyList<ModRef>(), result.slots[1].meta.config!!.applied)
        val config = result.slots[0].meta.config!!
        assertTrue(ModOrderSync.isSynced(emptyList(), config))
        assertFalse(ModOrderSync.isSynced(mods, config))
        assertFalse(File(game().path + ".bak").exists())
    }

    @Test fun onlyOfficialSlotsAreRepairedAndErrorsAreIsolated() {
        writeB101(0, local("Alpha"))
        writeB101(1, local("Alpha"), ModRef("Lost", "Steam"))
        writeB101(2, local("Dup"))
        writeB101(3, ModRef("Alpha", "Steam"))
        preset(0, "a")
        preset(1, "b")
        preset(2, "d1", "d2")
        val original = game(2).readBytes()
        val result = refresh(mods + listOf(mod("d1", "Dup"), mod("d2", "Dup")))
        assertEquals(listOf(1), result.repaired)
        assertEquals(setOf(2), result.issues.keys)
        assertTrue(result.issues.getValue(2).contains("多个 MOD"))
        assertEquals(setOf(2), result.groups.slotPreset)
        assertEquals(listOf(local("Beta"), ModRef("Lost", "Steam")), refs(1))
        assertTrue(ModOrderSync.isSynced(listOf(beta), result.slots[1].meta.config!!, listOf(ModRef("Lost", "Steam"))))
        assertArrayEquals(original, game(2).readBytes())
        assertEquals(listOf(ModRef("Alpha", "Steam")), refs(3))
    }

    @Test fun timeoutKeepsWholeScanReadOnlyEvenIfGameExitsDuringScan() {
        writeB101(0, local("Alpha"))
        writeB101(1, local("Alpha"))
        preset(0, "a")
        preset(1, "b")
        val before = game(1).readBytes()
        var alive = true
        val result = runBlocking {
            ModSyncCheck(groups) { alive }.runOnOpen(exitGraceMillis = 1) { readOnly ->
                assertTrue(readOnly)
                alive = false
                mods
            }
        }
        assertTrue(result.repaired.isEmpty())
        assertEquals(setOf(1), result.issues.keys)
        assertTrue(result.issues.getValue(1).contains("游戏仍在运行"))
        assertArrayEquals(before, game(1).readBytes())
        assertEquals(setOf(0, 1), result.groups.slotPreset)
        assertFalse(File(game(1).path + ".bak").exists())
    }

    @Test fun scanUsesFinalSaveAndNewlyCreatedSlotAfterExitGracePeriod() {
        writeB101(0, local("Alpha"))
        var polls = 0
        sync = ModSyncCheck(groups) {
            if (++polls == 2) {
                writeB101(0, local("Beta"))
                writeB101(1, local("Alpha"), local("Beta"))
            }
            polls == 1
        }
        val result = refresh()
        assertTrue(result.repaired.isEmpty())
        assertEquals(listOf("b"), result.states.getValue(0).enabledIds)
        assertEquals(listOf("a", "b"), result.states.getValue(1).enabledIds)
        assertEquals(listOf(local("Beta")), refs())
        assertEquals(listOf(local("Alpha"), local("Beta")), refs(1))
    }

    @Test fun staleVersionStopsEditAndLaunchEvenForSameSizeAndTimestamp() {
        writeB101(0, local("Alpha"))
        val scan = refresh()
        val oldTime = game().lastModified()
        writeB101(0, local("Other"))
        game().setLastModified(oldTime)
        val original = game().readBytes()
        val library = SlotMods.Library(mods)
        val plan = SlotMods.planLaunchModSync(0, listOf(0), scan.states)
        assertThrows(IllegalStateException::class.java) {
            sync.prepareLaunch(plan, scan.slots, scan.states, library, listOf(alpha, beta.copy(enabled = false)))
        }
        assertThrows(IllegalStateException::class.java) {
            sync.saveEdit(scan.slots[0], scan.states.getValue(0).toggle(listOf("a"), false), library)
        }
        val version = scan.slots[0].meta.config!!.version
        assertFalse(ModOrderSync.writeDlc(listOf("runaway"), 0, version).success)
        assertArrayEquals(original, game().readBytes())
        assertFalse(File(game().path + ".bak").exists())
    }

    @Test fun oversizedAndMalformedFilesCannotBeWrittenOrClearAnEmptyPreset() {
        // 用合法 JSON 加空白填充，防止元数据读取跳过后，写入器重新解析并清空实际列表。
        game().outputStream().buffered().use { out ->
            out.write("""{"game_mode":"base","applied_ugcs_1_0":{"0":{"name":"Alpha","source":"mod_local_source"}}}""".toByteArray())
            val spaces = ByteArray(65536) { 32 }
            repeat(SaveLists.MAX_BYTES / spaces.size) { out.write(spaces) }
        }
        val length = game().length()
        game(1).writeBytes(ByteArray(64).apply { this[0] = 1; this[1] = 0xb1.toByte() })
        game(2).writeText("""{"game_mode":"base","applied_ugcs_1_0":{"0":{"name":"Alpha"},"1":{}}}""")
        for (slot in 0..2) preset(slot)
        val result = refresh()
        assertEquals(setOf(0, 1, 2), result.issues.keys)
        assertEquals(setOf(0, 1, 2), result.groups.slotPreset)
        for (slot in 0..2) {
            assertEquals(-1, result.slots[slot].modCount)
            assertNull(result.slots[slot].meta.config)
            assertFalse(ModOrderSync.write(emptyList(), slot).success)
            assertFalse(File(game(slot).path + ".bak").exists())
            assertThrows(IllegalStateException::class.java) { SlotMods.planLaunchModSync(slot, listOf(slot), result.states) }
        }
        assertEquals(length, game().length())
    }

    @Test fun steamMigrationRemembersUniqueWorkshopMatchAcrossRescanAndRestart() {
        game().writeText("""{"base_root":{"game_mode":"base","applied_ugcs_1_0":{"0":{"name":"888","source":"Steam"}}}}""")
        val sameTitle = listOf(mod("a", "Shared").copy(workshopId = "111"), mod("z", "Shared").copy(workshopId = "888"))
        val result = refresh(sameTitle)
        assertEquals(listOf(0), result.repaired)
        assertTrue(result.issues.isEmpty())
        assertEquals(listOf(local("Shared")), refs())
        assertEquals(listOf("z"), result.states.getValue(0).enabledIds)
        assertEquals(listOf("z"), refresh(sameTitle.reversed()).states.getValue(0).enabledIds)
        assertEquals(listOf("z"), ModGroups(fallback).snapshot().slotEnabledOf(0))
    }

    @Test fun cannotMigrateAmbiguousTitleWhenDirectoryChoiceCannotBePersisted() {
        writeB101(0, ModRef("888", "Steam"))
        val original = game().readBytes()
        blockGroupWrites()
        val result = refresh(listOf(mod("a", "Shared"), mod("z", "Shared").copy(workshopId = "888")))
        assertTrue(result.issues.getValue(0).contains("同名"))
        assertArrayEquals(original, game().readBytes())
    }

    @Test fun changingSaveBeforeMigrationLeavesDirectoryChoiceUntouched() {
        val sameTitle = listOf(mod("a", "Shared"), mod("z", "Shared").copy(workshopId = "888"))
        val library = SlotMods.Library(sameTitle)
        writeB101(0, ModRef("888", "Steam"))
        val target = SaveSlots.list()[0]
        val state = library.resolve(target, groups.snapshot())
        writeB101(0, local("Shared"))
        assertThrows(IllegalStateException::class.java) { sync.saveEdit(target, state, library) }
        assertNull(groups.snapshot().slotEnabledOf(0))
        assertEquals(listOf(local("Shared")), refs())
    }

    @Test fun missingPresetIdIsRetriedAfterReinstall() {
        writeB101(0)
        preset(0, "a", "b")
        val original = game().readBytes()
        val partial = refresh(listOf(alpha))
        assertTrue(partial.issues.getValue(0).contains("b"))
        assertEquals(setOf(0), partial.groups.slotPreset)
        assertArrayEquals(original, game().readBytes())
        val full = refresh()
        assertTrue(full.issues.isEmpty())
        assertEquals(listOf(local("Alpha"), local("Beta")), refs())
        assertTrue(full.groups.slotPreset.isEmpty())
    }

    private fun blockGroupWrites() {
        File(Game.modsDir(), ".launcher-groups.json.tmp").apply { mkdir(); resolve("keep").writeText("x") }
        fallback.parentFile!!.writeText("blocked")
    }

    @Test fun failedSlotResetReportsFailureWithoutDroppingCachedPreset() {
        preset(0, "a")
        assertTrue(groups.setSlotDlc(0, listOf("runaway")))
        val saved = groups.snapshot()
        blockGroupWrites()
        assertFalse(groups.clearSlotModConfig(0))
        assertEquals(saved, groups.snapshot())
        assertEquals(saved, ModGroups(fallback).snapshot())
    }

    @Test fun failedPresetClearIsReportedForRepairedAndAlreadySyncedSlots() {
        writeB101(0)
        writeB101(1, local("Beta"))
        preset(0, "a")
        preset(1, "b")
        blockGroupWrites()
        val result = refresh()
        assertEquals(setOf(0, 1), result.issues.keys)
        assertTrue(result.issues.values.all { it.contains("清除待写预设") })
        assertEquals(setOf(0, 1), result.groups.slotPreset)
        assertEquals(listOf(local("Alpha")), result.slots[0].meta.modRefs)
        assertTrue(result.repaired.isEmpty())
    }

    @Test fun restoringModsCannotReplayAnOldPendingPresetOverImportedSave() {
        val store = SnapshotStore(SnapshotStore.Kind.MODS, Game.modsDir(), tmp.newFolder("backups"))
        for (m in mods) {
            m.dir.mkdirs()
            File(m.dir, "project.xml").writeText(ProjectXml.template(m.title))
        }
        preset(0, "a") // 旧版在空槽编辑后产生的待写状态
        val archive = store.create()
        assertTrue(groups.clearSlotPresets(0))
        writeB101(0, local("Beta"))
        val imported = game().readBytes()
        store.restore(archive, prepareStage = groups::prepareRestore)
        val result = refresh()
        assertTrue(result.issues.isEmpty())
        assertTrue(result.groups.slotPreset.isEmpty())
        assertEquals(listOf("a"), result.groups.slotEnabledOf(0))
        assertEquals(listOf("b"), result.states.getValue(0).enabledIds)
        assertArrayEquals(imported, game().readBytes())
    }

    @Test fun archiveWithoutGroupFileCannotReviveFallbackPendingMarker() {
        val store = SnapshotStore(SnapshotStore.Kind.MODS, Game.modsDir(), tmp.newFolder("backups"))
        alpha.dir.mkdirs()
        File(alpha.dir, "project.xml").writeText(ProjectXml.template(alpha.title))
        val archive = store.create()
        fallback.parentFile!!.mkdirs()
        fallback.writeText("""{"slotEnabled":{"0":["a"]},"slotPreset":[0]}""")
        assertTrue(fallback.setLastModified(System.currentTimeMillis() + 5000))
        writeB101(0, local("Beta"))
        val original = game().readBytes()
        store.restore(archive, prepareStage = groups::prepareRestore)
        val result = refresh()
        assertTrue(result.groups.slotPreset.isEmpty())
        assertEquals(listOf("a"), result.groups.slotEnabledOf(0))
        assertArrayEquals(original, game().readBytes())
    }

    @Test fun fallbackClearSurvivesRestartEvenIfPrimaryHasANewerTimestamp() {
        writeB101(0, local("Alpha"))
        preset(0, "a")
        val primary = File(Game.modsDir(), ".launcher-groups.json")
        assertTrue(primary.setLastModified(System.currentTimeMillis() + 5000))
        val blocked = File(primary.path + ".tmp")
        assertTrue(blocked.mkdir())
        blocked.resolve("keep").writeText("x")
        assertTrue(refresh().issues.isEmpty())
        assertTrue(ModGroups(fallback).snapshot().slotPreset.isEmpty())
        assertTrue(blocked.deleteRecursively())
        preset(1, "b")
        assertEquals(setOf(1), ModGroups(fallback).snapshot().slotPreset)
    }

    @Test fun newSaveAppearingDuringMenuPreparationDoesNotArmAnyDraft() {
        val library = SlotMods.Library(mods)
        for (slot in 0..1) {
            sync.saveEdit(SaveSlots.list()[slot], SlotMods.State(listOf("a"), listOf("a", "b")), library)
        }
        val scan = refresh()
        val plan = SlotMods.planLaunchModSync(null, emptyList(), scan.states, scan.groups.slotEnabled.keys)
        writeB101(1, local("Beta"))
        assertThrows(IllegalStateException::class.java) {
            sync.prepareLaunch(plan, scan.slots, scan.states, library, listOf(alpha, beta.copy(enabled = false)))
        }
        assertTrue(groups.snapshot().slotPreset.isEmpty())
        assertEquals(listOf(local("Beta")), refs(1))
    }

    @Test fun editingIncompletePendingDraftCannotDropAnUninstalledId() {
        preset(0, "a", "b")
        val scan = refresh(listOf(alpha))
        val next = scan.states.getValue(0).toggle(listOf("a"), false)
        assertThrows(IllegalStateException::class.java) {
            sync.saveEdit(scan.slots[0], next, SlotMods.Library(listOf(alpha)))
        }
        assertEquals(listOf("a", "b"), groups.snapshot().slotEnabledOf(0))
        assertEquals(setOf(0), groups.snapshot().slotPreset)
    }

    @Test fun newSaveManualOrderPersistsSeparatelyFromDraftAndGroupOrder() {
        val library = SlotMods.Library(mods)
        val slot = SaveSlots.list()[0]
        val initial = library.resolve(slot, groups.snapshot())
        assertTrue(initial.groupOrdered)
        val libOrder = groups.snapshot().libraryOrderIds(mods)
        assertEquals(libOrder, initial.orderIds)

        // 手动拖动只把顺序标为手动，不因为空槽草稿进入 slotPreset
        val manual = initial.toggle(listOf("a", "b"), true).reorder(listOf("a", "b"), listOf("b", "a"))
        assertNull(sync.saveEdit(slot, manual, library, markCustomOrder = true))
        val snap = ModGroups(fallback).snapshot()
        assertTrue(snap.slotPreset.isEmpty())
        assertTrue(snap.hasCustomSlotOrder(0))

        // 库内顺序反转后：已手动排序的槽位保持手动顺序，未手动排序的槽位跟随新库顺序
        assertTrue(groups.setOrder("", libOrder.reversed()))
        val manualResolved = library.resolve(SaveSlots.list()[0], groups.snapshot())
        assertEquals(listOf("b", "a"), manualResolved.enabledIds)
        assertEquals(manual.orderIds, manualResolved.orderIds)
        val followResolved = library.resolve(SaveSlots.list()[1], groups.snapshot())
        assertEquals(libOrder.reversed(), followResolved.orderIds)
    }

    @Test fun clearSlotModConfigClearsCustomOrderAndPreservesItWhenSaveFails() {
        val slot = SaveSlots.list()[0]
        val library = SlotMods.Library(mods)
        val manual = library.resolve(slot, groups.snapshot()).toggle(listOf("b"), true)
        assertTrue(groups.setSlotMods(0, manual, pending = false, markCustomOrder = true))
        assertTrue(groups.setSlotMods(1, manual, pending = false, markCustomOrder = true))
        assertTrue(groups.snapshot().hasCustomSlotOrder(0))

        assertTrue(groups.clearSlotModConfig(1))
        assertFalse(groups.snapshot().hasCustomSlotOrder(1))

        blockGroupWrites()
        assertFalse(groups.clearSlotModConfig(0))
        assertTrue(groups.snapshot().hasCustomSlotOrder(0))
        assertTrue(ModGroups(fallback).snapshot().hasCustomSlotOrder(0))
    }

    @Test fun emptySlotDraftOnlyBecomesPendingOnLaunch() {
        val draft = SlotMods.State(listOf("b"), listOf("b", "a"))
        assertNull(sync.saveEdit(SaveSlots.list()[0], draft, SlotMods.Library(mods)))
        val scan = refresh()
        assertTrue(scan.groups.slotPreset.isEmpty())
        assertEquals(listOf("b"), scan.states.getValue(0).enabledIds)
        val plan = SlotMods.planLaunchModSync(null, emptyList(), scan.states, scan.groups.slotEnabled.keys)
        sync.prepareLaunch(plan, scan.slots, scan.states, SlotMods.Library(mods), listOf(alpha.copy(enabled = false), beta))
        assertEquals(setOf(0), groups.snapshot().slotPreset)
        assertFalse(SaveSlots.gameFile(0).exists())
        writeB101(0)
        assertTrue(refresh().groups.slotPreset.isEmpty())
        assertEquals(listOf(local("Beta")), refs())
    }
}
