package moe.ddlauncher

/**
 * 引擎自带的 `heirarchical_file` 二进制存档（magic 0xb101）。
 *
 * 结构（相对文件头 64 字节）：
 * ```
 * 0x00  magic=0xb101, flags
 * 0x10  A 表字节数, A 表条数
 * 0x18  A 表偏移(64)
 * 0x2c  B 表条数
 * 0x30  B 表偏移
 * 0x38  blob 字节数
 * 0x3c  blob 偏移
 * A 表 16 字节/条：parent, 名字的 B 表下标, 直接子项数, 子树跨度
 * B 表 12 字节/条：hash(名字)=h*53+c, blob 偏移, 长度<<2 | 节点<<11 | 是否对象
 * blob：按 B 表顺序拼接的「键字符串 + 值」块（值类型由游戏代码按 schema 决定）
 * ```
 *
 * `applied_ugcs_1_0` 既是 mod 启用列表，也是加载顺序：`"0"` 优先级最高。
 * 这里按启动器里的启用列表整棵重建该子树，所以既能排序，也能新增/移除启用项。
 */
internal object BinarySave {

    const val MAGIC = 0xB101
    private const val APPLIED = "applied_ugcs_1_0"
    private val LOCAL_SOURCE = MOD_LOCAL_SOURCE
    private const val DLC_SOURCE = "dlc"

    sealed class Outcome {
        /** 结构不认识，没动 */
        object Unsupported : Outcome()
        /** 内容本来就一致 */
        object Unchanged : Outcome()
        class Changed(val bytes: ByteArray) : Outcome()
    }

    /**
     * 用 [desired]（完整 `{name, source}`，按优先级从高到低）完全替换 `applied_ugcs_1_0`。
     * 空 name 或重复 name 直接拒绝（Unsupported），绝不静默丢项/合并。
     */
    fun setApplied(
        bytes: ByteArray, desired: List<ModRef>, notes: MutableList<String>,
        missingNames: Set<String> = emptySet(),
    ): Outcome {
        val seen = HashSet<String>()
        for (ref in desired) {
            if (ref.name.isBlank()) {
                notes.add("MOD name 为空，不能写入 applied_ugcs_1_0")
                return Outcome.Unsupported
            }
            if (!seen.add(ref.name)) {
                notes.add("重复的 mod name，拒绝静默合并：${ref.name}")
                return Outcome.Unsupported
            }
        }
        return mutateList(bytes, APPLIED, desired, updatePersistent = true, notes = notes, missingNames = missingNames)
    }

    /**
     * 用 [dlcIds] 完全替换根下的 `dlc`（启用 DLC）列表，每项写 `{name: <id>, source: "dlc"}`。
     * 不动 `applied_ugcs_1_0` 和 `persistent_ugcs`（后者只用于玩家 MOD 历史）。
     */
    fun setDlc(bytes: ByteArray, dlcIds: List<String>, notes: MutableList<String>): Outcome {
        val target = LinkedHashMap<String, ModRef>()
        for (id in dlcIds) {
            val clean = id.trim()
            if (clean.isNotEmpty() && !target.containsKey(clean)) {
                target[clean] = ModRef(clean, DLC_SOURCE)
            }
        }
        return mutateList(bytes, "dlc", target.values.toList(), updatePersistent = false, notes = notes)
    }

    /** 由 A 表 `nameBi` 建立双向映射（不受 B flags 中 ai 位宽/回绕影响，支持任意对象数）。 */
    private class Index(val aToB: IntArray, val biToAi: IntArray)

    private fun buildIndex(d: Doc): Index? {
        if (d.aOff < 0x40 || d.countA <= 0 || d.countB <= 0 ||
            d.countA > 100_000 || d.countB > 2_000_000
        ) return null
        if (d.aOff.toLong() + d.countA.toLong() * 16 > d.bOff ||
            d.bOff.toLong() + d.countB.toLong() * 12 > d.blobOff ||
            d.blobOff > d.raw.size
        ) return null
        val aToB = IntArray(d.countA) { -1 }
        val biToAi = IntArray(d.countB) { -1 }
        for (ai in 0 until d.countA) {
            val bi = d.nodeName(ai)
            if (bi !in 0 until d.countB || biToAi[bi] >= 0) return null
            aToB[ai] = bi
            biToAi[bi] = ai
        }
        return Index(aToB, biToAi)
    }

