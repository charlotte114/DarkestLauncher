package moe.ddlauncher.battle

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class BattleUnit(
    val guid: Int, val id: String, val rank: Int, val size: Int,
    val hp: Int, val maxHp: Int, val enabled: Boolean, val corpse: Boolean,
    val x: Int, // 逻辑画布上的位置，仅用于探索按钮和怪物预览，无法投影时为 0
    val monsterClass: Long = 0, // 同一 GUID 可能在原地变为尸体，只用于比对
)

internal data class BattleSkill(
    val id: String, val icon: String, val enabled: Boolean, val key: Int = 0, val info: SkillInfo? = null,
)

internal data class Opponent(val guid: Int, val rank: Int, val size: Int, val type: Long, val corpse: Boolean)

/** 副本内只允许对当前已确认的 RaidInput 操作；加载、演出和读不到队伍时保留面板。 */
internal sealed interface RaidState {
    data object Outside : RaidState
    data object Exploring : RaidState
    data object Waiting : RaidState
}

internal sealed interface RaidInput : RaidState {
    val version: Int
    val torch: TorchState?
    val details: HeroDetails?
}

internal data class TorchState(val light: Int, val enabled: Boolean)

internal data class ExploreSnapshot(
    val party: List<BattleUnit>, val selected: Int, // 选中者 GUID，不是站位
    val moving: Boolean, val canMove: Boolean, val moveSlot: Int,
    val area: Long, val interaction: RaidInteraction?, override val torch: TorchState?, override val version: Int,
    val animationMs: Long? = null, override val details: HeroDetails? = null, val camp: CampState? = null,
    val mode: Int = 0,
) : RaidInput

internal data class BattleSnapshot(
    val actor: BattleUnit, val skills: List<BattleSkill>, val selected: Int,
    val targets: List<BattleUnit>, val moveEnabled: Boolean, val passEnabled: Boolean,
    val friendly: Boolean, val area: Boolean, val round: Int, val turn: Int, override val version: Int,
    override val torch: TorchState? = null, override val details: HeroDetails? = null,
    val canCancel: Boolean = false, val mode: Int = 0, val party: List<Int> = emptyList(),
    val controlsReady: Boolean = true, val selectionSource: Int = version,
    val opponents: List<Opponent> = emptyList(),
) : RaidInput

internal sealed interface BattleAction {
    data class Skill(val index: Int) : BattleAction
    data class Target(val guid: Int) : BattleAction
    data object Move : BattleAction
    data object Pass : BattleAction
    data object Cancel : BattleAction
    data class Hero(val guid: Int) : BattleAction
    data class Meal(val index: Int) : BattleAction
    data class CampSkill(val index: Int) : BattleAction
    data object CampCancel : BattleAction
    data object Rest : BattleAction
    data object Interact : BattleAction
    data object Torch : BattleAction
}

internal fun ByteBuffer.string(i: Int, max: Int = 64): String {
    var end = i
    while (end < i + max && get(end) != 0.toByte()) end++
    require(end < i + max)
    return String(array(), i, end - i, Charsets.UTF_8)
}

