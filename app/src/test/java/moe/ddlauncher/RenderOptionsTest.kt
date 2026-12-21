package moe.ddlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderOptionsTest {
    @Test fun defaultsAndNativeResolutionBypassUpscaling() {
        assertFalse(RenderOptions().enabled)
        assertNull(RenderOptions().plan(1760, 792, 2400, 1080))
        val sr = RenderOptions(sr = Upscaling.EASU)
        assertNull(sr.plan(1920, 1080, 1920, 1080))
        assertNull(sr.plan(2560, 1440, 1920, 1080))
        assertNull(sr.plan(0, 0, 1920, 1080))
        assertNull(sr.plan(1920, 1080, 2400, 1080))
    }

    @Test fun normalModeOnlyUpscalesInsideTheLetterbox() {
        assertEquals(RenderPlan(1280, 720, 1920, 1080, AntiAliasing.OFF, Upscaling.EASU),
            RenderOptions.preview(2400, 1080, false, "1280x720"))
        assertNull(RenderOptions.preview(2400, 1080, false, "1920x1080"))
        assertNull(RenderOptions.preview(2400, 1080, false, "2400x1080"))
        assertNull(RenderOptions.preview(2400, 1080, false, null))
        assertEquals(RenderPlan(1280, 720, 1600, 900, AntiAliasing.OFF, Upscaling.EASU),
            RenderOptions.preview(1600, 1200, false, "1280x720"))
    }

    @Test fun widescreenUsesTheActualLayerAndNotTheSaveOrLogicalCanvas() {
        assertEquals(RenderPlan(1760, 792, 2400, 1080, AntiAliasing.OFF, Upscaling.EASU),
            RenderOptions.preview(2400, 1080, true, "1920x1080"))
        assertEquals(RenderPlan(1780, 800, 2670, 1200, AntiAliasing.OFF, Upscaling.EASU),
            RenderOptions.preview(2670, 1200, true, "1280x720"))
        for ((w, h) in listOf(1921 to 1080, 2160 to 1080, 2340 to 1080, 2592 to 1080, 3200 to 1440)) {
            val layer = WideGeometry(w, h)
            val both = RenderOptions(AntiAliasing.FXAA, Upscaling.EASU).plan(layer.layerW, layer.layerH, w, h)!!
            assertEquals(RenderPlan(layer.layerW, layer.layerH, w, h, AntiAliasing.FXAA, Upscaling.EASU), both)
            assertTrue(both.intermediate)
        }
    }

    @Test fun allCombinationsPreserveTheLayerAndOnlyAllocateColorWhenNeeded() {
        for (aa in AntiAliasing.entries) for (sr in Upscaling.entries) {
            val options = RenderOptions.decode(aa.name, sr.name)
            val wide = options.plan(1760, 792, 2400, 1080)
            if (aa == AntiAliasing.OFF && sr == Upscaling.OFF) {
                assertNull(wide)
            } else {
                val expected = if (sr == Upscaling.OFF) RenderPlan(1760, 792, 1760, 792, aa, sr)
                    else RenderPlan(1760, 792, 2400, 1080, aa, sr)
                assertEquals(expected, wide)
                assertEquals(aa != AntiAliasing.OFF && sr != Upscaling.OFF, wide!!.intermediate)
            }
            val native = options.plan(1920, 1080, 1920, 1080)
            if (aa == AntiAliasing.OFF) assertNull(native)
            else assertEquals(RenderPlan(1920, 1080, 1920, 1080, aa, Upscaling.OFF), native)
        }
    }

    @Test fun fixedOutputMatchesTheMeasuredLayerForBothAlgorithms() {
        for (sr in listOf(Upscaling.SGSR, Upscaling.EASU)) {
            val options = RenderOptions(AntiAliasing.SMAA, sr)
            assertEquals(RenderPlan(1760, 792, 2400, 1080, AntiAliasing.SMAA, sr),
                options.forScreen(1760, 792, 2400, 1080))
            assertEquals(RenderPlan(1280, 720, 1920, 1080, AntiAliasing.SMAA, sr),
                options.forScreen(1280, 720, 2400, 1080))
            assertEquals(RenderPlan(1920, 1080, 1920, 1080, AntiAliasing.SMAA, Upscaling.OFF),
                options.forScreen(1920, 1080, 2400, 1080))
            // 16:9 的奇数高度被取偶，不能误判为全屏。
            assertEquals(1920, options.forScreen(1296, 728, 2400, 1079)!!.outW)
        }
    }

    @Test fun unknownFiltersDoNotEnableOtherStages() {
        assertEquals(RenderOptions(), RenderOptions.decode(null, "unsupported"))
        assertEquals(RenderOptions(sr = Upscaling.SGSR), RenderOptions.decode("SMAA2", "SGSR"))
        assertEquals(RenderOptions(aa = AntiAliasing.SMAA), RenderOptions.decode("SMAA", "unknown"))
    }

    @Test fun frameClockKeepsThirtyAndDoesNotLimitHighRefreshToSixty() {
        for ((target, hz) in listOf(30 to 60, 30 to 120, 30 to 240, 60 to 120, 90 to 90, 120 to 120)) {
            val clock = RenderClock(target)
            val shown = (0 until hz * 2).filter { clock.due(it * 1_000_000_000L / hz) }
            assertEquals((0 until hz * 2 step (hz / target)).toList(), shown)
        }
    }

    @Test fun frameClockAcceptsJitterAndDiscardsMissedFrames() {
        val clock = RenderClock(30)
        assertTrue(clock.due(100_000_000L))
        assertFalse(clock.due(116_000_000L))
        assertTrue(clock.due(132_000_000L))
        assertTrue(clock.due(6_000_000_000L))
        assertFalse(clock.due(6_016_000_000L))
    }

    @Test fun savedQualityIsBackwardCompatibleAndDoesNotForceUpscaling() {
        assertEquals(4, RenderOptions.decode("FXAA", "EASU").aa.edgeTaps)
        assertEquals(AntiAliasing.SMAA, RenderOptions.decode("SMAA", "SGSR").aa)
        assertEquals(UpscaleLimit.X2, RenderOptions.decode(null, null, "X16").limit)
        assertFalse(RenderOptions.decode("OFF", "OFF", "X8").enabled)
        val aaOnly = RenderOptions.decode("FXAA_8", "SGSR", "X8").forScreen(1920, 1080, 2400, 1080)!!
        assertEquals(8, aaOnly.aa.edgeTaps)
        assertTrue(aaOnly.upscaleSteps().isEmpty())
        for (limit in UpscaleLimit.entries) {
            val wide = RenderOptions.preview(2400, 1080, true, null, limit)!!
            assertEquals(listOf(2400 to 1080), wide.upscaleSteps())
        }
    }

    @Test fun upscalingStopsAtTheLimitOrTheGameViewAndEachPassIsAtMostDouble() {
        for (sr in listOf(Upscaling.EASU, Upscaling.SGSR)) {
            val options = RenderOptions(AntiAliasing.SMAA_ULTRA, sr, UpscaleLimit.X8)
            val high = options.forScreen(640, 360, 6400, 2880)!!
            assertEquals(listOf(1280 to 720, 2560 to 1440, 5120 to 2880), high.upscaleSteps())
            val limited = options.copy(limit = UpscaleLimit.X4).forScreen(640, 360, 6400, 2880)!!
            assertEquals(listOf(1280 to 720, 2560 to 1440), limited.upscaleSteps())
            val normal = options.forScreen(640, 360, 2400, 1080)!!
            assertEquals(listOf(960 to 540, 1920 to 1080), normal.upscaleSteps())
            val wide = options.forScreen(1760, 792, 4001, 1801)!!
            assertEquals(listOf(2001 to 901, 4001 to 1801), wide.upscaleSteps())
        }
    }

    @Test fun scaleIsLimitedWithoutChangingTheInputAspect() {
        assertEquals(RenderPlan(1024, 576, 2048, 1152, AntiAliasing.OFF, Upscaling.EASU),
            RenderOptions.preview(3840, 2160, false, "1024x576"))
        assertEquals(RenderPlan(1760, 792, 3520, 1584, AntiAliasing.OFF, Upscaling.EASU),
            RenderOptions.preview(4000, 1800, true, "1920x1080"))
    }
}
