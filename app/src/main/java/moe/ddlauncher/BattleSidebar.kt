package moe.ddlauncher

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import moe.ddlauncher.battle.BattleAction
import moe.ddlauncher.battle.BattleEvents
import moe.ddlauncher.battle.BattleSidebarView
import moe.ddlauncher.battle.BattleSnapshot
import moe.ddlauncher.battle.BattleSubscription
import moe.ddlauncher.battle.BattleTap
import moe.ddlauncher.battle.ExploreSnapshot
import moe.ddlauncher.battle.PropKind
import moe.ddlauncher.battle.RaidInput
import moe.ddlauncher.battle.RaidState
import moe.ddlauncher.battle.tap

/** 侧栏与 LayerView 是同级 View；不改 Surface，也不接管中央游戏区域的触摸。 */
internal class BattleSidebar(val activity: Activity, private val layer: View) {
    private val host = layer.parent as ViewGroup
    private val view = BattleSidebarView(activity, ::perform, ::preview)
    private val handler = Handler(Looper.getMainLooper())
    private var subscription: BattleSubscription? = null
    private var shown: RaidInput? = null
    private var busy = false
    private var centralTouch = false
    private var inputEpoch = 0
    private var inRaid = false
    private var inputPending = false
    private val expireInput = Runnable { clearPending() }
    private fun clearPending() {
        if (!inputPending) return
        inputPending = false
        handler.removeCallbacks(expireInput)
        BattleEvents.clearPending()
    }

    private fun interruptInput() {
        ++inputEpoch
        view.cancelGesture()
        clearPending()
        finishTouch?.invoke(false)
    }

