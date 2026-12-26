package moe.ddlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class BuildInfoTest {
    @Test fun versionAndStorageMatchThePackage() {
        assertEquals("2.2.1", BuildConfig.VERSION_NAME)
        assertEquals(BuildConfig.APPLICATION_ID, Game.PKG)
        val version = AppViewModel.LAUNCHER_VERSION
        val upstream = BuildConfig.BUILD_URL.startsWith("https://github.com/charlotte114/DarkestLauncher/")
        assertEquals(BuildConfig.BUILD_URL.isEmpty() || (upstream && !BuildConfig.IS_PREVIEW), BuildConfig.UPSTREAM_UPDATES)
        if (BuildConfig.IS_PREVIEW) {
            assertEquals("com.darkestdungeon.launcher.ci", Game.PKG)
            assertEquals("DarkestSaves-CI", Game.saveBackups)
            assertEquals("DarkestMods-CI", Game.modBackups)
            assertTrue(version.endsWith("-ci.${BuildConfig.BUILD_RUN}"))
            assertEquals(BuildConfig.VERSION_CODE.toString(), BuildConfig.BUILD_RUN.substringBefore('.'))
        } else {
            assertEquals("com.darkestdungeon.launcher", Game.PKG)
            assertEquals("DarkestSaves", Game.saveBackups)
            assertEquals("DarkestMods", Game.modBackups)
            val parts = version.split('.').map(String::toInt)
            assertEquals(parts[0] * 1_000_000 + parts[1] * 1_000 + parts.getOrElse(2) { 0 }, BuildConfig.VERSION_CODE)
            assertTrue(BuildConfig.VERSION_CODE > 202201)
            assertTrue(LauncherUpdate.isNewer("${parts[0]}.${parts[1] + 1}", version))
        }
    }

    @Test fun ciMetadataIsCompleteOrAbsentForLocalBuilds() {
        if (BuildConfig.BUILD_RUN.isEmpty()) {
            assertTrue(BuildConfig.BUILD_COMMIT.isEmpty() && BuildConfig.BUILD_TIME_UTC.isEmpty())
            assertTrue(BuildConfig.BUILD_URL.isEmpty() && !BuildConfig.IS_PREVIEW)
        } else {
            assertTrue(BuildConfig.BUILD_RUN.matches(Regex("""\d+\.\d+""")))
            assertTrue(BuildConfig.BUILD_COMMIT.matches(Regex("[0-9a-f]{10}")))
            assertTrue(BuildConfig.BUILD_URL.matches(Regex("""https://github\.com/[^/]+/[^/]+/actions/runs/\d+""")))
            LocalDateTime.parse(BuildConfig.BUILD_TIME_UTC, DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"))
        }
    }
}
