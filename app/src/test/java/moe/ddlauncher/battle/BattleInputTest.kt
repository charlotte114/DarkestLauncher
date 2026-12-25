package moe.ddlauncher.battle

import org.junit.Assert.*
import org.junit.Test

class BattleInputTest {
    private val hero = BattleUnit(10, "vestal", 4, 1, 12, 25, false, false, 270)
    private val monster = BattleUnit(20, "giant_A", 1, 2, 5, 9, true, false, 1240)
    private val rear = monster.copy(guid = 21, rank = 3, x = 1530)
    private val model = BattleSnapshot(hero, List(4) { BattleSkill("slot$it", "icon$it", it != 2) },
        1, listOf(monster, rear), true, true, false, false, 2, 3, 17)

    @Test fun panelsPersistAcrossExplorationEnemyTurnsAndActorChangesWithoutStaleInput() {
        val panels = RaidPanels()
        assertFalse(panels.visible)
        panels.show(RaidState.Exploring)
        assertTrue(panels.visible)
        assertNull(panels.input)
        panels.show(RaidState.Waiting)
        assertTrue(panels.visible)
        assertNull(panels.content)
        panels.show(model)
        assertSame(model, panels.input)
        assertNull(model.footerAction(false, 0f))
        repeat(3) {
            panels.show(RaidState.Waiting)
            assertTrue(panels.visible)
            assertNull(panels.input)
            val gray = panels.content!!
            assertEquals(hero, gray.actor)
            assertEquals(model.skills.map { it.id }, gray.skills.map { it.id })
            assertEquals(model.targets.map { it.guid }, gray.targets.map { it.guid })
            assertFalse(gray.moveEnabled || gray.passEnabled)
            assertNull(gray.footerAction(false, 0f))
            assertFalse(gray.skills.any { it.enabled } || gray.targets.any { it.enabled })
            assertNull(gray.tap(BattleAction.Target(20)))
            assertNull(gray.tap(BattleAction.Skill(1)))
        }
        val next = model.copy(actor = hero.copy(guid = 99), version = 18, selected = -1)
        panels.show(next)
        assertTrue(panels.visible)
        assertSame(next, panels.input)
        assertNull(next.footerAction(false, 0f))
        assertNull(next.rowAction(false, 0f, 0f))
        panels.show(next.copy(targets = emptyList()))
        assertTrue(panels.visible)
        panels.show(RaidState.Exploring)
        assertTrue(panels.visible)
        assertNull(panels.content)
        panels.show(RaidState.Waiting)
        assertNull(panels.content) // 第二场战斗不能沿用第一场的内容
        panels.show(model)
        panels.show(RaidState.Outside)
        assertFalse(panels.visible)
        assertNull(panels.content)
        assertNull(panels.input)
    }

    @Test fun exploringUsesGuidsAndFreshProjectionAndNeverSendsATorchTouch() {
        val first = hero.copy(rank = 1, enabled = true, x = 930)
        val second = hero.copy(guid = 11, rank = 2, enabled = true, x = 780)
        val prop = RaidInteraction(0x39000, PropKind.CURIO, BattleTap(1080, 420))
        val lit = TorchState(94, true)
        val walk = ExploreSnapshot(listOf(first, second), first.guid, false, true, 4, 1200, prop, lit, 1)
        assertNull(walk.rowAction(true, .5f, 0f))
        assertEquals(BattleAction.Hero(11), walk.rowAction(true, 1.5f, 3f))
        assertNull(walk.rowAction(false, 1.5f, 0f))
        assertEquals(BattleAction.Move, walk.footerAction(true, 40f))
        assertEquals(BattleAction.Torch, walk.footerAction(false, 0f))
        assertNull(walk.tap(BattleAction.Torch))
        assertNull(model.copy(torch = lit).tap(BattleAction.Torch))
        assertNull(walk.copy(torch = TorchState(0, false)).footerAction(false, 0f))
        assertNull(walk.copy(moving = true).tap(BattleAction.Interact))
        val fresh = walk.copy(party = listOf(first, second.copy(x = 742)), interaction = prop.copy(tap = BattleTap(1050, 425)))
        assertEquals(BattleTap(742, 530), walk.confirmed(fresh)?.tap(BattleAction.Hero(11)))
        assertEquals(BattleTap(1050, 425), walk.confirmed(fresh)?.tap(BattleAction.Interact))
        assertNull(walk.confirmed(fresh.copy(interaction = prop.copy(prop = 0x3a000))))
        assertNull(walk.confirmed(fresh.copy(interaction = prop.copy(tap = BattleTap(1039, 420)))))
        assertNull(walk.confirmed(fresh.copy(interaction = null)))
        assertNull(walk.confirmed(fresh.copy(selected = 11)))
        assertNull(walk.confirmed(fresh.copy(area = 1201)))
        assertNull(walk.confirmed(fresh.copy(version = 2)))
        assertNull(walk.confirmed(model))
        assertNull(walk.confirmed(RaidState.Waiting))
    }