    private fun mutateList(
        bytes: ByteArray,
        nodeKey: String,
        requested: List<ModRef>,
        updatePersistent: Boolean,
        notes: MutableList<String>,
        missingNames: Set<String> = emptySet(),
    ): Outcome {
        if (bytes.size < 0x40) return Outcome.Unsupported
        val d = Doc(bytes)
        if (d.aOff < 0x40 || d.countA <= 0 || d.countB <= 0 ||
            d.countA > 100_000 || d.countB > 2_000_000
        ) {
            notes.add("二进制头不合法：A=${d.aOff}/${d.countA} B=${d.bOff}/${d.countB}")
            return Outcome.Unsupported
        }
        val idx = buildIndex(d) ?: run {
            notes.add("二进制分区越界或 A/B 表映射不合法：A=${d.aOff}/${d.countA} B=${d.bOff}/${d.countB} blob=${d.blobOff}")
            return Outcome.Unsupported
        }

        val rootA = (0 until d.countA).firstOrNull { d.nodeParent(it) == -1 } ?: run {
            notes.add("没有根节点")
            return Outcome.Unsupported
        }

        val root = try {
            parseObject(d, rootA, idx)
        } catch (t: Throwable) {
            notes.add("解析二进制树失败：${t.message ?: t.javaClass.simpleName}")
            return Outcome.Unsupported
        }

        // 引擎在空列表时会直接省略节点（0 MOD 档实测无 applied_ugcs_1_0）。不存在时非空写入则新建。
        val existingNode = root.children.firstOrNull { it.obj && it.key == nodeKey }

        val old = existingNode?.children.orEmpty().map { entry ->
            val name = entry.children.firstOrNull { it.key == "name" }?.value ?: "?"
            val source = entry.children.firstOrNull { it.key == "source" }?.value.orEmpty()
            ModRef(name, source)
        }

        val wanted = SlotMods.keepMissing(old, requested, missingNames) { it.name }
        val persistentApplied = if (updatePersistent) {
            root.children
                .firstOrNull { it.obj && it.key == "persistent_ugcs" }
                ?.children
                ?.firstOrNull { it.obj && it.key == APPLIED }
        } else null
        val persistentNames = persistentApplied?.children.orEmpty().mapNotNull { entry ->
            entry.children.firstOrNull { it.key == "name" }?.value?.takeIf { it.isNotBlank() }
        }.toHashSet()
        val persistentAdd = if (updatePersistent) {
            persistentApplied?.let { requested.filter { it.name !in persistentNames } }.orEmpty()
        } else emptyList()

        val same = existingNode != null && old.size == wanted.size &&
            existingNode.children.size == wanted.size &&
            old.indices.all {
                old[it].name == wanted[it].name && old[it].source == wanted[it].source
            }
        if ((same || (existingNode == null && wanted.isEmpty())) && persistentAdd.isEmpty()) {
            notes.add("二进制存档 $nodeKey 已有 ${old.size} 项，内容和顺序已经一致")
            return Outcome.Unchanged
        }

        val targetNode = existingNode ?: Node(nodeKey, true, objectChunk(nodeKey), 0).also { created ->
            if (updatePersistent) {
                val idx = root.children.indexOfFirst { it.obj && (it.key == "persistent_ugcs" || it.key == "presented_dlc") }
                if (idx >= 0) root.children.add(idx, created) else root.children.add(created)
            } else {
                root.children.add(created)
            }
            notes.add("存档原无 $nodeKey 节点（空列表时引擎省略该键），已新建")
        }
        targetNode.children.clear()
        for ((index, entry) in wanted.withIndex()) {
            targetNode.children.add(entryNode(index.toString(), entry.name, entry.source))
        }

        if (persistentApplied != null && persistentAdd.isNotEmpty()) {
            var next = persistentApplied.children
                .mapNotNull { it.key.toIntOrNull() }
                .maxOrNull()?.plus(1) ?: 0
            for (entry in persistentAdd) {
                persistentApplied.children.add(entryNode(next.toString(), entry.name, entry.source))
                next++
            }
        }

        val out = try {
            rebuild(d, root)
        } catch (t: Throwable) {
            notes.add("重建二进制存档失败：${t.message ?: t.javaClass.simpleName}")
            return Outcome.Unsupported
        }

        // 自检同时比对 name 和 source，而不只是数量或名字
        val back = listRefs(out, nodeKey)
        if (back != wanted) {
            notes.add("重建后自检失败：读回 ${back?.size ?: -1} 项，期望 ${wanted.size} 项（name/source 或顺序不一致）")
            return Outcome.Unsupported
        }

        val wantedNames = wanted.mapTo(HashSet()) { it.name }
        val removed = old.count { it.name !in wantedNames }
        val added = wanted.count { w -> old.none { it.name == w.name } }
        notes.add(
            "二进制存档 $nodeKey 列表 ${old.size} -> ${wanted.size} 个" +
                if (added > 0 || removed > 0) "（新增 $added，移除 $removed）" else "",
        )
        if (persistentAdd.isNotEmpty()) {
            notes.add("历史列表补了 ${persistentAdd.size} 个：${persistentAdd.take(6).map { it.name }}")
        }
        return if (out.contentEquals(bytes)) Outcome.Unchanged else Outcome.Changed(out)
    }

