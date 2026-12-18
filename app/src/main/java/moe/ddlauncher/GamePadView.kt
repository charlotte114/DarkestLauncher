package moe.ddlauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 画在游戏窗口里的透明手柄层。
 *
 * 目标：**方便操作**，而不是把实体手柄一比一搬到屏幕上。
 *  - 左下是四个独立的方向键，按到哪边就是哪边，不做容易误触的斜方向；
 *  - 方向键同时输出按键位和左摇杆轴值，兼容只读摇杆的游戏；
 *  - 方向键只吃自己的范围，不把整个左下角都当成摇杆，避免挡住游戏 UI；
 *  - 右下 ABXY 竖着一列贴右边，从上到下 X / Y / B / A，单手拇指够得到；
 *  - 按键支持滑指切换，ABXY / 肩键 / 方向键可以多指同时按；
 *  - 手指没落在任何控件上时，事件原样转发给游戏画面。
 *
 * 键位掩码来自 NxActivity：
 *   A=1 B=2 X=4 Y=8 L=64 R=128 ZL=256 ZR=512
 *   方向键：左=4096 上=8192 右=16384 下=32768
 */
internal class GamePadView(
    context: Context,
    private val gameView: View? = null,
    private val onState: (mask: Long, lx: Float, ly: Float) -> Unit = { _, _, _ -> },
) : View(context) {

    private data class Key(
        val label: String,
        val mask: Long,
        var cx: Float = 0f,
        var cy: Float = 0f,
        var halfW: Float = 0f,
        var halfH: Float = 0f,
        var round: Boolean = true,
    ) {
        fun hit(x: Float, y: Float, slop: Float): Boolean =
            if (round) {
                val dx = x - cx
                val dy = y - cy
                val r = halfW + slop
                dx * dx + dy * dy <= r * r
            } else {
                abs(x - cx) <= halfW + slop && abs(y - cy) <= halfH + slop
            }
    }

    private companion object {
        const val MASK_LEFT = 4096L
        const val MASK_UP = 8192L
        const val MASK_RIGHT = 16384L
        const val MASK_DOWN = 32768L
    }

    private val d = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(4f * d, 0f, 1f * d, Color.argb(150, 0, 0, 0))
    }

    private val arrowPath = Path()
    private val shoulderRect = RectF()

    private var cfg = PadConfig()
    private val keys = mutableListOf<Key>()

    // 左下方向键
    private var dpadCx = 0f
    private var dpadCy = 0f
    private var dpadR = 0f
    private var dpadKeyHalf = 0f
    private var dpadKeyOffset = 0f
    private var dpadDead = 0f
    private var dpadPointer = -1
    private var dpadMask = 0L

    // 右下 ABXY
    private var keyR = 0f
    private var faceGap = 0f
    private var faceHalfH = 0f
    private var diamondCx = 0f
    private var diamondCy = 0f

    // 顶部肩键
    private var pillH = 0f
    private var pillW = 0f
    private var pillHalfW = 0f
    private var pillLeftX = 0f
    private var pillRightX = 0f
    private var pillY = 0f

    private var safeTop = 0f
    private var safeBottom = 0f
    private var safeLeft = 0f
    private var safeRight = 0f

    /** pointerId -> 该手指当前按住的按键。 */
    private val pointerKeys = mutableMapOf<Int, Key>()
    private var activeMask = 0L

    /** 转发给游戏画面的 pointerId（没落在手柄上的手指）。 */
    private val forwarded = mutableListOf<Int>()
    private var fwdDownTime = 0L

    /** 编辑布局模式：拖动各控件簇，不向游戏发送输入。 */
    var editMode = false
    var onLayoutChanged: ((PadConfig) -> Unit)? = null

    private var dragCluster = 0
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragStartCfg = PadConfig()

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
    }

    fun snapshot(): PadConfig = cfg

    fun applyConfig(value: PadConfig) {
        if (value == cfg) return
        if (value.stick != cfg.stick || value.face != cfg.face ||
            value.shoulder != cfg.shoulder || value.haptics != cfg.haptics
        ) {
            releaseAll()
        }
        cfg = value
        rebuildLayout()
        invalidate()
    }

    fun setScale(value: Float) {
        cfg = cfg.copy(scale = value)
        rebuildLayout()
        invalidate()
    }

    fun setPadAlpha(value: Float) {
        cfg = cfg.copy(alpha = value)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildLayout()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        rebuildLayout()
        invalidate()
        return super.onApplyWindowInsets(insets)
    }

    private fun clamp(v: Float, lo: Float, hi: Float): Float =
        if (lo <= hi) v.coerceIn(lo, hi) else (lo + hi) / 2f

    private fun rebuildLayout() {
        if (width <= 0 || height <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        val scale = cfg.scale.coerceIn(0.6f, 1.7f)
        readInsets()

        // 方向键：四个独立键，再放大一档；左边贴屏幕边，右手不挡。
        dpadR = (h * 0.125f).coerceIn(80f * d, 100f * d) * scale
        dpadKeyHalf = dpadR * 0.37f
        dpadKeyOffset = dpadR * 0.50f
        dpadDead = dpadR * 0.22f
        val dpadEdge = dpadR * 0.87f + 2f * d
        dpadCx = clamp(w * cfg.stickX, dpadEdge, w - dpadEdge)
        dpadCy = clamp(h * cfg.stickY, safeTop + dpadR * 0.94f + 2f * d, h - safeBottom - dpadR * 0.94f - 2f * d)

        // ABXY：竖着一列贴右边，圆心离右边缘只留 2dp 描边余量。
        keyR = (h * 0.043f).coerceIn(30f * d, 38f * d) * scale
        faceGap = keyR * 0.30f
        faceHalfH = keyR * 4f + faceGap * 1.5f
        diamondCx = clamp(w * cfg.faceX, keyR + 2f * d, w - keyR - 2f * d)
        diamondCy = clamp(
            h * cfg.faceY,
            safeTop + faceHalfH + 2f * d,
            h - safeBottom - faceHalfH - 2f * d,
        )

        // 肩键：顶部两角，L/R 在上，ZL/ZR 在下；左右都贴边，留同样的 10dp 手感余量。
        pillH = (34f * d * scale).coerceAtMost(h * 0.075f)
        pillW = (w * 0.075f).coerceIn(64f * d, 100f * d) * scale
        pillW = pillW.coerceAtMost(w * 0.22f)
        pillHalfW = pillW / 2f
        val pillMargin = pillHalfW + 10f * d
        pillLeftX = pillMargin
        pillRightX = w - safeRight - pillMargin
        pillY = clamp(h * cfg.shoulderY, safeTop + pillH / 2f + 8f * d, h * 0.30f)

        keys.clear()
        if (!cfg.any) return

        if (cfg.shoulder) {
            keys += Key("L", 64L, pillLeftX, pillY, pillHalfW, pillH / 2f, round = false)
            keys += Key("ZL", 256L, pillLeftX, pillY + pillH + 8f * d, pillHalfW, pillH / 2f, round = false)
            keys += Key("R", 128L, pillRightX, pillY, pillHalfW, pillH / 2f, round = false)
            keys += Key("ZR", 512L, pillRightX, pillY + pillH + 8f * d, pillHalfW, pillH / 2f, round = false)
        }
        if (cfg.face) {
            // 竖排：X / Y / B / A，从上到下。掩码：A=1 B=2 X=4 Y=8。
            val step = keyR * 2f + faceGap
            keys += Key("X", 4L, diamondCx, diamondCy - step * 1.5f, keyR, keyR)
            keys += Key("Y", 8L, diamondCx, diamondCy - step * 0.5f, keyR, keyR)
            keys += Key("B", 2L, diamondCx, diamondCy + step * 0.5f, keyR, keyR)
            keys += Key("A", 1L, diamondCx, diamondCy + step * 1.5f, keyR, keyR)
        }
    }

    private fun readInsets() {
        var top = 0
        var bottom = 0
        var left = 0
        var right = 0
        val insets = rootWindowInsets
        if (insets != null) {
            if (Build.VERSION.SDK_INT >= 30) {
                top = insets.getInsets(WindowInsets.Type.statusBars()).top
                val nav = insets.getInsets(WindowInsets.Type.navigationBars())
                bottom = nav.bottom
                left = nav.left
                right = nav.right
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
            }
            if (Build.VERSION.SDK_INT >= 28) {
                insets.displayCutout?.let {
                    left = maxOf(left, it.safeInsetLeft)
                    right = maxOf(right, it.safeInsetRight)
                }
            }
        }
        val navBar = systemDimen("navigation_bar_height")
        safeTop = top.toFloat()
        safeBottom = maxOf(bottom, navBar).toFloat()
        safeLeft = left.toFloat()
        safeRight = right.toFloat()
    }

    private fun systemDimen(name: String): Int = runCatching {
        val id = resources.getIdentifier(name, "dimen", "android")
        if (id > 0) resources.getDimensionPixelSize(id) else 0
    }.getOrDefault(0)

    private fun argb(alpha: Int, r: Int, g: Int, b: Int): Int =
        Color.argb((alpha * cfg.alpha).toInt().coerceIn(0, 255), r, g, b)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!cfg.any) return
        if (cfg.stick) drawDpad(canvas)
        keys.forEach { drawKey(canvas, it, (activeMask and it.mask) != 0L) }
    }

    private fun drawDpad(canvas: Canvas) {
        // 一组很淡的玻璃圈，只用来把四个键框在一起，不挡游戏画面。
        strokePaint.strokeWidth = 1.2f * d
        strokePaint.color = argb(38, 57, 197, 187)
        canvas.drawCircle(dpadCx, dpadCy, dpadR * 0.90f, strokePaint)
        fillPaint.color = argb(34, 57, 197, 187)
        canvas.drawCircle(dpadCx, dpadCy, dpadR * 0.055f, fillPaint)

        drawDpadKey(canvas, 0f, -1f, MASK_UP)
        drawDpadKey(canvas, 0f, 1f, MASK_DOWN)
        drawDpadKey(canvas, -1f, 0f, MASK_LEFT)
        drawDpadKey(canvas, 1f, 0f, MASK_RIGHT)
    }

    /** 一个独立方向键：圆角方形玻璃底 + 朝外的三角。 */
    private fun drawDpadKey(canvas: Canvas, dx: Float, dy: Float, mask: Long) {
        val pressed = (dpadMask and mask) != 0L
        val cx = dpadCx + dx * dpadKeyOffset
        val cy = dpadCy + dy * dpadKeyOffset
        val half = dpadKeyHalf
        val rect = RectF(cx - half, cy - half, cx + half, cy + half)
        val radius = half * 0.42f

        fillPaint.color = if (pressed) argb(118, 57, 197, 187) else argb(40, 4, 24, 28)
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.strokeWidth = 2f * d
        strokePaint.color = if (pressed) argb(255, 226, 255, 253) else argb(175, 57, 197, 187)
        canvas.drawRoundRect(rect, radius, radius, strokePaint)

        val reach = if (pressed) half * 0.60f else half * 0.56f
        val tipX = cx + dx * reach
        val tipY = cy + dy * reach
        val baseX = cx - dx * half * 0.30f
        val baseY = cy - dy * half * 0.30f
        val px = -dy * half * 0.34f
        val py = dx * half * 0.34f
        arrowPath.reset()
        arrowPath.moveTo(tipX, tipY)
        arrowPath.lineTo(baseX + px, baseY + py)
        arrowPath.lineTo(baseX - px, baseY - py)
        arrowPath.close()
        fillPaint.color = if (pressed) argb(245, 240, 255, 253) else argb(150, 57, 197, 187)
        canvas.drawPath(arrowPath, fillPaint)
    }

    private fun drawKey(canvas: Canvas, key: Key, pressed: Boolean) {
        fillPaint.color = if (pressed) argb(142, 57, 197, 187) else argb(42, 4, 24, 28)
        strokePaint.strokeWidth = 2.2f * d
        strokePaint.color = if (pressed) argb(255, 226, 255, 253) else argb(185, 57, 197, 187)

        if (key.round) {
            canvas.drawCircle(key.cx, key.cy, key.halfW, fillPaint)
            canvas.drawCircle(key.cx, key.cy, key.halfW, strokePaint)
            strokePaint.strokeWidth = 1f * d
            strokePaint.color = argb(if (pressed) 92 else 40, 255, 255, 255)
            canvas.drawCircle(key.cx, key.cy, key.halfW * 0.78f, strokePaint)
        } else {
            shoulderRect.set(
                key.cx - key.halfW,
                key.cy - key.halfH,
                key.cx + key.halfW,
                key.cy + key.halfH,
            )
            val radius = key.halfH
            canvas.drawRoundRect(shoulderRect, radius, radius, fillPaint)
            canvas.drawRoundRect(shoulderRect, radius, radius, strokePaint)
            strokePaint.strokeWidth = 1f * d
            strokePaint.color = argb(if (pressed) 80 else 36, 255, 255, 255)
            shoulderRect.inset(3f * d, 3f * d)
            canvas.drawRoundRect(shoulderRect, radius - 3f * d, radius - 3f * d, strokePaint)
        }

        textPaint.color = if (pressed) Color.WHITE else argb(240, 240, 255, 253)
        textPaint.textSize = if (key.round) key.halfW * 0.86f else key.halfH * 0.92f
        val fm = textPaint.fontMetrics
        val baseline = key.cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(key.label, key.cx, baseline, textPaint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (editMode) return editTouch(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                down(e, e.actionIndex)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                move(e)
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                upAt(e, e.actionIndex, lastPointer = false)
                return true
            }
            MotionEvent.ACTION_UP -> {
                upAt(e, e.actionIndex, lastPointer = true)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                releaseAll()
                return true
            }
        }
        // 必须始终返回 true：否则 ViewGroup 会把后续多指事件整串交给游戏，
        // 第二根手指再按方向键 / ABXY 就收不到了。
        return true
    }

    /** 按下：方向键和按键立刻生效，其余区域原样转发给游戏。 */
    private fun down(e: MotionEvent, index: Int) {
        val x = e.getX(index)
        val y = e.getY(index)
        val id = e.getPointerId(index)

        if (dpadPointer < 0 && cfg.stick && inDpad(x, y)) {
            dpadPointer = id
            dpadMask = 0L
            updateDpad(x, y)
            invalidate()
            publish()
            return
        }

        val key = keyAt(x, y, 16f * d)
        if (key != null) {
            pointerKeys[id] = key
            haptic()
            refreshMask()
            invalidate()
            publish()
            return
        }
        forwardNewPointer(e, index)
    }

    private fun move(e: MotionEvent) {
        if (dpadPointer >= 0) {
            val idx = e.findPointerIndex(dpadPointer)
            if (idx >= 0) updateDpad(e.getX(idx), e.getY(idx))
        }
        if (pointerKeys.isNotEmpty()) {
            pointerKeys.keys.toList().forEach { id ->
                val idx = e.findPointerIndex(id)
                if (idx >= 0) slideKey(id, e.getX(idx), e.getY(idx))
            }
        }
        if (forwarded.isNotEmpty()) {
            forwardEvent(e, MotionEvent.ACTION_MOVE, forwarded.toList(), 0)
        }
    }

    private fun inDpad(x: Float, y: Float): Boolean =
        hypot(x - dpadCx, y - dpadCy) <= dpadR * 1.35f

    /**
     * 四方向判定：取偏移更大的轴。中心留死区，手指停在中心不会误触发。
     * 斜着划过 45 度线时保持当前方向，避免方向键在两格之间抖动。
     */
    private fun dpadBitsAt(x: Float, y: Float): Long {
        val dx = x - dpadCx
        val dy = y - dpadCy
        if (hypot(dx, dy) < dpadDead) return 0L

        // 四个方向只选主轴。斜着划过时保持当前方向，避免在 45 度线上来回抖。
        val ax = abs(dx)
        val ay = abs(dy)
        if (abs(ax - ay) < dpadR * 0.04f && dpadMask != 0L) return dpadMask
        return if (ax > ay) {
            if (dx < 0f) MASK_LEFT else MASK_RIGHT
        } else {
            if (dy < 0f) MASK_UP else MASK_DOWN
        }
    }

    private fun updateDpad(x: Float, y: Float) {
        val next = dpadBitsAt(x, y)
        if (next == dpadMask) return
        dpadMask = next
        if (next != 0L) haptic()
        refreshMask()
        invalidate()
        publish()
    }

    private fun upAt(e: MotionEvent, index: Int, lastPointer: Boolean) {
        val id = e.getPointerId(index)
        if (id == dpadPointer) {
            dpadPointer = -1
            dpadMask = 0L
            refreshMask()
            invalidate()
            publish()
        } else {
            up(id)
        }
        if (lastPointer) clearDpad()
        forwardUp(e, id, lastPointer)
    }

    private fun clearDpad() {
        if (dpadPointer >= 0 || dpadMask != 0L) {
            dpadPointer = -1
            dpadMask = 0L
            refreshMask()
            invalidate()
            publish()
        }
    }

    /** 多个按键的命中区重叠时，选离手指最近的那个，滑指不容易串键。 */
    private fun keyAt(x: Float, y: Float, slop: Float): Key? =
        keys.asSequence()
            .filter { it.hit(x, y, slop) }
            .minByOrNull { (it.cx - x) * (it.cx - x) + (it.cy - y) * (it.cy - y) }

    private fun slideKey(id: Int, x: Float, y: Float) {
        val cur = pointerKeys[id] ?: return
        val next = keyAt(x, y, 12f * d)
        if (next != null) {
            if (next !== cur) {
                pointerKeys[id] = next
                haptic()
                refreshMask()
                invalidate()
                publish()
            }
            return
        }
        val inCluster = if (cur.round) {
            abs(x - diamondCx) <= keyR * 2f &&
                abs(y - diamondCy) <= faceHalfH + keyR
        } else {
            abs(x - cur.cx) <= cur.halfW + 28f * d &&
                abs(y - cur.cy) <= cur.halfH + 28f * d
        }
        if (!inCluster) {
            pointerKeys.remove(id)
            refreshMask()
            invalidate()
            publish()
        }
    }

    private fun up(id: Int) {
        if (pointerKeys.remove(id) != null) {
            refreshMask()
            invalidate()
            publish()
        }
    }

    private fun refreshMask() {
        activeMask = dpadMask or pointerKeys.values.fold(0L) { acc, key -> acc or key.mask }
    }

    fun releaseAll() {
        val hadInput = dpadPointer >= 0 || dpadMask != 0L || activeMask != 0L
        dpadPointer = -1
        dpadMask = 0L
        pointerKeys.clear()
        activeMask = 0L
        if (hadInput) {
            invalidate()
            publish()
        }
        cancelForward()
    }

    private fun haptic() {
        if (!cfg.haptics) return
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    private fun publish() {
        // 同时给按键位和左摇杆轴值：游戏读 D-pad 或读左摇杆都能动。
        var lx = 0f
        var ly = 0f
        if (activeMask and MASK_LEFT != 0L) lx -= 1f
        if (activeMask and MASK_RIGHT != 0L) lx += 1f
        if (activeMask and MASK_UP != 0L) ly -= 1f
        if (activeMask and MASK_DOWN != 0L) ly += 1f
        onState(activeMask, lx, ly)
    }

    // ---------------- 编辑布局 ----------------

    private fun editTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragCluster = hitCluster(e.x, e.y)
                if (dragCluster == 0) return false
                dragStartX = e.x
                dragStartY = e.y
                dragStartCfg = cfg
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragCluster == 0) return false
                val dx = e.x - dragStartX
                val dy = e.y - dragStartY
                when (dragCluster) {
                    1 -> {
                        val m = dpadR * 0.87f + 2f * d
                        cfg = cfg.copy(
                            stickX = clamp(dragStartCfg.stickX + dx / width, m / width, 1f - m / width),
                            stickY = clamp(dragStartCfg.stickY + dy / height, (safeTop + m) / height, 1f - (safeBottom + m) / height),
                        )
                    }
                    2 -> {
                        val mx = keyR + 2f * d
                        val my = faceHalfH + 2f * d
                        cfg = cfg.copy(
                            faceX = clamp(dragStartCfg.faceX + dx / width, mx / width, 1f - mx / width),
                            faceY = clamp(dragStartCfg.faceY + dy / height, (safeTop + my) / height, 1f - (safeBottom + my) / height),
                        )
                    }
                    3 -> {
                        cfg = cfg.copy(
                            shoulderY = clamp(
                                dragStartCfg.shoulderY + dy / height,
                                (safeTop + pillH / 2f + 8f * d) / height,
                                0.30f,
                            ),
                        )
                    }
                }
                rebuildLayout()
                invalidate()
                onLayoutChanged?.invoke(cfg)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragCluster = 0
                return true
            }
        }
        return dragCluster != 0
    }

    private fun hitCluster(x: Float, y: Float): Int {
        if (cfg.stick && hypot(x - dpadCx, y - dpadCy) <= dpadR * 1.15f) return 1
        if (cfg.face && abs(x - diamondCx) <= keyR + 14f * d &&
            abs(y - diamondCy) <= faceHalfH + 14f * d
        ) return 2
        if (cfg.shoulder && keys.any { !it.round && it.hit(x, y, 14f * d) }) return 3
        return 0
    }

    // ---------------- 把没按在手柄上的手指转发给游戏 ----------------

    private fun forwardNewPointer(e: MotionEvent, index: Int) {
        if (gameView == null) return
        val id = e.getPointerId(index)
        val wasEmpty = forwarded.isEmpty()
        forwarded.add(id)
        if (wasEmpty) {
            fwdDownTime = e.eventTime
            forwardEvent(e, MotionEvent.ACTION_DOWN, listOf(id), 0)
        } else {
            forwardEvent(e, MotionEvent.ACTION_POINTER_DOWN, forwarded.toList(), forwarded.size - 1)
        }
    }

    private fun forwardUp(e: MotionEvent, id: Int, lastPointer: Boolean) {
        if (forwarded.isEmpty() || !forwarded.contains(id)) return
        if (lastPointer || forwarded.size == 1) {
            forwardEvent(e, MotionEvent.ACTION_UP, forwarded.toList(), 0)
            forwarded.clear()
        } else {
            val idx = forwarded.indexOf(id)
            forwardEvent(e, MotionEvent.ACTION_POINTER_UP, forwarded.toList(), idx)
            forwarded.removeAt(idx)
        }
    }

    private fun forwardEvent(e: MotionEvent, action: Int, ids: List<Int>, actionIndex: Int) {
        val g = gameView ?: return
        val my = IntArray(2)
        val his = IntArray(2)
        getLocationOnScreen(my)
        g.getLocationOnScreen(his)
        val ox = (his[0] - my[0]).toFloat()
        val oy = (his[1] - my[1]).toFloat()

        val valid = ids.filter { e.findPointerIndex(it) >= 0 }
        if (valid.isEmpty()) return
        val props = Array(valid.size) { MotionEvent.PointerProperties() }
        val coords = Array(valid.size) { MotionEvent.PointerCoords() }
        valid.forEachIndexed { i, id ->
            val idx = e.findPointerIndex(id)
            props[i].id = id
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER
            coords[i].x = e.getX(idx) - ox
            coords[i].y = e.getY(idx) - oy
            coords[i].pressure = e.getPressure(idx)
            coords[i].size = e.getSize(idx)
        }
        val a = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        } else {
            action
        }
        runCatching {
            val ev = MotionEvent.obtain(
                fwdDownTime, e.eventTime, a, valid.size, props, coords,
                e.metaState, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            g.dispatchTouchEvent(ev)
            ev.recycle()
        }
    }

    private fun cancelForward() {
        val g = gameView ?: return
        if (forwarded.isEmpty()) return
        val ids = forwarded.toList()
        forwarded.clear()
        runCatching {
            val props = Array(ids.size) { i ->
                MotionEvent.PointerProperties().apply {
                    id = ids[i]
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = Array(ids.size) { MotionEvent.PointerCoords() }
            val ev = MotionEvent.obtain(
                fwdDownTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL,
                ids.size, props, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            g.dispatchTouchEvent(ev)
            ev.recycle()
        }
    }
}