package moe.ddlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModVisibilityTest {
    private fun mod(root: File, name: String, enabled: Boolean = true): File {
        val dir = File(root, name)
        dir.mkdirs()
        File(dir, if (enabled) "project.xml" else "project.xml.off")
            .writeText("<project><Title>$name</Title></project>")
        return dir
    }

    @Test
    fun hiddenDisabledModKeepsLogicalNameAndRestores() {
        val root = Files.createTempDirectory("dd-mods-test").toFile()
        try {
            Game.alternateModsDir = root
            val active = mod(root, "Enabled")
            val disabled = mod(root, "Disabled")
            val repo = ModRepo()
            assertTrue(repo.setEnabled(disabledInfo(disabled, true), false))
            val hidden = File(root, ModRepo.DISABLED_PREFIX + "Disabled")
            assertFalse(disabled.exists())
            assertFalse(File(hidden, "project.xml").exists())
            assertTrue(File(hidden, "project.xml.off").isFile)
            assertTrue(active.isDirectory)

            val info = repo.scan().single { it.id == "Disabled" }
            assertEquals(hidden, info.dir)
            assertEquals("Disabled", info.titleKey)
            assertFalse(info.enabled)

            assertTrue(repo.setEnabled(info, true))
            assertTrue(File(disabled, "project.xml").isFile)
            assertFalse(hidden.exists())
            assertEquals("Disabled", repo.scan().single { it.id == "Disabled" }.id)
            assertTrue(repo.setEnabled(disabledInfo(disabled, true), true))
        } finally {
            Game.alternateModsDir = null
            root.deleteRecursively()
        }
    }

    @Test
    fun legacyOffOnlyIsHiddenBeforeLaunch() {
        val root = Files.createTempDirectory("dd-mods-test").toFile()
        try {
            Game.alternateModsDir = root
            val dir = mod(root, "Legacy", enabled = false)
            assertEquals(1, ModRepo().hideLegacyDisabled())
            assertFalse(dir.exists())
            assertTrue(File(root, ModRepo.DISABLED_PREFIX + "Legacy/project.xml.off").isFile)
            assertEquals(0, ModRepo().hideLegacyDisabled())
            val oldMissing = mod(root, "OldMissing", enabled = false)
            val info = ModRepo().scan().single { it.id == "OldMissing" }
            // 旧式 off-only 禁用目录可在没有隐藏前缀时直接打开。
            assertTrue(ModRepo().setEnabled(info, true))
            assertTrue(File(oldMissing, "project.xml").isFile)
            assertFalse(oldMissing.name.startsWith(ModRepo.DISABLED_PREFIX))
        } finally {
            Game.alternateModsDir = null
            root.deleteRecursively()
        }
    }

    @Test
    fun runtimeFilterSkipsLauncherHiddenDirectory() {
        val root = Files.createTempDirectory("dd-mods-test").toFile()
        try {
            Game.alternateModsDir = root
            val enabled = mod(root, "A")
            val disabled = mod(root, "B", enabled = false)
            ModRepo().setEnabled(disabledInfo(disabled, false), false)
            mod(root, ".port-nx-original")
            val visibleAsRuntime = root.listFiles().orEmpty().filter {
                it.isDirectory && !it.name.startsWith(".")
            }
            assertEquals(listOf(enabled), visibleAsRuntime)
            assertTrue(File(root, ModRepo.DISABLED_PREFIX + "B").isDirectory)
        } finally {
            Game.alternateModsDir = null
            root.deleteRecursively()
        }
    }

    @Test
    fun launchPreconvertUsesOnlyMissingSwitchMarks() {
        val root = Files.createTempDirectory("dd-mods-test").toFile()
        try {
            Game.alternateModsDir = root
            val converted = mod(root, "Converted")
            val fresh = mod(root, "Fresh")
            val disabled = mod(root, "Disabled")
            val repo = ModRepo()
            assertTrue(repo.setEnabled(repo.scan().single { it.id == "Disabled" }, false))

            val marks = File(root, ".port-switch").also { it.mkdirs() }
            File(marks, "Converted").writeText("done")

            val scanned = repo.scan()
            assertTrue(scanned.single { it.id == "Converted" }.prepared)
            assertFalse(scanned.single { it.id == "Fresh" }.prepared)
            assertFalse(scanned.single { it.id == "Disabled" }.prepared)
            assertEquals(listOf(fresh), ModPreconvert.pendingDirs(scanned))
            assertTrue(converted.isDirectory)
            assertTrue(scanned.single { it.id == "Disabled" }.dir.isDirectory)

            File(marks, "Fresh").writeText("done")
            assertTrue(ModPreconvert.pendingDirs(repo.scan()).isEmpty())
        } finally {
            Game.alternateModsDir = null
            root.deleteRecursively()
        }
    }

    private fun disabledInfo(dir: File, enabled: Boolean) =
        ModInfo(dir, dir.name, "", "", "", emptyList(), "", null, enabled, false, 0, 0, 0, emptyList())

    @Test
    fun hiddenDirectoryWithProjectXmlIsReportedDisabledAndSelfHealsAtLaunch() {
        val root = Files.createTempDirectory("dd-mods-hidden-on").toFile()
        try {
            Game.alternateModsDir = root
            // 异常残留状态：目录带隐藏前缀，但里面已经有 project.xml（不是 .off）
            val hidden = File(root, ModRepo.DISABLED_PREFIX + "XMod").apply { mkdirs() }
            File(hidden, "project.xml").writeText("<project><Title>XMod</Title></project>")

            val repo = ModRepo()
            val before = repo.scan().single()
            assertEquals("XMod", before.id)
            assertFalse(before.enabled)

            // 与 launchGame 目录对齐循环一致的条件：现在会触发 setEnabled(true) 并真正恢复非隐藏目录
            val want = true
            if (before.enabled != want) assertTrue(repo.setEnabled(before, want))

            assertFalse(hidden.exists())
            assertTrue(File(root, "XMod/project.xml").isFile)
            val after = repo.scan().single()
            assertTrue(after.enabled)
            assertFalse(after.dir.name.startsWith("."))
        } finally {
            Game.alternateModsDir = null
            root.deleteRecursively()
        }
    }

    @Test
    fun enableFailureRollsBackDirectoryNameSoHiddenStateIsNotCorrupted() {
        val root = Files.createTempDirectory("dd-mods-rollback").toFile()
        try {
            Game.alternateModsDir = root
            val hidden = File(root, ModRepo.DISABLED_PREFIX + "Roll").apply { mkdirs() }
            File(hidden, "project.xml.off").writeText("<project><Title>Roll</Title></project>")
            // 占位非空目录让 project.xml.off -> project.xml 的 rename 在 POSIX 下失败
            val blocker = File(hidden, "project.xml").apply { mkdir() }
            File(blocker, "keep").writeText("block")

            val repo = ModRepo()
            val info = repo.scan().single { it.id == "Roll" }
            assertFalse(info.enabled)
            assertFalse(repo.setEnabled(info, true))

            // 回滚必须把 visible 目录改回 .darkest-disabled-Roll，不能留下改名半成品
            assertTrue(hidden.isDirectory)
            assertFalse(File(root, "Roll").exists())
            assertTrue(File(hidden, "project.xml.off").isFile)
            assertTrue(File(hidden, "project.xml/keep").isFile)
            assertEquals(false, repo.scan().single { it.id == "Roll" }.enabled)
        } finally {
            Game.alternateModsDir = null
            root.deleteRecursively()
        }
    }
}
