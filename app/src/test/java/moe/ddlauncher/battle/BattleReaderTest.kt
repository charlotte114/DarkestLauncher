package moe.ddlauncher.battle

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 人造的稀疏对象图，不依赖设备、游戏安装或玩家存档。所有堆指针都带高字节标记。 */
class BattleReaderTest {
    private val mem = ByteBuffer.allocate(0x50000).order(ByteOrder.LITTLE_ENDIAN)
    private val base = 0x6d00000000L
    private val battle = 0x10000
    private val hero = 0x16000
    private val other = 0x18000
    private val enemy = 0x1a000
    private val heroClass = 0x1e000
    private val monsterClass = 0x20000
    private val skill = 0x24000
    private val display = 0x30000
    private val area = 0x34000
    private val tiles = 0x35000
    private val controller = 0x36000
    private val prop = 0x38000
    private val settings = 0x39000
    private val rules = 0x3a000
    private val thresholds = 0x3b000
    private val virtueRules = 0x3c000
    private val difficultyTable = 0x3c100
    private val flags = 0x3c120
    private val quest = 0x3c200
    private val globals = mapOf(
        0xb1a7d4c8L to virtueRules, 0xb1a7d968L to difficultyTable, 0xb1a8bd80L to flags,
        0xb1a539f0L to 0x3c400, 0xb18585a4L to 0x3c410, 0xb1a1c230L to 0x3c420,
        0xb19fdc48L to 0x40000, 0xb1a7d368L to 0x40010, 0xb1a6cb38L to 0x40040,
        0xb1963588L to 0x40050, 0xb1a7d61cL to 0x40060,
        0xb1a8bd8bL to flags + 11, 0xb1a53940L to 0x40070, 0xb1a53928L to 0x40080,
    )
    private var appState = 8
    private var pendingState = 8
    private var raid = battle
    private var intercept: (Long) -> Unit = {}
    private val reader = BattleReader(base) { address, bytes ->
        intercept(address)
        if (address == base + 0xb1a8cde4) {
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(pendingState).putInt(appState).array()
        } else if (address == base + 0xb1a23990) {
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(raid.toLong()).array()
        } else if (address == base + 0xb1a1f668 || address == base + 0xb1a21040) {
            val ptr = if (address == base + 0xb1a1f668) display else controller
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(ptr.toLong()).array()
        } else if (address == base + 0xb189d8f8) {
            mem.array().copyOfRange(rules, rules + bytes)
        } else if (address == base + 0xb1a74e00) {
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(thresholds.toLong()).array()
        } else if (address == base + 0xb1a7d4bc || address == base + 0xb1a8be88) {
            val value = if (address == base + 0xb1a7d4bc) .05f.toBits() else 6
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
        } else if (address == base + 0xb1a7d658) {
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(470f).putFloat(400f).array()
        } else {
            val at = globals[address - base] ?: address.toInt()
            mem.array().copyOfRange(at, at + bytes)
        }
    }

    private fun ptr(at: Int, address: Int) {
        mem.putLong(at, address.toLong() or 0xb400000000000000UL.toLong())
    }

    private fun vector(at: Int, first: Int, length: Int) {
        ptr(at, first)
        ptr(at + 8, first + length)
        ptr(at + 16, first + length)
    }

    private fun string(at: Int, value: String) {
        (value + '\u0000').toByteArray().copyInto(mem.array(), at)
    }

    init {
        mem.putInt(battle + 0x4ac0, 29).putInt(battle + 0x48f8, 2).putInt(battle + 0x4f68, -1)
        mem.putInt(battle + 0x48fc, 0x6df30000) // 紧邻高亮覆盖标志的字节并不为 0
        vector(battle + 0x10, 0x15000, 16)
        ptr(0x15000, hero)
        ptr(0x15008, other)
        vector(battle + 0x4870, 0x15100, 24)
        ptr(0x15100, hero)
        ptr(battle + 0x3e8, hero)
        vector(battle + 0x4888, 0x15200, 8)
        ptr(0x15200, enemy)
        for (unit in listOf(hero, other)) {
            mem.putLong(unit, base + 0x11695c8).putInt(unit + 0x12f4, unit)
            mem.putFloat(unit + 0x60, if (unit == hero) 776f else 614f)
            ptr(unit + 0x1298, heroClass)
        }
        mem.putLong(heroClass, base + 0x11597c0)
        string(heroClass + 8, "test")
        mem.putLong(enemy, base + 0x116b2c0).putInt(enemy + 0x1294, 12).putFloat(enemy + 0x60, 1210f)
        ptr(enemy + 0x13e0, monsterClass)
        mem.putLong(monsterClass, base + 0x1159ca0).putInt(monsterClass + 0xd8, 2)
        string(monsterClass + 8, "giant_A")
        vector(hero + 0x1340, 0x22000, 7 * 4)
        vector(hero + 0x1358, 0x22100, 7 * 4)
        vector(heroClass + 0xbd8, 0x22200, 7 * 24)
        repeat(7) { i ->
            mem.putInt(0x22000 + i * 4, i)
            val addr = skill + i * 0x530
            vector(0x22200 + i * 24, addr, 0x530)
            mem.putLong(addr, base + 0x1159988).putInt(addr + 0x3a4, 15).putInt(addr + 0x4c, 55 + i)
            string(addr + 8, "skill_$i")
            string(addr + 0x4d0, "icon_${7 - i}")
        }
    }

    private fun select(index: Int, address: Int = skill + index * 0x530) {
        mem.putInt(battle + 0x4ac0, 30).putInt(hero + 0x13a0, index)
        ptr(hero + 0x8e0, address)
    }

    @Test fun skillInfoReadsOnlyTheCurrentRecordAndDoesNotSelectDisabledSkills() {
        val clsNode = 0x41000
        val node = 0x42000
        val records = 0x43000
        mem.put(flags + 11, 1)
        mem.putInt(heroClass + 0xd4, -2)
        ptr(0x40070, clsNode - 128)
        ptr(clsNode - 128 + 8, clsNode) // 按无符号键查找，-2 在右边
        mem.putInt(clsNode + 0x20, -2)
        ptr(clsNode + 0x48, node)
        mem.putInt(node + 0x20, 55)
        vector(node + 0x28, records, 0x618 * 2)
        mem.putInt(skill + 0x48, 1).putInt(skill + 0x3a4, 4).putInt(skill + 0x3a8, 0x103)
        string(records + 0x400, "wrong level")
        string(records + 0x618 + 0x400, "<c>FF0044命中</c> 85%\n击退 1")
        val s = reader.snapshot(8)!!
        assertEquals(-1, s.selected)
        assertFalse(s.skills.first().enabled)
        assertEquals(SkillInfo(1, 4, "敌方群体 1 · 2", "命中 85%\n击退 1"), s.skills.first().info)
        mem.putInt(skill + 0x48, 2).putFloat(skill + 0x380, .85f).putFloat(skill + 0x43c, -.25f)
        assertEquals("基础命中 85%\n伤害修正 -25%", reader.snapshot(9)!!.skills.first().info?.text)
        ptr(node + 0x30, records + 7) // 非法长度，说明缺失仍保留技能和次序
        mem.put(skill + 0x90, 1).putInt(skill + 0x364, 3).putInt(skill + 0x368, 5)
        assertEquals("治疗 3 – 5", reader.snapshot(10)!!.skills.first().info?.text)
    }

