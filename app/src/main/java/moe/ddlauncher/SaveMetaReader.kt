package moe.ddlauncher

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * 从 `profile_N` 目录里的 b101 二进制存档按需读取元数据（纯 JVM，无 Android 依赖，可跑 JVM 单元测试）。
 *
 * 与引擎 `SaveSlot::SetupProfile`（NSO RVA 0x9530e0）读的是同一批键：
 * - `persist.game.json`：`estatename`（存档名）、`inraid`（是否在副本中）、`raiddungeon`、
 *   `game_mode`、`totalelapsed`（float 秒）、`date_time`、`applied_ugcs_1_0`（mod 顺序与启用列表）；
 * - `persist.campaign_log.json`：`chapters` 下各子对象的 `chapterIndex` 最大值（即界面上的 Week）；
 * - `persist.roster.json`：`heroes` 对象的直接子项数（名册英雄数）。
 *
 * b101 标量值编码（由真实存档字节核对）：
 * - 键字符串从 `blobOff + entOff[i]` 起 `keyLen` 字节（含 NUL）；`keyEnd = 起点 + keyLen`；
 * - 字符串与数值的值起点 `a = align4(keyEnd)`（按文件绝对偏移 4 字节对齐），字符串在 `a` 处为
 *   `u32 长度(含 NUL)` + 内容字节 + `\0`；int/float 在 `a` 处为 4 字节小端；
 * - 布尔为 1 字节，紧跟在 `keyEnd`（不 4 字节对齐）。
 */
object SaveMetaReader {

    data class SlotMeta(
        val estateName: String = "",
        val week: Int = -1,
        val inRaid: Boolean = false,
        val dungeonKey: String = "",
        val gameMode: String = "",
        val playTimeSec: Long = -1L,
        val heroCount: Int = -1,
        val dateTime: String = "",
        val modNames: List<String> = emptyList(),
        /** 根下 `dlc` 列表的 name 项（该存档启用的 DLC id） */
        val dlcNames: List<String> = emptyList(),
        val sizeBytes: Long = 0L,
        /** 根下 `applied_ugcs_1_0` 的完整 `{name, source}` 有序列表（保留 source 供精确匹配判断） */
        val modRefs: List<ModRef> = emptyList(),
    ) {
        /** 地点展示文本（与引擎 SetupProfile 一致：副本中显示区域名，否则显示小镇） */
        val areaLabel: String
            get() = if (inRaid) "${dungeonLabel(dungeonKey)} · 副本中" else "小镇 / 庄园"

        /** 难度/模式可读名称（game_mode 字段） */
        val modeLabel: String?
            get() = when (gameMode) {
                "" -> null
                "base" -> "Darkest"
                "radiant" -> "Radiant"
                "stygian" -> "Stygian"
                "bloodmoon" -> "Bloodmoon"
                "new_game_plus" -> "New Game+"
                else -> gameMode.replaceFirstChar { it.uppercase() }
            }

        val playTimeText: String?
            get() {
                val sec = playTimeSec
                if (sec < 0) return null
                val h = sec / 3600
                val m = (sec % 3600) / 60
                return when {
                    h >= 1 -> "${h}小时${m}分"
                    m >= 1 -> "${m}分"
                    else -> "${sec}秒"
                }
            }

        companion object {
            private val DUNGEON_NAMES = mapOf(
                "cove" to "海湾",
                "ruins" to "遗迹",
                "warrens" to "兽窟",
                "weald" to "荒野",
                "darkest" to "极暗地牢",
                "dd" to "极暗地牢",
                "town" to "小镇",
                "crimson_court" to "猩红庭院",
                "courtyard" to "猩红庭院",
                "farmstead" to "农场",
                "farm" to "农场",
                "mill" to "磨坊",
                "sluice" to "水闸",
                "ringing_gallery" to "回响画廊",
                "tutorial" to "序章古道",
                "old_road" to "旧道",
            )

            fun dungeonLabel(key: String): String {
                if (key.isBlank() || key == "none") return "副本"
                return DUNGEON_NAMES[key.lowercase()] ?: key
            }
        }
    }

