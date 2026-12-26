package moe.ddlauncher.battle

internal const val MEAL_PHASE = 3
internal const val SKILL_PHASE = 6

internal data class CampMeal(val amount: Int, val enabled: Boolean)
internal data class CampSkill(val id: String, val cost: Int, val targeted: Boolean, val enabled: Boolean, val key: Int = 0)

/** 营地是一次独立的输入上下文。阶段及营地技能索引均不是战斗状态。 */
internal data class CampState(
    val phase: Int, val points: Int, val stress: List<Int?>,
    val ready: Boolean = false, val food: Int? = null, val meals: List<CampMeal> = emptyList(),
    val skills: List<CampSkill> = emptyList(), val selected: Int = -1, val canRest: Boolean = false,
)

internal fun CampState.allows(snapshot: ExploreSnapshot, action: BattleAction): Boolean {
    if (!ready) return false
    if (phase == MEAL_PHASE) {
        if (action !is BattleAction.Meal || meals.size != 4 || food == null) return false
        val meal = meals.getOrNull(action.index) ?: return false
        return meal.enabled && meal.amount in 0..food
    }
    if (phase != SKILL_PHASE) return false
    if (selected != -1 && skills.getOrNull(selected)?.let { it.targeted && it.enabled } != true) return false
    return when (action) {
        is BattleAction.Hero -> action.guid != snapshot.selected &&
            snapshot.party.singleOrNull { it.guid == action.guid }?.enabled == true
        is BattleAction.CampSkill, BattleAction.CampCancel -> {
            val i = if (action is BattleAction.CampSkill) action.index else selected
            val skill = skills.getOrNull(i) ?: return false
            skill.enabled && skill.cost in 0..points
        }
        BattleAction.Rest -> canRest && selected == -1
        else -> false
    }
}
