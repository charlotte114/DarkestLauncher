package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.FileSystemException
import java.nio.file.LinkOption.NOFOLLOW_LINKS

class TextureMirrorReuseTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root get() = File(tmp.root, "mods")
    private val page = "heroes/hero A/anim/combat.png"
    private val physical = TextureMirror.physical(page)
    private val cache by lazy { tmp.newFile().apply { writeText("dds") } }
    private val files by lazy {
        val source = tmp.newFolder("source")
        mapOf(page to "png", "project.xml" to "xml", "modfiles.txt" to "$page 3\nproject.xml 3\n",
            "filelist.csv" to "$page,,3\nproject.xml,,3\nmodfiles.txt,,23\n").mapValues { (name, value) ->
            File(source, name).apply { parentFile!!.mkdirs(); writeText(value) }
        }
    }
    private fun mod(dds: File = cache) = TextureMirror.Mod("converted", files, mapOf(page to dds))
    private fun output(name: String) = File(root, "converted/$name")
    private fun sync(vararg mods: TextureMirror.Mod) = TextureMirror.update(root, mods.toList())

    private fun requireLinks() {
        val probe = File(tmp.root, "probe").toPath()
        try {
            Files.createSymbolicLink(probe, cache.toPath())
            Files.delete(probe)
        } catch (e: FileSystemException) {
            if (File.separatorChar != '\\') throw e
            assumeNoException(e) // Windows 无创建符号链接特权时由 Linux CI / Android 运行。
        }
    }

    @Test fun unchangedDirectoryIsReadOnlyAndOnlyChangedModIsRebuilt() {
        requireLinks()
        val plain = TextureMirror.Mod("plain", files, emptyMap())
        assertEquals(0, sync(mod(), plain))
        val csv = output("filelist.csv")
        assertTrue(csv.setLastModified(1_600_000_000_000L))
        val stamp = csv.lastModified()
        assertEquals(2, sync(mod(), plain))
        assertEquals(stamp, csv.lastModified())
        val moved = tmp.newFile().apply { writeText("xml") }
        val changed = TextureMirror.Mod("plain", files + ("project.xml" to moved), emptyMap())
        assertEquals(1, sync(mod(), changed))
        assertEquals(moved.toPath(), Files.readSymbolicLink(File(root, "plain/project.xml").toPath()))
        assertEquals(stamp, csv.lastModified())
        val newCache = tmp.newFile().apply { writeText("new") }
        assertEquals(1, sync(mod(newCache), changed))
        assertEquals(newCache.toPath(), Files.readSymbolicLink(output(physical).toPath()))
        assertEquals(1, sync(mod(newCache)))
        assertFalse(File(root, "plain").exists())
        sync()
        assertFalse(root.exists())
        assertEquals("png", files.getValue(page).readText())
        assertEquals("dds", cache.readText())
    }

    @Test fun editedManifestsChangedLinksAndExtraFilesCannotPassValidation() {
        requireLinks()
        sync(mod())
        val csv = output("filelist.csv")
        val expected = csv.readText()
        csv.writeText(expected.replace(",,3", ",,4"))
        assertEquals(0, sync(mod()))
        assertEquals(expected, csv.readText())
        files.getValue("filelist.csv").writeText(files.getValue("filelist.csv").readText().replace("project.xml,,3", "project.xml,a,3"))
        assertEquals(0, sync(mod()))
        assertTrue(csv.readText().contains("project.xml,a,3"))
        val pc = output("modfiles.txt")
        val source = files.getValue("modfiles.txt")
        val original = source.readText()
        Files.delete(pc.toPath())
        Files.createSymbolicLink(pc.toPath(), source.toPath())
        assertEquals(0, sync(mod()))
        assertEquals(original, source.readText())
        assertEquals(0L, pc.length())
        val link = output(physical).toPath()
        Files.delete(link)
        Files.createSymbolicLink(link, files.getValue(page).toPath())
        assertEquals(0, sync(mod()))
        assertEquals(cache.toPath(), Files.readSymbolicLink(link))
        output("extra").writeText("stale")
        assertEquals(0, sync(mod()))
        assertFalse(output("extra").exists())
        assertTrue(output("extra").mkdir())
        assertEquals(0, sync(mod()))
        Files.delete(link)
        assertEquals(0, sync(mod()))
        assertEquals(1, sync(mod()))
    }

    @Test fun linkedDirectoriesAndDanglingEntriesAreRemovedWithoutFollowingThem() {
        requireLinks()
        val source = files.getValue("project.xml").parentFile!!
        Files.createSymbolicLink(root.toPath(), source.toPath())
        assertEquals(0, sync(mod()))
        assertFalse(Files.isSymbolicLink(root.toPath()))
        val stale = File(root, "disabled").toPath()
        Files.createSymbolicLink(stale, File(tmp.root, "missing").toPath())
        val redirected = output("heroes")
        TextureMirror.remove(redirected)
        Files.createSymbolicLink(redirected.toPath(), source.toPath())
        assertEquals(0, sync(mod()))
        assertFalse(Files.exists(stale, NOFOLLOW_LINKS))
        assertFalse(Files.isSymbolicLink(redirected.toPath()))
        assertEquals("xml", files.getValue("project.xml").readText())
    }

    @Test fun missingDdsAndInvalidInputsRefusePublication() {
        val missing = File(tmp.root, "missing.dds")
        assertThrows(IllegalStateException::class.java) { sync(mod(missing)) }
        assertThrows(IllegalStateException::class.java) {
            sync(TextureMirror.Mod("bad", mapOf("../escape" to cache), emptyMap()))
        }
        assertFalse(File(root, "escape").exists())
        assertEquals("png", files.getValue(page).readText())
    }
}
