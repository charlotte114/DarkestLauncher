package moe.ddlauncher

import moe.ddlauncher.SnapshotStore.Kind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class SnapshotStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val live by lazy { tmp.newFolder("save") }
    private val backups get() = File(tmp.root, "snapshots")
    private val game = "profile_0/persist.game.json"
    private val disabled = ".darkest-disabled-Hero/project.xml.off"
    private fun store(kind: Kind = Kind.SAVE) = SnapshotStore(kind, live, backups)
    private fun write(path: String, value: String) = File(live, path).apply {
        parentFile!!.mkdirs()
        writeText(value)
    }

    // 使用不压缩的 ZIP，方便精确损坏某个条目的数据，且不损坏中央目录。
    private fun zip(vararg contents: Pair<String, String>): File = tmp.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, text) in contents) {
                val bytes = text.toByteArray()
                val entry = ZipEntry(path).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    compressedSize = size
                    crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    @Test fun wrappedSaveImportKeepsOriginalArchiveAndVerifiedPreviousSave() {
        val old = write(game, "old")
        val source = zip(
            "__MACOSX/._ignored" to "metadata",
            "Android/data/com.darkestdungeon/files/nx/save/$game" to "new",
            "Android/data/com.darkestdungeon/files/nx/save/$game.launcher-tmp" to "incomplete",
            "Android/data/com.darkestdungeon/files/nx/save/persist.options.json" to "options",
        )
        val s = store()
        val imported = s.restore(source, importing = true)
        assertArrayEquals(source.readBytes(), imported.readBytes())
        assertEquals(imported, s.list().first())
        assertEquals("new", old.readText())
        assertFalse(File(live, "$game.launcher-tmp").exists())
        assertEquals("options", File(live, "persist.options.json").readText())
        val previous = s.list().single { it.name.endsWith("_before-import.zip") }
        s.restore(previous)
        assertEquals("old", old.readText())
        assertTrue(previous.isFile)
        assertTrue(s.list().any { it.name.endsWith("_before-restore.zip") })
    }

    @Test fun failedBackupOrImportedCopyCannotReplaceCurrentSave() {
        val old = write(game, "old")
        backups.writeText("not a directory")
        val source = zip(game to "new")
        val error = assertThrows(IOException::class.java) { store().restore(source) }
        assertTrue(error.message.orEmpty().contains("备份失败"))
        assertThrows(IllegalStateException::class.java) { store().restore(source, importing = true) }
        assertEquals("old", old.readText())
        assertFalse(tmp.root.walk().any { "-staging-" in it.name })
    }

    @Test fun emptyUnrelatedDuplicateAndIncompleteArchivesNeverReplaceSave() {
        val old = write(game, "old")
        val damaged = zip(game to "valid first", "other" to "corrupt me")
        val bytes = damaged.readBytes()
        val at = bytes.toString(Charsets.ISO_8859_1).indexOf("corrupt me")
        bytes[at]++
        damaged.writeBytes(bytes)
        val short = zip(game to "valid")
        short.writeBytes(short.readBytes().dropLast(14).toByteArray())
        for (archive in listOf(
            zip(".nomedia" to "marker", "profile_0/.DS_Store" to "junk"),
            zip("readme.txt" to "unrelated"), zip(game to ""), zip("$game.launcher-tmp" to "unfinished"), damaged, short,
            zip(game to "first", "./$game" to "second"), zip(game to "first", "../escape" to "second"),
        )) {
            assertThrows(Exception::class.java) { store().restore(archive, importing = true) }
            assertEquals("old", old.readText())
            assertTrue(backups.listFiles().orEmpty().isEmpty())
            assertFalse(File(tmp.root, "escape").exists())
        }
    }

    @Test fun modsPreserveDisabledFoldersAndMarksButRejectCacheOnlyArchives() {
        val s = store(Kind.MODS)
        write(".nomedia", "")
        write(".port-switch/Hero", "mark")
        write(".port-nx-original/Hero/project.xml", "cache")
        assertThrows(IllegalArgumentException::class.java) { s.create() }
        val xml = write(disabled, "disabled")
        val file = s.create()
        xml.writeText("after")
        val empty = zip(".nomedia" to "", ".port-switch/Hero" to "mark", ".port-nx-original/Hero/project.xml" to "cache")
        assertThrows(IllegalArgumentException::class.java) { s.restore(empty) }
        assertEquals("after", xml.readText())
        s.restore(file)
        assertEquals("disabled", xml.readText())
        assertEquals("mark", File(live, ".port-switch/Hero").readText())
        assertTrue(File(live, ".nomedia").isFile)
        s.restore(zip("no-xml/heroes/mod.info" to "data"))
        assertEquals("data", File(live, "no-xml/heroes/mod.info").readText())
    }

    @Test fun failedSwapReturnsOriginalAndFailedRollbackRetainsRecoveryDirectory() {
        for ((kind, path) in listOf(Kind.SAVE to game, Kind.MODS to disabled)) {
            val old = write(path, "old")
            val archive = zip(path to "new")
            val restore = SnapshotStore(kind, live, backups) { from, to ->
                "-staging-" !in from.name && from.renameTo(to)
            }
            assertThrows(IOException::class.java) { restore.restore(archive) }
            assertEquals("old", old.readText())
            val broken = SnapshotStore(kind, live, backups) { from, to -> from == live && from.renameTo(to) }
            val error = assertThrows(IOException::class.java) { broken.restore(archive) }
            val retained = tmp.root.listFiles()!!.single { "-rollback-" in it.name }
            assertTrue(error.message.orEmpty().contains(retained.absolutePath))
            assertEquals("old", File(retained, path).readText())
            assertTrue(retained.renameTo(live))
        }
    }

    @Test fun distinctSnapshotsAndPoolsNeverEvictManualOrExternalZips() {
        val s = store()
        val data = write(game, "first")
        val first = s.create("manual")
        data.writeText("second")
        val second = s.create("manual")
        assertNotEquals(first, second)
        ZipFile(first).use { zip ->
            assertEquals("first", zip.getInputStream(zip.getEntry(game)).bufferedReader().use { it.readText() })
        }
        val custom = File(backups, "my-campaign.zip").apply { writeText("private") }

        // 连续打 40 次周自动备份，手动和外部 zip 数量一个不变。
        for (w in 1..40) s.create("week-auto", w)
        val weekFiles = s.list().filter { it.name.contains("_week-auto-") }
        assertEquals(SaveRetention.WEEK_AUTO_KEEP, weekFiles.size)
        assertEquals(listOf(40, 39, 38), weekFiles.map { SaveRetention.classify(it.name).week })
        assertEquals(2, s.list().filter { it.name.endsWith("_manual.zip") }.size)

        // 再打 30 次手动备份（超过旧的 20 份上限）并配合还原产生安全包，周自动与手动仍互不挤占。
        repeat(30) { s.create("manual") }
        assertEquals(32, s.list().filter { it.name.endsWith("_manual.zip") }.size)
        assertEquals(3, s.list().count { it.name.contains("_week-auto-") })
        assertEquals("private", custom.readText())
        assertEquals("second", data.readText())
    }

    @Test fun safetyPoolIncludesLegacyLaunchBackupsAndConvergesStockImmediately() {
        write(game, "old")
        backups.mkdirs()
        // 模拟升级前磁盘上的存量：手动 5 份、旧启动包 8 份、还原前安全包 6 份、外部 zip 2 份。
        val baseTime = 1_600_000_000_000L
        val manuals = (0 until 5).map { i ->
            val named = File(backups, "DD-save_20240101-12000${i}_manual.zip")
            named.writeText("m$i")
            named.setLastModified(baseTime + i)
            named
        }
        val launchLegacy = (0 until 8).map { i ->
            val named = File(backups, "DD-save_20240201-1200${"%02d".format(i)}_before-launch.zip")
            named.writeText("l$i")
            named.setLastModified(baseTime + 100 + i)
            named
        }
        val restoreBefore = (0 until 6).map { i ->
            val named = File(backups, "DD-save_20240301-1200${"%02d".format(i)}_before-restore.zip")
            named.writeText("r$i")
            named.setLastModified(baseTime + 200 + i)
            named
        }
        val external = File(backups, "external-pack.zip").apply { writeText("keep") }

        store().enforceRetention()

        val listed = store().list()
        assertEquals(16, listed.size)
        // 安全池合计 14 -> 保留最新 10（6 个 before-restore + 最新 4 个 before-launch），最旧 4 个 before-launch 被裁掉。
        for (i in 0 until 4) assertFalse(launchLegacy[i].isFile)
        for (i in 4 until 8) assertTrue(launchLegacy[i].isFile)
        for (f in restoreBefore) assertTrue(f.isFile)
        for (f in manuals) assertTrue(f.isFile)
        assertEquals("keep", external.readText())

        // 安全池满 10 后再产生 3 个安全备份，总安全包仍保持 10，手动不变。
        repeat(3) { store().create("before-delete") }
        assertEquals(10, store().list().count { SaveRetention.classify(it.name).pool == SnapshotPool.SAFETY })
        assertEquals(5, store().list().count { SaveRetention.classify(it.name).pool == SnapshotPool.MANUAL })
    }

    @Test fun weekAutoPackExcludesTransactionFilesAndRequiresWeek() {
        write(game, "persist")
        write("profile_0/persist.raid.json.tmp", "partial")
        write("profile_0/persist.map.json.old", "old")
        write("$game.launcher-tmp", "new config")
        val s = store()
        assertThrows(IllegalArgumentException::class.java) { s.create("week-auto", null) }
        assertThrows(IllegalArgumentException::class.java) { s.create("not-a-reason", 3) }

        val zipFile = s.create("week-auto", 38)
        assertTrue(zipFile.name.endsWith("_week-auto-w38.zip"))
        ZipFile(zipFile).use { z ->
            val names = z.entries().asSequence().map { it.name }.toList()
            assertEquals(listOf(game), names)
        }
        val snapList = s.list().map { SaveRetention.classify(it.name) }
        assertEquals(SnapshotPool.WEEK_AUTO, snapList.single().pool)
        assertEquals(38, snapList.single().week)
    }

    @Test fun weekAutoPackRejectsConcurrentSourceChangeAndPublishesNothing() {
        val f = write(game, "original-size")
        // 在 zip 写完、发布前复核时改变源文件大小（甚至同一毫秒内 mtime 没变也能被大小差异抓住）。
        val racing = SnapshotStore(Kind.SAVE, live, backups, onBeforeVerify = {
            f.writeText("original-size-plus-more-bytes")
        })
        assertThrows(IOException::class.java) { racing.create("week-auto", 38) }
        assertTrue(racing.list().isEmpty())
        assertFalse(backups.listFiles().orEmpty().any { it.name.endsWith(".tmp") })

        // 打包期间新增了文件同样视为源目录已变化。
        val racingNewFile = SnapshotStore(Kind.SAVE, live, backups, onBeforeVerify = {
            write("profile_0/persist.new.json", "{}")
        })
        assertThrows(IOException::class.java) { racingNewFile.create("week-auto", 38) }
        assertTrue(racingNewFile.list().isEmpty())
    }

    @Test fun modsKeepFiveRuleUnchanged() {
        write(disabled, "mod")
        val s = store(Kind.MODS)
        repeat(8) { s.create() }
        assertEquals(5, s.list().size)
    }
}