    @Test fun raidLifetimeIsIndependentOfTheHeroSelectionWindow() {
        for (scene in listOf(0, 2, 5, 6, 7, 9, 11, 19, 23, 25)) {
            appState = scene
            pendingState = scene
            assertEquals(RaidState.Outside, reader.raidState(1))
        }
        appState = 7
        pendingState = 8
        assertEquals(RaidState.Waiting, reader.raidState(2))
        appState = 8
        mem.putInt(battle + 0x4ac0, 0)
        assertEquals(RaidState.Exploring, reader.raidState(3))
        for (state in listOf(1, 4, 20, 28, 31, 32, 33, 34, 46, 47)) {
            mem.putInt(battle + 0x4ac0, state)
            assertEquals(RaidState.Waiting, reader.raidState(4))
        }
        mem.putInt(battle + 0x4ac0, 29).put(enemy + 0xd5, 1)
        val choosing = reader.raidState(5) as BattleSnapshot
        assertTrue(choosing.targets.isEmpty())
        assertNull(choosing.rowAction(false, 0f, 0f))
        select(0)
        val aiming = reader.raidState(6) as BattleSnapshot
        assertTrue(aiming.targets.single().enabled)
        ptr(0x15100, enemy)
        assertEquals(RaidState.Waiting, reader.raidState(7))
        ptr(0x15100, hero)
        mem.putInt(battle + 0x4ac0, 0)
        assertEquals(RaidState.Exploring, reader.raidState(8))
        // 从探索直接退主菜单：即使应用尚未提交新状态，释放后也必须隐藏。
        raid = 0
        assertEquals(RaidState.Outside, reader.raidState(9))
    }

    private fun corridor() {
        mem.putInt(battle + 0x4ac0, 0).putFloat(battle + 0x294, 600f).put(battle + 0x55cc, 1)
        ptr(battle + 0x5560, area)
        ptr(battle + 0x5c50, settings)
        mem.put(settings + 0x101, 1).putFloat(battle + 0x5e94, 94f)
        mem.putInt(hero + 0x13a0, -1).putFloat(hero + 0xa64, 780f).putFloat(hero + 0xa70, 1f)
        mem.putLong(display, base + 0x1186fe8).putInt(display + 0x3b90, 2)
        vector(display + 0x13e0, 0x37000, 9 * 24)
        mem.putLong(controller, base + 0x114d1d8).put(controller + 0x162, 1).putInt(controller + 0x178, -1)
        mem.putInt(area + 0x1c, 1)
        vector(area, tiles, 0xc8 * 3)
        repeat(3) { mem.putFloat(tiles + 0xc8 * it + 0x3c, it * 720f) }
        vector(area + 0x108, 0x352a0, 8)
        ptr(0x352a0, prop)
        mem.putLong(prop, base + 0x116c968).put(prop + 0x10, 1).put(prop + 0x123, 1)
        mem.putFloat(prop + 0xe0, 960f).putFloat(prop + 0xfc, 900f).putFloat(prop + 0x100, 1020f)
        mem.putFloat(prop + 0x104, 110f).putFloat(prop + 0x108, 210f)
        ptr(prop + 0xd0, 0x3a000)
    }

    private fun exploring() = reader.raidState(5) as ExploreSnapshot

    @Test fun explorationUsesRealPartyAndMovementFlagsAndLocksDuringPopup() {
        corridor()
        mem.putInt(hero + 0x11b0, 42)
        val walking = exploring()
        assertEquals(42, walking.mode)
        assertEquals(listOf(hero, other), walking.party.map { it.guid })
        assertEquals(hero, walking.selected)
        assertTrue(walking.allows(BattleAction.Move))
        assertTrue(walking.allows(BattleAction.Hero(other)))
        assertFalse(walking.allows(BattleAction.Pass))
        mem.putInt(hero + 0x13a0, 7)
        ptr(hero + 0x8e0, heroClass + 0xbf0)
        assertTrue(exploring().moving)
        assertFalse(exploring().allows(BattleAction.Hero(other)))
        mem.put(other + 0x115, 1)
        assertTrue(exploring().allows(BattleAction.Hero(other)))
        mem.putInt(display + 0x3b90, 4)
        assertFalse(exploring().allows(BattleAction.Hero(other)))
        assertFalse(exploring().canMove)
        assertFalse(exploring().torch!!.enabled)
        ptr(0x15000, other)
        assertEquals(RaidState.Exploring, reader.raidState(5))
    }

    @Test fun campNeverLeaksExplorationControlsOrAcceptsInputBeforeTheOverlayIsReady() {
        corridor()
        sheet()
        mem.put(prop + 0x121, 1)
        val walk = exploring()
        assertNotNull(walk.interaction)
        val panels = RaidPanels()
        panels.show(walk)
        // 即使相机、原生控制器和物件高亮都保持在可交互的探索状态，营地阶段也必须优先。
        for (phase in 1..9) {
            mem.putInt(battle + 0x5098, phase)
            mem.putInt(hero + 0x13a4, if (phase == 6) 1 else -1) // 营地技能不是战斗技能
            val camp = exploring()
            panels.show(camp)
            assertTrue(panels.visible && !panels.showingDetails)
            assertEquals(walk.selected, camp.selected)
            assertEquals(phase, camp.camp!!.phase)
            assertFalse(camp.camp.ready)
            assertNull(camp.details)
            assertEquals(walk.party.map { it.guid }, camp.party.map { it.guid })
            assertNull(walk.confirmed(camp))
            assertNull(camp.footerAction(true, 0f))
            assertNull(camp.footerAction(false, 0f))
            assertNull(camp.torch)
            assertFalse(camp.allows(BattleAction.Torch))
            assertNull(camp.rowAction(true, 1.5f, 0f))
            assertFalse(camp.allows(BattleAction.Hero(other)))
            assertFalse(camp.allows(BattleAction.Interact))
            assertFalse(camp.allows(BattleAction.Move))
            assertFalse(camp.allows(BattleAction.Cancel))
            assertFalse(camp.allows(BattleAction.Skill(1)))
        }
        mem.putInt(battle + 0x5098, 0).putFloat(battle + 0x5e94, 100f)
        val resumed = exploring()
        assertTrue(resumed.canMove)
        assertEquals(TorchState(100, true), resumed.torch)
        assertEquals(walk.interaction, resumed.interaction)
    }