    @Test fun onlySelectionShowsTargetsAndRightFooterCannotConfuseCancelWithTorch() {
        val panels = RaidPanels()
        val lit = TorchState(94, true)
        val ready = model.copy(selected = -1, targets = emptyList(), torch = lit)
        panels.show(ready)
        assertTrue(panels.showingDetails)
        assertNull(ready.footerAction(false, -55f))
        assertEquals(BattleAction.Torch, ready.footerAction(false, 55f))
        assertNull(ready.rowAction(false, 1f, 0f))
        val aiming = model.copy(canCancel = true, torch = lit)
        panels.show(aiming)
        assertFalse(panels.showingDetails)
        assertEquals(BattleAction.Cancel, aiming.footerAction(false, -55f))
        assertNull(aiming.footerAction(false, 0f))
        assertEquals(BattleAction.Torch, aiming.footerAction(false, 55f))
        assertEquals(BattleTap(631, 790), aiming.tap(BattleAction.Cancel))
        assertEquals(BattleTap(859, 790), aiming.copy(selected = 4).tap(BattleAction.Cancel))
        assertNull(aiming.copy(selected = 5).tap(BattleAction.Cancel))
        assertNull(aiming.copy(selected = 2).tap(BattleAction.Cancel))
        assertNull(aiming.copy(selected = 7, skills = model.skills + model.skills).tap(BattleAction.Cancel))
        assertNull(aiming.confirmed(ready))
        panels.show(RaidState.Waiting)
        assertFalse(panels.showingDetails)
        assertNull(panels.content!!.tap(BattleAction.Cancel))
        panels.show(ready)
        assertTrue(panels.showingDetails)
        val walk = ExploreSnapshot(listOf(hero), hero.guid, true, false, 4, 1200, null, lit, 2)
        panels.show(walk)
        assertTrue(panels.showingDetails)
        assertEquals(BattleAction.Torch, walk.footerAction(false, -55f))
        assertNull(walk.tap(BattleAction.Cancel))
    }

    @Test fun usesNativeSlotNotVisibleRowAndNeverGuessesObscuredButtons() {
        assertEquals(BattleTap(631, 790), model.tap(BattleAction.Skill(1)))
        assertNull(model.tap(BattleAction.Skill(2)))
        assertNull(model.tap(BattleAction.Skill(-1)))
        assertEquals(BattleTap(859, 790), model.tap(BattleAction.Move))
        assertEquals(BattleTap(910, 790), model.tap(BattleAction.Pass))
        val expanded = model.copy(skills = model.skills + model.skills)
        assertEquals(BattleTap(859, 790), expanded.tap(BattleAction.Skill(4)))
        assertNull(expanded.tap(BattleAction.Skill(7)))
        assertNull(expanded.tap(BattleAction.Pass))
        assertNull(expanded.tap(BattleAction.Move))
        assertNull(model.tap(BattleAction.Interact))
    }

    @Test fun scrollSnapsAndNativeSelectionTracksTheActualFifthAndSeventhButtons() {
        val full = model.copy(skills = List(7) { BattleSkill("id$it", "icon", true) }, selected = -1)
        assertEquals(3, full.maxScroll)
        assertEquals(1f, snapRow(0f, .32f))
        assertEquals(2f, snapRow(3f, 2.65f))
        assertEquals(0f, snapRow(0f, .18f))
        val fifth = full.copy(selected = 4)
        val seventh = full.copy(selected = 6)
        assertEquals(1f, fifth.scrollAfter(full, 0f))
        assertEquals(3f, seventh.scrollAfter(fifth, 1f))
        assertEquals(BattleAction.Skill(4), full.rowAction(true, 3.5f, 1f))
        assertEquals(BattleAction.Skill(6), full.rowAction(true, 3.5f, 3f))
        assertEquals(0f, model.scrollAfter(seventh, 3f))
        assertEquals(0f, full.copy(actor = hero.copy(guid = 77)).scrollAfter(full, 3f))
        assertNull(model.rowAction(true, 2.5f, 0f))
        assertNull(full.rowAction(true, 4f, 3f))
    }

    @Test fun everyOccupiedRowResolvesToTheSameUnitAndIgnoresSkillScroll() {
        assertEquals(BattleAction.Target(20), model.rowAction(false, .25f, 3f))
        assertEquals(BattleAction.Target(20), model.rowAction(false, 1.9f, 1f))
        assertEquals(BattleAction.Target(21), model.rowAction(false, 2f, 0f))
        assertNull(model.copy(targets = listOf(monster.copy(enabled = false))).rowAction(false, 1.9f, 0f))
        assertNull(model.copy(selected = 2).tap(BattleAction.Target(20)))
    }

