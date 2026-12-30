package moe.ddlauncher.battle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleAttachPolicyTest {
    @Test fun retryBackoffNeverGivesUpAndCapsInterval() {
        assertEquals(100L, BattleAttachPolicy.retryDelayMs(0))
        assertEquals(200L, BattleAttachPolicy.retryDelayMs(1))
        assertEquals(400L, BattleAttachPolicy.retryDelayMs(2))
        assertEquals(800L, BattleAttachPolicy.retryDelayMs(3))
        assertEquals(1600L, BattleAttachPolicy.retryDelayMs(4))
        assertEquals(3000L, BattleAttachPolicy.retryDelayMs(5))
        // 原先第 8 次直接放弃；慢机或多 MOD 的启动可能远超 9 秒，必须一直重试到订阅关闭。
        assertEquals(3000L, BattleAttachPolicy.retryDelayMs(8))
        assertEquals(3000L, BattleAttachPolicy.retryDelayMs(1000))
        assertEquals(100L, BattleAttachPolicy.retryDelayMs(-1))
    }

    @Test fun retryLoggingIsThrottledWithoutHidingFirstAttempt() {
        assertTrue(BattleAttachPolicy.shouldLogRetry(0, null, 1000L))
        assertFalse(BattleAttachPolicy.shouldLogRetry(3, 1000L, 5000L))
        assertFalse(BattleAttachPolicy.shouldLogRetry(3, 1000L, 30_999L))
        assertTrue(BattleAttachPolicy.shouldLogRetry(3, 1000L, 31_000L))
        assertTrue(BattleAttachPolicy.shouldLogRetry(3, null, 2000L))
    }

    @Test fun intentExtrasOverrideSavedOptionsWhenPresent() {
        val saved = RaidOptions(BattleLayout.SIDEBAR, interaction = false)
        val merged = BattleAttachPolicy.resolveOptions(
            saved = saved,
            extraLayout = BattleLayout.WHEEL_LEFT.name, hasLayoutExtra = true,
            legacyEnabled = null, hasLegacyExtra = false,
            extraInteraction = true, hasInteractionExtra = true,
        )
        assertEquals(RaidOptions(BattleLayout.WHEEL_LEFT, interaction = true), merged)
    }

    @Test fun missingIntentExtrasFallBackToSavedPreferences() {
        val saved = RaidOptions(BattleLayout.SIDEBAR, interaction = false)
        val merged = BattleAttachPolicy.resolveOptions(
            saved = saved,
            extraLayout = null, hasLayoutExtra = false,
            legacyEnabled = null, hasLegacyExtra = false,
            extraInteraction = false, hasInteractionExtra = false,
        )
        assertEquals(saved, merged)
    }

    @Test fun legacyExtraAndPartialExtrasKeepLegacySemantics() {
        val saved = RaidOptions(BattleLayout.WHEEL_LEFT, interaction = false)
        val legacyOn = BattleAttachPolicy.resolveOptions(
            saved = saved,
            extraLayout = null, hasLayoutExtra = false,
            legacyEnabled = true, hasLegacyExtra = true,
            extraInteraction = false, hasInteractionExtra = false,
        )
        assertEquals(RaidOptions(BattleLayout.SIDEBAR, interaction = true), legacyOn)

        val explicitOff = BattleAttachPolicy.resolveOptions(
            saved = RaidOptions(BattleLayout.SIDEBAR, interaction = true),
            extraLayout = BattleLayout.OFF.name, hasLayoutExtra = true,
            legacyEnabled = null, hasLegacyExtra = false,
            extraInteraction = false, hasInteractionExtra = false,
        )
        assertEquals(RaidOptions(BattleLayout.OFF, interaction = false), explicitOff)
    }
}
