package com.shilapi.xcertplay.media

import java.util.concurrent.atomic.AtomicLong

/** Diagnostics only. A late/missing render callback must never drive recovery. */
internal class VideoSmoothnessTrace(
    private val stream: Int,
    private val report: (String) -> Unit,
    private val compareDisplayPaths: Boolean = false,
) {
    private val trace = ids.incrementAndGet()
    private var generation = 0L
    private var visible = false
    private var callbackSupported = false
    private var windowStart = 0L
    private var lastSubmit = 0L
    private var lastRender = 0L
    private val pts = LongArray(256)
    private val submitted = LongArray(256)
    private val textureSubmitted = LongArray(256)
    private var slot = 0
    private var callbacks = 0
    private var unmatched = 0
    private var noPts = 0
    private var beforeSubmit = 0
    private var beforeRender = 0
    private var ptsEchoes = 0
    private var generationStart = 0L
    private var overwritten = 0
    private var heldOutputs = 0
    private var clockSample: String? = null
    private var clockSampleLogged = false
    private var textureMatches = 0
    private var textureMisses = 0
    private var lastTextureTimestamp = 0L
    private var lastTextureLatch = 0L
    private var textureSamplePts = 0L
    private var textureSampleSubmit = 0L
    private val submitPoints = FramePoints()
    private val latchPoints = FramePoints()

    private class FramePoints {
        private val data = StringBuilder()
        private var lastNs = 0L

        fun add(observedNs: Long, surfaceTimestampNs: Long, submittedNs: Long) {
            if (lastNs > 0 && observedNs - lastNs < 250_000_000L) return
            if (data.isNotEmpty()) data.append(',')
            data.append(surfaceTimestampNs).append(':').append(submittedNs).append(':').append(observedNs)
            lastNs = observedNs
        }

        fun take(prefix: String, stage: String): String? =
            if (data.isEmpty()) null else "$prefix stage=$stage values=$data".also { data.setLength(0) }

        fun clear() {
            data.setLength(0)
            lastNs = 0
        }
    }
    private val stages = linkedMapOf(
        "preDecode" to CadenceWindow(), "decodeQueue" to CadenceWindow(),
        "inputWait" to CadenceWindow(), "inputSubmit" to CadenceWindow(),
        "codecResidence" to CadenceWindow(), "submitGap" to CadenceWindow(),
        "renderGap" to CadenceWindow(), "surfaceDelay" to CadenceWindow(),
        "callbackDelay" to CadenceWindow(), "submitToCodecCallback" to CadenceWindow(),
        "textureLatchDelay" to CadenceWindow(), "textureLatchGap" to CadenceWindow(),
    )

    @Synchronized fun surface(active: Boolean, nowNs: Long): Long {
        generation++
        generationStart = nowNs
        visible = active
        callbackSupported = false
        windowStart = nowNs
        lastSubmit = 0; lastRender = 0; slot = 0
        noPts = 0; beforeSubmit = 0; beforeRender = 0; ptsEchoes = 0
        callbacks = 0; unmatched = 0; overwritten = 0; heldOutputs = 0
        textureMatches = 0; textureMisses = 0
        lastTextureTimestamp = 0; lastTextureLatch = 0
        clockSample = null
        clockSampleLogged = false
        submitted.fill(0)
        textureSubmitted.fill(0)
        submitPoints.clear()
        latchPoints.clear()
        stages.values.forEach { it.clear() }
        return generation
    }
    @Synchronized fun callbackAvailable(epoch: Long, available: Boolean) {
        if (epoch == generation) callbackSupported = available
    }
    @Synchronized fun input(preDecodeNs: Long, queueNs: Long) {
        if (!visible) return
        stages.getValue("preDecode").add(preDecodeNs)
        stages.getValue("decodeQueue").add(queueNs)
    }
    @Synchronized fun inputWait(ns: Long) { if (visible) stages.getValue("inputWait").add(ns) }
    @Synchronized fun inputSubmit(ns: Long) { if (visible) stages.getValue("inputSubmit").add(ns) }
    @Synchronized fun output(residenceNs: Long, held: Boolean) {
        if (!visible) return
        stages.getValue("codecResidence").add(residenceNs)
        if (held) heldOutputs++
    }
    @Synchronized fun submit(presentationUs: Long, nowNs: Long, surfaceTimestampNs: Long = presentationUs * 1000L) {
        if (!visible) return
        if (lastSubmit > 0) stages.getValue("submitGap").add(nowNs - lastSubmit)
        lastSubmit = nowNs
        if (submitted[slot] != 0L) overwritten++
        pts[slot] = presentationUs; submitted[slot] = nowNs
        textureSubmitted[slot] = nowNs
        slot = (slot + 1) % pts.size
        if (compareDisplayPaths) submitPoints.add(nowNs, surfaceTimestampNs, nowNs)
    }
    @Synchronized fun rendered(epoch: Long, presentationUs: Long, renderNs: Long, callbackNs: Long): Boolean {
        if (epoch != generation || !visible) return false
        callbacks++
        var index = -1
        for (i in pts.indices) {
            if (submitted[i] != 0L && pts[i] == presentationUs) {
                index = i
                break
            }
        }
        // Some codec/Surface combinations echo the buffer's media timestamp here. It is
        // also the default Surface timestamp on API 23+, and cannot date presentation.
        val echoedPts = renderNs > 0 && renderNs == presentationUs * 1000L
        if (echoedPts) ptsEchoes++
        if (!echoedPts && renderNs >= generationStart && renderNs <= callbackNs) {
            if (lastRender > 0 && renderNs >= lastRender) stages.getValue("renderGap").add(renderNs - lastRender)
            lastRender = maxOf(lastRender, renderNs)
            stages.getValue("callbackDelay").add(callbackNs - renderNs)
        }
        val submission = if (index >= 0) submitted[index] else 0L
        if (index >= 0) submitted[index] = 0
        if (index < 0) noPts++
        if (index >= 0 && callbackNs >= submission) {
            stages.getValue("submitToCodecCallback").add(callbackNs - submission)
        }
        if (echoedPts) {
            unmatched++
            return false
        }
        if (index >= 0 && renderNs < submission) beforeSubmit++
        if (callbackNs < renderNs) beforeRender++
        if (index < 0 || renderNs < submission || callbackNs < renderNs) {
            unmatched++
            if (index >= 0 && !clockSampleLogged) {
                clockSampleLogged = true
                clockSample = "ptsUs=$presentationUs submitNs=$submission renderNs=$renderNs callbackNs=$callbackNs"
            }
            return false
        }
        stages.getValue("surfaceDelay").add(renderNs - submission)
        return true
    }

    /** TextureView consumed this exact buffer. This does not imply physical presentation. */
    @Synchronized fun textureLatched(epoch: Long, timestampNs: Long, observedNs: Long) {
        if (epoch != generation || !visible || timestampNs <= 0 || timestampNs == lastTextureTimestamp) return
        lastTextureTimestamp = timestampNs
        val presentationUs = timestampNs / 1000L
        val index = if (timestampNs % 1000L == 0L) {
            pts.indices.firstOrNull { textureSubmitted[it] != 0L && pts[it] == presentationUs } ?: -1
        } else -1
        if (index < 0 || observedNs < textureSubmitted[index]) {
            textureMisses++
            return
        }
        val submission = textureSubmitted[index]
        textureSubmitted[index] = 0
        textureMatches++
        stages.getValue("textureLatchDelay").add(observedNs - submission)
        if (lastTextureLatch > 0) stages.getValue("textureLatchGap").add(observedNs - lastTextureLatch)
        lastTextureLatch = observedNs
        textureSamplePts = presentationUs
        textureSampleSubmit = submission
        if (compareDisplayPaths) latchPoints.add(observedNs, timestampNs, submission)
    }

    fun flush(nowNs: Long) {
        val lines = synchronized(this) {
            if (!visible || nowNs - windowStart < 5_000_000_000L) return
            val prefix = "Cadence stream=$stream trace=$trace gen=$generation t0Ms=${windowStart / 1_000_000} t1Ms=${nowNs / 1_000_000}"
            val result = stages.map { (stage, values) -> "$prefix stage=$stage ${values.take()}" } +
                "$prefix stage=coverage callbacks=$callbacks unmatched=$unmatched noPts=$noPts renderBeforeSubmit=$beforeSubmit callbackBeforeRender=$beforeRender overwritten=$overwritten heldOutputs=$heldOutputs callbackSupported=$callbackSupported ptsEchoes=$ptsEchoes textureMatches=$textureMatches textureMisses=$textureMisses" +
                listOfNotNull(
                    clockSample?.let { "$prefix stage=rejectedRenderTimestamp $it" },
                    if (textureMatches > 0) "$prefix stage=textureLatchSample ptsUs=$textureSamplePts submitNs=$textureSampleSubmit latchNs=$lastTextureLatch" else null,
                    submitPoints.take(prefix, "submitPoints"),
                    latchPoints.take(prefix, "textureLatchPoints"),
                )
            clockSample = null
            noPts = 0; beforeSubmit = 0; beforeRender = 0; ptsEchoes = 0
            callbacks = 0; unmatched = 0; overwritten = 0; heldOutputs = 0
            textureMatches = 0; textureMisses = 0
            windowStart = nowNs
            result
        }
        lines.forEach { runCatching { report(it) } }
    }
    private companion object { val ids = AtomicLong() }
}