    /** 按存档里的枚举顺序读出根下 [APPLIED] 的 mod 名（只取根的直接子节点）。 */
    fun appliedOrder(bytes: ByteArray): List<String>? = listNames(bytes, APPLIED)

    /** 读出根下 [APPLIED] 的完整 `{name, source}` 有序列表；节点不存在返回 null。 */
    fun appliedRefs(bytes: ByteArray): List<ModRef>? = listRefs(bytes, APPLIED)

    /** 读出根下名为 [nodeKey] 的子列表 name（只取根的直接子节点，不会误读 presented_dlc 里的嵌套 dlc）。 */
    fun listNames(bytes: ByteArray, nodeKey: String): List<String>? =
        listRefs(bytes, nodeKey)?.map { it.name }

    /**
     * 读出根下 [nodeKey] 的 `{name, source}` 有序列表。
     * 顺序按 A 表子节点在 B 表中的枚举顺序（与引擎反序列化游标一致；启动器写入时即 `0,1,2…`）。
     */
    /** 根下是否存在 [nodeKey] 子列表节点（用于区分「引擎省略空节点」与「结构损坏读不出」）。 */
    fun hasListNode(bytes: ByteArray, nodeKey: String): Boolean {
        if (bytes.size < 0x40) return false
        return runCatching {
            val d = Doc(bytes)
            val idx = buildIndex(d) ?: return false
            findListAi(d, nodeKey, idx) >= 0
        }.getOrDefault(false)
    }

    private fun findListAi(d: Doc, nodeKey: String, idx: Index): Int {
        val rootA = (0 until d.countA).firstOrNull { d.nodeParent(it) == -1 } ?: return -1
        return (0 until d.countA).firstOrNull {
            d.nodeParent(it) == rootA && d.keyAt(d.nodeName(it)) == nodeKey
        } ?: -1
    }

    fun listRefs(bytes: ByteArray, nodeKey: String): List<ModRef>? {
        if (bytes.size < 0x40) return null
        return runCatching {
            val d = Doc(bytes)
            val idx = buildIndex(d) ?: return null
            val listAi = findListAi(d, nodeKey, idx)
            if (listAi < 0) return null
            val node = parseObject(d, listAi, idx)
            node.children.map { entry ->
                val name = entry.children.firstOrNull { it.key == "name" }?.value ?: "?"
                val source = entry.children.firstOrNull { it.key == "source" }?.value.orEmpty()
                ModRef(name, source)
            }
        }.getOrNull()
    }

