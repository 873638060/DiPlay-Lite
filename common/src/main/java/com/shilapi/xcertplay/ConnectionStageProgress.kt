package com.shilapi.xcertplay

/** Maps raw connection stage messages to a 4-step driver-facing progress index (0..3). */
internal object ConnectionStageProgress {
    const val TOTAL_STEPS = 4

    /**
     * Step 0: Preparing / Bluetooth / MFi
     * Step 1: Hotspot / Wi-Fi Direct ready
     * Step 2: Waiting for iPhone / Reconnecting
     * Step 3: Opening CarPlay / Active
     */
    fun stepFor(message: String): Int {
        val m = message.lowercase()
        return when {
            "active" in m || "opening carplay" in m || "running" in m || "已连接" in m || "正在打开" in m -> 3
            "waiting for" in m || "paired" in m || "reconnect" in m || "startsession" in m ||
                "ended" in m || "retry" in m || "重连" in m || "等待" in m -> 2
            "hotspot" in m || "wi-fi" in m || "wifi" in m || "p2p" in m || "bonjour" in m || "热点" in m -> 1
            else -> 0
        }
    }
}
