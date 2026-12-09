package com.shilapi.xcertplay.media

import org.junit.Assert.*
import org.junit.Test

class VideoSmoothnessTraceTest {
    @Test fun codecResidenceIncludesOutputHeldAcrossInputGapsAndSeparatesQueues() {
        val lines = mutableListOf<String>()
        val trace = VideoSmoothnessTrace(110, lines::add)
        trace.surface(true, 1_000_000_000)
        trace.input(80_000_000, 100_000_000)
        trace.inputWait(70_000_000)
        trace.inputSubmit(10_000_000)
        trace.output(900_000_000, true)
        trace.flush(6_000_000_000)
        assertTrue(lines.single { it.contains("stage=preDecode ") }.contains("maxUs=80000"))
        assertTrue(lines.single { it.contains("stage=decodeQueue ") }.contains("maxUs=100000"))
        assertTrue(lines.single { it.contains("stage=inputWait ") }.contains("maxUs=70000"))
        assertTrue(lines.single { it.contains("stage=inputSubmit ") }.contains("maxUs=10000"))
        assertTrue(lines.single { it.contains("stage=codecResidence ") }.contains("maxUs=900000"))
        assertTrue(lines.single { it.contains("stage=coverage ") }.contains("heldOutputs=1"))
    }

    @Test fun cadenceDistinguishesBurstFromUniformFramesAtTheSameAverageRate() {
        val uniform = CadenceWindow(); val burst = CadenceWindow()
        repeat(30) { uniform.add(33_333_333); burst.add(if (it % 3 == 0) 98_000_000 else 1_000_000) }
        assertTrue(uniform.take().contains("ge50=0 ge100=0 lt5=0"))
        assertTrue(burst.take().contains("ge50=10 ge100=0 lt5=20"))
    }
    @Test fun boundedSamplesExposeCoverageAndReset() {
        val w = CadenceWindow(2)
        w.add(-1); w.add(10_000_000); w.add(100_000_000); w.add(300_000_000)
        val line = w.take()
        assertTrue(line.contains("n=3 sampled=2")); assertTrue(line.contains("maxUs=300000"))
        assertTrue(w.take().contains("n=0 sampled=0 p50Us=-1"))
    }
    @Test fun renderedTimesAreUsedEvenWhenCallbacksArriveInOneBatch() {
        val lines = mutableListOf<String>()
        val trace = VideoSmoothnessTrace(110, lines::add)
        val epoch = trace.surface(true, 1_000_000_000)
        trace.callbackAvailable(epoch, true)
        trace.submit(1, 1_000_000_000); trace.submit(2, 1_033_000_000)
        assertTrue(trace.rendered(epoch, 1, 1_010_000_000, 1_500_000_000))
        assertTrue(trace.rendered(epoch, 2, 1_043_000_000, 1_500_000_000))
        trace.flush(6_000_000_000)
        assertTrue(lines.single { it.contains("stage=renderGap ") }.contains("p50Us=33000"))
        assertTrue(lines.single { it.contains("stage=surfaceDelay ") }.contains("maxUs=10000"))
        assertTrue(lines.single { it.contains("stage=callbackDelay ") }.contains("maxUs=490000"))
    }
    @Test fun rawRenderCadenceSurvivesMissingPresentationMatches() {
        val lines = mutableListOf<String>()
        val trace = VideoSmoothnessTrace(110, lines::add)
        val epoch = trace.surface(true, 1_000_000_000)
        trace.rendered(epoch, 10, 1_010_000_000, 1_500_000_000)
        trace.submit(11, 1_060_000_000)
        trace.rendered(epoch, 11, 1_043_000_000, 1_500_000_000)
        trace.submit(12, 1_065_000_000)
        trace.rendered(epoch, 12, 1_080_000_000, 1_070_000_000)
        trace.flush(6_000_000_000)
        assertTrue(lines.single { "stage=renderGap " in it }.contains("p50Us=33000"))
        assertTrue(lines.single { "stage=surfaceDelay " in it }.contains("n=0 "))
        assertTrue(lines.single { "stage=coverage " in it }
            .contains("unmatched=3 noPts=1 renderBeforeSubmit=1 callbackBeforeRender=1"))
    }
    @Test fun oldSurfaceUnknownPtsAndMissingCallbacksCannotProveDisplayFailure() {
        val lines = mutableListOf<String>()
        val trace = VideoSmoothnessTrace(110, lines::add)
        val old = trace.surface(true, 1_000_000_000)
        trace.submit(1, 1_000_000_000)
        val epoch = trace.surface(true, 2_000_000_000)
        assertFalse(trace.rendered(old, 1, 2_100_000_000, 2_200_000_000))
        assertFalse(trace.rendered(epoch, 1, 2_100_000_000, 2_200_000_000))
        trace.submit(2, 2_000_000_000)
        trace.flush(7_000_000_000)
        assertTrue(lines.single { it.contains("stage=renderGap ") }.contains("n=0 sampled=0"))
        assertTrue(lines.single { it.contains("stage=coverage ") }.contains("callbacks=1 unmatched=1"))
        trace.surface(false, 8_000_000_000)
        trace.flush(20_000_000_000)
        assertEquals(1, lines.count { "stage=coverage " in it })
    }

