package moe.ddlauncher

/** 存档快照所属池：决定展示分组与自动保留策略。 */
enum class SnapshotPool {
    WEEK_AUTO,
    MANUAL,
    SAFETY,
    EXTERNAL,
}

data class SnapshotTag(
    val reason: String,
    val week: Int?,
    val pool: SnapshotPool,
    val managed: Boolean,
)

/**
 * 存档（Kind.SAVE）快照的命名与池保留规则（纯 JVM，供 SnapshotStore / 仓库 / UI 共用）：
 * - 周自动池：`week-auto`（文件名记为 `week-auto-w<周数>`），按生成先后留最新 [WEEK_AUTO_KEEP] 份；
 * - 手动池：`manual`，永久保留，不参与任何自动裁剪；
 * - 安全池：覆盖/导入/清槽位前的安全包与 imported 副本，以及升级前遗留的旧 `before-launch` /
 *   `before-update`，合计按生成先后留最新 [SAFETY_KEEP] 份；
 * - 外部 ZIP：不匹配启动器命名规则的 zip，永不自动删除、永不被批量清理触碰。
 *
 * MOD 备份（Kind.MODS）不走这套规则，仍由 SnapshotStore 原有每目录 5 份逻辑处理。
 */
object SaveRetention {
    const val REASON_WEEK_AUTO = "week-auto"
    const val REASON_EXTERNAL = "external"
    const val WEEK_AUTO_KEEP = 3
    const val SAFETY_KEEP = 10

    private val fixedReasons = setOf(
        "manual",
        "before-restore",
        "before-import",
        "imported",
        "before-launch",
        "before-update",
        "before-delete",
    )

    val allowedReasons: Set<String> = fixedReasons + REASON_WEEK_AUTO

    fun isAllowedReason(reason: String): Boolean = reason in allowedReasons

    /** 生成文件名中两个下划线之间的 token（不含额外下划线，避免解析歧义）。 */
    fun tokenFor(reason: String, week: Int? = null): String = when (reason) {
        REASON_WEEK_AUTO -> {
            val w = requireNotNull(week) { "周自动备份必须记录游戏周数" }
            require(w in 0..1_000_000) { "非法游戏周数：$w" }
            "week-auto-w$w"
        }
        in fixedReasons -> reason
        else -> throw IllegalArgumentException("未知存档备份原因：$reason")
    }

    private val managedSave = Regex(
        """^DD-save_\d{8}-\d{6}(?:-\d{3}-[0-9a-f]{32})?_((?:week-auto(?:-w(\d+))?)|manual|before-restore|before-import|imported|before-launch|before-update|before-delete)\.zip$"""
    )

    fun isManagedSaveFile(name: String): Boolean = managedSave.matches(name)

    fun classify(name: String): SnapshotTag {
        val m = managedSave.matchEntire(name)
            ?: return SnapshotTag(REASON_EXTERNAL, null, SnapshotPool.EXTERNAL, managed = false)
        val token = m.groupValues[1]
        val week = m.groupValues[2].toIntOrNull()
        return when {
            token.startsWith("week-auto") -> SnapshotTag(REASON_WEEK_AUTO, week, SnapshotPool.WEEK_AUTO, managed = true)
            token == "manual" -> SnapshotTag("manual", null, SnapshotPool.MANUAL, managed = true)
            else -> SnapshotTag(token, null, SnapshotPool.SAFETY, managed = true)
        }
    }

    fun reasonText(tag: SnapshotTag, legacyText: (String) -> String): String = when (tag.pool) {
        SnapshotPool.WEEK_AUTO -> tag.week?.let { "第 ${it} 周自动备份" } ?: "周自动备份"
        SnapshotPool.MANUAL -> "手动备份"
        SnapshotPool.SAFETY -> legacyText(tag.reason)
        SnapshotPool.EXTERNAL -> "外部 ZIP"
    }
}
