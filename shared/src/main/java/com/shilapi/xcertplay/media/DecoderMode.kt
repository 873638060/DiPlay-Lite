package com.shilapi.xcertplay.media

/** A requested hint is not confirmation that a vendor decoder honors it. */
data class DecoderMode(val format: String, val component: String, val hint: Hint) {
    enum class Hint { STANDARD, MTK, ANDROID, CONFIG_FALLBACK, RUNTIME_FALLBACK }
}

internal fun allowMtkHint(sdk: Int, mime: String, name: String?, hevcTrial: Boolean): Boolean =
    sdk == 23 && when (mime) {
        "video/avc" -> name.equals("OMX.MTK.VIDEO.DECODER.AVC", ignoreCase = true)
        "video/hevc" -> hevcTrial && name.equals("OMX.MTK.VIDEO.DECODER.HEVC", ignoreCase = true)
        else -> false
    }
