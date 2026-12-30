package com.moqiu.monex.pulse.recording

import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.os.Handler
import android.os.Looper
import android.view.Surface
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** A decoder and an encoder may require different gralloc formats. Draw one external
 * texture at a time on the trim worker, without reading back pixels or queuing bitmaps. */
internal class TrimSurface : Closeable {
    private val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
    private var context = EGL_NO_CONTEXT
    private var window = EGL_NO_SURFACE
    private var program = 0
    private val frame = Semaphore(0)
    private val matrix = FloatArray(16)
    private var transform = -1
    private var source: SurfaceTexture? = null
    private var surface: Surface? = null
    private val vertices = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    fun connect(destination: Surface, width: Int, height: Int): Surface {
        check(display != EGL_NO_DISPLAY && eglInitialize(display, null, 0, null, 0))
        val attrs = intArrayOf(EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            0x3142 /* EGL_RECORDABLE_ANDROID */, 1, EGL_NONE)
        val configs = arrayOfNulls<EGLConfig>(1)
        check(eglChooseConfig(display, attrs, 0, configs, 0, 1, IntArray(1), 0))
        val config = checkNotNull(configs[0])
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE), 0)
        check(context != EGL_NO_CONTEXT)
        window = eglCreateWindowSurface(display, config, destination, intArrayOf(EGL_NONE), 0)
        check(window != EGL_NO_SURFACE && eglMakeCurrent(display, window, window, context))
        glViewport(0, 0, width, height)
        program = glCreateProgram()
        attach(GL_VERTEX_SHADER, """
            attribute vec2 pos;
            uniform mat4 transform;
            varying vec2 uv;
            void main() {
                gl_Position = vec4(pos, 0., 1.);
                uv = (transform * vec4((pos + 1.) * .5, 0., 1.)).xy;
            }
        """.trimIndent())
        attach(GL_FRAGMENT_SHADER, """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 uv;
            uniform samplerExternalOES src;
            void main() { gl_FragColor = texture2D(src, uv); }
        """.trimIndent())
        glLinkProgram(program)
        val result = IntArray(1)
        glGetProgramiv(program, GL_LINK_STATUS, result, 0)
        check(result[0] == GL_TRUE) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        transform = glGetUniformLocation(program, "transform")
        val attr = glGetAttribLocation(program, "pos")
        glEnableVertexAttribArray(attr)
        glVertexAttribPointer(attr, 2, GL_FLOAT, false, 0, vertices)
        glGenTextures(1, result, 0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, result[0])
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        check(glGetError() == GL_NO_ERROR)
        val texture = SurfaceTexture(result[0])
        source = texture
        texture.setDefaultBufferSize(width, height)
        texture.setOnFrameAvailableListener({ frame.release() }, Handler(Looper.getMainLooper()))
        return Surface(texture).also { surface = it }
    }

    private fun attach(type: Int, code: String) {
        val shader = glCreateShader(type)
        glShaderSource(shader, code)
        glCompileShader(shader)
        val result = IntArray(1)
        glGetShaderiv(shader, GL_COMPILE_STATUS, result, 0)
        check(result[0] == GL_TRUE) { glGetShaderInfoLog(shader) }
        glAttachShader(program, shader)
        glDeleteShader(shader)
    }

    fun draw(ptsUs: Long, job: Job) {
        var retries = 50
        while (!frame.tryAcquire(100, TimeUnit.MILLISECONDS)) {
            job.ensureActive()
            check(--retries > 0) { "Decoder surface timeout" }
        }
        val texture = checkNotNull(source)
        texture.updateTexImage()
        texture.getTransformMatrix(matrix)
        glUniformMatrix4fv(transform, 1, false, matrix, 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        check(glGetError() == GL_NO_ERROR)
        check(EGLExt.eglPresentationTimeANDROID(display, window, ptsUs * 1000L))
        check(eglSwapBuffers(display, window))
    }

    override fun close() {
        surface?.release()
        source?.release()
        if (display == EGL_NO_DISPLAY) return
        if (program != 0) glDeleteProgram(program)
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
        if (window != EGL_NO_SURFACE) eglDestroySurface(display, window)
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
        eglReleaseThread()
        eglTerminate(display)
    }
}
