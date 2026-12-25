package moe.ddlauncher.battle

import java.nio.ByteBuffer
import kotlin.math.roundToInt

internal fun ByteBuffer.ptr(i: Int) = getLong(i) and 0x0000ffffffffffffL

internal fun ByteBuffer.vector(i: Int, stride: Int, limit: Int): List<Long> {
    val start = ptr(i)
    val end = ptr(i + 8)
    val len = end - start
    require(len in 0L..(stride * limit).toLong() && len % stride == 0L && end <= ptr(i + 16))
    require(len == 0L || start >= 0x10000L && start % 4L == 0L)
    return List(len.toInt() / stride) { start + it * stride }
}

internal enum class PropKind { CURIO, DOOR, TRAP, OBSTACLE }
internal data class RaidInteraction(val prop: Long, val kind: PropKind, val tap: BattleTap)

/** 2.2.2 的副本输入许可和原生触摸区域。只在事件或一次操作确认中读取，不保留引擎对象。 */
internal class RaidControls(private val base: Long, private val block: (Long, Int) -> ByteBuffer) {
    data class Status(val ready: Boolean, val interaction: RaidInteraction?, val torch: TorchState?,
                      val animationMs: Long? = null, val campView: Long = 0L)

    private fun display(): ByteBuffer? {
        val address = block(base + 0xb1a1f668, 8).ptr(0)
        if (address == 0L) return null
        return block(address, 0x3d98).takeIf { it.ptr(0) == base + 0x1186fe8 }
    }

    private fun permitted(d: ByteBuffer, exploring: Boolean): Boolean {
        if (d.getInt(0x3590) != 0 || d.ptr(0x3d90) != 0L || d.getLong(0x2e10) != 0L ||
            d.getInt(0x2b70) != 0 || d.getInt(0x31f0) and 4.inv() != 0) return false
        val address = block(base + 0xb1a21040, 8).ptr(0)
        if (address == 0L) return false
        val c = block(address, 0x17c)
        if (c.ptr(0) != base + 0x114d1d8 || c.get(0x162).toInt() != 1) return false
        // 触屏使用 STATE_Null；不能要求正在用手柄的 STATE_Explore。
        return when (c.getInt(0x178)) {
            -1 -> true
            2 -> exploring
            0, 1 -> !exploring
            else -> false
        }
    }

    // 0x9650e0 / 0xba2fc0：当前生效的光照配置是最后一个非空槽；不自行扣减或预测亮度。
    private fun torch(raid: Long, ready: Boolean): TorchState? {
        val settings = block(raid + 0x5c50, 0x248)
        val light = settings.getFloat(0x244)
        if (light !in 0f..100f) return null
        val mode = (3 downTo 0).map { settings.ptr(it * 8) }.firstOrNull { it != 0L } ?: return null
        return TorchState(light.toInt(), ready && light > 0 && block(mode + 0x101, 1).get(0).toInt() == 1)
    }

    // Overlay_Camp 使用独立于战斗的阶段字段。夜袭交接时两者冲突，不能转发任何一侧的操作。
    private fun camping(raid: Long) = block(raid + 0x5098, 4).getInt(0) != 0

    fun battle(raid: Long, s: BattleSnapshot): RaidState {
        if (camping(raid)) return RaidState.Waiting
        val actor = block(raid + 0x4920, 8).ptr(0)
        val d = if (actor != 0L) display() else null
        val ready = d != null && permitted(d, false)
        val cancel = ready && s.selected >= 0 && block(raid + 0x3e8, 8).ptr(0) == actor
        return s.copy(torch = torch(raid, ready && block(actor + 0x1020, 4).getFloat(0) <= 0f), canCancel = cancel)
    }

    // Overlay_Camp::Update。镜像阶段可能滞后；进出场移动、技能栏淡出、上一个目标尚未消费时都不能点。
    fun camp(phase: Int): Status {
        val d = display() ?: return Status(false, null, null)
        val c = 0x1ce0
        val ready = (phase == MEAL_PHASE || phase == SKILL_PHASE) && d.getInt(c + 4) == phase &&
            d.get(c).toInt() == 0 && d.get(c + 8).toInt() == 0 && d.ptr(c + 0x10) == 0L &&
            d.getFloat(c + 0x18) == 0f && d.getInt(0x3b90) == 2 && permitted(d, true) &&
            (phase != SKILL_PHASE || d.get(c + 0x24).toInt() == 1 && d.getFloat(c + 0x20) == 1f)
        return Status(ready, null, null, animationDelay(d), d.ptr(0x2d90))
    }

