package moe.ddlauncher.battle

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class SkillWheelTest {
    private val hero = BattleUnit(11, "hero", 1, 1, 13, 24, false, false, 500)
    private val skill = BattleAction.Skill(4)
    private val turn = BattleSnapshot(hero, List(6) { BattleSkill("slot$it", "icon", it != 2, 300 + it) },
        -1, emptyList(), true, true, false, false, 4, 7, 18, party = listOf(11, 12))
    private val enemies = List(4) { i ->
        BattleUnit(20 + i, "monster", i + 1, 1, 5, 8, true, false, 1100 + i * 150, 400L + i)
    }
    private val selected = turn.copy(selected = skill.index, targets = enemies, version = 20, canCancel = true)
    private fun wheel() = SkillWheel(turn, skill, 540f)

    @Test fun everySectorStaysReachableAtEitherEdgeAndHitsItsOwnPortrait() {
        for (count in 1..ROWS) for (y in 186..906 step 5) {
            val fan = TargetFan(enemies.take(count), y.toFloat())
            assertTrue(fan.start >= -90 && fan.end <= 90)
            fun edge(angle: Float) = y + TargetFan.RADIUS * sin(Math.toRadians(angle.toDouble()))
            assertTrue(edge(fan.start) >= 3 && edge(fan.end) <= 1077)
            for (i in fan.units.indices) {
                assertTrue(fan.x(i) > 68f)
                assertTrue(y + fan.y(i) in 71f..1009f)
                assertTrue(fan.angle(i) in fan.left(i)..fan.right(i))
                assertEquals(i, fan.hit(fan.x(i), fan.y(i), -1))
                assertEquals(i, fan.hit(.40f * fan.x(i), .40f * fan.y(i), -1))
                if (i > 0) assertTrue(fan.y(i) > fan.y(i - 1))
            }
        }
    }

    @Test fun collapsedPanelReturnsItsRowsToTheGameAndKeepsTheHandleFixed() {
        with(SkillPanel) {
            for (fraction in listOf(0f, .45f, 1f)) {
                assertEquals(SkillPanel.Hit.HANDLE, hit(HANDLE / 2, CENTER_Y, 10, fraction))
                assertNull(hit(HANDLE / 2, CENTER_Y - HANDLE_HEIGHT / 2 - 1, 10, fraction))
                assertNull(hit(HANDLE / 2, CENTER_Y, 0, fraction))
                assertNull(hit(START + WIDTH * fraction, CENTER_Y, 10, fraction))
            }
            for (count in listOf(1, 2, 3, 4, 5, 7, 10, 64)) {
                val top = top(count)
                assertNull(hit(CENTER_X, top - 1f, count, 1f))
                assertNull(hit(CENTER_X, top + height(count), count, 1f))
                for (i in 0 until minOf(count, VISIBLE)) {
                    val y = top + ROW * (i + .5f)
                    assertEquals(SkillPanel.Hit.LIST, hit(CENTER_X, y, count, 1f))
                    assertEquals(i, row(y, count).toInt())
                    assertNull(hit(CENTER_X, y, count, 0f))
                }
            }
        }
    }

    @Test fun shortSlideSelectsAndBoundariesDoNotFlicker() {
        val fan = TargetFan(enemies, 540f)
        fun hit(degrees: Double, previous: Int, radius: Double = 140.0): Int {
            val a = Math.toRadians(degrees)
            return fan.hit((cos(a) * radius).toFloat(), (sin(a) * radius).toFloat(), previous)
        }
        assertEquals(-1, hit(-12.0, -1, 77.0))
        assertEquals(1, hit(-12.0, -1))
        assertEquals(1, hit(3.0, 1, 82.0))
        assertEquals(2, hit(7.0, 1))
        assertEquals(2, hit(-3.0, 2))
        assertEquals(-1, hit(12.0, 2, 55.0))
        assertEquals(-1, hit(80.0, 3))
        assertEquals(-1, hit(180.0, 0))
    }

    @Test fun pendingSelectionCannotCastAndOnlyMatchingSelectionCanContinue() {
        val pending = wheel()
        pending.aim(114f, -125f)
        assertTrue(pending.pending)
        assertNull(pending.target)
        assertNull(pending.release(turn))
        val changes = listOf(RaidState.Outside, RaidState.Waiting, RaidState.Exploring, turn,
            selected.copy(version = turn.version), selected.copy(version = turn.version - 1),
            selected.copy(selected = 0), selected.copy(selected = 6),
            selected.copy(canCancel = false), selected.copy(controlsReady = false),
            selected.copy(actor = hero.copy(guid = 12)), selected.copy(actor = hero.copy(rank = 2)),
            selected.copy(party = listOf(12, 11)), selected.copy(round = 5), selected.copy(turn = 8),
            selected.copy(mode = 1), selected.copy(skills = turn.skills.reversed()),
            selected.copy(targets = listOf(enemies.first(), enemies.first())))
        for (state in changes) assertFalse(wheel().accept(state))
        assertFalse(SkillWheel(turn, BattleAction.Skill(2), 540f).accept(selected.copy(selected = 2)))
    }

    @Test fun dragWhileWaitingResolvesAgainstConfirmedTargetsOnlyAndReleasesOnce() {
        val old = selected.copy(selected = 0, version = turn.version, targets = enemies.reversed())
        val wheel = SkillWheel(old, skill, 540f)
        wheel.aim(120f, 144f)
        assertNull(wheel.target)
        assertTrue(wheel.accept(selected))
        assertEquals(enemies.last(), wheel.target)
        val shifted = selected.copy(actor = hero.copy(x = 515), targets = enemies.map { it.copy(x = it.x + 30) })
        assertTrue(wheel.accept(shifted))
        val target = wheel.release(shifted)!!
        assertNull(wheel.release(shifted))
        val cmd = shifted.command(target)!!
        assertEquals(RaidOperation.ENEMY, cmd.operation)
        assertEquals(4, cmd.slot)
        assertEquals(304, cmd.key)
        assertEquals(23, cmd.target)
        assertEquals(4, cmd.rank)
        assertEquals(403L, cmd.monsterClass)
    }

    @Test fun retractOrChangedSnapshotAfterAimingNeverSubmits() {
        val wheel = wheel()
        assertTrue(wheel.accept(selected))
        wheel.aim(120f, -130f)
        assertEquals(20, wheel.target?.guid)
        wheel.aim(150f, 40f)
        assertEquals(22, wheel.target?.guid)
        wheel.aim(13f, -9f)
        assertNull(wheel.release(selected))
        for (changed in listOf(selected.copy(version = 21), selected.copy(turn = 8),
            selected.copy(targets = enemies.reversed()), selected.copy(targets = enemies.drop(1)),
            selected.copy(targets = enemies.map { it.copy(corpse = true) }))) {
            val press = wheel()
            assertTrue(press.accept(selected))
            press.aim(140f, -120f)
            assertFalse(press.accept(changed))
            assertNull(press.release(changed))
        }
    }

    @Test fun onlyLegalGuidsAreOfferedIncludingOneSectorForALargeMonsterAndOneForACorpse() {
        val large = enemies[0].copy(size = 2)
        val corpse = enemies[3].copy(corpse = true)
        val area = selected.copy(area = true, targets = listOf(large, enemies[2].copy(enabled = false), corpse))
        val wheel = SkillWheel(area, skill, 540f)
        assertTrue(wheel.accept(area))
        assertEquals(listOf(large, corpse), wheel.fan?.units)
        wheel.aim(130f, -70f)
        assertEquals(large, wheel.target)
        wheel.aim(130f, 70f)
        assertEquals(BattleAction.Target(corpse.guid), wheel.release(area))
        val none = wheel()
        assertTrue(none.accept(selected.copy(targets = enemies.map { it.copy(enabled = false) })))
        none.aim(150f, 0f)
        assertNull(none.fan)
        assertNull(none.release(selected))
    }

    @Test fun switchingModesResetsScrollAndReusesTheFifthSlotWithTheNewSkillKey() {
        fun group(first: Int) = List(5) { i -> BattleSkill("mod_${first + i}", "icon", true, first + i) }
        val first = turn.copy(mode = 1, skills = group(1))
        val fifth = first.rowAction(true, 3.5f, 1f) as BattleAction.Skill
        assertEquals(5, first.command(fifth)?.key)
        val old = SkillWheel(first, fifth, 816f)
        val changed = first.copy(mode = 2, skills = group(6), version = 24)
        assertEquals(0f, changed.scrollAfter(first, 1f))
        val tenth = changed.rowAction(true, 3.5f, 1f) as BattleAction.Skill
        val aimed = changed.copy(version = 25, selected = tenth.index, canCancel = true, targets = enemies,
            selectionSource = changed.version)
        assertFalse(old.accept(aimed))
        val current = SkillWheel(changed, tenth, 816f)
        assertTrue(current.accept(aimed))
        current.aim(135f, 40f)
        val cmd = aimed.command(current.release(aimed)!!)!!
        assertEquals(4, cmd.slot)
        assertEquals(10, cmd.key)
        assertEquals(2, cmd.mode)
    }

    @Test fun longListsKeepTheLastNativeSlotEvenAfterScrollingPastDisabledSkills() {
        for (count in listOf(7, 10, MAX_NATIVE_SKILLS)) {
            val heroTurn = turn.copy(skills = List(count) { BattleSkill("mod_$it", "icon", it == count - 1, 100 + it) })
            val last = heroTurn.rowAction(true, 3.5f, heroTurn.maxScroll.toFloat()) as BattleAction.Skill
            val aim = heroTurn.copy(selected = last.index, version = turn.version + 1, canCancel = true, targets = enemies)
            val wheel = SkillWheel(heroTurn, last, 810f)
            assertTrue(wheel.accept(aim))
            wheel.aim(140f, 32f)
            val command = aim.command(wheel.release(aim)!!)!!
            assertEquals(count - 1, command.slot)
            assertEquals(100 + count - 1, command.key)
            assertEquals(count, command.count)
            assertEquals(3, command.rank)
            assertFalse(SkillWheel(aim, last, 810f).accept(aim.copy(targets = enemies.reversed())))
        }
    }

    @Test fun quickSwipeUsesOnlyItsOwnCompletionAndExpiresWithoutRetry() {
        fun quick() = wheel().apply {
            aim(138f, -144f)
            assertTrue(deferRelease(720L))
            assertFalse(deferRelease(760L))
            aim(148f, 122f) // 抬手后不再换方向
        }
        val swipe = quick()
        assertFalse(swipe.accept(selected.copy(selectionSource = selected.version)))
        assertFalse(swipe.accept(selected.copy(opponents = listOf(Opponent(20, 1, 1, 400, true)))))
        assertTrue(swipe.accept(selected))
        assertEquals(BattleAction.Target(20), swipe.release(selected, 754L))
        assertNull(swipe.release(selected, 755L))
        val stale = quick()
        assertTrue(stale.accept(selected))
        assertNull(stale.release(selected, 721L + QUICK_RELEASE_MS))
        for (x in listOf(-140f, 0f, 32f)) {
            val cancelled = wheel()
            cancelled.aim(120f, 20f)
            cancelled.aim(x, 0f)
            assertFalse(cancelled.deferRelease(2))
        }
    }

    @Test fun defaultIsRightOnlyWhenNoChoiceWasSaved() {
        assertEquals(BattleLayout.WHEEL_RIGHT, BattleLayout.resolve(null, null))
        assertEquals(BattleLayout.OFF, BattleLayout.resolve(null, false))
        assertEquals(BattleLayout.SIDEBAR, BattleLayout.resolve(null, true))
        for (legacy in listOf(null, false, true)) {
            assertEquals(BattleLayout.OFF, BattleLayout.resolve("unknown", legacy))
            for (mode in BattleLayout.entries) assertEquals(mode, BattleLayout.resolve(mode.name, legacy))
        }
    }

    @Test fun layoutChoiceMirrorsTheGestureOnly() {
        assertFalse(BattleLayout.SIDEBAR.wheel)
        for (mode in listOf(BattleLayout.WHEEL_LEFT, BattleLayout.WHEEL_RIGHT)) {
            assertTrue(mode.wheel)
            val sign = if (mode == BattleLayout.WHEEL_LEFT) 1f else -1f
            val fan = TargetFan(enemies, 260f)
            for (i in enemies.indices) {
                val x = sign * fan.x(i) * .4f
                val y = fan.y(i) * .4f
                assertEquals(Slide.AIM, slideDirection(x * mode.inward, y, 18f, true))
                assertEquals(i, fan.hit(x * mode.inward, y, -1))
            }
            assertEquals(Slide.STILL, slideDirection(6f, -11f, 18f, true))
            assertEquals(Slide.SCROLL, slideDirection(6f, -80f, 18f, true))
            assertEquals(Slide.CANCEL, slideDirection(-100f, 4f, 18f, true))
        }
    }

    @Test fun fiveSkillsFitBetweenMoveAndPassAndLongListsScrollByFiveRows() {
        with(SkillPanel) {
            for (n in 1..MAX_NATIVE_SKILLS) {
                val s = turn.copy(skills = List(n) { BattleSkill("slot$it", "icon", true) }, selected = n - 1)
                val last = (n - VISIBLE).coerceAtLeast(0)
                assertEquals(last, s.maxScroll(VISIBLE))
                assertEquals(last.toFloat(), s.scrollAfter(null, 0f, VISIBLE))
                val move = CENTER_Y - commandOffset(n)
                val pass = CENTER_Y + commandOffset(n)
                assertTrue(move >= COMMAND / 2 && pass < 1080f - COMMAND / 2)
                assertEquals(SkillPanel.Hit.MOVE, hit(CENTER_X, move, n, 1f))
                assertEquals(SkillPanel.Hit.PASS, hit(CENTER_X, pass, n, 1f))
                assertNull(hit(CENTER_X, move, n, 0f))
                assertNull(hit(CENTER_X, pass, n, 0f))
            }
        }
    }

    @Test fun moveTargetsExcludeSelfAndFollowNativeSwapPath() {
        val mate = hero.copy(guid = 12, rank = 2, enabled = true)
        val move = selected.copy(selected = turn.skills.size, friendly = true, targets = listOf(hero, mate))
        val active = SkillWheel(turn, BattleAction.Move, 126f)
        assertFalse(active.accept(move.copy(targets = listOf(hero.copy(enabled = true), mate))))
        assertTrue(active.accept(move))
        active.aim(110f, 25f)
        val cmd = move.command(active.release(move)!!)!!
        assertEquals(RaidOperation.SWAP, cmd.operation)
        assertEquals(12, cmd.target)
        assertEquals(2, cmd.rank)
        for (y in 65..185) {
            val fan = TargetFan(enemies.take(3), y.toFloat())
            for (i in fan.units.indices) {
                assertTrue(y + fan.y(i) in 71f..1009f)
                assertEquals(i, fan.hit(fan.x(i), fan.y(i), -1))
            }
        }
    }

    @Test fun evenSelfOnlyRequiresAnOutwardGestureAndUsesNativeAllyAction() {
        val self = hero.copy(enabled = true)
        val friendly = selected.copy(actor = self, friendly = true, targets = listOf(self, hero.copy(guid = 12, rank = 2)))
        val still = wheel()
        assertTrue(still.accept(friendly))
        assertNull(still.release(friendly))
        val aimed = wheel()
        assertTrue(aimed.accept(friendly))
        aimed.aim(120f, 0f)
        val cmd = friendly.command(aimed.release(friendly)!!)!!
        assertEquals(RaidOperation.ALLY, cmd.operation)
        assertEquals(self.guid, cmd.target)
    }
}
