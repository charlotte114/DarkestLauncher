package moe.ddlauncher.battle

import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** 技能卡只用于显示。站位掩码是技能说明，实际轮盘仍由引擎的本次目标许可决定。 */
internal data class SkillInfo(val level: Int, val launch: Int, val range: String, val text: String) {
    companion object {
        fun ranks(mask: Int) = (1..ROWS).filter { mask and (1 shl (it - 1)) != 0 }.joinToString(" · ")
    }
}

/** 只读原版生成的职业 → 技能 → 等级说明。原生查询会在未命中时插入节点，不在事件线程调用。 */
internal class SkillInfoReader(private val base: Long, private val block: (Long, Int) -> ByteBuffer) {
    private data class Key(val alternate: Boolean, val hero: Int, val skill: Int, val index: Int)
    private val cache = LinkedHashMap<Key, String>()

    private fun find(root: Long, key: Int): Long? {
        var node = root
        repeat(32) {
            if (node == 0L) return null
            val entry = block(node, 0x28)
            val id = entry.getInt(0x20)
            if (key == id) return node
            node = entry.ptr(if (key.toUInt() < id.toUInt()) 0 else 8)
        }
        return null
    }

    private fun description(key: Key): String? {
        cache[key]?.let { return it }
        val tree = block(base + if (key.alternate) 0xb1a53940 else 0xb1a53928, 8).ptr(0)
        val hero = find(tree, key.hero) ?: return null
        val skill = find(block(hero + 0x48, 8).ptr(0), key.skill) ?: return null
        val records = block(skill + 0x28, 24).vector(0, 0x618, 128)
        val record = records.getOrNull(key.index) ?: return null
        val body = block(record + 0x400, 512).string(0, 512)
        val text = tags.replace(body, "").trim().replace(blankLines, "\n").ifBlank { return null }
        if (cache.size >= 128) cache.remove(cache.keys.first())
        cache[key] = text
        return text
    }

    // 每份快照只读一次职业和文本表开关，说明不可用时仍从技能对象显示基础数值。
    fun forHero(cls: Long): (ByteBuffer, Int) -> SkillInfo {
        val table = try {
            val alternate = block(base + 0xb1a8bd8b, 1).get(0).toInt() != 0
            val hero = block(cls + 0xd4, 4).getInt(0)
            alternate to hero
        } catch (_: Exception) { null }
        return { s, level ->
            val text = try {
                table?.let { (alternate, hero) -> description(Key(alternate, hero, s.getInt(0x4c), s.getInt(0x48))) }
            } catch (_: Exception) { null }
            info(s, level, text)
        }
    }

    private fun info(s: ByteBuffer, level: Int, description: String?): SkillInfo {
        val launch = s.getInt(0x3a4)
        val target = s.getInt(0x3a8)
        val friendly = s.get(0x90).toInt() == 1
        val range = when {
            s.get(0x3ae).toInt() and 1 != 0 -> "自身"
            else -> (if (friendly) "友方" else "敌方") + (if (target and 0x100 != 0) "群体 " else " ") + SkillInfo.ranks(target)
        }
        val text = buildList {
            if (description != null) add(description)
            else if (s.get(0x3ac).toInt() == 0) {
                if (friendly && s.getInt(0x368) > 0) add("治疗 ${s.getInt(0x364)} – ${s.getInt(0x368)}")
                if (!friendly && s.get(0x520).toInt() == 0) {
                    fun stat(label: String, offset: Int) {
                        val value = s.getFloat(offset)
                        if (value.isFinite() && value != 0f) add("$label ${(value * 100).roundToInt()}%")
                    }
                    stat("基础命中", 0x380)
                    stat("伤害修正", 0x43c)
                    stat("暴击修正", 0x384)
                }
            }
            if (s.getInt(0x94) > 0) add("每回合限用 ${s.getInt(0x94)} 次")
            if (s.getInt(0x98) > 0) add("每场战斗限用 ${s.getInt(0x98)} 次")
        }.joinToString("\n")
        return SkillInfo(level + 1, launch, range, text)
    }

    private companion object {
        val tags = Regex("""<c>.{6}|</c>|\{colour_[^}]*\}""")
        val blankLines = Regex("""\s*\n\s*""")
    }
}
