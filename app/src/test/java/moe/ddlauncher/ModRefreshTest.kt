package moe.ddlauncher

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModRefreshTest {
    @get:Rule val tmp = TemporaryFolder()
    private val repo = ModRepo()

    @Before fun prepare() {
        Game.alternateModsDir = tmp.root
        for (name in listOf("first", "second")) {
            val root = tmp.newFolder(name)
            File(root, "project.xml").writeText(ProjectXml.template(name))
            File(root, "preview_icon.png").writeText("icon")
        }
    }

    @After fun reset() { Game.alternateModsDir = null }

    @Test fun renameRefreshesMetadataAndKeepsStatsAliasesAndRealIconPath() {
        var item = repo.scan().first().copy(customName = "alias", fileCount = 2, sizeBytes = 321)
        for (on in listOf(false, true, false, true)) {
            assertTrue(repo.setEnabled(item, on))
            item = checkNotNull(repo.afterToggle(item, on))
            assertEquals(on, item.enabled)
            assertEquals("first", item.id)
            assertEquals("alias", item.displayName)
            assertEquals(2, item.fileCount)
            assertEquals(321L, item.sizeBytes)
            assertTrue(item.iconFile!!.isFile)
            assertEquals(item.dir, item.iconFile!!.parentFile)
            assertEquals(item.dir, repo.scan().first { it.id == item.id }.dir)
        }
    }

    @Test fun overwritingAnIconInvalidatesCachedImageAndSizeWithTheSameDirectory() {
        val old = repo.scan().first().copy(fileCount = 2, sizeBytes = 100)
        val preview = checkNotNull(old.iconFile)
        val time = preview.lastModified()
        preview.writeText("changed icon")
        assertTrue(preview.setLastModified(time))
        val fresh = repo.scan().first()
        assertEquals(old.iconFile, fresh.iconFile)
        assertNotEquals(old.iconVersion, fresh.iconVersion)
        assertEquals(-1L, repo.withCounts(listOf(fresh), listOf(old)).single().sizeBytes)
    }

    @Test fun onlyMatchingDirectoriesReceiveCachedDisplayCounts() {
        val old = repo.scan().map { it.copy(fileCount = 2, sizeBytes = 302) }
        val current = repo.scan()
        val changed = current[1].copy(modified = current[1].modified + 1)
        val cached = repo.withCounts(listOf(current[0], changed), old)
        assertEquals(2, cached.first().fileCount)
        assertEquals(-1, cached.last().fileCount)
        assertTrue(repo.setEnabled(old[0], false))
        val disabled = repo.scan().first { it.id == old[0].id }
        assertEquals(-1L, repo.withCounts(listOf(disabled), old).single().sizeBytes)
        assertNull(repo.afterToggle(old[0], true))
    }
}
