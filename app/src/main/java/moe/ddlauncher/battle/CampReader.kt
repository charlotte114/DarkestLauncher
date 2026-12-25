package moe.ddlauncher.battle

import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** 只在扎营事件和用户操作时读取。许可取自 Overlay_Camp 与 Panel_Banner，而非探索/战斗技能。 */
internal class CampReader(
    private val base: Long, private val block: (Long, Int) -> ByteBuffer, private val controls: RaidControls,
) {
    // 只缓存技能键对应的组号，不跨快照保存引擎地址。每次使用都重新核对组、等级和键。
    private val indices = mutableMapOf<Int, Int>()

    fun read(header: ByteBuffer, raid: ByteBuffer, actors: List<ByteBuffer>, active: Int,
             status: RaidControls.Status): CampState {
        val phase = header.getInt(0)
        val points = header.getInt(4)
        val stress = actors.map { it.getFloat(0x1274).takeIf { n -> n in 0f..999f }?.roundToInt() }
        val idle = CampState(phase, points, stress)
        return try {
            when (phase) {
                MEAL_PHASE -> meal(idle, raid, actors, status.ready)
                SKILL_PHASE -> skills(idle, header.ptr(0x10), actors, active, status)
                else -> idle
            }
        } catch (_: Exception) { idle } // 异常映射时仍保留队伍，不借用探索热区。
    }

    private fun meal(idle: CampState, raid: ByteBuffer, actors: List<ByteBuffer>, ready: Boolean): CampState {
        // 0xcde144–0xcde4cc：食量修正逐人夹到非负数，求和后才乘各档系数并取整。
        val provisions = block(base + 0xb19fdc48, 4).getInt(0)
        check(provisions != 0)
        var food = 0
        for (address in raid.vector(0x228, 0x580, 128)) {
            val item = block(address, 0x48)
            val n = item.getInt(0)
            if (n > 0 && item.getInt(0x44) == provisions) food = Math.addExact(food, n)
        }
        var appetite = 0f
        for (hero in actors) appetite += (1f + hero.getFloat(0xbc4)).coerceAtLeast(0f)
        val tree = block(base + 0xb1a7d368, 16)
        val layout = block(base + 0xb1a23478, 8)
        check(tree.getLong(8) == 4L && layout.getFloat(0) == 148f && layout.getFloat(4) == 74f)
        val meals = List(4) { i ->
            val need = appetite * mealFactor(tree.ptr(0), i)
            check(need in 0f..9999f)
            val amount = (need + .5f).toInt()
            CampMeal(amount, ready && amount <= food)
        }
        return idle.copy(ready = ready, food = food, meals = meals)
    }

    private fun mealFactor(root: Long, option: Int): Float {
        var node = root
        repeat(4) {
            val entry = block(node, 0x24)
            val key = entry.getInt(0x1c)
            if (key == option) return entry.getFloat(0x20)
            node = entry.ptr(if (key < option) 8 else 0)
        }
        error("缺少用餐档位")
    }

    private fun skills(idle: CampState, root: Long, actors: List<ByteBuffer>, active: Int,
                       status: RaidControls.Status): CampState {
        check(idle.points >= 0)
        val hero = actors[active]
        val selected = hero.getInt(0x13a4) // 取消后 +0x13a8 仍可残留上一次的槽位。
        val taps = if (status.ready) controls.campTaps(status.campView, actors) else emptyMap()
        val ready = status.ready && taps.size == actors.size
        val layout = block(base + 0xb1a06abc, 12)
        val nativeLayout = layout.getFloat(0) == 280f && layout.getFloat(4) == 35f && layout.getFloat(8) == 76f
        val library = block(base + 0xb1a6cb38, 8).ptr(0)
        val groups = block(library, 24).vector(0, 24, 512)
        val individual = block(base + 0xb1963588, 4).getInt(0)
        check(individual != 0)
        fun equipped(h: ByteBuffer): List<CampSkill> {
            val slots = h.vector(0x1310, 4, 64)
            val levels = h.vector(0x1328, 4, 256)
            val keys = block(h.ptr(0x1298) + 0x1120, 24).vector(0, 4, 256)
            return slots.map { slot ->
                val index = block(slot, 4).getInt(0)
                val level = block(levels[index], 4).getInt(0)
                val key = block(keys[index], 4).getInt(0)
                val s = definition(groups, key, level)
                val cost = s.getInt(0x50).also { check(it >= 0) }
                val available = cost <= idle.points && used(root, h.getInt(0x12f4), key) < s.getInt(0x54).toUInt()
                // 0xd01bcc：只有存在 individual 效果的技能才需要选队友；其他技能点击即结算。
                val targeted = s.vector(0x58, 0xf8, 128).any { block(it + 0x40, 4).getInt(0) == individual }
                CampSkill(s.string(8), cost, targeted, available)
            }
        }
        val skills = equipped(hero)
        check(selected == -1 || skills.getOrNull(selected)?.let { it.targeted && it.enabled } == true)
        val mapped = nativeLayout && skills.size <= ROWS
        // 0xce0264：时间和人数都高于阈值、且全队仍有可用技能时，原版根本不注册就寝按钮。
        val threshold = block(base + 0xb1a7d61c, 8)
        val canRest = ready && selected == -1 && restLayout() &&
            (idle.points.toUInt() <= threshold.getInt(0).toUInt() || actors.size.toUInt() <= threshold.getInt(4).toUInt() ||
                skills.none { it.enabled } && actors.none { it !== hero && equipped(it).any { skill -> skill.enabled } })
        return idle.copy(ready = ready && (selected == -1 || mapped), selected = selected, heroTaps = taps,
            skills = skills.take(ROWS).map { it.copy(enabled = ready && mapped && it.enabled && (!it.targeted || actors.size > 1)) },
            canRest = canRest)
    }

    private fun restLayout(): Boolean {
        val layout = block(base + 0xb1a23534, 0x34)
        return layout.getFloat(0) == 732f && layout.getFloat(4) == 60f && layout.getFloat(0x24) == 35f &&
            layout.getFloat(0x28) == 0f && layout.getFloat(0x2c) == 0f && layout.getFloat(0x30) == 0f
    }

    private fun definition(groups: List<Long>, key: Int, level: Int): ByteBuffer {
        fun group(i: Int) = block(groups[i], 24).vector(0, 0x78, 128)
        val cached = indices[key]
        if (cached != null && cached in groups.indices) {
            val skill = block(group(cached)[level], 0x78)
            if (skill.getInt(0x48) == key) return skill
        }
        for (i in groups.indices) {
            val levels = group(i)
            val id = block(levels.first() + 0x48, 4).getInt(0)
            indices.putIfAbsent(id, i)
            if (id == key) {
                indices[key] = i
                return block(levels[level], 0x78).also { check(it.getInt(0x48) == key) }
            }
        }
        error("未知营地技能")
    }

    // 0xb39d34：树按 (英雄 GUID, 技能键) 无符号排序，同一技能在不同队员间不共享次数。
    private fun used(root: Long, guid: Int, key: Int): UInt {
        var node = root
        repeat(32) {
            if (node == 0L) return 0u
            val data = block(node, 0x2c)
            val actor = data.getInt(0x1c)
            val id = data.getInt(0x20)
            if (actor == guid && id == key) return data.getInt(0x28).toUInt()
            val right = if (actor == guid) id.toUInt() < key.toUInt() else actor.toUInt() < guid.toUInt()
            node = data.ptr(if (right) 8 else 0)
        }
        error("异常的营地技能计数树")
    }
}
