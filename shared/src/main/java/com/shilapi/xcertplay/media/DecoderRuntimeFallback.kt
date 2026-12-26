package com.shilapi.xcertplay.media

/** Worker-confined: one failure ends an HEVC trial. Other tuning tolerates one transient error. */
internal class DecoderRuntimeFallback {
    var disabled = false
        private set
    private var failures = 0
    fun onOutput() { failures = 0 }
    fun onFailure(usingLowLatencyTuning: Boolean, experimental: Boolean = false): Boolean {
        if (!usingLowLatencyTuning || disabled) return false
        if (!experimental && ++failures < 2) return false
        disabled = true
        return true
    }
}
