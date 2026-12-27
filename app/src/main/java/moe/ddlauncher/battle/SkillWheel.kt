package moe.ddlauncher.battle

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

internal const val SKILL_INFO_MS = 350L
internal const val QUICK_RELEASE_MS = 150L

internal enum class Slide { STILL, AIM, SCROLL, CANCEL }

/** 只在越过起始容差时分流一次，此后允许在整个扇面换向、回拉。保留斜向首尾站位。 */
internal fun slideDirection(inward: Float, dy: Float, slop: Float, scrollable: Boolean): Slide {
    if (maxOf(abs(inward), abs(dy)) <= slop) return Slide.STILL
    if (scrollable && abs(dy) > 3f * abs(inward)) return Slide.SCROLL
    return if (inward > 0f) Slide.AIM else Slide.CANCEL
}

/** 圆心始终是按下点。顶、底行只转动扇面，头像、分界线和实际滑动方向共用一套角度。 */
internal class TargetFan(val units: List<BattleUnit>, y: Float) {
    private val step = when (units.size) {
        1 -> 124f
        2 -> 60f
        3 -> 42f
        else -> 32f
    }
    private val first: Float
    val start: Float
    val end: Float

    init {
        require(units.size in 1..ROWS)
        val span = step * (units.size - 1)
        fun room(height: Float) = Math.toDegrees(asin((height / RADIUS).coerceIn(-1f, 1f)).toDouble()).toFloat()
        // 顶部的移动按钮只有至多三名换位对象，最上方头像也要留出站位旗的空间。
        val lower = -room(y - 74f)
        first = (-span / 2f).coerceIn(lower, maxOf(lower, room(1080f - y - 74f) - span))
        start = maxOf(-86f, first - step / 2f, -room(y - 6f))
        end = minOf(86f, first + span + step / 2f, room(1080f - y - 6f))
    }

    fun angle(i: Int) = first + i * step
    fun left(i: Int) = if (i == 0) start else angle(i) - step / 2f
    fun right(i: Int) = if (i == units.lastIndex) end else angle(i) + step / 2f
    fun x(i: Int) = RADIUS * cos(Math.toRadians(angle(i).toDouble())).toFloat()
    fun y(i: Int) = RADIUS * sin(Math.toRadians(angle(i).toDouble())).toFloat()

    fun hit(dx: Float, dy: Float, previous: Int): Int {
        // 越过内圈就能选，不必把拇指拖到头像。回拉和跨扇区各留一小段防抖余量。
        val radius = if (previous < 0) ENTER else RETURN
        if (dx <= 0f || dx * dx + dy * dy < radius * radius) return -1
        val direction = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        if (direction !in start..end) return -1
        if (previous in units.indices && abs(direction - angle(previous)) <= step / 2f + 4f) return previous
        return ((direction - first) / step + .5f).toInt().coerceIn(units.indices)
    }

    companion object {
        const val RADIUS = 274f
        const val ENTER = 80f
        const val RETURN = 58f
    }
}

/** 第一次向内滑动就开始选技或移动。方向可先到，目标身份只能由本次原版选择确认。 */
internal class SkillWheel(private val source: BattleSnapshot, private val action: BattleAction, private val y: Float) {
    val slot = when (action) {
        is BattleAction.Skill -> action.index
        BattleAction.Move -> source.skills.size
        else -> error("只有战斗技能和移动可以瞄准")
    }
    private var selection: BattleSnapshot? = null
    private var releasedAt: Long? = null
    val released get() = releasedAt != null
    private var dx = 0f
    private var dy = 0f
    var fan: TargetFan? = null
        private set
    var index = -1
        private set
    val target get() = fan?.units?.getOrNull(index)
    val pending get() = selection == null

    // 唯一允许跨版本延续的手势是同一行动者从原选择切到按住的槽位。展开后不再重排方向。
    fun accept(next: RaidState): Boolean {
        if (next !is BattleSnapshot) return false
        selection?.let { return it.matches(next) }
        if (!source.controlsReady || !source.allows(action) || next.selected != slot ||
            !next.controlsReady || !next.canCancel || !next.allows(action)) return false
        if (source.selected == slot) {
            if (!source.matches(next)) return false
        } else if (next.version - source.version <= 0 || next.selectionSource != source.version ||
            next.round != source.round || next.turn != source.turn || next.mode != source.mode ||
            next.opponents != source.opponents ||
            next.actor.copy(x = source.actor.x, enabled = source.actor.enabled) != source.actor ||
            next.party != source.party || next.skills != source.skills) return false
        val legal = next.targets.filter { it.enabled }
        if (legal.size > ROWS || legal.any { !next.allows(BattleAction.Target(it.guid)) }) return false
        if (action == BattleAction.Move && (!next.friendly || legal.size >= ROWS || legal.any { it.guid == next.actor.guid })) return false
        selection = next
        if (legal.isNotEmpty()) fan = TargetFan(legal, y)
        index = fan?.hit(dx, dy, -1) ?: -1
        return true
    }

    fun aim(dx: Float, dy: Float) {
        if (released) return
        this.dx = dx
        this.dy = dy
        index = fan?.hit(dx, dy, index) ?: -1
    }

    // 快划可能在原版首次 Update 返回前结束。只冻结一次明确向外的松手，不重试选技。
    fun deferRelease(time: Long): Boolean {
        if (!pending || released || dx <= 0f || dx * dx + dy * dy < TargetFan.ENTER * TargetFan.ENTER) return false
        releasedAt = time
        return true
    }

    fun release(current: BattleSnapshot, now: Long = 0L): BattleAction.Target? {
        val chosen = target ?: return null
        index = -1
        releasedAt?.let { if (now - it !in 0..QUICK_RELEASE_MS) return null }
        return BattleAction.Target(chosen.guid).takeIf { selection?.matches(current) == true && current.allows(it) }
    }
}
