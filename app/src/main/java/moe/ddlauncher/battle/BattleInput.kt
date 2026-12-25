package moe.ddlauncher.battle

import kotlin.math.abs
import kotlin.math.roundToInt

/** 只使用普通 16:9 逻辑画布。目标的横坐标是 Actor 在场上的投影，不按人数平均分屏。 */
internal data class BattleTap(val x: Int, val y: Int)

// 5～7 个技能时跳过键与装备面板重叠，不猜测其他布局的命中区域。
internal const val MAX_NATIVE_SKILLS = 7
internal const val MAX_WITH_PASS = 4
internal const val ROWS = 4

/** 等待时保留上次的版面，但绘制用的副本不能再产生任何操作。探索和退出都会丢弃它。 */
internal class RaidPanels {
    var state: RaidState = RaidState.Outside
        private set
    var content: BattleSnapshot? = null
        private set
    val visible get() = state != RaidState.Outside
    val input get() = state as? RaidInput
    val explore get() = state as? ExploreSnapshot
    val showingDetails get() = explore != null && explore?.camp == null || state == RaidState.Exploring ||
        content?.let { it.selected < 0 && (state != RaidState.Waiting || it.targets.isEmpty()) } == true

    fun show(next: RaidState) {
        if (state == next) return
        state = next
        content = when (next) {
            RaidState.Outside, RaidState.Exploring, is ExploreSnapshot -> null
            RaidState.Waiting -> content?.let { old ->
                old.copy(skills = old.skills.map { it.copy(enabled = false) },
                    targets = old.targets.map { it.copy(enabled = false) },
                    selected = -1, area = false, moveEnabled = false, passEnabled = false, canCancel = false, torch = null)
            }
            is BattleSnapshot -> next
        }
    }
}

internal val RaidInput.maxScroll get() = if (this is BattleSnapshot) (skills.size - ROWS).coerceAtLeast(0) else 0

/** 输入、绘制都按行滚动。换人回到顶部；原生底栏选中屏外的技能时只滚动必要的行数。 */
internal fun BattleSnapshot.scrollAfter(old: BattleSnapshot?, offset: Float): Float {
    val newActor = old?.actor?.guid != actor.guid
    var top = if (newActor) 0 else offset.roundToInt()
    if (selected in skills.indices && (newActor || old?.selected != selected)) {
        top = top.coerceIn(selected - ROWS + 1, selected)
    }
    return top.coerceIn(0, maxScroll).toFloat()
}

internal fun snapRow(start: Float, end: Float): Float {
    val delta = end - start
    return if (abs(delta) in 0.28f..0.5f && start % 1f == 0f) {
        start + if (delta > 0f) 1f else -1f
    } else end.roundToInt().toFloat()
}

internal fun RaidInput.footerAction(left: Boolean, dx: Float): BattleAction? = when {
    this is ExploreSnapshot && camp != null -> when {
        left -> null
        camp.selected >= 0 -> BattleAction.CampCancel.takeIf { tap(it) != null }
        else -> BattleAction.Rest.takeIf { tap(it) != null }
    }
    // 战斗右下分成两个独立热区。留出中缝，取消不可用时也不把左半边当作减光。
    !left && this is BattleSnapshot && dx < -4f -> BattleAction.Cancel.takeIf { tap(it) != null }
    !left && this is BattleSnapshot && dx <= 4f -> null
    !left -> BattleAction.Torch.takeIf { torch?.enabled == true }
    this is ExploreSnapshot -> BattleAction.Move.takeIf { canMove }
    this is BattleSnapshot && dx < 0 && moveEnabled -> BattleAction.Move
    this is BattleSnapshot && dx >= 0 && passEnabled -> BattleAction.Pass
    else -> null
}

internal fun RaidInput.rowAction(left: Boolean, row: Float, scroll: Float): BattleAction? {
    if (!row.isFinite() || row < 0f || row >= ROWS) return null
    if (this is ExploreSnapshot) {
        if (!left) {
            val action = when (camp?.phase) {
                MEAL_PHASE -> BattleAction.Meal(row.toInt())
                SKILL_PHASE -> BattleAction.CampSkill(row.toInt())
                else -> return null
            }
            return action.takeIf { tap(it) != null }
        }
        return party.singleOrNull { it.rank == row.toInt() + 1 && it.enabled && it.guid != selected }
            ?.let { BattleAction.Hero(it.guid) }
    }
    if (this !is BattleSnapshot) return null
    if (left) {
        val index = (scroll + row).toInt()
        return if (skills.getOrNull(index)?.enabled == true) BattleAction.Skill(index) else null
    }
    if (selected < 0) return null
    val rank = row.toInt() + 1
    return targets.singleOrNull { it.enabled && rank in it.rank until it.rank + it.size }
        ?.let { BattleAction.Target(it.guid) }
}

