package moe.ddlauncher.battle

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BattleArtDataTest {
    private fun dds(w: Int, h: Int, payload: ByteArray) = ByteBuffer.allocate(128 + payload.size)
        .order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0, 0x20534444).putInt(4, 124).putInt(12, h).putInt(16, w).putInt(84, 0x33545844)
            payload.copyInto(array(), 128)
        }.array()

    private fun parse(bytes: ByteArray) = BattleTexture.read(DataInputStream(bytes.inputStream()))

    @Test fun rawDxt3KeepsFirstBlockAndRoundsUpBothAxes() {
        val raw = ByteArray(64) { it.toByte() }
        val bytes = parse(dds(5, 7, raw)).astc
        assertArrayEquals(byteArrayOf(19, -85, -95, 92, 4, 4, 1, 5, 0, 0, 7, 0, 0, 1, 0, 0), bytes.copyOf(16))
        assertArrayEquals(raw, bytes.copyOfRange(16, bytes.size))
        assertThrows(EOFException::class.java) { parse(dds(5, 7, raw.copyOf(63))) }
    }

    @Test fun embeddedAstcUsesItsOwnDimensionsAndExcludesPadding() {
        val astc = byteArrayOf(19, -85, -95, 92, 6, 6, 1, 6, 0, 0, 6, 0, 0, 1, 0, 0) + ByteArray(16) { 7 }
        val texture = parse(dds(12, 10, astc.copyOf(64)))
        assertEquals(12, texture.width)
        assertEquals(10, texture.height)
        assertArrayEquals(astc, texture.astc)
        astc[9] = 1
        assertThrows(IllegalArgumentException::class.java) { parse(dds(12, 10, astc)) }
    }

    @Test fun rotatedRegionUsesPackedBoundsEvenIfUnpackedWidthExceedsSheet() {
        val text = "dead\r\n  rotate: true\r\n  xy: 2, 3\r\n  size: 40, 20\r\n" +
            "shadow\n  rotate: false\n  xy: 2, 3\n  size: 40, 20\n"
        val parts = AtlasRegion.parse(text, 22, 43)
        assertEquals(setOf("dead"), parts.keys)
        assertEquals(22, parts.getValue("dead").right)
        assertEquals(43, parts.getValue("dead").bottom)
    }

    private fun skillTable(loc2: Boolean, hash: Int): ByteArray {
        val data = ByteBuffer.allocate(4219).order(ByteOrder.LITTLE_ENDIAN)
        if (loc2) data.putInt(4144).putInt(4160).putInt(4212).putInt(4152, 2)
        else data.putInt(4160).putInt(4212)
        val bucket = (if (loc2) 12 else 8) + (hash ushr 23) * 8
        data.putInt(bucket, 4112).putInt(bucket + 4, 2)
        data.putInt(4124, hash).putInt(4128, 1).putInt(4132, if (loc2) 1 else 2)
        data.putInt(4184, 0).putInt(4188, 7)
        "测试".toByteArray().copyInto(data.array(), 4212)
        return data.array()
    }

    @Test fun locAndLoc2FollowDifferentIndexesAndRejectTruncatedStrings() {
        for (loc2 in listOf(false, true)) {
            val data = skillTable(loc2, 0xe93ccc2b.toInt())
            val table = SkillTable(data, loc2)
            assertEquals("测试", table.lookup("test", "demo"))
            assertNull(table.lookup("test", "unknown"))
            assertNull(SkillTable(data.copyOf(4218), loc2).lookup("test", "demo"))
        }
    }

    @Test fun campSkillNamesUseGlobalKeysInLocAndLoc2() {
        for (loc2 in listOf(false, true)) {
            val table = SkillTable(skillTable(loc2, 0x9f680534.toInt()), loc2)
            assertEquals("测试", table.lookupCamp("pep_talk"))
            assertNull(table.lookupCamp("unknown"))
            assertNull(table.lookup("vestal", "pep_talk"))
        }
    }
}
