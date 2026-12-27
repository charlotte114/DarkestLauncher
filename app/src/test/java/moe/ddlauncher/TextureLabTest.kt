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

    @Test fun manualFloorParsingAndLimitResolution() {
        val mib = TextureReadLimit.MIB.toLong()
        assertEquals(0, TextureReadLimit.parseManual(""))
        assertEquals(0, TextureReadLimit.parseManual("   "))
        assertEquals(6, TextureReadLimit.parseManual("6"))
        assertEquals(128, TextureReadLimit.parseManual(" 128 "))
        assertEquals(1024, TextureReadLimit.parseManual("1024"))
        for (bad in listOf("0", "5", "1025", "-1", "1.5", "64m", "abc", "99999999999999")) {
            assertNull("should reject: $bad", TextureReadLimit.parseManual(bad))
        }

        // 留空保持原 6..20 MiB 按需行为，超过 20 MiB 的单个文件不拖累其余缓冲。
        assertEquals(6, TextureReadLimit.resolveLimit(listOf(3 * mib, 6 * mib), 0))
        assertEquals(18, TextureReadLimit.resolveLimit(listOf(3 * mib, 17 * mib + 1), 0))
        assertEquals(6, TextureReadLimit.resolveLimit(listOf(30 * mib), 0))
        // 填保底后：低于保底抬到保底，高于保底且不超过 1024 MiB 仍可自动向上。
        assertEquals(64, TextureReadLimit.resolveLimit(listOf(8 * mib), 64))
        assertEquals(64, TextureReadLimit.resolveLimit(emptyList(), 64))
        assertEquals(300, TextureReadLimit.resolveLimit(listOf(64 * mib, 299 * mib + 1), 64))
        assertEquals(64, TextureReadLimit.resolveLimit(listOf(1500 * mib), 64))
        assertEquals(1024, TextureReadLimit.resolveLimit(listOf(1024 * mib), 128))
        assertEquals(20, TextureReadLimit.required(20 * mib))
        assertEquals(1024, TextureReadLimit.required(1024 * mib, TextureReadLimit.MAX))
        assertEquals(6, TextureReadLimit.required(1024 * mib + 1, TextureReadLimit.MAX))

        assertEquals(36L, TextureReadLimit.totalMiB(6))
        assertEquals(0L, TextureReadLimit.extraMiB(6))
        assertEquals(6144L, TextureReadLimit.totalMiB(1024))
        assertEquals(6108L, TextureReadLimit.extraMiB(1024))
    }

    private val textureSites = listOf(
        0x8ad14c to 1, 0x8ad164 to 2, 0x8ad184 to 1, 0x8ad19c to 2,
        0x8ad1bc to 1, 0x8ad1d4 to 2, 0x8ad1f4 to 1, 0x8ad20c to 2,
        0x8ad22c to 1, 0x8ad244 to 2, 0x8ad264 to 1, 0x8ad27c to 2,
        0x8b77bc to 9, 0x8b77e4 to 4,
    )

    private fun syncEngineHash(bytes: ByteArray) {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes.copyOfRange(0x108, 0xe67038))
        digest.copyInto(bytes, 0xa0)
    }

    @Test fun syntheticEnginePatchesAcrossByteBoundariesAndRestores() {
        val original = ByteArray(18_524_796) { (it * 31 % 127).toByte() }
        val words = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        for ((offset, reg) in textureSites) words.putInt(offset, 0x52a00000 or (6 shl 9) or reg)
        syncEngineHash(original)

        val work = original.copyOf()
        for (limit in listOf(7, 20, 255, 256, 257, 300, 512, 1024, 64, 6)) {
            TextureReadLimit.patch(work, limit)
            syncEngineHash(work)
            val w = ByteBuffer.wrap(work).order(ByteOrder.LITTLE_ENDIAN)
            for ((offset, reg) in textureSites) {
                val word = w.getInt(offset)
                assertEquals(0x52a00000 or (limit shl 9) or reg, word)
                assertEquals(limit * 16, (word ushr 5) and 65535)
                assertEquals(limit, (word ushr 9) and 0xfff)
            }
        }
        assertArrayEquals(original, work)

        // 越界值、被改过的指令或损坏的代码段哈希都拒绝写入，且原数组不变。
        for (bad in listOf(0, 5, 1025, 4096)) {
            assertThrows(IllegalArgumentException::class.java) { TextureReadLimit.patch(work, bad) }
        }
        val tamperedInsn = original.copyOf()
        ByteBuffer.wrap(tamperedInsn).order(ByteOrder.LITTLE_ENDIAN).putInt(0x8b77e4, 0x52a00000 or (7 shl 9) or 4)
        val snapshot = tamperedInsn.copyOf()
        assertThrows(IllegalStateException::class.java) { TextureReadLimit.patch(tamperedInsn, 128) }
        assertArrayEquals(snapshot, tamperedInsn)

        val badHash = original.copyOf()
        badHash[0x500] = (badHash[0x500] + 1).toByte()
        val hashSnapshot = badHash.copyOf()
        assertThrows(IllegalStateException::class.java) { TextureReadLimit.patch(badHash, 128) }
        assertArrayEquals(hashSnapshot, badHash)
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
        for (limit in listOf(7, 9, 19, 20, 255, 256, 512, 1024, 6)) {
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

    @Test fun battleCheckRejectsTruncatedWideImage() {
        assertFalse(WidePatch.restoreBattleImage(ByteArray(0xa0), table.readBytes(), WideGeometry(2400, 1080)))
    }

    @Test fun verifiedWideLaunchIsReadOnlyAndDetectsChanges() {
        val source = System.getenv("DD_TEST_NX")?.let(::File)
        org.junit.Assume.assumeTrue(source?.isDirectory == true)
        val files = table.readLines().filter { it.startsWith('@') }.map {
            val name = it.drop(1).substringBefore(' ')
            File(source!!, name).copyTo(File(tmp.root, name))
        }
        val wide = WideGeometry(2400, 1080)
        assertTrue(apply(6, wide))
        fun verified() = WidePatch.reuseVerified(tmp.root, table.readBytes(), wide, known, wide.profile(), wide.layer())
        assertFalse(verified()) // 尚未启用功能补丁。
        assertTrue(FeaturePatch.apply(tmp.root))
        assertTrue(verified())
        // 开屏补丁是可逆的可选状态，启用、关闭或再次启用都不应让宽屏核验误判或改写文件。
        assertTrue(FeaturePatch.apply(tmp.root, true))
        assertTrue(verified())
        assertTrue(FeaturePatch.apply(tmp.root, false))
        assertTrue(verified())
        assertTrue(FeaturePatch.apply(tmp.root, true))
        assertTrue(verified())
        val before = files.map { AstcTexture.key(it) to it.lastModified() }
        assertTrue(verified())
        assertTrue(verified())
        assertEquals(before, files.map { AstcTexture.key(it) to it.lastModified() })

        val layout = files.drop(1).first { AstcTexture.key(it) != AstcTexture.key(File(source, it.relativeTo(tmp.root).path)) }
        val edited = layout.readBytes()
        File(source, layout.relativeTo(tmp.root).path).copyTo(layout, overwrite = true)
        assertFalse(verified()) // 仅一份布局被外部恢复。
        layout.writeBytes(edited)
        assertTrue(verified())
        val engine = files.first()
        val bytes = engine.readBytes()
        bytes[bytes.lastIndex] = bytes.last().inc()
        engine.writeBytes(bytes)
        assertFalse(verified()) // 代码段以外也要比对。
        bytes[0x108] = bytes[0x108].inc()
        engine.writeBytes(bytes)
        assertFalse(verified()) // 摘要不符的引擎不能进入反向还原。
        assertArrayEquals(bytes, engine.readBytes())
    }

    // 仅检查本地副本的补丁合成与可逆性，不代表运行时的 MOD 兼容性。
    @Test fun wideAndTexturesCanBeRestoredIndependently() {
        val source = System.getenv("DD_TEST_NX")?.let(::File)
        org.junit.Assume.assumeTrue(source?.isDirectory == true)
        val originals = table.readLines().filter { it.startsWith('@') }.mapNotNull { line ->
            val (name, sha) = line.drop(1).split(' ')
            val file = File(source, name)
            // 旧版的 23 文件测试副本没有可选攻击动画，仍可验证引擎、布局和贴图容量。
            if (name.endsWith(".skel") && !file.isFile) return@mapNotNull null
            file.copyTo(File(tmp.root, name)) to sha
        }.toMap()
        val file = File(tmp.root, "exefs/main")
        val wide = WideGeometry(2400, 1080)
        assertTrue(apply(6, wide))
        val wideHash = AstcTexture.key(file)
        val patch = table.readBytes()
        assertFalse(FeaturePatch.supportsBattle(tmp.root))
        assertTrue(FeaturePatch.supportsBattle(tmp.root, wide, patch))
        assertFalse(FeaturePatch.supportsBattle(tmp.root, WideGeometry(2670, 1200), patch))
        assertTrue(apply(9, wide))
        assertFalse(apply(9, wide, reuse = true))
        assertTrue(FeaturePatch.apply(tmp.root))
        val combined = file.readBytes()
        assertTrue(FeaturePatch.supportsBattle(tmp.root, wide, patch))
        assertArrayEquals(combined, file.readBytes())
        // 必须先验证磁盘代码段，不能让宽屏表中的原版摘要掩盖损坏的文件头。
        val badHeader = combined.clone().apply { this[0xa0] = this[0xa0].inc() }
        file.writeBytes(badHeader)
        assertFalse(FeaturePatch.supportsBattle(tmp.root, wide, patch))
        assertArrayEquals(badHeader, file.readBytes())
        // 即使代码段摘要自洽，已知宽屏位置上的未知指令也不能被还原步骤掩盖。
        val changed = combined.clone()
        changed[0xd8a06c] = changed[0xd8a06c].inc()
        val code = MessageDigest.getInstance("SHA-256")
        code.update(changed, 0x108, 0xe67038 - 0x108)
        code.digest().copyInto(changed, 0xa0)
        file.writeBytes(changed)
        assertFalse(FeaturePatch.supportsBattle(tmp.root, wide, patch))
        assertArrayEquals(changed, file.readBytes())
        file.writeBytes(combined)
        assertTrue(FeaturePatch.detach(tmp.root))
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(9, (bytes.getInt(0x8ad14c) ushr 9) and 0xfff)
        assertEquals(0x52805a08, bytes.getInt(0xd8a06c))
        assertTrue(apply(512, wide))
        assertTrue(apply(1024))
        assertEquals(1024, (ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            .getInt(0x8ad14c) ushr 9) and 0xfff)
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
