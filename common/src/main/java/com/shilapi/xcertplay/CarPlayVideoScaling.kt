package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.host.R
import java.text.NumberFormat

internal enum class CarPlayVideoScaling(val key: String, val label: Int) {
    OFF("off", R.string.settings_scale_off),
    FSR("fsr1", R.string.settings_scale_fsr),
    CAS("cas", R.string.settings_scale_cas),
    SGSR("sgsr1", R.string.settings_scale_sgsr),
    BILINEAR("bilinear", R.string.settings_scale_bilinear),
}

internal enum class CarPlayResolutionPreset(val permille: Int, val label: Int) {
    NATIVE(1_000, R.string.settings_resolution_native),
    QUALITY(667, R.string.settings_resolution_quality),
    BALANCED(580, R.string.settings_resolution_balanced),
    PERFORMANCE(500, R.string.settings_resolution_performance),
}

internal fun displayScaleLabel(permille: Int): String =
    (permille / 10).toString() + if (permille % 10 == 0) "%" else ".${permille % 10}%"

internal fun CarPlayResolutionPreset.displayLabel(context: Context): String {
    val format = NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }
    return context.getString(label, format.format(permille / 1_000.0))
}