    private fun camp(phase: Int) {
        corridor()
        mem.putInt(battle + 0x5098, phase).putInt(battle + 0x509c, 12)
        mem.putInt(display + 0x1ce4, phase).putFloat(display + 0x1d00, 1f).put(display + 0x1d04, 1)
        mem.putFloat(hero + 0x1274, 36f).putFloat(other + 0x1274, 45f)
        for (h in listOf(hero, other)) mem.putInt(h + 0x13a4, -1)
    }

    @Test fun mealUsesLiveAppetiteAndStockAndKeepsTheFourthRowSeparateFromInteract() {
        camp(3)
        mem.putInt(0x40000, 987).putLong(0x40018, 4L)
        vector(battle + 0x228, 0x41000, 3 * 0x580)
        mem.putInt(0x41000, 2).putInt(0x41044, 987).putInt(0x41580, 9).putInt(0x415c4, 988)
        mem.putInt(0x41b00, 3).putInt(0x41b44, 987)
        ptr(0x40010, 0x40200)
        listOf(0f, .5f, 1f, 2f).forEachIndexed { i, multiplier ->
            val node = 0x40200 + 0x30 * i
            if (i != 3) ptr(node + 8, node + 0x30)
            mem.putInt(node + 0x1c, i).putFloat(node + 0x20, multiplier)
        }
        mem.putFloat(hero + 0xbc4, 2f).putFloat(other + 0xbc4, -2f)
        val meal = exploring()
        assertEquals(5, meal.camp!!.food)
        assertEquals(listOf(0, 2, 3, 6), meal.camp.meals.map { it.amount })
        assertTrue(meal.allows(BattleAction.Meal(2)))
        assertNull(meal.rowAction(false, 3.5f, 0f))
        assertFalse(meal.allows(BattleAction.Hero(other)))
        assertFalse(meal.allows(BattleAction.Rest))
        mem.putInt(0x41b00, 4)
        val dinner = exploring()
        assertNull(meal.confirmed(dinner))
        val action = dinner.rowAction(false, 3.5f, 0f)!!
        assertEquals(BattleAction.Meal(3), action)
        assertTrue(dinner.allows(action))
        assertFalse(dinner.requiresHold(action))
        assertFalse(dinner.allows(BattleAction.Interact))
        mem.putFloat(display + 0x1cf8, -1f)
        assertFalse(exploring().allows(action))
        mem.putFloat(display + 0x1cf8, 0f).putLong(0x40018, 3L)
        assertFalse(exploring().allows(action))
        mem.putLong(0x40018, 4L).putLong(0x40208, 0)
        assertFalse(exploring().camp!!.ready)
    }

    private fun respite() {
        camp(6)
        ptr(0x40040, 0x40100)
        mem.putInt(0x40050, 321).putInt(0x40060, 6).putInt(0x40064, 1)
        vector(0x40100, 0x40300, 48)
        vector(heroClass + 0x1120, 0x40400, 8)
        vector(hero + 0x1310, 0x40500, 8)
        vector(hero + 0x1328, 0x40600, 8)
        mem.putInt(0x40500, 1).putInt(0x40504, 0) // 装备顺序与技能库相反
        for (i in 0..1) {
            val address = 0x41000 + i * 0x100
            vector(0x40300 + i * 24, address, 0x78)
            mem.putInt(0x40400 + i * 4, 123 + i)
            string(address + 8, if (i == 0) "meditation" else "pep_talk")
            mem.putInt(address + 0x48, 123 + i).putInt(address + 0x50, 3 - i).putInt(address + 0x54, 1)
            vector(address + 0x58, 0x42000 + 0x100 * i, 0xf8)
        }
        mem.putInt(0x42140, 321)
    }

    @Test fun campSkillAndHeroUseDifferentSelectionAndCancelFromBattle() {
        respite()
        val s = exploring()
        assertEquals(listOf(36, 45), s.camp!!.stress)
        assertEquals(listOf(CampSkill("pep_talk", 2, true, true, 124), CampSkill("meditation", 3, false, true, 123)),
            s.camp.skills)
        val one = s.rowAction(false, .5f, 0f)!!
        assertEquals(BattleAction.CampSkill(0), one)
        assertFalse(s.requiresHold(one))
        assertTrue(s.allows(one))
        assertTrue(s.requiresHold(s.rowAction(false, 1.5f, 0f)!!))
        assertFalse(s.allows(BattleAction.Skill(0)))
        assertFalse(s.allows(BattleAction.CampCancel))
        assertFalse(s.allows(BattleAction.Hero(hero)))
        assertEquals(BattleAction.Hero(other), s.rowAction(true, 1.5f, 0f))
        assertTrue(s.allows(BattleAction.Hero(other)))
        mem.putInt(hero + 0x13a4, 0).putInt(hero + 0x13a8, 0)
        assertFalse(exploring().allows(BattleAction.Hero(other))) // 原版尚未提交队友高亮
        mem.put(other + 0xf5, 1)
        val selected = exploring()
        assertNull(s.confirmed(selected))
        assertTrue(selected.allows(BattleAction.Hero(other)))
        assertEquals(BattleAction.CampCancel, selected.footerAction(false, 0f))
        assertTrue(selected.allows(one))
        assertTrue(selected.allows(BattleAction.CampCancel))
        assertFalse(selected.allows(BattleAction.Cancel))
        assertFalse(selected.allows(BattleAction.Rest))
        mem.putInt(hero + 0x13a4, -1)
        assertEquals(-1, exploring().camp!!.selected)
        mem.putInt(hero + 0x13a4, 1) // 非单体不会停留在目标选择
        assertFalse(exploring().camp!!.ready)
    }

