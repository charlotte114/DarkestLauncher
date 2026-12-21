package moe.ddlauncher

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES20.*
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.Surface

/** 每个可见窗口独占一个 EGL 上下文。游戏通过 BufferQueue 交帧，不读回 CPU，也不共享 GL 状态。 */
internal class FrameRenderer(
    private val ctx: Context,
    val plan: RenderPlan,
    private val output: Surface,
    private val ready: (FrameRenderer, Surface?) -> Unit,
) : HandlerThread("dd-render") {
    private var display = EGL_NO_DISPLAY
    private var context = EGL_NO_CONTEXT
    private var window = EGL_NO_SURFACE
    private var frames: SurfaceTexture? = null
    private var input: Surface? = null

    override fun run() {
        try {
            super.run()
        } catch (e: Exception) {
            DdLog.e(ctx, "render", e)
            ready(this, null)
        } finally {
            frames?.setOnFrameAvailableListener(null)
            input?.release()
            frames?.release()
            if (display != EGL_NO_DISPLAY) {
                eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
                if (window != EGL_NO_SURFACE) eglDestroySurface(display, window)
                // 所有着色器、纹理和 FBO 只属于这个上下文，销毁它即可一起释放。
                if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
                eglTerminate(display)
                eglReleaseThread()
            }
        }
    }

    fun shutdown() {
        quit()
        // surfaceDestroyed 返回前结束对窗口的访问；驱动卡住时也不要无限阻塞 UI。
        join(800)
        if (isAlive) DdLog.i(ctx, "render", "等待画面线程退出超时")
    }

    override fun onLooperPrepared() {
        initEgl()
        val filters = FrameFilters(ctx.assets, plan)
        val texture = SurfaceTexture(filters.externalTexture)
        frames = texture
        texture.setDefaultBufferSize(plan.w, plan.h)
        val fps = FrameRate.outputTarget(ctx)
        val clock = RenderClock(fps)
        val vsync = Choreographer.getInstance()
        // SurfaceTexture 可能把多次提交合并为一帧，时间戳也可能一直超前。只在有新帧
        // 时订阅 VSYNC，按目标档位采样最新的画面，避免把 30 FPS 档输出成 60 FPS。
        var pending = false
        val draw = object : Choreographer.FrameCallback {
            private val transform = FloatArray(16)
            private var first = true

            override fun doFrame(frameTimeNanos: Long) {
                if (!clock.due(frameTimeNanos)) {
                    vsync.postFrameCallback(this)
                    return
                }
                pending = false
                texture.updateTexImage()
                texture.getTransformMatrix(transform)
                filters.draw(transform)
                if (first) check(glGetError() == GL_NO_ERROR) { "画面增强首帧绘制失败" }
                check(eglSwapBuffers(display, window)) { eglError() }
                if (first) {
                    first = false
                    DdLog.i(ctx, "render", "首帧 ${plan.w}x${plan.h} → ${plan.outW}x${plan.outH} " +
                        "AA=${plan.aa} SR=${plan.sr} 超分次数=${plan.upscaleSteps().size} " +
                        "目标=$fps FPS ${glGetString(GL_RENDERER)}")
                }
            }
        }
        texture.setOnFrameAvailableListener({
            if (!pending) {
                pending = true
                vsync.postFrameCallback(draw)
            }
        }, Handler(looper))
        input = Surface(texture)
        ready(this, input)
    }

    private fun initEgl() {
        val d = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(d != EGL_NO_DISPLAY && eglInitialize(d, null, 0, null, 0)) { eglError() }
        display = d
        val configs = arrayOfNulls<EGLConfig>(1)
        val attrs = intArrayOf(
            EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE,
        )
        check(eglChooseConfig(d, attrs, 0, configs, 0, 1, IntArray(1), 0) && configs[0] != null) { eglError() }
        context = eglCreateContext(d, configs[0], EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE), 0)
        check(context != EGL_NO_CONTEXT) { eglError() }
        window = eglCreateWindowSurface(d, configs[0], output, intArrayOf(EGL_NONE), 0)
        check(window != EGL_NO_SURFACE && eglMakeCurrent(d, window, window, context)) { eglError() }
    }

    private fun eglError() = "EGL 错误 0x${eglGetError().toString(16)}"
}
