package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SlotSaveRepoTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun makeZip(name: String, entries: Map<String, String>): File {
        val f = File(tmp.root, name)
        ZipOutputStream(f.outputStream()).use { zip ->
            for ((path, content) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return f
    }

    @Test fun normalizePrefersTargetSlotProfileInsideFullSaveZip() {
        val zip = makeZip("full.zip", mapOf(
            "Android/data/pkg/files/nx/save/persist.options.json" to "global-options",
            "Android/data/pkg/files/nx/save/profile_0/persist.game.json" to "game0",
            "Android/data/pkg/files/nx/save/profile_1/persist.game.json" to "game1",
            "Android/data/pkg/files/nx/save/profile_1/persist.game.json.launcher-tmp" to "partial",
            "Android/data/pkg/files/nx/save/profile_1/persist.roster.json" to "roster1",
            "Android/data/pkg/files/nx/save/profile_1/backup/persist.game.json" to "backup1",
            "Android/data/pkg/files/nx/save/global.json" to "global-json",
        ))
        val work = File(tmp.root, "work").apply { mkdirs() }
        val norm = SlotSaveRepo.normalizeSlotZip(zip, 1, work)
        try {
            java.util.zip.ZipFile(norm).use { z ->
                val names = z.entries().asSequence().map { it.name }.toList().toSet()
                assertEquals(setOf("persist.game.json", "persist.roster.json", "backup/persist.game.json"), names)
                assertEquals("game1", z.getInputStream(z.getEntry("persist.game.json")).readBytes().decodeToString())
                assertEquals("backup1", z.getInputStream(z.getEntry("backup/persist.game.json")).readBytes().decodeToString())
            }
        } finally {
            norm.delete()
        }
    }

    @Test fun normalizeSingleProfileZipRootAndSkipsOtherSlotDirsWhenNoMatch() {
        val wrapped = makeZip("single-profile.zip", mapOf(
            "profile_0/persist.game.json" to "g0",
            "profile_0/persist.town.json" to "t0",
        ))
        val work = File(tmp.root, "work2").apply { mkdirs() }
        val norm = SlotSaveRepo.normalizeSlotZip(wrapped, 2, work)
        try {
            java.util.zip.ZipFile(norm).use { z ->
                val names = z.entries().asSequence().map { it.name }.toList().toSet()
                assertEquals(setOf("persist.game.json", "persist.town.json"), names)
            }
        } finally {
            norm.delete()
        }

        val rootZip = makeZip("rootzip.zip", mapOf(
            "persist.game.json" to "root-game",
            "persist.options.json" to "global-opt",
            "persist.roster.json" to "root-roster",
        ))
        val norm2 = SlotSaveRepo.normalizeSlotZip(rootZip, 0, work)
        try {
            java.util.zip.ZipFile(norm2).use { z ->
                val names = z.entries().asSequence().map { it.name }.toList().toSet()
                assertEquals(setOf("persist.game.json", "persist.roster.json"), names)
            }
        } finally {
            norm2.delete()
        }
    }

    @Test fun restoreNormalizedArchiveOnlyTouchesTargetSlot() {
        val saveRoot = tmp.newFolder("save")
        val p0 = File(saveRoot, "profile_0").apply { mkdirs() }
        File(p0, "persist.game.json").writeText("slot0-original")
        val p1 = File(saveRoot, "profile_1").apply { mkdirs() }
        File(p1, "persist.game.json").writeText("slot1-old")
        File(saveRoot, "persist.options.json").writeText("global-options-untouched")

        val src = makeZip("export-from-other-profile.zip", mapOf(
            "save/profile_0/persist.game.json" to "new-game-for-slot-1",
            "save/profile_0/backup/persist.game.json" to "inner-backup",
        ))
        val work = File(tmp.root, "slot1-backups").apply { mkdirs() }
        val norm = SlotSaveRepo.normalizeSlotZip(src, 1, work)
        try {
            val store = SnapshotStore(SnapshotStore.Kind.SAVE, p1, File(work, "snaps"))
            store.restore(norm, importing = true)
        } finally {
            norm.delete()
        }

        assertEquals("new-game-for-slot-1", File(p1, "persist.game.json").readText())
        assertEquals("inner-backup", File(p1, "backup/persist.game.json").readText())
        assertEquals("slot0-original", File(p0, "persist.game.json").readText())
        assertEquals("global-options-untouched", File(saveRoot, "persist.options.json").readText())
    }

    @Test fun normalizeRejectsInvalidSourceCrcBeforeRepacking() {
        val zip = makeZip("bad.zip", mapOf("profile_0/persist.game.json" to "game"))
        val bytes = zip.readBytes()
        // 只损坏中央目录保存的 CRC，压缩后的数据仍可正常解压。
        val central = bytes.toString(Charsets.ISO_8859_1).indexOf("PK\u0001\u0002")
        assertTrue(central >= 0)
        bytes[central + 16] = (bytes[central + 16].toInt() xor 1).toByte()
        zip.writeBytes(bytes)
        val work = tmp.newFolder("work")
        assertThrows(IllegalStateException::class.java) {
            SlotSaveRepo.normalizeSlotZip(zip, 0, work)
        }
        assertTrue(work.listFiles().orEmpty().isEmpty())
    }

    @Test fun normalizeRejectsNonSaveZip() {
        val zip = makeZip("random.zip", mapOf("readme.txt" to "hello"))
        val work = File(tmp.root, "work3").apply { mkdirs() }
        assertThrows(IllegalArgumentException::class.java) {
            SlotSaveRepo.normalizeSlotZip(zip, 0, work)
        }
    }
}
