package moe.ddlauncher.battle

import java.nio.ByteBuffer
import kotlin.math.round
import kotlin.math.roundToInt

/** 保留角色详情前七项抗性的引擎索引。右下角的美德判定不是抗性。 */
internal enum class Resistance(val id: String, val label: String) {
    STUN("stun", "晕眩"), MOVE("move", "位移"),
    POISON("poison", "腐蚀"), BLEED("bleed", "流血"),
    DISEASE("disease", "疾病"), DEBUFF("debuff", "减益"),
    DEATH_BLOW("death_blow", "死抗"),
}

internal data class HeroDetails(
    val level: Int, val progress: Float?, val resistances: List<Int?>, val virtueChance: Float?,
) {
    val virtuePercent = virtueChance?.let {
        val tenths = (it * 1000f).roundToInt()
        if (tenths % 10 == 0) "${tenths / 10}%" else "${tenths / 10}.${tenths % 10}%"
    }
}

/** 只读当前英雄的详情。某项读不全只留空，不把职业初始值冒充实时抗性，也不影响操作。 */
internal class HeroDetailsReader(private val base: Long, private val block: (Long, Int) -> ByteBuffer) {
    private val virtue = VirtueChanceReader(base, block)

    fun read(hero: ByteBuffer, raid: Long, inBattle: Boolean): HeroDetails? = try {
        val special = hero.get(0x127e).toInt()
        check(special in 0..1)
        val (level, progress) = if (special == 1) {
            block(base + 0xb1a8be88, 4).getInt(0).also { check(it in 0..255) } to null
        } else resolve(hero.getInt(0x12a0).toUInt())
        val values = block(hero.ptr(0x1298) + 0xb18, Resistance.entries.size * 4)
        val rules = block(base + 0xb189d8f8, Resistance.entries.size * STRIDE)
        val resistances = Resistance.entries.map { kind ->
            try {
                resistance(kind, hero, level, special != 0, values, rules)
            } catch (_: Exception) { null }
        }
        // 满级显示满条，但 0xb42510 返回等级本身，不再加一级。特殊英雄不算等级差。
        val effectiveLevel = progress?.let { if (it == 1f) level.toFloat() else level + it }
        HeroDetails(level, progress, resistances, virtue.read(hero, raid, inBattle, effectiveLevel))
    } catch (_: Exception) { null }

    // 0xb421f0：用当前模式的经验阈值表，而不是固定的原版等级表。
    private fun resolve(xp: UInt): Pair<Int, Float> {
        val address = block(base + 0xb1a74e00, 8).ptr(0)
        val thresholds = block(address, 24).vector(0, 4, 256)
        val data = block(thresholds.first(), thresholds.size * 4)
        var previous = data.getInt(0).toUInt()
        check(previous <= xp)
        for (i in 1 until thresholds.size) {
            val next = data.getInt(i * 4).toUInt()
            check(next > previous)
            if (xp < next) return (i - 1) to ((xp - previous).toFloat() / (next - previous).toFloat())
            previous = next
        }
        return thresholds.lastIndex to 1f
    }

    // 0xe5c714 / 0x9bc030：职业基础 + 已汇总的实时修正 + 等级成长。不要再扫描或叠加 Buff。
    private fun resistance(kind: Resistance, hero: ByteBuffer, level: Int, special: Boolean,
                           values: ByteBuffer, rules: ByteBuffer): Int {
        val i = kind.ordinal
        val r = i * STRIDE
        check(rules.string(r, 128) == kind.id)
        val extra = rules.vector(r + 0x98, 4, 256).getOrNull(level)?.let { block(it, 4).getFloat(0) } ?: 0f
        val growth = level * rules.getFloat(r + 0x94) + extra
        var value = values.getFloat(i * 4) + hero.getFloat(0xf70 + i * 4) + growth
        if (kind == Resistance.DEATH_BLOW && hero.getFloat(0x1038) == 0f) {
            value -= hero.getInt(0x1268).toUInt().toFloat() * block(base + 0xb1a7d4bc, 4).getFloat(0)
        }
        val limit = r + if (special) 0x8c else 0x84
        val min = rules.getFloat(limit)
        val max = rules.getFloat(limit + 4)
        check(value.isFinite() && min.isFinite() && max.isFinite())
        // 与原版 %.0f%% 一样，先按单精度乘 100，再舍入。允许高于 100% 的抗性。
        return round(value.coerceIn(min, max) * 100f).also { check(it in -999f..9999f) }.toInt()
    }

    private companion object { const val STRIDE = 0xb8 }
}
