package moe.ddlauncher.battle

/** 侧栏接入引擎与读取启动配置的纯策略，不依赖 Android 类型以便单元测试。 */
internal object BattleAttachPolicy {
    private val RETRY_DELAYS_MS = longArrayOf(100L, 200L, 400L, 800L, 1600L)
    private const val MAX_RETRY_DELAY_MS = 3000L
    private const val LOG_INTERVAL_MS = 30_000L

    /**
     * NxActivity 的 onStart 之后，dd-prepare 还要准备 MOD（解包 PVR、合并布局等）才轮到 nxStart 映射 NSO，
     * 慢存储、多 MOD 或模拟器 native bridge 机型远超 9 秒。退避封顶到 3s 后持续低频等待，
     * 不因尝试次数耗尽而放弃；订阅在 onActivityStopped / 侧栏卸载时关闭并撤销重试。
     */
    fun retryDelayMs(attempt: Int): Long =
        RETRY_DELAYS_MS.getOrNull(attempt.coerceAtLeast(0)) ?: MAX_RETRY_DELAY_MS

    fun shouldLogRetry(attempt: Int, lastLogAtMs: Long?, nowMs: Long): Boolean =
        attempt == 0 || lastLogAtMs == null || nowMs - lastLogAtMs >= LOG_INTERVAL_MS

    /** Intent 缺少布局 extras（RestartActivity 自启、最近任务恢复等）时沿用设置里保存的偏好。 */
    fun resolveOptions(
        saved: RaidOptions,
        extraLayout: String?,
        hasLayoutExtra: Boolean,
        legacyEnabled: Boolean?,
        hasLegacyExtra: Boolean,
        extraInteraction: Boolean,
        hasInteractionExtra: Boolean,
    ): RaidOptions {
        val explicitLayout = extraLayout != null || hasLayoutExtra || hasLegacyExtra
        val layout = if (explicitLayout) BattleLayout.resolve(extraLayout, legacyEnabled) else saved.layout
        val defaultInteraction = if (explicitLayout) layout != BattleLayout.OFF else saved.interaction
        return RaidOptions(layout, if (hasInteractionExtra) extraInteraction else defaultInteraction)
    }
}
