package moe.ddlauncher

import android.content.res.AssetManager
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.opengl.GLES30.GL_R8
import android.opengl.GLES30.GL_RED
import android.opengl.GLES30.GL_RG
import android.opengl.GLES30.GL_RG8
import android.opengl.Matrix
import java.nio.ByteBuffer

/** 每个窗口只构建一次。各阶段按自己的输入纹理采样，最后一次写屏时才应用方向变换。 */
internal class FrameFilters(private val assets: AssetManager, private val plan: RenderPlan) {
    private class Texture(val id: Int, val type: Int, val w: Int, val h: Int)
    private class Target(val fbo: Int, val color: Texture)
    private class Pass(val program: Int, val output: Target?, val inputs: List<Texture>) {
        val matrix = glGetUniformLocation(program, "transform")
    }

    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val passes = mutableListOf<Pass>()
    private val source = texture(GL_TEXTURE_EXTERNAL_OES, plan.w, plan.h)
    val externalTexture get() = source.id

    init {
        // 只有 AA + 超分同时生效时才需要保存抗锯齿后的颜色。其余情况直接写窗口。
        val filtered = if (plan.intermediate) target() else null
        when (plan.aa) {
            AntiAliasing.OFF -> Unit
            AntiAliasing.FXAA_2, AntiAliasing.FXAA, AntiAliasing.FXAA_8 -> pass("fxaa", source, filtered)
            AntiAliasing.SMAA, AntiAliasing.SMAA_ULTRA -> {
                val edges = target(edges = true)
                val weights = target()
                pass("smaa-edges", source, edges)
                pass("smaa-weights", edges.color, weights,
                    "areaTex" to lookup("smaa-area.rg8", 160, 80, 2),
                    "searchTex" to lookup("smaa-search.r8", 64, 16, 1))
                pass("smaa-blend", source, filtered, "blendTex" to weights.color)
            }
        }
        var input = filtered?.color ?: source
        val steps = plan.upscaleSteps()
        steps.forEachIndexed { index, (w, h) ->
            val next = if (index == steps.lastIndex) null else target(w, h)
            pass(if (plan.sr == Upscaling.EASU) "easu" else "sgsr", input, next)
            if (next != null) input = next.color
        }
        check(passes.isNotEmpty() && glGetError() == GL_NO_ERROR) { "无法初始化画面增强" }
    }

    fun draw(transform: FloatArray) {
        for (index in passes.indices) {
            val pass = passes[index]
            val out = pass.output
            glBindFramebuffer(GL_FRAMEBUFFER, out?.fbo ?: 0)
            glViewport(0, 0, out?.color?.w ?: plan.outW, out?.color?.h ?: plan.outH)
            glUseProgram(pass.program)
            glUniformMatrix4fv(pass.matrix, 1, false, if (out == null) transform else identity, 0)
            for (unit in pass.inputs.indices) {
                val texture = pass.inputs[unit]
                glActiveTexture(GL_TEXTURE0 + unit)
                glBindTexture(texture.type, texture.id)
            }
            glDrawArrays(GL_TRIANGLES, 0, 3)
        }
        glActiveTexture(GL_TEXTURE0)
    }

    private fun texture(type: Int, w: Int, h: Int): Texture {
        val ids = IntArray(1)
        glGenTextures(1, ids, 0)
        glBindTexture(type, ids[0])
        glTexParameteri(type, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(type, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(type, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(type, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return Texture(ids[0], type, w, h)
    }

    private fun target(w: Int = plan.w, h: Int = plan.h, edges: Boolean = false): Target {
        val color = texture(GL_TEXTURE_2D, w, h)
        glTexImage2D(GL_TEXTURE_2D, 0, if (edges) GL_RG8 else GL_RGBA, w, h,
            0, if (edges) GL_RG else GL_RGBA, GL_UNSIGNED_BYTE, null)
        val ids = IntArray(1)
        glGenFramebuffers(1, ids, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, ids[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color.id, 0)
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "画面增强中间帧不可用 ${w}x$h" }
        return Target(ids[0], color)
    }

    /** 直接上传 SMAA 表，避免 Android 图片解码的色彩转换、预乘和尺寸缩放。 */
    private fun lookup(file: String, w: Int, h: Int, channels: Int): Texture {
        val bytes = assets.open("render/$file").use { it.readBytes() }
        check(bytes.size == w * h * channels) { "$file 尺寸不匹配" }
        val data = ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); rewind() }
        val result = texture(GL_TEXTURE_2D, w, h)
        glTexImage2D(GL_TEXTURE_2D, 0, if (channels == 2) GL_RG8 else GL_R8, w, h,
            0, if (channels == 2) GL_RG else GL_RED, GL_UNSIGNED_BYTE, data)
        return result
    }

    private fun pass(name: String, input: Texture, output: Target?, vararg extra: Pair<String, Texture>) {
        val program = glCreateProgram()
        val status = IntArray(1)
        fun attach(type: Int, code: String) {
            val shader = glCreateShader(type)
            glShaderSource(shader, code)
            glCompileShader(shader)
            glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
            check(status[0] == GL_TRUE) { "$name: ${glGetShaderInfoLog(shader)}" }
            glAttachShader(program, shader)
            glDeleteShader(shader)
        }
        fun read(file: String) = assets.open("render/$file").bufferedReader().use { it.readText() }
        attach(GL_VERTEX_SHADER, read("screen.vert"))
        val sampler = if (input.type == GL_TEXTURE_EXTERNAL_OES) {
            "#extension GL_OES_EGL_image_external_essl3 : require\nuniform highp samplerExternalOES frame;"
        } else "uniform highp sampler2D frame;"
        val preset = when {
            name == "fxaa" -> "#define FXAA_EDGE_TAPS ${plan.aa.edgeTaps}"
            plan.aa == AntiAliasing.SMAA_ULTRA -> "#define SMAA_PRESET_ULTRA"
            else -> ""
        }
        attach(GL_FRAGMENT_SHADER, "#version 300 es\n$sampler\n$preset\n" + read("$name.frag"))
        glLinkProgram(program)
        glGetProgramiv(program, GL_LINK_STATUS, status, 0)
        check(status[0] == GL_TRUE) { "$name: ${glGetProgramInfoLog(program)}" }
        glUseProgram(program)
        glUniform2f(glGetUniformLocation(program, "size"), input.w.toFloat(), input.h.toFloat())
        extra.forEachIndexed { i, (uniform, _) -> glUniform1i(glGetUniformLocation(program, uniform), i + 1) }
        passes += Pass(program, output, listOf(input) + extra.map { it.second })
    }
}
