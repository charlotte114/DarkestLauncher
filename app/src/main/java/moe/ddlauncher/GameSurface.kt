package moe.ddlauncher

import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView

/**
 * NxActivity 本身是 LayerView 的 Callback。只替换交给它的 Surface，不替换 View：
 * 仍由原回调选刷新率、通知 nxSurface、处理窗口销毁，触摸与手柄都不经过滤镜。
 * 这里的状态只在主线程变更。旧窗口排队的 ready / failure 不能切换新窗口。
 */
internal class GameSurface(
    private val view: SurfaceView,
    private val game: SurfaceHolder.Callback,
    private val options: RenderOptions,
    private val w: Int,
    private val h: Int,
) : SurfaceHolder.Callback {
    private val main = Handler(Looper.getMainLooper())
    private var renderer: FrameRenderer? = null
    private var target: RenderPlan? = null

    fun install() {
        // onStart 在首次挂窗之前。切回前台时复用已注册的回调，不在已有生产者的窗口上接管。
        if (view.isAttachedToWindow || view.holder.surface.isValid) return
        if (w <= 0 || h <= 0 || view.javaClass.name != "${Game.LAUNCH_ACTIVITY}\$LayerView") {
            DdLog.i(view.context, "render", "无法确认游戏绘制层，保留原版输出")
            return
        }
        // 导航栏隐藏前可能先收到 2400x1017，紧接着又变成 2400x1080。按布局请求
        // 缓冲会在引擎刚连接时丢弃第一条队列。固定的是输出缓冲，不是 View 或坐标系。
        val screen = if (options.sr != Upscaling.OFF) WideScreen.landscapeSize(view.context) else null
        val plan = options.forScreen(w, h, screen?.first ?: w, screen?.second ?: h)
        if (plan == null) {
            DdLog.i(view.context, "render", "无需放大，原版直出 ${w}x$h")
            return
        }
        target = plan
        with(view.holder) {
            if (plan.sr != Upscaling.OFF) setFixedSize(plan.outW, plan.outH)
            addCallback(this@GameSurface)
            removeCallback(game)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = game.surfaceCreated(holder)

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val plan = target
        val current = renderer
        if (current != null && current.plan == plan && width == plan.outW && height == plan.outH) return
        if (current != null) surfaceDestroyed(holder)
        val outW = plan?.outW ?: w
        val outH = plan?.outH ?: h
        if (outW != width || outH != height) {
            // 等待目标尺寸，尤其是 EGL 初始化失败后，不能把放大窗口交给原尺寸的引擎。
            holder.setFixedSize(outW, outH)
            return
        }
        if (plan == null) {
            game.surfaceChanged(holder, format, w, h)
            return
        }
        val worker = FrameRenderer(view.context.applicationContext, plan, holder.surface) { thread, input ->
            main.post {
                if (renderer !== thread || !holder.surface.isValid) return@post
                if (input == null) {
                    target = null
                    DdLog.i(view.context, "render", "画面增强失败，本次使用原版输出")
                    surfaceChanged(holder, format, width, height)
                } else {
                    val proxy = object : SurfaceHolder by holder {
                        override fun getSurface(): Surface = input
                    }
                    game.surfaceChanged(proxy, format, w, h)
                }
            }
        }
        renderer = worker
        worker.start()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val old = renderer
        renderer = null
        game.surfaceDestroyed(holder)
        old?.shutdown()
    }
}
