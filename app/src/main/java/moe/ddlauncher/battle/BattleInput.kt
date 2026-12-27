package moe.ddlauncher.battle

import kotlin.math.abs
import kotlin.math.roundToInt

internal const val MAX_NATIVE_SKILLS = 64
internal const val ROWS = 4
internal const val HOLD_MS = 500L

// 跳过、休息和立即生效的营地技能都要主动长按确认。达到时长只提示，松手才提交。
internal fun RaidInput.requiresHold(action: BattleAction): Boolean = when (action) {
    BattleAction.Pass, BattleAction.Rest -> true
    is BattleAction.CampSkill -> (this as? ExploreSnapshot)?.camp?.skills?.getOrNull(action.index)?.targeted != true
    else -> false
}

internal fun RaidInput.canRelease(action: BattleAction, durationMs: Long) =
    allows(action) && (!requiresHold(action) || durationMs >= HOLD_MS)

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

internal fun RaidInput.maxScroll(rows: Int) = if (this is BattleSnapshot) (skills.size - rows).coerceAtLeast(0) else 0
internal val RaidInput.maxScroll get() = maxScroll(ROWS)

/** 输入、绘制都按行滚动。换人回到顶部；原生底栏选中屏外的技能时只滚动必要的行数。 */
internal fun BattleSnapshot.scrollAfter(old: BattleSnapshot?, offset: Float, rows: Int = ROWS): Float {
    val reset = old == null || old.actor.guid != actor.guid || old.mode != mode
    var top = if (reset) 0 else offset.roundToInt()
    if (selected in skills.indices && (reset || old.selected != selected)) {
        top = top.coerceIn(selected - rows + 1, selected)
    }
    return top.coerceIn(0, maxScroll(rows)).toFloat()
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
        camp.selected >= 0 -> BattleAction.CampCancel.takeIf { allows(it) }
        else -> BattleAction.Rest.takeIf { allows(it) }
    }
    // 战斗右下分成两个独立热区。留出中缝，取消不可用时也不把左半边当作减光。
    !left && this is BattleSnapshot && dx < -4f -> BattleAction.Cancel.takeIf { allows(it) }
    !left && this is BattleSnapshot && dx <= 4f -> null
    !left -> BattleAction.Torch.takeIf { allows(it) }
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
            return action.takeIf { allows(it) }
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

/** 短点锁定按下的 GUID。长按后可在右栏内换目标，经过空位时仅撤销悬停。 */
internal class MonsterPress(
    private val snapshot: BattleSnapshot,
    initial: BattleAction.Target,
    private val pointer: Int,
    private val preview: (BattleSnapshot, BattleAction.Target) -> (() -> Unit)?,
) {
    private val enemy = !snapshot.friendly && snapshot.selected in snapshot.skills.indices
    private var dismiss: (() -> Unit)? = null
    var target: BattleAction.Target? = initial.takeIf { snapshot.allows(it) }
        private set
    var aiming = false
        private set
    var cancelled = target == null
        private set

    fun hold() {
        if (cancelled || aiming) return
        aiming = true
        openPreview()
    }

    fun sample(id: Int, hit: BattleAction?, inside: Boolean, beyondSlop: Boolean, afterHold: Boolean = aiming) {
        if (cancelled) return
        if (id != pointer || !inside) return cancel()
        // MOVE 可能晚于长按定时任务才送达，历史采样仍使用当时的短点规则。
        if (!afterHold) {
            // 敌方短点允许在同一张多格卡内晃动，友方和移动仍受系统触摸阈值限制。
            if (hit != target || !enemy && beyondSlop) cancel()
            return
        }
        if (!aiming) hold()
        if (cancelled) return
        val next = hit as? BattleAction.Target
        if (next == target) return
        closePreview()
        target = next?.takeIf { snapshot.allows(it) }
        openPreview()
    }

    private fun openPreview() {
        val current = target ?: return
        if (enemy) dismiss = preview(snapshot, current) ?: return cancel()
    }

    private fun closePreview() {
        val close = dismiss
        dismiss = null
        close?.invoke()
    }

    fun cancel() {
        cancelled = true
        target = null
        closePreview()
    }

    /** 只有 UP 能取得目标，先撤销悬停，再交给抬手时的原生许可复查。 */
    fun release(): BattleAction.Target? {
        val result = target
        cancel()
        return result
    }
}

/** 相机回弹只影响投影。保留队伍与目标顺序，逐项核对除横坐标外的全部信息。 */
private fun List<BattleUnit>.withPositionsOf(fresh: List<BattleUnit>) =
    mapIndexed { i, unit -> unit.copy(x = fresh[i].x) }

internal fun BattleSnapshot.matches(fresh: BattleSnapshot?): Boolean =
    fresh != null && targets.size == fresh.targets.size &&
        copy(actor = actor.copy(x = fresh.actor.x), targets = targets.withPositionsOf(fresh.targets)) == fresh

internal fun RaidInput.confirmed(fresh: RaidState): RaidInput? = when {
    this is BattleSnapshot && fresh is BattleSnapshot && matches(fresh) -> fresh
    this is ExploreSnapshot && fresh is ExploreSnapshot && party.size == fresh.party.size &&
        copy(party = party.withPositionsOf(fresh.party)) == fresh -> fresh
    else -> null
}

internal fun RaidInput.allows(action: BattleAction): Boolean {
    if (this is ExploreSnapshot && camp != null) return camp.allows(this, action)
    if (action == BattleAction.Torch) return torch?.enabled == true
    if (this is ExploreSnapshot) {
        return when (action) {
            BattleAction.Interact -> !moving && interaction != null
            BattleAction.Move -> canMove && moveSlot in 1..MAX_NATIVE_SKILLS
            is BattleAction.Hero -> action.guid != selected && party.any { it.guid == selected } &&
                party.singleOrNull { it.guid == action.guid }?.enabled == true
            else -> false
        }
    }
    if (this !is BattleSnapshot || skills.size > MAX_NATIVE_SKILLS) return false
    val selectedEnabled = if (selected == skills.size) moveEnabled else skills.getOrNull(selected)?.enabled == true
    return when (action) {
        is BattleAction.Skill -> skills.getOrNull(action.index)?.enabled == true
        BattleAction.Move -> moveEnabled
        BattleAction.Pass -> passEnabled
        BattleAction.Cancel -> canCancel && selectedEnabled
        is BattleAction.Target -> selectedEnabled && targets.singleOrNull { it.guid == action.guid }?.enabled == true
        else -> false
    }
}

/** 只有怪物悬停预览需要画布坐标。原生动作按 GUID 和槽位执行。 */
internal fun BattleSnapshot.previewX(target: BattleAction.Target, canvasWidth: Int = 1920): Int? {
    if (friendly || selected !in skills.indices || !allows(target) || canvasWidth !in 1920..2592) return null
    if (targets.any { it.x !in 40..(canvasWidth - 40) } || targets.zipWithNext().any { (a, b) -> b.x - a.x < 64 }) return null
    return targets.single { it.guid == target.guid }.x
}