    @Test fun aQuickTapOrStationaryHoldOnlyCommitsOnceAtRelease() {
        val hit = BattleAction.Target(monster.guid)
        val quick = MonsterPress(hit, 7)
        assertEquals(hit, quick.release())
        assertNull(quick.release())

        val aim = MonsterPress(hit, 7)
        var open = 0
        var dismissed = 0
        repeat(2) {
            aim.preview {
                ++open
                { dismissed++; Unit }
            }
        }
        assertEquals(1, open)
        // 多格怪物的两行是同一个目标，手指移动不应误取消。
        for (row in listOf(.1f, .9f, 1.4f, 1.99f)) aim.sample(7, model.rowAction(false, row, 0f))
        assertTrue(aim.previewing)
        assertEquals(0, dismissed)
        assertEquals(hit, aim.release())
        assertEquals(1, dismissed)
        assertFalse(aim.previewing)
        assertNull(aim.release())
        aim.cancel()
        assertEquals(1, dismissed)
    }

    @Test fun leavingTheOriginalMonsterNeverRetargetsOrRearmsEvenInTheSameMoveBatch() {
        val hit = BattleAction.Target(monster.guid)
        for (other in listOf(null, BattleAction.Target(rear.guid), BattleAction.Cancel, BattleAction.Torch, hit)) {
            val aim = MonsterPress(hit, 2)
            var closed = 0
            aim.preview { { closed++; Unit } }
            aim.sample(if (other == hit) 3 else 2, other)
            aim.sample(2, hit)
            assertTrue(aim.cancelled)
            assertFalse(aim.previewing)
            aim.preview { error("不能滑回重选") }
            assertNull(aim.release())
            assertEquals(1, closed)
        }
        val dragged = MonsterPress(hit, 2)
        dragged.sample(2, null)
        dragged.preview { error("过期的长按任务") }
        assertNull(dragged.release())
    }

    @Test fun interruptedOrUnverifiedPreviewCannotDegradeToAnAttack() {
        val target = BattleAction.Target(monster.guid)
        val interrupted = MonsterPress(target, 0)
        var closed = false
        interrupted.preview { { closed = true } }
        interrupted.cancel()
        assertTrue(closed)
        assertNull(interrupted.release())
        val unavailable = MonsterPress(target, 0)
        unavailable.preview { null }
        assertNull(unavailable.release())
        val stale = MonsterPress(target, 0)
        val action = stale.release()!!
        for (fresh in listOf(model.copy(round = 3), model.copy(turn = 4), model.copy(selected = 0),
                model.copy(targets = listOf(monster.copy(corpse = true), rear)), RaidState.Waiting)) {
            assertNull(model.confirmed(fresh)?.tap(action))
        }
    }

    @Test fun requiresStableIdentityVersionAndTargetProjection() {
        assertTrue(model.matches(model.copy(actor = hero.copy(x = 313))))
        assertFalse(model.matches(null))
        assertFalse(model.matches(model.copy(version = 18)))
        assertFalse(model.matches(model.copy(actor = hero.copy(guid = 11))))
        assertFalse(model.matches(model.copy(selected = 2)))
        assertFalse(model.matches(model.copy(targets = listOf(monster, rear.copy(x = 1430)))))
        assertFalse(model.matches(model.copy(targets = listOf(monster, rear.copy(corpse = true)))))
    }

    @Test fun targetsByGuidAndRefusesDuplicateDisabledOrUnstablePositions() {
        val action = BattleAction.Target(21)
        assertEquals(BattleTap(1530, 530), model.tap(action))
        assertNull(model.copy(selected = -1).tap(action))
        assertNull(model.copy(targets = listOf(monster, rear.copy(enabled = false))).tap(action))
        assertNull(model.copy(targets = listOf(rear.copy(x = 0))).tap(action))
        assertNull(model.copy(targets = listOf(rear, monster)).tap(action))
        assertNull(model.copy(targets = listOf(monster, rear.copy(x = 1250))).tap(action))
        assertNull(model.copy(targets = listOf(monster.copy(guid = 21), rear)).tap(action))
        val friend = hero.copy(guid = 22, enabled = true, rank = 3, x = 447)
        val move = model.copy(selected = 4, targets = listOf(friend, hero), friendly = true)
        assertEquals(BattleTap(447, 530), move.tap(BattleAction.Target(22)))
        assertNull(move.tap(BattleAction.Target(10)))
    }
}
