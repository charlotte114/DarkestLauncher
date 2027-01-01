package moe.ddlauncher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「直接从启动器进入指定存档位」：跑在游戏进程（`:nx`）里的协调入口。
 *
 * 主进程在拉起 `NxActivity` 时带上 [EXTRA_DIRECT_SLOT]；[NxPadProvider] 在 `:nx` 里看到
 * 这个 extra 后调用 [maybeStartForActivity]。原生部分（`direct_save.c`）在已严格校验的
 * 2.2.1 引擎里临时 hook `eglSwapBuffers` 导入槽，把推进前端和点击存档位放在游戏主线程执行；
 * 读盘页 `[TOUCH] the screen to Continue` 则由这里通过 `NxActivity.nxTouch` 模拟一次点击。
 *
 * 任一步骤校验失败、超时或目标为空槽时都会主动卸载 hook 并退出，游戏保持可正常手动操作。
 */
object DirectSave {

    const val EXTRA_DIRECT_SLOT = "moe.ddlauncher.DIRECT_SLOT"
    const val EXTRA_NEW_NAME = "moe.ddlauncher.NEW_NAME"
    const val EXTRA_NEW_MODE = "moe.ddlauncher.NEW_MODE"
    const val EXTRA_NEW_DLC = "moe.ddlauncher.NEW_DLC"
    const val EXTRA_NEW_MOD_TITLES = "moe.ddlauncher.NEW_MOD_TITLES"

    external fun nativeInstall(): Int
    external fun nativeUninstall(): Int
    external fun nativeStart(
        slot: Int,
        newName: String?,
        newMode: String?,
        newDlcs: Array<String>?,
        newModTitles: Array<String>?,
    ): Boolean
    external fun nativeCancel()
    external fun nativeDriverState(): Int
    external fun nativeFailReason(): Int
    external fun nativePollLoadingTap(): Boolean
    external fun nativeInLoadingWait(): Boolean
    external fun nativeReachedTarget(): Boolean

    private val running = AtomicBoolean(false)
    @Volatile private var lastToken: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val nxTouchMethod: Method? by lazy {
        runCatching {
            Class.forName("ru.darkest.port.NxActivity")
                .getDeclaredMethod("nxTouch", Int::class.javaPrimitiveType, FloatArray::class.java)
                .apply { isAccessible = true }
        }.getOrNull()
    }

    private fun staticInt(name: String, fallback: Int): Int = runCatching {
        Class.forName("ru.darkest.port.NxActivity").getDeclaredField(name)
            .apply { isAccessible = true }.getInt(null)
    }.getOrDefault(fallback)

    /** 只在 :nx 进程里调用；同一 Activity intent 只触发一次。 */
    fun maybeStartForActivity(act: android.app.Activity) {
        if (act.javaClass.name != Game.LAUNCH_ACTIVITY) return
        val intent = act.intent ?: return
        val slot = intent.getIntExtra(EXTRA_DIRECT_SLOT, -1)
        if (slot !in 0..15) return
        val token = "$slot:${intent.getLongExtra("moe.ddlauncher.START_MS", intent.hashCode().toLong())}"
        synchronized(this) {
            if (lastToken == token) return
            lastToken = token
        }
        val newName = intent.getStringExtra(EXTRA_NEW_NAME)?.trim()?.takeIf { it.isNotEmpty() }
        val newMode = intent.getStringExtra(EXTRA_NEW_MODE)?.trim()?.takeIf { it.isNotEmpty() }
        val newDlcs = intent.getStringArrayListExtra(EXTRA_NEW_DLC)?.toTypedArray()
        val newMods = intent.getStringArrayListExtra(EXTRA_NEW_MOD_TITLES)?.toTypedArray()
        start(act.applicationContext, slot, newName, newMode, newDlcs, newMods)
    }

