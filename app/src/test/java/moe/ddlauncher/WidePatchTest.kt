package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

class WidePatchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val table = File("src/main/assets/widescreen.patch").readBytes()
    private val overlay = "romfs/fx/attack_overlay/attack_overlay.sprite.skel"
    private val engine get() = File(tmp.root, "exefs/main")
    private val animation get() = File(tmp.root, overlay)
    private val wide = WideGeometry(2400, 1080)

    @Test fun overlayCoversBothEdgesIncludingFractionalAndMirroredLayouts() {
        for ((w, h) in listOf(1921 to 1080, 2400 to 1080, 3200 to 1440, 2670 to 1200,
                2345 to 1088, 2960 to 1440, 2592 to 1080)) {
            val geometry = WideGeometry(w, h)
            val scale = ByteBuffer.wrap(geometry.attackScaleX()).order(ByteOrder.BIG_ENDIAN).float
            val center = geometry.layout("center", "960").decodeToString().toFloat()
            assertTrue(center - 959.49f * scale <= 0f)
            assertTrue(center + 959.49f * scale >= geometry.canvas)
            assertEquals(geometry.canvas / 1920f, scale, .002f)
        }
        assertArrayEquals(wide.attackScaleX(), WideGeometry(3200, 1440).attackScaleX())
        assertFalse(WideGeometry.supports(1920, 1080))
        assertFalse(WideGeometry.supports(2593, 1080))
    }

    @Test fun incompleteTableCannotStageAnyFile() {
        val cut = table.decodeToString().substringBefore("@$overlay")
        val error = assertThrows(IOException::class.java) {
            WidePatch.apply(tmp.root, cut.byteInputStream(), wide, 6, false, emptySet(), false) { fail() }
        }
        assertEquals("宽屏补丁不完整", error.message)
        assertTrue(tmp.root.listFiles()!!.isEmpty())
    }

    private fun fixture() {
        val source = System.getenv("DD_TEST_NX")?.let(::File)
        assumeTrue(source != null && File(source, overlay).isFile)
        table.decodeToString().lineSequence().filter { it.startsWith('@') }.forEach {
            val name = it.drop(1).substringBefore(' ')
            File(source, name).copyTo(File(tmp.root, name))
        }
    }

    private fun apply(geometry: WideGeometry?, previous: Set<String> = emptySet(), same: Boolean = false) =
        WidePatch.apply(tmp.root, table.inputStream(), geometry, 6, previous.isNotEmpty(), previous, same) {}

    @Test fun upgradeSwitchAspectAndRestoreAnimationExactly() {
        fixture()
        val stock = animation.readBytes()
        // 旧版本只有引擎和 22 个布局，没有动画记录。
        assertTrue(animation.delete())
        val legacy = apply(wide)
        assertEquals(23, legacy.size)
        animation.writeBytes(stock)
        val current = apply(wide, legacy)
        assertTrue(current.containsAll(legacy))
        assertEquals(24, current.size)
        val first = animation.readBytes()
        assertArrayEquals(stock.clone().apply { wide.attackScaleX().copyInto(this, 0x3b) }, first)
        assertTrue(FeaturePatch.apply(tmp.root))
        // 固定已通过 2400 × 1080 实机验证的组合，防止正反向同时写错仍能通过往返测试。
        assertEquals("9e5a69635b4ea1139e19422168946b3c267a69f82fba31f548ca15b550afaa43", AstcTexture.key(engine))
        repeat(2) {
            assertTrue(WidePatch.reuseVerified(tmp.root, table, wide, current, wide.profile(), wide.layer()))
            assertEquals(current, apply(wide, current, same = true))
        }
        // 旧动画被重新导入时不能复用已有验证结果。
        animation.writeBytes(stock)
        assertFalse(WidePatch.reuseVerified(tmp.root, table, wide, current, wide.profile(), wide.layer()))
        assertTrue(FeaturePatch.detach(tmp.root))
        assertEquals(current, apply(wide, current, same = true))
        assertArrayEquals(first, animation.readBytes())
        val next = WideGeometry(2345, 1088)
        val changed = apply(next, current)
        assertArrayEquals(stock.clone().apply { next.attackScaleX().copyInto(this, 0x3b) }, animation.readBytes())
        assertEquals(current, apply(wide, changed))
        assertArrayEquals(first, animation.readBytes())
        assertTrue(apply(null, current).isEmpty())
        assertArrayEquals(stock, animation.readBytes())
    }

    @Test fun customAnimationSurvivesBothDirectionsAndInterruptedSwitch() {
        fixture()
        val stock = animation.readBytes()
        val custom = stock.clone().apply { this[lastIndex] = last().inc() }
        animation.writeBytes(custom)
        val known = apply(wide)
        assertEquals(23, known.size)
        assertArrayEquals(custom, animation.readBytes())
        assertTrue(apply(null, known).isEmpty())
        assertArrayEquals(custom, animation.readBytes())
        animation.writeBytes(stock)
        val original = AstcTexture.key(engine)
        val before = apply(wide)
        val active = animation.readBytes()
        var pending = emptySet<String>()
        val next = WideGeometry(2670, 1200)
        assertThrows(IOException::class.java) {
            WidePatch.apply(tmp.root, table.inputStream(), next, 6, true, before, false) {
                pending = it
                throw IOException("模拟切换中断")
            }
        }
        assertArrayEquals(active, animation.readBytes())
        animation.writeBytes(stock.clone().apply { next.attackScaleX().copyInto(this, 0x3b) })
        assertTrue(apply(null, pending).isEmpty())
        assertArrayEquals(stock, animation.readBytes())
        assertEquals(original, AstcTexture.key(engine))
    }

    private fun withDigest(bytes: ByteArray): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(bytes, 0x108, 0xe67038 - 0x108)
        hash.digest().copyInto(bytes, 0xa0)
        return bytes
    }

    @Test fun upgradesTownOnlyEngineAndRejectsPartialLootCode() {
        val source = System.getenv("DD_TEST_MAIN")?.let(::File)
        assumeTrue(source?.isFile == true)
        val stock = source!!.copyTo(engine).readBytes()
        val old = stock.clone()
        java.util.HexFormat.of().parseHex("350400351f2003d51f2003d51f2003d5").copyInto(old, 0xcb1af8)
        engine.writeBytes(withDigest(old))
        assertTrue(FeaturePatch.supportsBattle(tmp.root))
        assertTrue(FeaturePatch.apply(tmp.root))
        assertFalse(FeaturePatch.apply(tmp.root))
        val current = engine.readBytes()
        assertEquals("eaf6c8d1c8f3f389f83f6b84cd7e06e8fe071b9d32963c6ea1e0f8ec796df163", AstcTexture.key(engine))
        assertTrue(FeaturePatch.supportsBattle(tmp.root))
        for (offset in listOf(0xcf4b34, 0xcf4bfc, 0xcf5a48)) {
            val mixed = current.clone()
            stock.copyInto(mixed, offset, offset, offset + 4)
            engine.writeBytes(withDigest(mixed))
            assertFalse(FeaturePatch.supportsBattle(tmp.root))
            assertThrows(IOException::class.java) { FeaturePatch.apply(tmp.root) }
            assertThrows(IOException::class.java) { FeaturePatch.detach(tmp.root) }
            assertArrayEquals(mixed, engine.readBytes())
        }
        engine.writeBytes(current)
        assertTrue(FeaturePatch.detach(tmp.root))
        assertArrayEquals(stock, engine.readBytes())
        engine.writeBytes(old)
        assertTrue(FeaturePatch.detach(tmp.root))
        assertArrayEquals(stock, engine.readBytes())
    }
}
