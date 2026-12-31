package moe.ddlauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import moe.ddlauncher.battle.BattleAction
import moe.ddlauncher.battle.BattleAttachPolicy
import moe.ddlauncher.battle.BattleEvents
import moe.ddlauncher.battle.BattleLayout
import moe.ddlauncher.battle.BattleSidebarView
import moe.ddlauncher.battle.BattleSnapshot
import moe.ddlauncher.battle.BattleSubscription
import moe.ddlauncher.battle.RaidInput
import moe.ddlauncher.battle.RaidOptions
import moe.ddlauncher.battle.RaidState
import moe.ddlauncher.battle.command
import moe.ddlauncher.battle.previewX

/** 与 LayerView 同级，只接管从可见的副本控件开始的触摸。 */
internal class BattleSidebar(
    val activity: Activity, private val layer: View, private val wide: WideGeometry?, val options: RaidOptions,
) {
    private val host = layer.parent as ViewGroup
    private val view = BattleSidebarView(activity, options, wide?.canvas ?: 1920f, ::perform, ::preview, ::available)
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
        busy = false
    }

    private val original = activity.window.callback
    // 不替换游戏 View 的监听器。原生切人、取消移动、关弹窗等操作有时不改变引擎状态机，
    // 旁听触摸边界，抬手后同步一次。浮动技能列和游戏重叠，必须在首次按下时确定归属。
    private val position = IntArray(2)
    private val observer = object : Window.Callback by original {
        private var discard = false

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (!hasFocus) {
                centralTouch = false
                interruptInput()
                view.hideInteraction()
            }
            original.onWindowFocusChanged(hasFocus)
            if (hasFocus) {
                // 窗口尺寸/系统栏在启动阶段变化后若曾进入 stop()，重获焦点时重新检查并补挂订阅。
                resize()
                if (inRaid) subscription?.sync(180L)
            }
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val end = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
            if (event.actionMasked == MotionEvent.ACTION_DOWN) discard = false
            if (discard) {
                if (end) discard = false
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !centralTouch) {
                // 第一指已由侧栏捕获。不要让 ViewGroup 把第二指拆成游戏区域的独立按下。
                discard = true
                interruptInput()
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.getLocationInWindow(position)
                    centralTouch = !view.captures(event.x - position[0], event.y - position[1])
                    if (centralTouch) {
                        interruptInput()
                        view.hideInteraction()
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    centralTouch = true // 两指可能由不同的 View 分别接收，整组触摸结束前不转发。
                    interruptInput()
                }
            }
            val handled = original.dispatchTouchEvent(event)
            if (end && centralTouch) {
                view.cancelGesture()
                centralTouch = false
                if (inRaid) subscription?.sync(180L)
            }
            return handled
        }
    }
    private val timeout = Runnable {
        // 引擎拒绝了本次操作时可能没有任何事件。只做一次重新确认，不会重发操作。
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
        view.setGameBounds(layer.left, layer.top, layer.right, layer.bottom)
        val usable = height > 0 && layer.width > 0 && host.width >= host.height && options.fits(left, right, height)
        if (!usable) {
            stop()
        } else if (subscription == null) {
            val app = activity.applicationContext
            subscription = BattleSubscription(app, options.layout, {
                val patch = wide?.let { app.assets.open("widescreen.patch").use { it.readBytes() } }
                FeaturePatch.supportsBattle(DataPack.dir(app), wide, patch)
            }, ::display).also { it.start() }
        }
    }

    private fun display(state: RaidState) {
        handler.removeCallbacks(timeout)
        busy = false
        if (state !is RaidInput || shown?.version != state.version) clearPending()
        inRaid = state != RaidState.Outside
        shown = state as? RaidInput
        view.show(state, allowInteraction = !centralTouch && layer.hasWindowFocus())
    }

    private fun available(snapshot: RaidInput) = !busy && !centralTouch &&
        !inputPending && snapshot == shown && layer.hasWindowFocus()

    private fun preview(snapshot: BattleSnapshot, target: BattleAction.Target): (() -> Unit)? {
        // canCancel 表示原版仍有可操作的本回合选择，没有弹窗或演出占用输入。
        if (!available(snapshot) || snapshot.friendly || !snapshot.canCancel) return null
        val x = snapshot.previewX(target, wide?.canvas?.toInt() ?: 1920) ?: return null
        if (!BattleEvents.hover(snapshot.version, x, 530)) return null
        return BattleEvents::endHover
    }

    private fun perform(snapshot: RaidInput, action: BattleAction) {
        val session = subscription ?: return
        if (!available(snapshot)) return
        handler.removeCallbacks(timeout)
        busy = true
        val epoch = inputEpoch
        session.confirm(snapshot, action) { fresh ->
            if (epoch != inputEpoch || session !== subscription) return@confirm
            if (fresh == null || shown != snapshot || centralTouch || !layer.hasWindowFocus()) {
                busy = false
                return@confirm
            }
            inputPending = if (action == BattleAction.Torch) BattleEvents.dim(fresh.version)
                else fresh.command(action)?.submit(fresh.version) == true
            if (inputPending) handler.postDelayed(expireInput, 150L)
            handler.postDelayed(timeout, 245L)
        }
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
        private const val EXTRA = "moe.ddlauncher.BATTLE_LAYOUT"
        private const val EXTRA_INTERACTION = "moe.ddlauncher.INTERACTION_BUTTON"
        private const val KEY = "battle_sidebar"
        private const val INTERACTION = "interaction_button"
        private const val LEGACY_EXTRA = "moe.ddlauncher.BATTLE_SIDEBAR"

        fun selected(ctx: Context): RaidOptions {
            val prefs = ctx.getSharedPreferences(KEY, Context.MODE_PRIVATE)
            val legacy = if (prefs.contains(KEY)) prefs.getBoolean(KEY, false) else null
            val defaults = RaidOptions(BattleLayout.resolve(prefs.getString("layout", null), legacy))
            return defaults.copy(interaction = prefs.getBoolean(INTERACTION, defaults.interaction))
        }

        fun selected(ctx: Context, intent: Intent): RaidOptions = BattleAttachPolicy.resolveOptions(
            saved = selected(ctx),
            extraLayout = intent.getStringExtra(EXTRA),
            hasLayoutExtra = intent.hasExtra(EXTRA),
            legacyEnabled = if (intent.hasExtra(LEGACY_EXTRA)) intent.getBooleanExtra(LEGACY_EXTRA, false) else null,
            hasLegacyExtra = intent.hasExtra(LEGACY_EXTRA),
            extraInteraction = intent.getBooleanExtra(EXTRA_INTERACTION, false),
            hasInteractionExtra = intent.hasExtra(EXTRA_INTERACTION),
        )

        fun publish(ctx: Context, intent: Intent) {
            val options = selected(ctx)
            intent.putExtra(EXTRA, options.layout.name)
            intent.putExtra(EXTRA_INTERACTION, options.interaction)
        }

        fun select(ctx: Context, value: RaidOptions) {
            ctx.getSharedPreferences(KEY, Context.MODE_PRIVATE).edit()
                .putString("layout", value.layout.name).putBoolean(INTERACTION, value.interaction).apply()
        }
    }
}
