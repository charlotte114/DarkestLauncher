package moe.ddlauncher.battle

import java.nio.ByteBuffer

/** 0x9e55a0：按当前状态预测下一次压力判定，不抽随机数，也不把判定后的压力减免当成概率。 */
internal class VirtueChanceReader(private val base: Long, private val block: (Long, Int) -> ByteBuffer) {
    fun read(hero: ByteBuffer, raid: Long, inBattle: Boolean, level: Float?): Float? {
        // 已有折磨 / 美德，或结果已经抽出但尚未结算时，没有新的判定。
        if (hero.getLong(0x11b8) != 0L || hero.getLong(0x11c0) != 0L) return null
        return try {
            val cls = block(hero.ptr(0x1298), 0x51c)
            if (cls.string(0x48) == "corpse") return null
            val flags = block(base + 0xb1a8bd80, 0x14)
            val weights = cls.vector(0x4e8, 4, 256)
            val forced = flags.getInt(0x10)
            when {
                // 职业覆盖（如苦修者）先于全局指定结果，两者均跳过普通概率和上下限。
                weights.isNotEmpty() -> weighted(cls, weights, flags)
                forced != 0 -> if (traits(flags).getValue(forced)) 1f else 0f
                flags.get(8).toInt() and 1 != 0 -> 0f
                flags.get(7).toInt() and 1 != 0 -> 1f
                inBattle && !allowed(raid, cls.getInt(0xd4)) -> 0f
                else -> ordinary(hero.getFloat(0xbb4), raid, level)
            }
        } catch (_: Exception) { null } // 缺失规则、异常指针或未知特质只影响这一格。
    }

    private fun ordinary(bonus: Float, raid: Long, level: Float?): Float {
        val rules = block(base + 0xb1a7d4c8, 0x24)
        // 0x9c98e0：使用包含本级经验的连续等级；特殊英雄的难度差恒为零。
        val gap = if (level == null) 0f else {
            val quest = block(raid + 0x5250, 8).ptr(0)
            val difficulty = block(quest + 0x118, 4).getInt(0).toUInt().toFloat()
            val low = rules.getFloat(0)
            val high = rules.getFloat(4)
            check(low.isFinite() && high.isFinite())
            (difficulty - level).coerceIn(low, high)
        }
        check(gap in 0f..6f)
        // 0x9e5804：在当前模式的七项难度表中向下取整并线性插值，末项无后继。
        val table = block(base + 0xb1a7d968, 7 * 4)
        val index = gap.toInt()
        val start = table.getFloat(index * 4)
        val penalty = if (index == 6) start else {
            val step = table.getFloat((index + 1) * 4) - start
            ((gap - index).toDouble() * step + start).toFloat()
        }
        // +0xbb4 已含生效的怪癖、饰品等修正。上下限约束的是折磨概率，不是美德概率。
        val affliction = (rules.getFloat(0x14) - bonus) + penalty
        val min = rules.getFloat(0x1c)
        val max = rules.getFloat(0x20)
        check(affliction.isFinite() && min in 0f..1f && max in min..1f)
        return 1f - affliction.coerceIn(min, max)
    }

    // 0xb3c9c0：仅特定战斗会限制名单内职业的美德判定。
    private fun allowed(raid: Long, classId: Int): Boolean {
        val id = block(raid + 0x4f64, 4).getInt(0)
        if (id == 0) return true
        val library = block(base + 0xb1a1c230, 8).ptr(0)
        for (entry in block(library, 24).vector(0, 0x168, 256)) {
            val rule = block(entry, 0xfc)
            if (rule.getInt(0x40) != id) continue
            if (rule.get(0xf8).toInt() and 1 != 0) return true
            val ids = rule.vector(0xe0, 4, 256)
            if (ids.isEmpty()) return true
            val data = block(ids.first(), ids.size * 4)
            return ids.indices.none { data.getInt(it * 4) == classId }
        }
        return false
    }

    private fun weighted(cls: ByteBuffer, weights: List<Long>, flags: ByteBuffer): Float {
        val ids = cls.vector(0x500, 4, 256)
        val total = cls.getFloat(0x518)
        check(ids.size == weights.size && total.isFinite() && total > 0f)
        val values = block(weights.first(), weights.size * 4)
        val keys = block(ids.first(), ids.size * 4)
        val traits = traits(flags)
        var sum = 0f
        var virtue = 0f
        for (i in weights.indices) {
            val weight = values.getFloat(i * 4)
            check(weight.isFinite() && weight >= 0f)
            sum += weight
            if (traits.getValue(keys.getInt(i * 4))) virtue += weight
        }
        check(kotlin.math.abs(sum - total) <= total * .00001f)
        return (virtue / total).coerceIn(0f, 1f)
    }

    // 0x9e5754：用引擎特质表区分折磨和美德，而不是按职业名或本地化名称猜测。
    private fun traits(flags: ByteBuffer): Map<Int, Boolean> = buildMap {
        val library = block(base + 0xb1a539f0, 8).ptr(0)
        val table = library + if (flags.get(0xb).toInt() == 0) 0 else 0x18
        val kinds = block(base + 0xb18585a4, 8)
        val affliction = kinds.getInt(0)
        val virtue = kinds.getInt(4)
        check(affliction != virtue)
        for (chunk in block(table, 24).vector(0, 0x100, 512).chunked(64)) {
            val records = block(chunk.first(), chunk.size * 0x100)
            for (i in chunk.indices) {
                val kind = records.getInt(i * 0x100 + 0x4c)
                if (kind == affliction || kind == virtue) put(records.getInt(i * 0x100 + 0x40), kind == virtue)
            }
        }
    }
}