    fun explore(raid: Long, area: Long, x: Float, lead: ByteBuffer, moving: Boolean): Status {
        val d = display() ?: return Status(false, null, null)
        val a = block(area, 0x120)
        val tiles = a.vector(0, 0xc8, 256)
        if (tiles.isEmpty() || !x.isFinite()) return Status(false, null, null)
        val index = ((x + 360f) * (1f / 720f)).toInt().coerceIn(tiles.indices)
        val tile = block(tiles[index], 0xc8)
        val content = tile.getInt(0xa0)
        // 0xce3490 先清扎营阶段再处理夜袭；0x1c46 同时排除了三种伏击格 (2/11/12)。
        val ready = !camping(raid) && d.getInt(0x3b90) == 2 && permitted(d, true) &&
            block(raid + 0x55cc, 1).get(0).toInt() == 1 &&
            !(content in 0..12 && 0x1c46 and (1 shl content) != 0)
        val interaction = if (ready && !moving) candidate(d, a, tiles, index, x, lead) else null
        return Status(ready, interaction, torch(raid, ready), animationDelay(d))
    }

    // 关闭奇物弹窗、换位和光照跨档可能排入多段演出。0xd58990 每次只扣队首的
    // +0xa4 剩余秒数，0xd68324 出队时没有状态通知。用这次事件的时长安排一次收尾，
    // 绝不用预计时长推断输入已解锁。只接受短且完整的 deque，跨块或短读仍安全禁用。
    private fun animationDelay(d: ByteBuffer): Long? {
        val count = d.getLong(0x2e10)
        if (count !in 1L..8L) return null
        val start = d.getLong(0x2e08)
        val map = d.ptr(0x2df0)
        if (start !in 0L..31L || map < 0x10000 || map % 8 != 0L ||
            map + ((start + count + 15) / 16) * 8 > d.ptr(0x2df8)) return null
        var seconds = 0f
        for (i in start until start + count) {
            val page = block(map + (i / 16) * 8, 8).ptr(0)
            if (page < 0x10000) return null
            val left = block(page + (i % 16) * 0x160 + 0xa4, 4).getFloat(0)
            if (left !in -1f..15f) return null
            seconds += left.coerceAtLeast(0f)
        }
        return (seconds * 1000).toLong().coerceAtMost(15000L) + 250L
    }

    // GetInteractableProp (0xd80090)：按引擎顺序只考虑第一个候选。普通物件的范围是
    // 队首到队伍锚点 + 朝向 * 交互距离，不是整张地图格；走廊两端另有门的回退判定。
    private fun candidate(d: ByteBuffer, a: ByteBuffer, tiles: List<Long>, index: Int, x: Float,
                          lead: ByteBuffer): RaidInteraction? {
        val reach = block(base + 0xb1a7d658, 8)
        val front = lead.getFloat(0xa64)
        val floor = lead.getFloat(0xa68)
        val end = x + reach.getFloat(0) * lead.getFloat(0xa70)
        val horizontal = minOf(front, end)..maxOf(front, end)
        val vertical = floor..floor + reach.getFloat(4)
        val corridor = a.getInt(0x1c) == 1
        val endpoint = corridor && (index == 0 || index == tiles.lastIndex)
        val tileX = if (endpoint) block(tiles[index] + 0x3c, 4).getFloat(0) else 0f
        var door: RaidInteraction? = null
        for (slot in a.vector(0x108, 8, 128)) {
            val addr = block(slot, 8).ptr(0)
            val p = block(addr, 0x128)
            val px = p.getFloat(0xe0)
            val py = p.getFloat(0xe4)
            val kind = PropKind.entries.getOrNull(p.getInt(0xc)) ?: continue
            val inReach = px in horizontal && py in vertical
            val atDoor = endpoint && kind == PropKind.DOOR && px in tileX..tileX + 360f && py in -1f..720f &&
                front in p.getFloat(0x10c)..p.getFloat(0x110) && floor in p.getFloat(0x114)..p.getFloat(0x118)
            if (!inReach && !atDoor) continue
            if (p.get(0x10).toInt() != 1 || p.get(0x123).toInt() != 1) continue
            if (p.ptr(0) != base + (if (kind == PropKind.DOOR) 0x116caf8 else 0x116c968)) return null
            if (kind != PropKind.TRAP && p.ptr(0xd0) == 0L) return null
            if (kind == PropKind.OBSTACLE) {
                // 沉船等不是可点的奇物。0xd59208 在跨入 content=4 的格子时弹窗；仅在
                // 已进入原生交互范围且下一格就是这道障碍时允许一次短按，不越过、不开铲。
                val next = tiles.getOrNull(index + 1) ?: return null
                val obstacle = block(next, 0xc8)
                val center = obstacle.getFloat(0x3c)
                if (!corridor || end <= front || obstacle.getInt(0xa0) != 4 || px !in center..center + 360f ||
                    center - 360f - x !in 0f..44f) return null
                return RaidInteraction(addr, kind, BattleTap(1620, 520))
            }
            if (kind != PropKind.DOOR && p.get(0x121).toInt() and 1 == 0) return null
            // 0xd7fe60 还有独立的陷阱碰撞框检查。未侦察到或已拆除的陷阱不可操作。
            if (kind == PropKind.TRAP && (horizontal.start > p.getFloat(0x100) || horizontal.endInclusive < p.getFloat(0xfc) ||
                    vertical.start > p.getFloat(0x108) || vertical.endInclusive < p.getFloat(0x104))) return null
            val hit = project(d, p, kind) ?: return null
            val target = RaidInteraction(addr, kind, hit)
            if (inReach) return target
            if (door != null) return null
            door = target
        }
        return door
    }