    @Test fun campClockAndPerHeroUseLimitsMatchNativeRestVisibility() {
        respite()
        assertFalse(exploring().allows(BattleAction.Rest))
        mem.putInt(battle + 0x509c, 6)
        val rest = exploring()
        assertEquals(BattleAction.Rest, rest.footerAction(false, 0f))
        assertTrue(rest.requiresHold(BattleAction.Rest))
        assertTrue(rest.allows(BattleAction.Rest))
        mem.putInt(battle + 0x509c, 2)
        assertFalse(exploring().allows(BattleAction.CampSkill(1)))
        mem.putInt(battle + 0x509c, 9)
        ptr(battle + 0x50a8, 0x43000)
        mem.putInt(0x4301c, other).putInt(0x43020, 124).putInt(0x43028, 1)
        assertTrue(exploring().camp!!.skills.first().enabled)
        mem.putInt(0x4301c, hero)
        assertFalse(exploring().camp!!.skills.first().enabled)
        mem.putInt(0x41054, 0) // 营地 use_limit 为零不是无限使用
        assertTrue(exploring().camp!!.canRest) // 全队已无可用技能
        vector(other + 0x1310, 0x40500, 4)
        vector(other + 0x1328, 0x40600, 8)
        assertFalse(exploring().camp!!.canRest)
        mem.putInt(battle + 0x509c, 0)
        assertTrue(exploring().allows(BattleAction.Rest))
    }

    @Test fun campIgnoresHeroProjectionButRejectsAnimationsBadSkillAndFadingOverlay() {
        respite()
        val before = exploring()
        mem.putFloat(display + 0x1d00, .95f)
        assertNull(exploring().rowAction(false, 0f, 0f))
        mem.putFloat(display + 0x1d00, 1f).putLong(display + 0x2e10, 1)
        assertFalse(exploring().camp!!.ready)
        mem.putLong(display + 0x2e10, 0).putFloat(other + 0x60, Float.NaN)
        val fresh = exploring()
        assertSame(fresh, before.confirmed(fresh))
        assertTrue(fresh.allows(BattleAction.Hero(other)))
        mem.putInt(battle + 0x509c, 10)
        assertNull(before.confirmed(exploring()))
        vector(hero + 0x1310, 0x40500, 5 * 4)
        assertFalse(exploring().camp!!.ready)
        vector(hero + 0x1310, 0x40500, 8)
        mem.putInt(0x40500, 1000)
        assertFalse(exploring().camp!!.ready)
        assertFalse(exploring().allows(BattleAction.Move))
        assertNull(exploring().footerAction(false, 50f))
    }

    @Test fun ambushHandoffDoesNotBrieflyEnableExplorationOrAStaleBattleSelection() {
        corridor()
        mem.put(prop + 0x121, 1)
        ptr(battle + 0x4920, hero)
        val walk = exploring()
        val panels = RaidPanels()
        panels.show(walk)
        mem.putInt(battle + 0x5098, 9)
        panels.show(exploring())
        select(0)
        assertEquals(RaidState.Waiting, reader.raidState(6))
        mem.putInt(battle + 0x4ac0, 0).putInt(hero + 0x13a0, -1).putInt(battle + 0x5098, 0)
        ptr(hero + 0x8e0, 0)
        // Outro 先清除扎营阶段，再进入战斗；普通、奇物和特殊房间的三种夜袭格。
        for (content in listOf(2, 11, 12)) {
            mem.putInt(tiles + 0xc8 + 0xa0, content)
            val ambush = exploring()
            assertFalse(ambush.canMove || ambush.torch!!.enabled || ambush.party.any { it.enabled })
            assertNull(ambush.interaction)
            assertNull(walk.confirmed(ambush))
        }
        mem.putInt(battle + 0x4ac0, 1)
        panels.show(reader.raidState(7))
        assertTrue(panels.visible)
        assertNull(panels.input)
        mem.putInt(battle + 0x4ac0, 29).putFloat(battle + 0x5e94, 0f)
        panels.show(reader.raidState(8))
        assertTrue(panels.showingDetails)
        assertTrue(panels.input!!.allows(BattleAction.Skill(0)))
        assertNull(panels.input!!.footerAction(false, 55f))
        select(0)
        panels.show(reader.raidState(9))
        assertFalse(panels.showingDetails)
        assertEquals(BattleAction.Cancel, panels.input!!.footerAction(false, -55f))
    }

    @Test fun queuedAnimationsEstimateEndAcrossPagesButNeverAuthorizeInput() {
        corridor()
        val map = 0x39100
        ptr(display + 0x2df0, map)
        ptr(display + 0x2df8, map + 16)
        ptr(map, 0x3a000)
        ptr(map + 8, 0x3c000)
        mem.putLong(display + 0x2e08, 15).putLong(display + 0x2e10, 2)
        mem.putFloat(0x3a000 + 15 * 0x160 + 0xa4, .5f).putFloat(0x3c000 + 0xa4, 1.25f)
        assertEquals(2000L, exploring().animationMs)
        assertFalse(exploring().canMove)
        assertFalse(exploring().torch!!.enabled)
        mem.putFloat(0x3c000 + 0xa4, Float.NaN)
        assertNull(exploring().animationMs)
        mem.putFloat(0x3c000 + 0xa4, 0f)
        ptr(display + 0x2df8, map + 8)
        assertNull(exploring().animationMs)
        assertFalse(exploring().canMove)
        mem.putLong(display + 0x2e10, 0)
        assertNull(exploring().animationMs)
        assertTrue(exploring().canMove)
    }

    @Test fun torchUsesCurrentSettingsAndIsIndependentOfTargetSelection() {
        corridor()
        assertEquals(TorchState(94, true), exploring().torch)
        mem.putFloat(battle + 0x5e94, 0f)
        assertEquals(TorchState(0, false), exploring().torch)
        mem.putFloat(battle + 0x5e94, 18.75f)
        ptr(battle + 0x5c58, settings + 0x200)
        assertEquals(TorchState(18, false), exploring().torch)
        mem.put(settings + 0x301, 1)
        ptr(battle + 0x4920, hero)
        mem.putInt(battle + 0x4ac0, 29)
        assertEquals(TorchState(18, true), (reader.raidState(1) as BattleSnapshot).torch)
        select(1)
        assertEquals(TorchState(18, true), (reader.raidState(2) as BattleSnapshot).torch)
        mem.putInt(display + 0x3590, 1)
        assertFalse((reader.raidState(3) as BattleSnapshot).torch!!.enabled)
    }

