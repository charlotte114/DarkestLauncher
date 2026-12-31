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
        File(dir, "persist.game.json.tmp").mkdir()

        val mods = ModOrderSync.write(listOf(mod("a", "New")), slot = 0)
        val dlc = ModOrderSync.writeDlc(listOf("runaway"), slot = 0)
        for (result in listOf(mods, dlc)) {
            assertEquals(0, result.changed)
            assertEquals(listOf(file.absolutePath), result.skipped)
        }
        assertArrayEquals(original, file.readBytes())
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
