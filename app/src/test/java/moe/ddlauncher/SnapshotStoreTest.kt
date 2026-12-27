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
            "Android/data/com.darkestdungeon/files/nx/save/persist.options.json" to "options",
        )
        val s = store()
        val imported = s.restore(source, importing = true)
        assertArrayEquals(source.readBytes(), imported.readBytes())
        assertEquals(imported, s.list().first())
        assertEquals("new", old.readText())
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
            zip("readme.txt" to "unrelated"), zip(game to ""), damaged, short,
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

    @Test fun distinctSnapshotsAndRetentionOnlyAffectLauncherOwnedZips() {
        val s = store()
        val data = write(game, "first")
        val first = s.create()
        data.writeText("second")
        val second = s.create()
        assertNotEquals(first, second)
        ZipFile(first).use { zip ->
            assertEquals("first", zip.getInputStream(zip.getEntry(game)).bufferedReader().use { it.readText() })
        }
        val custom = File(backups, "my-campaign.zip").apply { writeText("private") }
        repeat(Kind.SAVE.keep) { s.create() }
        assertEquals(Kind.SAVE.keep + 1, s.list().size)
        assertEquals(Kind.SAVE.keep - 1, s.wipeHistory())
        assertEquals("private", custom.readText())
        assertEquals("second", data.readText())
        assertEquals(2, s.list().size)
    }

    @Test fun corruptedNewestSnapshotDoesNotWipeOlderHistory() {
        write(game, "old")
        val old = store().create()
        assertTrue(old.setLastModified(1_600_000_000_000L))
        val damaged = File(backups, "DD-save_20250101-120000_manual.zip")
        damaged.writeText("incomplete")
        assertThrows(Exception::class.java) { store().wipeHistory() }
        assertTrue(old.isFile)
        assertTrue(damaged.isFile)
    }
}
