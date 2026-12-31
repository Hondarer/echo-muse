package jp.nuits.echomuse.ui

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Draws a video to a TextureView without its white or black background (see [WhiteKey]).
 * [onReady] receives the Surface for the player or decoder. Both callbacks run on the main thread.
 */
internal class KeyedVideo(
    private val output: SurfaceTexture,
    private val width: Int,
    private val height: Int,
    private val range: WhiteKey.Range,
    private val onReady: (Surface) -> Unit,
    private val onFailed: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("KeyedVideo").apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile private var released = false

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var input: SurfaceTexture? = null
    private var surface: Surface? = null
    private var videoTexture = 0
    private var maskTexture = 0
    private var gridBuffer = 0
    private lateinit var gridProgram: Program
    private lateinit var keyProgram: Program
    private val matrix = FloatArray(16)
    private val readback = ByteBuffer.allocateDirect(WhiteKey.GRID * WhiteKey.GRID * 4)
    private val colors = ByteArray(readback.capacity())
    private val cells = IntArray(WhiteKey.GRID * WhiteKey.GRID)
    private val fromBlack = IntArray(WhiteKey.GRID * WhiteKey.GRID)
    private var black = false
    private var seen = false
    private val search = WhiteKey.Search()
    private val mask = ByteBuffer.wrap(search.mask)
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        position(0)
    }

    init {
        handler.post { guarded(::start) }
    }

    /** Stop the player or decoder first. Returns after the output can be connected to another producer. */
    fun release() {
        if (released) return
        released = true
        handler.post {
            stop()
            thread.quit()
        }
        thread.join(1_000)
    }

    private fun guarded(action: () -> Unit) {
        if (released) return
        try {
            action()
        } catch (e: RuntimeException) {
            Log.e("KeyedVideo", "Cannot remove the avatar background", e)
            main.post { if (!released) onFailed() }
        }
    }

    private fun start() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        ), 0, configs, 0, 1, count, 0)
        check(count[0] > 0) { "eglChooseConfig" }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        window = EGL14.eglCreateWindowSurface(display, configs[0], output, intArrayOf(EGL14.EGL_NONE), 0)
        check(window != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface" }
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "eglMakeCurrent" }
        EGL14.eglSwapInterval(display, 0)

        gridProgram = Program(program(GRID_SHADER))
        keyProgram = Program(program(keyShader()))
        videoTexture = texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        maskTexture = texture(GLES20.GL_TEXTURE_2D)
        val gridTexture = texture(GLES20.GL_TEXTURE_2D)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, WhiteKey.GRID, WhiteKey.GRID, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        gridBuffer = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, gridBuffer)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, gridTexture, 0)
        check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) { "framebuffer" }

        val source = SurfaceTexture(videoTexture)
        source.setDefaultBufferSize(width, height)
        source.setOnFrameAvailableListener({ guarded(::draw) }, handler)
        input = source
        val target = Surface(source)
        surface = target
        main.post { if (!released) onReady(target) }
    }

    private fun draw() {
        val source = input ?: return
        source.updateTexImage()
        source.getTransformMatrix(matrix)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, gridBuffer)
        render(gridProgram, WhiteKey.GRID, WhiteKey.GRID)
        readback.clear()
        GLES20.glReadPixels(0, 0, WhiteKey.GRID, WhiteKey.GRID, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, readback)
        // One copy is much faster than a call for each byte.
        readback.get(colors)
        for (i in cells.indices) {
            cells[i] = colors[i * 4].toInt() and 255
            fromBlack[i] = colors[i * 4 + 1].toInt() and 255
        }
        val found = WhiteKey.isBlack(cells, fromBlack, range.limit)
        if (!seen) WhiteKey.report(found)
        seen = true
        black = found ?: black
        val used = if (black) WhiteKey.BLACK else range
        search.run(if (black) fromBlack else cells, used.limit)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexture)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, WhiteKey.GRID, WhiteKey.GRID, 0,
            GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, mask)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glUseProgram(keyProgram.id)
        GLES20.glUniform1f(keyProgram.black, if (black) 1f else 0f)
        GLES20.glUniform1f(keyProgram.noise, used.noise / 255f)
        GLES20.glUniform1f(keyProgram.limit, used.limit / 255f)
        GLES20.glUniform1f(keyProgram.solidFrom, used.solid / 255f)
        render(keyProgram, width, height)
        val error = GLES20.glGetError()
        check(error == GLES20.GL_NO_ERROR) { "OpenGL error $error" }
        check(EGL14.eglSwapBuffers(display, window)) { "eglSwapBuffers" }
    }

    /** Looks up the inputs once instead of for every frame. An input that the shader does not have is -1, which OpenGL ignores. */
    private class Program(val id: Int) {
        val video = GLES20.glGetUniformLocation(id, "video")
        val mask = GLES20.glGetUniformLocation(id, "mask")
        val pixel = GLES20.glGetUniformLocation(id, "pixel")
        val matrix = GLES20.glGetUniformLocation(id, "matrix")
        val black = GLES20.glGetUniformLocation(id, "black")
        val noise = GLES20.glGetUniformLocation(id, "noise")
        val limit = GLES20.glGetUniformLocation(id, "limit")
        val solidFrom = GLES20.glGetUniformLocation(id, "solidFrom")
        val corner = GLES20.glGetAttribLocation(id, "corner")
    }

    private fun render(program: Program, w: Int, h: Int) {
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(program.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexture)
        GLES20.glUniform1i(program.video, 0)
        GLES20.glUniform1i(program.mask, 1)
        GLES20.glUniform2f(program.pixel, 1f / w, 1f / h)
        GLES20.glUniformMatrix4fv(program.matrix, 1, false, matrix, 0)
        GLES20.glEnableVertexAttribArray(program.corner)
        GLES20.glVertexAttribPointer(program.corner, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun stop() {
        surface?.release()
        input?.release()
        if (display == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        // The display is shared with the Android UI renderer, so it is not terminated.
    }

    private fun texture(target: Int): Int {
        val id = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        GLES20.glBindTexture(target, id)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id
    }

    private fun program(fragment: String): Int {
        val id = GLES20.glCreateProgram()
        for ((type, code) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX_SHADER, GLES20.GL_FRAGMENT_SHADER to fragment)) {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, code)
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: ${GLES20.glGetShaderInfoLog(shader)}" }
            GLES20.glAttachShader(id, shader)
            GLES20.glDeleteShader(shader)
        }
        GLES20.glLinkProgram(id)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Program: ${GLES20.glGetProgramInfoLog(id)}" }
        return id
    }

    private companion object {
        const val VERTEX_SHADER = """
            attribute vec2 corner;
            varying vec2 at;
            void main() {
                at = corner * 0.5 + 0.5;
                gl_Position = vec4(corner, 0.0, 1.0);
            }
        """

        const val COMMON = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES video;
            uniform mat4 matrix;
            uniform vec2 pixel;
            varying vec2 at;
            vec3 color(vec2 p) {
                return texture2D(video, (matrix * vec4(clamp(p, 0.0, 1.0), 0.0, 1.0)).xy).rgb;
            }
        """

        /** The largest distance from white (red) and from black (green) in each grid cell. */
        val GRID_SHADER = COMMON.trim() + """
            void main() {
                vec2 far = vec2(0.0);
                for (int y = 0; y < 4; y++) {
                    for (int x = 0; x < 4; x++) {
                        vec3 c = color(at + (vec2(float(x), float(y)) - 1.5) * 0.25 * pixel);
                        far = max(far, vec2(1.0 - min(c.r, min(c.g, c.b)), max(c.r, max(c.g, c.b))));
                    }
                }
                gl_FragColor = vec4(far, 0.0, 1.0);
            }
        """

        private fun level(value: Int) = "($value.0 / 255.0)"

        /** The same calculation as WhiteKey.apply, with premultiplied output for TextureView. */
        fun keyShader() = COMMON.trim() + """
            uniform sampler2D mask;
            uniform float black;
            uniform float noise;
            uniform float limit;
            uniform float solidFrom;
            // On black, all calculations use the negative. There the background is white, too.
            vec3 seen(vec2 p) {
                vec3 c = color(p);
                return mix(c, 1.0 - c, black);
            }
            float ramp(float value, float from, float to) {
                return clamp((value - from) / (to - from), 0.0, 1.0);
            }
            vec4 key() {
                vec3 c = seen(at);
                float area = texture2D(mask, at).r;
                if (area == 0.0) {
                    return vec4(c, 1.0);
                }
                // Only the outline needs the samples below. Skipping the open background keeps the video smooth.
                if (area > 0.95) {
                    return vec4(0.0);
                }
                area = min(area * 255.0 / ${WhiteKey.EDGE}.0, 1.0);
                float near = 1.0;
                float far = 0.0;
                float solid = 0.0;
                float sum = 0.0;
                vec3 inside = vec3(0.0);
                float total = 0.0;
                for (int y = -2; y <= 2; y++) {
                    for (int x = -2; x <= 2; x++) {
                        vec2 offset = vec2(float(x), float(y));
                        vec3 other = seen(at + offset * pixel);
                        float d = 1.0 - min(other.r, min(other.g, other.b));
                        float weight = exp(-dot(offset, offset) * 0.5);
                        near = min(near, d);
                        far = max(far, d);
                        sum += weight;
                        solid += weight * ramp(d, noise, solidFrom);
                        float body = ramp(d, limit, ${level(WhiteKey.PALE)});
                        weight *= body * body + 0.0001;
                        inside += weight * other;
                        total += weight;
                    }
                }
                vec4 result = vec4(c, 1.0);
                if (near <= limit) {
                    float own = 1.0 - min(c.r, min(c.g, c.b));
                    float cut = smoothstep(${WhiteKey.CUT_FROM}, ${WhiteKey.CUT_TO}, solid / sum);
                    float blended = ramp(own, noise, max(far, ${level(WhiteKey.PALE)}));
                    vec4 pale = cut < 1.0 ? vec4(inside / total * cut, cut) : vec4(c, 1.0);
                    vec4 deep = vec4(max(c - (1.0 - blended), 0.0), blended);
                    result = mix(pale, deep, smoothstep(${level(WhiteKey.DARK_FROM)}, ${level(WhiteKey.DARK_TO)}, far));
                }
                return mix(vec4(c, 1.0), result, area);
            }
            void main() {
                vec4 result = key();
                gl_FragColor = vec4(mix(result.rgb, result.a - result.rgb, black), result.a);
            }
        """
    }
}
