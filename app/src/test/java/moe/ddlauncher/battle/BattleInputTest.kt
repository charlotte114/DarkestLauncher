package moe.ddlauncher.battle

import org.junit.Assert.*
import org.junit.Test

class BattleInputTest {
    private val hero = BattleUnit(10, "vestal", 4, 1, 12, 25, false, false, 270)
    private val monster = BattleUnit(20, "giant_A", 1, 2, 5, 9, true, false, 1240)
    private val rear = monster.copy(guid = 21, rank = 3, x = 1530)
    private val model = BattleSnapshot(hero, List(4) { BattleSkill("slot$it", "icon$it", it != 2) },
        1, listOf(monster, rear), true, true, false, false, 2, 3, 17)

    @Test fun historicalMotionUsesItsTimestampEvenIfLongPressCallbackRanFirst() {
        val first = BattleAction.Target(20)
        val last = BattleAction.Target(21)
        var dismissed = 0
        val early = MonsterPress(model, first, 1) { _, _ -> { dismissed++; Unit } }
        early.hold()
        early.sample(1, last, true, true, afterHold = false)
        early.sample(1, first, true, true, afterHold = true)
        assertNull(early.release())
        assertEquals(1, dismissed)
        val late = MonsterPress(model, first, 1) { _, _ -> { dismissed++; Unit } }
        late.sample(1, last, true, true, afterHold = true)
        assertEquals(last, late.release())
        assertEquals(3, dismissed)
    }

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
            assertFalse(gray.allows(BattleAction.Target(20)))
            assertFalse(gray.allows(BattleAction.Skill(1)))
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

    @Test fun explorationChecksGuidsAndContextButIgnoresCameraMotion() {
        val first = hero.copy(rank = 1, enabled = true, x = 930)
        val second = hero.copy(guid = 11, rank = 2, enabled = true, x = 780)
        val prop = RaidInteraction(0x39000, PropKind.CURIO)
        val lit = TorchState(94, true)
        val walk = ExploreSnapshot(listOf(first, second), first.guid, false, true, 4, 1200, prop, lit, 1)
        assertNull(walk.rowAction(true, .5f, 0f))
        assertEquals(BattleAction.Hero(11), walk.rowAction(true, 1.5f, 3f))
        assertNull(walk.rowAction(false, 1.5f, 0f))
        assertEquals(BattleAction.Move, walk.footerAction(true, 40f))
        assertEquals(BattleAction.Torch, walk.footerAction(false, 0f))
        assertTrue(walk.allows(BattleAction.Torch))
        assertTrue(model.copy(torch = lit).allows(BattleAction.Torch))
        assertFalse(model.allows(BattleAction.Torch))
        assertFalse(walk.copy(torch = TorchState(0, false)).allows(BattleAction.Torch))
        assertNull(walk.copy(torch = TorchState(0, false)).footerAction(false, 0f))
        assertFalse(walk.copy(moving = true).allows(BattleAction.Interact))
        val fresh = walk.copy(party = listOf(first.copy(x = 0), second.copy(x = 1990)))
        assertSame(fresh, walk.confirmed(fresh))
        assertTrue(fresh.allows(BattleAction.Hero(11)))
        assertTrue(fresh.allows(BattleAction.Interact))
        assertFalse(fresh.allows(BattleAction.Hero(10)))
        assertFalse(fresh.allows(BattleAction.Hero(12)))
        assertNull(walk.confirmed(fresh.copy(interaction = prop.copy(prop = 0x3a000))))
        assertNull(walk.confirmed(fresh.copy(interaction = prop.copy(kind = PropKind.TRAP))))
        assertNull(walk.confirmed(fresh.copy(party = listOf(second, first))))
        assertNull(walk.confirmed(fresh.copy(party = listOf(first, second.copy(enabled = false)))))
        assertNull(walk.confirmed(fresh.copy(mode = 1)))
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
        assertTrue(aiming.allows(BattleAction.Cancel))
        assertTrue(aiming.copy(selected = 4).allows(BattleAction.Cancel))
        assertFalse(aiming.copy(selected = 5).allows(BattleAction.Cancel))
        assertFalse(aiming.copy(selected = 2).allows(BattleAction.Cancel))
        assertTrue(aiming.copy(selected = 7, skills = model.skills + model.skills).allows(BattleAction.Cancel))
        assertNull(aiming.confirmed(ready))
        panels.show(RaidState.Waiting)
        assertFalse(panels.showingDetails)
        assertFalse(panels.content!!.allows(BattleAction.Cancel))
        panels.show(ready)
        assertTrue(panels.showingDetails)
        val walk = ExploreSnapshot(listOf(hero), hero.guid, true, false, 4, 1200, null, lit, 2)
        panels.show(walk)
        assertTrue(panels.showingDetails)
        assertEquals(BattleAction.Torch, walk.footerAction(false, -55f))
        assertFalse(walk.allows(BattleAction.Cancel))
    }

