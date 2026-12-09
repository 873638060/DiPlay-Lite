package com.shilapi.xcertplay

import org.junit.Assert.*
import org.junit.Test

class RoutineDiagnosticPolicyTest {
    @Test fun continuousJitterAndNormalCadenceWindowsBothSurviveRoutineSampling() {
        val policy = RoutineDiagnosticPolicy()
        for (time in listOf(0L, 5000L, 10000L)) {
            assertTrue(policy.accept("Cadence stage=arrivalGap n=150 p90Us=70000 ge50=20", time))
            assertTrue(policy.accept("Video: Cadence stage=renderGap n=140 p90Us=33000 ge50=0", time))
        }
    }

    @Test fun videoFaultWindowsSurviveRoutineSampling() {
        val policy = RoutineDiagnosticPolicy()
        assertTrue(policy.accept("Video: video stats rx=30fps shown=30fps", 0))
        for (message in listOf(
            "Video: video stats rx=20fps shown=20fps maxGap=3200ms",
            "Video: video stats rx=20fps shown=20fps recoveries=1",
            "Video: video stats rx=20.0fps shown=0.0fps",
            "Video: video stats rx=20fps shown=20fps decodeQueueMaxMs=600",
        )) assertTrue(message, policy.accept(message, 5000))
        assertFalse(policy.accept("Video: video stats rx=20fps shown=20fps maxGap=50ms recoveries=0", 5001))
    }

    @Test fun normalAudioIsSampledButStarvationAndLossSurvive() {
        val policy = RoutineDiagnosticPolicy()
        assertTrue(policy.accept("audio stats audioType=media estimatedQueuedFrames=18000", 0))
        assertFalse(policy.accept("audio stats audioType=media estimatedQueuedFrames=18000 writeErrors=0 lastWriteError=none", 5000))
        assertTrue(policy.accept("audio stats audioType=media estimatedQueuedFrames=0", 5001))
        assertTrue(policy.accept("audio stats audioType=media writeErrors=1", 5002))
        assertTrue(policy.accept("Receive: audio type=102 seqForwardGaps=18", 5003))
        assertTrue(policy.accept("Audio: media refill count=1", 5004))
        assertTrue(policy.accept("Receive: audio type=102 seqForwardGaps=0 interArrivalMaxMs=1162", 5005))
        assertTrue(policy.accept("audio stats audioType=media estimatedQueuedFrames=18000", 15000))
    }
    @Test fun errorsAndLifecycleAreNeverSampledOut() {
        val policy = RoutineDiagnosticPolicy()
        repeat(2) {
            assertTrue(policy.accept("RTSP handler done error=broken pipe", 0))
            assertTrue(policy.accept("SurfaceView video surface destroyed", 0))
            assertTrue(policy.accept("Audio: ready audioType=main", 0))
        }
        assertFalse(policy.accept("RTSP request start method=POST path=/feedback", 0))
    }
    @Test fun streamsHaveIndependentSamplingWindowsAndClockResetRecovers() {
        val policy = RoutineDiagnosticPolicy()
        assertTrue(policy.accept("Receive: audio type=102 seqForwardGaps=0", 20000))
        assertTrue(policy.accept("Video: video stats rx=30fps", 20000))
        assertFalse(policy.accept("Video: video stats rx=30fps", 25000))
        assertTrue(policy.accept("Video: video stats rx=30fps", 100))
    }
}