/** 仅由事件线程调用。未完成的 vector、无效角色或短读一律废弃整份快照，绝不压紧错误槽位。 */
internal class BattleReader(
    private val base: Long, wheel: Boolean = true, private val read: (Long, Int) -> ByteArray,
) {
    private var lastBattle = 0L
    private var lastRound = 0
    private val living = mutableMapOf<Int, String>()
    private fun block(at: Long, bytes: Int): ByteBuffer {
        require(at in 0x10000L..0x0000ffffffffffffL && bytes in 1..0x5000)
        return ByteBuffer.wrap(read(at, bytes).also { check(it.size == bytes) }).order(ByteOrder.LITTLE_ENDIAN)
    }
    private val controls = RaidControls(base, ::block)
    private val details = HeroDetailsReader(base, ::block)
    private val skillInfo = if (wheel) SkillInfoReader(base, ::block) else null
    private val campReader = CampReader(base, ::block)

    // 姿态集合和计数表都以无符号 ID 为键。只读查找，不能在事件线程调用引擎的分配器。
    private fun find(root: Long, key: Int): Long? {
        var node = root
        repeat(32) {
            if (node == 0L) return null
            val data = block(node, 32)
            val id = data.getInt(0x1c)
            if (id == key) return node
            node = data.ptr(if (id.toUInt() < key.toUInt()) 8 else 0)
        }
        error("异常的技能索引树")
    }

    private data class Slot(
        val address: Long, val skill: BattleSkill, val mask: Int, val friendly: Boolean,
        val selfOnly: Boolean, val allowsSelf: Boolean,
    )

    // 与原生面板 0xb0e8f0 使用同一份引擎记录。只有存在每回合次数限制时才读取历史，
    // 不能用侧栏自身的点击计数：行动可能被拒绝，也可以从原生底栏施放。
    private fun turnUses(battle: ByteBuffer): Map<Int, Int> = buildMap {
        val round = battle.getInt(0x48f8)
        val turn = battle.getInt(0x48f0)
        val stride = 0x88
        val records = battle.vector(0x4980, stride, 4096)
        for (chunk in records.chunked(128)) {
            val data = block(chunk.first(), stride * chunk.size)
            for (i in chunk.indices) {
                val at = i * stride
                if (data.getInt(at + 0x78) != round || data.getInt(at + 0x7c) != turn) continue
                val key = data.getInt(at + 0x28)
                put(key, (get(key) ?: 0) + 1)
            }
        }
    }

    // GetCombatSkillsVector (0xb4d7d0)：未学习 / 姿态不匹配的按钮不存在，已用尽的按钮只置灰。
    private fun skills(hero: ByteBuffer, actor: BattleUnit, battle: ByteBuffer): List<Slot> {
        val uses by lazy(LazyThreadSafetyMode.NONE) { turnUses(battle) }
        val mode = hero.getInt(0x11b0)
        val levels = hero.vector(0x1358, 4, 256)
        val cls = hero.ptr(0x1298)
        val groups = block(cls + 0xbd8, 24).vector(0, 24, 256)
        val info = if (battle.getInt(0x4ac0) != 0) skillInfo?.forHero(cls) else null
        return hero.vector(0x1340, 4, MAX_NATIVE_SKILLS).mapNotNull { index ->
            val idx = block(index, 4).getInt(0)
            val level = block(levels[idx], 4).getInt(0)
            if (level < 0) return@mapNotNull null
            val addr = block(groups[idx], 24).vector(0, 0x530, 128)[level]
            val s = block(addr, 0x530)
            check(s.ptr(0) == base + 0x1159988)
            if (mode != 0 && s.getLong(0x3c8) != 0L && find(s.ptr(0x3c0), mode) == null) return@mapNotNull null
            val key = s.getInt(0x4c)
            val perTurn = s.getInt(0x94)
            val usable = battle.getInt(0x4ac0) != 0 && s.getInt(0x3a4) and (1 shl (actor.rank - 1)) != 0 &&
                (perTurn == 0 || (uses[key] ?: 0) < perTurn) && meetsLimits(hero, s, key)
            // +0x90 是当前技能选择友方的分支；+0x481 在炉光等群攻中也可能为 0。
            val friendly = s.get(0x90).toInt() == 1
            val skill = BattleSkill(s.string(8), s.string(0x4d0), usable, key, info?.invoke(s, level))
            Slot(addr, skill, s.getInt(0x3a8), friendly,
                selfOnly = s.get(0x3ae).toInt() and 1 != 0, allowsSelf = s.get(0x3af).toInt() and 1 != 0)
        }
    }

    private fun meetsLimits(hero: ByteBuffer, skill: ByteBuffer, key: Int): Boolean {
        val perBattle = skill.getInt(0x98)
        if (perBattle != 0) {
            val node = find(hero.ptr(0x1190), key)
            val used = if (node == null) 0 else block(node + 0x20, 4).getInt(0)
            if (used !in 0 until perBattle) return false
        }
        if (skill.get(0x459).toInt() == 1) {
            val ratio = hero.getFloat(0x1038) / maxHp(hero)
            if (ratio !in skill.getFloat(0x45c)..skill.getFloat(0x460)) return false
        }
        return true
    }

    // 对应 Hero::更新属性 0xb3e4c0 起的 max_hp 计算，叠加有效来源的固定值和百分比。
    private fun maxHp(actor: ByteBuffer): Float {
        if (actor.string(0x768, 32) != "max_hp") return 0f
        val mask = actor.getInt(0x790)
        fun sum(offset: Int): Float {
            val values = actor.vector(offset, 4, 32)
            if (values.isEmpty()) return 0f
            val data = block(values.first(), values.size * 4)
            var result = 0f
            for (i in values.indices) if (mask and (1 shl i) != 0) result += data.getFloat(i * 4)
            return result
        }
        val flat = sum(0x798)
        val hp = (flat + flat * sum(0x7b0)).coerceIn(actor.getFloat(0x7c8), actor.getFloat(0x7cc))
        return if (hp.isFinite() && hp > 0) hp else 0f
    }

    private fun unit(data: ByteBuffer, hero: Boolean, rank: Int, moving: Boolean = false): BattleUnit {
        check(data.ptr(0) == base + if (hero) 0x11695c8 else 0x116b2c0)
        val classAddress = data.ptr(if (hero) 0x1298 else 0x13e0)
        val cls = block(classAddress, 0xe0)
        check(cls.ptr(0) == base + if (hero) 0x11597c0 else 0x1159ca0)
        val guid = data.getInt(if (hero) 0x12f4 else 0x1294)
        val id = cls.string(8)
        val corpse = !hero && (id == "corpse" || id.startsWith("corpse_"))
        val size = if (hero) 1 else cls.getInt(0xd8)
        require(size in 1..4 && rank + size <= 5)
        val hp = data.getFloat(0x1038)
        val x = data.getFloat(0x60)
        require(hp.isFinite())
        // Actor+0x70 是高亮类别。引擎在每次绘制前清空，+0xb5 + 0x20*i 才是已提交的显示标记。
        val flag = when { !hero -> 0xd5; moving -> 0x115; else -> 0xf5 }
        return BattleUnit(guid, if (corpse) living[guid] ?: id else id, rank, size,
            ceil(hp).toInt().coerceAtLeast(0), maxHp(data).roundToInt(), data.get(flag).toInt() == 1, corpse,
            if (x.isFinite()) x.roundToInt() else 0, if (hero) 0 else classAddress)
    }

    // 0x8efd98 提交应用状态；0x11488f0 的第 8 项是 as_raid_update。Battle 对象在探索中
    // 也存在，不能靠非空指针判定战斗，更不能靠有没有可操作的英雄判定是否在副本。
    fun raidState(version: Int, layout: BattleLayout = BattleLayout.SIDEBAR): RaidState {
        val app = block(base + 0xb1a8cde4L, 8)
        val entering = app.getInt(0) == 8
        val active = app.getInt(4) == 8
        if (!entering && !active) return reset(RaidState.Outside)
        val battle = block(base + 0xb1a23990L, 8).ptr(0)
        if (battle == 0L) return reset(RaidState.Outside)
        if (!active || !entering) return RaidState.Waiting
        return when (block(battle + 0x4ac0, 4).getInt(0)) {
            0 -> {
                reset(RaidState.Exploring)
                exploration(version, battle, sidebar = layout == BattleLayout.SIDEBAR) ?: RaidState.Exploring
            }
            29, 30 -> if (layout == BattleLayout.OFF) RaidState.Waiting else
                snapshot(version, battle)?.let { controls.battle(battle, it) } ?: RaidState.Waiting
            else -> RaidState.Waiting
        }
    }

    private fun exploration(version: Int, raid: Long, sidebar: Boolean): ExploreSnapshot? {
        val b = block(raid, 0x4ac4)
        val area = block(raid + 0x5560, 8).ptr(0)
        if (area == 0L || b.getInt(0x4ac0) != 0) return null
        val heroes = b.vector(0x10, 8, ROWS).map { block(it, 8).ptr(0) }
        val index = heroes.indexOf(b.ptr(0x3e8))
        if (index < 0 || heroes.distinct().size != heroes.size) return null
        val actors = heroes.map { block(it, 0x13e8) }
        val actor = actors[index]
        val header = block(raid + 0x5098, 24)
        val phase = header.getInt(0)
        if (!sidebar && phase != 0) return null
        val party = actors.mapIndexed { i, h -> unit(h, true, i + 1, moving = phase == 0) }
        check(party.distinctBy { it.guid }.size == party.size)
        // 只有双侧栏要知道换位槽在第几项。门和奇物不依赖 MOD 技能表。
        val slot = if (sidebar && phase == 0) skills(actor, party[index], b).size else 0
        val chosen = actor.ptr(0x8e0)
        val moving = phase == 0 && chosen == actor.ptr(0x1298) + 0xbf0
        val selected = actor.getInt(0x13a0)
        val validSelection = selected == (if (moving) slot else -1)
        val status = if (phase == 0) controls.explore(raid, area, b.getFloat(0x294), actors.first(), moving)
            else controls.camp(phase)
        val camp = if (phase == 0) null else campReader.read(header, b, actors, index, status.ready)
        val ready = camp == null && validSelection && status.ready
        val members = party.map { unit ->
            val enabled = if (camp == null) ready && (!moving || unit.enabled)
                else camp.ready && phase == SKILL_PHASE &&
                    (camp.selected == -1 || unit.guid != party[index].guid && unit.enabled)
            unit.copy(enabled = enabled)
        }
        val canMove = ready && party.size > 1 && slot in 1..MAX_NATIVE_SKILLS
        val interaction = status.interaction?.let { interactionAfterBattle(it, selected, chosen) }
        val sheet = if (sidebar && camp == null) details.read(actor, raid, inBattle = false) else null
        val after = block(raid + 0x10, 24)
        if (block(base + 0xb1a23990L, 8).ptr(0) != raid || block(raid + 0x4ac0, 4).getInt(0) != 0 ||
            block(raid + 0x5560, 8).ptr(0) != area || block(raid + 0x3e8, 8).ptr(0) != heroes[index] ||
            after.vector(0, 8, ROWS).map { block(it, 8).ptr(0) } != heroes ||
            block(raid + 0x5098, 8).getLong(0) != header.getLong(0) ||
            block(heroes[index] + 0x13a0, 8).getLong(0) != actor.getLong(0x13a0) ||
            interaction != null && block(heroes[index] + 0x8e0, 8).ptr(0) != chosen) return null
        return ExploreSnapshot(members, party[index].guid, moving, canMove, slot, area,
            interaction, status.torch, version, status.animationMs, sheet, camp,
            mode = actor.getInt(0x11b0))
    }

    // 最后一击后英雄可能仍选着战斗技能。原版允许操作门和奇物，保留槽和键供游戏线程复核。
    private fun interactionAfterBattle(prop: RaidInteraction, selected: Int, chosen: Long): RaidInteraction? {
        if (selected == -1) return prop
        if (prop.kind == PropKind.TRAP || selected !in 0 until MAX_NATIVE_SKILLS || chosen == 0L) return null
        val skill = block(chosen, 0x522)
        if (skill.ptr(0) != base + 0x1159988 || skill.get(0x521).toInt() != 0) return null
        return prop.copy(retainedSlot = selected, retainedKey = skill.getInt(0x4c))
    }

    private fun reset(state: RaidState): RaidState {
        living.clear()
        lastBattle = 0L
        lastRound = 0
        return state
    }

    fun snapshot(version: Int): BattleSnapshot? = snapshot(version, block(base + 0xb1a23990L, 8).ptr(0))

    private fun snapshot(version: Int, battle: Long): BattleSnapshot? {
        if (battle == 0L) return null
        val b = block(battle, 0x4ac4)
        val state = b.getInt(0x4ac0)
        // 特殊演出可覆盖全场高亮，d5d5c8 只测试这一个标志位，相邻字节并非布尔量。
        if (state !in 29..30 || b.get(0x48fc).toInt() and 1 != 0) return null
        val round = b.getInt(0x48f8)
        val turn = b.getInt(0x48f0)
        val entry = b.vector(0x4870, 24, 128).getOrNull(turn) ?: return null
        val active = block(entry, 8).ptr(0)
        val heroes = b.vector(0x10, 8, 4).map { block(it, 8).ptr(0) }
        val rank = heroes.indexOf(active) + 1
        if (rank == 0 || active != b.ptr(0x3e8)) return null // 敌方回合可能残留上一位英雄
        val hero = block(active, 0x13e8)
        val actor = unit(hero, true, rank)
        val slots = skills(hero, actor, b)
        // 取消后 30 的更新分支 (0xd6e0d4) 遇到空技能会等待，不一定先切回 29。
        val selected = if (state == 30) hero.getInt(0x13a0).also { check(it in -1..slots.size) } else -1
        val skill = slots.getOrNull(selected)
        val move = selected == slots.size
        val chosen = hero.ptr(0x8e0)
        if (move) check(chosen == hero.ptr(0x1298) + 0xbf0)
        else if (selected != -1) check(skill != null && skill.address == chosen)
        else if (state == 30) check(chosen == 0L)
        val sheet = if (selected == -1) details.read(hero, battle, inBattle = true) else null
        val friendly = move || skill?.friendly == true
        if (lastBattle != battle || round < lastRound) living.clear()
        var nextRank = 1
        val enemies = b.vector(0x4888, 8, 4).map {
            val data = block(block(it, 8).ptr(0), 0x13e8)
            unit(data, false, nextRank).also { enemy -> nextRank += enemy.size }
        }
        val targets = when {
            selected < 0 -> emptyList() // 仍记录存活怪物以识别后续尸体，不暴露旧的目标热区。
            !friendly -> enemies
            // 0xd5c0b8 跳过施法者高亮。0x9cf8f0 单独判断仅限自身，普通友方技能还要匹配站位。
            else -> heroes.mapIndexed { i, addr ->
                val target = unit(if (addr == active) hero else block(addr, 0x13e8), true, i + 1, move)
                val enabled = when {
                    skill == null -> target.enabled // 移动使用 +0x115
                    !skill.skill.enabled -> false
                    skill.selfOnly -> addr == active && skill.allowsSelf
                    skill.mask and (1 shl i) == 0 -> false
                    addr == active -> skill.allowsSelf
                    else -> target.enabled
                }
                target.copy(enabled = enabled)
            }
        }
        check(targets.distinctBy { it.guid }.size == targets.size)
        val party = if (friendly) targets.map { it.guid } else heroes.map {
            if (it == active) actor.guid else block(it + 0x12f4, 4).getInt(0)
        }
        check(party.distinct().size == party.size)
        // 事件处理与引擎并行，读完再核对根、回合与选择；正在销毁/换位的快照不可点击。
        if (block(base + 0xb1a23990L, 8).ptr(0) != battle || block(battle + 0x4ac0, 4).getInt(0) != state ||
            block(battle + 0x48f0, 4).getInt(0) != turn || block(entry, 8).ptr(0) != active ||
            block(battle + 0x3e8, 8).ptr(0) != active || block(active + 0x8e0, 8).ptr(0) != chosen ||
            block(active + 0x13a0, 4).getInt(0) != hero.getInt(0x13a0)) return null
        lastBattle = battle
        lastRound = round
        living.keys.retainAll(enemies.map { it.guid }.toSet())
        for (enemy in enemies) if (!enemy.corpse) living[enemy.guid] = enemy.id
        return BattleSnapshot(actor, slots.map { it.skill }, selected, targets,
            moveEnabled = heroes.size > 1, passEnabled = block(battle + 0x4f68, 4).getInt(0) == -1,
            friendly, ((skill?.mask ?: 0) and 0x100) != 0, round, turn, version, details = sheet,
            mode = hero.getInt(0x11b0), party = party,
            opponents = enemies.map { Opponent(it.guid, it.rank, it.size, it.monsterClass, it.corpse) })
    }
}