    @Test fun passRequiresHalfASecondOnReleaseEvenWithFiveSkills() {
        for (count in listOf(4, 5, 7, 10)) {
            val actor = model.copy(skills = List(count) { BattleSkill("slot$it", "icon", true) }, canCancel = true)
            val pass = actor.footerAction(true, 52f)!!
            assertEquals(BattleAction.Pass, pass)
            assertTrue(actor.requiresHold(pass))
            assertFalse(actor.canRelease(pass, 0))
            assertFalse(actor.canRelease(pass, 499))
            assertTrue(actor.canRelease(pass, 500))
            assertTrue(actor.canRelease(pass, 1250))
            assertFalse(actor.copy(passEnabled = false).canRelease(pass, 1250))
            assertTrue(actor.canRelease(BattleAction.Move, 1))
            assertTrue(actor.canRelease(BattleAction.Cancel, 1))
            assertTrue(actor.canRelease(BattleAction.Skill(0), 1))
            assertTrue(actor.canRelease(BattleAction.Target(20), 1))
        }
    }

    @Test fun usesNativeSlotsAndPassRegardlessOfVisibleRows() {
        assertTrue(model.allows(BattleAction.Skill(1)))
        assertFalse(model.allows(BattleAction.Skill(2)))
        assertFalse(model.allows(BattleAction.Skill(-1)))
        assertTrue(model.allows(BattleAction.Move))
        assertTrue(model.allows(BattleAction.Pass))
        for (size in listOf(5, 7, 10, 64)) {
            val expanded = model.copy(skills = List(size) { BattleSkill("slot$it", "icon", true) })
            assertTrue(expanded.allows(BattleAction.Skill(size - 1)))
            assertFalse(expanded.allows(BattleAction.Skill(size)))
            assertTrue(expanded.allows(BattleAction.Pass))
            assertTrue(expanded.allows(BattleAction.Move))
            assertEquals(BattleAction.Pass, expanded.footerAction(true, 50f))
            assertEquals(BattleAction.Skill(size - 1), expanded.rowAction(true, 3.5f, expanded.maxScroll.toFloat()))
        }
        assertFalse(model.allows(BattleAction.Interact))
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
        assertEquals(0f, full.copy(mode = 5, selected = -1).scrollAfter(full, 3f))
        assertNull(model.rowAction(true, 2.5f, 0f))
        assertNull(full.rowAction(true, 4f, 3f))
    }

    @Test fun everyOccupiedRowResolvesToTheSameUnitAndIgnoresSkillScroll() {
        assertEquals(BattleAction.Target(20), model.rowAction(false, .25f, 3f))
        assertEquals(BattleAction.Target(20), model.rowAction(false, 1.9f, 1f))
        assertEquals(BattleAction.Target(21), model.rowAction(false, 2f, 0f))
        assertNull(model.copy(targets = listOf(monster.copy(enabled = false))).rowAction(false, 1.9f, 0f))
        assertFalse(model.copy(selected = 2).allows(BattleAction.Target(20)))
    }

    private val first = BattleAction.Target(monster.guid)
    private val last = BattleAction.Target(rear.guid)

    private fun MonsterPress.slide(hit: BattleAction?, inside: Boolean = true, id: Int = 7) =
        sample(id, hit, inside, beyondSlop = true)

    @Test fun quickTapsCommitOnceAndNeverRetargetOrRearmBeforeHold() {
        val quick = MonsterPress(model, first, 7) { _, _ -> error("短点不预览") }
        quick.slide(model.rowAction(false, 1.9f, 0f))
        assertEquals(first, quick.release())
        assertNull(quick.release())
        for (other in listOf(null, last, BattleAction.Cancel, BattleAction.Torch)) {
            val press = MonsterPress(model, first, 7) { _, _ -> error("过期的长按任务") }
            press.slide(other)
            press.slide(first)
            press.hold()
            assertTrue(press.cancelled)
            assertNull(press.release())
        }
    }

