package moe.ddlauncher.battle

import org.junit.Assert.*
import org.junit.Test

class RaidCommandTest {
    private val hero = BattleUnit(7, "hero", 1, 1, 10, 20, true, false, 900)
    private val other = hero.copy(guid = 9, rank = 2, x = 730)
    private val enemy = hero.copy(guid = 12, size = 2, x = 1220)
    private val raid = ExploreSnapshot(listOf(hero, other), hero.guid, false, true, 5, 0x12000,
        RaidInteraction(0x13000, PropKind.TRAP), TorchState(64, true), 14, mode = 172)
    private val battle = BattleSnapshot(hero, List(5) { BattleSkill("s$it", "i$it", true, 40 + it) },
        4, listOf(enemy), true, true, false, false, 2, 3, 11, canCancel = true, mode = -73, party = listOf(7, 9))

    @Test fun commandsKeepSlotKeyAndPartyIndependentOfScreenCoordinates() {
        val target = battle.command(BattleAction.Target(12))!!
        assertEquals(RaidCommand(RaidOperation.ENEMY, 7, listOf(7, 9), 4, 4, 5, 12, 1, 44, -73, 2, 3), target)
        assertEquals(target, battle.copy(targets = listOf(enemy.copy(x = -10))).command(BattleAction.Target(12)))
        val corpse = battle.copy(targets = listOf(enemy.copy(monsterClass = 0x90000, corpse = true)))
        assertNull(battle.confirmed(corpse))
        assertEquals(0x90000L, corpse.command(BattleAction.Target(12))!!.monsterClass)
        assertEquals(40, battle.command(BattleAction.Skill(0))!!.key)
        assertEquals(5, battle.command(BattleAction.Move)!!.slot)
        assertEquals(RaidOperation.PASS, battle.command(BattleAction.Pass)!!.operation)
        assertEquals(RaidOperation.CANCEL, battle.command(BattleAction.Cancel)!!.operation)
        val ally = battle.copy(friendly = true, targets = listOf(hero, other))
        assertEquals(RaidOperation.ALLY, ally.command(BattleAction.Target(7))!!.operation)
        assertEquals(RaidOperation.ALLY, ally.command(BattleAction.Target(9))!!.operation)
        assertEquals(RaidOperation.SWAP, ally.copy(selected = 5).command(BattleAction.Target(9))!!.operation)
        assertNull(ally.command(BattleAction.Target(12)))
        assertNull(battle.confirmed(battle.copy(party = listOf(9, 7))))
        assertNull(battle.confirmed(battle.copy(mode = 33)))
    }

    @Test fun interactionAndReorderingNeverShareAnOperation() {
        val prop = raid.command(BattleAction.Interact)!!
        assertEquals(RaidOperation.INTERACT, prop.operation)
        assertEquals(2, prop.slot)
        assertEquals(0x13000L, prop.prop)
        assertEquals(0x12000L, prop.area)
        val pick = raid.command(BattleAction.Hero(9))!!
        assertEquals(RaidOperation.HERO, pick.operation)
        assertEquals(0L, pick.prop)
        val moving = raid.copy(moving = true)
        assertNull(moving.command(BattleAction.Interact))
        assertEquals(pick.copy(operation = RaidOperation.SWAP, selected = 5, slot = 5), moving.command(BattleAction.Hero(9)))
    }

    @Test fun mealNeedsTwoReleasesOnOneLiveOptionAndConsumesThePairOnce() {
        val meal = CampState(3, 12, listOf(5, 18), ready = true, food = 12,
            meals = listOf(0, 2, 4, 8).map { CampMeal(it, true) })
        val s = raid.copy(camp = meal, interaction = null)
        val gate = MealConfirmation(300)
        val feast = BattleAction.Meal(3)
        assertFalse(gate.confirm(s, feast, 1))
        assertFalse(gate.confirm(s, BattleAction.Meal(2), 120))
        assertFalse(gate.confirm(s, feast, 230))
        assertFalse(gate.confirm(s, feast, 531))
        assertTrue(gate.confirm(s, feast, 810))
        assertFalse(gate.confirm(s, feast, 920))
        gate.clear()
        assertFalse(gate.confirm(s, feast, 1020))
        assertFalse(gate.confirm(s.copy(version = 15), feast, 1130))
        assertFalse(gate.confirm(s.copy(camp = meal.copy(food = 7)), feast, 1230))
        assertFalse(gate.confirm(s, feast, 1360))
        assertEquals(8, s.command(feast)!!.amount)
        assertEquals(12, s.command(feast)!!.food)
        assertNull(s.command(BattleAction.Interact))
    }

    @Test fun campCancelAndTargetAreBoundToTheActualSelectedSkill() {
        val s = raid.copy(camp = CampState(6, 9, listOf(5, 18), ready = true, selected = 0,
            skills = listOf(CampSkill("chant", 3, true, true, 57))))
        val cancel = s.command(BattleAction.CampCancel)!!
        assertEquals(RaidOperation.CAMP_CANCEL, cancel.operation)
        assertEquals(0, cancel.slot)
        assertEquals(57, cancel.key)
        assertEquals(1, cancel.mode)
        assertEquals(cancel.copy(operation = RaidOperation.CAMP_HERO, target = 9, rank = 2), s.command(BattleAction.Hero(9)))
        assertNull(s.command(BattleAction.Hero(7)))
        assertNull(s.command(BattleAction.Rest))
    }
}
