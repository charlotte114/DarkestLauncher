package moe.ddlauncher.battle

/** 只用队首的屏幕投影定位。谁来操作、操作哪件物品仍由当前探索快照和引擎决定。 */
internal data class InteractionButton(val x: Float, val y: Float, val scale: Float, val kind: PropKind) {
    fun hit(px: Float, py: Float): Boolean {
        val dx = px - x
        val dy = py - y
        val radius = RADIUS * scale
        return dx * dx + dy * dy <= radius * radius
    }

    companion object {
        private const val RADIUS = 82f
        private const val OFFSET = 148f
        private const val TOP = 274f

        fun place(state: RaidState, canvasWidth: Float, left: Int, top: Int, right: Int, bottom: Int): InteractionButton? {
            if (state !is ExploreSnapshot || !state.allows(BattleAction.Interact)) return null
            val prop = state.interaction ?: return null
            // 陷阱有失败风险，保留原版和经典侧栏的拆除入口。
            if (prop.kind != PropKind.DOOR && prop.kind != PropKind.CURIO) return null
            val lead = state.party.firstOrNull() ?: return null
            // enabled 只表示队员可点选或换位。战后这两项可能尚未恢复，交互有独立许可。
            if (lead.rank != 1 || canvasWidth !in 1920f..2592f ||
                lead.x <= 0 || lead.x >= canvasWidth || right <= left || bottom <= top) return null
            val sx = (right - left) / canvasWidth
            val sy = (bottom - top) / 1080f
            val scale = minOf(sx, sy)
            val inset = RADIUS * scale
            val x = left + (lead.x + if (prop.onLeft) -OFFSET else OFFSET) * sx
            return InteractionButton(x.coerceIn(left + inset, right - inset), top + TOP * sy, scale, prop.kind)
        }
    }
}
