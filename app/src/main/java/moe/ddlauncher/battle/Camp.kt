package moe.ddlauncher.battle

internal const val MEAL_PHASE = 3
internal const val SKILL_PHASE = 6

internal data class CampMeal(val amount: Int, val enabled: Boolean)
internal data class CampSkill(val id: String, val cost: Int, val targeted: Boolean, val enabled: Boolean)

/** 营地是一次独立的输入上下文。阶段及营地技能索引均不是战斗状态。 */
internal data class CampState(
    val phase: Int, val points: Int, val stress: List<Int?>,
    val ready: Boolean = false, val food: Int? = null, val meals: List<CampMeal> = emptyList(),
    val skills: List<CampSkill> = emptyList(), val selected: Int = -1, val canRest: Boolean = false,
    val heroTaps: Map<Int, BattleTap> = emptyMap(),
)

// 立即生效的自身/群体技能和结束扎营不能轻触误发。单体由第二次选人确认，用餐沿用原版双击。
internal fun RaidInput.requiresHold(action: BattleAction): Boolean = when (action) {
    BattleAction.Rest -> true
    is BattleAction.CampSkill -> (this as? ExploreSnapshot)?.camp?.skills?.getOrNull(action.index)?.targeted != true
    else -> false
}

internal fun CampState.tap(snapshot: ExploreSnapshot, action: BattleAction): BattleTap? {
    if (!ready) return null
    if (phase == MEAL_PHASE) {
        if (action !is BattleAction.Meal || meals.size != 4) return null
        val meal = meals.getOrNull(action.index) ?: return null
        if (!meal.enabled || food == null || meal.amount !in 0..food) return null
        // 只转发本次点击。原版第一下显示说明，是否在双击时间内由引擎判断。
        return BattleTap(849 + 74 * action.index, 218)
    }
    if (phase != SKILL_PHASE) return null
    if (selected != -1 && skills.getOrNull(selected)?.let { it.targeted && it.enabled } != true) return null
    return when (action) {
        is BattleAction.Hero -> {
            if (action.guid == snapshot.selected || snapshot.party.none { it.guid == action.guid && it.enabled }) null
            else heroTaps[action.guid]
        }
        is BattleAction.CampSkill, BattleAction.CampCancel -> {
            // 0xd01c00 与战斗不同：点同一单体技能原生即取消，不需要改写回调。
            val i = if (action is BattleAction.CampSkill) action.index else selected
            val skill = skills.getOrNull(i) ?: return null
            if (i !in 0 until ROWS || !skill.enabled || skill.cost !in 0..points) null
            else BattleTap(555 + 76 * i, 790)
        }
        BattleAction.Rest -> if (canRest && selected == -1) BattleTap(895, 90) else null
        else -> null
    }
}
