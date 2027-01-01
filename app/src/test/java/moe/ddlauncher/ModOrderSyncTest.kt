package moe.ddlauncher

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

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
        assertTrue(r0.notes.joinToString("\n"), r0.saves == 1 && r0.skipped.isEmpty())
        assertEquals(listOf("Mod B", "Mod C"), readOrder(0))
        assertArrayEquals("其它存档绝不能被改动", slot1Before, File(slot1, "persist.game.json").readBytes())

        // 另一个存档写自己的顺序，不反过来影响 slot 0
        val r1 = ModOrderSync.write(listOf(mA), slot = 1)
        assertTrue(r1.skipped.isEmpty())
        assertEquals(listOf("Mod A"), readOrder(1))
        assertEquals(listOf("Mod B", "Mod C"), readOrder(0))

        // 全关：启用列表被清空
        val rOff = ModOrderSync.write(emptyList(), slot = 0)
        assertTrue(rOff.notes.joinToString("\n"), rOff.changed == 1)
        assertEquals(emptyList<String>(), readOrder(0))

        // 再写回：能从空列表正常恢复（结构完整）
        assertEquals(1, ModOrderSync.write(listOf(mA, mB), 0).changed)
        assertEquals(listOf("Mod A", "Mod B"), readOrder(0))
    }

    @Test fun b101ReorderKeepsMissingModInPlaceAndRestoresItsPriorityAfterReinstall() {
        val dir = File(tmp.root, "profile_0").apply { mkdirs() }
        File(dir, "persist.game.json").writeBytes(gameBytes(listOf("Alpha", "Beta", "Gamma")))
        val dlc = listOf("crimson_court", "runaway")
        assertEquals(1, ModOrderSync.writeDlc(dlc, slot = 0).changed)

        val alpha = mod("a", "Alpha")
        val gamma = mod("c", "Gamma")
        val result = ModOrderSync.write(listOf(gamma, alpha), slot = 0, missingNames = listOf("Beta"))
        assertTrue(result.notes.joinToString("\n"), result.changed == 1 && result.skipped.isEmpty())
        val meta = SaveMetaReader.read(dir)
        assertEquals(listOf("Gamma", "Beta", "Alpha"), meta.modNames)
        assertEquals(dlc, meta.dlcNames)

        // 重装 Beta 后按存档中的位置恢复，不追加到已启用列表末尾。
        val restored = SlotMods.resolve(
            mods = listOf(alpha, mod("b", "Beta"), gamma), hasSave = true, saveModNames = meta.modNames,
            savedOrder = listOf("c", "a"), savedEnabled = listOf("c", "a"), presetDirty = false,
        )
        assertEquals(listOf("c", "b", "a"), restored.enabledIds)
        assertTrue(restored.missingNames.isEmpty())
    }

    @Test fun b101DisablingAllInstalledModsKeepsMissingNamesAndOriginalSource() {
        val dir = File(tmp.root, "profile_0").apply { mkdirs() }
        val file = File(dir, "persist.game.json")
        file.writeBytes(buildB101(
            modNames = listOf("Alpha", "123456", "Gamma", "Lost"),
            sourceByName = mapOf("123456" to "Steam"),
        ))

        val missing = listOf("123456", "Lost")
        val result = ModOrderSync.write(emptyList(), slot = 0, missingNames = missing)
        assertTrue(result.notes.joinToString("\n"), result.changed == 1 && result.skipped.isEmpty())
        assertEquals(missing, readOrder(0))
        // 夹具中只有缺失的工坊条目带有 Steam 来源。
        assertTrue(file.readBytes().toString(Charsets.ISO_8859_1).contains("Steam\u0000"))
    }

    @Test fun saveWithoutAppliedUgcsNodeGetsNodeCreatedWhenEnablingFirstMod() {
        // 实测引擎在 0 MOD 存档里直接省略 applied_ugcs_1_0 键（profile_1 样本只有 14 个根子键）
        val dir = File(tmp.root, "profile_0").apply { mkdirs() }
        File(dir, "persist.game.json").writeBytes(buildB101WithoutApplied())
        assertNull(BinarySave.appliedOrder(SaveSlots.gameFile(0).readBytes()))

        // 写空列表：不新建节点也算一致
        val off = ModOrderSync.write(emptyList(), 0)
        assertTrue(off.notes.joinToString("\n"), off.skipped.isEmpty())
        assertNull(BinarySave.appliedOrder(SaveSlots.gameFile(0).readBytes()))

        // 写第一个启用 MOD：自动在根下建出 applied_ugcs_1_0 并保留其它键
        val r = ModOrderSync.write(listOf(mod("g", "TestModGamma"), mod("a", "TestModAlpha")), 0)
        assertTrue(r.notes.joinToString("\n"), r.changed == 1 && r.skipped.isEmpty())
        assertEquals(listOf("TestModGamma", "TestModAlpha"), readOrder(0))
        assertEquals(2, SaveMetaReader.read(dir).modNames.size)

        // 再改成全关：节点还在、子项清空
        ModOrderSync.write(emptyList(), 0)
        assertEquals(emptyList<String>(), readOrder(0))
    }

    @Test fun writeDlcUpdatesOnlyDlcListAndNeverTouchesModsOrPersistent() {
        val dir = File(tmp.root, "profile_0").apply { mkdirs() }
        val notes = ArrayList<String>()
        val init = BinarySave.setDlc(
            gameBytes(listOf("TestModAlpha")),
            listOf("crimson_court", "shieldbreaker"),
            notes,
        ) as BinarySave.Outcome.Changed
        File(dir, "persist.game.json").writeBytes(init.bytes)

        val r = ModOrderSync.writeDlc(listOf("districts", "flagellant", "runaway"), slot = 0)
        assertTrue(r.notes.joinToString("\n"), r.changed == 1 && r.skipped.isEmpty())
        assertEquals(listOf("districts", "flagellant", "runaway"), BinarySave.listNames(SaveSlots.gameFile(0).readBytes(), "dlc"))
        assertEquals(listOf("TestModAlpha"), BinarySave.appliedOrder(SaveSlots.gameFile(0).readBytes()))

        val meta = SaveMetaReader.read(dir)
        assertEquals(listOf("districts", "flagellant", "runaway"), meta.dlcNames)
        assertEquals(listOf("TestModAlpha"), meta.modNames)

        // 全关（空列表）后再次开启
        assertEquals(1, ModOrderSync.writeDlc(emptyList(), slot = 0).changed)
        assertEquals(emptyList<String>(), SaveMetaReader.read(dir).dlcNames)
        assertEquals(1, ModOrderSync.writeDlc(listOf("color_of_madness"), slot = 0).changed)
        assertEquals(listOf("color_of_madness"), SaveMetaReader.read(dir).dlcNames)

        // 非法 DLC id 被过滤，其它存档不受影响
        ModOrderSync.writeDlc(listOf("not_a_dlc", "crimson_court"), slot = 0)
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
        for (result in listOf(mods, dlc)) {
            assertEquals(0, result.changed)
            assertEquals(listOf(file.absolutePath), result.skipped)
            assertNotNull(result.reason)
        }
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun engineTmpResidueDoesNotBlockLauncherWriteNorGetDeleted() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json").apply { writeBytes(gameBytes(listOf("Old"))) }
        // 引擎崩溃残留的 .tmp/.old 不由启动器当临时文件使用或清理
        val engineTmp = File(dir, "persist.game.json.tmp").apply { mkdir() }
        val engineOld = File(dir, "persist.game.json.old").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val r = ModOrderSync.write(listOf(mod("a", "New")), slot = 0)
        assertEquals(r.notes.joinToString("\n"), 1, r.changed)
        assertTrue(r.skipped.isEmpty())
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
        assertEquals(listOf(file.absolutePath), dup.skipped)
        assertEquals(0, dup.changed)
        assertTrue(dup.reason.orEmpty().contains("<Title>"))
        assertTrue(dup.summary.contains("SameTitle"))
        assertFalse(dup.summary.contains("结构无法识别"))
        assertArrayEquals(original, file.readBytes())

        // 超长 Title（>127 UTF-8 字节）同样明确拒绝，不写半成品
        val longTitle = ModOrderSync.write(listOf(mod("long", "汉".repeat(50))), 0)
        assertEquals(listOf(file.absolutePath), longTitle.skipped)
        assertTrue(longTitle.reason.orEmpty().contains("127"))
        assertArrayEquals(original, file.readBytes())

        // 空 Title：引擎登记的是空串而不是目录名，禁止用目录名兜底写入
        val blank = ModOrderSync.write(listOf(mod("blank_folder", "  ")), 0)
        assertEquals(listOf(file.absolutePath), blank.skipped)
        assertTrue(blank.reason.orEmpty().contains("<Title>"))
        assertArrayEquals(original, file.readBytes())

        // 明文 JSON 分支同样拒绝重复 Title
        file.writeText("""{"base_root":{"game_mode":"base","applied_ugcs_1_0":{"0":{"name":"OldOne","source":"mod_local_source"}}}}""")
        val jsonBefore = file.readBytes()
        val dupJson = ModOrderSync.write(listOf(mod("d1", "SameTitle"), mod("d2", "SameTitle")), 0)
        assertEquals(listOf(file.absolutePath), dupJson.skipped)
        assertArrayEquals(jsonBefore, file.readBytes())
    }

    @Test fun steamSourceMigratesOnlyWhenMatchedAndMissingEntriesKeepOriginalSource() {
        val dir = tmp.newFolder("profile_0")
        File(dir, "persist.game.json").writeBytes(
            buildB101(
                modNames = listOf("Alpha", "123456", "Lost"),
                sourceByName = mapOf("123456" to "Steam", "Lost" to "Steam"),
            )
        )
        val alpha = mod("a", "Alpha")
        val wsMod = mod("folder_ws", "x2 Combat Speed").copy(workshopId = "123456")
        val meta = SaveMetaReader.read(dir)

        // Steam + workshopId 能被识别为“待迁移的启用项”；Alpha 原本就是本地 source 启用；unknown Steam 进 missing
        val st = SlotMods.resolve(
            mods = listOf(alpha, wsMod), hasSave = true, saveModNames = meta.modNames,
            savedOrder = emptyList(), savedEnabled = null, presetDirty = false, saveModRefs = meta.modRefs,
        )
        assertEquals(listOf("a", "folder_ws"), st.enabledIds)
        assertEquals(listOf("Lost"), st.missingNames)

        // 写入启用集合后：Alpha 保持启用、wsMod 规范化为 (Title, mod_local_source)，未安装 Lost 保留原 name+source="Steam"
        val w = ModOrderSync.write(listOf(alpha, wsMod), 0, st.missingNames)
        assertTrue(w.notes.joinToString("\n"), w.skipped.isEmpty())
        assertEquals(
            listOf(
                ModRef("Alpha", "mod_local_source"),
                ModRef("x2 Combat Speed", "mod_local_source"),
                ModRef("Lost", "Steam"),
            ),
            BinarySave.appliedRefs(SaveSlots.gameFile(0).readBytes()),
        )

        // 本地 source 下，仅 workshopId 或目录名相同而 Title 不匹配时不再误判为已启用
        val folderOnly = SlotMods.mapRefsToIds(
            listOf(ModRef("folder_ws", MOD_LOCAL_SOURCE), ModRef("123456", MOD_LOCAL_SOURCE)),
            listOf(wsMod), null,
        )
        assertEquals(emptyList<String>(), folderOnly)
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

        val r = ModOrderSync.write(listOf(mod("c", "C")), slot = 0, missingNames = listOf("Lost"))
        assertTrue(r.notes.joinToString("\n"), r.skipped.isEmpty())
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
        assertTrue(r.notes.joinToString("\n"), r.skipped.isEmpty())
        assertEquals(1, r.changed)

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
        assertTrue(r2.notes.joinToString("\n"), r2.skipped.isEmpty())
        assertEquals(newMods.take(5).asReversed().map { it.title }, BinarySave.appliedOrder(file.readBytes()))
    }

    @Test fun alreadyConsistentWriteDoesNotTouchFileOrCreateBak() {
        val dir = tmp.newFolder("profile_0")
        val file = File(dir, "persist.game.json").apply { writeBytes(gameBytes(listOf("Alpha"))) }
        val before = file.readBytes()
        val r = ModOrderSync.write(listOf(mod("a", "Alpha")), 0)
        assertEquals(0, r.changed)
        assertTrue(r.skipped.isEmpty())
        assertArrayEquals(before, file.readBytes())
        assertFalse(File(dir, "persist.game.json.bak").exists())
        assertFalse(File(dir, "persist.game.json.launcher-tmp").exists())
    }

    @Test fun refreshingJustTheConfigRetainsCampaignAndRosterProgress() {
        val dir = tmp.newFolder("profile_0")
        SaveSlots.gameFile(0).writeBytes(gameBytes(listOf("Alpha")))
        val previous = SaveMetaReader.read(dir).copy(week = 38, heroCount = 27)
        ModOrderSync.write(listOf(mod("b", "Beta")), 0)
        ModOrderSync.writeDlc(listOf("shieldbreaker"), 0)
        val updated = SaveMetaReader.read(dir, previousProgress = previous)
        assertEquals(38, updated.week)
        assertEquals(27, updated.heroCount)
        assertEquals(listOf("Beta"), updated.modNames)
        assertEquals(listOf("shieldbreaker"), updated.dlcNames)
    }

    @Test fun missingGameFileReturnsNoSaveYetWithoutCreatingIt() {
        val r = ModOrderSync.write(listOf(mod("a", "A")), slot = 2)
        assertTrue(r.noSaveYet)
        assertFalse(SaveSlots.gameFile(2).exists())
    }

    private fun readOrder(slot: Int): List<String>? =
        BinarySave.appliedOrder(SaveSlots.gameFile(slot).readBytes())

    private fun gameBytes(modNames: List<String>): ByteArray = buildB101(modNames)

    private fun buildB101WithoutApplied(): ByteArray = buildB101(emptyList(), includeApplied = false)

    private fun buildB101(
        modNames: List<String>,
        includeApplied: Boolean = true,
        sourceByName: Map<String, String> = emptyMap(),
    ): ByteArray {
        class N(val key: String, val obj: Boolean, val value: Any? = null, val children: MutableList<N> = ArrayList())
        fun s(k: String, v: String) = N(k, false, v)
        fun entry(i: Int, name: String) = N(i.toString(), true, children = arrayListOf(
            s("name", name), s("source", sourceByName[name] ?: "mod_local_source"),
        ))
        val rootChildren = arrayListOf<N>(N("version", false, 2))
        if (includeApplied) {
            rootChildren.add(N("applied_ugcs_1_0", true, children = modNames.mapIndexed { i, n -> entry(i, n) }.toMutableList()))
        }
        rootChildren.add(N("persistent_ugcs", true))
        val root = N("base_root", true, children = rootChildren)

        val flat = ArrayList<N>()
        val a = ArrayList<IntArray>()
        val aiOf = HashMap<N, Int>()
        fun span(n: N): Int = n.children.sumOf { span(it) } + 1
        fun visit(n: N, parentAi: Int) {
            val bi = flat.size
            flat.add(n)
            val ai = a.size
            if (n.obj) {
                a.add(intArrayOf(parentAi, bi, n.children.size, 0))
                aiOf[n] = ai
            }
            n.children.forEach { visit(it, ai) }
        }
        visit(root, -1)

        val blob = ByteArrayOutputStream()
        val bEnts = ArrayList<IntArray>()
        for (n in flat) {
            val off = blob.size()
            val kb = n.key.toByteArray(StandardCharsets.UTF_8)
            val kl = kb.size + 1
            val flags = (kl shl 2) or if (n.obj) ((aiOf[n]!! and 0x1ff) shl 11) or 1 else 0
            bEnts.add(intArrayOf(off, flags))
            blob.write(kb); blob.write(0)
            if (!n.obj) {
                repeat((4 - ((off + kl) % 4)) % 4) { blob.write(0) }
                when (val v = n.value) {
                    is String -> {
                        val vb = v.toByteArray(StandardCharsets.UTF_8)
                        blob.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(vb.size + 1).array())
                        blob.write(vb); blob.write(0)
                    }
                    is Int -> blob.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
                }
            }
        }
        for (i in a.indices) a[i][3] = span(flat[a[i][1]]) - 1
        val blobBytes = blob.toByteArray()
        val countA = a.size; val countB = flat.size
        val aSize = countA * 16; val bOff = 0x40 + aSize; val blobOff = bOff + countB * 12
        val out = ByteBuffer.allocate(blobOff + blobBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0xB101); out.putInt(0); out.putInt(0x40); out.putInt(0)
        out.putInt(aSize); out.putInt(countA); out.putInt(0x40); out.putInt(0)
        out.position(0x2c); out.putInt(countB)
        out.position(0x30); out.putInt(bOff)
        out.position(0x38); out.putInt(blobBytes.size); out.putInt(blobOff)
        for ((i, arr) in a.withIndex()) {
            val o = 0x40 + i * 16
            out.putInt(o, arr[0]); out.putInt(o + 4, arr[1]); out.putInt(o + 8, arr[2]); out.putInt(o + 12, arr[3])
        }
        for ((i, arr) in bEnts.withIndex()) {
            val o = bOff + i * 12
            out.putInt(o, 0); out.putInt(o + 4, arr[0]); out.putInt(o + 8, arr[1])
        }
        System.arraycopy(blobBytes, 0, out.array(), blobOff, blobBytes.size)
        return out.array()
    }
}