    // Panel_DungeonView::投影 0xd0a0f0；命中测试 0xd0a650 对门只检查 X，门上方避开英雄。
    // 使用当前矩阵和 Prop 的原生命中框，不能按队员人数、黑边宽度或走廊格子估算。
    private fun project(d: ByteBuffer, p: ByteBuffer, kind: PropKind): BattleTap? {
        val v = viewport(d.ptr(0x2d90)) ?: return null
        val width = p.getFloat(0x100) - p.getFloat(0xfc)
        val height = p.getFloat(0x108) - p.getFloat(0x104)
        if (width !in 12f..1400f || height !in 6f..1400f) return null
        val x = p.getFloat(0xfc) + width / 2f
        val y = p.getFloat(0x104) + height / 2f
        return project(v, x, y, p.getFloat(0xe8), kind == PropKind.DOOR)
    }

    private fun viewport(view: Long): ByteBuffer? {
        if (view == 0L) return null
        val v = block(view, 0x7fc)
        return v.takeIf { it.ptr(0) == base + 0x1183848 && it.getFloat(0x7f4) == 1920f && it.getFloat(0x7f8) == 720f }
    }

    // 0xd5da2c 营地命中框，角色围坐在不同深度，不能沿用走廊横坐标和高度。
    fun campTaps(view: Long, actors: List<ByteBuffer>): Map<Int, BattleTap> {
        val v = viewport(view) ?: return emptyMap()
        val half = block(base + 0xb1a22a30, 4).getFloat(0) / 2f
        if (half !in 12f..220f) return emptyMap()
        val taps = actors.map { hero ->
            val x = hero.getFloat(0x48)
            val y = hero.getFloat(0x4c) + 117.5f
            val z = hero.getFloat(0xa6c)
            val tap = project(v, x, y, z) ?: return emptyMap()
            if (tap.y !in 385..650 || kotlin.math.abs(hero.getFloat(0x60) - tap.x) > 3f) return emptyMap()
            tap
        }
        if (actors.zipWithNext().any { (a, b) -> a.getFloat(0x48) - b.getFloat(0x48) <= half + 8f } ||
            taps.zipWithNext().any { (a, b) -> a.x - b.x < 64 }) return emptyMap()
        return actors.indices.associate { actors[it].getInt(0x12f4) to taps[it] }
    }

    private fun project(v: ByteBuffer, x: Float, y: Float, z: Float, door: Boolean = false): BattleTap? {
        fun component(i: Int) = v.getFloat(i) * x + v.getFloat(i + 16) * y + v.getFloat(i + 32) * z + v.getFloat(i + 48)
        val w = component(0x22c)
        if (!w.isFinite() || w <= 0f) return null
        val sx = (1f + component(0x220) / w) * 960f
        val sy = if (door) 260f else (1f - component(0x224) / w) * 360f
        if (sx !in 40f..1880f || sy !in 165f..697f) return null
        return BattleTap(sx.roundToInt(), sy.roundToInt())
    }
}
