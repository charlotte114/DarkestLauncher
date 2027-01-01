package moe.ddlauncher

import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.charset.CharacterCodingException

/**
 * 引擎的 b101 存档。64 字节头后依次是 A 表、B 表和按 B 表顺序拼接的键值块。
 * A 表每项 16 字节：父对象、名字的 B 表下标、直接子项数、子树跨度（不含自身）。
 * B 表每项 12 字节：键哈希、块偏移、键长 << 2 | 对象下标 << 11 | 是否对象。
 * 标量没有类型标记，只按列表结构解码 name 和 source，其余块保留原字节及对齐位置。
 */
internal object BinarySave {
    const val MAGIC = 0xB101

    fun parse(bytes: ByteArray): SaveLists {
        require(bytes.size >= 0x40) { "二进制存档头不完整" }
        return Doc(bytes)
    }

    fun appliedOrder(bytes: ByteArray): List<String>? = listNames(bytes, SaveLists.APPLIED)

    fun appliedRefs(bytes: ByteArray): List<ModRef>? =
        runCatching { parse(bytes).refs(SaveLists.APPLIED) }.getOrNull()

    fun listNames(bytes: ByteArray, nodeKey: String): List<String>? =
        runCatching { parse(bytes).refs(nodeKey)?.map { it.name } }.getOrNull()

    private class Doc(val raw: ByteArray) : SaveLists {
        private val data = ByteBuffer.wrap(raw).order(LITTLE_ENDIAN)
        private val countA = data.getInt(0x14)
        private val aOff = data.getInt(0x18)
        private val countB = data.getInt(0x2c)
        private val bOff = data.getInt(0x30)
        private val blobSize = data.getInt(0x38)
        private val blobOff = data.getInt(0x3c)
        private val biToAi: IntArray
        private val root: Node

        init {
            // 头部低 16 位是 magic，后两个字节是独立的 flags。
            require((data.getShort(0).toInt() and 0xffff) == MAGIC) { "二进制存档标识不是 b101" }
            require(countA in 1..100_000 && countB in countA..2_000_000 &&
                data.getInt(0x10) == countA * 16 && aOff >= 0x40 && aOff + countA * 16L <= bOff &&
                bOff + countB * 12L <= blobOff && blobOff % 4 == 0 &&
                blobSize > 0 && blobOff.toLong() + blobSize == raw.size.toLong()
            ) { "二进制存档表大小或分区偏移不合法" }

            // 旧工具写出的 B 表对象下标超过 511 后会回绕，以 A 表的名字下标为准。
            biToAi = IntArray(countB) { -1 }
            for (ai in 0 until countA) {
                val bi = data.getInt(aOff + ai * 16 + 4)
                require(bi in biToAi.indices && biToAi[bi] < 0) { "A 表第 $ai 项的 B 表下标重复或越界" }
                biToAi[bi] = ai
            }
            require(biToAi[0] >= 0 && blockOffset(0) == 0) { "二进制存档缺少根对象" }
            root = readNode(0, -1, countB, 0)
            require(root.key == "base_root" && root.subtree == countB) { "存档根节点错误或未覆盖整个 B 表" }
        }

        private fun blockOffset(bi: Int) = data.getInt(bOff + bi * 12 + 4)

        private fun readNode(bi: Int, parent: Int, limit: Int, depth: Int): Node {
            require(bi < limit && depth <= 256) { "B 表第 $bi 项越界或嵌套过深" }
            val ai = biToAi[bi]
            val flags = data.getInt(bOff + bi * 12 + 8)
            require((flags and 1 != 0) == (ai >= 0)) { "B 表第 $bi 项对象标记与 A 表不符" }
            val start = blockOffset(bi)
            val end = if (bi + 1 < countB) blockOffset(bi + 1) else blobSize
            require(start >= 0 && end in 1..blobSize && start < end) { "B 表第 $bi 项数据块越界" }
            val chunk = raw.copyOfRange(blobOff + start, blobOff + end)
            val keyLength = (flags ushr 2) and 0x1ff
            val key = readString(chunk, 0, keyLength, "B 表第 $bi 项键名")
            val node = Node(key, ai >= 0, chunk, start and 3)
            if (ai < 0) return node

            val offset = aOff + ai * 16
            val count = data.getInt(offset + 8)
            val span = data.getInt(offset + 12)
            require(data.getInt(offset) == parent) { "A 表第 $ai 项父对象不符" }
            require(span in 0 until (limit - bi) && count in 0..span) { "A 表第 $ai 项子项数或跨度越界" }
            val next = bi + 1 + span
            var cursor = bi + 1
            repeat(count) {
                val child = readNode(cursor, ai, next, depth + 1)
                node.children.add(child)
                cursor += child.subtree
            }
            require(cursor == next) { "A 表第 $ai 项子树跨度不符" }
            node.subtree = 1 + span
            return node
        }

        // 引擎按 B 表枚举顺序加载，根下省略的空列表不能从历史表或 presented_dlc 补读。
        override fun refs(key: String): List<ModRef>? {
            val list = root.child(key) ?: return null
            require(list.obj) { "$key 不是列表对象" }
            val indices = HashSet<Int>()
            return list.children.map { entry ->
                val index = entry.key.toIntOrNull()
                require(index != null && index >= 0 && indices.add(index)) { "$key 列表下标无效或重复：${entry.key}" }
                entry.ref(key)
            }
        }

