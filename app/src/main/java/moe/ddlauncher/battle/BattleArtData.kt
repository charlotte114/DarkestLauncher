package moe.ddlauncher.battle

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** DDS 尺寸是逻辑尺寸；移植层预转换的 ASTC 可能比它小。 */
internal class BattleTexture(val width: Int, val height: Int, val astc: ByteArray) {
    companion object {
        private const val MAGIC = 0x5ca1ab13

        fun validSize(w: Int, h: Int) = w in 1..4096 && h in 1..4096 && w * h <= 6 * 1024 * 1024

        fun read(input: DataInputStream): BattleTexture {
            val head = ByteBuffer.allocate(144).order(ByteOrder.LITTLE_ENDIAN)
            input.readFully(head.array())
            require(head.getInt(0) == 0x20534444 && head.getInt(4) == 124)
            val w = head.getInt(16)
            val h = head.getInt(12)
            require(validSize(w, h))
            val bytes: ByteArray
            if (head.getInt(128) == MAGIC) {
                val block = head[132].toInt()
                val x = head.getInt(135) and 0xffffff
                val y = head.getInt(138) and 0xffffff
                require(block in 4..6 && head[133] == head[132] && head[134].toInt() == 1)
                require(validSize(x, y) && head.getInt(140) ushr 8 == 1)
                bytes = ByteArray(16 + ((x + block - 1) / block) * ((y + block - 1) / block) * 16)
                head.array().copyInto(bytes, 0, 128, 144)
                input.readFully(bytes, 16, bytes.size - 16)
            } else {
                // 伪 DXT3 没有 ASTC 头，已经读到的 16 字节是第一块，不能丢。
                require(head.getInt(84) == 0x33545844)
                bytes = ByteArray(16 + ((w + 3) / 4) * ((h + 3) / 4) * 16)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(MAGIC).put(4).put(4).put(1)
                    putShort(w.toShort()).put(0).putShort(h.toShort()).put(0).put(1).putShort(0)
                }
                head.array().copyInto(bytes, 16, 128, 144)
                input.readFully(bytes, 32, bytes.size - 32)
            }
            return BattleTexture(w, h, bytes)
        }
    }
}

internal data class AtlasRegion(
    val x: Int, val y: Int, val width: Int, val height: Int, val rotated: Boolean,
) {
    val right = x + if (rotated) height else width
    val bottom = y + if (rotated) width else height

    companion object {
        private val entry = Regex(
            """(?m)^([^\r\n:]+)\r?\n\s+rotate:\s*(true|false|90|0)\s+xy:\s*(\d+),\s*(\d+)\s+size:\s*(\d+),\s*(\d+)"""
        )

        fun parse(text: String, sheetWidth: Int, sheetHeight: Int): Map<String, AtlasRegion> = buildMap {
            for (match in entry.findAll(text)) {
                val (name, rotation, x, y, w, h) = match.destructured
                val region = AtlasRegion(x.toInt(), y.toInt(), w.toInt(), h.toInt(), rotation == "true" || rotation == "90")
                if (region.width > 0 && region.height > 0 &&
                    region.right in 1..sheetWidth && region.bottom in 1..sheetHeight) {
                    put(name.trim().lowercase(), region)
                }
            }
        }
    }
}

/** 简中 .loc/.loc2 按键哈希高 9 位分桶；只解出目标技能，不展开整张文本表。 */
internal class SkillTable(bytes: ByteArray, private val loc2: Boolean) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val size = bytes.size

    fun lookup(hero: String, skill: String) = lookupKey("combat_skill_name_${hero}_$skill")

    fun lookupCamp(skill: String) = lookupKey("camping_skill_name_$skill")

    private fun lookupKey(key: String): String? {
        val hash = key.fold(0) { h, c -> h * 53 + c.code }
        return runCatching { entry(hash) }.getOrNull()
    }

    private fun entry(hash: Int): String? {
        val bucket = (if (loc2) 12 else 8) + (hash ushr 23) * 8
        val start = data.getInt(bucket)
        val count = data.getInt(bucket + 4)
        if (start <= 0 || count !in 1..1024) return null
        for (i in 0 until count) {
            val key = start + i * 12
            if (data.getInt(key) != hash) continue
            // loc2 在键和字符串描述符之间多了一层变体组，技能名取第一项。
            val index = if (loc2) data.getInt(data.getInt(0) + data.getInt(key + 4) * 8)
                else data.getInt(key + 8)
            val item = data.getInt(if (loc2) 4 else 0) + index * 12
            val offset = data.getInt(if (loc2) 8 else 4) + data.getInt(item)
            val size = data.getInt(item + 4)
            if (size !in 2..512 || data[offset + size - 1].toInt() != 0) return null
            return String(data.array(), offset, size - 1, Charsets.UTF_8).replace(tags, "").trim().ifEmpty { null }
        }
        return null
    }

    companion object {
        // Android ICU 与桌面 JDK 不同，孤立的右花括号也会令整张表初始化失败。
        private val tags = Regex("""<c>.{6}|</c>|\{colour_[^}]*\}""")
    }
}
