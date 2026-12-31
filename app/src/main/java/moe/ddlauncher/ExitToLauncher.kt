package moe.ddlauncher

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 让游戏内的「Save and Exit / 退出到菜单」直接回到启动器，而不是回到游戏自己的标题/存档菜单页。
 *
 * 原理（`direct_save.c` 底部只读实现，不 hook 任何代码、不碰 FE）：
 * - 游戏「Save and Exit」先走 `FlushSaveData(5, ToMainMenu::$_0, 1)` 提交全部存档，完成后才 `SetNextState(3)`；
 * - 状态 3（`as_unload_campaign`）执行完卸载后提交 `cur = 3` 并链式写 `req = 22 (as_fe_flow_start)`；
 * - 只有下一拍执行 case 22 才会创建 `FrontEndDisplay` 并进 `23`（标题/存档菜单页）。
 *
 * 本类在 `:nx` 进程的后台线程里轮询这两个只读全局状态字（不访问已销毁的 FE），
 * 在 `cur == 3 && req != 3`（或卸载后兜底进入 22/23）时：
 *  1. 标记 `CrashLog.markCleanExit`；
 *  2. 把启动器 `MainActivity` 提到前台（同 task `CLEAR_TOP | SINGLE_TOP`）；
 *  3. 对 `NxActivity` 只调 `finish()`（**绝不调 `finishAndRemoveTask()`**——`NxActivity` 和启动器在同一个 task，
 *     后者会把启动器所在 task 一起从最近任务里抹掉）；
 *  4. 延时 300ms 刷日志后杀掉 `:nx` 进程，下次从启动器进游戏必然是干净的新进程。
 *
 * 冷启动 `21 -> 22 -> 23` 不经过 `cur == 3`，所以冷启动不会被误杀；指纹不符时直接停用监视，绝不乱退。
 */
object ExitToLauncher {

    external fun nativePrepare(): Int
    external fun nativeReadPacked(): Long

    private const val AS_UNLOAD_CAMPAIGN = 3
    private const val AS_FE_FLOW_START = 22
    private const val AS_FE_FLOW_UPDATE = 23

    private val started = AtomicBoolean(false)
    private val exiting = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val nxBackMethod by lazy {
        runCatching {
            Class.forName("ru.darkest.port.NxActivity")
                .getDeclaredMethod("nxBack")
                .apply { isAccessible = true }
        }.getOrNull()
    }

    private val nxSelfField by lazy {
        runCatching {
            Class.forName("ru.darkest.port.NxActivity")
                .getDeclaredField("self")
                .apply { isAccessible = true }
        }.getOrNull()
    }

    /** 在 `:nx` 进程里调用（幂等）。游戏每次启动只起一个只读监视线程。 */
    fun start(ctx: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        Thread({
            runCatching { watch(app) }.onFailure { DdLog.e(app, "exit", it) }
        }, "ExitToLauncherWatch").apply {
            isDaemon = true
            start()
        }
    }

