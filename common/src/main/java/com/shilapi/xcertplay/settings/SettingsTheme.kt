package com.shilapi.xcertplay.settings

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import com.shilapi.xcertplay.NavigationMusicProfile
import com.shilapi.xcertplay.host.R

enum class SettingsTheme(
    val isOverlay: Boolean,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val accentTrack: Int,
    val trackOff: Int,
    val buttonText: Int,
    val background: Int = 0xff0c111b.toInt(),
    val panel: Int = 0xff151e2c.toInt(),
    val button: Int = 0xff1f2b3d.toInt(),
    val border: Int = 0xff2a384b.toInt(),
    val selected: Int = 0xff18365c.toInt(),
    val warning: Int = 0xffffc480.toInt(),
    val ready: Int = 0xff7fcd9a.toInt(),
) {
    CARD(
        isOverlay = false,
        textPrimary = Color.rgb(241, 245, 252),
        textSecondary = Color.rgb(168, 182, 202),
        accent = Color.rgb(166, 200, 255),
        accentTrack = Color.rgb(0x32, 0x58, 0x8c),
        trackOff = Color.rgb(42, 56, 75),
        buttonText = Color.rgb(12, 17, 27),
    ),
    // The in-session (three-finger) menu shares the main settings palette: it used
    // to carry its own green accent, which made the two settings surfaces look like
    // different products. Layout differences stay (isOverlay), colors do not.
    OVERLAY(
        isOverlay = true,
        textPrimary = Color.rgb(241, 245, 252),
        textSecondary = Color.rgb(168, 182, 202),
        accent = Color.rgb(166, 200, 255),
        accentTrack = Color.rgb(0x32, 0x58, 0x8c),
        trackOff = Color.rgb(42, 56, 75),
        buttonText = Color.rgb(12, 17, 27),
    ),
    FLUENT_LIGHT(
        false, 0xff202d33.toInt(), 0xff465c66.toInt(), 0xff4c626e.toInt(), 0xff4c626e.toInt(),
        0xffdfe7eb.toInt(), Color.WHITE, 0xfff3f6f7.toInt(), Color.WHITE, 0xffedf2f4.toInt(),
        0xff9aacb5.toInt(), 0xffdce8ed.toInt(), 0xff81440d.toInt(), 0xff246142.toInt(),
    ),
    FLUENT_DARK(
        false, 0xffedf3f5.toInt(), 0xffbfced4.toInt(), 0xffb1c5cf.toInt(), 0xff4c626e.toInt(),
        0xff304049.toInt(), 0xff182126.toInt(), 0xff182126.toInt(), 0xff222d33.toInt(), 0xff29363d.toInt(),
        0xff617884.toInt(), 0xff344c57.toInt(), 0xffffc480.toInt(), 0xff7fcd9a.toInt(),
    );

    companion object {
        internal fun card(context: Context): SettingsTheme {
            if (!NavigationMusicProfile.enabled) return CARD
            return when (SettingsAppearance.load(context)) {
                SettingsAppearance.LIGHT -> FLUENT_LIGHT
                SettingsAppearance.DARK -> FLUENT_DARK
                SettingsAppearance.SYSTEM ->
                    if (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                        Configuration.UI_MODE_NIGHT_YES) FLUENT_DARK else FLUENT_LIGHT
            }
        }
    }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}

internal enum class SettingsAppearance(val key: String, val label: Int) {
    SYSTEM("system", R.string.settings_theme_system),
    LIGHT("light", R.string.settings_theme_light),
    DARK("dark", R.string.settings_theme_dark);

    companion object {
        private const val PREFS = "diplay_settings_appearance"
        private const val KEY = "theme"
        fun load(context: Context): SettingsAppearance {
            val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            return entries.firstOrNull { it.key == saved } ?: SYSTEM
        }
        fun save(context: Context, value: SettingsAppearance) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, value.key).apply()
    }
}
