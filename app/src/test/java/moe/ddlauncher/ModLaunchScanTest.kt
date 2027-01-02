package moe.ddlauncher

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

class ModLaunchScanTest {
    @get:Rule val tmp = TemporaryFolder()
    private val repo = ModRepo()

    @Before fun setUp() { Game.alternateModsDir = tmp.root }
    @After fun tearDown() { Game.alternateModsDir = null }

    private fun mod(name: String): File = tmp.newFolder(name).apply {
        File(this, "project.xml").writeText(ProjectXml.template(name))
    }

    @Test fun tagsKeepFirstTitleAndWhitespaceForSaveMatching() {
        val text = "<project><Title> A &amp; B\r\n </Title><Title>second</Title>" +
            "<Language> english </Language><ItemDescription>unfinished"
        val meta = ProjectXml.meta(text)
        // XML 规范 EOL 归一化为 \n（与引擎 XML 解析器一致），保留首尾空白且不截断尾部空格
        assertEquals(" A & B\n ", meta.title)
        assertEquals("english", meta.language)
        assertEquals("", meta.description)
    }

    @Test fun stockLaunchNeedsNoTreeAndCancelledStatsStopBeforeListing() {
        val dir = mod("removed")
        val mods = repo.scan()
        assertTrue(dir.deleteRecursively())
        assertTrue(runBlocking { repo.analyzeTextures(mods, TextureLab.Mode.STOCK) }.stats.isEmpty())
        assertThrows(CancellationException::class.java) {
            repo.analyze(mods) { throw CancellationException() }
        }
        assertThrows(IOException::class.java) {
            runBlocking { repo.analyzeTextures(mods, TextureLab.Mode.AUTO) }
        }
    }

    @Test fun parallelTextureScanMatchesSerialAndSeesExternalChanges() {
        // JVM 的 android.jar 没有实现 Os.lstat，真实文件遍历在 Android 上运行。
        assumeTrue(Build.VERSION.SDK_INT >= 27)
        Game.switchMarks().mkdirs()
        val dirs = listOf("a", "b", "c").map { name ->
            mod(name).apply {
                File(this, "heroes").mkdirs()
                File(this, "heroes/art.png").writeText("png")
                File(this, "modfiles.txt").writeText("heroes/art.png 3")
                File(this, "filelist.csv").writeText("heroes/art.png,,3")
                File(Game.switchMarks(), name).writeText("prepared")
            }
        }
        val mods = repo.scan()
        fun scan(mode: TextureLab.Mode) = runBlocking(Dispatchers.IO) {
            repo.analyzeTextures(mods, mode)
        }
        val stats = repo.analyze(mods)
        assertTrue(stats.textureFiles.isEmpty())
        val auto = scan(TextureLab.Mode.AUTO)
        assertTrue(auto.stamps.isEmpty())
        assertEquals(stats.stats, auto.stats)
        assertEquals(3, auto.textureFiles.size)
        val astc = scan(TextureLab.Mode.ASTC)
        assertEquals(3, astc.stamps.size)
        assertEquals(auto.textureFiles, astc.textureFiles)
        assertEquals(repo.analyze(mods, TextureLab.Mode.ASTC), astc)
        File(dirs.last(), "heroes/art.png").appendText("!")
        val updated = scan(TextureLab.Mode.ASTC)
        assertEquals(4L, updated.textureFiles.getValue("c")["heroes/art.png"])
        assertNotEquals(astc.stamps["c"], updated.stamps["c"])
        assertEquals(astc.stamps["a"], updated.stamps["a"])
        assertTrue(dirs.first().deleteRecursively())
        assertThrows(IOException::class.java) { scan(TextureLab.Mode.AUTO) }
    }
}