    private fun sheet() {
        vector(thresholds, 0x3b100, 7 * 4)
        listOf(0, 2, 8, 14, 24, 36, 48).forEachIndexed { i, xp -> mem.putInt(0x3b100 + 4 * i, xp) }
        mem.putInt(hero + 0x12a0, 11).putFloat(hero + 0x1038, 25f)
        ptr(battle + 0x5250, quest)
        mem.putInt(quest + 0x118, 1)
        mem.putFloat(virtueRules + 4, 6f).putFloat(virtueRules + 0x14, .75f)
        mem.putFloat(virtueRules + 0x18, .25f).putFloat(virtueRules + 0x1c, .05f).putFloat(virtueRules + 0x20, .99f)
        listOf(0f, .05f, .1f, .15f, .2f, .25f, .33f).forEachIndexed { i, n -> mem.putFloat(difficultyTable + 4 * i, n) }
        val initial = listOf(.2f, .3f, .4f, .4f, .3f, .2f, .67f, .3f)
        listOf("stun", "move", "poison", "bleed", "disease", "debuff", "death_blow", "trap").forEachIndexed { i, id ->
            val rule = rules + i * 0xb8
            string(rule, id)
            mem.putFloat(heroClass + 0xb18 + 4 * i, initial[i])
            mem.putFloat(rule + 0x88, when (i) { 4 -> .95f; 6 -> .87f; else -> 5f })
            mem.putFloat(rule + 0x90, if (i == 6) .95f else 5f)
            mem.putFloat(rule + 0x94, if (i == 4 || i == 6) 0f else .1f)
        }
    }

    @Test fun characterSheetUsesSelectedHeroLevelActiveBonusesAndNativeBounds() {
        corridor()
        sheet()
        val expected = HeroDetails(2, .5f, listOf(40, 50, 60, 60, 30, 40, 67), .25f)
        assertEquals(expected, exploring().details)
        mem.putFloat(hero + 0xf70, .85f).putFloat(hero + 0xf74, -.9f).putFloat(hero + 0xf88, .3f)
        vector(rules + 5 * 0xb8 + 0x98, 0x3b200, 12)
        mem.putFloat(hero + 0xbb4, .05f).putFloat(hero + 0xf8c, .99f) // 陷阱修正与美德无关
        mem.putFloat(0x3b208, .25f)
        mem.putInt(hero + 0x13a0, 7)
        ptr(hero + 0x8e0, heroClass + 0xbf0)
        val moving = exploring()
        assertTrue(moving.moving)
        assertEquals(listOf(125, 0, 60, 60, 30, 65, 87), moving.details!!.resistances)
        assertEquals("30%", moving.details.virtuePercent)
        mem.putInt(other + 0x12a0, 14).putInt(other + 0x13a0, -1)
        ptr(battle + 0x3e8, other)
        assertEquals(HeroDetails(3, 0f, listOf(50, 60, 70, 70, 30, 50, 67), .25f), exploring().details)
        mem.putInt(other + 0x12a0, 70)
        assertEquals(1f, exploring().details!!.progress)
    }

    @Test fun virtueUsesContinuousResolveLiveBonusAndAfflictionNotCriticalSuccessBounds() {
        sheet()
        // 同一组输入在原版 0x9e5804–0x9e5870 上回放，比较判定阈值，不靠抽样次数猜概率。
        fun check(xp: Int, difficulty: Int, bonus: Float, percent: String) {
            mem.putInt(hero + 0x12a0, xp).putInt(quest + 0x118, difficulty).putFloat(hero + 0xbb4, bonus)
            assertEquals(percent, reader.snapshot(1)!!.details!!.virtuePercent)
        }
        check(13, 1, 0f, "25%")
        check(0, 1, 0f, "20%")
        check(11, 3, 0f, "22.5%")
        check(11, 5, .25f, "37.5%")
        check(2, 3, .05f, "20%")
        check(0, 6, 0f, "1%")
        check(12, 3, -.05f, "18.3%")
        check(12, 3, .99f, "95%")
        mem.putFloat(virtueRules + 0x14, .6f).putFloat(virtueRules + 0x18, .9f)
        mem.putFloat(difficultyTable + 4, .2f)
        check(48, 7, 0f, "20%") // 满经验条的六级英雄仍有一级差
        mem.put(hero + 0x127e, 1)
        check(0, 7, 0f, "40%")
    }

    @Test fun virtueUnknownResolvedOrPendingDoesNotInventAChanceOrDisableOtherStats() {
        sheet()
        fun detail() = reader.snapshot(2)!!.details!!
        for (offset in listOf(0x11b8, 0x11bc, 0x11c0, 0x11c4)) {
            mem.putInt(hero + offset, 5)
            assertNull(detail().virtuePercent)
            mem.putInt(hero + offset, 0)
        }
        mem.putFloat(hero + 0xbb4, Float.NaN)
        assertNull(detail().virtueChance)
        mem.putFloat(hero + 0xbb4, 0f)
        ptr(battle + 0x5250, 0)
        assertNull(detail().virtueChance)
        assertEquals(67, detail().resistances.last())
        assertTrue(reader.snapshot(2)!!.allows(BattleAction.Skill(0)))
        ptr(battle + 0x5250, quest)
        mem.putFloat(virtueRules + 0x20, 1.2f)
        assertNull(detail().virtueChance)
    }

    @Test fun classTraitWeightsOverrideOrdinaryVirtueRollAndDoNotGuessUnknownTraits() {
        sheet()
        fun chance() = reader.snapshot(1)!!.details!!.virtuePercent
        ptr(0x3c400, 0x3c500)
        mem.putInt(0x3c410, 8).putInt(0x3c414, 9)
        vector(0x3c500, 0x3d000, 0x200)
        mem.putInt(0x3d040, 123).putInt(0x3d04c, 8)
        mem.putInt(0x3d140, 456).putInt(0x3d14c, 9)
        mem.putInt(flags + 0x10, 456)
        assertEquals("100%", chance())
        vector(heroClass + 0x4e8, 0x3c600, 4)
        vector(heroClass + 0x500, 0x3c700, 4)
        mem.putFloat(0x3c600, 1f).putInt(0x3c700, 123).putFloat(heroClass + 0x518, 1f)
        assertEquals("0%", chance()) // 苦修者式唯一折磨结果，不应用普通 1% 下限
        vector(heroClass + 0x4e8, 0x3c600, 8)
        assertNull(chance())
        vector(heroClass + 0x500, 0x3c700, 8)
        mem.putFloat(0x3c604, 3f).putInt(0x3c704, 456).putFloat(heroClass + 0x518, 4f)
        assertEquals("75%", chance())
        mem.putInt(0x3c704, 789)
        assertNull(chance())
        mem.putInt(0x3c704, 456).putFloat(heroClass + 0x518, 0f)
        assertNull(chance())
    }

