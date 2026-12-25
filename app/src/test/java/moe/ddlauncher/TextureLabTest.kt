package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

class TextureLabTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun limitFollowsEncodedFileNotPixels() {
        val mib = TextureReadLimit.MIB.toLong()
        assertEquals(6, TextureReadLimit.required(6 * mib))
        assertEquals(7, TextureReadLimit.required(6 * mib + 1))
        assertEquals(19, TextureReadLimit.required(19_070_412))
        assertEquals(20, TextureReadLimit.required(20 * mib))
        assertEquals(6, TextureReadLimit.required(20 * mib + 1))
        val fourK = AstcTexture(4096, 4096)
        assertEquals(7_463_824, fourK.blocks)
        assertEquals(8_388_736, fourK.size)
        assertEquals(9, TextureReadLimit.required(fourK.size.toLong()))
    }

    @Test fun onlyLargeSpritePagesQualify() {
        val png = tmp.newFile()
        fun header(w: Int, h: Int) = DataOutputStream(png.outputStream()).use {
            it.writeLong(0x89504e470d0a1a0auL.toLong())
            it.writeInt(13); it.writeBytes("IHDR"); it.writeInt(w); it.writeInt(h)
        }
        val path = "heroes/test/skin/anim/test.png"
        header(2183, 2183)
        assertEquals(AstcTexture(2183, 2183), AstcTexture.candidate(path, png))
        assertNotNull(AstcTexture.candidate("monsters/test/fx/TEST.PNG", png))
        assertNull(AstcTexture.candidate("panels/test/anim/test.png", png))
        assertNull(AstcTexture.candidate("heroes/test/icon.png", png))
        header(512, 256); assertNull(AstcTexture.candidate(path, png))
        header(Int.MAX_VALUE, 4096); assertNull(AstcTexture.candidate(path, png))
        png.writeBytes(ByteArray(50)); assertNull(AstcTexture.candidate(path, png))
    }

    @Test fun validatedDdsWrapsEncoderOutputAndRejectsWrongDimensions() {
        val tex = AstcTexture(2183, 2183)
        val out = tmp.newFile()
        val astc = ByteArray(16 + tex.blocks) { 0x37 }
        byteArrayOf(0x13, 0xab.toByte(), 0xa1.toByte(), 0x5c, 6, 6, 1, -121, 8, 0, -121, 8, 0, 1, 0, 0).copyInto(astc)
        tex.write(out, astc)
        assertTrue(tex.valid(out))
        assertEquals(2_385_056L, out.length())
        val data = out.readBytes()
        val hdr = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x31545844, hdr.getInt(84))
        assertEquals(data.size - 128, hdr.getInt(20))
        assertArrayEquals(astc, data.copyOfRange(128, 128 + astc.size))
        assertEquals(0, data.last().toInt())
        astc[7] = 0
        assertThrows(IllegalArgumentException::class.java) { tex.write(out, astc) }
        assertArrayEquals(data, out.readBytes())
        out.writeBytes(data.copyOf(data.size - 1)); assertFalse(tex.valid(out))
    }

    @Test fun privateMirrorUsesPhysicalDdsButPreservesLogicalPageAndOriginals() {
        val mod = tmp.newFolder("mod")
        val name = "heroes/hero A/anim/combat.png"
        val physical = name.replace(".png", ".dds")
        val png = File(mod, name).also { it.parentFile!!.mkdirs(); it.writeText("png") }
        val cache = tmp.newFile().also { it.writeBytes(ByteArray(10000)) }
        val xml = File(mod, "project.xml").also { it.writeText("abc") }
        val list = File(mod, "modfiles.txt").also { it.writeText("$name 3\nproject.xml 3\nmodfiles.txt 1\n") }
        val csv = File(mod, "filelist.csv").also { it.writeText("$name,,3\nproject.xml,,3\nmodfiles.txt,,${list.length()}\n") }
        val files = mod.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(mod).path }
        val initial = files.mapValues { it.value.readText() }
        val mirror = File(tmp.root, "output")
        TextureMirror.build(mirror, files, mapOf(name to cache))
        assertFalse(File(mirror, name).exists())
        assertEquals(cache, File(mirror, physical).canonicalFile)
        assertEquals(xml, File(mirror, "project.xml").canonicalFile)
        val mf = File(mirror, "modfiles.txt")
        assertTrue(mf.isFile)
        assertEquals(0L, mf.length())
        assertEquals("$name,$physical,10000\nproject.xml,,3\nmodfiles.txt,,0\n", File(mirror, csv.name).readText())
        TextureMirror.remove(mirror)
        assertFalse(mirror.exists()); assertTrue(cache.exists()); assertTrue(png.exists())
        assertEquals(initial, files.mapValues { it.value.readText() })
        csv.writeText("$name,,4\n")
        assertThrows(IllegalStateException::class.java) { TextureMirror.build(mirror, files, mapOf(name to cache)) }
        TextureMirror.remove(mirror)
        assertEquals("abc", xml.readText())
    }

    private val table = File("src/main/assets/widescreen.patch")
    private var known = emptySet<String>()
    private var previous: WideGeometry? = null

    private fun apply(limit: Int, wide: WideGeometry? = null, reuse: Boolean = false): Boolean {
        var changed = false
        known = WidePatch.apply(tmp.root, table.inputStream(), wide, limit, previous != null, known, reuse) {
            changed = true
        }
        previous = wide
        return changed
    }

    @Test fun unknownEngineIsNotWritten() {
        val file = File(tmp.newFolder("exefs"), "main").apply { writeText("unknown") }
        assertThrows(IOException::class.java) { apply(9) }
        assertFalse(FeaturePatch.supportsBattle(tmp.root))
        assertEquals("unknown", file.readText())
    }

    // 可选：仅本地从用户提供的原版副本做真实指令/哈希回归；测试数据不进入仓库。
    @Test fun roundtripOriginalEngine() {
        val source = System.getenv("DD_TEST_MAIN")?.let(::File)
        org.junit.Assume.assumeTrue(source?.isFile == true)
        val file = source!!.copyTo(File(tmp.root, "exefs/main"))
        val original = file.readBytes()
        assertTrue(FeaturePatch.supportsBattle(tmp.root))
        for (limit in listOf(7, 9, 19, 20, 6)) {
            assertTrue(apply(limit))
            assertFalse(apply(limit, reuse = true))
            if (limit == 9) {
                assertTrue(FeaturePatch.apply(tmp.root))
                val before = AstcTexture.key(file)
                assertTrue(FeaturePatch.supportsBattle(tmp.root))
                assertEquals(before, AstcTexture.key(file)) // 侧栏验证不撤销磁盘上的功能/贴图补丁
                assertTrue(FeaturePatch.detach(tmp.root))
            }
            val bytes = file.readBytes()
            val code = MessageDigest.getInstance("SHA-256")
            code.update(bytes, 0x108, 0xe67038 - 0x108)
            assertArrayEquals(bytes.copyOfRange(0xa0, 0xc0), code.digest())
            val words = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (offset in listOf(0x8ad14c, 0x8ad164, 0x8ad184, 0x8ad19c, 0x8ad1bc, 0x8ad1d4, 0x8ad1f4,
                    0x8ad20c, 0x8ad22c, 0x8ad244, 0x8ad264, 0x8ad27c, 0x8b77bc, 0x8b77e4)) {
                assertEquals(limit * 16, (words.getInt(offset) ushr 5) and 65535)
            }
        }
        assertArrayEquals(original, file.readBytes())
        original[original.lastIndex] = original.last().inc()
        file.writeBytes(original)
        assertFalse(FeaturePatch.supportsBattle(tmp.root))
        assertThrows(IOException::class.java) { apply(9) }
        assertArrayEquals(original, file.readBytes())
    }

    // 仅检查本地副本的补丁合成与可逆性，不代表运行时的 MOD 兼容性。
    @Test fun wideAndTexturesCanBeRestoredIndependently() {
        val source = System.getenv("DD_TEST_NX")?.let(::File)
        org.junit.Assume.assumeTrue(source?.isDirectory == true)
        val originals = table.readLines().filter { it.startsWith('@') }.associate { line ->
            val (name, sha) = line.drop(1).split(' ')
            File(source, name).copyTo(File(tmp.root, name)) to sha
        }
        val file = File(tmp.root, "exefs/main")
        val wide = WideGeometry(2400, 1080)
        assertTrue(apply(6, wide))
        val wideHash = AstcTexture.key(file)
        assertFalse(FeaturePatch.supportsBattle(tmp.root))
        assertTrue(apply(9, wide))
        assertFalse(apply(9, wide, reuse = true))
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(9, (bytes.getInt(0x8ad14c) ushr 9) and 255)
        assertEquals(0x52805a08, bytes.getInt(0xd8a06c))
        assertTrue(apply(6, wide))
        assertEquals(wideHash, AstcTexture.key(file))
        assertTrue(apply(9, wide))
        assertTrue(apply(9))
        assertEquals(1, known.size)
        originals.filterKeys { it != file }.forEach { (f, sha) -> assertEquals(sha, AstcTexture.key(f)) }
        assertTrue(apply(6))
        assertEquals(originals.getValue(file), AstcTexture.key(file))
        assertTrue(known.isEmpty())
    }
}
