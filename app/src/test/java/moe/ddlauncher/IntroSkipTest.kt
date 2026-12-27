package moe.ddlauncher

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class IntroSkipTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun noBackupOrCustomResourcesAreLeftAlone() {
        val video = File(tmp.root, "romfs/video/old_road.mp4")
        video.parentFile!!.mkdirs()
        video.writeBytes(ByteArray(3503))
        assertEquals(0, IntroSkip.restoreLegacy(tmp.root) { fail(it) })
        val backup = File(video.path + ".ddlauncher.orig")
        backup.writeText("custom")
        assertEquals(0, IntroSkip.restoreLegacy(tmp.root) { fail(it) })
        assertArrayEquals(ByteArray(3503), video.readBytes())
        assertEquals("custom", backup.readText())
        video.delete()
        val warnings = mutableListOf<String>()
        assertEquals(0, IntroSkip.restoreLegacy(tmp.root) { warnings.add(it) })
        assertEquals(1, warnings.size)
        assertFalse(video.exists())
        assertTrue(backup.exists())
    }

    @Test fun bothLegacyTimingVersionsRestoreOnceWithoutChangingOtherFiles() {
        val source = System.getenv("DD_TEST_NX")?.let(::File)
        val paths = listOf("romfs", "overlay").map { "$it/fe_flow/fe_flow.anim.darkest" }
        assumeTrue(source != null && paths.all { File(source, it).isFile })
        for ((read, scroll) in listOf("1.00" to "0.50", "0.10" to "0.10")) {
            for (path in paths) {
                val original = File(source, path)
                val target = File(tmp.root, path)
                original.copyTo(File(target.path + ".ddlauncher.orig"))
                val before = original.readText()
                val values = mapOf(
                    "splash0" to "0.1", "splash1" to "0.1", "demosplash" to "0.1",
                    "hor_trailer" to "0.1", "intro_movie" to "0.1",
                    "preamble_read_time" to read, "preamble_scroll" to scroll,
                )
                val changed = Regex("""([.](\w+)\s+)[0-9.]+""").replace(before) { match ->
                    values[match.groupValues[2]]?.let { match.groupValues[1] + it } ?: match.value
                }
                target.writeText(changed)
            }
            assertEquals(2, IntroSkip.restoreLegacy(tmp.root) { fail(it) })
            assertEquals(0, IntroSkip.restoreLegacy(tmp.root) { fail(it) })
            paths.forEach { assertArrayEquals(File(source, it).readBytes(), File(tmp.root, it).readBytes()) }
        }
    }

    @Test fun introAndPanelAreIndependentlyReversible() {
        val source = System.getenv("DD_TEST_MAIN")?.let(::File)
        assumeTrue(source?.isFile == true)
        val file = source!!.copyTo(File(tmp.root, "exefs/main"))
        val original = file.readBytes()
        assertTrue(FeaturePatch.apply(tmp.root, false))
        val panelOnly = file.readBytes()
        assertTrue(FeaturePatch.apply(tmp.root, true))
        val direct = file.readBytes()
        val diff = direct.indices.filter { direct[it] != panelOnly[it] }
        // 初始化只允许 b.eq -> b.ls，必须保留状态 3 的设置读取和战役枚举。
        assertEquals(0xc9.toByte(), direct[0x949160])
        assertArrayEquals(hex("a800805268aa1bb968d21bb9f4000014"), direct.copyOfRange(0x94f52c, 0x94f53c))
        assertTrue(diff.all { it in 0xa0 until 0xc0 || it == 0x949160 || it in 0x94f52c until 0x94f53c })
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(direct, 0x108, 0xe67038 - 0x108)
        assertArrayEquals(hash.digest(), direct.copyOfRange(0xa0, 0xc0))
        assertTrue(FeaturePatch.supportsBattle(tmp.root))
        assertFalse(FeaturePatch.apply(tmp.root, true))
        assertTrue(FeaturePatch.apply(tmp.root, false))
        assertArrayEquals(panelOnly, file.readBytes())
        assertTrue(FeaturePatch.apply(tmp.root, true))
        assertTrue(FeaturePatch.detach(tmp.root))
        assertArrayEquals(original, file.readBytes())
    }

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun withCodeHash(data: ByteArray): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(data, 0x108, 0xe67038 - 0x108)
        hash.digest().copyInto(data, 0xa0)
        return data
    }

    @Test fun migratesEarlyJumpWithoutTouchingSaveOrOptions() {
        val source = System.getenv("DD_TEST_MAIN")?.let(::File)
        assumeTrue(source?.isFile == true)
        val file = source!!.copyTo(File(tmp.root, "exefs/main"))
        val save = File(tmp.root, "save/profile_0/persist.game.json")
        save.parentFile!!.mkdirs()
        save.writeText("existing campaign")
        val options = File(tmp.root, "save/persist.options.json")
        options.writeText("schinese")
        FeaturePatch.apply(tmp.root, false)
        val panel = file.readBytes()
        val legacy = panel.clone()
        hex("288a5890084943b908010035a800805268aa1bb9e00313aa8516009417000014").copyInto(legacy, 0x94912c)
        file.writeBytes(withCodeHash(legacy))
        assertTrue(FeaturePatch.supportsBattle(tmp.root))
        val normalized = legacy.clone()
        assertTrue(FeaturePatch.restoreCurrentImage(normalized))
        assertArrayEquals(source.readBytes(), normalized)
        assertTrue(FeaturePatch.apply(tmp.root, true))
        val fixed = file.readBytes()
        assertArrayEquals(panel.copyOfRange(0x94912c, 0x949160), fixed.copyOfRange(0x94912c, 0x949160))
        assertEquals(0xc9.toByte(), fixed[0x949160])
        assertTrue(FeaturePatch.apply(tmp.root, false))
        assertArrayEquals(panel, file.readBytes())
        file.writeBytes(legacy)
        assertTrue(FeaturePatch.apply(tmp.root, false))
        assertArrayEquals(panel, file.readBytes())
        assertEquals("existing campaign", save.readText())
        assertEquals("schinese", options.readText())
    }

    @Test fun halfInstalledSkipIsRejectedEvenWithMatchingCodeHash() {
        val source = System.getenv("DD_TEST_MAIN")?.let(::File)
        assumeTrue(source?.isFile == true)
        val file = source!!.copyTo(File(tmp.root, "exefs/main"))
        FeaturePatch.apply(tmp.root, true)
        val broken = file.readBytes()
        source.readBytes().copyInto(broken, 0x94f52c, 0x94f52c, 0x94f53c)
        file.writeBytes(withCodeHash(broken))
        assertFalse(FeaturePatch.supportsBattle(tmp.root))
        assertFalse(FeaturePatch.restoreCurrentImage(broken))
        assertThrows(IOException::class.java) { FeaturePatch.apply(tmp.root, true) }
        assertThrows(IOException::class.java) { FeaturePatch.detach(tmp.root) }
        assertArrayEquals(broken, file.readBytes())
    }

    @Test fun unknownEntryIsNeverOverwritten() {
        val source = System.getenv("DD_TEST_MAIN")?.let(::File)
        assumeTrue(source?.isFile == true)
        val file = source!!.copyTo(File(tmp.root, "exefs/main"))
        val changed = file.readBytes()
        changed[0x94912c] = changed[0x94912c].inc()
        file.writeBytes(changed)
        assertThrows(IOException::class.java) { FeaturePatch.apply(tmp.root, true) }
        assertThrows(IOException::class.java) { FeaturePatch.detach(tmp.root) }
        assertArrayEquals(changed, file.readBytes())
    }

    // 不依赖游戏原始文件：用同尺寸合成引擎核对功能层与开屏补丁的独立切换、迁移和只读还原。
    @Test fun syntheticEngineTooglesFeaturesAndIntroWithoutLosingBytes() {
        val file = File(tmp.root, "exefs/main")
        val original = ByteArray(18_524_796)
        hex("e86e5890088d43f908514839880b0037").copyInto(original, 0xCB1AF8)
        hex("0820201e34008052740200b901010054e8e296d2281aa7f2088108aa68ca00f9e8e29652281aa772689a01b9")
            .copyInto(original, 0xCF5A48)
        hex("1f090071618601bd000100541f050071c101005401102e1e0020211e0101005468008052040000140820201e"
            + "c1000054e8031f2a688201b904000014280080520200001448008052").copyInto(original, 0xCF4BFC)
        val intro = "e02c00f000602991212d00b021e41891032d009063c40991026b805258aafd97" + "288a5890084943b91f050071800100541f090071"
        hex(intro + "c0000054").copyInto(original, 0x94912C)
        hex("8800805269e25bb9ea7f60b268d21bb9").copyInto(original, 0x94F52C)
        withCodeHash(original)
        file.parentFile!!.mkdirs()
        file.writeBytes(original)
        val baseline = original.clone()

        assertTrue(FeaturePatch.apply(tmp.root, false))
        val featuresOnly = file.readBytes()
        assertArrayEquals(baseline.copyOfRange(0x94912C, 0x94F53C), featuresOnly.copyOfRange(0x94912C, 0x94F53C))
        assertFalse(FeaturePatch.apply(tmp.root))
        assertFalse(FeaturePatch.apply(tmp.root, false))
        assertTrue(FeaturePatch.apply(tmp.root, true))
        val direct = file.readBytes()
        assertArrayEquals(hex(intro + "c9000054"), direct.copyOfRange(0x94912C, 0x94912C + hex(intro + "c9000054").size))
        assertArrayEquals(hex("a800805268aa1bb968d21bb9f4000014"), direct.copyOfRange(0x94F52C, 0x94F53C))
        assertFalse(FeaturePatch.apply(tmp.root, true))
        val restored = direct.clone()
        assertTrue(FeaturePatch.restoreCurrentImage(restored))
        assertArrayEquals(baseline, restored)
        assertArrayEquals(direct, file.readBytes())

        // 关掉开屏仅卸下可选补丁，仍保留上游功能层；再开应回到同一份成品。
        assertTrue(FeaturePatch.apply(tmp.root, false))
        assertArrayEquals(featuresOnly, file.readBytes())
        assertTrue(FeaturePatch.apply(tmp.root, true))
        assertArrayEquals(direct, file.readBytes())
        assertTrue(FeaturePatch.detach(tmp.root))
        assertArrayEquals(baseline, file.readBytes())

        // 旧直达版带着功能层也能只读还原，并分别迁移到新的直达状态或功能层单独状态。
        val legacy = featuresOnly.clone()
        hex("288a5890084943b908010035a800805268aa1bb9e00313aa8516009417000014"
            + "288a5890084943b91f050071800100541f090071" + "c0000054").copyInto(legacy, 0x94912C)
        withCodeHash(legacy)
        val normalized = legacy.clone()
        assertTrue(FeaturePatch.restoreCurrentImage(normalized))
        assertArrayEquals(baseline, normalized)
        file.writeBytes(legacy)
        assertTrue(FeaturePatch.apply(tmp.root, true))
        assertArrayEquals(direct, file.readBytes())
        file.writeBytes(legacy)
        assertTrue(FeaturePatch.apply(tmp.root, false))
        assertArrayEquals(featuresOnly, file.readBytes())

        // 入口和读档状态不成对，即使代码摘要自洽也拒绝改动和还原。
        val broken = direct.clone()
        baseline.copyInto(broken, 0x94F52C, 0x94F52C, 0x94F53C)
        withCodeHash(broken)
        file.writeBytes(broken)
        assertFalse(FeaturePatch.restoreCurrentImage(broken.clone()))
        assertThrows(IOException::class.java) { FeaturePatch.apply(tmp.root, true) }
        assertThrows(IOException::class.java) { FeaturePatch.detach(tmp.root) }
        assertArrayEquals(broken, file.readBytes())
    }
}
