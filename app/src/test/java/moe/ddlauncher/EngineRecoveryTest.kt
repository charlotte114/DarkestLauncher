package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class EngineRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val engine get() = File(tmp.root, "exefs/main")
    private fun targets(hash: String) = listOf(RepairTarget("exefs/main", FeaturePatch.STOCK_SHA256, hash))
    private fun originals(image: ByteArray) = mapOf("exefs/main" to image)
    private fun stock(): ByteArray {
        val file = System.getenv("DD_TEST_MAIN")?.let(::File)
        assumeTrue(file?.isFile == true)
        return file!!.readBytes().also { assertEquals(FeaturePatch.STOCK_SHA256, GeometryKey.digest(it)) }
    }

    private fun write(image: ByteArray): String {
        engine.parentFile!!.mkdirs()
        engine.writeBytes(image)
        return engine.sha256Hex()
    }

    @Test fun knownLegacyImageRestoresThenAppliesSelectedFeaturesOnce() {
        val original = stock()
        val old = original.clone()
        fun restoreExample(offset: Int, text: String) {
            text.chunked(2).map { it.toInt(16).toByte() }.toByteArray().copyInto(old, offset)
        }
        restoreExample(0x8d9e90, "f303172af403082a09008052080080520a000014")
        restoreExample(0x8da104, "ff02176b")
        val hash = write(old)
        val error = assertThrows(EngineMismatch::class.java) { FeaturePatch.apply(tmp.root, true) }
        assertEquals("引擎校验失败，已保留原文件：exefs/main", error.message)
        assertEquals(hash, error.fingerprint)
        val repaired = mutableListOf<String>()
        var attempts = 0
        repeat(2) {
            PatchRecovery.prepare(tmp.root, { true }, { repaired.add(it) }) {
                attempts++
                FeaturePatch.apply(tmp.root, true)
            }
        }
        assertEquals(3, attempts)
        assertEquals(listOf(hash), repaired)
        assertArrayEquals(old, File(tmp.root, ".main-$hash.bak").readBytes())
        assertFalse(FeaturePatch.apply(tmp.root, true))
        assertTrue(FeaturePatch.supportsBattle(tmp.root))
        assertTrue(FeaturePatch.detach(tmp.root))
        assertArrayEquals(original, engine.readBytes())
    }

    @Test fun staleTownHeaderRecoveredButUnrelatedChangesAreNeverAccepted() {
        val image = stock()
        byteArrayOf(0x35, 4, 0, 0x35, 31, 32, 3, -43, 31, 32, 3, -43, 31, 32, 3, -43).copyInto(image, 0xcb1af8)
        val stale = write(image)
        PatchRecovery.prepare(tmp.root, { true }, { assertEquals(stale, it) }) { FeaturePatch.apply(tmp.root) }
        assertTrue(FeaturePatch.supportsBattle(tmp.root))
        for (index in listOf(0x2345, image.lastIndex)) {
            val changed = image.clone().apply { this[index] = this[index].inc() }
            val hash = write(changed)
            assertThrows(EngineMismatch::class.java) {
                PatchRecovery.prepare(tmp.root, { true }, { fail() }) { FeaturePatch.apply(tmp.root) }
            }
            assertEquals(hash, engine.sha256Hex())
            assertFalse(File(tmp.root, ".main-$hash.bak").exists())
        }
    }

    private fun pack(image: ByteArray): File = tmp.newFile().also { file ->
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("assets/nx/save/profile_0/persist.game.json"))
            zip.write(1)
            zip.putNextEntry(ZipEntry("assets/nx/exefs/main"))
            zip.write(image)
        }
    }

    @Test fun readsOnlyEngineAndKeepsSaveAndBackup() {
        val image = stock()
        val source = pack(image)
        val save = File(tmp.root, "save/profile_0/persist.game.json")
        save.parentFile!!.mkdirs()
        save.writeText("campaign")
        val hash = write(image.clone().apply { this[0x12345]++ })
        val selected = ZipFile(source).use { PatchRecovery.readPack(it, targets(hash)) }
        assertArrayEquals(image, PatchRecovery.readPack(source.inputStream(), targets(hash)).getValue("exefs/main"))
        PatchRecovery.install(tmp.root, targets(hash), selected) { true }
        assertArrayEquals(image, engine.readBytes())
        assertEquals(hash, File(tmp.root, ".main-$hash.bak").sha256Hex())
        assertEquals("campaign", save.readText())
    }

    @Test fun refusesWrongPackBeforeWriting() {
        val wrong = pack(ByteArray(FeaturePatch.ENGINE_SIZE))
        assertThrows(IllegalArgumentException::class.java) { PatchRecovery.readPack(wrong.inputStream(), targets("")) }
        assertThrows(IllegalArgumentException::class.java) { ZipFile(wrong).use { PatchRecovery.readPack(it, targets("")) } }
        assertFalse(engine.exists())
    }

    @Test fun partialFileCanOnlyBeReplacedWithVerifiedStock() {
        val stock = stock()
        val hash = write(stock.copyOf(120))
        val error = assertThrows(EngineMismatch::class.java) {
            PatchRecovery.prepare(tmp.root, { true }, { fail() }) { FeaturePatch.apply(tmp.root) }
        }
        assertEquals(hash, error.fingerprint)
        PatchRecovery.install(tmp.root, targets(hash), originals(stock)) { true }
        assertEquals(120L, File(tmp.root, ".main-$hash.bak").length())
        assertEquals(FeaturePatch.STOCK_SHA256, engine.sha256Hex())
    }

    @Test fun upgradeChecksExistingFeaturesEvenIfSelectionIsUnchanged() {
        write(stock())
        FeaturePatch.apply(tmp.root, true)
        val expected = engine.sha256Hex()
        val hash = write(engine.readBytes().apply { this[0xa0]++ })
        val recovered = mutableListOf<String>()
        PatchRecovery.prepare(tmp.root, { true }, { recovered.add(it) }) { FeaturePatch.apply(tmp.root, true, true) }
        assertEquals(listOf(hash), recovered)
        assertEquals(expected, engine.sha256Hex())
        assertFalse(FeaturePatch.apply(tmp.root, true, true))
    }

    @Test fun replacingOnlyEngineKeepsExistingWideLayoutsAndTextureLimit() {
        val src = System.getenv("DD_TEST_NX")?.let(::File)
        assumeTrue(src?.isDirectory == true)
        val table = File("src/main/assets/widescreen.patch").readBytes()
        table.decodeToString().lineSequence().filter { it.startsWith('@') }.forEach {
            val name = it.drop(1).substringBefore(' ')
            File(src, name).copyTo(File(tmp.root, name))
        }
        val wide = WideGeometry(2400, 1080)
        val known = WidePatch.apply(tmp.root, table.inputStream(), wide, 32, false, emptySet(), false) {}
        FeaturePatch.apply(tmp.root, true)
        val expected = engine.sha256Hex()
        // 丢失旧指纹时拒绝切换，不能先把磁盘上的功能补丁撤掉。
        val error = assertThrows(EngineMismatch::class.java) {
            WidePatch.apply(tmp.root, table.inputStream(), wide, 32, true, emptySet(), false) { fail() }
        }
        assertEquals(expected, error.fingerprint)
        assertEquals(expected, engine.sha256Hex())
        assertEquals(known, WidePatch.apply(tmp.root, table.inputStream(), wide, 32, true, known, true) { fail() })
        assertEquals(expected, engine.sha256Hex())
        val corrupted = write(engine.readBytes().apply { this[0x12345]++ })
        assertThrows(EngineMismatch::class.java) {
            PatchRecovery.prepare(tmp.root, { true }, { fail() }) {
                WidePatch.apply(tmp.root, table.inputStream(), wide, 32, true, known, true) { fail() }
            }
        }
        assertEquals(corrupted, engine.sha256Hex())
        PatchRecovery.install(tmp.root, targets(corrupted), originals(stock())) { true }
        assertEquals(known, WidePatch.apply(tmp.root, table.inputStream(), wide, 32, true, known, true) {})
        FeaturePatch.apply(tmp.root, true)
        assertEquals(expected, engine.sha256Hex())
        assertTrue(FeaturePatch.supportsBattle(tmp.root, wide, table))
    }

    @Test fun runningGameChangedFileOrFailedBackupBlocksReplacement() {
        val image = stock()
        val hash = write(image.clone().apply { this[0x12345]++ })
        fun attempt(expected: String, stopped: () -> Boolean) {
            assertThrows(IllegalStateException::class.java) { PatchRecovery.install(tmp.root, targets(expected), originals(image), stopped) }
            assertEquals(hash, engine.sha256Hex())
            assertTrue(tmp.root.walk().none { it.extension == "tmp" })
        }
        attempt(FeaturePatch.STOCK_SHA256) { true }
        attempt(hash) { false }
        var checks = 0
        attempt(hash) { ++checks == 1 }
        val backup = File(tmp.root, ".main-$hash.bak")
        backup.writeText("damaged")
        attempt(hash) { true }
        assertEquals("damaged", backup.readText())
    }
}