    @Test fun virtueHonorsBattleOnlyClassRestrictionAndForcedResults() {
        sheet()
        fun chance() = reader.snapshot(1)!!.details!!.virtuePercent
        mem.putInt(battle + 0x4f64, 12).putInt(heroClass + 0xd4, 98)
        ptr(0x3c420, 0x3c500)
        vector(0x3c500, 0x3d000, 0x168)
        mem.putInt(0x3d040, 12)
        vector(0x3d0e0, 0x3c700, 4)
        mem.putInt(0x3c700, 98)
        assertEquals("0%", chance())
        mem.put(0x3d0f8, 1)
        assertEquals("25%", chance())
        mem.put(0x3d0f8, 0).putInt(0x3c700, 97)
        assertEquals("25%", chance())
        mem.putInt(0x3c700, 98).put(flags + 7, 1)
        assertEquals("100%", chance())
        mem.put(flags + 8, 1)
        assertEquals("0%", chance())
        mem.put(flags + 7, 0).put(flags + 8, 0)
        corridor()
        assertEquals("25%", exploring().details!!.virtuePercent)
    }

    @Test fun deathDoorSpecialRulesAndPartialReadsDoNotFakeTheSheet() {
        sheet()
        mem.putFloat(hero + 0x1038, 0f).putInt(hero + 0x1268, 2)
        assertEquals(57, reader.snapshot(1)!!.details!!.resistances[6])
        mem.put(hero + 0x127e, 1).putFloat(hero + 0xf88, .6f)
        val special = reader.snapshot(2)!!.details!!
        assertEquals(6, special.level)
        assertNull(special.progress)
        assertEquals(95, special.resistances[6])
        string(rules, "wrong_id")
        mem.putFloat(hero + 0xf78, Float.NaN)
        vector(rules + 0xb8 + 0x98, 0x3b200, 5)
        assertEquals(listOf(null, null, null, 100, 30, 80, 95), reader.snapshot(3)!!.details!!.resistances)
        mem.put(hero + 0x127e, 0).putInt(0x3b104, 0)
        val partial = reader.snapshot(4)!!
        assertNull(partial.details)
        assertTrue(partial.allows(BattleAction.Skill(0)))
    }

    @Test fun cancelRequiresNativeSelectionAndMayLeaveStateThirtyWaitingForAnotherSkill() {
        corridor()
        sheet()
        ptr(battle + 0x4920, hero)
        select(1)
        val first = reader.raidState(1) as BattleSnapshot
        assertNull(first.details)
        assertTrue(first.canCancel)
        assertTrue(first.allows(BattleAction.Cancel))
        mem.putInt(display + 0x3590, 1)
        val blocked = reader.raidState(2) as BattleSnapshot
        assertFalse(blocked.canCancel)
        assertFalse(blocked.controlsReady)
        mem.putInt(display + 0x3590, 0).putFloat(battle + 0x5e94, 0f)
        select(7, heroClass + 0xbf0)
        assertTrue((reader.raidState(3) as BattleSnapshot).allows(BattleAction.Cancel))
        mem.putInt(hero + 0x13a0, -1)
        assertThrows(IllegalStateException::class.java) { reader.snapshot(4) }
        ptr(hero + 0x8e0, 0)
        val cleared = reader.raidState(5) as BattleSnapshot
        assertEquals(first.actor, cleared.actor)
        assertEquals(first.turn, cleared.turn)
        assertEquals(-1, cleared.selected)
        assertTrue(cleared.targets.isEmpty())
        assertNotNull(cleared.details)
        assertFalse(cleared.canCancel)
        assertTrue(cleared.controlsReady)
        assertFalse(cleared.allows(BattleAction.Cancel))
        assertTrue(cleared.allows(BattleAction.Skill(0)))
    }

    @Test fun interactionRequiresAnEligiblePropInReachAndReadyControls() {
        corridor()
        assertNull(exploring().interaction)
        mem.put(prop + 0x121, 1)
        val near = exploring()
        assertEquals(RaidInteraction(prop.toLong(), PropKind.CURIO), near.interaction)
        assertTrue(near.allows(BattleAction.Interact))
        mem.putFloat(prop + 0xe0, 1071f)
        assertNull(exploring().interaction)
        mem.putFloat(prop + 0xe0, 960f).put(prop + 0x123, 0)
        assertNull(exploring().interaction)
        mem.put(prop + 0x123, 1).putInt(controller + 0x178, 3)
        assertNull(exploring().interaction)
        mem.putInt(controller + 0x178, 2).putLong(display + 0x2e10, 1)
        assertNull(exploring().interaction)
        mem.putLong(display + 0x2e10, 0).put(prop + 0x10, 0)
        assertNull(exploring().interaction)
    }

    @Test fun pauseAndMenuTransitionsHideAnOtherwiseActiveCurio() {
        corridor()
        mem.put(prop + 0x121, 1)
        for (layer in 5..8) {
            vector(0x37000 + layer * 24, 0x37100, 16)
            ptr(0x37100, 0x37200)
            ptr(0x37108, 0x37300)
            for (state in listOf(2, 4, 6)) {
                mem.putInt(0x37300 + 0x50, state)
                assertNull(exploring().interaction)
            }
            mem.putInt(0x37300 + 0x50, 0)
            assertTrue(exploring().allows(BattleAction.Interact))
        }
        vector(display + 0x13e0, 0x37000, 8 * 24)
        assertNull(exploring().interaction)
    }

    @Test fun interactionOnlyDoesNotReadBattleSkills() {
        intercept = { check(it != skill.toLong() && it != heroClass + 0xbd8L) }
        assertEquals(RaidState.Waiting, reader.raidState(3, BattleLayout.OFF))
        corridor()
        mem.put(prop + 0x121, 1)
        mem.putFloat(hero + 0xa70, -1f).putFloat(prop + 0xe0, 200f)
        for (layout in listOf(BattleLayout.OFF, BattleLayout.WHEEL_RIGHT, BattleLayout.WHEEL_LEFT)) {
            val walk = reader.raidState(4, layout) as ExploreSnapshot
            assertEquals(RaidInteraction(prop.toLong(), PropKind.CURIO, onLeft = true), walk.interaction)
            assertEquals(RaidOperation.INTERACT, walk.command(BattleAction.Interact)?.operation)
            assertFalse(walk.canMove)
            assertNull(walk.details)
        }
        mem.putInt(hero + 0x13a0, 7)
        ptr(hero + 0x8e0, heroClass + 0xbf0)
        assertNull((reader.raidState(5, BattleLayout.OFF) as ExploreSnapshot).interaction)
        mem.putInt(battle + 0x5098, MEAL_PHASE)
        assertEquals(RaidState.Exploring, reader.raidState(6, BattleLayout.OFF))
    }

