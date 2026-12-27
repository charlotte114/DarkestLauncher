package moe.ddlauncher.battle

import java.nio.ByteBuffer

internal fun ByteBuffer.ptr(i: Int) = getLong(i) and 0x0000ffffffffffffL

internal fun ByteBuffer.vector(i: Int, stride: Int, limit: Int): List<Long> {
    val start = ptr(i)
    val end = ptr(i + 8)
    val len = end - start
    require(len in 0L..(stride * limit).toLong() && len % stride == 0L && end <= ptr(i + 16))
    require(len == 0L || start >= 0x10000L && start % 4L == 0L)
    return List(len.toInt() / stride) { start + it * stride }
}

internal enum class PropKind { CURIO, DOOR, TRAP }
internal data class RaidInteraction(
    val prop: Long, val kind: PropKind, val onLeft: Boolean = false,
    val retainedSlot: Int = -1, val retainedKey: Int = 0,
)

/** 只在事件或一次操作确认中读取。交互使用原版世界范围，与镜头投影和队首英雄体型无关。 */
internal class RaidControls(private val base: Long, private val block: (Long, Int) -> ByteBuffer) {
    data class Status(val ready: Boolean, val interaction: RaidInteraction?, val torch: TorchState?,
                      val animationMs: Long? = null)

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
        val controls = ready && block(raid + 0x3e8, 8).ptr(0) == actor
        return s.copy(torch = torch(raid, ready && block(actor + 0x1020, 4).getFloat(0) <= 0f),
            controlsReady = controls, canCancel = controls && s.selected >= 0)
    }

    // Overlay_Camp::Update。镜像阶段可能滞后；进出场移动、技能栏淡出、上一个目标尚未消费时都不能点。
    fun camp(phase: Int): Status {
        val d = display() ?: return Status(false, null, null)
        val c = 0x1ce0
        val ready = (phase == MEAL_PHASE || phase == SKILL_PHASE) && d.getInt(c + 4) == phase &&
            d.get(c).toInt() == 0 && d.get(c + 8).toInt() == 0 && d.ptr(c + 0x10) == 0L &&
            d.getFloat(c + 0x18) == 0f && d.getInt(0x3b90) == 2 && permitted(d, true) &&
            (phase != SKILL_PHASE || d.get(c + 0x24).toInt() == 1 && d.getFloat(c + 0x20) == 1f)
        return Status(ready, null, null, animationDelay(d))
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
            !(content in 0..12 && 0x1c46 and (1 shl content) != 0) && menusClosed(d)
        val interaction = if (ready && !moving && d.getInt(0x2aa0) == 0) candidate(a, tiles, index, x, lead) else null
        return Status(ready, interaction, torch(raid, ready), animationDelay(d))
    }

    // 0xd7f610 调用 0xe623e0。暂停菜单打开时物件仍高亮，控制器也可能保持可用。
    // RaidDisplay 的基础层为 4（0xd540d0），上方四层的面板须全部退场，包含淡出阶段。
    private fun menusClosed(d: ByteBuffer): Boolean {
        val layers = d.vector(0x13e0, 24, 32)
        if (layers.size < 9) return false
        val menus = block(layers[5], 4 * 24)
        for (i in 0 until 4) {
            for (slot in menus.vector(i * 24, 8, 32)) {
                val panel = block(slot, 8).ptr(0)
                if (panel < 0x10000 || block(panel + 0x50, 4).getInt(0) != 0) return false
            }
        }
        return true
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
    private fun candidate(a: ByteBuffer, tiles: List<Long>, index: Int, x: Float,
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
            if (p.get(0x10).toInt() != 1) continue
            val inReach = p.get(0x123).toInt() == 1 && px in horizontal && py in vertical
            val kind = PropKind.entries.getOrNull(p.getInt(0xc))
            val atDoor = endpoint && kind == PropKind.DOOR && px in tileX..tileX + 360f && py in -1f..720f &&
                front in p.getFloat(0x10c)..p.getFloat(0x110) && floor in p.getFloat(0x114)..p.getFloat(0x118)
            if (!inReach && !atDoor) continue
            // 0xd5aa98 原版 W 跳过障碍物。它只在玩家自己过格时触发，不替玩家前进。
            if (kind == null || p.ptr(0) != base + (if (kind == PropKind.DOOR) 0x116caf8 else 0x116c968)) return null
            if (kind != PropKind.TRAP && p.ptr(0xd0) == 0L) return null
            if (kind != PropKind.DOOR && p.get(0x121).toInt() and 1 == 0) return null
            // 0xd7fe60 还有独立的陷阱碰撞框检查。未侦察到或已拆除的陷阱不可操作。
            if (kind == PropKind.TRAP && (horizontal.start > p.getFloat(0x100) || horizontal.endInclusive < p.getFloat(0xfc) ||
                    vertical.start > p.getFloat(0x108) || vertical.endInclusive < p.getFloat(0x104))) return null
            val target = RaidInteraction(addr, kind, onLeft = px < front)
            if (inReach) return target
            if (door != null) return null
            door = target
        }
        return door
    }

}