    @Test fun stationaryHoldCommitsOnlyOnceAndAnInvalidSelectionCannotStartAiming() {
        var closed = 0
        val aim = MonsterPress(model, first, 7) { _, _ -> { closed++; Unit } }
        aim.hold()
        assertEquals(0, closed)
        assertEquals(first, aim.release())
        assertNull(aim.release())
        assertEquals(1, closed)

        val invalid = MonsterPress(model.copy(selected = 2), first, 7) { _, _ -> error("禁用技能不预览") }
        invalid.hold()
        invalid.slide(last)
        assertFalse(invalid.aiming)
        assertNull(invalid.release())
    }

    @Test fun holdTracksGuidsAndClosesOldPreviewBeforeOpeningTheNext() {
        val events = mutableListOf<String>()
        val aim = MonsterPress(model, first, 7) { s, target ->
            assertSame(model, s)
            events += "open ${target.guid}"
            { events += "close ${target.guid}" }
        }
        repeat(2) { aim.hold() }
        assertTrue(aim.aiming)
        for (row in listOf(.1f, .9f, 1.4f, 1.99f)) aim.slide(model.rowAction(false, row, 0f))
        assertEquals(listOf("open 20"), events)
        aim.slide(last)
        aim.slide(first)
        aim.slide(last)
        assertEquals(last, aim.target)
        assertEquals(last, aim.release())
        assertNull(aim.release())
        aim.cancel()
        assertEquals(listOf("open 20", "close 20", "open 21", "close 21",
            "open 20", "close 20", "open 21", "close 21"), events)
    }

    @Test fun disabledRowsBlanksAndEitherFooterHalfAllowSlidingBackButCannotCommit() {
        val disabled = monster.copy(guid = 22, rank = 2, size = 1, enabled = false, x = 1390)
        val s = model.copy(targets = listOf(monster.copy(size = 1), disabled, rear.copy(size = 1)),
            torch = TorchState(94, true), canCancel = true)
        val gaps = listOf(BattleAction.Target(disabled.guid), s.rowAction(false, 1.5f, 0f), s.rowAction(false, 3.5f, 0f),
            s.footerAction(false, -55f), s.footerAction(false, 0f), s.footerAction(false, 55f))
        for (gap in gaps) {
            var closed = 0
            val aim = MonsterPress(s, first, 7) { _, _ -> { closed++; Unit } }
            aim.hold()
            aim.slide(gap)
            assertNull(aim.target)
            assertFalse(aim.cancelled)
            assertEquals(1, closed)
            aim.slide(last)
            assertEquals(last, aim.release())
            assertEquals(2, closed)

            val dropped = MonsterPress(s, first, 7) { _, _ -> { closed++; Unit } }
            dropped.hold()
            dropped.slide(gap)
            assertNull(dropped.release())
            assertEquals(3, closed)
        }
    }

    @Test fun friendlySkillsAndMovementCanSlideOnlyAfterHoldAndDoNotPreview() {
        val allies = listOf(hero.copy(enabled = true, rank = 1, x = 930), hero.copy(guid = 11, enabled = true, rank = 2, x = 780))
        for (selected in listOf(1, model.skills.size)) {
            val s = model.copy(selected = selected, friendly = true, targets = allies)
            val ally = BattleAction.Target(10)
            fun press() = MonsterPress(s, ally, 7) { _, _ -> error("友方不预览") }
            val quick = press()
            quick.sample(7, ally, inside = true, beyondSlop = false)
            assertEquals(ally, quick.release())
            val drag = press()
            drag.slide(ally)
            drag.hold()
            assertNull(drag.release())
            val aim = press()
            aim.hold()
            aim.slide(null)
            aim.slide(s.rowAction(false, 1.5f, 0f))
            assertEquals(BattleAction.Target(11), aim.release())
            assertNull(aim.release())
        }
    }

    @Test fun leavingSidebarPointerChangeAndInterruptionsCannotRearmWithinAMoveBatch() {
        val interrupts = listOf<MonsterPress.() -> Unit>(
            { slide(null, inside = false) }, { slide(first, id = 3) }, { cancel() },
        )
        for (interrupt in interrupts) {
            var closed = 0
            val aim = MonsterPress(model, first, 7) { _, _ -> { closed++; Unit } }
            aim.hold()
            aim.interrupt()
            aim.slide(last)
            aim.hold()
            assertTrue(aim.cancelled)
            assertNull(aim.release())
            assertEquals(1, closed)
        }
    }

