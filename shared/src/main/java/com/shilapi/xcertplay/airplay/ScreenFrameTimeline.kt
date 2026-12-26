package com.shilapi.xcertplay.airplay

import com.shilapi.xcertplay.media.CadenceWindow

/** Receiver-thread intervals only: never subtract absolute phone and host clocks. */
internal class ScreenFrameTimeline(
    private val report: (String) -> Unit,
    private val stream: Int = 0,
    private val shadow: RustShadow? = RustShadow.create(),
) {
    private val sourceIntervals = CadenceWindow()
    private val arrivalIntervals = CadenceWindow()
    private val excessIntervals = CadenceWindow()
    private val touchArrivalIntervals = CadenceWindow()
    private var source = 0L
    private var arrival = 0L
    private var touchCount = 0L
    private var window = 0L
    private var samples = 0
    private var sourceMax = 0L
    private var arrivalMax = 0L
    private var excessMax = 0L
    private var longestSource: Gap? = null
    private var longestExcess: Gap? = null
    private var longestTouch: Gap? = null
    private var hasTouchIntervals = false

    private data class Gap(
        val frame: Long,
        val startNs: Long,
        val endNs: Long,
        val sourceNs: Long,
        val previousSourceNs: Long,
        val currentSourceNs: Long,
        val readStartNs: Long,
        val firstReadEndNs: Long,
        val headerEndNs: Long,
        val touchNs: Long,
        val touchesInGap: Long,
        val touchSendNs: Long,
    ) {
        val excessNs get() = endNs - startNs - sourceNs

        fun describe() = "frame=$frame startNs=$startNs endNs=$endNs " +
            "sourceUs=${if (sourceNs > 0) sourceNs / 1000 else -1} arrivalUs=${(endNs - startNs) / 1000} " +
            "excessUs=${if (sourceNs > 0) excessNs / 1000 else -1} " +
            "beforeReadUs=${(readStartNs - startNs).coerceAtLeast(0) / 1000} " +
            "headerReadUs=${(headerEndNs - readStartNs) / 1000} bodyReadUs=${(endNs - headerEndNs) / 1000} " +
            "lastTouchAgeUs=${if (touchNs in 1..endNs) (endNs - touchNs) / 1000 else -1} " +
            "firstReadUs=${(firstReadEndNs - readStartNs) / 1000} " +
            "remainingHeaderUs=${(headerEndNs - firstReadEndNs) / 1000} touchesInGap=$touchesInGap " +
            "previousSourceNs=$previousSourceNs currentSourceNs=$currentSourceNs readStartNs=$readStartNs " +
            "firstReadEndNs=$firstReadEndNs headerEndNs=$headerEndNs lastTouchNs=$touchNs touchSendUs=${touchSendNs / 1000}"
    }

    fun frame(
        sourceNs: Long,
        arrivalNs: Long,
        frameNumber: Long,
        readStartNs: Long,
        headerEndNs: Long,
        lastTouchNs: Long,
        firstReadEndNs: Long = headerEndNs,
        touchTotal: Long = 0L,
        touchSendNs: Long = 0L,
    ) {
        val touchCompleted = lastTouchNs > 0 && lastTouchNs + touchSendNs <= arrivalNs
        val touches = if (touchCompleted && lastTouchNs + touchSendNs > arrival) {
            (touchTotal - touchCount).coerceAtLeast(0L)
        } else 0L
        if (arrival > 0 && arrivalNs >= arrival) {
            val hostGap = arrivalNs - arrival
            arrivalMax = maxOf(arrivalMax, hostGap)
            arrivalIntervals.add(hostGap)
            val sourceGap = (sourceNs - source).takeIf { source > 0 && it in 1..10_000_000_000L } ?: -1L
            val saveTouch = touches > 0 && hostGap >= 100_000_000L &&
                hostGap > (longestTouch?.let { it.endNs - it.startNs } ?: 0L)
            if (touches > 0) {
                touchArrivalIntervals.add(hostGap)
                hasTouchIntervals = true
            }
            val excess = hostGap - sourceGap
            shadow?.frame(source, sourceNs, arrival, arrivalNs,
                if (sourceGap > 0 && excess >= 50_000_000L) excess else 0L)
            val saveSource = sourceGap >= 100_000_000L && sourceGap > sourceMax
            val saveExcess = sourceGap > 0 && excess >= 50_000_000L && excess > excessMax
            if (saveSource || saveExcess || saveTouch) {
                val gap = Gap(frameNumber, arrival, arrivalNs, sourceGap, source, sourceNs, readStartNs,
                    firstReadEndNs, headerEndNs, if (touchCompleted) lastTouchNs else 0L, touches,
                    if (touchCompleted) touchSendNs else 0L)
                if (saveSource) longestSource = gap
                if (saveExcess) longestExcess = gap
                if (saveTouch) longestTouch = gap
            }
            if (sourceGap > 0) {
                sourceIntervals.add(sourceGap)
                excessIntervals.add(excess.coerceAtLeast(0))
                sourceMax = maxOf(sourceMax, sourceGap)
                excessMax = maxOf(excessMax, excess)
            }
            samples++
        }
        source = sourceNs
        arrival = arrivalNs
        if (touchCompleted) touchCount = touchTotal
        if (window == 0L) window = arrivalNs
        if (arrivalNs - window >= 5_000_000_000L) {
            report("Video timeline stats samples=$samples arrivalMaxMs=${arrivalMax / 1_000_000} " +
                "sourceMaxMs=${sourceMax / 1_000_000} intervalExcessMaxMs=${excessMax / 1_000_000}" +
                (shadow?.take() ?: ""))
            val prefix = "Cadence stream=$stream t0Ms=${window / 1_000_000} t1Ms=${arrivalNs / 1_000_000}"
            report("$prefix stage=sourceGap ${sourceIntervals.take()}")
            report("$prefix stage=arrivalGap ${arrivalIntervals.take()}")
            report("$prefix stage=intervalExcess ${excessIntervals.take()}")
            if (hasTouchIntervals) report("$prefix stage=touchArrivalGap ${touchArrivalIntervals.take()}")
            longestSource?.let { report("$prefix stage=pairedSourceGap ${it.describe()}") }
            longestExcess?.let { report("$prefix stage=pairedArrivalExcess ${it.describe()}") }
            longestTouch?.let { report("$prefix stage=pairedTouchGap ${it.describe()}") }
            window = arrivalNs
            samples = 0; sourceMax = 0; arrivalMax = 0; excessMax = 0
            longestSource = null
            longestExcess = null
            longestTouch = null
            hasTouchIntervals = false
        }
    }
}