    @Test fun codecPtsEchoDoesNotMeasurePresentationButTextureCanMatchSameFrame() {
        val lines = mutableListOf<String>()
        val trace = VideoSmoothnessTrace(110, lines::add)
        val old = trace.surface(true, 1_000_000_000)
        val epoch = trace.surface(true, 1_001_000_000)
        trace.submit(1_002_000, 1_050_000_000)
        assertFalse(trace.rendered(epoch, 1_002_000, 1_002_000_000, 1_052_000_000))
        trace.textureLatched(old, 1_002_000_000, 1_060_000_000)
        trace.textureLatched(epoch, 1_002_000_000, 1_067_000_000)
        trace.textureLatched(epoch, 1_002_000_000, 1_080_000_000)
        trace.textureLatched(epoch, 1_003_000_001, 1_085_000_000)
        trace.flush(7_000_000_000)

        assertTrue(lines.single { "stage=coverage " in it }.contains("ptsEchoes=1 textureMatches=1 textureMisses=1"))
        assertTrue(lines.single { "stage=surfaceDelay " in it }.contains("n=0 "))
        assertTrue(lines.single { "stage=renderGap " in it }.contains("n=0 "))
        assertTrue(lines.single { "stage=submitToCodecCallback " in it }.contains("maxUs=2000"))
        assertTrue(lines.single { "stage=textureLatchDelay " in it }.contains("maxUs=17000"))
        assertTrue(lines.single { "stage=textureLatchSample " in it }.contains("submitNs=1050000000 latchNs=1067000000"))
    }

    @Test fun comparisonSamplesCarryTheActualSurfaceTimestampAndAreRateLimited() {
        val lines = mutableListOf<String>()
        val trace = VideoSmoothnessTrace(110, lines::add, compareDisplayPaths = true)
        val epoch = trace.surface(true, 1_000_000_000L)
        trace.submit(990_000, 1_050_000_000L, 1_120_000_000L)
        trace.submit(1_040_000, 1_090_000_000L)
        trace.textureLatched(epoch, 1_040_000_000L, 1_110_000_000L)
        trace.submit(1_200_000, 1_400_000_000L)
        trace.flush(7_000_000_000L)

        assertTrue(lines.single { "stage=submitPoints " in it }
            .endsWith("values=1120000000:1050000000:1050000000,1200000000:1400000000:1400000000"))
        assertTrue(lines.single { "stage=textureLatchPoints " in it }
            .endsWith("values=1040000000:1090000000:1110000000"))
    }
}