    /** 读一个 `profile_N` 目录。解析失败只把对应字段留空，绝不抛异常打断启动器刷新。 */
    fun read(dir: File, previousProgress: SlotMeta? = null): SlotMeta {
        if (!dir.isDirectory) return SlotMeta()
        val gameFile = File(dir, "persist.game.json")
        var estateName = ""
        var inRaid = false
        var dungeonKey = ""
        var gameMode = ""
        var playTimeSec = -1L
        var dateTime = ""
        var modNames = emptyList<String>()
        var modRefs = emptyList<ModRef>()
        var dlcNames = emptyList<String>()

        if (gameFile.isFile && gameFile.length() in 1..32L * 1024 * 1024) {
            val bytes = runCatching { gameFile.readBytes() }.getOrNull()
            if (bytes != null && isTextJson(bytes)) {
                // textsave / 明文 JSON 存档（与引擎 0x74c9c0 对 '{' 分支的支持对应）
                runCatching {
                    val root = org.json.JSONObject(String(bytes, StandardCharsets.UTF_8).removePrefix("\uFEFF").trim())
                    val base = root.optJSONObject("base_root") ?: root
                    estateName = base.optString("estatename", "").cleanText()
                    dungeonKey = base.optString("raiddungeon", "").cleanText()
                    gameMode = base.optString("game_mode", "").cleanText()
                    inRaid = parseJsonBool(base.opt("inraid")) ?: (dungeonKey.isNotEmpty() && dungeonKey != "none")
                    val pt = base.optDouble("totalelapsed", -1.0)
                    if (!pt.isNaN() && pt >= 0) playTimeSec = pt.toLong()
                    dateTime = base.optString("date_time", "").cleanText()
                    val applied = base.optJSONObject("applied_ugcs_1_0")
                    modRefs = jsonModRefs(applied)
                    modNames = modRefs.map { it.name }
                    dlcNames = jsonModNames(base.optJSONObject("dlc"))
                }
            } else if (bytes != null) {
                val tree = B101View(bytes)
                val root = tree.rootAi
                if (root >= 0) {
                    estateName = tree.stringAt(tree.scalarChild(root, "estatename"))?.cleanText().orEmpty()
                    dungeonKey = tree.stringAt(tree.scalarChild(root, "raiddungeon"))?.cleanText().orEmpty()
                    gameMode = tree.stringAt(tree.scalarChild(root, "game_mode"))?.cleanText().orEmpty()
                    inRaid = tree.boolChild(root, "inraid") ?: (dungeonKey.isNotEmpty() && dungeonKey != "none")
                    val ptBi = tree.scalarChild(root, "totalelapsed")
                    if (ptBi >= 0) {
                        val f = tree.floatAt(ptBi)
                        if (!f.isNaN() && f.isFinite() && f >= 0) playTimeSec = f.toLong()
                    }
                    dateTime = tree.stringAt(tree.scalarChild(root, "date_time"))?.cleanText().orEmpty()
                    modRefs = runCatching { BinarySave.appliedRefs(bytes).orEmpty() }.getOrDefault(emptyList())
                    modNames = modRefs.map { it.name }
                    dlcNames = runCatching { BinarySave.listNames(bytes, "dlc").orEmpty() }.getOrDefault(emptyList())
                }
            }
        }

        // 开关和排序只写 persist.game.json，无需反复读取数十 MB 的战役日志和名册。
        if (previousProgress != null) return previousProgress.copy(
            estateName = estateName, inRaid = inRaid, dungeonKey = dungeonKey, gameMode = gameMode,
            playTimeSec = playTimeSec, dateTime = dateTime, modNames = modNames, dlcNames = dlcNames,
            modRefs = modRefs,
        )

        val week = readWeekFromLog(File(dir, "persist.campaign_log.json"))

        var heroCount = -1
        val rosterFile = File(dir, "persist.roster.json")
        if (rosterFile.isFile && rosterFile.length() in 1..64L * 1024 * 1024) {
            val raw = runCatching { rosterFile.readBytes() }.getOrNull()
            if (raw != null && isTextJson(raw)) {
                runCatching {
                    val root = org.json.JSONObject(String(raw, StandardCharsets.UTF_8).removePrefix("\uFEFF").trim())
                    val base = root.optJSONObject("base_root") ?: root
                    val heroes = base.optJSONObject("heroes")
                    if (heroes != null) heroCount = heroes.length() else base.optJSONArray("heroes")?.let { heroCount = it.length() }
                }
            } else if (raw != null) {
                runCatching {
                    val tree = B101View(raw)
                    val root = tree.rootAi
                    if (root >= 0) {
                        val heroes = tree.objChild(root, "heroes")
                        if (heroes >= 0) heroCount = tree.childCount(heroes)
                    }
                }
            }
        }

        val files = dir.listFiles().orEmpty()
        val size = files.filter { it.isFile }.sumOf { it.length() }

        return SlotMeta(
            estateName = estateName,
            week = week,
            inRaid = inRaid,
            dungeonKey = dungeonKey,
            gameMode = gameMode,
            playTimeSec = playTimeSec,
            heroCount = heroCount,
            dateTime = dateTime,
            modNames = modNames,
            dlcNames = dlcNames,
            sizeBytes = size,
            modRefs = modRefs,
        )
    }

