package com.shilapi.xcertplay.media

/** Worker-confined: only repeated failures of low-latency decoding disable that mode. */
internal class DecoderRuntimeFallback {
    var disabled = false
        private set
    private var failures = 0
    fun onOutput() { failures = 0 }
    fun onFailure(usingLowLatencyTuning: Boolean): Boolean {
        if (!usingLowLatencyTuning || disabled) return false
        if (++failures < 2) return false
        disabled = true
        return true
    }
}
