package moe.ddlauncher

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModOrderSyncTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun setRoot() { SaveSlots.alternateRoot = tmp.root }
    @After fun clearRoot() { SaveSlots.alternateRoot = null }

    private fun mod(id: String, title: String) = ModInfo(
        dir = File(tmp.root, id), title = title, version = "", workshopId = "",
        language = "", tags = emptyList(), description = "", iconFile = null,
        enabled = true, prepared = true, fileCount = 0, sizeBytes = 0L, modified = 0L,
        notes = emptyList(), logicalName = id,
    )

    private fun assertChanged(result: ModOrderSync.Result) {
        assertTrue(result.summary, result.success)
        assertTrue(result.summary, result.changed)
    }

    private fun assertFailed(result: ModOrderSync.Result, slot: Int = 0) {
        assertEquals(slot, result.slot)
        assertFalse(result.summary, result.success)
        assertFalse(result.summary, result.changed)
        assertNotNull(result.reason)
    }

    @Test fun writesOnlyTargetSlotInExactOrderEvenWhenAllOffOrEmpty() {
        val slot0 = File(tmp.root, "profile_0").apply { mkdirs() }
        val slot1 = File(tmp.root, "profile_1").apply { mkdirs() }
        File(slot0, "persist.game.json").writeBytes(gameBytes(listOf("OldOne", "OldTwo")))
        File(slot1, "persist.game.json").writeBytes(gameBytes(listOf("OtherSaveMod")))
        val slot1Before = File(slot1, "persist.game.json").readBytes()

        val mA = mod("a", "Mod A")
        val mB = mod("b", "Mod B")
        val mC = mod("c", "Mod C")

        val r0 = ModOrderSync.write(listOf(mB, mC), slot = 0)
        assertChanged(r0)
        assertEquals(listOf("Mod B", "Mod C"), readOrder(0))
        assertArrayEquals("其它存档绝不能被改动", slot1Before, File(slot1, "persist.game.json").readBytes())

        // 另一个存档写自己的顺序，不反过来影响 slot 0
        val r1 = ModOrderSync.write(listOf(mA), slot = 1)
        assertChanged(r1)
        assertEquals(listOf("Mod A"), readOrder(1))
        assertEquals(listOf("Mod B", "Mod C"), readOrder(0))

        // 全关：启用列表被清空
        val rOff = ModOrderSync.write(emptyList(), slot = 0)
        assertChanged(rOff)
        assertEquals(emptyList<String>(), readOrder(0))

        // 再写回：能从空列表正常恢复（结构完整）
        assertChanged(ModOrderSync.write(listOf(mA, mB), 0))
        assertEquals(listOf("Mod A", "Mod B"), readOrder(0))
    }

    @Test fun b101ReorderKeepsMissingModInPlaceAndRestoresItsPriorityAfterReinstall() {
        val dir = File(tmp.root, "profile_0").apply { mkdirs() }
        File(dir, "persist.game.json").writeBytes(gameBytes(listOf("Alpha", "Beta", "Gamma")))
        val dlc = listOf("crimson_court", "runaway")
        assertChanged(ModOrderSync.writeDlc(dlc, slot = 0))

        val alpha = mod("a", "Alpha")
        val gamma = mod("c", "Gamma")
        val missing = listOf(ModRef("Beta", MOD_LOCAL_SOURCE))
        val result = ModOrderSync.write(listOf(gamma, alpha), slot = 0, missingRefs = missing)
        assertChanged(result)
        val meta = SaveMetaReader.read(dir)
        assertEquals(listOf("Gamma", "Beta", "Alpha"), meta.modNames)
        assertEquals(dlc, meta.dlcNames)

        // 重装 Beta 后按存档中的位置恢复，不追加到已启用列表末尾。
        val restored = SlotMods.Library(listOf(alpha, mod("b", "Beta"), gamma)).resolve(
            hasSave = true, saveModRefs = meta.modRefs,
            savedOrder = listOf("c", "a"), savedEnabled = listOf("c", "a"), presetDirty = false,
        )
        assertEquals(listOf("c", "b", "a"), restored.enabledIds)
        assertTrue(restored.missingRefs.isEmpty())
    }

    @Test fun b101DisablingAllInstalledModsKeepsMissingRefsAndOriginalSource() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json")
        val steam = ModRef("123456", "Steam")
        val lost = ModRef("Lost", MOD_LOCAL_SOURCE)
        file.writeBytes(buildB101(listOf(
            ModRef("Alpha", MOD_LOCAL_SOURCE), steam, ModRef("Gamma", MOD_LOCAL_SOURCE), lost,
        )))

        val missing = listOf(steam, lost)
        assertChanged(ModOrderSync.write(emptyList(), slot = 0, missingRefs = missing))
        assertEquals(missing, BinarySave.appliedRefs(file.readBytes()))
    }

    @Test fun b101KeepsMissingRefsWithSameNameAndDifferentSources() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json")
        file.writeBytes(buildB101(listOf(
            ModRef("123456", MOD_LOCAL_SOURCE), ModRef("123456", "Steam"), ModRef("Old", MOD_LOCAL_SOURCE),
        )))
        checkSameNameMissingRefs(dir)
    }

    @Test fun jsonKeepsMissingRefsWithSameNameAndDifferentSources() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json")
        file.writeText("""{"base_root":{"applied_ugcs_1_0":{
            "0":{"name":"123456","source":"mod_local_source"},
            "1":{"name":"123456","source":"Steam"},
            "2":{"name":"Old","source":"mod_local_source"}
        }}}""")
        checkSameNameMissingRefs(dir)
    }

    private fun checkSameNameMissingRefs(dir: File) {
        val steam = ModRef("123456", "Steam")
        val both = listOf(ModRef("123456", MOD_LOCAL_SOURCE), steam)
        fun resolve(installed: ModInfo) = SlotMods.Library(listOf(installed)).resolve(
            hasSave = true, saveModRefs = SaveMetaReader.read(dir).modRefs,
            savedOrder = emptyList(), savedEnabled = null, presetDirty = false,
        )
        val state = resolve(mod("old", "Old"))
        assertEquals(both, state.missingRefs)
        assertChanged(ModOrderSync.write(emptyList(), slot = 0, missingRefs = state.missingRefs))
        assertEquals(both, SaveMetaReader.read(dir).modRefs)

        // 本地同名项重装后再禁用，只保留缺失的 Steam 引用。
        val local = mod("local", "123456")
        val restored = resolve(local)
        assertEquals(listOf("local"), restored.enabledIds)
        assertEquals(listOf(steam), restored.missingRefs)
        val config = SaveMetaReader.read(dir).config!!
        assertTrue(ModOrderSync.isSynced(listOf(local), config, restored.missingRefs))
        assertFalse(ModOrderSync.isSynced(emptyList(), config, restored.missingRefs))
        assertChanged(ModOrderSync.write(emptyList(), slot = 0, missingRefs = restored.missingRefs))
        assertEquals(listOf(steam), SaveMetaReader.read(dir).modRefs)
    }

    @Test fun saveWithoutAppliedUgcsNodeGetsNodeCreatedWhenEnablingFirstMod() {
        // 实测引擎在 0 MOD 存档里直接省略 applied_ugcs_1_0 键（profile_1 样本只有 14 个根子键）
        val dir = File(tmp.root, "profile_0").apply { mkdirs() }
        File(dir, "persist.game.json").writeBytes(buildB101(null))
        assertNull(BinarySave.appliedOrder(SaveSlots.gameFile(0).readBytes()))

        // 写空列表：不新建节点也算一致
        val off = ModOrderSync.write(emptyList(), 0)
        assertTrue(off.summary, off.success)
        assertFalse(off.summary, off.changed)
        assertNull(BinarySave.appliedOrder(SaveSlots.gameFile(0).readBytes()))

        // 写第一个启用 MOD：自动在根下建出 applied_ugcs_1_0 并保留其它键
        val r = ModOrderSync.write(listOf(mod("g", "TestModGamma"), mod("a", "TestModAlpha")), 0)
        assertChanged(r)
        assertEquals(listOf("TestModGamma", "TestModAlpha"), readOrder(0))
        assertEquals(2, SaveMetaReader.read(dir).modNames.size)

        // 再改成全关：节点还在、子项清空
        assertChanged(ModOrderSync.write(emptyList(), 0))
        assertEquals(emptyList<String>(), readOrder(0))
    }

    @Test fun writeDlcUpdatesOnlyDlcListAndNeverTouchesModsOrPersistent() {
        val dir = File(tmp.root, "profile_0").apply { mkdirs() }
        File(dir, "persist.game.json").writeBytes(gameBytes(listOf("TestModAlpha")))
        assertChanged(ModOrderSync.writeDlc(listOf("crimson_court", "shieldbreaker"), slot = 0))

        val r = ModOrderSync.writeDlc(listOf("districts", "flagellant", "runaway"), slot = 0)
        assertChanged(r)
        assertEquals(listOf("districts", "flagellant", "runaway"), BinarySave.listNames(SaveSlots.gameFile(0).readBytes(), "dlc"))
        assertEquals(listOf("TestModAlpha"), BinarySave.appliedOrder(SaveSlots.gameFile(0).readBytes()))

        val meta = SaveMetaReader.read(dir)
        assertEquals(listOf("districts", "flagellant", "runaway"), meta.dlcNames)
        assertEquals(listOf("TestModAlpha"), meta.modNames)

        // 全关（空列表）后再次开启
        assertChanged(ModOrderSync.writeDlc(emptyList(), slot = 0))
        assertEquals(emptyList<String>(), SaveMetaReader.read(dir).dlcNames)
        assertChanged(ModOrderSync.writeDlc(listOf("color_of_madness"), slot = 0))
        assertEquals(listOf("color_of_madness"), SaveMetaReader.read(dir).dlcNames)

        // 非法 DLC id 被过滤，其它存档不受影响
        assertChanged(ModOrderSync.writeDlc(listOf("not_a_dlc", "crimson_court"), slot = 0))
        assertEquals(listOf("crimson_court"), SaveMetaReader.read(dir).dlcNames)
        assertEquals("DLC", r.kind)
    }

    @Test fun failedTemporaryWriteLeavesOriginalSaveIntactAndReportsFailure() {
        val dir = tmp.newFolder("profile_0")
        val original = gameBytes(listOf("Old"))
        val file = File(dir, "persist.game.json").apply { writeBytes(original) }
        // 启动器专用临时后缀 .launcher-tmp（不占用引擎事务的 .tmp）
        File(dir, "persist.game.json.launcher-tmp").mkdir()

        val mods = ModOrderSync.write(listOf(mod("a", "New")), slot = 0)
        val dlc = ModOrderSync.writeDlc(listOf("runaway"), slot = 0)
        assertFailed(mods)
        assertFailed(dlc)
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun changeDuringCommitKeepsExternalWriteAndCleansUpOnlyLauncherTemp() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json").apply { writeBytes(gameBytes(listOf("Old"))) }
        val replacement = gameBytes(listOf("New"))
        val result = ModOrderSync.write(listOf(mod("a", "Alpha")), 0) { file.writeBytes(replacement) }
        assertFailed(result)
        assertTrue(result.summary.contains("存档已变化"))
        assertArrayEquals(replacement, file.readBytes())
        assertFalse(File(dir, "persist.game.json.launcher-tmp").exists())
    }

    @Test fun engineTmpResidueDoesNotBlockLauncherWriteNorGetDeleted() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json").apply { writeBytes(gameBytes(listOf("Old"))) }
        // 引擎崩溃残留的 .tmp/.old 不由启动器当临时文件使用或清理
        val engineTmp = File(dir, "persist.game.json.tmp").apply { mkdir() }
        val engineOld = File(dir, "persist.game.json.old").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val r = ModOrderSync.write(listOf(mod("a", "New")), slot = 0)
        assertChanged(r)
        assertEquals(listOf("New"), BinarySave.appliedOrder(file.readBytes()))
        assertTrue(engineTmp.isDirectory)
        assertTrue(engineOld.isFile)
        assertFalse(File(dir, "persist.game.json.launcher-tmp").exists())
    }

    @Test fun duplicateOrBlankTitleIsRejectedExplicitlyWithoutTouchingSaveOrCollapsing() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json")

        // b101 重复 Title：两个不同逻辑 id 不能静默合并成一个条目返回成功
        val original = gameBytes(listOf("OldOne"))
        file.writeBytes(original)
        val dup = ModOrderSync.write(listOf(mod("d1", "SameTitle"), mod("d2", "SameTitle")), 0)
        assertFailed(dup)
        assertTrue(dup.reason.orEmpty().contains("<Title>"))
        assertTrue(dup.summary.contains("SameTitle"))
        assertFalse(dup.summary.contains("结构无法识别"))
        assertArrayEquals(original, file.readBytes())

        // 超长 Title（>127 UTF-8 字节）同样明确拒绝，不写半成品
        val longTitle = ModOrderSync.write(listOf(mod("long", "汉".repeat(50))), 0)
        assertFailed(longTitle)
        assertTrue(longTitle.reason.orEmpty().contains("127"))
        assertArrayEquals(original, file.readBytes())

        // 空 Title：引擎登记的是空串而不是目录名，禁止用目录名兜底写入
        val blank = ModOrderSync.write(listOf(mod("blank_folder", "  ")), 0)
        assertFailed(blank)
        assertTrue(blank.reason.orEmpty().contains("<Title>"))
        assertArrayEquals(original, file.readBytes())

        // 明文 JSON 分支同样拒绝重复 Title
        file.writeText("""{"base_root":{"game_mode":"base","applied_ugcs_1_0":{"0":{"name":"OldOne","source":"mod_local_source"}}}}""")
        val jsonBefore = file.readBytes()
        val dupJson = ModOrderSync.write(listOf(mod("d1", "SameTitle"), mod("d2", "SameTitle")), 0)
        assertFailed(dupJson)
        assertArrayEquals(jsonBefore, file.readBytes())
    }

    @Test fun steamSourceMigratesOnlyWhenMatchedAndMissingEntriesKeepOriginalSource() {
        val dir = tmp.newFolder("profile_0")
        File(dir, "persist.game.json").writeBytes(buildB101(listOf(
            ModRef("Alpha", MOD_LOCAL_SOURCE), ModRef("123456", "Steam"), ModRef("Lost", "Steam"),
        )))
        val alpha = mod("a", "Alpha")
        val wsMod = mod("folder_ws", "x2 Combat Speed").copy(workshopId = "123456")
        val meta = SaveMetaReader.read(dir)

        // Steam + workshopId 能被识别为“待迁移的启用项”；Alpha 原本就是本地 source 启用；unknown Steam 进 missing
        val st = SlotMods.Library(listOf(alpha, wsMod)).resolve(
            hasSave = true, saveModRefs = meta.modRefs,
            savedOrder = emptyList(), savedEnabled = null, presetDirty = false,
        )
        assertEquals(listOf("a", "folder_ws"), st.enabledIds)
        assertEquals(listOf(ModRef("Lost", "Steam")), st.missingRefs)

        // 写入启用集合后：Alpha 保持启用、wsMod 规范化为 (Title, mod_local_source)，未安装 Lost 保留原 name+source="Steam"
        val w = ModOrderSync.write(listOf(alpha, wsMod), 0, st.missingRefs)
        assertChanged(w)
        assertEquals(
            listOf(
                ModRef("Alpha", "mod_local_source"),
                ModRef("x2 Combat Speed", "mod_local_source"),
                ModRef("Lost", "Steam"),
            ),
            BinarySave.appliedRefs(SaveSlots.gameFile(0).readBytes()),
        )

        // 本地 source 下，仅 workshopId 或目录名相同而 Title 不匹配时不再误判为已启用
        val localRefs = listOf(ModRef("folder_ws", MOD_LOCAL_SOURCE), ModRef("123456", MOD_LOCAL_SOURCE))
        val folderOnly = SlotMods.Library(listOf(wsMod)).resolve(
            hasSave = true, saveModRefs = localRefs,
            savedOrder = emptyList(), savedEnabled = null, presetDirty = false,
        )
        assertTrue(folderOnly.enabledIds.isEmpty())
        assertEquals(localRefs, folderOnly.missingRefs)
    }

    @Test fun versionedJsonKeepsTheDataWrapperAndAppendsOnlyNewHistoryRefs() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json")
        file.writeText("""{"version":2,"data":{"estatename":"Estate","inraid":true,
            "persistent_ugcs":{"applied_ugcs_1_0":{"2":{"name":"Shared","source":"Steam"}}}}}""")
        assertEquals("Estate", SaveMetaReader.read(dir).estateName)
        val local = mod("m", "Shared")
        assertChanged(ModOrderSync.write(listOf(local), 0))
        assertChanged(ModOrderSync.writeDlc(listOf("runaway"), 0))
        assertChanged(ModOrderSync.write(emptyList(), 0))
        assertChanged(ModOrderSync.write(listOf(local), 0))
        val root = org.json.JSONObject(file.readText())
        assertEquals(2, root.getInt("version"))
        assertFalse(root.has(SaveLists.APPLIED))
        val data = root.getJSONObject("data")
        assertTrue(data.getBoolean("inraid"))
        assertEquals(listOf("runaway"), SaveMetaReader.read(dir).dlcNames)
        val history = data.getJSONObject("persistent_ugcs").getJSONObject(SaveLists.APPLIED)
        assertEquals(2, history.length())
        assertEquals("Steam", history.getJSONObject("2").getString("source"))
        assertEquals(MOD_LOCAL_SOURCE, history.getJSONObject("3").getString("source"))
    }

    @Test fun invalidCompanionListOrTrailingDataPreventsAnyRewrite() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json")
        for (bad in listOf(
            """{"game_mode":"base","dlc":{"0":{}}}""",
            """{"game_mode":"base","applied_ugcs_1_0":null}""",
            """{"game_mode":"base"}{"game_mode":"radiant"}""",
        )) {
            file.writeText(bad)
            assertNull(SaveMetaReader.read(dir).config)
            assertFailed(ModOrderSync.write(listOf(mod("a", "A")), 0))
            assertFailed(ModOrderSync.writeDlc(listOf("runaway"), 0))
            assertEquals(bad, file.readText())
        }
    }

    @Test fun jsonSparseKeysAreReadInNumericOrderAndWriteChecksSource() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json")
        file.writeText(
            """{"base_root":{"game_mode":"base","applied_ugcs_1_0":{"10":{"name":"C","source":"mod_local_source"},"0":{"name":"A","source":"mod_local_source"},"2":{"name":"Lost","source":"Steam"}}}}""",
        )
        val meta = SaveMetaReader.read(dir)
        assertEquals(listOf("A", "Lost", "C"), meta.modNames)
        assertEquals(ModRef("Lost", "Steam"), meta.modRefs[1])

        val r = ModOrderSync.write(listOf(mod("c", "C")), slot = 0, missingRefs = listOf(ModRef("Lost", "Steam")))
        assertChanged(r)
        // Lost 在 old 中索引为 1，keepMissing 插回索引 1
        val expected = listOf(ModRef("C", "mod_local_source"), ModRef("Lost", "Steam"))
        assertEquals(expected, readJsonRefs(file))
        assertEquals(expected, SaveMetaReader.read(dir).modRefs)
        assertFalse(File(dir, "persist.game.json.launcher-tmp").exists())
    }

    private fun readJsonRefs(file: File): List<ModRef> {
        val root = org.json.JSONObject(file.readText()).getJSONObject("base_root").getJSONObject("applied_ugcs_1_0")
        return (0 until root.length()).map { i ->
            val o = root.getJSONObject(i.toString())
            ModRef(o.getString("name"), o.getString("source"))
        }
    }

    @Test fun b101LargerThan511ObjectsReadsAndWritesCleanly() {
        val dir = tmp.newFolder("profile_0")
        val b = SaveMetaReaderTest.B101Builder()
        val fillers = b.obj("fillers")
        // 620 个对象使 A 表远超 511，B flags 里 ai 按 9 位回绕也能正常解析
        for (k in 0 until 620) {
            val fo = b.obj("f$k", parent = fillers)
            b.addToParent(fo, b.i("v", k))
        }
        val applied = b.obj("applied_ugcs_1_0")
        for (i in 0 until 120) {
            val e = b.obj(i.toString(), parent = applied)
            b.addToParent(e, b.s("name", "Old$i"), b.s("source", "mod_local_source"))
        }
        val pers = b.obj("persistent_ugcs")
        val pa = b.obj("applied_ugcs_1_0", parent = pers)
        for (i in 0 until 150) {
            val e = b.obj(i.toString(), parent = pa)
            b.addToParent(e, b.s("name", "Old$i"), b.s("source", "mod_local_source"))
        }
        b.rootAdd(b.s("estatename", "HugeModSave"), b.s("game_mode", "base"), b.i("marker", 777))
        val input = b.build()
        val countA = java.nio.ByteBuffer.wrap(input).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0x14)
        assertTrue(countA > 511)

        val file = File(dir, "persist.game.json").apply { writeBytes(input) }
        val newMods = (0 until 30).map { mod("new$it", "NewMod $it") }
        val r = ModOrderSync.write(newMods, slot = 0)
        assertChanged(r)

        val outBytes = file.readBytes()
        val outCountA = java.nio.ByteBuffer.wrap(outBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0x14)
        assertTrue(outCountA > 511)
        assertEquals(
            newMods.map { ModRef(it.title, "mod_local_source") },
            BinarySave.appliedRefs(outBytes),
        )
        assertEquals("HugeModSave", SaveMetaReader.read(dir).estateName)
        assertEquals("NewMod 29", SaveMetaReader.read(dir).modNames.last())

        // 再次对 >511 的结果文件重排/删减也必须成功（验证读侧同样支持 >511）
        val r2 = ModOrderSync.write(newMods.take(5).asReversed(), slot = 0)
        assertChanged(r2)
        assertEquals(newMods.take(5).asReversed().map { it.title }, BinarySave.appliedOrder(file.readBytes()))
    }

    @Test fun alreadyConsistentWriteDoesNotTouchFileOrCreateBak() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json").apply { writeBytes(gameBytes(listOf("Alpha"))) }
        val before = file.readBytes()
        val r = ModOrderSync.write(listOf(mod("a", "Alpha")), 0)
        assertTrue(r.summary, r.success)
        assertFalse(r.summary, r.changed)
        assertArrayEquals(before, file.readBytes())
        assertFalse(File(dir, "persist.game.json.bak").exists())
        assertFalse(File(dir, "persist.game.json.launcher-tmp").exists())
    }

    @Test fun refreshingJustTheConfigRetainsCampaignAndRosterProgress() {
        val dir = tmp.newFolder("profile_0")
        SaveSlots.gameFile(0).writeBytes(gameBytes(listOf("Alpha")))
        val previous = SaveMetaReader.read(dir).copy(week = 38, heroCount = 27)
        assertChanged(ModOrderSync.write(listOf(mod("b", "Beta")), 0))
        assertChanged(ModOrderSync.writeDlc(listOf("shieldbreaker"), 0))
        val updated = SaveMetaReader.read(dir, previousProgress = previous)
        assertEquals(38, updated.week)
        assertEquals(27, updated.heroCount)
        assertEquals(listOf("Beta"), updated.modNames)
        assertEquals(listOf("shieldbreaker"), updated.dlcNames)
    }

    @Test fun missingGameFileReturnsNoSaveYetWithoutCreatingIt() {
        val r = ModOrderSync.write(listOf(mod("a", "A")), slot = 2)
        assertFailed(r, slot = 2)
        assertTrue(r.noSaveYet)
        assertFalse(SaveSlots.gameFile(2).exists())
    }

    private fun readOrder(slot: Int): List<String>? =
        BinarySave.appliedOrder(SaveSlots.gameFile(slot).readBytes())

    private fun gameBytes(modNames: List<String>): ByteArray = buildB101(modNames.map { ModRef(it, MOD_LOCAL_SOURCE) })

    private fun buildB101(refs: List<ModRef>?): ByteArray {
        val b = SaveMetaReaderTest.B101Builder()
        b.rootAdd(b.i("version", 2))
        if (refs != null) {
            val applied = b.obj("applied_ugcs_1_0")
            refs.forEachIndexed { i, ref ->
                b.obj(i.toString(), b.s("name", ref.name), b.s("source", ref.source), parent = applied)
            }
        }
        b.obj("persistent_ugcs")
        return b.build()
    }
}