    private class Node(
        val key: String,
        val obj: Boolean,
        val chunk: ByteArray,
        val align: Int,
        val value: String? = null,
    ) {
        val children = ArrayList<Node>()
        var bi = -1
        var ai = -1
        var parentAi = -1
        var subtree = 1
        var offset = 0
    }

    private fun parseObject(d: Doc, ai: Int, idx: Index): Node {
        val bi = idx.aToB[ai]
        val node = Node(d.keyAt(bi), true, d.chunk(bi), d.entOff(bi) and 3)
        var cursor = bi + 1
        repeat(d.nodeCount(ai)) {
            if (cursor !in 0 until d.countB) throw IllegalStateException("子项越界 A$ai")
            val childAi = idx.biToAi[cursor]
            if (childAi >= 0) {
                if (childAi !in 0 until d.countA || d.nodeParent(childAi) != ai) {
                    throw IllegalStateException("子对象越界或父指针不符 A$childAi")
                }
                node.children.add(parseObject(d, childAi, idx))
                cursor += 1 + d.nodeSpan(childAi)
            } else {
                node.children.add(
                    Node(
                        key = d.keyAt(cursor),
                        obj = false,
                        chunk = d.chunk(cursor),
                        align = d.entOff(cursor) and 3,
                        value = d.valueString(cursor),
                    ),
                )
                cursor++
            }
        }
        if (cursor != bi + 1 + d.nodeSpan(ai)) {
            throw IllegalStateException("子树跨度对不上 A$ai")
        }
        return node
    }

    private fun entryNode(key: String, name: String, source: String): Node {
        val node = Node(key, true, objectChunk(key), 0)
        node.children.add(stringNode("name", name))
        node.children.add(stringNode("source", source))
        return node
    }

    private fun stringNode(key: String, value: String): Node {
        val keyBytes = key.toByteArray(Charsets.UTF_8)
        val valueBytes = value.toByteArray(Charsets.UTF_8)
        val valueAt = (keyBytes.size + 4) and 3.inv()
        val chunk = ByteArray(valueAt + 4 + valueBytes.size + 1)
        System.arraycopy(keyBytes, 0, chunk, 0, keyBytes.size)
        putU32(chunk, valueAt, valueBytes.size + 1)
        System.arraycopy(valueBytes, 0, chunk, valueAt + 4, valueBytes.size)
        return Node(key, false, chunk, 0, value)
    }

    private fun objectChunk(key: String): ByteArray {
        val keyBytes = key.toByteArray(Charsets.UTF_8)
        val chunk = ByteArray(keyBytes.size + 1)
        System.arraycopy(keyBytes, 0, chunk, 0, keyBytes.size)
        return chunk
    }

    private fun rebuild(d: Doc, root: Node): ByteArray {
        val flat = ArrayList<Node>(d.countB + 16)
        var countA = 0

        fun visit(node: Node, parentAi: Int) {
            node.bi = flat.size
            node.parentAi = parentAi
            flat.add(node)
            if (node.obj) {
                node.ai = countA++
            }
            for (child in node.children) visit(child, node.ai)
        }
        visit(root, -1)

        fun subtree(node: Node): Int {
            var size = 1
            for (child in node.children) size += subtree(child)
            node.subtree = size
            return size
        }
        subtree(root)

        // 注意：B 表 flags 里的 ai 可以完整存放（真实存档 >512 个对象时也是完整 ai<<11），
        // 读取一律走 A 表 nameBi 反查（见 buildIndex），因此这里没有 511 上限。
        if (countA > 100_000) throw IllegalStateException("对象节点数量异常：$countA")

        val blob = java.io.ByteArrayOutputStream(flat.size * 24)
        for (node in flat) {
            while ((blob.size() and 3) != (node.align and 3)) blob.write(0)
            node.offset = blob.size()
            blob.write(node.chunk)
        }
        val blobBytes = blob.toByteArray()

        val aSize = countA * 16
        val bOff = 0x40 + aSize
        val blobOff = bOff + flat.size * 12
        val out = ByteArray(blobOff + blobBytes.size)
        System.arraycopy(d.raw, 0, out, 0, 0x40)

        for (node in flat) {
            if (!node.obj) continue
            val o = 0x40 + node.ai * 16
            putU32(out, o, if (node.parentAi < 0) -1 else node.parentAi)
            putU32(out, o + 4, node.bi)
            putU32(out, o + 8, node.children.size)
            putU32(out, o + 12, node.subtree - 1)
        }

        for (node in flat) {
            val o = bOff + node.bi * 12
            val keyLen = node.key.toByteArray(Charsets.UTF_8).size + 1
            if (keyLen > 511) throw IllegalStateException("键太长了：${node.key.take(32)}")
            val flags = (keyLen shl 2) or
                ((if (node.obj) node.ai else 0) shl 11) or
                (if (node.obj) 1 else 0)
            putU32(out, o, hash(node.key))
            putU32(out, o + 4, node.offset)
            putU32(out, o + 8, flags)
        }

        System.arraycopy(blobBytes, 0, out, blobOff, blobBytes.size)
        putU32(out, 0x10, aSize)
        putU32(out, 0x14, countA)
        putU32(out, 0x18, 0x40)
        putU32(out, 0x2c, flat.size)
        putU32(out, 0x30, bOff)
        putU32(out, 0x38, blobBytes.size)
        putU32(out, 0x3c, blobOff)
        return out
    }

