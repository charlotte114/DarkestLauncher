package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DataPackImportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base get() = tmp.root
    private val root get() = File(base, "nx")
    private var resets = 0
    private val swap get() = DataPackSwap(base, { resets++ })

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { out ->
            for ((name, bytes) in files) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return buffer.toByteArray()
    }

    private fun write(dir: File, path: String, content: String) {
        File(dir, path).also { it.parentFile!!.mkdirs(); it.writeText(content) }
    }

    private fun before() {
        for (name in listOf("exefs/main", "romfs/old", "overlay/old", "pack-version.txt", "pack-manifest.xml",
                "pack-size.txt", "save/profile_0/persist.game.json", "save/persist.options.json", ".main-test.bak",
                "mods/mine/project.xml", "nx-report.txt")) {
            write(root, name, "old:$name")
        }
    }

    private fun checkUserFiles() {
        for (name in listOf("save/profile_0/persist.game.json", "save/persist.options.json", ".main-test.bak",
                "mods/mine/project.xml", "nx-report.txt", "overlay/old")) {
            assertEquals("old:$name", File(root, name).readText())
        }
    }

    private fun checkBefore() {
        checkUserFiles()
        for (name in listOf("exefs/main", "romfs/old", "pack-version.txt", "pack-manifest.xml", "pack-size.txt")) {
            assertEquals("old:$name", File(root, name).readText())
        }
        assertFalse(File(root, "aoc").exists())
        assertFalse(File(root, "romfs/new").exists())
        assertEquals(0, resets)
    }

    private fun stage(dir: File) {
        write(dir, "exefs/main", "new")
        write(dir, "romfs/new", "new")
        write(dir, "aoc/dlc", "new")
        write(dir, "pack-size.txt", "9")
    }

    @Test fun extractsWholeEntriesAndOnlySwapsPackFiles() {
        before()
        val data = ByteArray(2 * 65536 + 17) { (it * 37).toByte() }
        val source = zip(
            "AndroidManifest.xml" to byteArrayOf(1, 2),
            "assets/nx/exefs/main" to byteArrayOf(3),
            "assets/nx/romfs/new" to data,
            "assets/nx/romfs/another..file" to byteArrayOf(4, 5),
            "assets/nx/save/persist.options.json" to byteArrayOf(0),
            "assets/nx/.main-test.bak" to byteArrayOf(0),
        )
        val pack = swap.install { DataPack.extract(source.inputStream(), it, "game_2.2.1.apk") }
        assertEquals(3, pack.entries)
        assertEquals(data.size + 3L, pack.bytes)
        assertEquals(pack.bytes.toString(), File(root, "pack-size.txt").readText())
        assertEquals("2.2.1", File(root, "pack-version.txt").readText())
        assertArrayEquals(data, File(root, "romfs/new").readBytes())
        assertArrayEquals(byteArrayOf(4, 5), File(root, "romfs/another..file").readBytes())
        assertArrayEquals(byteArrayOf(1, 2), File(root, "pack-manifest.xml").readBytes())
        assertFalse(File(root, "romfs/old").exists())
        assertEquals(1, resets)
        checkUserFiles()
    }

    @Test fun failedOrCancelledExtractionNeverPublishesPartialFiles() {
        before()
        val engine = "assets/nx/exefs/main" to byteArrayOf(4)
        val item = "assets/nx/romfs/new" to byteArrayOf(5)
        for (bad in listOf(
            zip(engine), zip(item),
            zip(engine, item, "assets/nx/romfs/new/child" to byteArrayOf(1)),
            zip(engine, item, "assets/nx/romfs/../save/profile" to byteArrayOf(1)),
            zip(engine, item, "assets/nx/romfs\\new" to byteArrayOf(2)),
        )) {
            assertThrows(Exception::class.java) { swap.install { DataPack.extract(bad.inputStream(), it, null) } }
            checkBefore()
        }
        assertThrows(CancellationException::class.java) {
            swap.install { DataPack.extract(zip(engine, item).inputStream(), it, null) { throw CancellationException() } }
        }
        checkBefore()
    }

    @Test fun corruptEntryAndTruncationAtEntryBoundaryNeverReplaceLivePack() {
        before()
        val full = zip(
            "assets/nx/exefs/main" to byteArrayOf(1),
            "assets/nx/romfs/new" to byteArrayOf(2),
            "assets/nx/romfs/final" to byteArrayOf(3),
        )
        fun offsets(signature: Int) = (0..full.size - 4).filter { n ->
            full[n] == 0x50.toByte() && full[n + 1] == 0x4b.toByte() &&
                full[n + 2] == signature.toByte() && full[n + 3] == (signature + 1).toByte()
        }
        val crc = offsets(7).first() + 4
        val damaged = full.clone().apply { this[crc] = this[crc].inc() }
        for (bad in listOf(damaged, full.copyOf(offsets(3).last()), full.copyOf(full.size - 1))) {
            assertThrows(Exception::class.java) { swap.install { DataPack.extract(bad.inputStream(), it, null) } }
            checkBefore()
        }
    }

    private class Interrupted : Error()

    @Test fun everyInterruptedMoveBeforeCommitCanRollBackAfterRestart() {
        // 进程退出不会执行 catch(Exception)。逐个模拟每次改名后进程退出，包含无旧版的 aoc。
        var boundary = 0
        do {
            before()
            var moves = 0
            var committed = false
            val transaction = DataPackSwap(base, { resets++ }) { from, to ->
                Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
                if (moves++ == boundary) {
                    committed = to.name == ".ddpack-committed"
                    throw Interrupted()
                }
            }
            assertThrows(Interrupted::class.java) { transaction.install(::stage) }
            swap.recover()
            swap.recover()
            if (!committed) checkBefore()
            boundary++
        } while (!committed)
        assertEquals(1, resets)
        assertEquals("new", File(root, "exefs/main").readText())
        assertEquals("new", File(root, "aoc/dlc").readText())
        assertFalse(File(root, "pack-manifest.xml").exists())
        assertFalse(File(root, "pack-version.txt").exists())
        checkUserFiles()
    }

    @Test fun rollbackFailureRetainsOriginalsForAnotherAttempt() {
        before()
        var injected = false
        val transaction = DataPackSwap(base, { fail() }) { from, to ->
            if (to == File(root, "romfs") && !injected) {
                injected = true
                throw IOException("模拟替换失败")
            }
            if (injected && to == File(root, "exefs")) throw IOException("模拟回滚失败")
            Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
        }
        val error = assertThrows(IOException::class.java) { transaction.install(::stage) }
        assertTrue(error.message.orEmpty().contains("还原未完成"))
        assertEquals("old:exefs/main", File(base, ".ddpack-pending/old/exefs/main").readText())
        swap.recover()
        checkBefore()
    }

    @Test fun commitFailureRestoresFilesAndMetadataTogether() {
        before()
        val transaction = DataPackSwap(base, { fail() }) { from, to ->
            if (to.name == ".ddpack-committed") throw IOException("模拟提交失败")
            Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
        }
        assertThrows(IOException::class.java) { transaction.install(::stage) }
        checkBefore()
        assertFalse(File(base, ".ddpack-pending").exists())
    }
}