    private fun watch(app: Context) {
        try {
            System.loadLibrary("dd_battle")
        } catch (t: Throwable) {
            DdLog.e(app, "exit", t)
            return
        }
        var rc = 0
        // NSO 映射在游戏 Activity onStart 后才出现，最多等约 45s；返回 <0 表示指纹不符，永久关闭本功能
        for (attempt in 0 until 180) {
            rc = runCatching { nativePrepare() }.getOrDefault(-1)
            if (rc != 0) break
            Thread.sleep(250L)
        }
        if (rc != 1) {
            DdLog.i(app, "exit", "Save & Exit 自动回启动器监视未启用（rc=$rc，引擎版本不符或映射超时）")
            return
        }

        var sawUnload = false
        var quitHits = 0
        while (!exiting.get()) {
            val packed = runCatching { nativeReadPacked() }.getOrDefault(-1L)
            if (packed >= 0L) {
                val req = (packed and 0xffffL).toInt()
                val cur = ((packed ushr 16) and 0xffffL).toInt()
                val quitReq = ((packed ushr 32) and 0xffL).toInt() != 0

                if (cur == AS_UNLOAD_CAMPAIGN) sawUnload = true
                // cur==3 只出现在 as_unload_campaign 提交之后（case 3 已跑完、存档已提交），冷启动永远不会是 3。
                // 实测 cur==3 窗口有时只有 ~60ms，所以一旦见到立即退出，绝不做多拍去抖；15ms 轮询保证采到。
                val afterUnloadDone = cur == AS_UNLOAD_CAMPAIGN
                val fallbackFe = sawUnload && (
                    req == AS_FE_FLOW_START || cur == AS_FE_FLOW_START ||
                        req == AS_FE_FLOW_UPDATE || cur == AS_FE_FLOW_UPDATE
                    )
                quitHits = if (quitReq) quitHits + 1 else 0
                if (afterUnloadDone || fallbackFe || quitHits >= 2) {
                    val kind = when {
                        quitReq -> "quit_requested"
                        afterUnloadDone -> "save_and_exit"
                        else -> "unload_to_menu_fallback"
                    }
                    DdLog.i(app, "exit", "检测到游戏将回菜单（$kind req=$req cur=$cur），直接退回启动器")
                    exitNow(
                        app,
                        currentNxActivity(),
                        reason = kind,
                        doEngineBack = false,
                        hardKillAfterMs = 2000L,
                    )
                    return
                }
            }
            Thread.sleep(15L)
        }
    }

    private fun currentNxActivity(): Activity? = runCatching {
        nxSelfField?.get(null) as? Activity
    }.getOrNull()

    /**
     * 结束 `:nx` 并回到启动器。既供 Save & Exit 监视器调用，也供返回键「退出」对话框调用。
     *
     * @param doEngineBack 返回键手动退出时先调一次 `nxBack()` 走引擎收尾（Save & Exit 场景不调，避免多发一次返回键）。
     * @param beforeFinish 在主线程、finish 之前执行（例如撤掉返回键拦截回调）。
     */
    fun exitNow(
        ctx: Context,
        act: Activity?,
        reason: String,
        doEngineBack: Boolean,
        beforeFinish: (() -> Unit)? = null,
        hardKillAfterMs: Long = 2000L,
    ) {
        val app = ctx.applicationContext
        if (!exiting.compareAndSet(false, true)) {
            DdLog.i(app, "exit", "退出已在进行中，忽略重复请求（$reason）")
            return
        }
        if (hardKillAfterMs > 0) {
            Thread({
                Thread.sleep(hardKillAfterMs)
                if (exiting.get()) {
                    runCatching { Process.killProcess(Process.myPid()); Unit }
                }
            }, "nx-exit-guard").apply {
                isDaemon = true
                start()
            }
        }
        val block: () -> Unit = {
            if (doEngineBack) {
                runCatching { nxBackMethod?.invoke(null) }.onFailure { DdLog.e(app, "exit", it) }
            }
            runCatching { beforeFinish?.invoke() }.onFailure { DdLog.e(app, "exit", it) }
            runCatching { CrashLog.markCleanExit(app) }.onFailure { DdLog.e(app, "exit", it) }

            val pid = Process.myPid()
            DdLog.i(app, "exit", "return to launcher: $reason, pid=$pid")
            runCatching {
                val launch = Intent(Intent.ACTION_MAIN).apply {
                    component = ComponentName(app.packageName, "moe.ddlauncher.MainActivity")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                app.startActivity(launch)
            }.onFailure { DdLog.e(app, "exit", it) }

            // 只 finish 当前 NxActivity，不 removeTask：启动器通常就在同一 task 的下一层
            runCatching { act?.finish() }.onFailure { DdLog.e(app, "exit", it) }

            mainHandler.postDelayed({
                Thread({
                    runCatching { DdLog.flush() }
                    runCatching { Process.killProcess(pid) }
                }, "nx-exit-kill").start()
            }, 300L)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }
}
