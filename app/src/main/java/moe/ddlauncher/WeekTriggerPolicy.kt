package moe.ddlauncher

/**
 * 游戏内周自动备份的触发状态机与单次执行流程（纯 JVM，无 Android 依赖，可完整单元测试）。
 *
 * 规则（w = 磁盘 campaign_log 里的 total_weeks）：
 * - w < 0（序章未生成 campaign_log / 读取解析失败）：忽略，绝不修改基准；
 * - lastWeek 未初始化：w == 0 只记基准 0 不打包；w >= 1 立即打一份基线包；
 * - 已初始化：w > lastWeek 且 w >= 1 才触发新周包，且【打包发布成功后】才提交 lastWeek = w；
 *   w < lastWeek（读档回滚/还原/导入旧档）只下调基准不打包（回滚本身已有安全池兜底）；
 *   w == lastWeek（同一周多次自动存档）不重复触发。
 */
object WeekTriggerPolicy {
    const val MIN_TRIGGER_WEEK = 1

    sealed interface Decision {
        data object None : Decision

        /** 只更新基准为 week（0 或回滚后的更低周），不打包。 */
        data class BaselineOnly(val week: Int) : Decision

        /** 打包当前槽位；仅成功发布后提交 lastWeek = week。 */
        data class Backup(val week: Int, val isInitial: Boolean) : Decision
    }

    fun decide(lastWeek: Int?, observedWeek: Int): Decision {
        if (observedWeek < 0) return Decision.None
        val cur = lastWeek
        return when {
            cur == null -> if (observedWeek >= MIN_TRIGGER_WEEK) {
                Decision.Backup(observedWeek, isInitial = true)
            } else {
                Decision.BaselineOnly(observedWeek)
            }
            observedWeek > cur -> if (observedWeek >= MIN_TRIGGER_WEEK) {
                Decision.Backup(observedWeek, isInitial = false)
            } else {
                Decision.BaselineOnly(observedWeek)
            }
            observedWeek < cur -> Decision.BaselineOnly(observedWeek)
            else -> Decision.None
        }
    }

    /** 开关从关→开：以当前磁盘有效周数对齐基准（读不到时回到未初始化），不追溯补打关闭期间的周。 */
    fun alignOnEnable(observedWeek: Int): Int? = observedWeek.takeIf { it >= 0 }
}

enum class WeekRunOutcome {
    DISABLED,
    RESET_NO_SAVE,
    NO_CHANGE,
    BASELINE_ONLY,
    PACKED,
    FAILED,
}

data class WeekRunResult(
    val outcome: WeekRunOutcome,
    val targetWeek: Int? = null,
    val errorMessage: String? = null,
)

/** 前置条件在执行途中失效（例如用户刚启动了游戏），静默放弃本轮且不记失败、不动基准。 */
class WeekRunAbortException(message: String) : RuntimeException(message)

object WeekAutoBackupCore {

    /**
     * 在给定槽位锁保护下执行一次周自动备份判定与执行。
     * 调用方（WeekAutoBackup 运行时）负责跨进程槽位锁与「游戏未在运行/启动器未忙」前置检查。
     */
    fun execute(
        stateStore: WeekBackupStateStore,
        slot: Int,
        hasSave: Boolean,
        observedWeek: Int,
        maxAttempts: Int = 3,
        sleepMillis: (Long) -> Unit = { Thread.sleep(it) },
        clock: () -> Long = { System.currentTimeMillis() },
        pack: (week: Int) -> Unit,
    ): WeekRunResult {
        if (!stateStore.isEnabled()) return WeekRunResult(WeekRunOutcome.DISABLED)
        if (!hasSave) {
            // 只在有基准可清时写状态文件，避免空槽每次检查都刷盘。
            if (stateStore.lastWeek(slot) != null) stateStore.setLastWeek(slot, null)
            return WeekRunResult(WeekRunOutcome.RESET_NO_SAVE)
        }

        val decision = stateStore.withLock {
            if (!stateStore.isEnabled()) WeekTriggerPolicy.Decision.None
            else WeekTriggerPolicy.decide(stateStore.lastWeek(slot), observedWeek)
        }
        when (decision) {
            WeekTriggerPolicy.Decision.None -> return WeekRunResult(WeekRunOutcome.NO_CHANGE)
            is WeekTriggerPolicy.Decision.BaselineOnly -> {
                stateStore.setLastWeek(slot, decision.week)
                return WeekRunResult(WeekRunOutcome.BASELINE_ONLY, decision.week)
            }
            is WeekTriggerPolicy.Decision.Backup -> {
                val target = decision.week
                var lastError: Throwable? = null
                var packed = false
                val attempts = maxAttempts.coerceAtLeast(1)
                // 重试循环只包裹 pack：一旦 zip 成功发布，绝不因状态写入异常而重复打包。
                for (attempt in 1..attempts) {
                    try {
                        pack(target)
                        packed = true
                        break
                    } catch (t: Throwable) {
                        if (t is WeekRunAbortException) {
                            return WeekRunResult(WeekRunOutcome.NO_CHANGE, target)
                        }
                        lastError = t
                        if (attempt < attempts) runCatching { sleepMillis(1500L) }
                    }
                }
                if (!packed) {
                    val msg = lastError?.message ?: lastError?.javaClass?.simpleName ?: "未知错误"
                    stateStore.recordFailure(target, msg, clock())
                    return WeekRunResult(WeekRunOutcome.FAILED, target, msg)
                }
                // 成功发布后才推进基准并清除旧的失败提示；状态提交失败只回报提示、不重打包。
                return try {
                    stateStore.commitWeekSuccess(slot, target)
                    WeekRunResult(WeekRunOutcome.PACKED, target)
                } catch (commitError: Throwable) {
                    val msg = commitError.message ?: commitError.javaClass.simpleName
                    WeekRunResult(WeekRunOutcome.PACKED, target, "状态提交失败（备份已生成）：$msg")
                }
            }
        }
    }
}