    /** 只读 `persist.campaign_log.json` 的 `total_weeks`（供周自动事件触发后单次轻量查询，不解析名册等其它文件）。 */
    fun readWeek(dir: File): Int = readWeekFromLog(File(dir, "persist.campaign_log.json"))

    private fun readWeekFromLog(logFile: File): Int {
        var week = -1
        if (logFile.isFile && logFile.length() in 1..64L * 1024 * 1024) {
            val raw = runCatching { logFile.readBytes() }.getOrNull()
            if (raw != null && isTextJson(raw)) {
                runCatching {
                    val root = org.json.JSONObject(String(raw, StandardCharsets.UTF_8).removePrefix("\uFEFF").trim())
                    val base = root.optJSONObject("base_root") ?: root
                    val w = base.optInt("total_weeks", -1)
                    if (w in 0..1_000_000) week = w
                }
            } else if (raw != null) {
                runCatching {
                    val tree = B101View(raw)
                    val root = tree.rootAi
                    if (root >= 0) {
                        // 引擎在根节点下直接存了 total_weeks（与 chapters 平级），与界面 Week 一致
                        val directWeek = tree.intChild(root, "total_weeks")
                        if (directWeek != null && directWeek in 0..1_000_000) {
                            week = directWeek
                        } else {
                            val chapters = tree.objChild(root, "chapters")
                            if (chapters >= 0) {
                                var maxWeek = -1
                                tree.forEachChildObj(chapters) { childAi ->
                                    val w = tree.intChild(childAi, "chapterIndex")
                                    if (w != null && w in 1..100000 && w > maxWeek) maxWeek = w
                                }
                                week = maxWeek
                            }
                        }
                    }
                }
            }
        }
        return week
    }

    private fun isTextJson(bytes: ByteArray): Boolean {
        var i = 0
        if (bytes.size >= 3 && (bytes[0].toInt() and 0xff) == 0xef && (bytes[1].toInt() and 0xff) == 0xbb && (bytes[2].toInt() and 0xff) == 0xbf) i = 3
        while (i < bytes.size && (bytes[i] == ' '.code.toByte() || bytes[i] == '\n'.code.toByte() || bytes[i] == '\r'.code.toByte() || bytes[i] == '\t'.code.toByte())) i++
        return i < bytes.size && bytes[i] == '{'.code.toByte()
    }