    @Test fun roomIdolAfterVictoryRetainsTheLastSkillButDoesNotAllowReordering() {
        corridor()
        mem.putInt(area + 0x1c, 0)
        vector(area, tiles, 0xc8)
        mem.putInt(tiles + 0xa0, 7).put(prop + 0x121, 1).putFloat(prop + 0xe0, 1035f)
        val chosen = skill + 0x530
        select(1, chosen)
        assertTrue(reader.raidState(1) is BattleSnapshot)
        mem.putInt(battle + 0x4ac0, 0)
        for (overlay in 1..3) {
            mem.putInt(display + 0x2b70, overlay)
            assertNull(exploring().interaction)
        }
        mem.putInt(display + 0x2b70, 0)
        for (layout in BattleLayout.entries) {
            val walk = reader.raidState(5, layout) as ExploreSnapshot
            assertNotNull(InteractionButton.place(walk, 1920f, 240, 0, 2160, 1080))
            val request = walk.command(BattleAction.Interact)!!
            assertEquals(hero, request.actor)
            assertEquals(1, request.selected)
            assertEquals(56, request.key)
            assertEquals(prop.toLong(), request.prop)
            assertFalse(walk.allows(BattleAction.Move))
            assertFalse(walk.allows(BattleAction.Hero(other)))
        }
        val retained = exploring()
        ptr(hero + 0x8e0, skill)
        assertNull(retained.confirmed(exploring()))
        mem.put(skill + 0x521, 1)
        assertNull(exploring().interaction)
        mem.put(skill + 0x521, 0).putInt(prop + 0xc, 2)
        assertNull(exploring().interaction)
        mem.putInt(prop + 0xc, 1).putLong(prop, base + 0x116caf8)
        assertEquals(PropKind.DOOR, exploring().interaction?.kind)
        mem.putInt(hero + 0x13a0, MAX_NATIVE_SKILLS)
        assertNull(exploring().interaction)
        mem.putInt(hero + 0x13a0, 1)
        ptr(hero + 0x8e0, 0x37500) // 无效的当前技能，装备列表仍完整
        assertNull(exploring().interaction)
        ptr(hero + 0x8e0, 0)
        assertNull(exploring().interaction)
    }

    @Test fun trapsNeedActualCollisionAndDoorsHaveSeparateEndpointRules() {
        corridor()
        mem.putInt(prop + 0xc, 2).put(prop + 0x121, 1)
        assertEquals(PropKind.TRAP, exploring().interaction?.kind)
        mem.putFloat(prop + 0x104, 401f)
        assertNull(exploring().interaction)
        mem.putLong(prop, base + 0x116caf8).putInt(prop + 0xc, 1).put(prop + 0x121, 0)
        mem.putFloat(prop + 0x104, 0f).putFloat(prop + 0xe0, 1440f)
        mem.putFloat(prop + 0x10c, 1080f).putFloat(prop + 0x110, 1800f)
        mem.putFloat(prop + 0xfc, 1320f).putFloat(prop + 0x100, 1560f)
        assertNull(exploring().interaction)
        mem.putFloat(battle + 0x294, 1320f).putFloat(hero + 0xa64, 1500f)
        assertEquals(PropKind.DOOR, exploring().interaction?.kind)
        mem.putFloat(hero + 0xa64, 1801f)
        assertNull(exploring().interaction)
    }

    @Test fun obstacleNeverOffersInteractionEvenOnApproachToItsBlockedTile() {
        corridor()
        mem.putInt(prop + 0xc, 3).putFloat(prop + 0xe0, 1515f).put(prop + 0x121, 1)
        mem.putFloat(hero + 0xa64, 1234f).putFloat(battle + 0x294, 1054f)
        assertNull(exploring().interaction)
        mem.putInt(tiles + 0xc8 * 2 + 0xa0, 4)
        assertNull(exploring().interaction)
        assertFalse(exploring().allows(BattleAction.Interact))
        mem.putFloat(battle + 0x294, 1090f)
        assertNull(exploring().interaction)
        mem.putFloat(battle + 0x294, 1000f)
        assertNull(exploring().interaction)
    }

    @Test fun sevenSlotsThenModeChangeKeepsNativeIndexAndIcon() {
        select(6)
        val full = reader.snapshot(10)!!
        assertEquals(7, full.skills.size)
        assertTrue(full.allows(BattleAction.Skill(6)))
        assertTrue(full.allows(BattleAction.Pass))
        assertEquals(listOf(hero, other), full.party)
        assertEquals(61, full.skills[full.selected].key)
        mem.putInt(battle + 0x4f68, 2)
        assertFalse(reader.snapshot(10)!!.allows(BattleAction.Pass))
        mem.putInt(battle + 0x4f68, -1)
        // 模式键在无符号树的右子节点。隐藏第 2 个按钮，第 3 个没有学习。
        mem.putInt(hero + 0x11b0, -1)
        ptr(skill + 0x3c0, 0x30000)
        mem.putLong(skill + 0x3c8, 2L)
        ptr(0x30008, 0x30040)
        mem.putInt(0x3001c, 1).putInt(0x3005c, -1)
        ptr(skill + 0x530 + 0x3c0, 0x30080)
        mem.putLong(skill + 0x530 + 0x3c8, 1L).putInt(0x22108, -1)
        select(4, skill + 6 * 0x530)
        val reduced = reader.snapshot(11)!!
        assertEquals(listOf("skill_0", "skill_3", "skill_4", "skill_5", "skill_6"), reduced.skills.map { it.id })
        assertEquals("icon_1", reduced.skills[reduced.selected].icon)
        assertTrue(reduced.allows(BattleAction.Skill(4)))
        assertTrue(reduced.allows(BattleAction.Pass))
        assertEquals(-1, reduced.mode)
        assertEquals(61, reduced.skills[reduced.selected].key)
    }

    @Test fun skillsMoveAndPassUseTheVectorLimitEvenWithMoreThanSevenSlots() {
        for (count in listOf(10, 64)) {
            vector(hero + 0x1340, 0x22000, count * 4)
            repeat(count) { mem.putInt(0x22000 + 4 * it, it % 7) }
            select(count - 1, skill + (count - 1) % 7 * 0x530)
            val full = reader.snapshot(1)!!
            assertEquals(count, full.skills.size)
            assertTrue(full.allows(BattleAction.Skill(count - 1)))
            assertTrue(full.allows(BattleAction.Move))
            assertTrue(full.allows(BattleAction.Pass))
            corridor()
            ptr(hero + 0x8e0, 0)
            assertTrue(exploring().allows(BattleAction.Move))
        }
        vector(hero + 0x1340, 0x22000, 65 * 4)
        select(0)
        assertThrows(IllegalArgumentException::class.java) { reader.snapshot(2) }
    }

