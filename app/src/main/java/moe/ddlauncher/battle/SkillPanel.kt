package moe.ddlauncher.battle

internal enum class BattleLayout(val label: String) {
    OFF("关闭"), SIDEBAR("经典双侧栏"), WHEEL_LEFT("技能轮盘 · 左侧"), WHEEL_RIGHT("技能轮盘 · 右侧");

    val wheel get() = this == WHEEL_LEFT || this == WHEEL_RIGHT
    val inward get() = if (this == WHEEL_RIGHT) -1f else 1f

    companion object {
        fun resolve(value: String?, legacyEnabled: Boolean?): BattleLayout {
            if (value != null) return entries.firstOrNull { it.name == value } ?: OFF
            return when (legacyEnabled) {
                true -> SIDEBAR
                false -> OFF
                null -> WHEEL_RIGHT
            }
        }
    }
}

/** 首次升级沿用以前的总关闭选择。之后两个设置分别生效。 */
internal data class RaidOptions(val layout: BattleLayout, val interaction: Boolean = layout != BattleLayout.OFF) {
    val enabled get() = interaction || layout != BattleLayout.OFF

    fun fits(left: Int, right: Int, height: Int) = interaction || layout.wheel ||
        layout == BattleLayout.SIDEBAR && minOf(left, right) * 1080L >= height * 144L
}

/** 左右共用从屏幕外缘向内递增的坐标。只有箭头和扇面镜像，文字和图标保持正向。 */
internal object SkillPanel {
    const val VISIBLE = 5
    const val CENTER_Y = 540f
    const val ROW = 136f
    const val WIDTH = 158f
    const val HANDLE = 96f
    const val HANDLE_HEIGHT = 132f
    const val START = HANDLE + 6f
    const val CENTER_X = START + WIDTH / 2
    const val COMMAND = 124f
    private const val GAP = 12f

    enum class Hit { HANDLE, LIST, MOVE, PASS }

    fun height(count: Int) = minOf(VISIBLE, count) * ROW
    fun top(count: Int) = CENTER_Y - height(count) / 2f
    fun row(y: Float, count: Int) = (y - top(count)) / ROW
    fun commandOffset(count: Int) = height(count) / 2 + GAP + COMMAND / 2

    fun hit(x: Float, y: Float, count: Int, openness: Float): Hit? {
        if (count <= 0) return null
        if (x >= 0f && x < HANDLE && y >= CENTER_Y - HANDLE_HEIGHT / 2 && y < CENTER_Y + HANDLE_HEIGHT / 2) {
            return Hit.HANDLE
        }
        if (x < START || x >= START + WIDTH * openness) return null
        val offset = commandOffset(count)
        return when {
            y >= top(count) && y < top(count) + height(count) -> Hit.LIST
            kotlin.math.abs(y - CENTER_Y + offset) < COMMAND / 2 -> Hit.MOVE
            kotlin.math.abs(y - CENTER_Y - offset) < COMMAND / 2 -> Hit.PASS
            else -> null
        }
    }
}