    private fun parseJsonBool(v: Any?): Boolean? = when (v) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> when (v.lowercase()) { "true", "1" -> true; "false", "0" -> false; else -> null }
        else -> null
    }

    private fun jsonModNames(applied: org.json.JSONObject?): List<String> =
        jsonModRefs(applied).map { it.name }

    private fun jsonModRefs(applied: org.json.JSONObject?): List<ModRef> {
        if (applied == null) return emptyList()
        val keys = applied.keys().asSequence().toList().sortedWith { a, b ->
            val ia = a.toIntOrNull()
            val ib = b.toIntOrNull()
            when {
                ia != null && ib != null -> ia.compareTo(ib)
                ia != null -> -1
                ib != null -> 1
                else -> a.compareTo(b)
            }
        }
        return keys.mapNotNull { k ->
            val obj = applied.optJSONObject(k) ?: return@mapNotNull null
            val name = obj.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ModRef(name, obj.optString("source", ""))
        }
    }

    private fun String.cleanText(): String =
        filter { it == '\n' || it == '\t' || it >= ' ' }.trim().replace("\n", " ")

    /**
     * 只读 b101 视图。所有游标跳转都按 B 表跨度前进，结构不合法时提前停止，不越界不抛异常。
     * 节点用 A 表下标 `ai` 表示；标量子项位置用 B 表下标 `bi` 表示（找不到统一返回 -1）。
     */
    class B101View(val raw: ByteArray) {
        private val bb: ByteBuffer? =
            if (raw.size >= 0x40 && u16(0) == 0xB101) ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN) else null

        private val aOff: Int = bb?.getInt(0x18) ?: -1
        private val countA: Int = bb?.getInt(0x14) ?: 0
        private val bOff: Int = bb?.getInt(0x30) ?: -1
        private val countB: Int = bb?.getInt(0x2c) ?: 0
        private val blobOff: Int = bb?.getInt(0x3c) ?: -1
        private val blobSz: Int = bb?.getInt(0x38) ?: 0

        private val valid: Boolean
            get() = bb != null && aOff >= 0x40 && countA in 1..200_000 && bOff >= aOff + countA * 16L &&
                bOff + countB.toLong() * 12 <= blobOff.toLong() && countB in 0..2_000_000 &&
                blobOff >= 0x40 && blobSz >= 0 && blobOff.toLong() + blobSz <= raw.size.toLong()

        /**
         * A 表第 2 字段 `nodeName` 直接给出该对象名字在 B 表中的下标（bi）。
         * 注意 B 表 flags 里编码的 ai 只有 9 位（最大 511），对象数超过 511 的文件会回绕，
         * 所以对象映射一律以 A 表 nodeName 建立的 bi -> ai 反查表为准，绝不读 B flags 的 ai。
         */
        private val aToB: IntArray by lazy {
            val arr = IntArray(countA) { -1 }
            if (valid) {
                for (ai in 0 until countA) {
                    val nbi = u32s(aOff + ai * 16 + 4)
                    if (nbi in 0 until countB) arr[ai] = nbi
                }
            }
            arr
        }

        private val biToAi: IntArray by lazy {
            val rev = IntArray(countB) { -1 }
            if (valid) {
                for (ai in 0 until countA) {
                    val bi = aToB[ai]
                    if (bi in 0 until countB && rev[bi] < 0) rev[bi] = ai
                }
            }
            rev
        }

        val rootAi: Int
            get() {
                if (!valid) return -1
                for (i in 0 until countA) {
                    if (nodeParent(i) == -1) return i
                }
                return -1
            }

        private fun u32s(o: Int): Int {
            if (o < 0 || o + 4 > raw.size) return -1
            return (raw[o].toInt() and 0xff) or
                ((raw[o + 1].toInt() and 0xff) shl 8) or
                ((raw[o + 2].toInt() and 0xff) shl 16) or
                ((raw[o + 3].toInt() and 0xff) shl 24)
        }

        private fun i32(o: Int): Int = u32s(o)

        private fun u16(o: Int): Int =
            if (o in 0..(raw.size - 2)) (raw[o].toInt() and 0xff) or ((raw[o + 1].toInt() and 0xff) shl 8) else -1

        private fun nodeParent(ai: Int) = i32(aOff + ai * 16)
        fun childCount(ai: Int): Int = if (ai in 0 until countA) i32(aOff + ai * 16 + 8).coerceAtLeast(0) else 0
        private fun nodeSpan(ai: Int) = i32(aOff + ai * 16 + 12)

        private fun entFlags(bi: Int) = i32(bOff + bi * 12 + 8)
        private fun entOff(bi: Int) = u32s(bOff + bi * 12 + 4)
        private fun entLen(bi: Int) = (entFlags(bi) ushr 2) and 0x1ff

        private fun keyAt(bi: Int): String {
            if (bi !in 0 until countB) return ""
            val s = blobOff + entOff(bi)
            val kl = entLen(bi)
            if (kl <= 0 || kl > 511 || s < 0 || s + kl > raw.size) return ""
            return String(raw, s, kl - 1, StandardCharsets.UTF_8)
        }

        private inline fun forEachEntry(parentAi: Int, visit: (bi: Int, isObj: Boolean, childAi: Int) -> Unit) {
            if (parentAi !in 0 until countA) return
            val pbi = if (parentAi < aToB.size) aToB[parentAi] else -1
            if (pbi < 0) return
            val n = childCount(parentAi)
            if (n > 500_000) return
            var cursor = pbi + 1
            repeat(n) {
                if (cursor !in 0 until countB) return
                val cai = biToAi[cursor]
                if (cai >= 0) {
                    visit(cursor, true, cai)
                    val step = 1 + nodeSpan(cai)
                    cursor += if (step > 0) step else 1
                } else {
                    visit(cursor, false, -1)
                    cursor++
                }
            }
        }

        fun objChild(parentAi: Int, key: String): Int {
            var found = -1
            forEachEntry(parentAi) { bi, isObj, cai ->
                if (found < 0 && isObj && keyAt(bi) == key) found = cai
            }
            return found
        }

        fun scalarChild(parentAi: Int, key: String): Int {
            var found = -1
            forEachEntry(parentAi) { bi, isObj, _ ->
                if (found < 0 && !isObj && keyAt(bi) == key) found = bi
            }
            return found
        }

        fun forEachChildObj(parentAi: Int, visit: (Int) -> Unit) {
            forEachEntry(parentAi) { _, isObj, cai -> if (isObj) visit(cai) }
        }

        fun stringAt(bi: Int): String? {
            if (bi !in 0 until countB || !valid) return null
            val kl = entLen(bi)
            val keyEnd = blobOff + entOff(bi) + kl
            val a = (keyEnd + 3) and 3.inv()
            if (a < 0 || a + 4 > raw.size) return null
            val n = i32(a)
            if (n <= 0 || n > 65536 || a + 4L + n > raw.size.toLong()) return null
            if (raw[a + 4 + n - 1].toInt() != 0) return null
            val s = String(raw, a + 4, n - 1, StandardCharsets.UTF_8)
            if ('\uFFFD' in s) return null
            return s
        }

        fun intAt(bi: Int): Int? {
            if (bi !in 0 until countB || !valid) return null
            val keyEnd = blobOff + entOff(bi) + entLen(bi)
            val a = (keyEnd + 3) and 3.inv()
            if (a < 0 || a + 4 > raw.size) return null
            return i32(a)
        }

        fun floatAt(bi: Int): Float = intAt(bi)?.let { Float.fromBits(it) } ?: Float.NaN

        fun boolAt(bi: Int): Boolean? {
            if (bi !in 0 until countB || !valid) return null
            val keyEnd = blobOff + entOff(bi) + entLen(bi)
            if (keyEnd !in 0 until raw.size) return null
            return raw[keyEnd].toInt() != 0
        }

        fun intChild(parentAi: Int, key: String): Int? = intAt(scalarChild(parentAi, key))
        fun boolChild(parentAi: Int, key: String): Boolean? = boolAt(scalarChild(parentAi, key))
    }
}