    @Test fun failedInitialOrReplacementPreviewAndStaleSnapshotsCannotDegradeToAnAttack() {
        val unavailable = MonsterPress(model, first, 7) { _, _ -> null }
        unavailable.hold()
        assertNull(unavailable.release())
        var closed = false
        val failed = MonsterPress(model, first, 7) { _, target ->
            if (target == first) return@MonsterPress { closed = true }
            assertTrue(closed)
            null
        }
        failed.hold()
        failed.slide(last)
        failed.slide(first)
        assertTrue(failed.cancelled)
        assertNull(failed.release())
        val stale = MonsterPress(model, first, 7) { _, _ -> {} }
        stale.hold()
        stale.slide(last)
        val action = stale.release()!!
        for (fresh in listOf(model.copy(round = 3), model.copy(turn = 4), model.copy(selected = 0),
                model.copy(targets = listOf(monster, rear.copy(corpse = true))), RaidState.Waiting)) {
            assertNull(model.confirmed(fresh)?.allows(action))
        }
    }

    @Test fun requiresStableIdentityVersionAndOrderButIgnoresCameraMotion() {
        assertTrue(model.matches(model.copy(actor = hero.copy(x = 313))))
        assertFalse(model.matches(null))
        assertFalse(model.matches(model.copy(version = 18)))
        assertFalse(model.matches(model.copy(actor = hero.copy(guid = 11))))
        assertFalse(model.matches(model.copy(selected = 2)))
        val fresh = model.copy(actor = hero.copy(x = 313), targets = listOf(monster.copy(x = 1120), rear.copy(x = 1430)))
        assertSame(fresh, model.confirmed(fresh))
        assertEquals(1430, fresh.previewX(last))
        assertFalse(model.matches(fresh.copy(mode = 1)))
        assertFalse(model.matches(fresh.copy(skills = model.skills.map { it.copy(key = 3) })))
        assertFalse(model.matches(fresh.copy(targets = fresh.targets.reversed())))
        assertFalse(model.matches(fresh.copy(targets = listOf(monster))))
        assertFalse(model.matches(fresh.copy(targets = listOf(monster, rear.copy(hp = 1)))))
        val team = model.copy(party = listOf(10, 11))
        assertNull(team.confirmed(team.copy(party = listOf(11, 10))))
        assertFalse(model.matches(model.copy(targets = listOf(monster, rear.copy(corpse = true)))))
    }

    @Test fun targetsByGuidAndChecksProjectionOnlyForMonsterPreview() {
        assertTrue(model.allows(last))
        assertEquals(1530, model.previewX(last))
        val wide = model.copy(targets = listOf(monster, rear.copy(x = 1930)))
        assertNull(wide.previewX(last))
        assertNull(wide.previewX(last, 1960))
        assertEquals(1930, wide.previewX(last, 2592))
        assertNull(wide.previewX(last, 2593))
        for (invalid in listOf(model.copy(selected = -1), model.copy(selected = 2),
                model.copy(targets = listOf(monster, rear.copy(enabled = false))),
                model.copy(targets = listOf(monster.copy(guid = 21), rear)))) {
            assertFalse(invalid.allows(last))
            assertNull(invalid.previewX(last))
        }
        for (units in listOf(listOf(rear.copy(x = 0)), listOf(monster, rear.copy(x = 1881)),
                listOf(rear, monster), listOf(monster, rear.copy(x = 1250)))) {
            val unstable = model.copy(targets = units)
            assertTrue(unstable.allows(last))
            assertNull(unstable.previewX(last))
            val quick = MonsterPress(unstable, last, 7) { _, _ -> error("短点不预览") }
            assertEquals(last, quick.release())
        }
        val friend = hero.copy(guid = 22, enabled = true, rank = 3, x = 0)
        val move = model.copy(selected = 4, targets = listOf(friend, hero), friendly = true)
        assertTrue(move.allows(BattleAction.Target(22)))
        assertFalse(move.allows(BattleAction.Target(10)))
        assertNull(move.previewX(BattleAction.Target(22)))
        assertNull(model.copy(friendly = true).previewX(last))
    }
}