        override fun replace(key: String, entries: List<ModRef>, history: List<ModRef>): ByteArray {
            val list = root.child(key) ?: objectNode(key).also { created ->
                val before = root.children.indexOfFirst { it.key == "persistent_ugcs" || it.key == "presented_dlc" }
                if (key == SaveLists.APPLIED && before >= 0) root.children.add(before, created)
                else root.children.add(created)
            }
            require(list.obj) { "$key 不是列表对象" }
            list.children.clear()
            entries.forEachIndexed { i, entry -> list.children.add(entryNode(i, entry)) }
            if (key == SaveLists.APPLIED && history.isNotEmpty()) {
                val persistent = root.child("persistent_ugcs")?.child(SaveLists.APPLIED)
                if (persistent != null && persistent.obj) {
                    val seen = persistent.children.mapNotNullTo(HashSet()) {
                        // 旧历史中可能有残缺记录，原样保留，不用它们判断是否已经收录。
                        try { it.ref("历史列表") } catch (_: IllegalArgumentException) { null }
                    }
                    var last = persistent.children.mapNotNull { it.key.toIntOrNull() }.maxOrNull() ?: -1
                    for (entry in history) if (seen.add(entry)) {
                        check(last < Int.MAX_VALUE) { "历史列表下标溢出" }
                        persistent.children.add(entryNode(++last, entry))
                    }
                }
            }
            return rebuild(raw, root)
        }
    }

    private class Node(val key: String, val obj: Boolean, val chunk: ByteArray, val align: Int) {
        val children = ArrayList<Node>()
        var bi = -1
        var ai = -1
        var parentAi = -1
        var subtree = 1
        var offset = 0

        fun child(key: String): Node? {
            var found: Node? = null
            for (node in children) if (node.key == key) {
                require(found == null) { "${this.key} 中有重复的 $key 字段" }
                found = node
            }
            return found
        }

        fun ref(list: String): ModRef {
            require(obj) { "$list 的第 $key 项不是对象" }
            val name = child("name")?.valueString()
            require(!name.isNullOrBlank()) { "$list 的第 $key 项缺少有效名称" }
            return ModRef(name, child("source")?.valueString().orEmpty())
        }

        // 长度含结尾 0。前缀和值都必须落在本条目内，不能借用下一条目的字节。
        private fun valueString(): String {
            val at = ((align + chunk.indexOf(0) + 4) and -4) - align
            require(!obj && at <= chunk.size - 4) { "$key 不是有效字符串或缺少长度" }
            val length = ByteBuffer.wrap(chunk).order(LITTLE_ENDIAN).getInt(at)
            return readString(chunk, at + 4, length, key)
        }
    }

    private fun readString(chunk: ByteArray, start: Int, length: Int, field: String): String {
        require(length in 1..(chunk.size - start) && chunk[start + length - 1].toInt() == 0) {
            "$field 字符串越界或缺少结束符"
        }
        val value = try {
            chunk.decodeToString(start, start + length - 1, throwOnInvalidSequence = true)
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("$field 不是有效的 UTF-8 字符串", e)
        }
        require('\u0000' !in value) { "$field 字符串含有提前的结束符" }
        return value
    }

    private fun objectNode(key: String) = Node(key, true, (key + '\u0000').toByteArray(), 0)

    private fun entryNode(index: Int, entry: ModRef): Node = objectNode(index.toString()).apply {
        children.add(stringNode("name", entry.name))
        children.add(stringNode("source", entry.source))
    }

    private fun stringNode(key: String, value: String): Node {
        val keyBytes = key.toByteArray()
        val valueBytes = value.toByteArray()
        val valueAt = (keyBytes.size + 4) and -4
        val chunk = ByteBuffer.allocate(valueAt + 4 + valueBytes.size + 1).order(LITTLE_ENDIAN)
        chunk.put(keyBytes)
        chunk.position(valueAt)
        chunk.putInt(valueBytes.size + 1).put(valueBytes)
        return Node(key, false, chunk.array(), 0)
    }

    private fun rebuild(raw: ByteArray, root: Node): ByteArray {
        val flat = ArrayList<Node>()
        var countA = 0
        var blobSize = 0

        fun visit(node: Node, parentAi: Int) {
            node.bi = flat.size
            node.parentAi = parentAi
            flat.add(node)
            // 标量可能是非对齐的布尔值，保留每块原有的起始偏移模 4。
            node.offset = blobSize + ((node.align - blobSize) and 3)
            blobSize = node.offset + node.chunk.size
            if (node.obj) node.ai = countA++
            for (child in node.children) visit(child, node.ai)
            node.subtree = flat.size - node.bi
        }
        visit(root, -1)
        check(countA <= 100_000 && flat.size <= 2_000_000) { "二进制存档节点数量超限" }

        val aSize = countA * 16
        val bOff = 0x40 + aSize
        val blobOff = bOff + flat.size * 12
        val out = ByteBuffer.allocate(blobOff + blobSize).order(LITTLE_ENDIAN)
        out.put(raw, 0, 0x40)
        out.putInt(0x10, aSize).putInt(0x14, countA).putInt(0x18, 0x40)
        out.putInt(0x2c, flat.size).putInt(0x30, bOff)
        out.putInt(0x38, blobSize).putInt(0x3c, blobOff)
        for (node in flat) if (node.obj) {
            out.putInt(node.parentAi).putInt(node.bi).putInt(node.children.size).putInt(node.subtree - 1)
        }
        for (node in flat) {
            val key = node.key.toByteArray()
            val hash = key.fold(0) { h, byte -> h * 53 + (byte.toInt() and 0xff) }
            val flags = ((key.size + 1) shl 2) or if (node.obj) (node.ai shl 11) or 1 else 0
            out.putInt(hash).putInt(node.offset).putInt(flags)
            node.chunk.copyInto(out.array(), blobOff + node.offset)
        }
        return out.array()
    }
}
