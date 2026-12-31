package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class SaveMetaReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    /** 最小 b101 写入器，布局与真实 `hierarchical_file` 编码一致。 */
    internal class B101Builder {
        class N(val key: String, val isObj: Boolean, val value: Any? = null) {
            val children = ArrayList<N>()
        }

        private val root = N("base_root", true)
        private val aiOf = HashMap<N, Int>()

        fun obj(key: String, vararg children: N, parent: N = root): N {
            val n = N(key, true)
            n.children.addAll(children)
            parent.children.add(n)
            return n
        }

        fun addToParent(parent: N, vararg children: N) {
            parent.children.addAll(children)
        }

        fun rootAdd(vararg children: N) {
            root.children.addAll(children)
        }

        fun s(key: String, v: String) = N(key, false, v)
        fun i(key: String, v: Int) = N(key, false, v)
        fun f(key: String, v: Float) = N(key, false, v)
        fun b(key: String, v: Boolean) = N(key, false, v)

        private fun span(n: N): Int {
            var s = 1
            for (c in n.children) s += span(c)
            return s
        }

        fun build(): ByteArray {
            val flat = ArrayList<N>()
            val aEntries = ArrayList<IntArray>()

            fun visit(n: N, parentAi: Int) {
                val bi = flat.size
                flat.add(n)
                val ai = aEntries.size
                if (n.isObj) {
                    aEntries.add(intArrayOf(parentAi, bi, n.children.size, 0))
                    aiOf[n] = ai
                }
                for (c in n.children) visit(c, ai)
            }
            visit(root, -1)

            val blob = ByteArrayOutputStream()
            val bEnts = ArrayList<IntArray>()
            for (n in flat) {
                val off = blob.size()
                val kb = n.key.toByteArray(StandardCharsets.UTF_8)
                val kl = kb.size + 1
                var flags = (kl shl 2)
                if (n.isObj) flags = (kl shl 2) or ((aiOf[n]!! and 0x1ff) shl 11) or 1
                bEnts.add(intArrayOf(off, flags))
                blob.write(kb)
                blob.write(0)
                if (!n.isObj) {
                    when (val v = n.value) {
                        is String -> {
                            val vb = v.toByteArray(StandardCharsets.UTF_8)
                            repeat((4 - ((off + kl) % 4)) % 4) { blob.write(0) }
                            blob.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(vb.size + 1).array())
                            blob.write(vb)
                            blob.write(0)
                        }
                        is Int -> {
                            repeat((4 - ((off + kl) % 4)) % 4) { blob.write(0) }
                            blob.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
                        }
                        is Float -> {
                            repeat((4 - ((off + kl) % 4)) % 4) { blob.write(0) }
                            blob.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(java.lang.Float.floatToRawIntBits(v)).array())
                        }
                        is Boolean -> blob.write(if (v) 1 else 0)
                    }
                }
            }

            for (ai in aEntries.indices) {
                val nameBi = aEntries[ai][1]
                val myNode = flat[nameBi]
                aEntries[ai][3] = span(myNode) - 1
            }

            val blobBytes = blob.toByteArray()
            val countA = aEntries.size
            val countB = flat.size
            val aSize = countA * 16
            val bOff = 0x40 + aSize
            val blobOff = bOff + countB * 12
            val out = ByteBuffer.allocate(blobOff + blobBytes.size).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(0xB101).putInt(0).putInt(0x40).putInt(0)
            out.putInt(aSize).putInt(countA).putInt(0x40).putInt(0)
            out.position(0x2c)
            out.putInt(countB)
            out.position(0x30)
            out.putInt(bOff)
            out.position(0x38)
            out.putInt(blobBytes.size).putInt(blobOff)

            for ((i, a) in aEntries.withIndex()) {
                val o = 0x40 + i * 16
                out.putInt(o, a[0]); out.putInt(o + 4, a[1]); out.putInt(o + 8, a[2]); out.putInt(o + 12, a[3])
            }
            for ((i, b) in bEnts.withIndex()) {
                val o = bOff + i * 12
                out.putInt(o, 0); out.putInt(o + 4, b[0]); out.putInt(o + 8, b[1])
            }
            System.arraycopy(blobBytes, 0, out.array(), blobOff, blobBytes.size)
            return out.array()
        }
    }

    private fun simpleGameBytes(name: String, mode: String = "base", inRaid: Boolean = false, dungeon: String = "none"): ByteArray {
        val b = B101Builder()
        val applied = b.obj("applied_ugcs_1_0")
        val e0 = b.obj("0", parent = applied)
        b.addToParent(e0, b.s("name", "ModAlpha"), b.s("source", "mod_local_source"))
        val e1 = b.obj("1", parent = applied)
        b.addToParent(e1, b.s("name", "ModBeta"), b.s("source", "mod_local_source"))
        b.rootAdd(
            b.s("estatename", name),
            b.s("game_mode", mode),
            b.f("totalelapsed", 74200.445f),
            b.b("inraid", inRaid),
            b.s("raiddungeon", dungeon),
            b.s("date_time", "2026/12/30 18:17:50\n"),
        )
        return b.build()
    }

    @Test fun readsRealSchemaFieldsFromSyntheticB101() {
        val slotDir = tmp.newFolder("profile_0")
        File(slotDir, "persist.game.json").writeBytes(simpleGameBytes("极随便玩玩", "radiant", inRaid = true, dungeon = "cove"))

        val log = B101Builder()
        // 构造 >511 个对象节点并让 B flags 的 9 位 ai 回绕，验证解析器只看 A 表 nodeName
        val fillers = log.obj("fillers")
        for (k in 0 until 600) {
            val fo = log.obj("f$k", parent = fillers)
            log.addToParent(fo, log.i("v", k))
        }
        log.rootAdd(log.i("total_weeks", 38))
        val chapters = log.obj("chapters")
        val c0 = log.obj("0", parent = chapters); log.addToParent(c0, log.i("chapterIndex", 12))
        val c1 = log.obj("1", parent = chapters); log.addToParent(c1, log.i("chapterIndex", 37))
        val c2 = log.obj("2", parent = chapters); log.addToParent(c2, log.i("chapterIndex", 5))
        File(slotDir, "persist.campaign_log.json").writeBytes(log.build())

        val roster = B101Builder()
        val heroes = roster.obj("heroes")
        val h1 = roster.obj("68", parent = heroes); roster.addToParent(h1, roster.i("id", 1))
        val h2 = roster.obj("170", parent = heroes); roster.addToParent(h2, roster.i("id", 2))
        val h3 = roster.obj("460", parent = heroes); roster.addToParent(h3, roster.i("id", 3))
        File(slotDir, "persist.roster.json").writeBytes(roster.build())

        val m = SaveMetaReader.read(slotDir)
        assertEquals("极随便玩玩", m.estateName)
        assertEquals(38, m.week)
        assertTrue(m.inRaid)
        assertEquals("cove", m.dungeonKey)
        assertEquals("海湾 · 副本中", m.areaLabel)
        assertEquals("Radiant", m.modeLabel)
        assertEquals(74200L, m.playTimeSec)
        assertEquals("20小时36分", m.playTimeText)
        assertEquals(3, m.heroCount)
        assertEquals(listOf("ModAlpha", "ModBeta"), m.modNames)
        assertTrue(m.sizeBytes > 0)
    }

    @Test fun corruptOrMissingFilesProduceSafeDefaults() {
        val empty = tmp.newFolder("profile_1")
        val m = SaveMetaReader.read(empty)
        assertEquals("", m.estateName)
        assertFalse(m.inRaid)
        assertEquals(-1, m.week)
        assertEquals("小镇 / 庄园", m.areaLabel)

        File(empty, "persist.game.json").writeBytes(ByteArray(128) { (it % 251).toByte() })
        val m2 = SaveMetaReader.read(empty)
        assertEquals("", m2.estateName)
    }
}
