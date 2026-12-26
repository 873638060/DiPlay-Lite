package com.shilapi.xcertplay

/** Bounds routine telemetry without suppressing errors, receive gaps or refill events. */
internal class RoutineDiagnosticPolicy {
    private val last = mutableMapOf<String, Long>()
    private val positiveCounter = Regex("(?:seqForwardGaps|lateOrDuplicate|writeErrors|zeroWrites|partialWrites|decoderDroppedTotal|inputDroppedTotal|decoderUnavailablePacketsTotal|recoveries|dropped)=[1-9][0-9]*")
    private val delay = Regex("(?:maxGapMs|maxGap|interArrivalMaxMs|maxWriteMs|elapsedMs|decodeQueueMaxMs|decryptQueueMaxMs|arrivalMaxMs|intervalExcessMaxMs)=(\\d+)")

    @Synchronized fun accept(message: String, nowMs: Long): Boolean {
        // Cadence is already aggregated every five seconds; keep normal and slow windows alike.
        if (message.startsWith("Cadence ") || message.startsWith("Video: Cadence ")) return true
        if (message.contains(" readMonoMs=[") || message.contains('\n')) return true
        if (delay.findAll(message).any { (it.groupValues[1].toLongOrNull() ?: 0L) >= 500L }) return true
        if (message.startsWith("Video: video stats ") &&
            Regex("rx=([0-9.]+)fps").find(message)?.groupValues?.get(1)?.toDoubleOrNull()?.let { it > 0 } == true &&
            Regex("shown=0(?:[.]0+)?fps").containsMatchIn(message)) return true
        val stats = message.contains(" stats ") || message.startsWith("Receive: ")
        if (positiveCounter.containsMatchIn(message) || message.contains("estimatedQueuedFrames=0") ||
            (!stats && message.contains("error", true)) || message.contains("fail", true) ||
            message.contains("refill", true) || message.contains("timeout", true)) return true
        val group = when {
            message.startsWith("audio stats audioType=media") -> "audio"
            message.startsWith("Receive: audio ") -> "receive-audio"
            message.startsWith("Audio: decoder stats audioType=media") -> "decoder-audio"
            message.startsWith("Video: video stats ") -> "video"
            message.startsWith("Video timeline stats ") -> "video-timeline"
            message.startsWith("Receive: video ") -> "receive-video"
            message.startsWith("RTSP request start ") || message.startsWith("RTSP handler done ") -> return false
            message.startsWith("THEME_DIAGNOSTIC sample source=poll") -> "theme"
            else -> return true
        }
        val interval = if (group.contains("audio")) 15_000L else 30_000L
        val previous = last[group]
        if (previous != null && nowMs >= previous && nowMs - previous < interval) return false
        last[group] = nowMs
        return true
    }
}
