package moe.ddlauncher

import moe.ddlauncher.SaveMetaReaderTest.B101Builder
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

class BinarySaveTest {
    private val applied = SaveLists.APPLIED

    private fun save(build: B101Builder.() -> Unit) = B101Builder().apply(build).build()

    private fun reject(bytes: ByteArray) {
        val error = assertThrows(IllegalArgumentException::class.java) { BinarySave.parse(bytes).refs(applied) }
        assertFalse(error.message.isNullOrBlank())
        assertNull(BinarySave.appliedRefs(bytes))
    }

    @Test fun headerFlagsAreIndependentOfMagicAndSurviveRebuild() {
        val bytes = save { obj(applied) }.apply { this[2] = 3; this[3] = 1 }
        val entry = ModRef("A", MOD_LOCAL_SOURCE)
        val out = SaveLists.parse(bytes).replace(applied, listOf(entry), emptyList())
        assertEquals(listOf(entry), BinarySave.appliedRefs(out))
        assertArrayEquals(bytes.copyOf(4), out.copyOf(4))
    }

    @Test fun omittedAndEmptyListsDifferEvenAfterObjectIndicesWrap() {
        val bytes = save {
            val options = obj("profile_options")
            repeat(512) { obj("opt$it", parent = options) }
            obj(SaveLists.DLC)
            obj(applied, parent = obj("persistent_ugcs"))
            rootAdd(s("estatename", "保留庄园"))
        }
        val lists = BinarySave.parse(bytes)
        assertNull(lists.refs(applied))
        assertEquals(emptyList<ModRef>(), lists.refs(SaveLists.DLC))
        val entries = listOf(ModRef("同名", " Steam "), ModRef("同名", MOD_LOCAL_SOURCE))
        val out = lists.replace(applied, entries, entries.takeLast(1))
        assertEquals(entries, BinarySave.appliedRefs(out))
        assertNull(BinarySave.appliedOrder(bytes))
        assertEquals(emptyList<String>(), BinarySave.listNames(out, SaveLists.DLC))
        val view = SaveMetaReader.B101View(out)
        assertEquals("保留庄园", view.stringAt(view.scalarChild(view.rootAi, "estatename")))
    }

    @Test fun sparseKeysKeepBinaryOrderAndHistoryUsesFullRefs() {
        val bytes = save {
            val list = obj(applied)
            obj("9", s("name", "旧版"), parent = list)
            obj("2", s("name", "A"), s("source", "Steam"), parent = list)
            val past = obj(applied, parent = obj("persistent_ugcs"))
            obj("5", s("name", "A"), s("source", "Steam"), parent = past)
            obj("6", parent = past)
        }
        val lists = BinarySave.parse(bytes)
        val old = listOf(ModRef("旧版", ""), ModRef("A", "Steam"))
        assertEquals(old, lists.refs(applied))
        val local = ModRef("A", MOD_LOCAL_SOURCE)
        val out = lists.replace(applied, old + local, listOf(local, local))
        assertEquals(old + local, BinarySave.appliedRefs(out))
        val view = SaveMetaReader.B101View(out)
        val past = view.objChild(view.objChild(view.rootAi, "persistent_ugcs"), applied)
        assertEquals(3, view.childCount(past))
        assertEquals("Steam", view.stringAt(view.scalarChild(view.objChild(past, "5"), "source")))
        assertEquals(MOD_LOCAL_SOURCE, view.stringAt(view.scalarChild(view.objChild(past, "7"), "source")))
    }

    @Test fun invalidRootIndexAndSpansNeverLookLikeAnOmittedList() {
        val bytes = save { obj("other") }
        fun corrupt(offset: Int, value: Int) = reject(bytes.clone().also {
            ByteBuffer.wrap(it).order(LITTLE_ENDIAN).putInt(offset, value)
        })
        val header = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
        corrupt(0, 0)
        corrupt(0x38, header.getInt(0x38) - 1)
        corrupt(header.getInt(0x3c), 0x41414141)
        corrupt(0x40, 0)
        corrupt(0x48, -1)
        corrupt(0x4c, 0)
        corrupt(0x50, -1)
        corrupt(0x54, 0)
        corrupt(0x5c, Int.MAX_VALUE)
        corrupt(header.getInt(0x30) + 16, Int.MAX_VALUE)
    }

    @Test fun malformedListEntriesDoNotBecomePlaceholdersOrEmptySources() {
        reject(save { rootAdd(i(applied, 0)) })
        reject(save { obj(applied); obj(applied) })
        reject(save { obj(applied, s("0", "A")) })
        reject(save { obj("x", s("name", "A"), parent = obj(applied)) })
        reject(save { obj("0", parent = obj(applied)) })
        reject(save { obj("0", s("name", " "), parent = obj(applied)) })
        reject(save { obj("0", s("name", "A"), s("name", "B"), parent = obj(applied)) })
        reject(save { obj("0", s("name", "A"), i("source", 1), parent = obj(applied)) })
        reject(save {
            val list = obj(applied)
            obj("0", s("name", "A"), parent = list)
            obj("00", s("name", "B"), parent = list)
        })
    }

    @Test fun stringsMustEndWithinTheirOwnBlockAndContainValidUtf8() {
        val bytes = save { obj("0", s("name", "ABC"), s("source", "Steam"), parent = obj(applied)) }
        val data = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
        val source = data.getInt(0x3c) + data.getInt(data.getInt(0x30) + 4 * 12 + 4)
        reject(bytes.clone().also { it[source - 1] = 1 })
        reject(bytes.clone().also { it[source - 3] = 0 })
        reject(bytes.clone().also { it[it.lastIndex - 1] = -1 })
        // 把名称长度扩至下一项 source 键末尾，整份文件内仍能找到结束符。
        reject(bytes.clone().also { ByteBuffer.wrap(it).order(LITTLE_ENDIAN).putInt(source - 8, 11) })
    }
}