    private fun hash(s: String): Int {
        var h = 0
        for (byte in s.toByteArray(Charsets.UTF_8)) {
            h = h * 53 + (byte.toInt() and 0xff)
        }
        return h
    }

    private class Doc(val raw: ByteArray) {
        val countA = u32(0x14)
        val aOff = u32(0x18)
        val countB = u32(0x2c)
        val bOff = u32(0x30)
        val blobOff = u32(0x3c)

        fun u32(o: Int): Int {
            if (o < 0 || o + 4 > raw.size) return -1
            return (raw[o].toInt() and 0xff) or
                ((raw[o + 1].toInt() and 0xff) shl 8) or
                ((raw[o + 2].toInt() and 0xff) shl 16) or
                ((raw[o + 3].toInt() and 0xff) shl 24)
        }

        fun nodeParent(i: Int) = u32(aOff + i * 16)
        fun nodeName(i: Int) = u32(aOff + i * 16 + 4)
        fun nodeCount(i: Int) = u32(aOff + i * 16 + 8)
        fun nodeSpan(i: Int) = u32(aOff + i * 16 + 12)

        fun entOff(i: Int) = u32(bOff + i * 12 + 4)
        fun entFlags(i: Int) = u32(bOff + i * 12 + 8)
        fun entLen(i: Int) = (entFlags(i) ushr 2) and 0x1ff

        fun chunk(i: Int): ByteArray {
            val s = blobOff + entOff(i)
            val e = if (i + 1 < countB) blobOff + entOff(i + 1) else raw.size
            if (s < 0 || e < s || e > raw.size) {
                throw IllegalStateException("blob 块越界：条目 $i $s..$e")
            }
            return raw.copyOfRange(s, e)
        }

        fun keyAt(i: Int): String {
            val s = blobOff + entOff(i)
            if (s < 0 || s >= raw.size) return ""
            var e = s
            while (e < raw.size && raw[e].toInt() != 0) e++
            return String(raw, s, e - s, Charsets.UTF_8)
        }

        /** 值紧跟在键字符串后面，按 4 字节对齐；字符串值前面是 u32 长度（含结尾 0） */
        fun valueString(i: Int): String? {
            val keyEnd = blobOff + entOff(i) + entLen(i)
            val a = (keyEnd + 3) and 3.inv()
            if (a < 0 || a + 4 > raw.size) return null
            val n = u32(a)
            if (n <= 0 || n > 1 shl 20 || a + 4 + n > raw.size) return null
            return String(raw, a + 4, n - 1, Charsets.UTF_8)
        }
    }

    private fun putU32(b: ByteArray, o: Int, v: Int) {
        b[o] = v.toByte()
        b[o + 1] = (v ushr 8).toByte()
        b[o + 2] = (v ushr 16).toByte()
        b[o + 3] = (v ushr 24).toByte()
    }
}
