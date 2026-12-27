package moe.ddlauncher.battle

/** 与 raid_actions.h 对应。仅提供身份和预期状态，实际对象从本次引擎更新重新取得。 */
internal enum class RaidOperation(val code: Int) {
    SKILL(1), MOVE(2), PASS(3), CANCEL(4), ENEMY(5), ALLY(6), SWAP(7), HERO(8), INTERACT(9),
    MEAL(10), CAMP_SKILL(11), CAMP_CANCEL(12), CAMP_HERO(13), REST(14),
}

internal data class RaidCommand(
    val operation: RaidOperation, val actor: Int, val party: List<Int>,
    val selected: Int, val slot: Int, val count: Int,
    val target: Int = 0, val rank: Int = 0, val key: Int = 0, val mode: Int = 0,
    val round: Int = 0, val turn: Int = 0, val area: Long = 0, val prop: Long = 0,
    val phase: Int = 0, val points: Int = 0, val food: Int = 0, val amount: Int = 0,
    val monsterClass: Long = 0,
) {
    fun submit(version: Int) = BattleEvents.submit(version, operation.code, actor, selected, slot,
        target, rank, count, round, turn, phase, points, food, amount, key, mode, party.toIntArray(), area, prop, monsterClass)
}

internal fun RaidInput.command(action: BattleAction): RaidCommand? {
    if (!allows(action)) return null
    if (this is BattleSnapshot) {
        val target = (action as? BattleAction.Target)?.let { a -> targets.single { it.guid == a.guid } }
        val operation = when (action) {
            is BattleAction.Skill -> RaidOperation.SKILL
            BattleAction.Move -> RaidOperation.MOVE
            BattleAction.Pass -> RaidOperation.PASS
            BattleAction.Cancel -> RaidOperation.CANCEL
            is BattleAction.Target -> when {
                selected == skills.size -> RaidOperation.SWAP
                friendly -> RaidOperation.ALLY
                else -> RaidOperation.ENEMY
            }
            else -> return null
        }
        val slot = when (action) {
            is BattleAction.Skill -> action.index
            BattleAction.Move -> skills.size
            else -> selected
        }
        return RaidCommand(operation, actor.guid, party, selected, slot, skills.size,
            target?.guid ?: 0, target?.rank ?: 0, skills.getOrNull(slot)?.key ?: 0, mode, round, turn,
            monsterClass = target?.monsterClass ?: 0)
    }
    if (this !is ExploreSnapshot) return null
    if (action == BattleAction.Interact) {
        val target = interaction ?: return null
        return RaidCommand(RaidOperation.INTERACT, selected, party.map { it.guid }, target.retainedSlot,
            target.kind.ordinal, moveSlot, key = target.retainedKey, mode = mode, area = area, prop = target.prop)
    }
    val member = (action as? BattleAction.Hero)?.let { a -> party.single { it.guid == a.guid } }
    val operation = when (action) {
        BattleAction.Move -> RaidOperation.MOVE
        is BattleAction.Hero -> when {
            camp != null -> RaidOperation.CAMP_HERO
            moving -> RaidOperation.SWAP
            else -> RaidOperation.HERO
        }
        is BattleAction.Meal -> RaidOperation.MEAL
        is BattleAction.CampSkill -> RaidOperation.CAMP_SKILL
        BattleAction.CampCancel -> RaidOperation.CAMP_CANCEL
        BattleAction.Rest -> RaidOperation.REST
        else -> return null
    }
    val current = camp?.selected ?: if (moving) moveSlot else -1
    val slot = when (action) {
        is BattleAction.Meal -> action.index
        is BattleAction.CampSkill -> action.index
        BattleAction.Move -> moveSlot
        else -> current
    }
    val skill = camp?.skills?.getOrNull(slot)
    return RaidCommand(operation, selected, party.map { it.guid }, current, slot, camp?.skills?.size ?: moveSlot,
        member?.guid ?: 0, member?.rank ?: 0, skill?.key ?: 0,
        if (camp == null) mode else if (skill?.targeted == true) 1 else 0,
        area = area,
        phase = camp?.phase ?: 0, points = camp?.points ?: 0, food = camp?.food ?: 0,
        amount = camp?.meals?.getOrNull(slot)?.amount ?: 0)
}

/** 原版只有双击确认的用餐回调。首击不向引擎提交任何动作，两次松手必须来自同一份有效菜单。 */
internal class MealConfirmation(private val timeout: Long) {
    private var first: ExploreSnapshot? = null
    private var option = -1
    private var time = 0L

    fun clear() { first = null }

    fun confirm(s: ExploreSnapshot, meal: BattleAction.Meal, now: Long): Boolean {
        val match = s == first && option == meal.index && now - time in 1..timeout
        clear()
        if (!s.allows(meal)) return false
        if (!match) {
            first = s
            option = meal.index
            time = now
        }
        return match
    }
}
