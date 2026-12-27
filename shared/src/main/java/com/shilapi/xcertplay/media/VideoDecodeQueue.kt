package com.shilapi.xcertplay.media

import android.view.Surface
import com.shilapi.xcertplay.airplay.FirstFrameSubmission
import com.shilapi.xcertplay.airplay.VideoCodec
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import java.util.concurrent.TimeUnit

internal sealed interface VideoJob {
    data class Config(val codec: VideoCodec, val codecData: ByteArray) : VideoJob
    data class Frame(
        val nalus: ByteArray,
        val receivedNs: Long = System.nanoTime(),
        /** The iPhone's frame time and when the frame arrived (System.nanoTime), 0 when unknown. */
        val senderNanos: Long = 0L,
        val arrivalNanos: Long = 0L,
        val touchSentNs: Long = 0L,
        val firstSubmission: FirstFrameSubmission? = null,
    ) : VideoJob {
        fun isOverAge(nowNs: Long, maxAgeNs: Long): Boolean {
            val stale = nowNs - receivedNs > maxAgeNs
            MediaShadow.video?.check(21, if (stale) 1L else 0L, a = nowNs, b = receivedNs, c = maxAgeNs)
            return stale
        }
    }
    data class SurfaceChanged(val surface: Surface?) : VideoJob
    /** Stop rendering to a surface that is going away; completes [request] once the codec has let go. */
    data class DetachSurface(val request: SurfaceDetachRequest) : VideoJob
    /** Ask the iPhone for a keyframe, so a surface that just came back gets a picture without waiting for motion. */
    data object StreamChanged : VideoJob
    data object RefreshPicture : VideoJob
    /** Issue #315: legacy reverse strategy — release the codec and stop the input pump. */
    data object ReleaseForReverse : VideoJob
    /** Issue #315: legacy reverse strategy — cold-start the codec after the exit delay. */
    data object ResumeFromReverse : VideoJob
    data object Resync : VideoJob
    /** A frame was lost before it reached this queue, so the reference chain is broken (issue #288). */
    data object ReferenceLost : VideoJob
}

/** Do not resume dependent pictures after losing a reference frame. */
internal class VideoReferenceChain {
    var needsKeyFrame = true
        private set
    fun reset() { needsKeyFrame = true }
    /** A frame dropped upstream (e.g. the decrypt queue) breaks the chain just the same. */
    fun onReferenceLost() { needsKeyFrame = true }
    fun accepts(bytes: ByteArray, codec: VideoCodec): Boolean {
        // Only scan when the chain is broken, and never pass picture data to the observer.
        val needsKey = needsKeyFrame
        val randomAccess = needsKey && MediaCodecSupport.isRandomAccess(bytes, codec)
        val accepted = !needsKey || randomAccess
        MediaShadow.video?.check(
            22, if (accepted) 1L else 0L,
            flags = (if (needsKey) 1 else 0) or (if (randomAccess) 2 else 0),
        )
        return accepted
    }
    fun onQueued() { needsKeyFrame = false }
}

/** Limit latency and memory without ever dropping a reference frame silently. */
internal class VideoDecodeQueue(
    // Wi-Fi delivers frames in bursts after a radio gap. The decoder also checks frame age.
    private val maxFrames: Int = 60,
    private val maxBytes: Int = 8 * 1024 * 1024,
) {
    private val jobs = ArrayDeque<VideoJob>()
    private val lock = ReentrantLock()
    private val available = lock.newCondition()
    private var pendingFrames = 0
    private var pendingBytes = 0L

    fun offer(job: VideoJob): Unit = lock.withLock {
        if (job is VideoJob.Frame) {
            val overflow = pendingFrames >= maxFrames || pendingBytes + job.nalus.size > maxBytes
            val oversized = job.nalus.size > maxBytes
            MediaShadow.video?.check(
                20, when {
                    oversized -> 2L
                    overflow -> 1L
                    else -> 0L
                },
                flags = maxBytes, a = pendingFrames.toLong(), b = maxFrames.toLong(),
                c = pendingBytes, d = job.nalus.size.toLong(),
            )
            if (overflow) {
                discardFramesLocked()
                jobs.addLast(VideoJob.Resync)
                if (oversized) {
                    available.signal()
                    return
                }
            }
            pendingFrames++
            pendingBytes += job.nalus.size
        }
        jobs.addLast(job)
        available.signal()
    }

    fun discardFrames() = lock.withLock { discardFramesLocked() }

    private fun discardFramesLocked() {
        // Rotate through the original length once. Repeated interior ArrayDeque removals
        // shift other elements. Keep the exact relative order of control jobs.
        repeat(jobs.size) {
            val item = jobs.removeFirst()
            if (item !is VideoJob.Frame && item !== VideoJob.Resync) jobs.addLast(item)
        }
        pendingFrames = 0
        pendingBytes = 0L
    }

    fun poll(timeoutMillis: Long): VideoJob? = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (jobs.isEmpty()) {
            if (left <= 0) return null
            left = available.awaitNanos(left)
        }
        val job = jobs.removeFirst()
        if (job is VideoJob.Frame) {
            pendingFrames--
            pendingBytes -= job.nalus.size
        }
        job
    }

    fun drain(): List<VideoJob> = lock.withLock {
        val result = jobs.toList()
        jobs.clear()
        pendingFrames = 0
        pendingBytes = 0L
        result
    }
}

/** Drain output while waiting for input: full output buffers can otherwise starve input forever. */
internal object VideoInputPump {
    fun acquire(
        running: () -> Boolean,
        drain: () -> Unit,
        dequeue: () -> Int,
        nanoTime: () -> Long = System::nanoTime,
        timeoutNs: Long = TimeUnit.MILLISECONDS.toNanos(500),
    ): Int = acquire(running, drain, dequeue, nanoTime, timeoutNs) { attempt ->
        if (attempt > 0) {
            try {
                Thread.sleep(1)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    fun acquire(
        running: () -> Boolean,
        drain: () -> Unit,
        dequeue: () -> Int,
        nanoTime: () -> Long,
        timeoutNs: Long,
        backoff: (attempt: Int) -> Unit,
    ): Int {
        val start = nanoTime()
        var attempt = 0
        while (running()) {
            drain()
            val index = dequeue()
            if (index >= 0) return index
            if (nanoTime() - start >= timeoutNs) break
            backoff(attempt++)
        }
        return -1
    }
}
