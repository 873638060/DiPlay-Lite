package com.shilapi.xcertplay

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14 as EGL
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20 as GL
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.media.VideoOutputSnapshot
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Renders an external decoder texture, with optional scaling and motion-compensated midpoints. */
internal class CarPlayScaleRenderer(
    context: Context,
    private val output: Surface,
    private val mode: CarPlayVideoScaling,
    private val frameGeneration: Boolean,
    onReady: (Surface, String) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private val resources = context.resources
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("diplay-video-scale", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val worker = Handler(thread.looper)
    private val closed = AtomicBoolean()
    private val released = CountDownLatch(1)
    private val queued = AtomicBoolean()
    private val pendingFrames = AtomicInteger()
    private var failed = false
    private var display = EGL.EGL_NO_DISPLAY
    private var displayInitialized = false
    private var eglContext = EGL.EGL_NO_CONTEXT
    private var window = EGL.EGL_NO_SURFACE
    private var contextCurrent = false
    private var texture: SurfaceTexture? = null
    private var input: Surface? = null
    private var videoTexture = 0
    private val adaptive = AirPlayPersistence.isMt3561()
    @Suppress("DEPRECATION")
    private val refreshHz = if (adaptive) runCatching {
        (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.refreshRate
    }.getOrDefault(0f) else 0f
    private val budget = OriginalFrameBudget(frameGeneration, mode != CarPlayVideoScaling.OFF)
    private val updateTimes = StageTimings()
    private val swapTimes = StageTimings()
    private var blockedSwaps = 0
    private var lateOriginals = 0
    private var lastDecoder: VideoOutputSnapshot? = null
    private var lastOriginals = 0L
    private var lastDragCount = 0L
    private var windowSummary = ""
    private var linearPass: ProgramHandles? = null
    private var firstPass: ProgramHandles? = null
    private var secondPass: ProgramHandles? = null
    private var nativeRcasPass: ProgramHandles? = null
    private var frameBuffer = 0
    private var intermediate = 0
    private var intermediateWidth = 0
    private var intermediateHeight = 0
    private var interpolator: CarPlayFrameInterpolator? = null
    private var previousSourceNs = 0L
    private var previousArrivalNs = 0L
    private var previousSourceSize = 0 to 0
    private var pendingOriginal: Runnable? = null
    private var pendingOriginalAtMs = 0L
    private var deferredLatch: Runnable? = null
    private var previousFrameCaptured = false
    @Volatile private var lastDragMs = -1L
    private val outputDimension = IntArray(1)
    private val transform = FloatArray(16)
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
        position(0)
    }
    @Volatile private var sourceSize = 0 to 0
    @Volatile var lastPresentedAtMs = 0L
        private set
    private val presentationEpochNs = System.nanoTime()
    private val presentationLock = Any()
    private var presentedFrames = 0L
    private var originalFrameSamples = 0L
    private var originalFrameDelayNs = 0L
    private var latchedFrames = 0L
    private var deferredRenders = 0L
    private var coalescedNotifications = 0L
    private var timestampSkips = 0L
    private var arrivalSkips = 0L
    private var deadlineSkips = 0L
    private var dragOriginals = 0L
    private var maxSwapDurationNs = 0L

    fun outputSnapshot(width: Int, height: Int): VideoOutputSnapshot = synchronized(presentationLock) {
        VideoOutputSnapshot(width, height, presentedFrames, presentationEpochNs, System.nanoTime(),
            originalFrameSamples, originalFrameDelayNs)
    }

    fun route(): String {
        val level = budget.mode
        if ((adaptive && prioritizingOriginal()) || level == OriginalFrameBudget.Mode.LINEAR) return "GL Linear"
        val scaling = if (mode == CarPlayVideoScaling.OFF) "Linear" else mode.name
        return "GL $scaling" + if (frameGeneration && level == OriginalFrameBudget.Mode.FULL) " + 2×" else ""
    }

    fun sampleLoad(nowMs: Long, decoder: VideoOutputSnapshot?, active: Boolean, log: Boolean) {
        if (!adaptive && !log) return
        synchronized(presentationLock) {
            val previous = lastDecoder
            val valid = active && previous != null && decoder != null &&
                previous.formatEpochNanos == decoder.formatEpochNanos &&
                decoder.sampledAtNanos - previous.sampledAtNanos in 1_000_000_000L..3_500_000_000L
            val decoded = if (valid) decoder!!.submittedFrames - previous!!.submittedFrames else 0L
            val originals = originalFrameSamples - lastOriginals
            val before = budget.mode
            if (adaptive) budget.sample(nowMs, valid, decoded, originals, dragOriginals - lastDragCount, lateOriginals, blockedSwaps)
            val update = updateTimes.summaryAndReset()
            val swap = swapTimes.summaryAndReset()
            windowSummary = "active=$valid decoderWin=$decoded originalWin=$originals late33Win=$lateOriginals " +
                "updateUsP50P95=$update swapUsP50P95=$swap mode=$before nextMode=${budget.mode} blockedSwaps=$blockedSwaps"
            blockedSwaps = 0
            lastDecoder = if (active) decoder else null
            lastOriginals = originalFrameSamples
            lastDragCount = dragOriginals
            lateOriginals = 0
        }
    }

    fun frameGenerationSummary(): String? = synchronized(presentationLock) {
        if (latchedFrames == 0L) null else "rendererSinceMonoMs=${presentationEpochNs / 1_000_000} " +
            "latchedTotal=$latchedFrames originalTotal=$originalFrameSamples " +
            "generatedTotal=${presentedFrames - originalFrameSamples} deferredTotal=$deferredRenders " +
            "coalescedNotificationsTotal=$coalescedNotifications " +
            "sourceGapSkipsTotal=$timestampSkips arrivalGapSkipsTotal=$arrivalSkips " +
            "deadlineSkipsTotal=$deadlineSkips dragOriginalTotal=$dragOriginals swapMaxUs=${maxSwapDurationNs / 1000} $windowSummary"
    }

    init {
        worker.post {
            guarded {
                val rendererInfo = initialize() ?: return@guarded
                val surface = checkNotNull(input)
                main.post { if (!closed.get()) onReady(surface, rendererInfo) }
            }
        }
    }

    fun sourceSize(width: Int, height: Int) {
        if (sourceSize.first != width || sourceSize.second != height) sourceSize = width to height
    }

    fun noteDrag() {
        if ((!frameGeneration && !adaptive) || closed.get()) return
        val now = SystemClock.uptimeMillis()
        val wasPrioritizing = CarPlayFrameGeneration.prioritizeOriginal(lastDragMs, now)
        lastDragMs = now
        if (frameGeneration && !wasPrioritizing) worker.post {
            pendingOriginal?.let { original ->
                worker.removeCallbacks(original)
                original.run()
            }
            deferredLatch?.let { latch ->
                worker.removeCallbacks(latch)
                latch.run()
            }
        }
    }

    private fun prioritizingOriginal() =
        CarPlayFrameGeneration.prioritizeOriginal(lastDragMs, SystemClock.uptimeMillis())

    fun closeAndAwait(timeoutMs: Long): Boolean {
        if (closed.compareAndSet(false, true)) {
            worker.removeCallbacksAndMessages(null)
            worker.post {
                try {
                    releaseSafely("decoder surface") { input?.release() }
                    releaseSafely("decoder texture") { texture?.release() }
                    if (contextCurrent) {
                        releaseSafely("eglMakeCurrent") {
                            checkEgl(EGL.eglMakeCurrent(display, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE,
                                EGL.EGL_NO_CONTEXT), "eglMakeCurrent")
                        }
                    }
                    if (window != EGL.EGL_NO_SURFACE) releaseSafely("eglDestroySurface") {
                        checkEgl(EGL.eglDestroySurface(display, window), "eglDestroySurface")
                    }
                    if (eglContext != EGL.EGL_NO_CONTEXT) releaseSafely("eglDestroyContext") {
                        checkEgl(EGL.eglDestroyContext(display, eglContext), "eglDestroyContext")
                    }
                    if (displayInitialized) releaseSafely("eglTerminate") {
                        // Balance this renderer's own display reference, including partial startup.
                        checkEgl(EGL.eglTerminate(display), "eglTerminate")
                    }
                } finally {
                    releaseSafely("eglReleaseThread") {
                        checkEgl(EGL.eglReleaseThread(), "eglReleaseThread")
                    }
                    thread.quitSafely()
                    released.countDown()
                }
            }
        }
        return try {
            released.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private inline fun releaseSafely(resource: String, release: () -> Unit) {
        try {
            release()
        } catch (failure: Exception) {
            Log.w("DiPlayVideoScale", "Could not release $resource", failure)
        }
    }

    private fun guarded(block: () -> Unit) {
        if (closed.get() || failed) return
        try {
            block()
        } catch (failure: Exception) {
            failed = true
            main.post { if (!closed.get()) onFailure("${failure.javaClass.simpleName}: ${failure.message.orEmpty()}") }
        }
    }

    private fun checkEgl(success: Boolean, operation: String) {
        check(success) { "$operation failed (EGL 0x${EGL.eglGetError().toString(16)})" }
    }

    private fun initialize(): String? {
        display = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
        checkEgl(display != EGL.EGL_NO_DISPLAY, "eglGetDisplay")
        // Android 6 validates both version arrays in EGL14's JNI wrapper.
        val major = IntArray(1)
        val minor = IntArray(1)
        checkEgl(EGL.eglInitialize(display, major, 0, minor, 0), "eglInitialize")
        displayInitialized = true
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        val attributes = intArrayOf(
            EGL.EGL_RENDERABLE_TYPE, EGL.EGL_OPENGL_ES2_BIT, EGL.EGL_SURFACE_TYPE, EGL.EGL_WINDOW_BIT,
            EGL.EGL_RED_SIZE, 8, EGL.EGL_GREEN_SIZE, 8, EGL.EGL_BLUE_SIZE, 8, EGL.EGL_NONE,
        )
        checkEgl(EGL.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0), "eglChooseConfig")
        val config = checkNotNull(configs[0]) { "No compatible OpenGL ES surface configuration" }
        eglContext = EGL.eglCreateContext(display, config, EGL.EGL_NO_CONTEXT,
            intArrayOf(EGL.EGL_CONTEXT_CLIENT_VERSION, 2, EGL.EGL_NONE), 0)
        checkEgl(eglContext != EGL.EGL_NO_CONTEXT, "eglCreateContext")
        if (closed.get()) return null
        window = EGL.eglCreateWindowSurface(display, config, output, intArrayOf(EGL.EGL_NONE), 0)
        checkEgl(window != EGL.EGL_NO_SURFACE, "eglCreateWindowSurface")
        if (closed.get()) return null
        checkEgl(EGL.eglMakeCurrent(display, window, window, eglContext), "eglMakeCurrent")
        contextCurrent = true
        val rendererInfo = "egl=${major[0]}.${minor[0]} glRenderer=${GL.glGetString(GL.GL_RENDERER)}"
        videoTexture = makeTexture(GL_TEXTURE_EXTERNAL_OES)
        val source = when (mode) {
            CarPlayVideoScaling.FSR -> shaderText(R.raw.lite8_easu)
            CarPlayVideoScaling.CAS -> shaderText(R.raw.lite8_cas)
            CarPlayVideoScaling.SGSR -> shaderText(R.raw.lite8_sgsr)
            else -> "vec3 scalePixel(vec2 uv) { return sampleVideo(uv); }"
        }
        firstPass = ProgramHandles(program(source, external = true))
        if (adaptive) {
            linearPass = if (mode == CarPlayVideoScaling.OFF || mode == CarPlayVideoScaling.BILINEAR) firstPass else
                ProgramHandles(program("vec3 scalePixel(vec2 uv) { return sampleVideo(uv); }", external = true))
        }
        if (mode == CarPlayVideoScaling.FSR) {
            val rcasSource = shaderText(R.raw.lite8_rcas)
            secondPass = ProgramHandles(program(rcasSource, external = false))
            nativeRcasPass = ProgramHandles(program(rcasSource, external = true))
        }
        if (frameGeneration) {
            GL.glDisable(GL.GL_DITHER)
            interpolator = CarPlayFrameInterpolator(
                linkProgram(shaderText(R.raw.frame_motion)),
                linkProgram(shaderText(R.raw.frame_midpoint)),
                program("vec3 scalePixel(vec2 uv) { return sampleVideo(uv); }", external = false),
                quad,
            )
        }
        texture = SurfaceTexture(videoTexture).also { frameTexture ->
            frameTexture.setOnFrameAvailableListener({
                val pending = pendingFrames.incrementAndGet()
                if (!closed.get() && queued.compareAndSet(false, true)) {
                    val next = Runnable {
                        deferredLatch = null
                        queued.set(false)
                        guarded { render(frameTexture) }
                    }
                    if (pendingOriginal == null) {
                        worker.post(next)
                    } else {
                        // The original is already queued at this time and runs first. Keep just
                        // one pending latch so a burst cannot build a presentation backlog.
                        synchronized(presentationLock) { deferredRenders++ }
                        deferredLatch = next
                        worker.postAtTime(next, pendingOriginalAtMs)
                    }
                } else if (!closed.get() && frameGeneration && pending > 1) {
                    synchronized(presentationLock) { coalescedNotifications++ }
                }
            }, worker)
            input = Surface(frameTexture)
        }
        return rendererInfo
    }

    private fun shaderText(id: Int): String =
        resources.openRawResource(id).bufferedReader().use { it.readText() }

    private fun render(video: SurfaceTexture) {
        val receivedAtNs = System.nanoTime()
        val toDrain = pendingFrames.getAndSet(0).coerceIn(1, 8)
        repeat(toDrain) { video.updateTexImage() }
        val updatedNs = System.nanoTime()
        synchronized(presentationLock) { updateTimes.add(updatedNs - receivedAtNs) }
        video.getTransformMatrix(transform)
        checkEgl(EGL.eglQuerySurface(display, window, EGL.EGL_WIDTH, outputDimension, 0), "eglQuerySurface(width)")
        val width = outputDimension[0]
        checkEgl(EGL.eglQuerySurface(display, window, EGL.EGL_HEIGHT, outputDimension, 0), "eglQuerySurface(height)")
        val height = outputDimension[0]
        if (width <= 0 || height <= 0) return
        val declared = sourceSize
        val dimensions = if (declared.first > 0 && declared.second > 0) declared else (width to height)
        val (sourceWidth, sourceHeight) = dimensions
        val sourceNs = video.timestamp
        if ((adaptive || frameGeneration) && dimensions == previousSourceSize &&
            sourceNs > 0L && sourceNs == previousSourceNs) return
        val drag = adaptive && prioritizingOriginal()
        val level = budget.mode
        synchronized(presentationLock) {
            latchedFrames++
            if (drag) dragOriginals++
        }
        // Bypass both FSR passes and the motion capture before allocating or binding any FBO.
        if (drag || level == OriginalFrameBudget.Mode.LINEAR) {
            previousFrameCaptured = false
            previousSourceSize = dimensions
            previousSourceNs = sourceNs
            previousArrivalNs = receivedAtNs
            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0)
            GL.glViewport(0, 0, width, height)
            draw(checkNotNull(linearPass), GL_TEXTURE_EXTERNAL_OES, videoTexture, sourceWidth, sourceHeight)
            present(receivedAtNs)
            return
        }
        val twoPassFsr = secondPass != null && (sourceWidth != width || sourceHeight != height)
        if (twoPassFsr) {
            prepareIntermediate(width, height)
            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, frameBuffer)
            GL.glViewport(0, 0, width, height)
            draw(checkNotNull(firstPass), GL_TEXTURE_EXTERNAL_OES, videoTexture, sourceWidth, sourceHeight)
        }
        val generator = interpolator
        if (generator != null && level == OriginalFrameBudget.Mode.FULL) {
            renderGenerated(generator, sourceNs, width, height, dimensions, twoPassFsr, receivedAtNs)
        } else {
            previousFrameCaptured = false
            previousSourceSize = dimensions
            previousSourceNs = sourceNs
            previousArrivalNs = receivedAtNs
            drawSourceToWindow(width, height, dimensions, twoPassFsr)
            present(receivedAtNs)
        }
    }

    private fun drawSourceToWindow(width: Int, height: Int, source: Pair<Int, Int>, twoPassFsr: Boolean) {
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, 0)
        GL.glViewport(0, 0, width, height)
        drawSource(source.first, source.second, width, height, twoPassFsr)
    }

    private fun drawSource(
        sourceWidth: Int,
        sourceHeight: Int,
        renderWidth: Int,
        renderHeight: Int,
        twoPassFsr: Boolean,
    ) {
        val rcas = secondPass
        val nativeRcas = nativeRcasPass
        when {
            twoPassFsr && rcas != null -> draw(rcas, GL.GL_TEXTURE_2D, intermediate, renderWidth, renderHeight)
            !twoPassFsr && nativeRcas != null -> draw(nativeRcas, GL_TEXTURE_EXTERNAL_OES, videoTexture, sourceWidth, sourceHeight)
            else -> draw(checkNotNull(firstPass), GL_TEXTURE_EXTERNAL_OES, videoTexture, sourceWidth, sourceHeight)
        }
    }

    private fun renderGenerated(
        generator: CarPlayFrameInterpolator,
        sourceNs: Long,
        width: Int,
        height: Int,
        sourceDimensions: Pair<Int, Int>,
        twoPassFsr: Boolean,
        receivedAtNs: Long,
    ) {
        val sourceChanged = sourceDimensions != previousSourceSize
        val (sourceWidth, sourceHeight) = sourceDimensions
        val sourceGap = if (sourceNs > 0L && previousSourceNs > 0L) sourceNs - previousSourceNs else 0L
        val delay = CarPlayFrameGeneration.delayNanos(sourceGap, receivedAtNs - previousArrivalNs)
        previousSourceNs = sourceNs
        previousArrivalNs = receivedAtNs
        previousSourceSize = sourceDimensions
        val touched = prioritizingOriginal()
        // With no spare display slot, avoid paying for motion capture and a second swap.
        if (touched || (adaptive && CarPlayFrameGeneration.noSpareRefresh(sourceGap, refreshHz))) {
            previousFrameCaptured = false
            if (touched) synchronized(presentationLock) { dragOriginals++ }
            drawSourceToWindow(width, height, sourceDimensions, twoPassFsr)
            present(receivedAtNs)
            return
        }
        val hadPreviousCapture = previousFrameCaptured
        val renderWidth = if (mode == CarPlayVideoScaling.OFF) sourceWidth else width
        val renderHeight = if (mode == CarPlayVideoScaling.OFF) sourceHeight else height
        val resized = generator.capture(renderWidth, renderHeight) {
            drawSource(sourceWidth, sourceHeight, renderWidth, renderHeight, twoPassFsr)
        }
        previousFrameCaptured = true
        if (hadPreviousCapture && !sourceChanged && !resized && delay == null) {
            synchronized(presentationLock) {
                if (CarPlayFrameGeneration.hasContinuousSource(sourceGap)) arrivalSkips++ else timestampSkips++
            }
        }
        if (!hadPreviousCapture || sourceChanged || resized || delay == null) {
            generator.drawOriginal(width, height)
            present(receivedAtNs)
            return
        }

        val originalAt = receivedAtNs + delay
        if (!prioritizingOriginal() && System.nanoTime() < originalAt) {
            generator.drawMidpoint(width, height)
            if (!prioritizingOriginal() && System.nanoTime() < originalAt) {
                present()
                scheduleOriginal(originalAt, receivedAtNs) { generator.drawOriginal(width, height) }
                return
            }
        }
        synchronized(presentationLock) { deadlineSkips++ }
        generator.drawOriginal(width, height)
        present(receivedAtNs)
    }

    private fun scheduleOriginal(originalAt: Long, receivedAtNs: Long, draw: () -> Unit) {
        val remainingNs = originalAt - System.nanoTime()
        if (remainingNs <= 0 || prioritizingOriginal()) {
            draw()
            present(receivedAtNs)
            return
        }
        val originalDueMs = SystemClock.uptimeMillis() + (remainingNs + 999_999) / 1_000_000
        pendingOriginalAtMs = originalDueMs
        val original = Runnable {
            pendingOriginal = null
            guarded {
                draw()
                present(receivedAtNs)
            }
        }
        pendingOriginal = original
        worker.postAtTime(original, originalDueMs)
    }

    private fun present(originalReceivedAtNs: Long? = null) {
        val error = GL.glGetError()
        check(error == GL.GL_NO_ERROR) { "OpenGL ES draw failed (0x${error.toString(16)})" }
        if (closed.get()) return
        val swapStartedNs = System.nanoTime()
        checkEgl(EGL.eglSwapBuffers(display, window), "eglSwapBuffers")
        val submittedAtNs = System.nanoTime()
        synchronized(presentationLock) {
            swapTimes.add(submittedAtNs - swapStartedNs)
            if (submittedAtNs - swapStartedNs >= 50_000_000L) blockedSwaps++
            presentedFrames++
            maxSwapDurationNs = maxOf(maxSwapDurationNs, submittedAtNs - swapStartedNs)
            if (originalReceivedAtNs != null) {
                if (submittedAtNs - originalReceivedAtNs > 33_333_333L) lateOriginals++
                originalFrameSamples++
                originalFrameDelayNs += submittedAtNs - originalReceivedAtNs
            }
        }
        lastPresentedAtMs = SystemClock.elapsedRealtime()
    }

    private fun makeTexture(target: Int): Int {
        val ids = IntArray(1)
        GL.glGenTextures(1, ids, 0)
        GL.glBindTexture(target, ids[0])
        GL.glTexParameteri(target, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(target, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(target, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
        GL.glTexParameteri(target, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun prepareIntermediate(width: Int, height: Int) {
        if (intermediateWidth == width && intermediateHeight == height) return
        if (intermediate == 0) {
            val ids = IntArray(1)
            GL.glGenFramebuffers(1, ids, 0)
            frameBuffer = ids[0]
            intermediate = makeTexture(GL.GL_TEXTURE_2D)
        }
        GL.glBindTexture(GL.GL_TEXTURE_2D, intermediate)
        GL.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA, width, height, 0, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, null)
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, frameBuffer)
        GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, intermediate, 0)
        check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE) {
            "FSR intermediate texture unavailable"
        }
        intermediateWidth = width
        intermediateHeight = height
    }

    private class ProgramHandles(val id: Int) {
        val image = GL.glGetUniformLocation(id, "image")
        val sourceSize = GL.glGetUniformLocation(id, "sourceSize")
        val invSourceSize = GL.glGetUniformLocation(id, "invSourceSize")
        val transform = GL.glGetUniformLocation(id, "transform")
        val point = GL.glGetAttribLocation(id, "point")
    }

    private fun draw(program: ProgramHandles, target: Int, id: Int, width: Int, height: Int) {
        GL.glUseProgram(program.id)
        GL.glActiveTexture(GL.GL_TEXTURE0)
        GL.glBindTexture(target, id)
        if (program.image >= 0) GL.glUniform1i(program.image, 0)
        if (program.sourceSize >= 0) GL.glUniform2f(program.sourceSize, width.toFloat(), height.toFloat())
        if (program.invSourceSize >= 0) GL.glUniform2f(program.invSourceSize, 1f / width, 1f / height)
        if (program.transform >= 0) GL.glUniformMatrix4fv(program.transform, 1, false, transform, 0)
        GL.glEnableVertexAttribArray(program.point)
        GL.glVertexAttribPointer(program.point, 2, GL.GL_FLOAT, false, 0, quad)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GL.glCreateShader(type)
        GL.glShaderSource(shader, source)
        GL.glCompileShader(shader)
        val status = IntArray(1)
        GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { "Scaling shader: ${GL.glGetShaderInfoLog(shader).take(200)}" }
        return shader
    }

    private fun program(filter: String, external: Boolean): Int {
        val fragment = (if (external) "#extension GL_OES_EGL_image_external : require\n" else "") + """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 position;
            uniform ${if (external) "samplerExternalOES" else "sampler2D"} image;
            uniform vec2 sourceSize;
            uniform vec2 invSourceSize;
            uniform mat4 transform;
            vec3 sampleVideo(vec2 uv) {
                return texture2D(image, ${if (external) "transform[0].xy * uv.x + transform[1].xy * uv.y + transform[3].xy" else "uv"}).rgb;
            }
            vec3 loadPixel(vec2 pixel) {
                return sampleVideo((clamp(pixel, vec2(0.0), sourceSize - 1.0) + 0.5) * invSourceSize);
            }
            $filter
            void main() { gl_FragColor = vec4(scalePixel(position), 1.0); }
        """.trimIndent()
        return linkProgram(fragment)
    }

    private fun linkProgram(fragment: String): Int {
        val vertex = compile(GL.GL_VERTEX_SHADER, """
            attribute vec2 point;
            varying vec2 position;
            void main() { position = point; gl_Position = vec4(point * 2.0 - 1.0, 0.0, 1.0); }
        """.trimIndent())
        val pixel = compile(GL.GL_FRAGMENT_SHADER, fragment)
        val program = GL.glCreateProgram()
        GL.glAttachShader(program, vertex)
        GL.glAttachShader(program, pixel)
        GL.glLinkProgram(program)
        GL.glDeleteShader(vertex)
        GL.glDeleteShader(pixel)
        val status = IntArray(1)
        GL.glGetProgramiv(program, GL.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "Scaling program: ${GL.glGetProgramInfoLog(program).take(200)}" }
        return program
    }
}