    private val original = activity.window.callback
    // 不替换游戏 View 的监听器。原生切人、取消移动、关弹窗等操作有时不改变引擎状态机，
    // 旁听触摸边界，抬手后同步一次。只有起于侧栏的瞄准手势需要拦截后续多指输入。
    private val observer = object : Window.Callback by original {
        private var discard = false

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (!hasFocus) {
                centralTouch = false
                interruptInput()
            }
            original.onWindowFocusChanged(hasFocus)
            if (hasFocus && inRaid) subscription?.sync(180L)
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val end = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
            if (event.actionMasked == MotionEvent.ACTION_DOWN) discard = false
            if (discard) {
                if (end) discard = false
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2 && view.trackingMonster) {
                // 第一指已由侧栏捕获。不要让 ViewGroup 把第二指拆成游戏区域的独立按下。
                discard = true
                interruptInput()
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                try { original.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    centralTouch = event.x >= layer.left && event.x < layer.right
                    if (centralTouch) interruptInput()
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    centralTouch = true // 两指可能由不同的 View 分别接收，整组触摸结束前不转发。
                    interruptInput()
                }
            }
            val handled = original.dispatchTouchEvent(event)
            if (end && centralTouch) {
                centralTouch = false
                if (inRaid) subscription?.sync(180L)
            }
            return handled
        }
    }
    private var finishTouch: ((Boolean) -> Unit)? = null
    private val releaseTouch = Runnable { finishTouch?.invoke(layer.hasWindowFocus()) }
    private val timeout = Runnable {
        // 引擎拒绝了本次触摸时可能没有任何事件。只做一次重新确认，不会重发操作。
        subscription?.sync()
    }
    private val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resize() }

    fun attach() {
        host.addView(view, ViewGroup.LayoutParams(-1, -1))
        activity.window.callback = observer
        layer.addOnLayoutChangeListener(layout)
        host.addOnLayoutChangeListener(layout)
        resize()
    }

    private fun resize() {
        val left = layer.left
        val right = host.width - layer.right
        val height = layer.height
        view.margins(left, right)
        val usable = height > 0 && minOf(left, right) >= height * 144 / 1080 &&
            kotlin.math.abs(layer.width * 9 - height * 16) <= 48
        if (!usable) {
            stop()
        } else if (subscription == null) {
            val app = activity.applicationContext
            subscription = BattleSubscription(app, { FeaturePatch.supportsBattle(DataPack.dir(app)) }, ::display)
                .also { it.start() }
        }
    }

    private fun display(state: RaidState) {
        handler.removeCallbacks(timeout)
        busy = false
        inRaid = state != RaidState.Outside
        shown = state as? RaidInput
        view.show(state)
    }

    private fun available(snapshot: RaidInput) = !busy && !centralTouch && finishTouch == null &&
        !inputPending && snapshot == shown && layer.hasWindowFocus()

    private fun preview(snapshot: BattleSnapshot, target: BattleAction.Target): (() -> Unit)? {
        // canCancel 表示原版仍有可操作的本回合选择，没有弹窗或演出占用输入。
        if (!available(snapshot) || snapshot.friendly || !snapshot.canCancel) return null
        val point = snapshot.tap(target) ?: return null
        if (!BattleEvents.hover(snapshot.version, point.x, point.y)) return null
        return BattleEvents::endHover
    }

    private fun perform(snapshot: RaidInput, action: BattleAction) {
        val session = subscription ?: return
        if (!available(snapshot)) return
        handler.removeCallbacks(timeout)
        busy = true
        val epoch = inputEpoch
        session.confirm(snapshot, action) { fresh ->
            if (fresh == null || epoch != inputEpoch || session !== subscription || shown != snapshot ||
                centralTouch || !layer.hasWindowFocus()) {
                busy = false
                return@confirm
            }
            if (action == BattleAction.Torch) {
                // 不合成滑动：原生触摸在走廊里还会让队伍前进。
                inputPending = fresh.torch?.enabled == true && BattleEvents.dim(fresh.version)
            } else if (action == BattleAction.Cancel) {
                // 只在原生面板接收同槽触摸时请求取消。未获许可、超时或引擎冷却均不补点。
                val tap = fresh.tap(action)
                if (fresh is BattleSnapshot && tap != null &&
                    BattleEvents.armCancel(fresh.version, fresh.actor.guid, fresh.selected)) {
                    inputPending = true
                    send(tap, 55L)
                }
            } else {
                val obstacle = action == BattleAction.Interact && (fresh as? ExploreSnapshot)?.interaction?.kind == PropKind.OBSTACLE
                fresh.tap(action)?.let { send(it, if (obstacle) 185L else 55L) }
            }
            if (inputPending) handler.postDelayed(expireInput, 150L)
            // 每次用餐触摸只转发一次，等 UP 后接受用户真正的第二次点击，不自动双击。
            // finishTouch 仍禁止重叠；两次均单独复读食物、阶段和许可。
            if (action is BattleAction.Meal) busy = false
            val selecting = fresh is ExploreSnapshot && !fresh.moving && action is BattleAction.Hero
            val camp = action is BattleAction.CampSkill || action == BattleAction.CampCancel || action == BattleAction.Rest
            handler.postDelayed(timeout, if (selecting || camp) 245L else 550L)
        }
    }

    private fun send(tap: BattleTap, duration: Long) {
        val down = SystemClock.uptimeMillis()
        val x = tap.x * layer.width / 1920f
        val y = tap.y * layer.height / 1080f
        fun dispatch(action: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { layer.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        finishTouch = { commit ->
            finishTouch = null
            handler.removeCallbacks(releaseTouch)
            dispatch(if (commit) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL)
        }
        dispatch(MotionEvent.ACTION_DOWN)
        handler.postDelayed(releaseTouch, duration)
    }

    private fun stop() {
        interruptInput()
        subscription?.close()
        subscription = null
        display(RaidState.Outside)
    }

    fun close() {
        stop()
        if (activity.window.callback === observer) activity.window.callback = original
        layer.removeOnLayoutChangeListener(layout)
        host.removeOnLayoutChangeListener(layout)
        view.close()
        host.removeView(view)
    }

    companion object {
        const val EXTRA = "moe.ddlauncher.BATTLE_SIDEBAR"
        private const val KEY = "battle_sidebar"
        fun enabled(ctx: Context) = ctx.getSharedPreferences(KEY, Context.MODE_PRIVATE).getBoolean(KEY, false)
        fun select(ctx: Context, value: Boolean) {
            ctx.getSharedPreferences(KEY, Context.MODE_PRIVATE).edit().putBoolean(KEY, value).apply()
        }
    }
}