    fun start(
        ctx: Context,
        slot: Int,
        newName: String? = null,
        newMode: String? = null,
        newDlcs: Array<String>? = null,
        newModTitles: Array<String>? = null,
    ) {
        if (slot !in 0..15) return
        if (!running.compareAndSet(false, true)) {
            DdLog.i(ctx, "direct", "已有一次直达任务在进行中，忽略 slot=$slot")
            return
        }
        val app = ctx.applicationContext
        Thread({
            var installed = false
            try {
                try {
                    System.loadLibrary("dd_battle")
                } catch (t: Throwable) {
                    DdLog.e(app, "direct", t)
                    return@Thread
                }
                // NSO 映射在 Activity onStart 之后才出现，最多等 20s 让加载器把引擎映射好
                var rc = -1
                for (attempt in 0 until 67) {
                    rc = nativeInstall()
                    if (rc == 0) break
                    Thread.sleep(300L)
                }
                if (rc != 0) {
                    DdLog.i(app, "direct", "直达环境校验未通过 rc=$rc，退回正常手动启动")
                    toastOnMain(app, "直达未生效：本次仅开放了存档 ${slot + 1} 的 MOD。请勿直接改玩其它存档，退出游戏后从对应存档卡片重新进入")
                    return@Thread
                }
                installed = true
                if (!nativeStart(slot, newName, newMode, newDlcs, newModTitles)) {
                    DdLog.i(app, "direct", "nativeStart 失败")
                    toastOnMain(app, "直达未生效：本次仅开放了存档 ${slot + 1} 的 MOD。请勿直接改玩其它存档，退出游戏后从对应存档卡片重新进入")
                    return@Thread
                }
                DdLog.i(app, "direct", "开始直达存档 ${slot + 1}")
                val t0 = android.os.SystemClock.elapsedRealtime()
                var touchMethodWarned = false
                var lastTapAt = 0L
                while (true) {
                    nativePollLoadingTap() // 清掉原生侧通知标志，点击统一按下面的限频派发
                    if (nativeInLoadingWait() && android.os.SystemClock.elapsedRealtime() - lastTapAt >= 1100L) {
                        lastTapAt = android.os.SystemClock.elapsedRealtime()
                        mainHandler.post { tapLoadingScreen(app, touchMethodWarned) { touchMethodWarned = it } }
                    }
                    var st = nativeDriverState()
                    if (st == 1 && nativeReachedTarget()) {
                        // 已进入目标（副本更新态或小镇更新态），提前收尾卸载 hook
                        nativeCancel()
                        st = 2
                    }
                    if (st == 2) {
                        DdLog.i(app, "direct", "直达成功，已进入存档 ${slot + 1}")
                        break
                    }
                    if (st == 3) {
                        val reason = nativeFailReason()
                        DdLog.i(app, "direct", "直达结束 reason=$reason（已保留当前游戏画面供手动操作）")
                        when (reason) {
                            2 -> toastOnMain(app, "存档 ${slot + 1} 尚未创建：本次仅开放了该槽 MOD。可在当前槽确认 DLC/模式建档；请勿直接改玩其它存档")
                            3 -> toastOnMain(app, "存档 ${slot + 1} 校验未通过：本次仅开放了该槽 MOD。请勿改玩其它存档，请退出后从启动器重新进入")
                            else -> toastOnMain(app, "直达中断：本次仅开放了目标槽 MOD。请勿改玩其它存档，请退出游戏后从启动器重新进入")
                        }
                        break
                    }
                    if (android.os.SystemClock.elapsedRealtime() - t0 > 125_000L) {
                        DdLog.i(app, "direct", "直达超时退出")
                        toastOnMain(app, "直达超时：本次仅开放了目标槽 MOD。请勿直接改玩其它存档，退出游戏后从启动器重新进入")
                        nativeCancel()
                        break
                    }
                    Thread.sleep(120L)
                }
            } catch (t: Throwable) {
                DdLog.e(app, "direct", t)
            } finally {
                if (installed) {
                    runCatching { nativeUninstall() }
                }
                running.set(false)
            }
        }, "DirectSaveWorker").apply {
            isDaemon = true
            start()
        }
    }

    private fun toastOnMain(app: Context, text: String) {
        mainHandler.post {
            runCatching { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
        }
    }

    private fun tapLoadingScreen(app: Context, warned: Boolean, onWarn: (Boolean) -> Unit) {
        val m = nxTouchMethod
        if (m == null) {
            if (!warned) DdLog.i(app, "direct", "找不到 NxActivity.nxTouch，无法自动跳过读盘点屏")
            onWarn(true)
            return
        }
        runCatching {
            val lw = staticInt("LAYER_W", 1920).coerceAtLeast(2)
            val lh = staticInt("LAYER_H", 1080).coerceAtLeast(2)
            val xy = floatArrayOf(lw * 0.5f, lh * 0.5f)
            m.invoke(null, 1, xy)
            mainHandler.postDelayed({
                runCatching { m.invoke(null, 0, FloatArray(8)) }
            }, 110L)
        }.onFailure {
            if (!warned) DdLog.e(app, "direct", it)
            onWarn(true)
        }
    }
}
