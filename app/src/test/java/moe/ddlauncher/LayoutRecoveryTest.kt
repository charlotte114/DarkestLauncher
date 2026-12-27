package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LayoutRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val table = File("src/main/assets/widescreen.patch").readBytes()
    private val hashes = table.decodeToString().lineSequence().filter { it.startsWith('@') }.associate {
        val (path, hash) = it.drop(1).split(' ')
        path to hash
    }
    private val engine = "exefs/main"
    private val town = "overlay/campaign/town/town.layout.darkest"
    private val menu = "romfs/shared/menu/menu.layout.darkest"
    private val animation = "romfs/fx/attack_overlay/attack_overlay.sprite.skel"
    private lateinit var source: Map<String, File>
    private fun file(path: String) = File(tmp.root, path)
    private fun snapshot() = hashes.keys.associateWith { file(it).takeIf(File::isFile)?.sha256Hex() }

    @Before fun fixture() {
        assertEquals(24, hashes.size)
        val nx = System.getenv("DD_TEST_NX")
        val main = System.getenv("DD_TEST_MAIN")
        assumeTrue(nx != null && main != null)
        source = hashes.keys.associateWith { if (it == engine) File(main!!) else File(nx!!, it) }
        assumeTrue(source.values.all { it.isFile })
        source.forEach { (path, original) -> original.copyTo(file(path)) }
        assertEquals(hashes, snapshot())
    }

    private fun applyWide() = WidePatch.apply(
        tmp.root, table.inputStream(), WideGeometry(2400, 1080), 6, false, emptySet(), false
    ) {}

    private fun detect(vararg paths: String): PatchMismatch {
        val before = snapshot()
        val e = assertThrows(PatchMismatch::class.java) { applyWide() }
        assertEquals(before, snapshot())
        assertFalse(tmp.root.walk().any { it.extension == "tmp" })
        assertEquals(paths.sorted(), e.targets.map { it.path }.sorted())
        for (target in e.targets) {
            assertEquals(hashes.getValue(target.path), target.original)
            assertEquals(before.getValue(target.path), target.fingerprint)
        }
        return e
    }

    private fun stock(e: PatchMismatch) = e.targets.associate { it.path to source.getValue(it.path).readBytes() }

    @Test fun repairsDamagedAndMissingLayoutsWithoutReplacingCustomAnimation() {
        file(town).appendText("changed")
        assertTrue(file(menu).delete())
        val custom = file(animation).readBytes().apply { this[lastIndex]++ }
        file(animation).writeBytes(custom)
        val e = detect(town, menu)
        PatchRecovery.install(tmp.root, e.targets, stock(e)) { true }
        assertEquals(hashes + (animation to GeometryKey.digest(custom)), snapshot())
        assertEquals(23, applyWide().size)
        assertArrayEquals(custom, file(animation).readBytes())
    }

    @Test fun badSourceOrConcurrentEditToLastTargetDoesNotReplaceFirst() {
        file(town).appendText("broken")
        file(menu).appendText("broken")
        val e = detect(town, menu)
        val originals = stock(e)
        val last = e.targets.last().path
        fun rejected(files: Map<String, ByteArray>) {
            val before = snapshot()
            assertThrows(Exception::class.java) { PatchRecovery.install(tmp.root, e.targets, files) { true } }
            assertEquals(before, snapshot())
        }
        rejected(originals + (last to originals.getValue(last).clone().apply { this[0]++ }))
        file(last).appendText("user edit")
        rejected(originals)
    }

    @Test fun engineAndLayoutCanBeRecoveredInOneBatch() {
        file(engine).writeBytes(file(engine).readBytes().apply { this[0x12345]++ })
        file(menu).appendText("damaged")
        val e = detect(engine, menu)
        PatchRecovery.install(tmp.root, e.targets, stock(e)) { true }
        assertEquals(hashes, snapshot())
        assertEquals(24, applyWide().size)
    }
}
