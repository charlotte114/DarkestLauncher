package moe.ddlauncher.battle

import org.junit.Assert.*
import org.junit.Test

class InteractionButtonTest {
    private val lead = BattleUnit(10, "Mordekaiser", 1, 1, 29, 56, true, false, 1111)
    private val second = lead.copy(guid = 11, rank = 2, x = 940)
    private val curio = RaidInteraction(0x39000, PropKind.CURIO)
    private val walk = ExploreSnapshot(listOf(lead, second), second.guid, false, true, 5, 1200, curio, null, 8)
    private fun place(state: RaidState) = InteractionButton.place(state, 2400f, 0, 0, 2400, 1080)

    @Test fun independentPreferencesRespectPreviousOptOutAndDoNotNeedSideMargins() {
        val defaults = RaidOptions(BattleLayout.resolve(null, null))
        assertTrue(defaults.interaction)
        assertFalse(RaidOptions(BattleLayout.resolve(null, false)).enabled)
        assertFalse(RaidOptions(BattleLayout.resolve("OFF", null)).enabled)
        val only = defaults.copy(layout = BattleLayout.OFF)
        assertTrue(only.enabled)
        assertTrue(only.fits(0, 0, 1080))
        assertFalse(only.copy(interaction = false).fits(240, 240, 1080))
        for (layout in BattleLayout.entries) {
            assertTrue(RaidOptions(layout, true).fits(0, 0, 1080))
            assertEquals(layout.wheel, RaidOptions(layout, false).fits(0, 0, 1080))
            assertEquals(layout != BattleLayout.OFF, RaidOptions(layout, false).fits(144, 144, 1080))
        }
    }

    @Test fun theLeaderAnchorsTheButtonButTheSelectedHeroInteracts() {
        val button = place(walk)!!
        assertEquals(PropKind.CURIO, button.kind)
        assertTrue(button.x > lead.x)
        assertEquals(button, place(walk.copy(selected = lead.guid)))
        val action = walk.command(BattleAction.Interact)!!
        assertEquals(second.guid, action.actor)
        assertEquals(curio.prop, action.prop)
        val door = curio.copy(kind = PropKind.DOOR, onLeft = true)
        val back = place(walk.copy(interaction = door))!!
        assertEquals(PropKind.DOOR, back.kind)
        assertTrue(back.x < lead.x)
        assertNull(walk.confirmed(walk.copy(interaction = door)))
        assertNull(walk.confirmed(walk.copy(interaction = curio.copy(prop = 0x39100))))
    }

    @Test fun theHitCircleTracksTheRealGameLayerIncludingBothLetterboxOffsets() {
        val normal = InteractionButton.place(walk, 1920f, 240, 0, 2160, 1080)!!
        val wide = place(walk)!!
        assertEquals(wide.x + 240, normal.x, .01f)
        val scaled = InteractionButton.place(walk, 1920f, 120, 70, 1080, 610)!!
        assertEquals(normal.x / 2, scaled.x, .01f)
        assertEquals(normal.y / 2 + 70, scaled.y, .01f)
        for (b in listOf(normal, scaled, wide)) {
            assertTrue(b.hit(b.x, b.y))
            assertTrue(b.hit(b.x, b.y + 78 * b.scale))
            assertFalse(b.hit(b.x + 65 * b.scale, b.y + 65 * b.scale))
            assertFalse(b.hit(b.x, b.y + 86 * b.scale))
        }
    }

    @Test fun noInvisibleTargetDuringCombatCampingOrAnUnavailableInteraction() {
        for (state in listOf(RaidState.Outside, RaidState.Exploring, RaidState.Waiting,
            walk.copy(camp = CampState(MEAL_PHASE, 0, emptyList(), true)), walk.copy(moving = true),
            walk.copy(interaction = null), walk.copy(interaction = curio.copy(kind = PropKind.TRAP)),
            walk.copy(party = emptyList()), walk.copy(party = listOf(second)))) assertNull(place(state))
        for (x in listOf(0, -1, 2400, Int.MAX_VALUE)) assertNull(place(walk.copy(party = listOf(lead.copy(x = x)))))
        assertNull(InteractionButton.place(walk, Float.NaN, 0, 0, 100, 100))
        assertNull(InteractionButton.place(walk, 1920f, 0, 0, 0, 100))
        assertNull(InteractionButton.place(walk, 1920f, 0, 0, 100, 0))
    }
}