    @Test fun friendlySkillsCanTargetCasterAndHighlightedAlliesAccordingToTheCurrentMask() {
        for (address in listOf(skill, skill + 0x530)) {
            mem.put(address + 0x90, 1).put(address + 0x3af, 1)
        }
        mem.putInt(skill + 0x3a8, 3).putInt(skill + 0x530 + 0x3a8, 2).put(other + 0xf5, 1)
        select(0)
        val both = reader.snapshot(1)!!
        assertTrue(both.allows(BattleAction.Target(hero)))
        assertTrue(both.allows(BattleAction.Target(other)))
        assertEquals(listOf(hero, other), both.party)
        select(1)
        assertEquals(other, reader.snapshot(2)!!.targets.single { it.enabled }.guid)
        select(0)
        mem.putInt(skill + 0x3a8, 0x10f).put(hero + 0xf5, 1).put(skill + 0x3af, 0)
        assertEquals(other, reader.snapshot(3)!!.targets.single { it.enabled }.guid)
        mem.put(hero + 0xf5, 0).put(skill + 0x3af, 1)
        val group = reader.snapshot(4)!!
        assertTrue(group.area && group.targets.all { it.enabled })
        mem.putInt(skill + 0x3a8, 1)
        assertEquals(hero, reader.snapshot(5)!!.targets.single { it.enabled }.guid)
        mem.putInt(skill + 0x3a8, 15).putInt(skill + 0x98, 1)
        ptr(hero + 0x1190, 0x30100)
        mem.putInt(0x3011c, 55).putInt(0x30120, 1)
        assertFalse(reader.snapshot(6)!!.targets.any { it.enabled })
        select(-1, 0)
        assertTrue(reader.snapshot(7)!!.targets.isEmpty())
    }

    @Test fun selfHealAndMoveDoNotShareTheEnemyFlag() {
        select(0)
        mem.put(skill + 0x90, 1).putInt(skill + 0x3a8, 15).put(other + 0xd5, 1).put(other + 0x115, 1)
        assertFalse(reader.snapshot(1)!!.targets.any { it.enabled })
        mem.put(other + 0xf5, 1)
        assertEquals(other, reader.snapshot(2)!!.targets.single { it.enabled }.guid)
        mem.putInt(skill + 0x3a8, 0).put(skill + 0x3ae, 1).put(skill + 0x3af, 1)
        val self = reader.snapshot(3)!!
        assertEquals(hero, self.targets.single { it.enabled }.guid)
        assertTrue(self.allows(BattleAction.Target(hero)))
        mem.put(skill + 0x3af, 0)
        assertFalse(reader.snapshot(3)!!.targets.any { it.enabled })
        mem.put(other + 0xf5, 0)
        select(7, heroClass + 0xbf0)
        assertEquals(other, reader.snapshot(4)!!.targets.single { it.enabled }.guid)
    }

    @Test fun battleAndTurnLimitsGrayOutSlotsWithoutRemovingThem() {
        mem.putInt(skill + 0x94, 1).putInt(skill + 0x530 + 0x98, 2)
        vector(battle + 0x4980, 0x30000, 0x88)
        mem.putInt(0x30028, 55).putInt(0x30078, 2).putInt(0x3007c, 0)
        ptr(hero + 0x1190, 0x30100)
        mem.putInt(0x3011c, 56).putInt(0x30120, 2)
        assertEquals(listOf(false, false, true), reader.snapshot(5)!!.skills.take(3).map { it.enabled })
        mem.putInt(battle + 0x48f8, 3)
        assertEquals(listOf(true, false, true), reader.snapshot(6)!!.skills.take(3).map { it.enabled })
    }

    @Test fun currentHpThresholdUsesUnroundedBuffedMaximum() {
        string(hero + 0x768, "max_hp")
        mem.putInt(hero + 0x790, 1).putFloat(hero + 0x7cc, 500f)
        vector(hero + 0x798, 0x31000, 8)
        vector(hero + 0x7b0, 0x31008, 4)
        mem.putFloat(0x31000, 20f).putFloat(0x31004, 100f).putFloat(0x31008, .25f)
        mem.putFloat(hero + 0x1038, 10f).put(skill + 0x459, 1).putFloat(skill + 0x460, .4f)
        val ready = reader.snapshot(1)!!
        assertEquals(25, ready.actor.maxHp)
        assertTrue(ready.skills.first().enabled)
        mem.putFloat(hero + 0x1038, 10.01f)
        assertFalse(reader.snapshot(2)!!.skills.first().enabled)
    }

    @Test fun invalidMonsterProjectionOnlyDisablesPreview() {
        select(0)
        mem.put(enemy + 0xd5, 1)
        val target = BattleAction.Target(12)
        val initial = reader.snapshot(1)!!
        assertEquals(1210, initial.previewX(target))
        mem.putFloat(enemy + 0x60, Float.NaN)
        val fresh = reader.snapshot(1)!!
        assertSame(fresh, initial.confirmed(fresh))
        assertTrue(fresh.allows(target))
        assertNull(fresh.previewX(target))
    }

    @Test fun areaCorpseAndDisappearanceFollowEngineNotHp() {
        select(0)
        mem.putInt(skill + 0x3a8, 0x10f).put(enemy + 0xd5, 1)
        val attack = reader.snapshot(1)!!
        assertTrue(attack.area && !attack.friendly)
        assertTrue(attack.targets.single().enabled)
        assertFalse(attack.targets.single().corpse) // HP 是 0，但怪物类还没有替换
        string(monsterClass + 8, "corpse_large_A")
        mem.putFloat(enemy + 0x1038, 15f).put(enemy + 0xd5, 0)
        val corpse = reader.snapshot(2)!!.targets.single()
        assertEquals("giant_A", corpse.id)
        assertTrue(corpse.corpse && !corpse.enabled && corpse.size == 2 && corpse.hp == 15)
        vector(battle + 0x4888, 0x15200, 0)
        assertTrue(reader.snapshot(3)!!.targets.isEmpty())
    }

    @Test fun blocksAnimationsEnemyTurnOverridesAndConcurrentChange() {
        mem.putInt(battle + 0x4ac0, 33)
        assertNull(reader.snapshot(1))
        select(0)
        ptr(0x15100, enemy)
        assertNull(reader.snapshot(2))
        ptr(0x15100, hero)
        mem.put(battle + 0x48fc, 1)
        assertNull(reader.snapshot(3))
        mem.put(battle + 0x48fc, 0)
        intercept = { if (it == skill.toLong()) mem.putInt(battle + 0x4ac0, 31) }
        assertNull(reader.snapshot(4))
    }

    @Test fun corruptVectorsAndStaleButtonMappingsAreRejected() {
        select(1, skill)
        assertThrows(IllegalStateException::class.java) { reader.snapshot(1) }
        ptr(hero + 0x1348, 0x22003)
        assertThrows(IllegalArgumentException::class.java) { reader.snapshot(2) }
    }
}