/** 敌方卡片按 GUID 捕获一根手指。卡内允许自然晃动；任一采样离开即作废，滑回也不重新武装。 */
internal class MonsterPress(val target: BattleAction.Target, private val pointer: Int) {
    private var dismiss: (() -> Unit)? = null
    val previewing get() = dismiss != null
    var cancelled = false
        private set

    fun preview(open: () -> (() -> Unit)?) {
        if (cancelled || previewing) return
        dismiss = open()
        if (!previewing) cancel() // 无法安全预览时不能把一次长按退化成盲发。
    }

    fun sample(id: Int, hit: BattleAction?) {
        if (id != pointer || hit != target) cancel()
    }

    fun cancel() {
        cancelled = true
        dismiss?.invoke()
        dismiss = null
    }

    /** 只有 UP 能取得操作，先撤销悬停，再交给抬手时的原生许可复查。 */
    fun release(): BattleAction.Target? {
        if (cancelled) return null
        cancel()
        return target
    }
}

/** 回合开始的相机回弹会改变行动者的血条位置。不拿它定位技能，其余数据包括目标坐标必须稳定。 */
internal fun BattleSnapshot.matches(fresh: BattleSnapshot?): Boolean =
    fresh != null && this == fresh.copy(actor = fresh.actor.copy(x = actor.x))

/** 走廊滚动、换位回弹会改变投影。身份、顺序、姿态、可用性、区域或候选变更均拒绝；
 * 只有重新读取的队伍坐标可以用来点击，不能用画面上旧的横坐标。 */
internal fun RaidInput.confirmed(fresh: RaidState): RaidInput? = when {
    this is BattleSnapshot && fresh is BattleSnapshot && matches(fresh) -> fresh
    this is ExploreSnapshot && fresh is ExploreSnapshot && sameContext(fresh) -> fresh
    else -> null
}

private fun ExploreSnapshot.sameContext(fresh: ExploreSnapshot): Boolean {
    if (party.size != fresh.party.size) return false
    val prop = interaction
    val next = fresh.interaction
    if (prop != null && next != null && (abs(prop.tap.x - next.tap.x) > 40 || abs(prop.tap.y - next.tap.y) > 16)) return false
    return copy(party = party.mapIndexed { i, unit -> unit.copy(x = fresh.party[i].x) },
        interaction = if (prop != null && next != null) prop.copy(tap = next.tap) else prop) == fresh
}

internal fun RaidInput.tap(action: BattleAction): BattleTap? {
    if (this is ExploreSnapshot) {
        if (camp != null) return camp.tap(this, action)
        return when (action) {
            BattleAction.Interact -> interaction?.tap?.takeUnless { moving }
            BattleAction.Move -> if (canMove && moveSlot in 1..MAX_NATIVE_SKILLS) BattleTap(555 + 76 * moveSlot, 790) else null
            is BattleAction.Hero -> {
                val target = party.singleOrNull { it.guid == action.guid } ?: return null
                if (!target.enabled || target.guid == selected || party.none { it.guid == selected } ||
                    party.any { it.x !in 40..1880 } || party.zipWithNext().any { (a, b) -> a.x - b.x < 64 }) return null
                BattleTap(target.x, 530)
            }
            else -> null
        }
    }
    if (this !is BattleSnapshot) return null
    val n = skills.size
    return when (action) {
        is BattleAction.Skill -> if (skills.getOrNull(action.index)?.enabled == true && action.index < MAX_NATIVE_SKILLS)
            BattleTap(555 + 76 * action.index, 790) else null
        BattleAction.Move -> if (moveEnabled && n <= MAX_NATIVE_SKILLS) BattleTap(555 + 76 * n, 790) else null
        BattleAction.Pass -> if (passEnabled && n <= MAX_WITH_PASS) BattleTap(606 + 76 * n, 790) else null
        BattleAction.Cancel -> when {
            !canCancel || selected < 0 -> null
            selected == n && n > 0 -> tap(BattleAction.Move)
            selected in skills.indices -> tap(BattleAction.Skill(selected))
            else -> null
        }
        is BattleAction.Target -> {
            if (selected !in 0..n || (selected == n && !moveEnabled) ||
                (selected < n && !skills[selected].enabled)) return null
            val unit = targets.singleOrNull { it.guid == action.guid && it.enabled } ?: return null
            if (targets.any { it.x !in 40..1880 }) return null
            if (targets.zipWithNext().any { (a, b) ->
                if (friendly) a.x - b.x < 64 else b.x - a.x < 64
            }) return null
            BattleTap(unit.x, 530)
        }
        is BattleAction.Meal, is BattleAction.CampSkill, BattleAction.CampCancel, BattleAction.Rest,
        is BattleAction.Hero, BattleAction.Interact, BattleAction.Torch -> null
    }
}
