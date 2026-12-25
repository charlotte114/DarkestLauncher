package moe.ddlauncher.battle

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import kotlin.math.abs
import kotlin.math.roundToInt

/** 两侧共用 1080 高的设计坐标；绘制和触摸都以扣除系统栏后的黑边中心为原点。 */
internal class BattleSidebarView(
    context: Context,
    private val action: (RaidInput, BattleAction) -> Unit,
    private val preview: (BattleSnapshot, BattleAction.Target) -> (() -> Unit)?,
) : View(context) {
    private val art = BattleArt(context) { invalidate() }
    private val painter = BattleSidebarPainter(art)
    private val skills = Side(true)
    private val targets = Side(false)
    private val panels = RaidPanels()
    private var closed = false
    private var scale = 0f
    private var scroll = 0f // 技能行数，滑动过程中可以是小数
    private val settle = ValueAnimator().apply {
        duration = 145L
        addUpdateListener {
            scroll = it.animatedValue as Float
            invalidate()
        }
    }

    private inner class Side(val left: Boolean) {
        var margin = 0
        val bounds = RectF()

        fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            val save = canvas.save()
            canvas.clipRect(bounds)
            canvas.translate(bounds.centerX(), bounds.top)
            canvas.scale(scale, scale)
            painter.draw(canvas, panels, left, bounds.width() / scale, scroll, pressed, monster)
            canvas.restoreToCount(save)
        }

        fun row(y: Float) = ((y - bounds.top) / scale - LIST_TOP) / ROW

        fun hit(s: RaidInput, x: Float, y: Float): BattleAction? {
            if (!bounds.contains(x, y)) return null
            val dx = (x - bounds.centerX()) / scale
            val py = (y - bounds.top) / scale
            if (!left && s is ExploreSnapshot && s.camp == null && abs(py - INTERACT_Y) <= HIT_HALF_HEIGHT) {
                return if (abs(dx) <= ACTION_HIT_HALF_WIDTH && s.interaction != null) BattleAction.Interact else null
            }
            val row = row(y)
            if (row >= 0f && row < ROWS) {
                return if (abs(dx) <= 108f) s.rowAction(left, row, scroll) else null
            }
            val halfWidth = when {
                !left && s is ExploreSnapshot -> ACTION_HIT_HALF_WIDTH
                s is ExploreSnapshot -> 62f
                else -> 108f
            }
            return if (abs(py - FOOTER_Y) <= HIT_HALF_HEIGHT && abs(dx) <= halfWidth) s.footerAction(left, dx) else null
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!panels.visible) return
        skills.draw(canvas)
        targets.draw(canvas)
    }

    fun margins(left: Int, right: Int) {
        if (skills.margin == left && targets.margin == right) return
        skills.margin = left
        targets.margin = right
        layoutSides(rootWindowInsets)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed) layoutSides(rootWindowInsets)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        layoutSides(insets)
        return super.onApplyWindowInsets(insets)
    }

    private fun layoutSides(insets: WindowInsets?) {
        var left = 0
        var top = 0
        var right = width
        var bottom = height
        if (Build.VERSION.SDK_INT >= 30) {
            insets?.getInsets(WindowInsets.Type.systemBars())?.let { bars ->
                val position = IntArray(2)
                getLocationInWindow(position)
                left = maxOf(0, bars.left - position[0])
                top = maxOf(0, bars.top - position[1])
                right = minOf(width, rootView.width - bars.right - position[0])
                bottom = minOf(height, rootView.height - bars.bottom - position[1])
            }
        }
        val unit = (bottom - top) / 1080f
        val leftEnd = minOf(skills.margin, width / 2)
        val rightStart = maxOf(width - targets.margin, width / 2)
        val enough = unit > 0 && minOf(leftEnd - left, right - rightStart) >= 144 * unit
        fun place(side: Side, start: Int, end: Int) {
            val bounds = if (enough) {
                RectF(start.toFloat(), top.toFloat(), end.toFloat(), bottom.toFloat())
            } else RectF()
            if (side.bounds != bounds) {
                cancelGesture()
                side.bounds.set(bounds)
                invalidate()
            }
        }
        scale = unit
        place(skills, left, leftEnd)
        place(targets, rightStart, right)
    }

    fun show(state: RaidState) {
        if (closed || state == panels.state) return
        cancelGesture()
        settle.cancel()
        val old = panels.content
        panels.show(state)
        scroll = panels.content?.scrollAfter(old, scroll) ?: 0f
        invalidate()
    }

    fun close() {
        if (closed) return
        closed = true
        panels.show(RaidState.Outside)
        cancelGesture()
        settle.cancel()
        art.close()
        invalidate()
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var tracking: Side? = null
    private var pressed: BattleAction? = null
    private var monster: MonsterPress? = null
    val trackingMonster get() = monster != null
    private val inspect = Runnable {
        val aim = monster ?: return@Runnable
        val s = panels.input as? BattleSnapshot ?: return@Runnable
        aim.preview { if (hasWindowFocus()) preview(s, aim.target) else null }
        if (aim.cancelled) pressed = null
        invalidate()
    }
    private var downX = 0f
    private var downY = 0f
    private var downScroll = 0f
    private var canScroll = false
    private var dragging = false
    private val held = Runnable {
        if (pressed != null && hasWindowFocus()) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    fun cancelGesture() {
        if (tracking == null) return
        removeCallbacks(inspect)
        monster?.cancel()
        monster = null
        removeCallbacks(held)
        tracking = null
        pressed = null
        if (dragging) scroll = scroll.roundToInt().toFloat()
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    private fun move(s: RaidInput, x: Float, y: Float) {
        val dx = abs(x - downX)
        val dy = abs(y - downY)
        if (!dragging && maxOf(dx, dy) > slop) {
            removeCallbacks(held)
            pressed = null
            dragging = canScroll && dy > dx
            invalidate()
        }
        if (dragging) {
            scroll = (downScroll + (downY - y) / (ROW * scale)).coerceIn(0f, s.maxScroll.toFloat())
            invalidate()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) cancelGesture()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onDetachedFromWindow() {
        cancelGesture()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val s = panels.input
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelGesture()
            if (!panels.visible) return false
            val side = when {
                skills.bounds.contains(event.x, event.y) -> skills
                targets.bounds.contains(event.x, event.y) -> targets
                else -> return false
            }
            if (s == null) return true // 常驻的非交互面板吞掉侧边触摸，不透传给游戏。
            tracking = side
            parent?.requestDisallowInterceptTouchEvent(true)
            downX = event.x
            downY = event.y
            downScroll = scroll
            val row = side.row(downY)
            canScroll = side.left && row >= 0f && row < ROWS && s.maxScroll > 0
            dragging = canScroll && settle.isStarted
            if (dragging) settle.cancel()
            pressed = if (dragging) null else side.hit(s, downX, downY)
            val target = pressed as? BattleAction.Target
            if (target != null && s is BattleSnapshot && !s.friendly && s.selected in s.skills.indices) {
                monster = MonsterPress(target, event.getPointerId(0))
                postDelayed(inspect, PREVIEW_MS)
            } else if (pressed?.let { s.requiresHold(it) } == true) postDelayed(held, HOLD_MS)
            invalidate()
            return true
        }
        val side = tracking ?: return true
        if (s == null || event.pointerCount != 1 || !hasWindowFocus() || event.actionMasked == MotionEvent.ACTION_CANCEL ||
            Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0) {
            cancelGesture()
            return true
        }
        val aim = monster
        if (aim != null) {
            if (aim.cancelled && event.actionMasked == MotionEvent.ACTION_MOVE) return true
            val id = event.getPointerId(0)
            // Android 会把移出、滑回合并进同一批 MOVE，不能只检查最后一点。
            for (i in 0 until event.historySize) {
                aim.sample(id, side.hit(s, event.getHistoricalX(i), event.getHistoricalY(i)))
            }
            aim.sample(id, side.hit(s, event.x, event.y))
            if (aim.cancelled && pressed != null) {
                removeCallbacks(inspect)
                pressed = null
                invalidate()
            }
        } else {
            for (i in 0 until event.historySize) move(s, event.getHistoricalX(i), event.getHistoricalY(i))
            move(s, event.x, event.y)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val tap = if (aim != null) aim.release() else pressed
            if (dragging) {
                val dest = snapRow(downScroll, scroll)
                dragging = false
                if (dest != scroll) {
                    settle.setFloatValues(scroll, dest)
                    settle.start()
                }
            }
            cancelGesture()
            if (tap != null && tap == side.hit(s, event.x, event.y) &&
                (!s.requiresHold(tap) || event.eventTime - event.downTime >= HOLD_MS)) action(s, tap)
        }
        return true
    }

    internal companion object {
        const val LIST_TOP = 186f
        const val ROW = 180f
        const val INTERACT_Y = 816f
        const val FOOTER_Y = 993f
        // 探索时手形和火把保持宽热区；战斗时右下与左下相同，分左右两键。
        private const val ACTION_HIT_HALF_WIDTH = 98f
        private const val HIT_HALF_HEIGHT = 72f
        private const val HOLD_MS = 500L
        private const val PREVIEW_MS = 150L // 只为避免轻点时面板闪现，不延迟抬手操作。
    }
}
