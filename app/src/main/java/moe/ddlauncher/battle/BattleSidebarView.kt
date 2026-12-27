package moe.ddlauncher.battle

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import kotlin.math.abs
import kotlin.math.roundToInt

/** 两栏和浮动技能列共用 1080 高的设计坐标，轮盘单独以手指按下点为原点。 */
internal class BattleSidebarView(
    context: Context,
    private val options: RaidOptions,
    private val canvasWidth: Float,
    private val action: (RaidInput, BattleAction) -> Unit,
    private val preview: (BattleSnapshot, BattleAction.Target) -> (() -> Unit)?,
    private val available: (RaidInput) -> Boolean,
) : View(context) {
    private val art = BattleArt(context) { invalidate() }
    private val painter = BattleSidebarPainter(art)
    private val skills = Side(true)
    private val targets = Side(false)
    private val panels = RaidPanels()
    private val mode = options.layout
    private val game = Rect()
    private var interaction: InteractionButton? = null
    private val pressingInteraction get() = pressed == BattleAction.Interact && interaction?.hit(downX, downY) == true
    private var closed = false
    private var scale = 0f
    private var panelEdge = 0f
    private var panelTop = 0f
    private val rows = if (mode.wheel) SkillPanel.VISIBLE else ROWS
    private val rowHeight = if (mode.wheel) SkillPanel.ROW else ROW
    private val battle get() = (panels.input as? BattleSnapshot)?.takeIf {
        mode.wheel && it.controlsReady && it.skills.isNotEmpty()
    }
    // 单独存放在游戏进程的偏好中，避免与启动器进程写入的侧栏开关互相覆盖。
    private val preferences = context.getSharedPreferences("skill_panel", Context.MODE_PRIVATE)
    private var expanded = preferences.getBoolean("expanded", true)
    private var openness = if (expanded) 1f else 0f
    private var handleDown = false
    private val slide = ValueAnimator().apply {
        duration = 155L
        addUpdateListener {
            openness = it.animatedValue as Float
            invalidate()
        }
    }
    private var scroll = 0f // 技能行数，滑动过程中可以是小数
    private val settle = ValueAnimator().apply {
        duration = 145L
        addUpdateListener {
            scroll = it.animatedValue as Float
            invalidate()
        }
    }

    private inner class Side(val left: Boolean) {
        val bounds = RectF()

        fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            val save = canvas.save()
            canvas.clipRect(bounds)
            canvas.translate(bounds.centerX(), bounds.top)
            canvas.scale(scale, scale)
            painter.draw(canvas, panels, left, bounds.width() / scale, scroll,
                if (pressingInteraction) null else pressed, monster, passReady)
            canvas.restoreToCount(save)
        }

        fun row(y: Float) = ((y - bounds.top) / scale - LIST_TOP) / ROW

        fun hit(s: RaidInput, x: Float, y: Float): BattleAction? {
            if (mode.wheel && s is BattleSnapshot) {
                return when (panelHit(x, y)) {
                    SkillPanel.Hit.LIST -> {
                        val index = (SkillPanel.row((y - panelTop) / scale, s.skills.size) + scroll).toInt()
                        BattleAction.Skill(index).takeIf { index in s.skills.indices }
                    }
                    SkillPanel.Hit.MOVE -> BattleAction.Move.takeIf { s.moveEnabled }
                    SkillPanel.Hit.PASS -> BattleAction.Pass.takeIf { s.passEnabled }
                    else -> null
                }
            }
            if (!left && interaction?.hit(x, y) == true) return BattleAction.Interact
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
            if (abs(py - FOOTER_Y) > HIT_HALF_HEIGHT || abs(dx) > halfWidth) return null
            // 瞄准时合并两键和中缝，仅作本次手势的取消提示，不触发原生取消或减光。
            if (!left && monster?.aiming == true) return BattleAction.Cancel
            return s.footerAction(left, dx)
        }
    }

    private fun panelHit(x: Float, y: Float): SkillPanel.Hit? {
        val s = battle ?: return null
        if (scale <= 0f) return null
        return SkillPanel.hit(mode.inward * (x - panelEdge) / scale, (y - panelTop) / scale, s.skills.size, openness)
    }

    // Window 和 View 共用按下热区。收起后不在旧的位置留下透明按钮。
    fun captures(x: Float, y: Float) = panels.visible && (interaction?.hit(x, y) == true || panelHit(x, y) != null ||
        skills.bounds.contains(x, y) || targets.bounds.contains(x, y))

    override fun onDraw(canvas: Canvas) {
        if (!panels.visible || scale <= 0f) return
        skills.draw(canvas)
        targets.draw(canvas)
        interaction?.let { painter.interactionButton(canvas, it, pressingInteraction) }
        val battle = battle ?: return
        val panel = canvas.save()
        canvas.translate(panelEdge, panelTop)
        canvas.scale(scale, scale)
        painter.skillPanel(canvas, battle, scroll, pressed, expanded, openness, handleDown,
            interacting = pressed != null || dragging || settle.isRunning, mode.inward, passReady)
        if (showInfo) (pressed as? BattleAction.Skill)?.let {
            painter.skillInfo(canvas, battle, it.index, mode.inward, (downY - panelTop) / scale)
        }
        canvas.restoreToCount(panel)
        val active = wheel?.takeUnless { it.released } ?: return
        val save = canvas.save()
        canvas.translate(downX, downY)
        canvas.scale(scale, scale)
        painter.wheel(canvas, battle, active, mode.inward)
        canvas.restoreToCount(save)
    }

    fun setGameBounds(left: Int, top: Int, right: Int, bottom: Int) {
        if (game.left == left && game.top == top && game.right == right && game.bottom == bottom) return
        cancelGesture()
        game.set(left, top, right, bottom)
        if (interaction != null) updateInteraction(panels.state)
        layoutSides(rootWindowInsets)
    }

    // 开始走动或打开原版菜单时立即让出按钮，等抬手后的新快照再显示。
    fun hideInteraction() = updateInteraction(RaidState.Outside)

    private fun updateInteraction(state: RaidState) {
        if (!options.interaction) return
        val next = InteractionButton.place(state, canvasWidth, game.left, game.top, game.right, game.bottom)
        if (next == interaction) return
        interaction = next
        invalidate()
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
        val position = IntArray(2)
        getLocationInWindow(position)
        if (Build.VERSION.SDK_INT >= 30) {
            insets?.getInsets(WindowInsets.Type.systemBars())?.let { bars ->
                left = maxOf(0, bars.left - position[0])
                top = maxOf(0, bars.top - position[1])
                right = minOf(width, rootView.width - bars.right - position[0])
                bottom = minOf(height, rootView.height - bars.bottom - position[1])
            }
        }
        val unit = (bottom - top) / 1080f
        val leftEnd = minOf(game.left, width / 2)
        val rightStart = maxOf(game.right, width / 2)
        val full = mode == BattleLayout.SIDEBAR && minOf(leftEnd - left, right - rightStart) >= 144 * unit
        val cutout = if (Build.VERSION.SDK_INT >= 28) insets?.displayCutout else null
        val start = if (mode == BattleLayout.WHEEL_RIGHT) {
            minOf(right - 16f * unit, (rootView.width - (cutout?.safeInsetRight ?: 0) - position[0]).toFloat())
        } else maxOf(left + 16f * unit, ((cutout?.safeInsetLeft ?: 0) - position[0]).toFloat())
        if (start != panelEdge || top.toFloat() != panelTop || scale != unit) {
            cancelGesture()
            panelEdge = start
            panelTop = top.toFloat()
            scale = unit
            invalidate()
        }
        fun place(side: Side, start: Int, end: Int) {
            val bounds = if (unit > 0 && start < end) {
                RectF(start.toFloat(), top.toFloat(), end.toFloat(), bottom.toFloat())
            } else RectF()
            if (side.bounds != bounds) {
                cancelGesture()
                side.bounds.set(bounds)
                invalidate()
            }
        }
        place(skills, left, if (full) leftEnd else left)
        place(targets, rightStart, if (full) right else rightStart)
    }

    fun show(state: RaidState, allowInteraction: Boolean = true) {
        if (closed) return
        updateInteraction(if (allowInteraction) state else RaidState.Outside)
        if (state == panels.state) return
        val active = wheel
        val waiting = active?.pending == true
        if (active?.accept(state) != true) cancelGesture()
        settle.cancel()
        val old = panels.content
        panels.show(state)
        scroll = panels.content?.scrollAfter(old, scroll, rows) ?: 0f
        if (waiting && wheel != null && state is BattleSnapshot) {
            if (active.released) finishWheel(active, state) else updatePreview()
        }
        invalidate()
    }

    fun close() {
        if (closed) return
        closed = true
        panels.show(RaidState.Outside)
        cancelGesture()
        settle.cancel()
        slide.cancel()
        art.close()
        invalidate()
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val meal = MealConfirmation(ViewConfiguration.getDoubleTapTimeout().toLong())
    private var tracking: Side? = null
    private var pressed: BattleAction? = null
    private var monster: MonsterPress? = null
    private var pointer = -1
    private var wheel: SkillWheel? = null
    private var showInfo = false
    private val expireRelease = Runnable { if (wheel?.released == true) cancelGesture() }
    private var endPreview: (() -> Unit)? = null
    private val inspect = Runnable {
        val aim = monster ?: return@Runnable
        if (!hasWindowFocus()) return@Runnable cancelGesture()
        aim.hold()
        pressed = aim.target
        invalidate()
    }
    private var aimDeadline = 0L
    private var downX = 0f
    private var downY = 0f
    private var downScroll = 0f
    private var canScroll = false
    private var dragging = false
    private var passReady = false
    private val held = Runnable {
        if (pressed == null || !hasWindowFocus()) return@Runnable
        if (pressed is BattleAction.Skill) {
            showInfo = true
            invalidate()
        }
        if (pressed == BattleAction.Pass) {
            passReady = true
            invalidate()
        }
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun updatePreview() {
        endPreview?.invoke()
        endPreview = null
        val s = panels.input as? BattleSnapshot ?: return
        val target = wheel?.target ?: return
        // 预览只读，投影不可用时仍可按轮盘上的站位和头像选择。施放始终使用 GUID。
        if (!s.friendly) endPreview = preview(s, BattleAction.Target(target.guid))
    }

    fun cancelGesture(keepMeal: Boolean = false) {
        if (!keepMeal) meal.clear()
        if (tracking == null) return
        removeCallbacks(inspect)
        monster?.cancel()
        monster = null
        handleDown = false
        wheel = null
        showInfo = false
        removeCallbacks(expireRelease)
        endPreview?.invoke()
        endPreview = null
        removeCallbacks(held)
        passReady = false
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
        // 即使只滑出按钮几像素，滑回也不能补确认。
        val leftButton = (pressed == BattleAction.Pass || pressed == BattleAction.Interact) &&
            tracking?.hit(s, x, y) != pressed
        if (!dragging && (leftButton || maxOf(dx, dy) > slop)) {
            removeCallbacks(held)
            passReady = false
            pressed = null
            dragging = canScroll && dy > dx
            invalidate()
        }
        if (dragging) {
            scroll = (downScroll + (downY - y) / (rowHeight * scale)).coerceIn(0f, s.maxScroll(rows).toFloat())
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
            cancelGesture(keepMeal = tracking == null)
            if (!captures(event.x, event.y)) return false
            val panel = panelHit(event.x, event.y)
            val side = if (panel != null || skills.bounds.contains(event.x, event.y)) skills else targets
            if (panel != null && panel != SkillPanel.Hit.HANDLE && slide.isStarted) return true
            // 中央已有触摸时，分指派发的侧栏 DOWN 也不能算作双击用餐的第一下。
            if (s == null || !available(s)) {
                cancelGesture()
                return true
            }
            tracking = side
            pointer = event.getPointerId(0)
            parent?.requestDisallowInterceptTouchEvent(true)
            downX = event.x
            downY = event.y
            handleDown = panel == SkillPanel.Hit.HANDLE
            val inList = if (mode.wheel) panel == SkillPanel.Hit.LIST else side.left && side.row(downY) in 0f..<ROWS.toFloat()
            canScroll = inList && s.maxScroll(rows) > 0
            if (canScroll && settle.isStarted) {
                settle.cancel()
                scroll = scroll.roundToInt().toFloat()
            }
            downScroll = scroll
            pressed = if (handleDown) null else side.hit(s, downX, downY)
            if (pressed !is BattleAction.Meal) meal.clear()
            val target = pressed as? BattleAction.Target
            if (target != null && s is BattleSnapshot) {
                val aim = MonsterPress(s, target, event.getPointerId(0), preview)
                monster = aim
                pressed = aim.target
                aimDeadline = event.eventTime + PREVIEW_MS
                if (!aim.cancelled) postDelayed(inspect, (aimDeadline - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            } else if (mode.wheel && pressed is BattleAction.Skill) {
                aimDeadline = event.eventTime + SKILL_INFO_MS
                postDelayed(held, (aimDeadline - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            } else if (pressed?.let { s.requiresHold(it) } == true) {
                postDelayed(held, (event.downTime + HOLD_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            }
            invalidate()
            return true
        }
        val side = tracking ?: return true
        if (s == null || event.pointerCount != 1 || event.getPointerId(0) != pointer ||
            !hasWindowFocus() || event.actionMasked == MotionEvent.ACTION_CANCEL ||
            Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0) {
            cancelGesture()
            return true
        }
        if (handleDown) {
            handleToggle(event)
            return true
        }
        if (mode.wheel && s is BattleSnapshot && (pressed is BattleAction.Skill || pressed == BattleAction.Move) &&
            handleWheel(s, event)) return true
        val aim = monster
        if (aim != null) {
            if (aim.cancelled && event.actionMasked == MotionEvent.ACTION_MOVE) return true
            val id = event.getPointerId(0)
            fun sample(x: Float, y: Float, time: Long) {
                val hit = side.hit(s, x, y)
                aim.sample(id, hit, side.bounds.contains(x, y), maxOf(abs(x - downX), abs(y - downY)) > slop,
                    afterHold = time >= aimDeadline)
                pressed = if (!aim.cancelled && hit == BattleAction.Cancel) hit else aim.target
            }
            // Android 会把移出侧栏、滑回合并进同一批 MOVE，任何越界都要终止瞄准。
            val previous = pressed
            for (i in 0 until event.historySize) {
                sample(event.getHistoricalX(i), event.getHistoricalY(i), event.getHistoricalEventTime(i))
            }
            sample(event.x, event.y, event.eventTime)
            if (aim.cancelled) removeCallbacks(inspect)
            if (previous != pressed || aim.cancelled) invalidate()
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
            val valid = tap != null && tap == side.hit(s, event.x, event.y)
            cancelGesture(keepMeal = valid && tap is BattleAction.Meal)
            if (!valid) return true
            if (tap is BattleAction.Meal && s is ExploreSnapshot && !meal.confirm(s, tap, event.eventTime)) {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                return true
            }
            if (s.canRelease(tap, event.eventTime - event.downTime)) action(s, tap)
        }
        return true
    }

    private fun handleToggle(event: MotionEvent) {
        fun inside(x: Float, y: Float) = maxOf(abs(x - downX), abs(y - downY)) <= slop &&
            panelHit(x, y) == SkillPanel.Hit.HANDLE
        for (i in 0 until event.historySize) {
            if (!inside(event.getHistoricalX(i), event.getHistoricalY(i))) return cancelGesture()
        }
        if (!inside(event.x, event.y)) return cancelGesture()
        if (event.actionMasked != MotionEvent.ACTION_UP) return
        cancelGesture()
        expanded = !expanded
        preferences.edit().putBoolean("expanded", expanded).apply()
        slide.cancel()
        slide.setFloatValues(openness, if (expanded) 1f else 0f)
        slide.start()
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /** 返回 false 时仍是列表手势，沿用普通的滚动、吸附和轻点处理。 */
    private fun handleWheel(s: BattleSnapshot, event: MotionEvent): Boolean {
        val button = pressed ?: return false
        val previous = wheel?.index
        for (i in 0..event.historySize) {
            val x = if (i == event.historySize) event.x else event.getHistoricalX(i)
            val y = if (i == event.historySize) event.y else event.getHistoricalY(i)
            if (x < 0 || x >= width || y < 0 || y >= height) {
                cancelGesture()
                return true
            }
            val dx = mode.inward * (x - downX)
            val dy = y - downY
            if (wheel == null) {
                when (slideDirection(dx, dy, minOf(slop, 18f * scale), canScroll)) {
                    Slide.STILL -> continue
                    Slide.SCROLL -> {
                        removeCallbacks(held)
                        showInfo = false
                        pressed = null
                        dragging = true
                        return false
                    }
                    Slide.CANCEL -> {
                        cancelGesture()
                        return true
                    }
                    Slide.AIM -> Unit
                }
                if (!s.allows(button) || !available(s)) {
                    cancelGesture()
                    return true
                }
                removeCallbacks(held)
                showInfo = false
                val active = SkillWheel(s, button, (downY - panelTop) / scale)
                wheel = active
                if (s.selected == active.slot) {
                    if (!active.accept(s)) {
                        cancelGesture()
                        return true
                    }
                } else action(s, button)
            }
            wheel?.aim(dx / scale, dy / scale)
        }
        val active = wheel
        if (active == null) {
            if (event.actionMasked != MotionEvent.ACTION_UP) return true
            if (button !is BattleAction.Skill || !showInfo && event.eventTime < aimDeadline) return false
            cancelGesture()
        } else if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (active.deferRelease(event.eventTime)) {
                postDelayed(expireRelease, QUICK_RELEASE_MS)
                invalidate()
            } else finishWheel(active, s)
        } else if (previous != active.index) {
            updatePreview()
            if (active.index >= 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            invalidate()
        }
        return true
    }

    private fun finishWheel(active: SkillWheel, state: BattleSnapshot) {
        val target = active.release(state, SystemClock.uptimeMillis())
        cancelGesture()
        if (target != null && hasWindowFocus()) action(state, target)
    }

    internal companion object {
        const val LIST_TOP = 186f
        const val ROW = 180f
        const val INTERACT_Y = 816f
        const val FOOTER_Y = 993f
        // 探索时手形和火把保持宽热区。战斗瞄准时右下合并为取消区。
        private const val ACTION_HIT_HALF_WIDTH = 98f
        private const val HIT_HALF_HEIGHT = 72f
        private const val PREVIEW_MS = 150L // 只为避免轻点时面板闪现，不延迟抬手操作。
    }
}
